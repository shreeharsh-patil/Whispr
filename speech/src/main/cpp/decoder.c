/* Token decoder: a two-token stateless convolution plus a gated LSTM over the whole history, the joiner, a duration
 * head that says how many frames a token skips, and the end-of-turn head. */
#include <stdio.h>

#include "nn.h"

#define MAX_ZERO 5   /* zero-duration tokens on one frame before it is forced on */
#define MAX_RNNT 3   /* tokens per frame without a duration head */
#define EOU_ID 12    /* the model's end-of-utterance token: not text */
#define MAX_BEAM 16
#define PRUNE 8.0f   /* hypotheses this far (nats) behind one that has heard as much are given up */

void push_token(AsrModel *m, AsrToken t) {
    if (m->ntoks == m->cap_toks) {
        m->cap_toks = BL_MAX(256, m->cap_toks * 2);
        m->toks = realloc(m->toks, (size_t)m->cap_toks * sizeof *m->toks);
        if (!m->toks) abort();
    }
    m->toks[m->ntoks++] = t;
}

static float log_sum_exp(const float *v, int n, float mx) {
    float acc[16] = {0}, s = 0;
    int i = 0;
    for (; i + 16 <= n; i += 16) for (int l = 0; l < 16; l++) acc[l] += exp_f(v[i + l] - mx);
    for (; i < n; i++) s += exp_f(v[i] - mx);
    for (int l = 0; l < 16; l++) s += acc[l];
    return mx + ln_f(s);
}
static int argmax(const float *v, int from, int n) {
    int a = from;
    for (int i = from; i < n; i++) if (v[i] > v[a]) a = i;
    return a;
}

/* ---- decoder network */
static void embed_row(const AsrModel *m, int id, float *out) {
    const int d = m->dec_dim;
    if (m->emb_f) { memcpy(out, m->emb_f + (size_t)id * d, (size_t)d * sizeof(float)); return; }
    const int8_t *q = m->emb_q + (size_t)id * d;
    for (int i = 0; i < d; i++) out[i] = (float)q[i] * m->emb_s[id];
}

/* grouped convolution (groups of 4 channels) over the last `context` tokens, then ReLU */
static void conv_out(const AsrModel *m, const int32_t *ctx, float *y) {
    const int d = m->dec_dim, c = m->context;
    float rows[16][MAX_DIM];
    for (int k = 0; k < c; k++) embed_row(m, ctx[k], rows[k]);
    for (int o = 0; o < d; o++) {
        const float *w = m->dec_conv + (size_t)o * 4 * c;
        float a = 0;
        for (int i = 0; i < 4; i++) for (int k = 0; k < c; k++) a += w[i * c + k] * rows[k][o / 4 * 4 + i];
        y[o] = a > 0 ? a : 0;
    }
}

/* the input half of the LSTM's gates depends on the token alone */
static const float *ih_row(AsrModel *m, int id, Exec *ex) {
    const int n = 4 * m->lstm.hidden;
    for (int i = 0; i < IH_CACHE; i++) if (m->ih_id[i] == id) return m->ih_rows + (size_t)i * n;
    const int at = m->ih_next;
    float x[MAX_DIM];
    m->ih_next = (at + 1) % IH_CACHE;
    m->ih_id[at] = id;
    embed_row(m, id, x);
    lin_apply(&m->lstm.ih, x, 1, m->ih_rows + (size_t)at * n, ex);
    return m->ih_rows + (size_t)at * n;
}
/* g holds the hidden half (hh x h) */
static void lstm_gates(int n, const float *restrict in, const float *restrict g, float *restrict h, float *restrict c) {
    for (int j = 0; j < n; j++) {
        const float i = sigmoid_f(in[j] + g[j]), f = sigmoid_f(in[n + j] + g[n + j]);
        const float t = tanh_f(in[2 * n + j] + g[2 * n + j]), o = sigmoid_f(in[3 * n + j] + g[3 * n + j]);
        c[j] = f * c[j] + i * t;
        h[j] = o * tanh_f(c[j]);
    }
}
static void lstm_step(AsrModel *m, int id, float *h, float *c, Exec *ex) {
    if (!m->lstm.hidden) return;
    const ArenaMark mk = arena_mark(ex->ar);
    float *g = arena_f(ex->ar, (size_t)4 * m->lstm.hidden);
    lin_apply(&m->lstm.hh, h, 1, g, ex);
    lstm_gates(m->lstm.hidden, ih_row(m, id, ex), g, h, c);
    arena_reset(ex->ar, mk);
}
/* decoder output before the joiner; h: n rows of LSTM output */
static void dec_y(AsrModel *m, const int32_t *const *ctx, const float *h, int n, float *y, Exec *ex) {
    const int d = m->dec_dim;
    for (int b = 0; b < n; b++) conv_out(m, ctx[b], y + (size_t)b * d);
    if (!m->lstm.hidden) return;
    const ArenaMark mk = arena_mark(ex->ar);
    float *p = arena_f(ex->ar, (size_t)n * d);
    lin_apply(&m->lstm.proj, h, n, p, ex);
    for (int i = 0; i < n * d; i++) y[i] += m->lstm.gate * p[i];
    arena_reset(ex->ar, mk);
}
static void dec_out(AsrModel *m, const int32_t *const *ctx, const float *h, int n, int lang, float *out, Exec *ex) {
    const int d = m->dec_dim;
    const ArenaMark mk = arena_mark(ex->ar);
    float *y = arena_f(ex->ar, (size_t)n * d);
    dec_y(m, ctx, h, n, y, ex);
    if (m->lang_dec)
        for (int b = 0; b < n; b++) for (int i = 0; i < d; i++) y[(size_t)b * d + i] += m->lang_dec[(size_t)lang * d + i];
    lin_apply(&m->j_dec, y, n, out, ex);
    arena_reset(ex->ar, mk);
}

/* ---- one hypothesis: greedy */
void dec_init(AsrModel *m, Dec *d, int lang) {
    Exec ex = {&m->ar, NULL};
    memset(d, 0, sizeof *d);
    d->lang = lang;
    d->ctx = calloc((size_t)m->context, sizeof *d->ctx);
    d->h = bl_aligned((size_t)(m->lstm.hidden + 1) * sizeof(float));
    d->c = bl_aligned((size_t)(m->lstm.hidden + 1) * sizeof(float));
    d->out = bl_aligned((size_t)m->jd * sizeof(float));
    lstm_step(m, 0, d->h, d->c, &ex); /* training starts every history with a blank */
    const int32_t *c = d->ctx;
    dec_out(m, &c, d->h, 1, lang, d->out, &ex);
}
void dec_free(Dec *d) {
    free(d->ctx);
    bl_aligned_free(d->h);
    bl_aligned_free(d->c);
    bl_aligned_free(d->out);
    memset(d, 0, sizeof *d);
}
static void dec_advance(AsrModel *m, Dec *d, int id, Exec *ex) {
    memmove(d->ctx, d->ctx + 1, (size_t)(m->context - 1) * sizeof *d->ctx);
    d->ctx[m->context - 1] = id;
    lstm_step(m, id, d->h, d->c, ex);
    const int32_t *c = d->ctx;
    dec_out(m, &c, d->h, 1, d->lang, d->out, ex);
}
static void joint(const float *restrict e, const float *restrict o, float *restrict h, int n) {
    for (int i = 0; i < n; i++) h[i] = tanh_f(e[i] + o[i]);
}

/* A jump past the last frame carries over to the next chunk (d->skip). */
void greedy(AsrModel *m, const float *enc, int t, Dec *d, int frame0) {
    const ArenaMark mk = arena_mark(&m->ar);
    Exec all = {&m->ar, m->pool}, ex = {&m->ar, NULL};
    const LangOut *lo = &m->langs[d->lang];
    float *ep = arena_f(&m->ar, (size_t)t * m->jd), *h = arena_f(&m->ar, (size_t)m->jd);
    float *lg = arena_f(&m->ar, (size_t)lo->n), dl[64];
    lin_apply(&m->j_enc, enc, t, ep, &all);
    int i = d->skip;
    while (i < t && !cancelled(m)) {
        joint(ep + (size_t)i * m->jd, d->out, h, m->jd);
        lin_apply(&lo->out, h, 1, lg, &ex);
        const int best = argmax(lg, 0, lo->n), id = lo->ids[best];
        if (m->has_dur) lin_apply(&m->dur, h, 1, dl, &ex);
        int step = id == 0;
        if (id == 0) {
            if (m->has_dur) step = argmax(dl, 1, m->dur.n);
            d->run = 0;
        } else {
            push_token(m, (AsrToken){id, frame0 + i, lg[best] - log_sum_exp(lg, lo->n, lg[best])});
            if (m->has_dur) step = argmax(dl, 0, m->dur.n);
            dec_advance(m, d, id, &ex);
            d->run = step == 0 ? d->run + 1 : 0;
            if (d->run >= (m->has_dur ? MAX_ZERO : MAX_RNNT)) { step = 1; d->run = 0; }
        }
        i += step;
    }
    d->skip = BL_MAX(0, i - t);
    arena_reset(&m->ar, mk);
}

/* ---- hotword automaton */
static int bias_edge(const AsrBias *b, int node, int id) {
    int lo = b->first[node], hi = lo + b->count[node];
    while (lo < hi) {
        const int mid = (lo + hi) / 2;
        if (b->edge_token[mid] < id) lo = mid + 1; else hi = mid;
    }
    return lo < b->first[node] + b->count[node] && b->edge_token[lo] == id ? b->edge_node[lo] : 0;
}
static int bias_step(const AsrBias *b, int state, int id) {
    for (int n = state;; n = b->fail[n]) {
        const int to = bias_edge(b, n, id);
        if (to || n == 0) return to;
    }
}
static float bias_delta(const AsrBias *b, int from, int to) { return b->pending[to] + b->output[to] - b->pending[from]; }

/* ---- beam search over tokens and durations */
typedef struct TokNode { struct TokNode *prev; AsrToken t; int len; uint64_t hash; } TokNode;
typedef struct State { int rc; struct State *next; int32_t *ctx; float *h, *c, *out; } State;
typedef struct { State *st; TokNode *tok; float logp; int pending, bias; } Hyp;
typedef struct { Hyp *v; int n, cap; } List;
typedef struct { AsrModel *m; State *freed; int lang; Exec ex; } Beam;

static State *state_new(Beam *b) {
    State *s = b->freed;
    if (s) { b->freed = s->next; s->rc = 1; return s; }
    Arena *a = &b->m->ar;
    s = arena_alloc(a, sizeof *s);
    s->ctx = arena_alloc(a, (size_t)b->m->context * sizeof *s->ctx);
    s->h = arena_f(a, (size_t)b->m->lstm.hidden + 1);
    s->c = arena_f(a, (size_t)b->m->lstm.hidden + 1);
    s->out = arena_f(a, (size_t)b->m->jd);
    s->rc = 1;
    return s;
}
static void state_drop(Beam *b, State *s) { if (--s->rc == 0) { s->next = b->freed; b->freed = s; } }

static int same_text(const TokNode *a, const TokNode *b) {
    if (a == b) return 1;
    if (!a || !b || a->len != b->len || a->hash != b->hash) return 0;
    for (; a != b; a = a->prev, b = b->prev) if (a->t.id != b->t.id) return 0;
    return 1;
}
/* takes over the hypothesis; the same text twice becomes one with the summed probability */
static void list_push(Beam *b, List *l, Hyp h) {
    for (int i = 0; i < l->n; i++)
        if (same_text(l->v[i].tok, h.tok)) {
            const float hi = BL_MAX(l->v[i].logp, h.logp), lo = BL_MIN(l->v[i].logp, h.logp);
            l->v[i].logp = hi + log1pf(exp_f(lo - hi));
            state_drop(b, h.st);
            return;
        }
    if (l->n == l->cap) {
        l->cap = BL_MAX(32, l->cap * 2);
        l->v = realloc(l->v, (size_t)l->cap * sizeof *l->v);
        if (!l->v) abort();
    }
    l->v[l->n++] = h;
}

/* decoder step of the hypotheses whose last token it has not seen, as one batch */
static void advance(Beam *b, Hyp *v, int n) {
    AsrModel *m = b->m;
    const int hn = m->lstm.hidden;
    Hyp *p[MAX_BEAM];
    int np = 0;
    for (int i = 0; i < n; i++) if (v[i].pending) p[np++] = &v[i];
    if (np == 0) return;
    State *fresh[MAX_BEAM];
    for (int i = 0; i < np; i++) fresh[i] = state_new(b); /* before the mark: they outlive this call */
    const ArenaMark mk = arena_mark(&m->ar);
    float *h = arena_f(&m->ar, (size_t)np * (hn + 1)), *g = arena_f(&m->ar, (size_t)np * 4 * (hn + 1)), *o = arena_f(&m->ar, (size_t)np * m->jd);
    const int32_t *ctx[MAX_BEAM];
    for (int i = 0; i < np; i++) if (hn) memcpy(h + (size_t)i * hn, p[i]->st->h, (size_t)hn * sizeof(float));
    if (hn) lin_apply(&m->lstm.hh, h, np, g, &b->ex);
    for (int i = 0; i < np; i++) {
        const State *s = p[i]->st;
        State *q = fresh[i];
        const int id = p[i]->tok->t.id;
        memcpy(q->ctx, s->ctx + 1, (size_t)(m->context - 1) * sizeof *q->ctx);
        q->ctx[m->context - 1] = id;
        ctx[i] = q->ctx;
        if (!hn) continue;
        memcpy(q->c, s->c, (size_t)hn * sizeof(float));
        lstm_gates(hn, ih_row(m, id, &b->ex), g + (size_t)i * 4 * hn, q->h, q->c);
        memcpy(h + (size_t)i * hn, q->h, (size_t)hn * sizeof(float));
    }
    dec_out(m, ctx, h, np, b->lang, o, &b->ex);
    for (int i = 0; i < np; i++) {
        memcpy(fresh[i]->out, o + (size_t)i * m->jd, (size_t)m->jd * sizeof(float));
        state_drop(b, p[i]->st);
        p[i]->st = fresh[i];
        p[i]->pending = 0;
    }
    arena_reset(&m->ar, mk);
}

static void keep_best(Beam *b, List *l, int beam, float ahead) {
    int keep = BL_MIN(beam, l->n);
    for (int j = 0; j < keep; j++) {
        int best = j;
        for (int i = j + 1; i < l->n; i++) if (l->v[i].logp > l->v[best].logp) best = i;
        const Hyp t = l->v[j]; l->v[j] = l->v[best]; l->v[best] = t;
        ahead = BL_MAX(ahead, l->v[0].logp);
        if (l->v[j].logp < ahead - PRUNE) { keep = j; break; }
    }
    for (int i = keep; i < l->n; i++) state_drop(b, l->v[i].st);
    l->n = keep;
}

typedef struct { float s; int k, d; } Cand;
static void cand_push(Cand *c, int *n, int max, Cand x) {
    if (*n == max && !(x.s > c[max - 1].s)) return;
    int i = *n < max ? (*n)++ : max - 1;
    for (; i > 0 && x.s > c[i - 1].s; i--) c[i] = c[i - 1];
    c[i] = x;
}

void beam_search(AsrModel *m, const float *enc, int t, int lang, int beam, const AsrBias *bias, float quiet) {
    beam = BL_MIN(beam, MAX_BEAM);
    if (bias && bias->nodes <= 1) bias = NULL;
    if (t == 0) return;
    if (beam <= 1 || !m->has_dur) {
        Dec d;
        dec_init(m, &d, lang);
        greedy(m, enc, t, &d, 0);
        dec_free(&d);
        return;
    }
    const LangOut *lo = &m->langs[lang];
    const int jd = m->jd, vn = lo->n, dn = m->dur.n, ring = dn;
    const ArenaMark mk = arena_mark(&m->ar);
    Exec all = {&m->ar, m->pool};
    /* the search's steps are small: they stay on this thread */
    Beam b = {m, NULL, lang, {&m->ar, NULL}};
    float *ep = arena_f(&m->ar, (size_t)t * jd), *hr = arena_f(&m->ar, (size_t)beam * jd), *lg = arena_f(&m->ar, (size_t)beam * vn);
    float *ld = arena_f(&m->ar, (size_t)beam * dn), *bv = arena_f(&m->ar, (size_t)vn);
    lin_apply(&m->j_enc, enc, t, ep, &all);
    List *bucket = calloc((size_t)ring, sizeof *bucket), done = {0}, cur = {0}, stay = {0};
    Dec d0;
    dec_init(m, &d0, lang);
    State *s0 = state_new(&b);
    memcpy(s0->ctx, d0.ctx, (size_t)m->context * sizeof *s0->ctx);
    memcpy(s0->h, d0.h, (size_t)m->lstm.hidden * sizeof(float));
    memcpy(s0->c, d0.c, (size_t)m->lstm.hidden * sizeof(float));
    memcpy(s0->out, d0.out, (size_t)jd * sizeof(float));
    dec_free(&d0);
    list_push(&b, &bucket[0], (Hyp){.st = s0});
    for (int i = 0; i < t && !cancelled(m); i++) {
        List tmp = cur; cur = bucket[i % ring]; bucket[i % ring] = tmp; bucket[i % ring].n = 0;
        for (int round = 0; round <= MAX_ZERO && cur.n; round++) {
            float ahead = -INFINITY; /* scores only fall with more audio, so later frames' best is a fair bar */
            for (int q = 0; q < ring; q++) for (int k = 0; k < bucket[q].n; k++) ahead = BL_MAX(ahead, bucket[q].v[k].logp);
            for (int k = 0; k < done.n; k++) ahead = BL_MAX(ahead, done.v[k].logp);
            keep_best(&b, &cur, beam, ahead);
            if (cur.n == 0) break;
            advance(&b, cur.v, cur.n);
            for (int q = 0; q < cur.n; q++) joint(ep + (size_t)i * jd, cur.v[q].st->out, hr + (size_t)q * jd, jd);
            lin_apply(&lo->out, hr, cur.n, lg, &b.ex);
            lin_apply(&m->dur, hr, cur.n, ld, &b.ex);
            stay.n = 0;
            for (int q = 0; q < cur.n; q++) {
                const Hyp hy = cur.v[q];
                const float *lt = lg + (size_t)q * vn;
                float *du = ld + (size_t)q * dn;
                const float lse = log_sum_exp(lt, vn, lt[argmax(lt, 0, vn)]), dse = log_sum_exp(du, dn, du[argmax(du, 0, dn)]);
                const float *score = lt;
                if (bias) { /* leaving a partial match refunds its bonus; the few tokens that go on get theirs */
                    const float out = -bias->pending[hy.bias];
                    bv[0] = lt[0];
                    for (int k = 1; k < vn; k++) bv[k] = lt[k] + out;
                    for (int n = hy.bias;; n = bias->fail[n]) {
                        for (int e = bias->first[n]; e < bias->first[n] + bias->count[n]; e++) {
                            const int id = bias->edge_token[e];
                            int a = 0, z = vn;
                            while (a < z) { const int mid = (a + z) / 2; if (lo->ids[mid] < id) a = mid + 1; else z = mid; }
                            if (a < vn && lo->ids[a] == id) bv[a] = lt[a] + bias_delta(bias, hy.bias, bias_step(bias, hy.bias, id));
                        }
                        if (n == 0) break;
                    }
                    score = bv;
                }
                Cand top[MAX_BEAM], cand[MAX_BEAM];
                int nt = 0, nc = 0;
                for (int k = 0; k < vn; k++) if (nt < beam || score[k] > top[nt - 1].s) cand_push(top, &nt, beam, (Cand){score[k], k, 0});
                for (int k = 0; k < nt; k++)
                    for (int d = lo->ids[top[k].k] == 0; d < dn; d++)
                        cand_push(cand, &nc, beam, (Cand){hy.logp + (top[k].s - lse) + (du[d] - dse), top[k].k, d});
                for (int k = 0; k < nc; k++) {
                    const int id = lo->ids[cand[k].k], to = i + cand[k].d;
                    Hyp nh = hy;
                    nh.logp = cand[k].s;
                    nh.st->rc++;
                    if (id) {
                        TokNode *n = arena_alloc(&m->ar, sizeof *n);
                        *n = (TokNode){hy.tok, {id, i, lt[cand[k].k] - lse}, hy.tok ? hy.tok->len + 1 : 1,
                                       ((hy.tok ? hy.tok->hash : 1469598103934665603ull) ^ (uint64_t)id) * 1099511628211ull};
                        nh.tok = n;
                        nh.pending = 1;
                        if (bias) nh.bias = bias_step(bias, hy.bias, id);
                    }
                    list_push(&b, cand[k].d == 0 ? &stay : to >= t ? &done : &bucket[to % ring], nh);
                }
            }
            for (int q = 0; q < cur.n; q++) state_drop(&b, cur.v[q].st);
            const List sw = cur; cur = stay; stay = sw; stay.n = 0;
        }
        /* still on this frame: forced on by one */
        for (int q = 0; q < cur.n; q += MAX_BEAM) advance(&b, cur.v + q, BL_MIN(MAX_BEAM, cur.n - q));
        for (int q = 0; q < cur.n; q++) list_push(&b, i + 1 >= t ? &done : &bucket[(i + 1) % ring], cur.v[q]);
        cur.n = 0;
    }
    const Hyp *best = NULL;
    for (int i = 0; i < done.n; i++) {
        if (bias) done.v[i].logp -= bias->pending[done.v[i].bias];
        if (!done.v[i].tok) done.v[i].logp -= quiet;
        if (!best || done.v[i].logp > best->logp) best = &done.v[i];
    }
    if (best && best->tok && !cancelled(m)) {
        const int at = m->ntoks, n = best->tok->len;
        for (int i = 0; i < n; i++) push_token(m, best->tok->t);
        int k = at + n - 1;
        for (const TokNode *q = best->tok; q; q = q->prev) m->toks[k--] = q->t;
    }
    for (int i = 0; i < ring; i++) free(bucket[i].v);
    free(bucket); free(done.v); free(cur.v); free(stay.v);
    arena_reset(&m->ar, mk);
}

/* ---- end-of-turn head: the last encoder frames (attention pooled, and the last one) with the decoder's view of the text */
static void gelu(float *x, int n) { for (int i = 0; i < n; i++) x[i] = 0.5f * x[i] * (1.0f + erff(x[i] * 0.70710678f)); }

float head_prob(AsrModel *m, const float *enc, int t, int lang) {
    const Head *q = &m->head;
    if (!q->on || t == 0) return -1.0f;
    Exec ex = {&m->ar, NULL};
    const ArenaMark mk = arena_mark(&m->ar);
    const int at = m->ntoks, hn = m->lstm.hidden, n = BL_MIN(t, HEAD_K), hd = q->e.n;
    Dec d;
    dec_init(m, &d, lang);
    greedy(m, enc, t, &d, 0);
    int eou = 0;
    for (int i = at; i < m->ntoks; i++) eou |= m->toks[i].id == EOU_ID;
    if (eou) { /* the head was trained on the history without that token: run it again */
        memset(d.ctx, 0, (size_t)m->context * sizeof *d.ctx);
        memset(d.h, 0, (size_t)hn * sizeof(float));
        memset(d.c, 0, (size_t)hn * sizeof(float));
        lstm_step(m, 0, d.h, d.c, &ex);
        for (int i = at; i < m->ntoks; i++) {
            const int id = m->toks[i].id;
            if (id == EOU_ID) continue;
            lstm_step(m, id, d.h, d.c, &ex);
            memmove(d.ctx, d.ctx + 1, (size_t)(m->context - 1) * sizeof *d.ctx);
            d.ctx[m->context - 1] = id;
        }
    }
    m->ntoks = at;
    float *y = arena_f(&m->ar, (size_t)m->dec_dim), *h = arena_f(&m->ar, (size_t)n * hd), *x = arena_fz(&m->ar, (size_t)q->out0.k);
    float *o = arena_f(&m->ar, (size_t)q->out0.n), sc[HEAD_K], p;
    const int32_t *c = d.ctx;
    dec_y(m, &c, d.h, 1, y, &ex);
    dec_free(&d);
    lin_apply(&q->e, enc + (size_t)(t - n) * m->enc_dim, n, h, &ex);
    gelu(h, n * hd);
    for (int i = 0; i < n * hd; i++) h[i] += q->pos[(size_t)(HEAD_K - n) * hd + i];
    lin_apply(&q->att, h, n, sc, &ex);
    const float mx = sc[argmax(sc, 0, n)];
    float z = 0;
    for (int i = 0; i < n; i++) z += sc[i] = exp_f(sc[i] - mx);
    for (int i = 0; i < n; i++) for (int j = 0; j < hd; j++) x[j] += sc[i] / z * h[(size_t)i * hd + j];
    memcpy(x + hd, h + (size_t)(n - 1) * hd, (size_t)hd * sizeof(float));
    lin_apply(&q->d, y, 1, x + 2 * hd, &ex);
    gelu(x + 2 * hd, q->d.n);
    lin_apply(&q->out0, x, 1, o, &ex);
    gelu(o, q->out0.n);
    lin_apply(&q->out2, o, 1, &p, &ex);
    arena_reset(&m->ar, mk);
    return sigmoid_f(p);
}

/* ---- loading */
static uint32_t utf8_next(const char **s) {
    const uint8_t *p = (const uint8_t *)*s;
    uint32_t c = *p++;
    const int extra = c >= 0xf0 ? 3 : c >= 0xe0 ? 2 : c >= 0xc0 ? 1 : 0;
    if (extra) c &= 0x3fu >> extra;
    for (int i = 0; i < extra && (*p & 0xc0) == 0x80; i++) c = c << 6 | (*p++ & 0x3f);
    *s = (const char *)p;
    return c;
}
static int has_char(const char *s, uint32_t c) {
    while (s && *s) if (utf8_next(&s) == c) return 1;
    return 0;
}
/* a piece with a letter that only other languages own */
static int foreign(const Tzf *f, const char *const *own, int n, int lang, int id) {
    const char *p = id < f->npieces ? f->pieces[id] : "";
    while (*p) {
        const uint32_t c = utf8_next(&p);
        if (has_char(own[lang], c)) continue;
        for (int k = 0; k < n; k++) if (k != lang && has_char(own[k], c)) return 1;
    }
    return 0;
}

static void load_langs(AsrModel *m, Tzf *f) {
    const int shared = tzf_cfg(f, "shared", 0, 1 << 16), size = tzf_cfg(f, "lang_size", 0, 1 << 16), n = m->n_langs;
    const Tensor *t = tzf_need(f, "joiner.output_linear.weight");
    if (f->err) return;
    m->vocab = t->nd ? t->dims[0] : 0;
    if (shared + size == 0 || (int64_t)shared + (int64_t)n * size > m->vocab || m->vocab > m->emb_rows) { f->err = "model file has a tensor of unexpected shape"; return; }
    const int first_all = !tzf_has_cfg(f, "first_block_all") || tzf_cfg(f, "first_block_all", 0, 1);
    const char *own[256];
    char k[64];
    for (int i = 0; i < n; i++) { snprintf(k, sizeof k, "lang.%d.own", i); own[i] = tzf_text(f, k); }
    m->langs = calloc((size_t)n, sizeof *m->langs);
    for (int i = 0; i < n && !f->err; i++) {
        LangOut *l = &m->langs[i];
        l->ids = calloc((size_t)(shared + 2 * size), sizeof *l->ids);
        /* the shared block, English, and the language's own block */
        const int first = first_all || i == 0 ? shared + size : shared;
        for (int id = 0; id < first; id++) if (!foreign(f, own, n, i, id)) l->ids[l->n++] = id;
        for (int id = shared + i * size; i && id < shared + (i + 1) * size; id++) if (!foreign(f, own, n, i, id)) l->ids[l->n++] = id;
        if (l->n == 0 || l->ids[0] != 0) { f->err = "model file lacks the blank token"; return; }
        tzf_linear_rows(f, &l->out, "joiner.output_linear.weight", "joiner.output_linear.bias", l->ids, l->n, m->jd);
    }
}

void decoder_load(AsrModel *m, Tzf *f) {
    static const char *SHAPE = "model file has a tensor of unexpected shape";
    m->context = tzf_cfg(f, "context", 1, 16);
    m->n_langs = tzf_cfg(f, "n_langs", 1, 256);
    if (tzf_has_cfg(f, "dec_conv2_k") && tzf_cfg(f, "dec_conv2_k", 0, 16) > 1) { f->err = "this model's decoder is not supported"; return; }
    const Tensor *e = tzf_need(f, "decoder.embedding.weight"), *le = tzf_need(f, "lang_embed.weight");
    if (f->err) return;
    const int64_t d = e->nd >= 2 && e->dims[0] > 0 ? e->count / e->dims[0] : 0;
    if (d <= 0 || d % 4 || d > MAX_DIM || le->count < (int64_t)m->n_langs * m->d0) { f->err = SHAPE; return; }
    m->dec_dim = (int)d;
    m->emb_rows = e->dims[0];
    if (e->bits == 8 && e->row == d && e->group == d) {
        m->emb_q = bl_aligned((size_t)e->count);
        m->emb_s = bl_aligned((size_t)e->dims[0] * sizeof(float));
        for (int r = 0; r < e->dims[0]; r++) {
            m->emb_s[r] = tensor_scale(e, r, 0);
            for (int c = 0; c < d; c++) m->emb_q[(size_t)r * d + c] = (int8_t)tensor_code(e, r, c);
        }
    } else {
        m->emb_f = tzf_vec(f, "decoder.embedding.weight", 0);
    }
    m->lang_vec = tzf_vec(f, "lang_embed.weight", 0);
    m->dec_conv = tzf_vec(f, "decoder.conv.weight", d * 4 * m->context);
    if (tzf_find(f, "lang_dec.weight")) {
        m->lang_dec = tzf_vec(f, "lang_dec.weight", 0);
        if (tzf_find(f, "lang_dec.weight")->count < m->n_langs * d) { f->err = SHAPE; return; }
    }
    tzf_linear(f, &m->j_enc, "joiner.encoder_proj.weight", "joiner.encoder_proj.bias", 0, m->enc_dim);
    m->jd = m->j_enc.n;
    tzf_linear(f, &m->j_dec, "joiner.decoder_proj.weight", "joiner.decoder_proj.bias", m->jd, m->dec_dim);
    if (f->err) return;
    load_langs(m, f);
    if ((m->has_dur = tzf_find(f, "joiner.duration_linear.weight") != NULL)) {
        tzf_linear(f, &m->dur, "joiner.duration_linear.weight", "joiner.duration_linear.bias", 0, m->jd);
        if (!f->err && (m->dur.n < 2 || m->dur.n > 64)) f->err = SHAPE;
    }
    if (tzf_find(f, "decoder.lstm.weight_ih_l0") && !f->err) {
        Lstm *l = &m->lstm;
        const Tensor *b2 = tzf_need(f, "decoder.lstm.bias_hh_l0");
        if (!b2 || b2->count < 4 || b2->count % 4 || b2->count > 4 * MAX_DIM) { f->err = SHAPE; return; }
        const int h = (int)(b2->count / 4);
        tzf_linear(f, &l->ih, "decoder.lstm.weight_ih_l0", "decoder.lstm.bias_ih_l0", 4 * h, m->dec_dim);
        tzf_linear(f, &l->hh, "decoder.lstm.weight_hh_l0", "decoder.lstm.bias_hh_l0", 4 * h, h);
        tzf_linear(f, &l->proj, "decoder.lstm_proj.weight", NULL, m->dec_dim, h);
        l->gate = tzf_scalar(f, "decoder.lstm_gate_m.g");
        l->hidden = h;
        m->ih_rows = bl_aligned((size_t)IH_CACHE * 4 * h * sizeof(float));
        for (int i = 0; i < IH_CACHE; i++) m->ih_id[i] = -1;
    }
    Head *q = &m->head;
    if (tzf_find(f, "eou_head.e.0.weight") && !f->err) {
        tzf_linear(f, &q->e, "eou_head.e.0.weight", "eou_head.e.0.bias", 0, m->enc_dim);
        tzf_linear(f, &q->d, "eou_head.d.0.weight", "eou_head.d.0.bias", 0, m->dec_dim);
        tzf_linear(f, &q->out0, "eou_head.out.0.weight", "eou_head.out.0.bias", 0, 2 * q->e.n + q->d.n);
        tzf_linear(f, &q->out2, "eou_head.out.2.weight", "eou_head.out.2.bias", 1, q->out0.n);
        tzf_linear(f, &q->att, "eou_head.att.weight", "eou_head.att.bias", 1, q->e.n);
        q->pos = tzf_vec(f, "eou_head.pos", (int64_t)HEAD_K * q->e.n);
        q->on = f->err == NULL;
    }
}

void decoder_free(AsrModel *m) {
    for (int i = 0; m->langs && i < m->n_langs; i++) { lin_free(&m->langs[i].out); free(m->langs[i].ids); }
    free(m->langs);
    Linear *ls[] = {&m->j_enc, &m->j_dec, &m->dur, &m->lstm.ih, &m->lstm.hh, &m->lstm.proj, &m->head.e, &m->head.att, &m->head.d, &m->head.out0, &m->head.out2};
    for (size_t i = 0; i < sizeof ls / sizeof *ls; i++) lin_free(ls[i]);
    bl_aligned_free(m->emb_q); bl_aligned_free(m->emb_s); bl_aligned_free(m->emb_f); bl_aligned_free(m->dec_conv);
    bl_aligned_free(m->lang_vec); bl_aligned_free(m->lang_dec); bl_aligned_free(m->ih_rows); bl_aligned_free(m->head.pos);
}

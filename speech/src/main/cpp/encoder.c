/* Causal Zipformer2 encoder. Activations are rows of time x channels. The same weights run over a whole segment
 * (full context) or chunk by chunk with cached keys, values and convolution tails (live). */
#include <stdio.h>

#include "nn.h"

/* ---- row blocks over threads */
typedef struct { AsrModel *m; int t, per, grain; RowsFn f; void *ctx; } RowsJob;
static void rows_task(void *u, int i) {
    const RowsJob *j = u;
    Exec ex = {&j->m->task_ar[i], NULL};
    const int end = BL_MIN(j->t, (i + 1) * j->per);
    for (int r = i * j->per; r < end; r += j->grain) j->f(j->ctx, r, BL_MIN(end, r + j->grain), &ex);
}
void rows_run(AsrModel *m, int t, int grain, double work, RowsFn f, void *ctx) {
    const int threads = pool_threads(m->pool);
    if (threads == 1 || work < 100000 || t < 8) { /* one block; its products may still split over their outputs */
        Exec ex = {&m->ar, m->pool};
        for (int r = 0; r < t; r += grain) f(ctx, r, BL_MIN(t, r + grain), &ex);
        return;
    }
    const int tasks = BL_MIN(MAX_TASKS, threads * 2);
    RowsJob j = {m, t, BL_MAX(4, ((t + tasks - 1) / tasks + 3) / 4 * 4), grain, f, ctx};
    pool_run(m->pool, (t + j.per - 1) / j.per, rows_task, &j);
}

/* ---- small pieces */
typedef float v16 __attribute__((vector_size(64), aligned(4)));

/* softplus(v - shift) - 0.08 v - c */
static void swoosh(float *x, int n, float shift, float c) {
    for (int i = 0; i < n; i++) {
        const float v = x[i], u = v - shift, a = u < 0 ? -u : u;
        x[i] = (u > 0 ? u : 0) + ln_f(1.0f + exp_f(-a)) - 0.08f * v - c;
    }
}
static void swoosh_l(float *x, int n) { swoosh(x, n, 4.0f, 0.035f); }
static void swoosh_r(float *x, int n) { swoosh(x, n, 1.0f, 0.3132617f); }

static void add(float *restrict x, const float *restrict y, size_t n) { for (size_t i = 0; i < n; i++) x[i] += y[i]; }

static void norm_apply(const BiasNorm *b, float *x, int t) {
    const int d = b->d;
    for (int r = 0; r < t; r++, x += d) {
        float acc[16] = {0}, sum = 0;
        int i = 0;
        for (; i + 16 <= d; i += 16)
            for (int l = 0; l < 16; l++) { const float e = x[i + l] - b->bias[i + l]; acc[l] += e * e; }
        for (; i < d; i++) { const float e = x[i] - b->bias[i]; sum += e * e; }
        for (int l = 0; l < 16; l++) sum += acc[l];
        const float s = b->scale / sqrtf(sum / (float)d);
        for (i = 0; i < d; i++) x[i] *= s;
    }
}

typedef struct { const float *orig, *scale; const BiasNorm *norm; float *x; int d; } BypassJob;
static void bypass_rows(void *u, int r0, int r1, Exec *ex) {
    (void)ex;
    const BypassJob *j = u;
    const int d = j->d;
    if (j->norm) norm_apply(j->norm, j->x + (size_t)r0 * d, r1 - r0);
    for (int r = r0; r < r1; r++) {
        const float *restrict o = j->orig + (size_t)r * d, *restrict s = j->scale;
        float *restrict x = j->x + (size_t)r * d;
        for (int c = 0; c < d; c++) x[c] = o[c] + (x[c] - o[c]) * s[c];
    }
}
static void bypass(AsrModel *m, const float *orig, float *x, int t, int d, const float *scale, const BiasNorm *norm) {
    BypassJob j = {orig, scale, norm, x, d};
    rows_run(m, t, 64, 4.0 * t * d, bypass_rows, &j);
}

/* out[c] = init[c] + sum over taps of w[c] * x[c] */
static void taps(float *out, const float *init, int d, const float *const *w, const float *const *x, int n) {
    int c = 0;
    v16 a[4], u, v;
    for (; c + 64 <= d; c += 64) {
        memcpy(a, init + c, sizeof a);
        for (int i = 0; i < n; i++)
            for (int l = 0; l < 4; l++) {
                memcpy(&u, w[i] + c + l * 16, sizeof u);
                memcpy(&v, x[i] + c + l * 16, sizeof v);
                a[l] += u * v;
            }
        memcpy(out + c, a, sizeof a);
    }
    for (; c < d; c++) {
        float s = init[c];
        for (int i = 0; i < n; i++) s += w[i][c] * x[i][c];
        out[c] = s;
    }
}

/* cache ++ fresh; the last rows of it become the new cache. cache NULL: fresh itself */
static float *with_cache(AsrModel *m, float *cache, int left, float *fresh, int t, int d) {
    if (!cache || left == 0) return fresh;
    float *all = arena_f(&m->ar, (size_t)(left + t) * d);
    memcpy(all, cache, (size_t)left * d * sizeof(float));
    memcpy(all + (size_t)left * d, fresh, (size_t)t * d * sizeof(float));
    memcpy(cache, all + (size_t)t * d, (size_t)left * d * sizeof(float));
    return all;
}

/* ---- modules: each adds its output to x */
typedef struct { const Linear *in, *out; float *x; } FfJob;
static void ff_rows(void *u, int r0, int r1, Exec *ex) {
    const FfJob *j = u;
    const int d = j->in->k, h = j->in->n, r = r1 - r0;
    const ArenaMark mk = arena_mark(ex->ar);
    float *a = arena_f(ex->ar, (size_t)r * h), *o = arena_f(ex->ar, (size_t)r * d), *x = j->x + (size_t)r0 * d;
    lin_apply(j->in, x, r, a, ex);
    swoosh_l(a, r * h);
    lin_apply(j->out, a, r, o, ex);
    add(x, o, (size_t)r * d);
    arena_reset(ex->ar, mk);
}
static void ff_add(AsrModel *m, const Ff *f, float *x, int t) {
    FfJob j = {&f->in, &f->out, x};
    rows_run(m, t, 64, 2.0 * t * f->in.k * f->in.n, ff_rows, &j);
}

/* relative position encodings: an offset v against the frame, compressed logarithmically */
static void rel_pe(float v, int dim, float *out) {
    const float cl = sqrtf((float)dim), sign = signbit(v) ? -1.0f : 1.0f;
    const float xc = cl * sign * (logf(fabsf(v) + cl) - logf(cl));
    const float a = atanf(xc / ((float)dim / (2.0f * 3.14159265358979f)));
    for (int f = 0; f < dim / 2; f++) { out[2 * f] = cosf(a * (float)(f + 1)); out[2 * f + 1] = sinf(a * (float)(f + 1)); }
    out[dim - 1] = 1.0f;
}

typedef struct {
    const AttnWeights *a;
    const float *y, *k, *p;
    float *out, *scratch;
    size_t per;
    const uint8_t *masked;
    int t, left, w;
} AttnJob;
static void attn_head(void *u, int hh) {
    const AttnJob *j = u;
    const int t = j->t, tk = j->left + t, qd = j->a->qd, pd = j->a->pd, h = j->a->heads, qdim = h * qd, np = j->left + 2 * t - 1;
    float *qh = j->scratch + hh * j->per, *pt = qh + (size_t)t * qd, *sc = pt + (size_t)pd * np;
    float *out = j->out + (size_t)hh * t * tk;
    for (int i = 0; i < t; i++) memcpy(qh + (size_t)i * qd, j->y + (size_t)i * j->w + hh * qd, (size_t)qd * sizeof(float));
    gemm_strided(qh, t, qd, j->k + hh * qd, tk, qdim, 1, out, tk, sc);
    for (int n = 0; n < np; n++)
        for (int c = 0; c < pd; c++) pt[(size_t)c * np + n] = j->p[(size_t)n * h * pd + hh * pd + c];
    for (int i = 0; i < t; i++) {
        float *restrict row = out + (size_t)i * tk;
        for (int c = 0; c < pd; c++) {
            const float q = j->y[(size_t)i * j->w + 2 * qdim + hh * pd + c];
            const float *restrict v = pt + (size_t)c * np + (t - 1 - i);
            for (int l = 0; l < tk; l++) row[l] += q * v[l];
        }
        for (int l = 0; l < j->left; l++) if (j->masked[l]) row[l] = -1000.0f;
        float mx = row[0], sum = 0;
        for (int l = 1; l < tk; l++) mx = row[l] > mx ? row[l] : mx;
        for (int l = 0; l < tk; l++) row[l] = exp_f(row[l] - mx);
        for (int l = 0; l < tk; l++) sum += row[l];
        const float inv = 1.0f / sum;
        for (int l = 0; l < tk; l++) row[l] *= inv;
    }
}
/* heads x t x (left + t) */
static float *attn_weights(AsrModel *m, const AttnWeights *a, const float *x, int t, float *keys, int left, const uint8_t *masked, const float *pe) {
    const int qdim = a->heads * a->qd, tk = left + t, np = left + 2 * t - 1;
    Exec ex = {&m->ar, m->pool};
    float *out = arena_f(&m->ar, (size_t)a->heads * t * tk);
    const ArenaMark mk = arena_mark(&m->ar);
    float *y = arena_f(&m->ar, (size_t)t * a->in.n), *k = arena_f(&m->ar, (size_t)t * qdim), *p = arena_f(&m->ar, (size_t)np * a->pos.n);
    lin_apply(&a->in, x, t, y, &ex);
    for (int i = 0; i < t; i++) memcpy(k + (size_t)i * qdim, y + (size_t)i * a->in.n + qdim, (size_t)qdim * sizeof(float));
    k = with_cache(m, keys, left, k, t, qdim);
    lin_apply(&a->pos, pe, np, p, &ex);
    AttnJob j = {a, y, k, p, out, NULL, 0, masked, t, left, a->in.n};
    j.per = ((size_t)t * a->qd + (size_t)a->pd * np + gemm_strided_scratch(tk, a->qd) + 31) / 16 * 16;
    j.scratch = arena_f(&m->ar, j.per * a->heads);
    pool_run((double)a->heads * t * tk * (a->qd + a->pd) > 100000 ? m->pool : NULL, a->heads, attn_head, &j);
    arena_reset(&m->ar, mk);
    return out;
}

/* per head: weights (t x tk) times values (tk x heads * d) */
typedef struct { const float *w, *v; float *out, *scratch; size_t per; int heads, t, tk, d; } ValueJob;
static void value_head(void *u, int hh) {
    const ValueJob *j = u;
    const int vd = j->heads * j->d;
    gemm_strided(j->w + (size_t)hh * j->t * j->tk, j->t, j->tk, j->v + hh * j->d, j->d, 1, vd, j->out + hh * j->d, vd, j->scratch + hh * j->per);
}
static float *weighted(AsrModel *m, const float *w, int heads, int t, int tk, const float *v, int d) {
    ValueJob j = {w, v, arena_f(&m->ar, (size_t)t * heads * d), NULL, gemm_strided_scratch(d, tk), heads, t, tk, d};
    j.scratch = arena_f(&m->ar, j.per * heads);
    pool_run((double)heads * t * tk * d > 100000 ? m->pool : NULL, heads, value_head, &j);
    return j.out;
}

static void project_add(AsrModel *m, const Linear *l, const float *o, float *x, int t) {
    Exec ex = {&m->ar, m->pool};
    float *y = arena_f(&m->ar, (size_t)t * l->n);
    lin_apply(l, o, t, y, &ex);
    add(x, y, (size_t)t * l->n);
}

static void sa_add(AsrModel *m, const SelfAttn *s, float *x, int t, const float *w, int left, float *cache) {
    const ArenaMark mk = arena_mark(&m->ar);
    Exec ex = {&m->ar, m->pool};
    float *v = arena_f(&m->ar, (size_t)t * s->in.n);
    lin_apply(&s->in, x, t, v, &ex);
    v = with_cache(m, cache, left, v, t, s->in.n);
    project_add(m, &s->out, weighted(m, w, s->heads, t, left + t, v, s->in.n / s->heads), x, t);
    arena_reset(&m->ar, mk);
}

/* uses the first head of the attention weights */
static void nonlin_add(AsrModel *m, const Nonlin *n, float *x, int t, const float *w, int left, float *cache) {
    const ArenaMark mk = arena_mark(&m->ar);
    Exec ex = {&m->ar, m->pool};
    const int h = n->hid;
    float *z = arena_f(&m->ar, (size_t)t * 3 * h), *s = arena_f(&m->ar, (size_t)t * h);
    lin_apply(&n->in, x, t, z, &ex);
    for (int i = 0; i < t; i++) {
        const float *restrict r = z + (size_t)i * 3 * h;
        float *restrict o = s + (size_t)i * h;
        for (int c = 0; c < h; c++) o[c] = r[h + c] * tanh_f(r[c]);
    }
    s = with_cache(m, cache, left, s, t, h);
    float *o = weighted(m, w, 1, t, left + t, s, h);
    for (int i = 0; i < t; i++) {
        const float *restrict r = z + (size_t)i * 3 * h + 2 * h;
        float *restrict a = o + (size_t)i * h;
        for (int c = 0; c < h; c++) a[c] *= r[c];
    }
    project_add(m, &n->out, o, x, t);
    arena_reset(&m->ar, mk);
}

typedef struct { const Conv *c; float *x, *g; const float *pad; int t; } ConvJob;
static void conv_gate(void *u, int r0, int r1, Exec *ex) {
    const ConvJob *j = u;
    const int d = j->c->d, r = r1 - r0;
    const ArenaMark mk = arena_mark(ex->ar);
    float *z = arena_f(ex->ar, (size_t)r * 2 * d);
    lin_apply(&j->c->in, j->x + (size_t)r0 * d, r, z, ex);
    for (int i = 0; i < r; i++) {
        const float *restrict a = z + (size_t)i * 2 * d;
        float *restrict g = j->g + (size_t)(r0 + i) * d;
        for (int c = 0; c < d; c++) g[c] = a[c] * sigmoid_f(a[d + c]);
    }
    arena_reset(ex->ar, mk);
}
static void conv_rows(void *u, int r0, int r1, Exec *ex) {
    const ConvJob *j = u;
    const Conv *cv = j->c;
    const int d = cv->d, k = cv->k, lp = k / 2, t = j->t, r = r1 - r0;
    const ArenaMark mk = arena_mark(ex->ar);
    float *y = arena_f(ex->ar, (size_t)r * d), *o = arena_f(ex->ar, (size_t)r * d), b[MAX_DIM];
    const float *w[256], *v[256];
    for (int i = r0; i < r1; i++) {
        float *restrict a = y + (size_t)(i - r0) * d;
        for (int q = 0; q <= lp; q++) { w[q] = cv->causal_w + (size_t)q * d; v[q] = j->pad + (size_t)(i + q) * d; }
        taps(a, cv->causal_b, d, w, v, lp + 1);
        /* centred kernel inside this chunk, zeros outside, scaled near the edges */
        const int u0 = BL_MAX(0, lp - i), u1 = BL_MIN(k, t + lp - i);
        for (int q = u0; q < u1; q++) { w[q - u0] = cv->chunk_w + (size_t)q * d; v[q - u0] = j->g + (size_t)(i + q - lp) * d; }
        taps(b, cv->chunk_b, d, w, v, u1 - u0);
        const int le = t < k || i < k ? i : -1, re = t < k ? k - t + i : i >= t - k ? i - (t - k) : -1;
        if (le >= 0 || re >= 0) {
            float s[MAX_DIM];
            for (int c = 0; c < d; c++) s[c] = 1.0f;
            if (le >= 0) add(s, cv->scale + (size_t)le * d, (size_t)d);
            if (re >= 0) add(s, cv->scale + (size_t)(k + re) * d, (size_t)d);
            for (int c = 0; c < d; c++) a[c] += b[c] * s[c];
        } else {
            for (int c = 0; c < d; c++) a[c] += b[c];
        }
    }
    swoosh_r(y, r * d);
    lin_apply(&cv->out, y, r, o, ex);
    add(j->x + (size_t)r0 * d, o, (size_t)r * d);
    arena_reset(ex->ar, mk);
}
static void conv_add(AsrModel *m, const Conv *c, float *x, int t, float *cache) {
    const ArenaMark mk = arena_mark(&m->ar);
    const int d = c->d, lp = c->k / 2;
    float *pad = arena_fz(&m->ar, (size_t)(lp + t) * d);
    ConvJob j = {c, x, pad + (size_t)lp * d, pad, t};
    if (cache) memcpy(pad, cache, (size_t)lp * d * sizeof(float));
    rows_run(m, t, 64, 2.0 * t * d * d, conv_gate, &j);
    if (cache) memcpy(cache, pad + (size_t)t * d, (size_t)lp * d * sizeof(float));
    rows_run(m, t, 64, (double)t * d * (c->k * 2 + d), conv_rows, &j);
    arena_reset(&m->ar, mk);
}

static void layer_run(AsrModel *m, const Layer *l, float *x, int t, int d, LayerState *s, int left, const uint8_t *masked, const float *pe) {
    if (cancelled(m)) return;
    const ArenaMark mk = arena_mark(&m->ar);
    float *orig = arena_f(&m->ar, (size_t)t * d);
    memcpy(orig, x, (size_t)t * d * sizeof(float));
    const float *w = attn_weights(m, &l->attn, x, t, s ? s->key : NULL, left, masked, pe);
    ff_add(m, &l->ff[0], x, t);
    nonlin_add(m, &l->nonlin, x, t, w, left, s ? s->nonlin : NULL);
    sa_add(m, &l->sa[0], x, t, w, left, s ? s->val[0] : NULL);
    conv_add(m, &l->conv[0], x, t, s ? s->conv[0] : NULL);
    ff_add(m, &l->ff[1], x, t);
    bypass(m, orig, x, t, d, l->bypass_mid, NULL);
    sa_add(m, &l->sa[1], x, t, w, left, s ? s->val[1] : NULL);
    conv_add(m, &l->conv[1], x, t, s ? s->conv[1] : NULL);
    ff_add(m, &l->ff[2], x, t);
    bypass(m, orig, x, t, d, l->bypass, &l->norm);
    arena_reset(&m->ar, mk);
}

static void softmax(float *b, int n) {
    float mx = b[0], s = 0;
    for (int i = 1; i < n; i++) mx = BL_MAX(mx, b[i]);
    for (int i = 0; i < n; i++) s += b[i] = exp_f(b[i] - mx);
    for (int i = 0; i < n; i++) b[i] /= s;
}

/* weighted sum of ds consecutive rows, the last row repeated as padding */
static int downsample(const float *x, int t, int d, const float *w, int ds, float *out) {
    const int dt = (t + ds - 1) / ds;
    memset(out, 0, (size_t)dt * d * sizeof(float));
    for (int i = 0; i < dt; i++)
        for (int k = 0; k < ds; k++) {
            const float *restrict v = x + (size_t)BL_MIN(i * ds + k, t - 1) * d;
            float *restrict o = out + (size_t)i * d;
            for (int c = 0; c < d; c++) o[c] += w[k] * v[c];
        }
    return dt;
}

/* `processed`: 50 Hz frames already in the left context (live), for masking the slots before the audio began */
static void stack_run(AsrModel *m, const Stack *s, float *x, int t, LayerState *st, int left_full, int processed) {
    const ArenaMark mk = arena_mark(&m->ar);
    const int d = s->d, left = left_full / s->ds, dt = (t + s->ds - 1) / s->ds, np = left + 2 * dt - 1;
    uint8_t *masked = arena_alloc(&m->ar, (size_t)left + 1);
    for (int j = 0; j < left; j++) masked[j] = j * s->ds + processed < left_full;
    float *y = x, *pe = arena_f(&m->ar, (size_t)np * m->pos_dim);
    if (s->ds > 1) {
        y = arena_f(&m->ar, (size_t)dt * d);
        downsample(x, t, d, s->down, s->ds, y);
    }
    for (int i = 0; i < np; i++) rel_pe((float)(i - (left + dt - 1)), m->pos_dim, pe + (size_t)i * m->pos_dim);
    for (int l = 0; l < s->n; l++) layer_run(m, &s->layers[l], y, dt, d, st ? &st[l] : NULL, left, masked, pe);
    if (s->ds > 1)
        for (int i = 0; i < t; i++) {
            const float *restrict v = y + (size_t)(i / s->ds) * d, *restrict sc = s->combine;
            float *restrict o = x + (size_t)i * d;
            for (int c = 0; c < d; c++) o[c] += (v[c] - o[c]) * sc[c];
        }
    arena_reset(&m->ar, mk);
}

/* all stacks: x (t x d0, 50 Hz) -> (t / 2 x enc_dim, 25 Hz) */
static int encode(AsrModel *m, const float *x, int t, EncState *st, float **out) {
    float **outs = arena_alloc(&m->ar, (size_t)m->ns * sizeof *outs);
    const float *cur = x;
    int cd = m->d0;
    for (int s = 0; s < m->ns; s++) {
        const Stack *k = &m->stacks[s];
        const int c = BL_MIN(cd, k->d);
        float *y = outs[s] = arena_f(&m->ar, (size_t)t * k->d); /* channels cut or zero padded to this width */
        for (int i = 0; i < t; i++) {
            memcpy(y + (size_t)i * k->d, cur + (size_t)i * cd, (size_t)c * sizeof(float));
            memset(y + (size_t)i * k->d + c, 0, (size_t)(k->d - c) * sizeof(float));
        }
        stack_run(m, k, y, t, st ? st->st[s] : NULL, st ? m->left : 0, st ? st->processed : 0);
        cur = y;
        cd = k->d;
    }
    /* the last stack, then the extra channels of earlier, wider ones */
    const int od = m->enc_dim;
    float *full = arena_f(&m->ar, (size_t)t * od);
    int done = 0;
    for (int s = m->ns - 1; s >= 0; s--) {
        const int d = m->stacks[s].d;
        if (d <= done) continue;
        for (int i = 0; i < t; i++) memcpy(full + (size_t)i * od + done, outs[s] + (size_t)i * d + done, (size_t)(d - done) * sizeof(float));
        done = d;
    }
    *out = arena_f(&m->ar, (size_t)((t + m->out_ds - 1) / m->out_ds) * od);
    return downsample(full, t, od, m->out_down, m->out_ds, *out);
}

/* ---- front end: three 3x3 convolutions and a ConvNeXt block on time x frequency x channel images */
typedef struct { const Linear *l; const float *x; float *y; int f, fo, cin, st, sf, pf; } C2Job;
static void conv3_rows(void *u, int r0, int r1, Exec *ex) {
    const C2Job *j = u;
    const int cin = j->cin, kk = 9 * cin, n = j->l->n, rows = (r1 - r0) * j->fo;
    const ArenaMark mk = arena_mark(ex->ar);
    float *col = arena_f(ex->ar, (size_t)rows * kk), *d = col, *y = j->y + (size_t)r0 * j->fo * n;
    for (int i = r0; i < r1; i++)
        for (int q = 0; q < j->fo; q++)
            for (int a = 0; a < 3; a++)
                for (int b = 0; b < 3; b++, d += cin) {
                    const int ff = q * j->sf + b - j->pf;
                    if (ff < 0 || ff >= j->f) { for (int c = 0; c < cin; c++) d[c] = 0; continue; }
                    const float *s = j->x + ((size_t)(i * j->st + a) * j->f + ff) * cin;
                    for (int c = 0; c < cin; c++) d[c] = s[c];
                }
    lin_apply(j->l, col, rows, y, ex);
    swoosh_r(y, rows * n);
    arena_reset(ex->ar, mk);
}
static float *conv3(AsrModel *m, const Linear *l, const float *x, int *t, int *f, int cin, int st, int sf, int pf, int pad) {
    const int to = (*t - 3) / st + 1, fo = (*f + 2 * pf - 3) / sf + 1;
    float *y = arena_fz(&m->ar, (size_t)(to + 2 * pad) * fo * l->n);
    C2Job j = {l, x, y + (size_t)pad * fo * l->n, *f, fo, cin, st, sf, pf};
    rows_run(m, to, BL_MAX(1, 65536 / (fo * 9 * cin)), (double)to * fo * 9 * cin * l->n, conv3_rows, &j);
    *t = to;
    *f = fo;
    return y;
}
/* features (t x 80) -> ((t - 7) / 2 + 1) x 19 x 128 with `pad` zero rows before and after */
static float *front_convs(AsrModel *m, const float *feats, int *t, int pad) {
    int f = BINS;
    float *x = conv3(m, &m->embed.c0, feats, t, &f, 1, 1, 1, 1, 0);
    x = conv3(m, &m->embed.c1, x, t, &f, 8, 2, 2, 0, 0);
    return conv3(m, &m->embed.c2, x, t, &f, 32, 1, 2, 0, pad);
}

typedef struct { const Embed *e; const float *rows; float *z; } NextJob;
static void next_rows(void *u, int r0, int r1, Exec *ex) {
    const NextJob *j = u;
    const Embed *e = j->e;
    const int row = FW * C3, n = (r1 - r0) * FW;
    const ArenaMark mk = arena_mark(ex->ar);
    float *y = arena_f(ex->ar, (size_t)n * C3), *h = arena_f(ex->ar, (size_t)n * e->pw1.n), *z = j->z + (size_t)r0 * row;
    const float *w[49], *v[49];
    for (int i = r0; i < r1; i++)
        for (int f = 0; f < FW; f++) {
            int c = 0;
            for (int dt = 0; dt < 7; dt++)
                for (int df = BL_MAX(0, 3 - f); df < BL_MIN(7, FW + 3 - f); df++, c++) {
                    w[c] = e->dw_w + (size_t)(dt * 7 + df) * C3;
                    v[c] = j->rows + (size_t)(i + dt) * row + (f + df - 3) * C3;
                }
            taps(y + ((size_t)(i - r0) * FW + f) * C3, e->dw_b, C3, w, v, c);
        }
    lin_apply(&e->pw1, y, n, h, ex);
    swoosh_l(h, n * e->pw1.n);
    lin_apply(&e->pw2, h, n, z, ex);
    add(z, j->rows + (size_t)(3 + r0) * row, (size_t)(r1 - r0) * row);
    arena_reset(ex->ar, mk);
}
/* rows holds 3 rows of context on each side of t; returns t x d0 with the language vector added */
static float *front_finish(AsrModel *m, const float *rows, int t, int lang) {
    const Embed *e = &m->embed;
    Exec ex = {&m->ar, m->pool};
    float *z = arena_f(&m->ar, (size_t)t * FW * C3), *y = arena_f(&m->ar, (size_t)t * m->d0);
    NextJob j = {e, rows, z};
    rows_run(m, t, 4, (double)t * FW * 2 * C3 * e->pw1.n, next_rows, &j);
    lin_apply(&e->out, z, t, y, &ex);
    norm_apply(&e->norm, y, t);
    for (int i = 0; i < t; i++) add(y + (size_t)i * m->d0, m->lang_vec + (size_t)lang * m->d0, (size_t)m->d0);
    return y;
}

int encode_full(AsrModel *m, const float *feats, int t, int lang, float **out) {
    float *rows = front_convs(m, feats, &t, 3);
    const int te = encode(m, front_finish(m, rows, t, lang), t, NULL, out);
    return cancelled(m) ? 0 : te;
}

/* ---- live */
int stream_window(const AsrModel *m) { return 2 * m->chunk + 13; }

void enc_state_init(AsrModel *m, EncState *s) {
    s->processed = 0;
    s->embed_cache = bl_aligned((size_t)3 * FW * C3 * sizeof(float));
    s->st = calloc((size_t)m->ns, sizeof *s->st);
    for (int k = 0; k < m->ns; k++) {
        const Stack *q = &m->stacks[k];
        const size_t left = (size_t)(m->left / q->ds);
        s->st[k] = calloc((size_t)q->n, sizeof **s->st);
        for (int l = 0; l < q->n; l++) {
            const Layer *y = &q->layers[l];
            LayerState *z = &s->st[k][l];
            z->key = bl_aligned(left * y->attn.heads * y->attn.qd * sizeof(float));
            z->nonlin = bl_aligned(left * y->nonlin.hid * sizeof(float));
            for (int i = 0; i < 2; i++) {
                z->val[i] = bl_aligned(left * y->sa[i].in.n * sizeof(float));
                z->conv[i] = bl_aligned((size_t)(y->conv[i].k / 2) * q->d * sizeof(float));
            }
        }
    }
}
void enc_state_free(AsrModel *m, EncState *s) {
    for (int k = 0; s->st && k < m->ns; k++) {
        for (int l = 0; l < m->stacks[k].n; l++) {
            LayerState *z = &s->st[k][l];
            bl_aligned_free(z->key);
            bl_aligned_free(z->nonlin);
            for (int i = 0; i < 2; i++) { bl_aligned_free(z->val[i]); bl_aligned_free(z->conv[i]); }
        }
        free(s->st[k]);
    }
    free(s->st);
    bl_aligned_free(s->embed_cache);
}

int encode_chunk(AsrModel *m, EncState *s, const float *feats, int lang, float **out) {
    int tc = stream_window(m);
    const size_t row = FW * C3;
    float *x = front_convs(m, feats, &tc, 0);
    const int t = tc - 3;
    float *rows = arena_f(&m->ar, (size_t)(tc + 3) * row);
    memcpy(rows, s->embed_cache, 3 * row * sizeof(float));
    memcpy(rows + 3 * row, x, (size_t)tc * row * sizeof(float));
    float *e = front_finish(m, rows, t, lang);
    memcpy(s->embed_cache, rows + (size_t)t * row, 3 * row * sizeof(float));
    const int te = encode(m, e, t, s, out);
    s->processed += t;
    return te;
}

/* ---- loading */
static char *key(char *buf, const char *a, const char *b) { snprintf(buf, 160, "%s%s", a, b); return buf; }
static void lin(Tzf *f, Linear *l, const char *p, const char *name, int bias, int n, int k) {
    char w[160], b[160], q[160];
    key(q, p, name);
    tzf_linear(f, l, key(w, q, ".weight"), bias ? key(b, q, ".bias") : NULL, n, k);
}
static float *vec(Tzf *f, const char *p, const char *name, int64_t n) { char b[160]; return tzf_vec(f, key(b, p, name), n); }
/* rows x cols -> cols x rows */
static float *vec_t(Tzf *f, const char *p, const char *name, int rows, int cols) {
    float *v = vec(f, p, name, (int64_t)rows * cols), *t = bl_aligned((size_t)rows * cols * sizeof(float));
    for (int r = 0; r < rows; r++) for (int c = 0; c < cols; c++) t[(size_t)c * rows + r] = v[(size_t)r * cols + c];
    bl_aligned_free(v);
    return t;
}
static void load_norm(Tzf *f, BiasNorm *b, const char *p, int d) {
    char k[160];
    b->d = d;
    b->bias = vec(f, p, ".bias", d);
    b->scale = expf(tzf_scalar(f, key(k, p, ".log_scale")));
}
static void load_conv(Tzf *f, Conv *c, const char *layer, const char *name, int d, int k) {
    char p[160];
    key(p, layer, name);
    c->d = d;
    c->k = k;
    lin(f, &c->in, p, ".in_proj", 1, 2 * d, d);
    lin(f, &c->out, p, ".out_proj", 1, d, d);
    c->causal_w = vec_t(f, p, ".depthwise_conv.causal_conv.weight", d, k / 2 + 1);
    c->causal_b = vec(f, p, ".depthwise_conv.causal_conv.bias", d);
    c->chunk_w = vec_t(f, p, ".depthwise_conv.chunkwise_conv.weight", d, k);
    c->chunk_b = vec(f, p, ".depthwise_conv.chunkwise_conv.bias", d);
    /* 2 x channels x kernel -> 2 x kernel x channels */
    float *s = vec(f, p, ".depthwise_conv.chunkwise_conv_scale", (int64_t)2 * d * k);
    c->scale = bl_aligned((size_t)2 * d * k * sizeof(float));
    for (int h = 0; h < 2; h++)
        for (int i = 0; i < d; i++)
            for (int j = 0; j < k; j++) c->scale[((size_t)h * k + j) * d + i] = s[((size_t)h * d + i) * k + j];
    bl_aligned_free(s);
}

void encoder_load(AsrModel *m, Tzf *f) {
    m->ns = tzf_cfg(f, "n_stacks", 1, 16);
    m->pos_dim = tzf_cfg(f, "pos_dim", 2, 1024);
    m->stacks = calloc((size_t)m->ns, sizeof *m->stacks);
    char p[160], b[160];
    for (int s = 0; s < m->ns && !f->err; s++) {
        Stack *k = &m->stacks[s];
#define CFG(name, lo, hi) (snprintf(b, sizeof b, name ".%d", s), tzf_cfg(f, b, lo, hi))
        const int d = k->d = CFG("encoder_dim", 4, MAX_DIM);
        k->ds = CFG("downsampling_factor", 1, 64);
        const int layers = CFG("num_encoder_layers", 1, 64), heads = CFG("num_heads", 1, 64), qd = CFG("query_head_dim", 1, 1024);
        const int pd = CFG("pos_head_dim", 1, 1024), kernel = CFG("cnn_module_kernel", 1, 255), hid = 3 * d / 4;
#undef CFG
        k->layers = calloc((size_t)layers, sizeof *k->layers);
        for (int l = 0; l < layers && !f->err; l++) {
            Layer *y = &k->layers[l];
            k->n = l + 1;
            snprintf(p, sizeof p, "encoder.encoders.%d%s.layers.%d", s, k->ds == 1 ? "" : ".encoder", l);
            y->attn.heads = heads; y->attn.qd = qd; y->attn.pd = pd;
            lin(f, &y->attn.in, p, ".self_attn_weights.in_proj", 1, heads * (2 * qd + pd), d);
            lin(f, &y->attn.pos, p, ".self_attn_weights.linear_pos", 0, heads * pd, m->pos_dim);
            for (int i = 0; i < 3; i++) {
                char q[160];
                snprintf(q, sizeof q, "%.120s.feed_forward%d", p, i + 1);
                lin(f, &y->ff[i].in, q, ".in_proj", 1, 0, d);
                lin(f, &y->ff[i].out, q, ".out_proj", 1, d, y->ff[i].in.n);
            }
            y->nonlin.hid = hid;
            lin(f, &y->nonlin.in, p, ".nonlin_attention.in_proj", 1, 3 * hid, d);
            lin(f, &y->nonlin.out, p, ".nonlin_attention.out_proj", 1, d, hid);
            for (int i = 0; i < 2; i++) {
                char q[160];
                snprintf(q, sizeof q, "%.120s.self_attn%d", p, i + 1);
                y->sa[i].heads = heads;
                lin(f, &y->sa[i].in, q, ".in_proj", 1, 0, d);
                if (y->sa[i].in.n % heads && !f->err) f->err = "model file has a tensor of unexpected shape";
                lin(f, &y->sa[i].out, q, ".out_proj", 1, d, y->sa[i].in.n);
                load_conv(f, &y->conv[i], p, i ? ".conv_module2" : ".conv_module1", d, kernel);
            }
            load_norm(f, &y->norm, key(b, p, ".norm"), d);
            y->bypass = vec(f, p, ".bypass.bypass_scale", d);
            y->bypass_mid = vec(f, p, ".bypass_mid.bypass_scale", d);
        }
        if (k->ds > 1) {
            snprintf(b, sizeof b, "encoder.encoders.%d.downsample.bias", s);
            k->down = tzf_vec(f, b, k->ds);
            softmax(k->down, k->ds);
            snprintf(b, sizeof b, "encoder.encoders.%d.out_combiner.bypass_scale", s);
            k->combine = tzf_vec(f, b, d);
        }
        m->enc_dim = BL_MAX(m->enc_dim, d);
    }
    m->d0 = m->stacks[0].d;
    const Tensor *od = tzf_need(f, "encoder.downsample_output.bias");
    m->out_ds = od ? (int)od->count : 1;
    if (!f->err && (m->out_ds < 1 || m->out_ds > 64)) f->err = "model file has a tensor of unexpected shape";
    if (f->err) return;
    m->out_down = tzf_vec(f, "encoder.downsample_output.bias", 0);
    softmax(m->out_down, m->out_ds);
    Embed *e = &m->embed;
    /* convolutions as products over unfolded 3x3 patches, taps outermost */
    tzf_linear_swapped(f, &e->c0, "encoder_embed.conv.0.weight", "encoder_embed.conv.0.bias", 8, 1, 9);
    tzf_linear_swapped(f, &e->c1, "encoder_embed.conv.4.weight", "encoder_embed.conv.4.bias", 32, 8, 9);
    tzf_linear_swapped(f, &e->c2, "encoder_embed.conv.7.weight", "encoder_embed.conv.7.bias", C3, 32, 9);
    e->dw_w = vec_t(f, "encoder_embed.convnext", ".depthwise_conv.weight", C3, 49);
    e->dw_b = tzf_vec(f, "encoder_embed.convnext.depthwise_conv.bias", C3);
    lin(f, &e->pw1, "encoder_embed.convnext", ".pointwise_conv1", 1, 0, C3);
    lin(f, &e->pw2, "encoder_embed.convnext", ".pointwise_conv2", 1, C3, e->pw1.n);
    tzf_linear_swapped(f, &e->out, "encoder_embed.out.weight", "encoder_embed.out.bias", m->d0, C3, FW);
    load_norm(f, &e->norm, "encoder_embed.out_norm", m->d0);
}

void encoder_free(AsrModel *m) {
    for (int s = 0; m->stacks && s < m->ns; s++) {
        Stack *k = &m->stacks[s];
        for (int l = 0; k->layers && l < k->n; l++) {
            Layer *y = &k->layers[l];
            Linear *ls[] = {&y->attn.in, &y->attn.pos, &y->ff[0].in, &y->ff[0].out, &y->ff[1].in, &y->ff[1].out, &y->ff[2].in, &y->ff[2].out,
                            &y->nonlin.in, &y->nonlin.out, &y->sa[0].in, &y->sa[0].out, &y->sa[1].in, &y->sa[1].out,
                            &y->conv[0].in, &y->conv[0].out, &y->conv[1].in, &y->conv[1].out};
            for (size_t i = 0; i < sizeof ls / sizeof *ls; i++) lin_free(ls[i]);
            for (int i = 0; i < 2; i++) {
                Conv *c = &y->conv[i];
                bl_aligned_free(c->causal_w); bl_aligned_free(c->causal_b); bl_aligned_free(c->chunk_w);
                bl_aligned_free(c->chunk_b); bl_aligned_free(c->scale);
            }
            bl_aligned_free(y->norm.bias); bl_aligned_free(y->bypass); bl_aligned_free(y->bypass_mid);
        }
        free(k->layers);
        bl_aligned_free(k->down);
        bl_aligned_free(k->combine);
    }
    free(m->stacks);
    Embed *e = &m->embed;
    lin_free(&e->c0); lin_free(&e->c1); lin_free(&e->c2); lin_free(&e->pw1); lin_free(&e->pw2); lin_free(&e->out);
    bl_aligned_free(e->dw_w); bl_aligned_free(e->dw_b); bl_aligned_free(e->norm.bias);
    bl_aligned_free(m->out_down);
}

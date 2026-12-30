#include "mt.h"

#include <stdio.h>

#include "common.h"

#define HEADS 8
#define MAX_LAYERS 12
#define TYPE_F32 0x0404u
#define TYPE_INT8 0x4101u /* rows x cols codes, then the factor they were multiplied by */

typedef struct { const char *name; uint64_t type; const int32_t *shape; uint64_t dims; const uint8_t *data; uint64_t size; } Item;
typedef struct { Item *items; uint64_t n; int bad; char missing[64]; } File;

typedef struct { float *scale, *bias; } Norm;
typedef struct { Linear q, k, v, o; Norm norm; } Attention;
typedef struct { Linear w1, w2; Norm norm; } Feed;
typedef struct { Attention self; Feed ff; } EncLayer;
typedef struct { Linear w, wf; Norm norm; Attention ctx; Feed ff; } DecLayer;

struct Mt {
    int dim, vocab, enc_n, dec_n;
    int8_t *emb;
    float emb_scale;
    Linear out;
    EncLayer enc[MAX_LAYERS];
    DecLayer dec[MAX_LAYERS];
    Arena ar;
    Pool *pool;
    const volatile int32_t *cancel;
};

/* ---- file */
static const Item *find(File *f, const char *name) {
    for (uint64_t i = 0; i < f->n; i++) if (!strcmp(f->items[i].name, name)) return &f->items[i];
    if (!f->bad) snprintf(f->missing, sizeof f->missing, "%s", name);
    f->bad = 1;
    return NULL;
}
static int parse(File *f, const uint8_t *d, uint64_t len) {
    uint64_t head[2], o = 16;
    if (len < 16) return 0;
    memcpy(head, d, 16);
    f->n = head[1];
    if (head[0] != 1 || f->n > 4096 || o + 32 * f->n > len) return 0;
    f->items = calloc(f->n + 1, sizeof *f->items);
    if (!f->items) return 0;
    const uint64_t *h = (const uint64_t *)(d + 16); /* name length, type, dimensions, data length */
    o += 32 * f->n;
    for (uint64_t i = 0; i < f->n; i++) {
        const uint64_t l = h[4 * i];
        if (l == 0 || l > len - o || d[o + l - 1] != 0) return 0;
        f->items[i] = (Item){.name = (const char *)d + o, .type = h[4 * i + 1], .dims = h[4 * i + 2], .size = h[4 * i + 3]};
        o += l;
    }
    for (uint64_t i = 0; i < f->n; i++) {
        if (f->items[i].dims > 8 || 4 * f->items[i].dims > len - o) return 0;
        f->items[i].shape = (const int32_t *)(d + o);
        o += 4 * f->items[i].dims;
    }
    uint64_t pad;
    if (len - o < 8) return 0;
    memcpy(&pad, d + o, 8);
    o += 8;
    if (pad > len - o) return 0;
    o += pad;
    for (uint64_t i = 0; i < f->n; i++) {
        if (f->items[i].size > len - o) return 0;
        f->items[i].data = d + o;
        o += f->items[i].size;
    }
    return 1;
}
static int32_t dim(const Item *t, int i) { int32_t v; memcpy(&v, t->shape + i, 4); return v; }

static float *floats(File *f, const char *name, int n, int spare) {
    const Item *t = find(f, name);
    float *x = bl_aligned((size_t)(n + spare) * sizeof *x);
    if (t && t->type == TYPE_F32 && t->size >= (uint64_t)n * 4) memcpy(x, t->data, (size_t)n * 4);
    else if (!f->bad) { f->bad = 1; snprintf(f->missing, sizeof f->missing, "%s", name); }
    return x;
}

typedef struct { const int8_t *w; int rows, cols, each; float scale; } Codes;
/* The weights of layers are stored output by output, the other way round than their shape says; so either way one row of
 * the file is what one output needs. */
static int code_at(void *u, int out, int in) { const Codes *c = u; return c->w[(size_t)out * c->each + in]; }
static float scale_at(void *u, int out, int group) { (void)out; (void)group; return ((const Codes *)u)->scale; }

static int codes(File *f, const char *name, Codes *c) {
    const Item *t = find(f, name);
    if (!t) return 0;
    if (t->type != TYPE_INT8 || t->dims != 2 || dim(t, 0) <= 0 || dim(t, 1) <= 0 || t->size < (uint64_t)dim(t, 0) * (uint64_t)dim(t, 1) + 4) {
        f->bad = 1;
        snprintf(f->missing, sizeof f->missing, "%s", name);
        return 0;
    }
    *c = (Codes){.w = (const int8_t *)t->data, .rows = dim(t, 0), .cols = dim(t, 1)};
    float mult;
    memcpy(&mult, t->data + (size_t)c->rows * c->cols, 4);
    c->scale = 1.0f / mult;
    return 1;
}
/* y = x W + b with W (in x out) in the file */
static void linear(File *f, Linear *l, const char *prefix, const char *w, const char *b, int in, int out) {
    char name[96];
    Codes c;
    snprintf(name, sizeof name, "%s_%s", prefix, w);
    if (!codes(f, name, &c)) return;
    if (c.rows != in || (out && c.cols != out) || in % 64) {
        f->bad = 1;
        snprintf(f->missing, sizeof f->missing, "%.60s", name);
        return;
    }
    c.each = in;
    lin_init_quant(l, c.cols, in, 64, 0, 0, code_at, scale_at, &c);
    if (!b) return;
    snprintf(name, sizeof name, "%s_%s", prefix, b);
    l->b = floats(f, name, c.cols, 16);
}
static void norm(File *f, Norm *n, const char *prefix, int d) {
    char name[96];
    snprintf(name, sizeof name, "%s_ln_scale", prefix);
    n->scale = floats(f, name, d, 0);
    snprintf(name, sizeof name, "%s_ln_bias", prefix);
    n->bias = floats(f, name, d, 0);
}
static void attention(File *f, Attention *a, const char *p, int d) {
    char name[80];
    linear(f, &a->q, p, "Wq", "bq", d, d);
    linear(f, &a->k, p, "Wk", "bk", d, d);
    linear(f, &a->v, p, "Wv", "bv", d, d);
    linear(f, &a->o, p, "Wo", "bo", d, d);
    snprintf(name, sizeof name, "%s_Wo", p);
    norm(f, &a->norm, name, d);
}
static void feed(File *f, Feed *l, const char *p, int d) {
    char name[80];
    linear(f, &l->w1, p, "W1", "b1", d, 0);
    if (!f->bad) linear(f, &l->w2, p, "W2", "b2", l->w1.n, d);
    snprintf(name, sizeof name, "%s_ffn", p);
    norm(f, &l->norm, name, d);
}
static int layers(File *f, const char *side) {
    char name[64];
    int n = 0;
    for (;; n++) {
        snprintf(name, sizeof name, "%s_l%d_ffn_W1", side, n + 1);
        int here = 0;
        for (uint64_t i = 0; i < f->n && !here; i++) here = !strcmp(f->items[i].name, name);
        if (!here) return n;
    }
}

static void build(Mt *m, File *f) {
    Codes e;
    if (!codes(f, "Wemb", &e)) return;
    m->vocab = e.rows;
    m->dim = e.cols;
    m->enc_n = layers(f, "encoder");
    m->dec_n = layers(f, "decoder");
    if (m->dim % 64 || m->enc_n < 1 || m->enc_n > MAX_LAYERS || m->dec_n < 1 || m->dec_n > MAX_LAYERS) { f->bad = 1; return; }
    const size_t bytes = (size_t)e.rows * e.cols;
    m->emb = bl_aligned(bytes);
    memcpy(m->emb, e.w, bytes);
    m->emb_scale = e.scale;
    e.each = e.cols;
    lin_init_quant(&m->out, m->vocab, m->dim, 64, 0, 0, code_at, scale_at, &e);
    m->out.b = floats(f, "decoder_ff_logit_out_b", m->vocab, 16);
    char p[64];
    for (int i = 0; i < m->enc_n && !f->bad; i++) {
        snprintf(p, sizeof p, "encoder_l%d_self", i + 1);
        attention(f, &m->enc[i].self, p, m->dim);
        snprintf(p, sizeof p, "encoder_l%d_ffn", i + 1);
        feed(f, &m->enc[i].ff, p, m->dim);
    }
    for (int i = 0; i < m->dec_n && !f->bad; i++) {
        DecLayer *d = &m->dec[i];
        snprintf(p, sizeof p, "decoder_l%d_rnn", i + 1);
        linear(f, &d->w, p, "W", NULL, m->dim, m->dim);
        linear(f, &d->wf, p, "Wf", "bf", m->dim, m->dim);
        snprintf(p, sizeof p, "decoder_l%d_rnn_ffn", i + 1);
        norm(f, &d->norm, p, m->dim);
        snprintf(p, sizeof p, "decoder_l%d_context", i + 1);
        attention(f, &d->ctx, p, m->dim);
        snprintf(p, sizeof p, "decoder_l%d_ffn", i + 1);
        feed(f, &d->ff, p, m->dim);
    }
}

Mt *mt_load(const char *path, int threads, char *err, size_t errlen) {
    File f = {0};
    Mt *m = NULL;
    FILE *in = fopen(path, "rb");
    long len = -1;
    uint8_t *d = NULL;
    snprintf(err, errlen, "cannot read the translation model");
    if (!in) return NULL;
    if (!fseek(in, 0, SEEK_END)) len = ftell(in);
    if (len > 0 && len < 200000000 && !fseek(in, 0, SEEK_SET)) {
        d = bl_aligned((size_t)len);
        if (fread(d, 1, (size_t)len, in) == (size_t)len && parse(&f, d, (uint64_t)len)) {
            m = calloc(1, sizeof *m);
            if (m) build(m, &f);
            if (m && f.bad) {
                snprintf(err, errlen, "unsupported translation model: %s", f.missing);
                mt_free(m);
                m = NULL;
            }
        } else {
            snprintf(err, errlen, "damaged translation model");
        }
    }
    fclose(in);
    free(f.items);
    bl_aligned_free(d);
    if (m) m->pool = pool_new(threads);
    return m;
}

static void norm_free(Norm *n) { bl_aligned_free(n->scale); bl_aligned_free(n->bias); }
static void attention_free(Attention *a) { lin_free(&a->q); lin_free(&a->k); lin_free(&a->v); lin_free(&a->o); norm_free(&a->norm); }
static void feed_free(Feed *f) { lin_free(&f->w1); lin_free(&f->w2); norm_free(&f->norm); }
void mt_free(Mt *m) {
    if (!m) return;
    for (int i = 0; i < MAX_LAYERS; i++) {
        attention_free(&m->enc[i].self);
        feed_free(&m->enc[i].ff);
        lin_free(&m->dec[i].w);
        lin_free(&m->dec[i].wf);
        norm_free(&m->dec[i].norm);
        attention_free(&m->dec[i].ctx);
        feed_free(&m->dec[i].ff);
    }
    lin_free(&m->out);
    bl_aligned_free(m->emb);
    arena_free(&m->ar);
    pool_free(m->pool);
    free(m);
}
int mt_vocab(const Mt *m) { return m->vocab; }
void mt_set_cancel(Mt *m, const volatile int32_t *flag) { m->cancel = flag; }

/* ---- network */

/* id < 0: the empty word before the first */
static void embed(const Mt *m, int32_t id, int pos, float *x) {
    const int half = m->dim / 2;
    const float s = m->emb_scale * sqrtf((float)m->dim), step = logf(10000.0f) / ((float)half - 1.0f);
    const int8_t *e = id < 0 ? NULL : m->emb + (size_t)id * m->dim;
    for (int i = 0; i < m->dim; i++) x[i] = e ? (float)e[i] * s : 0;
    for (int i = 0; i < half; i++) {
        const float v = (float)pos * expf((float)i * -step);
        x[i] += sinf(v);
        x[half + i] += cosf(v);
    }
}

/* x = norm(x + y) */
static void add_norm(const Norm *n, float *x, const float *y, int rows, int d) {
    for (int r = 0; r < rows; r++, x += d, y += d) {
        float mean = 0, var = 0;
        for (int i = 0; i < d; i++) { x[i] += y[i]; mean += x[i]; }
        mean /= (float)d;
        for (int i = 0; i < d; i++) { const float t = x[i] - mean; var += t * t; }
        const float inv = 1.0f / sqrtf(var / (float)d + 1e-9f);
        for (int i = 0; i < d; i++) x[i] = (x[i] - mean) * inv * n->scale[i] + n->bias[i];
    }
}

/* queries come from x (rows x d), keys and values are ready (n x d) */
static void attend(const Attention *a, float *x, int rows, const float *k, const float *v, int n, int d, Exec *ex) {
    const ArenaMark mark = arena_mark(ex->ar);
    const int h = d / HEADS;
    float *q = arena_f(ex->ar, (size_t)rows * d), *y = arena_f(ex->ar, (size_t)rows * d), *o = arena_f(ex->ar, (size_t)rows * d);
    float *score = arena_f(ex->ar, (size_t)rows * n), *kk = arena_f(ex->ar, (size_t)rows * h), *scratch = arena_f(ex->ar, gemm_strided_scratch(n, h));
    const float scale = 1.0f / sqrtf((float)h);
    lin_apply(&a->q, x, rows, q, ex);
    for (int c = 0; c < HEADS; c++) {
        for (int r = 0; r < rows; r++) for (int i = 0; i < h; i++) kk[r * h + i] = q[(size_t)r * d + c * h + i] * scale;
        gemm_strided(kk, rows, h, k + c * h, n, d, 1, score, n, scratch);
        for (int r = 0; r < rows; r++) {
            float *s = score + (size_t)r * n, mx = s[0], sum = 0;
            for (int i = 1; i < n; i++) mx = BL_MAX(mx, s[i]);
            for (int i = 0; i < n; i++) { s[i] = exp_f(s[i] - mx); sum += s[i]; }
            float *t = y + (size_t)r * d + c * h;
            memset(t, 0, (size_t)h * sizeof *t);
            for (int i = 0; i < n; i++) {
                const float w = s[i] / sum;
                const float *vv = v + (size_t)i * d + c * h;
                for (int j = 0; j < h; j++) t[j] += w * vv[j];
            }
        }
    }
    lin_apply(&a->o, y, rows, o, ex);
    add_norm(&a->norm, x, o, rows, d);
    arena_reset(ex->ar, mark);
}

static void feed_forward(const Feed *f, float *x, int rows, int d, Exec *ex) {
    const ArenaMark mark = arena_mark(ex->ar);
    float *t = arena_f(ex->ar, (size_t)rows * f->w1.n), *y = arena_f(ex->ar, (size_t)rows * d);
    lin_apply(&f->w1, x, rows, t, ex);
    for (size_t i = 0; i < (size_t)rows * f->w1.n; i++) t[i] = t[i] > 0 ? t[i] : 0;
    lin_apply(&f->w2, t, rows, y, ex);
    add_norm(&f->norm, x, y, rows, d);
    arena_reset(ex->ar, mark);
}

static int cancelled(const Mt *m) { return m->cancel && *m->cancel; }

int mt_translate(Mt *m, const int32_t *src, int n, int reserved, int32_t *out, int max) {
    const int d = m->dim;
    Exec ex = {&m->ar, m->pool};
    const ArenaMark mark = arena_mark(&m->ar);
    int len = 0;
    if (n <= 0) return 0;
    float *x = arena_f(&m->ar, (size_t)n * d);
    for (int i = 0; i < n; i++) embed(m, src[i] >= 0 && src[i] < m->vocab ? src[i] : 1, i, x + (size_t)i * d);
    for (int i = 0; i < m->enc_n && !cancelled(m); i++) {
        const ArenaMark in = arena_mark(&m->ar);
        float *k = arena_f(&m->ar, (size_t)n * d), *v = arena_f(&m->ar, (size_t)n * d);
        lin_apply(&m->enc[i].self.k, x, n, k, &ex);
        lin_apply(&m->enc[i].self.v, x, n, v, &ex);
        attend(&m->enc[i].self, x, n, k, v, n, d, &ex);
        feed_forward(&m->enc[i].ff, x, n, d, &ex);
        arena_reset(&m->ar, in);
    }
    float *keys[MAX_LAYERS], *values[MAX_LAYERS], *cell[MAX_LAYERS];
    for (int i = 0; i < m->dec_n; i++) {
        keys[i] = arena_f(&m->ar, (size_t)n * d);
        values[i] = arena_f(&m->ar, (size_t)n * d);
        cell[i] = arena_fz(&m->ar, (size_t)d);
        lin_apply(&m->dec[i].ctx.k, x, n, keys[i], &ex);
        lin_apply(&m->dec[i].ctx.v, x, n, values[i], &ex);
    }
    float *y = arena_f(&m->ar, (size_t)d), *w = arena_f(&m->ar, (size_t)d), *g = arena_f(&m->ar, (size_t)d);
    float *logit = arena_f(&m->ar, (size_t)m->vocab + 16);
    int32_t last = -1;
    while (len < max && !cancelled(m)) {
        embed(m, last, len, y);
        for (int i = 0; i < m->dec_n; i++) {
            const DecLayer *l = &m->dec[i];
            lin_apply(&l->w, y, 1, w, &ex);
            lin_apply(&l->wf, y, 1, g, &ex);
            for (int j = 0; j < d; j++) {
                const float f = sigmoid_f(g[j]);
                cell[i][j] = f * cell[i][j] + (1.0f - f) * w[j];
                w[j] = cell[i][j] > 0 ? cell[i][j] : 0;
            }
            add_norm(&l->norm, y, w, 1, d);
            attend(&l->ctx, y, 1, keys[i], values[i], n, d, &ex);
            feed_forward(&l->ff, y, 1, d, &ex);
        }
        lin_apply(&m->out, y, 1, logit, &ex);
        int best = 0;
        for (int j = BL_MAX(1, reserved); j < m->vocab; j++) if (logit[j] > logit[best]) best = j;
        if (best == 0) break;
        out[len++] = last = best;
        /* Guard against degenerate greedy repetition loops (same 1..4-token n-gram 4 times in a row). */
        int looped = 0;
        for (int k = 1; k <= 4 && 4 * k <= len; k++) {
            int same = 1;
            for (int r = 1; r < 4 && same; r++)
                for (int j = 0; j < k && same; j++)
                    if (out[len - k + j] != out[len - (r + 1) * k + j]) same = 0;
            if (same) { len -= 3 * k; looped = 1; break; }
        }
        if (looped) break;
    }
    arena_reset(&m->ar, mark);
    return cancelled(m) ? -1 : len;
}

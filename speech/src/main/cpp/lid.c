/* Spoken language identification (TinyASR's tinylid): a small Whisper-style encoder, attention pooling, one softmax. */
#include <stdio.h>

#include "asr.h"
#include "common.h"
#include "tzf.h"

#define N_FFT 400
#define HOP 160
#define N_BINS 201
#define MAX_POS 1500
#define PI 3.14159265358979323846

typedef struct { float *a, *b; } Norm;
typedef struct { Norm n1, n2; Linear q, k, v, o, fc1, fc2; } Block;
struct Lid {
    int mels, d, heads, layers, langs;
    char **codes;
    Linear dft_re, dft_im, mel, conv1, conv2, head;
    float *pos, *pool, pool_b;
    Block *blocks;
    Norm out, norm;
    Arena ar;
    Pool *workers;
};

typedef struct { const uint8_t *b; size_t n, p; int bad; } Rd;
static const uint8_t *take(Rd *r, size_t n) {
    if (r->bad || n > r->n - r->p) { r->bad = 1; return NULL; }
    r->p += n;
    return r->b + r->p - n;
}
static uint32_t u8(Rd *r) { const uint8_t *p = take(r, 1); return p ? *p : 0; }
static uint32_t u32(Rd *r) { uint32_t v = 0; const uint8_t *p = take(r, 4); if (p) memcpy(&v, p, 4); return v; }

typedef struct { const uint8_t *q, *s; int cols, group; } Codes;
static int code(void *u, int r, int c) {
    const Codes *w = u;
    const size_t i = (size_t)r * w->cols + c;
    return (i & 1 ? w->q[i / 2] >> 4 : w->q[i / 2] & 15) - 8;
}
static float scale(void *u, int r, int g) {
    const Codes *w = u;
    uint16_t h;
    memcpy(&h, w->s + 2 * ((size_t)r * (w->cols / w->group) + g), 2);
    return half_to_float(h);
}
/* a tensor: f32, or 4-bit with a half-float scale per group */
static float *values(Rd *r, int rows, int cols, Linear *keep) {
    const uint32_t kind = u8(r), rr = u32(r), cc = u32(r);
    const size_t n = (size_t)rows * cols;
    float *v = NULL;
    if (rr != (uint32_t)rows || cc != (uint32_t)cols || kind > 1) r->bad = 1;
    if (kind == 1) {
        Codes w = {.cols = cols, .group = (int)u32(r)};
        if (w.group <= 0 || n % (size_t)w.group || n % 2 || cols % w.group) { r->bad = 1; }
        else {
            w.s = take(r, n / (size_t)w.group * 2);
            w.q = take(r, n / 2);
            if (w.s && w.q) {
                if (keep && w.group % 16 == 0) { lin_init_quant(keep, rows, cols, w.group, 1, 0, code, scale, &w); return NULL; }
                v = bl_aligned(n * sizeof(float));
                for (int i = 0; i < rows; i++) for (int c = 0; c < cols; c++) v[(size_t)i * cols + c] = (float)code(&w, i, c) * scale(&w, i, c / w.group);
            }
        }
    } else {
        const uint8_t *p = r->bad ? NULL : take(r, n * 4);
        if (p) { v = bl_aligned(n * sizeof(float)); memcpy(v, p, n * 4); }
    }
    if (!v) v = bl_aligned(BL_MAX(r->bad ? 1 : n, 1) * sizeof(float));
    if (keep && !r->bad) { lin_init_f32(keep, v, rows, cols); bl_aligned_free(v); return NULL; }
    if (keep) { bl_aligned_free(v); return NULL; }
    return v;
}
static float *vec(Rd *r, int n) { return values(r, n, 1, NULL); }
static void linear(Rd *r, Linear *l, int rows, int cols, int bias) {
    values(r, rows, cols, l);
    if (bias) l->b = vec(r, rows);
}

Lid *lid_load(const uint8_t *data, size_t len, int threads, char *err, size_t err_len) {
    Rd r = {data, len, 0, 0};
    Lid *l = calloc(1, sizeof *l);
    const uint8_t *mg = take(&r, 4);
    if (!mg || memcmp(mg, "TLID", 4) || u32(&r) != 1) r.bad = 1;
    l->mels = (int)u32(&r); l->d = (int)u32(&r); l->heads = (int)u32(&r); l->layers = (int)u32(&r); l->langs = (int)u32(&r);
    if (l->mels < 1 || l->mels > 1024 || l->d < 4 || l->d > 4096 || l->d % 2 || l->heads < 1 || l->heads > 64 || l->d % l->heads ||
        l->layers < 0 || l->layers > 64 || l->langs < 1 || l->langs > 4096) r.bad = 1;
    if (r.bad) l->layers = l->langs = 0;
    int ffn[64] = {0};
    for (int i = 0; i < l->layers; i++) { ffn[i] = (int)u32(&r); if (ffn[i] < 1 || ffn[i] > 65536) r.bad = 1; }
    l->codes = calloc((size_t)l->langs + 1, sizeof *l->codes);
    for (int i = 0; i < l->langs; i++) {
        const uint32_t n = u8(&r);
        const uint8_t *p = take(&r, n);
        l->codes[i] = calloc(n + 1, 1);
        for (uint32_t c = 0; p && c < n; c++) l->codes[i][c] = p[c] ? (char)p[c] : ',';
    }
    l->blocks = calloc((size_t)l->layers + 1, sizeof *l->blocks);
    if (!r.bad) {
        const int d = l->d;
        const uint8_t *m = take(&r, (size_t)l->mels * N_BINS * 4);
        if (m) {
            float *f = bl_aligned((size_t)l->mels * N_BINS * 4), *w = bl_aligned((size_t)2 * N_BINS * N_FFT * sizeof(float));
            memcpy(f, m, (size_t)l->mels * N_BINS * 4);
            lin_init_f32(&l->mel, f, l->mels, N_BINS);
            for (int k = 0; k < N_BINS; k++)
                for (int i = 0; i < N_FFT; i++) { /* windowed transform as two products: few frames, no FFT needed */
                    const double hann = 0.5 - 0.5 * cos(2 * PI * i / N_FFT), a = -2 * PI * ((long)k * i % N_FFT) / N_FFT;
                    w[(size_t)k * N_FFT + i] = (float)(hann * cos(a));
                    w[(size_t)(N_BINS + k) * N_FFT + i] = (float)(hann * sin(a));
                }
            lin_init_f32(&l->dft_re, w, N_BINS, N_FFT);
            lin_init_f32(&l->dft_im, w + (size_t)N_BINS * N_FFT, N_BINS, N_FFT);
            bl_aligned_free(f);
            bl_aligned_free(w);
        }
        linear(&r, &l->conv1, d, l->mels * 3, 1);
        linear(&r, &l->conv2, d, d * 3, 1);
        for (int i = 0; i < l->layers && !r.bad; i++) {
            Block *b = &l->blocks[i];
            b->n1.a = vec(&r, d); b->n1.b = vec(&r, d);
            linear(&r, &b->q, d, d, 1); linear(&r, &b->k, d, d, 0); linear(&r, &b->v, d, d, 1);
            linear(&r, &b->o, d, d, 1);
            b->n2.a = vec(&r, d); b->n2.b = vec(&r, d);
            linear(&r, &b->fc1, ffn[i], d, 1); linear(&r, &b->fc2, d, ffn[i], 1);
        }
        if (!r.bad) {
            l->out.a = vec(&r, d); l->out.b = vec(&r, d);
            l->pool = values(&r, 1, d, NULL);
            float *b = vec(&r, 1);
            l->pool_b = b[0];
            bl_aligned_free(b);
            l->norm.a = vec(&r, d); l->norm.b = vec(&r, d);
            linear(&r, &l->head, l->langs, d, 1);
        }
    }
    if (r.bad || r.p != len) {
        if (err && err_len) snprintf(err, err_len, "language detection model is damaged or of another version");
        lid_free(l);
        return NULL;
    }
    l->pos = bl_aligned((size_t)MAX_POS * l->d * sizeof(float));
    const int half = l->d / 2;
    for (int t = 0; t < MAX_POS; t++)
        for (int i = 0; i < half; i++) {
            const double a = t * exp(-log(10000.0) / (half - 1) * i);
            l->pos[(size_t)t * l->d + i] = (float)sin(a);
            l->pos[(size_t)t * l->d + half + i] = (float)cos(a);
        }
    l->workers = pool_new(BL_MIN(threads, 8));
    return l;
}

void lid_free(Lid *l) {
    if (!l) return;
    for (int i = 0; l->codes && i < l->langs; i++) free(l->codes[i]);
    free(l->codes);
    for (int i = 0; l->blocks && i < l->layers; i++) {
        Block *b = &l->blocks[i];
        lin_free(&b->q); lin_free(&b->k); lin_free(&b->v); lin_free(&b->o); lin_free(&b->fc1); lin_free(&b->fc2);
        bl_aligned_free(b->n1.a); bl_aligned_free(b->n1.b); bl_aligned_free(b->n2.a); bl_aligned_free(b->n2.b);
    }
    free(l->blocks);
    lin_free(&l->dft_re); lin_free(&l->dft_im); lin_free(&l->mel); lin_free(&l->conv1); lin_free(&l->conv2); lin_free(&l->head);
    bl_aligned_free(l->pos); bl_aligned_free(l->pool); bl_aligned_free(l->out.a); bl_aligned_free(l->out.b);
    bl_aligned_free(l->norm.a); bl_aligned_free(l->norm.b);
    pool_free(l->workers);
    arena_free(&l->ar);
    free(l);
}
int lid_count(const Lid *l) { return l->langs; }
const char *lid_language(const Lid *l, int i) { return i >= 0 && i < l->langs ? l->codes[i] : ""; }

static void gelu(float *x, int n) { for (int i = 0; i < n; i++) x[i] = 0.5f * x[i] * (1.0f + erff(x[i] * 0.70710678f)); }
static void layer_norm(float *x, int t, int d, const Norm *n) {
    for (int r = 0; r < t; r++, x += d) {
        float m = 0, v = 0;
        for (int i = 0; i < d; i++) m += x[i];
        m /= (float)d;
        for (int i = 0; i < d; i++) v += (x[i] - m) * (x[i] - m);
        const float s = 1.0f / sqrtf(v / (float)d + 1e-5f);
        for (int i = 0; i < d; i++) x[i] = (x[i] - m) * s * n->a[i] + n->b[i];
    }
}
static void softmax(float *x, int n) {
    float m = x[0], s = 0;
    for (int i = 1; i < n; i++) m = x[i] > m ? x[i] : m;
    for (int i = 0; i < n; i++) x[i] = exp_f(x[i] - m);
    for (int i = 0; i < n; i++) s += x[i];
    for (int i = 0; i < n; i++) x[i] /= s;
}
/* width-3 convolution as a product: rows of [channel][tap] */
static float *conv(Lid *l, const Linear *w, const float *x, int frames, int ch, int out, int stride, Exec *ex) {
    float *col = arena_fz(&l->ar, (size_t)out * ch * 3), *y = arena_f(&l->ar, (size_t)out * w->n);
    for (int t = 0; t < out; t++)
        for (int j = 0; j < 3; j++) {
            const int s = t * stride + j - 1;
            if (s < 0 || s >= frames) continue;
            for (int c = 0; c < ch; c++) col[((size_t)t * ch + c) * 3 + j] = x[(size_t)s * ch + c];
        }
    lin_apply(w, col, out, y, ex);
    gelu(y, out * w->n);
    return y;
}

typedef struct { const float *q, *k, *v; float *out, *scratch; size_t per; int t, d, dh; } HeadJob;
static void head_task(void *u, int h) {
    const HeadJob *j = u;
    const int t = j->t, dh = j->dh, d = j->d;
    float *q = j->scratch + (size_t)h * j->per, *att = q + (size_t)t * dh, *sc = att + (size_t)t * t;
    const float s = 1.0f / sqrtf((float)dh);
    for (int i = 0; i < t; i++) for (int c = 0; c < dh; c++) q[(size_t)i * dh + c] = j->q[(size_t)i * d + h * dh + c] * s;
    gemm_strided(q, t, dh, j->k + h * dh, t, d, 1, att, t, sc);
    for (int i = 0; i < t; i++) softmax(att + (size_t)i * t, t);
    gemm_strided(att, t, t, j->v + h * dh, dh, 1, d, j->out + h * dh, d, sc);
}

static float *log_mel(Lid *l, const float *x, int n, int frames, Exec *ex) {
    float *win = arena_f(&l->ar, (size_t)frames * N_FFT), *re = arena_f(&l->ar, (size_t)frames * N_BINS);
    float *im = arena_f(&l->ar, (size_t)frames * N_BINS), *mel = arena_f(&l->ar, (size_t)frames * l->mels), mx = -1e30f;
    for (int t = 0; t < frames; t++)
        for (int k = 0; k < N_FFT; k++) {
            int i = t * HOP - N_FFT / 2 + k;
            if (i < 0) i = -i;
            if (i > n - 1) i = 2 * (n - 1) - i;
            win[(size_t)t * N_FFT + k] = x[BL_MAX(0, BL_MIN(i, n - 1))];
        }
    lin_apply(&l->dft_re, win, frames, re, ex);
    lin_apply(&l->dft_im, win, frames, im, ex);
    for (int i = 0; i < frames * N_BINS; i++) re[i] = re[i] * re[i] + im[i] * im[i];
    lin_apply(&l->mel, re, frames, mel, ex);
    for (int i = 0; i < frames * l->mels; i++) { mel[i] = log10f(BL_MAX(mel[i], 1e-10f)); mx = BL_MAX(mx, mel[i]); }
    for (int i = 0; i < frames * l->mels; i++) mel[i] = (BL_MAX(mel[i], mx - 8.0f) + 4.0f) / 4.0f;
    return mel;
}

void lid_predict(Lid *l, const float *pcm, int n, float *probs) {
    const ArenaMark mk = arena_mark(&l->ar);
    Exec ex = {&l->ar, l->workers};
    n = BL_MIN(n, MAX_POS * 2 * HOP);
    const int d = l->d, t = BL_MAX(1, (n + 2 * HOP - 1) / (2 * HOP)), len = t * 2 * HOP;
    float *x = arena_fz(&l->ar, (size_t)len);
    memcpy(x, pcm, (size_t)n * sizeof(float));
    const float *mel = log_mel(l, x, len, 2 * t, &ex);
    float *h = conv(l, &l->conv1, mel, 2 * t, l->mels, 2 * t, 1, &ex);
    h = conv(l, &l->conv2, h, 2 * t, d, t, 2, &ex);
    for (int i = 0; i < t * d; i++) h[i] += l->pos[i];
    const size_t td = (size_t)t * d;
    for (int i = 0; i < l->layers; i++) {
        const Block *b = &l->blocks[i];
        const ArenaMark m2 = arena_mark(&l->ar);
        float *y = arena_f(&l->ar, td), *q = arena_f(&l->ar, td), *k = arena_f(&l->ar, td), *v = arena_f(&l->ar, td), *c = arena_f(&l->ar, td);
        memcpy(y, h, td * sizeof(float));
        layer_norm(y, t, d, &b->n1);
        lin_apply(&b->q, y, t, q, &ex); lin_apply(&b->k, y, t, k, &ex); lin_apply(&b->v, y, t, v, &ex);
        HeadJob j = {q, k, v, c, NULL, 0, t, d, d / l->heads};
        j.per = (size_t)t * j.dh + (size_t)t * t + BL_MAX(gemm_strided_scratch(t, j.dh), gemm_strided_scratch(j.dh, t));
        j.scratch = arena_f(&l->ar, j.per * l->heads);
        pool_run(l->workers, l->heads, head_task, &j);
        lin_apply(&b->o, c, t, y, &ex);
        for (size_t e = 0; e < td; e++) h[e] += y[e];
        memcpy(y, h, td * sizeof(float));
        layer_norm(y, t, d, &b->n2);
        float *f = arena_f(&l->ar, (size_t)t * b->fc1.n);
        lin_apply(&b->fc1, y, t, f, &ex);
        gelu(f, t * b->fc1.n);
        lin_apply(&b->fc2, f, t, y, &ex);
        for (size_t e = 0; e < td; e++) h[e] += y[e];
        arena_reset(&l->ar, m2);
    }
    layer_norm(h, t, d, &l->out);
    const int valid = BL_MAX(1, BL_MIN(t, n / (2 * HOP))); /* frames that saw real audio */
    float *s = arena_f(&l->ar, (size_t)valid), *p = arena_fz(&l->ar, (size_t)d);
    for (int i = 0; i < valid; i++) {
        s[i] = l->pool_b;
        for (int c = 0; c < d; c++) s[i] += h[(size_t)i * d + c] * l->pool[c];
    }
    softmax(s, valid);
    for (int i = 0; i < valid; i++) for (int c = 0; c < d; c++) p[c] += s[i] * h[(size_t)i * d + c];
    layer_norm(p, 1, d, &l->norm);
    lin_apply(&l->head, p, 1, probs, &ex);
    softmax(probs, l->langs);
    arena_reset(&l->ar, mk);
}

/* Silero VAD v5/v6 (16 kHz): speech probability of each 512-sample chunk. Weights come straight from the ONNX file. */
#include <stdio.h>

#include "asr.h"
#include "common.h"

#define H 128
#define CTX 64
#define CHUNK 512

struct Vad { Linear basis, conv[4], ih, hh; float *out_w, out_b; };
struct VadState { float h[H], c[H], ctx[CTX]; Arena ar; };

/* ---- the few protobuf bits needed to find tensors by name */
typedef struct { const uint8_t *p, *e; } Span;
typedef struct { uint64_t num, val; int type; Span s; } Field;
static int varint(Span *s, uint64_t *v) {
    *v = 0;
    for (int sh = 0; sh < 64 && s->p < s->e; sh += 7) {
        const uint8_t c = *s->p++;
        *v |= (uint64_t)(c & 127) << sh;
        if (!(c & 128)) return 1;
    }
    return 0;
}
static int next(Span *s, Field *f) {
    uint64_t key, n;
    if (s->p >= s->e || !varint(s, &key)) return 0;
    f->num = key >> 3;
    f->type = (int)(key & 7);
    switch (f->type) {
        case 0: return varint(s, &f->val);
        case 1: n = 8; break;
        case 5: n = 4; break;
        case 2: if (!varint(s, &n)) return 0; break;
        default: return 0;
    }
    if (n > (uint64_t)(s->e - s->p)) return 0;
    f->s = (Span){s->p, s->p + n};
    s->p += n;
    return 1;
}
static int same(Span s, const char *name) { return (size_t)(s.e - s.p) == strlen(name) && memcmp(s.p, name, strlen(name)) == 0; }

/* f32 tensor payload; `name` NULL: any */
static int tensor(Span t, const char *name, Span *raw) {
    Field f;
    int ok = name == NULL, type = 0;
    Span r = {0};
    while (next(&t, &f)) {
        if (f.num == 2 && f.type == 0) type = (int)f.val;
        else if (f.num == 8 && f.type == 2 && name) ok = same(f.s, name);
        else if ((f.num == 9 || f.num == 4) && f.type == 2) r = f.s;
    }
    if (!ok || type != 1 || r.p == NULL) return 0;
    *raw = r;
    return 1;
}
static int find(Span g, const char *name, Span *raw, int depth) {
    Field f;
    if (depth > 8) return 0;
    while (next(&g, &f)) {
        if (f.type != 2) continue;
        if (f.num == 5 && tensor(f.s, name, raw)) return 1;
        if (f.num != 1) continue;
        Span node = f.s, val = {0};
        Field a, b;
        int out = 0;
        while (next(&node, &a)) {
            if (a.type != 2) continue;
            if (a.num == 2) out |= same(a.s, name);
            if (a.num != 5) continue;
            Span at = a.s;
            while (next(&at, &b)) {
                if (b.type != 2) continue;
                if (b.num == 5) tensor(b.s, NULL, &val);
                if (b.num == 6 && find(b.s, name, raw, depth + 1)) return 1;
            }
        }
        if (out && val.p) { *raw = val; return 1; }
    }
    return 0;
}

typedef struct { Span graph; const char *pfx; int bad; } Src;
static float *weight(Src *s, const char *name, int n) {
    char key[128];
    Span raw;
    float *v = bl_aligned((size_t)n * sizeof(float));
    snprintf(key, sizeof key, "%s%s", s->pfx, name);
    if (!find(s->graph, key, &raw, 0) || raw.e - raw.p != (ptrdiff_t)n * 4) { s->bad = 1; return v; }
    memcpy(v, raw.p, (size_t)n * 4);
    return v;
}
static void linear(Src *s, Linear *l, const char *w, const char *b, int n, int k) {
    float *v = weight(s, w, n * k);
    lin_init_f32(l, v, n, k);
    bl_aligned_free(v);
    if (b) l->b = weight(s, b, n);
}

Vad *vad_load(const uint8_t *onnx, size_t len, char *err, size_t err_len) {
    Span file = {onnx, onnx + len}, probe;
    Field f;
    Src s = {0};
    while (next(&file, &f)) if (f.num == 7 && f.type == 2) s.graph = f.s;
    s.pfx = "16k/";
    if (!s.graph.p || !find(s.graph, "16k/stft.forward_basis_buffer", &probe, 0)) s.pfx = "If_0_then_branch__Inline_0__";
    Vad *v = calloc(1, sizeof *v);
    static const int dims[4][2] = {{129, 128}, {128, 64}, {64, 64}, {64, 128}};
    linear(&s, &v->basis, "stft.forward_basis_buffer", NULL, 258, 256);
    for (int i = 0; i < 4; i++) {
        char w[64], b[64];
        snprintf(w, sizeof w, "encoder.%d.reparam_conv.weight", i);
        snprintf(b, sizeof b, "encoder.%d.reparam_conv.bias", i);
        linear(&s, &v->conv[i], w, b, dims[i][1], dims[i][0] * 3);
    }
    linear(&s, &v->ih, "decoder.rnn.weight_ih", "decoder.rnn.bias_ih", 4 * H, H);
    linear(&s, &v->hh, "decoder.rnn.weight_hh", "decoder.rnn.bias_hh", 4 * H, H);
    v->out_w = weight(&s, "decoder.decoder.2.weight", H);
    float *b = weight(&s, "decoder.decoder.2.bias", 1);
    v->out_b = b[0];
    bl_aligned_free(b);
    if (s.bad) {
        if (err && err_len) snprintf(err, err_len, "voice detection model is not Silero VAD v5 or v6");
        vad_free(v);
        return NULL;
    }
    return v;
}
void vad_free(Vad *v) {
    if (!v) return;
    lin_free(&v->basis); lin_free(&v->ih); lin_free(&v->hh);
    for (int i = 0; i < 4; i++) lin_free(&v->conv[i]);
    bl_aligned_free(v->out_w);
    free(v);
}
VadState *vad_state_new(void) { return calloc(1, sizeof(VadState)); }
void vad_state_free(VadState *s) { if (s) { arena_free(&s->ar); free(s); } }

float vad_chunk(const Vad *v, VadState *st, const float *x) {
    const ArenaMark mark = arena_mark(&st->ar);
    Exec ex = {&st->ar, NULL};
    enum { N = CTX + CHUNK, T = (N + 64 - 256) / 128 + 1 };
    float a[N + 64];
    memcpy(a, st->ctx, sizeof st->ctx);
    memcpy(a + CTX, x, CHUNK * sizeof(float));
    for (int i = 0; i < 64; i++) a[N + i] = a[N - 2 - i];
    memcpy(st->ctx, x + CHUNK - CTX, sizeof st->ctx);
    float *fr = arena_f(&st->ar, T * 256), *sp = arena_f(&st->ar, T * 258), *h = arena_f(&st->ar, T * 129);
    for (int i = 0; i < T; i++) memcpy(fr + i * 256, a + i * 128, 256 * sizeof(float));
    lin_apply(&v->basis, fr, T, sp, &ex);
    for (int i = 0; i < T; i++)
        for (int k = 0; k < 129; k++) { const float *r = sp + i * 258; h[i * 129 + k] = sqrtf(r[k] * r[k] + r[129 + k] * r[129 + k]); }
    static const int stride[4] = {1, 2, 2, 1};
    int t = T, ch = 129;
    for (int i = 0; i < 4; i++) {
        const int to = (t - 1) / stride[i] + 1, n = v->conv[i].n;
        float *col = arena_fz(&st->ar, (size_t)to * ch * 3), *y = arena_f(&st->ar, (size_t)to * n);
        for (int o = 0; o < to; o++)
            for (int j = 0; j < 3; j++) {
                const int src = o * stride[i] + j - 1;
                if (src < 0 || src >= t) continue;
                for (int c = 0; c < ch; c++) col[(size_t)o * ch * 3 + c * 3 + j] = h[(size_t)src * ch + c];
            }
        lin_apply(&v->conv[i], col, to, y, &ex);
        for (int c = 0; c < to * n; c++) y[c] = BL_MAX(y[c], 0.0f);
        h = y; t = to; ch = n;
    }
    float gi[4 * H], gh[4 * H], z = v->out_b;
    lin_apply(&v->ih, h, 1, gi, &ex);
    lin_apply(&v->hh, st->h, 1, gh, &ex);
    for (int j = 0; j < H; j++) {
        const float i = sigmoid_f(gi[j] + gh[j]), f = sigmoid_f(gi[H + j] + gh[H + j]);
        const float g = tanh_f(gi[2 * H + j] + gh[2 * H + j]), o = sigmoid_f(gi[3 * H + j] + gh[3 * H + j]);
        st->c[j] = f * st->c[j] + i * g;
        st->h[j] = o * tanh_f(st->c[j]);
        z += BL_MAX(st->h[j], 0.0f) * v->out_w[j];
    }
    arena_reset(&st->ar, mark);
    return sigmoid_f(z);
}

#include <stdio.h>
#if defined(__linux__)
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

#include "tzf.h"

static const char *TRUNC = "model file is truncated", *BAD = "model file is corrupted", *MISSING = "model file lacks a tensor",
                  *SHAPE = "model file has a tensor of unexpected shape", *SETTING = "model file lacks a setting or has it out of range",
                  *MEM = "out of memory";

typedef struct { const uint8_t *b; size_t n, p; const char *err; } Cur;
static const uint8_t *take(Cur *c, size_t n) {
    if (c->err || n > c->n - c->p) { if (!c->err) c->err = TRUNC; return NULL; }
    const uint8_t *r = c->b + c->p;
    c->p += n;
    return r;
}
static uint32_t u8(Cur *c) { const uint8_t *p = take(c, 1); return p ? p[0] : 0; }
static uint32_t u16(Cur *c) { const uint8_t *p = take(c, 2); return p ? p[0] | p[1] << 8 : 0; }
static uint32_t u32(Cur *c) { uint32_t v = 0; const uint8_t *p = take(c, 4); if (p) memcpy(&v, p, 4); return v; }
static char *str(Cur *c) {
    const uint32_t n = u16(c);
    const uint8_t *p = take(c, n);
    char *s = calloc(n + 1, 1);
    if (!s) c->err = MEM;
    else if (p) memcpy(s, p, n);
    return s;
}
static void align4(Cur *c) { take(c, (4 - c->p % 4) % 4); }
/* a table of `n` records of at least `min` bytes each must fit in what is left */
static uint32_t count(Cur *c, size_t min) {
    const uint32_t n = u32(c);
    if (!c->err && n > (c->n - c->p) / min) c->err = BAD;
    return c->err ? 0 : n;
}

/* Mapped where possible, so the raw file never sits in the heap next to the converted weights. */
static int read_file(Tzf *f, const char *path) {
#if defined(__linux__)
    const int fd = open(path, O_RDONLY | O_CLOEXEC);
    struct stat st;
    if (fd < 0) { f->err = "cannot open the model file"; return 0; }
    if (fstat(fd, &st) == 0 && st.st_size > 0) {
        void *p = mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
        if (p != MAP_FAILED) { f->data = p; f->len = (size_t)st.st_size; f->mapped = 1; }
    }
    close(fd);
#else
    FILE *fp = fopen(path, "rb");
    if (!fp) { f->err = "cannot open the model file"; return 0; }
    fseek(fp, 0, SEEK_END);
    const long len = ftell(fp);
    fseek(fp, 0, SEEK_SET);
    f->data = len > 0 ? malloc((size_t)len) : NULL;
    if (f->data) f->len = fread(f->data, 1, (size_t)len, fp);
    fclose(fp);
    if (f->len != (size_t)len) f->len = 0;
#endif
    if (!f->data || !f->len) { f->err = "cannot read the model file"; return 0; }
    return 1;
}

int tzf_open(Tzf *f, const char *path) {
    memset(f, 0, sizeof *f);
    if (!read_file(f, path)) return 0;
    Cur c = {f->data, f->len, 0, NULL};
    const uint8_t *mg = take(&c, 4);
    if (!mg || memcmp(mg, "TZF", 3) != 0 || mg[3] < '3' || mg[3] > '7') { f->err = "not a supported TinyASR model file"; return 0; }
    uint32_t n = count(&c, 6);
    f->cfg = calloc(n + 1, sizeof *f->cfg);
    for (uint32_t i = 0; i < n && !c.err; i++, f->ncfg++) { f->cfg[i].key = str(&c); f->cfg[i].val = (int32_t)u32(&c); }
    n = count(&c, 4);
    f->text = calloc(n + 1, sizeof *f->text);
    for (uint32_t i = 0; i < n && !c.err; i++, f->ntext++) { f->text[i].key = str(&c); f->text[i].val = str(&c); }
    n = count(&c, 4);
    f->t = calloc(n + 1, sizeof *f->t);
    for (uint32_t i = 0; i < n && !c.err; i++) {
        Tensor *t = &f->t[f->nt++];
        t->name = str(&c);
        const int integer = u8(&c) == 1;
        t->nd = (int)u8(&c);
        if (t->nd > 8) { c.err = BAD; break; }
        t->count = 1;
        for (int d = 0; d < t->nd; d++) {
            const uint32_t v = u32(&c);
            if (v > 1u << 24 || (t->count *= v) > (int64_t)1 << 31) { c.err = BAD; break; }
            t->dims[d] = (int)v;
        }
        if (c.err) break;
        if (!integer) {
            align4(&c);
            t->raw = take(&c, (size_t)t->count * 4);
            continue;
        }
        t->bits = (int)u8(&c);
        const uint32_t g = u32(&c);
        t->half = u8(&c) == 1;
        if (t->nd == 0 || t->count == 0 || g == 0 || g > 1u << 24 || (t->bits != 4 && t->bits != 8)) { c.err = BAD; break; }
        t->group = (int)g;
        align4(&c);
        const int64_t cols = t->count / t->dims[0], row = (cols + g - 1) / g * g, total = row * t->dims[0];
        if (total > (int64_t)1 << 32) { c.err = BAD; break; }
        t->row = (int)row;
        t->raw = take(&c, (size_t)(t->bits == 8 ? total : (total + 1) / 2));
        align4(&c);
        t->scale = take(&c, (size_t)(total / g) * (t->half ? 2 : 4));
    }
    n = count(&c, 2);
    f->pieces = calloc(n + 1, sizeof *f->pieces);
    for (uint32_t i = 0; i < n && !c.err; i++, f->npieces++) f->pieces[i] = str(&c);
    f->err = c.err;
    return f->err == NULL;
}

void tzf_drop_weights(Tzf *f) {
#if defined(__linux__)
    if (f->data) munmap(f->data, f->len);
#else
    free(f->data);
#endif
    f->data = NULL;
    for (int i = 0; i < f->nt; i++) free(f->t[i].name);
    free(f->t);
    f->t = NULL;
    f->nt = 0;
}
void tzf_close(Tzf *f) {
    tzf_drop_weights(f);
    for (int i = 0; f->cfg && i < f->ncfg; i++) free(f->cfg[i].key);
    for (int i = 0; f->text && i < f->ntext; i++) { free(f->text[i].key); free(f->text[i].val); }
    for (int i = 0; f->pieces && i < f->npieces; i++) free(f->pieces[i]);
    free(f->cfg); free(f->text); free(f->pieces);
    memset(f, 0, sizeof *f);
}

static void fail(Tzf *f, const char *e) { if (!f->err) f->err = e; }

int tzf_has_cfg(const Tzf *f, const char *key) {
    for (int i = 0; i < f->ncfg; i++) if (strcmp(f->cfg[i].key, key) == 0) return 1;
    return 0;
}
int tzf_cfg(Tzf *f, const char *key, int lo, int hi) {
    for (int i = 0; i < f->ncfg; i++)
        if (strcmp(f->cfg[i].key, key) == 0) {
            if (f->cfg[i].val >= lo && f->cfg[i].val <= hi) return f->cfg[i].val;
            break;
        }
    fail(f, SETTING);
    return lo;
}
const char *tzf_text(const Tzf *f, const char *key) {
    for (int i = 0; i < f->ntext; i++) if (strcmp(f->text[i].key, key) == 0) return f->text[i].val;
    return NULL;
}
const Tensor *tzf_find(const Tzf *f, const char *name) {
    for (int i = 0; i < f->nt; i++) if (strcmp(f->t[i].name, name) == 0) return &f->t[i];
    return NULL;
}
const Tensor *tzf_need(Tzf *f, const char *name) {
    const Tensor *t = tzf_find(f, name);
    if (!t) fail(f, MISSING);
    return t;
}

int tensor_code(const Tensor *t, int r, int c) {
    const size_t i = (size_t)r * t->row + c;
    if (t->bits == 8) return (int8_t)t->raw[i];
    return (i & 1 ? t->raw[i / 2] >> 4 : t->raw[i / 2] & 15) - 8;
}

float half_to_float(uint16_t h) {
    const uint32_t s = (uint32_t)(h >> 15) << 31;
    const int e = h >> 10 & 31;
    const uint32_t m = h & 1023;
    if (e == 0) { const float v = (float)m * 5.9604644775390625e-8f; return s ? -v : v; }
    return bits_f(e == 31 ? s | 0x7f800000u | m << 13 : s | (uint32_t)(e + 112) << 23 | m << 13);
}
float tensor_scale(const Tensor *t, int r, int g) {
    const size_t i = (size_t)r * (t->row / t->group) + g;
    if (t->half) { uint16_t h; memcpy(&h, t->scale + 2 * i, 2); return half_to_float(h); }
    float v;
    memcpy(&v, t->scale + 4 * i, 4);
    return v;
}

static float *values(const Tensor *t) {
    float *v = bl_aligned((size_t)BL_MAX(t->count, 1) * sizeof(float));
    if (t->bits == 0) { memcpy(v, t->raw, (size_t)t->count * 4); return v; }
    const int k = (int)(t->count / t->dims[0]);
    for (int r = 0; r < t->dims[0]; r++)
        for (int c = 0; c < k; c++) v[(size_t)r * k + c] = (float)tensor_code(t, r, c) * tensor_scale(t, r, c / t->group);
    return v;
}

float *tzf_vec(Tzf *f, const char *name, int64_t n) {
    const Tensor *t = tzf_need(f, name);
    if (t && n && t->count != n) { fail(f, SHAPE); t = NULL; }
    return t ? values(t) : bl_aligned((size_t)BL_MAX(n, 1) * sizeof(float));
}
float tzf_scalar(Tzf *f, const char *name) {
    float *v = tzf_vec(f, name, 1), r = v[0];
    bl_aligned_free(v);
    if (!isfinite(r)) fail(f, BAD);
    return r;
}

/* A view of a tensor's rows and columns in another order. */
typedef struct { const Tensor *t; int inner, outer; const int32_t *rows; } View;
static int col(const View *v, int c) { return v->inner ? (c % v->inner) * v->outer + c / v->inner : c; }
static int row(const View *v, int r) { return v->rows ? v->rows[r] : r; }
static int view_code(void *u, int r, int c) { const View *v = u; return tensor_code(v->t, row(v, r), col(v, c)); }
static float view_scale(void *u, int r, int g) { const View *v = u; return tensor_scale(v->t, row(v, r), g); }

static void load(Tzf *f, Linear *l, const char *weight, const char *bias, int n, int k, View v) {
    memset(l, 0, sizeof *l);
    const Tensor *t = v.t = tzf_need(f, weight);
    const int rows = v.rows ? n : (t && t->nd > 0 ? t->dims[0] : 0);
    if (t && (rows <= 0 || (n && rows != n) || k <= 0 || t->count != (int64_t)t->dims[0] * k)) { fail(f, SHAPE); t = NULL; }
    if (t) {
        for (int i = 0; v.rows && i < n; i++) if (v.rows[i] < 0 || v.rows[i] >= t->dims[0]) { fail(f, SHAPE); t = NULL; break; }
    }
    if (!t) { l->n = BL_MAX(n, 1); l->k = BL_MAX(k, 1); return; }
    const int one_group = t->group == k; /* reordered columns stay inside their group */
    if (t->bits && t->row == k && t->group % 16 == 0 && (one_group || !v.inner)) {
        const int fine = t->bits == 8 && one_group && k >= 512 && !v.rows;
        lin_init_quant(l, rows, k, t->group, t->bits == 4, fine, view_code, view_scale, &v);
    } else {
        float *all = values(t), *w = bl_aligned((size_t)rows * k * sizeof(float));
        for (int r = 0; r < rows; r++)
            for (int c = 0; c < k; c++) w[(size_t)r * k + c] = all[(size_t)row(&v, r) * k + col(&v, c)];
        lin_init_f32(l, w, rows, k);
        bl_aligned_free(w);
        bl_aligned_free(all);
    }
    if (bias && v.rows) {
        float *b = tzf_vec(f, bias, t->dims[0]);
        l->b = bl_aligned((size_t)rows * sizeof(float));
        for (int r = 0; r < rows; r++) l->b[r] = b[v.rows[r]];
        bl_aligned_free(b);
    } else if (bias) {
        l->b = tzf_vec(f, bias, rows);
    }
}

void tzf_linear(Tzf *f, Linear *l, const char *weight, const char *bias, int n, int k) {
    load(f, l, weight, bias, n, k, (View){0});
}
void tzf_linear_swapped(Tzf *f, Linear *l, const char *weight, const char *bias, int n, int inner, int outer) {
    load(f, l, weight, bias, n, inner * outer, (View){.inner = inner, .outer = outer});
}
void tzf_linear_rows(Tzf *f, Linear *l, const char *weight, const char *bias, const int32_t *rows, int n, int k) {
    load(f, l, weight, bias, n, k, (View){.rows = rows});
}

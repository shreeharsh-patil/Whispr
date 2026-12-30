#include "common.h"
#if defined(__aarch64__)
#include <arm_neon.h>
#if defined(__linux__)
#include <sys/auxv.h>
#endif
#elif defined(__SSE2__)
#include <emmintrin.h>
#endif

#define NR 16
#define FINE_MAX 4096

/* ---- f32 panels: rows of a (stride lda) against one k-major panel of 16 outputs, added to `init` */
#if defined(__aarch64__)
#define EACH4(M) M(0) M(1) M(2) M(3)
#define EACH1(M) M(0)
#define F_ACC(r) float32x4_t c##r##0 = i0, c##r##1 = i1, c##r##2 = i2, c##r##3 = i3;
#define F_ROW(r) const float32x4_t x##r = vld1q_f32(a + (size_t)(r) * lda + i);
#define F_ONE(r) const float32x4_t x##r = vdupq_n_f32(a[(size_t)(r) * lda + i]);
#define F_MLA(r, n) c##r##0 = vfmaq_laneq_f32(c##r##0, w0, x##r, n); c##r##1 = vfmaq_laneq_f32(c##r##1, w1, x##r, n); \
                    c##r##2 = vfmaq_laneq_f32(c##r##2, w2, x##r, n); c##r##3 = vfmaq_laneq_f32(c##r##3, w3, x##r, n);
#define F_L0(r) F_MLA(r, 0)
#define F_L1(r) F_MLA(r, 1)
#define F_L2(r) F_MLA(r, 2)
#define F_L3(r) F_MLA(r, 3)
#define F_OUT(r) vst1q_f32(out + (r) * NR, c##r##0); vst1q_f32(out + (r) * NR + 4, c##r##1); \
                 vst1q_f32(out + (r) * NR + 8, c##r##2); vst1q_f32(out + (r) * NR + 12, c##r##3);
#define F_W const float32x4_t w0 = vld1q_f32(p), w1 = vld1q_f32(p + 4), w2 = vld1q_f32(p + 8), w3 = vld1q_f32(p + 12); p += NR;
#define F_BODY(EACH)                                                                              \
    EACH(F_ACC)                                                                                   \
    int i = 0;                                                                                    \
    for (; i + 4 <= k; i += 4) {                                                                  \
        EACH(F_ROW)                                                                               \
        { F_W EACH(F_L0) } { F_W EACH(F_L1) } { F_W EACH(F_L2) } { F_W EACH(F_L3) }               \
    }                                                                                             \
    for (; i < k; i++) { EACH(F_ONE) F_W EACH(F_L0) }                                             \
    EACH(F_OUT)
void f32_kernel_generic(const float *a, int lda, int rows, int k, const float *p, const float *init, float *out) {
    const float32x4_t i0 = vld1q_f32(init), i1 = vld1q_f32(init + 4), i2 = vld1q_f32(init + 8), i3 = vld1q_f32(init + 12);
    if (rows == 4) { F_BODY(EACH4) return; }
    const float *p0 = p;
    for (int r = 0; r < rows; r++, a += lda, out += NR) { p = p0; F_BODY(EACH1) }
}
#else
void f32_kernel_generic(const float *a, int lda, int rows, int k, const float *p0, const float *init, float *out) {
    for (int r = 0; r < rows; r++, a += lda, out += NR) {
        const float *restrict p = p0;
        float acc[NR];
        memcpy(acc, init, sizeof acc);
        for (int i = 0; i < k; i++, p += NR) for (int l = 0; l < NR; l++) acc[l] += p[l] * a[i];
        memcpy(out, acc, sizeof acc);
    }
}
#endif

typedef struct { QuantKernel quant; F32Kernel f32; const char *name; } Kernels;
static const Kernels *kernels(void);

static void f32_panel(const float *a, int m, int k, const float *p, const float *bias, int cols, float *out, int ldo) {
    const F32Kernel kern = kernels()->f32;
    float init[NR] = {0}, t[4 * NR];
    if (bias) memcpy(init, bias, (size_t)cols * sizeof(float));
    for (int r = 0, n; r < m; r += n) {
        n = m - r >= 4 ? 4 : 1;
        kern(a + (size_t)r * k, k, n, k, p, init, t);
        for (int i = 0; i < n; i++) memcpy(out + (size_t)(r + i) * ldo, t + i * NR, (size_t)cols * sizeof(float));
    }
}

size_t gemm_strided_scratch(int n, int k) { return (size_t)((n + NR - 1) / NR) * NR * (size_t)k; }

void gemm_strided(const float *a, int m, int k, const float *b, int n, int rs, int cs, float *out, int ldo,
                  float *scratch) {
    for (int j0 = 0; j0 < n; j0 += NR) {
        const int cols = BL_MIN(NR, n - j0);
        for (int p = 0; p < k; p++) {
            float *d = scratch + (size_t)p * NR;
            for (int l = 0; l < cols; l++) d[l] = b[(size_t)(j0 + l) * rs + (size_t)p * cs];
            for (int l = cols; l < NR; l++) d[l] = 0;
        }
        f32_panel(a, m, k, scratch, NULL, cols, out + j0, ldo);
    }
}

/* ---- integer kernels */

void quant_kernel_generic(const int8_t *a, const float *sa, int rows, const uint8_t *w0, const float *sw, int k,
                          int group, int int4, float *out) {
    const int ng = k / group;
    for (int r = 0; r < rows; r++, a += k, sa += ng, out += 8) {
        const uint8_t *w = w0;
        for (int o = 0; o < 8; o++) out[o] = 0;
        for (int c = 0; c < ng; c++) {
#if defined(__aarch64__)
            /* ARMv8.0: widening multiplies, pairwise sums */
            int32x4_t s0 = vdupq_n_s32(0), s1 = vdupq_n_s32(0);
#define STEP(acc, v, x4)                                                                 \
    do {                                                                                 \
        int32_t t_; memcpy(&t_, (x4), 4);                                                \
        const int8x16_t x_ = vreinterpretq_s8_s32(vdupq_n_s32(t_)), v_ = (v);            \
        acc = vaddq_s32(acc, vpaddq_s32(vpaddlq_s16(vmull_s8(vget_low_s8(v_), vget_low_s8(x_))), \
                                        vpaddlq_s16(vmull_high_s8(v_, x_))));            \
    } while (0)
            for (int kk = c * group; kk < (c + 1) * group; kk += int4 ? 8 : 4, w += 32) {
                const int8x16_t v0 = vld1q_s8((const int8_t *)w), v1 = vld1q_s8((const int8_t *)w + 16);
                if (int4) {
                    const int8x16_t hi = vdupq_n_s8((int8_t)0xf0);
                    STEP(s0, vshlq_n_s8(v0, 4), a + kk); STEP(s1, vshlq_n_s8(v1, 4), a + kk);
                    STEP(s0, vandq_s8(v0, hi), a + kk + 4); STEP(s1, vandq_s8(v1, hi), a + kk + 4);
                } else {
                    STEP(s0, v0, a + kk); STEP(s1, v1, a + kk);
                }
            }
            int32_t d[8];
            vst1q_s32(d, s0); vst1q_s32(d + 4, s1);
#else
            int32_t d[8] = {0};
            for (int kk = c * group; kk < (c + 1) * group; kk += int4 ? 8 : 4, w += 32)
                for (int o = 0; o < 8; o++)
                    for (int l = 0; l < 4; l++) {
                        const uint8_t b = w[o * 4 + l];
                        if (int4) d[o] += a[kk + l] * (int8_t)(uint8_t)(b << 4) + a[kk + 4 + l] * (int8_t)(b & 0xf0);
                        else d[o] += a[kk + l] * (int8_t)b;
                    }
#endif
            for (int o = 0; o < 8; o++) out[o] += (float)d[o] * (sw[8 * c + o] * sa[c]);
        }
    }
}

static const Kernels *kernels(void) {
    static const Kernels base = {quant_kernel_generic, f32_kernel_generic,
#if defined(__aarch64__)
                                 "neon"
#else
                                 "portable"
#endif
    };
    static const Kernels *chosen; /* the same value whichever thread sets it */
    const Kernels *k = __atomic_load_n(&chosen, __ATOMIC_ACQUIRE);
    if (k) return k;
    k = &base;
#if defined(__aarch64__) && defined(BL_HAVE_DOTPROD) && defined(__linux__)
    static const Kernels dot = {quant_kernel_dotprod, f32_kernel_generic, "neon-dotprod"};
    if (getauxval(AT_HWCAP) & (1ul << 20)) k = &dot; /* HWCAP_ASIMDDP */
#elif defined(BL_HAVE_AVX2)
    static const Kernels avx2 = {quant_kernel_avx2, f32_kernel_avx2, "avx2"};
    if (__builtin_cpu_supports("avx2") && __builtin_cpu_supports("fma")) k = &avx2;
#endif
    __atomic_store_n(&chosen, k, __ATOMIC_RELEASE);
    return k;
}
const char *bl_kernel_name(void) { return kernels()->name; }

/* int8 codes and one scale per group of a row */
static void quantize_row(const float *x, int k, int group, int8_t *q, float *s) {
    for (int c = 0; c * group < k; c++, x += group, q += group) {
        float mx = 0;
#if defined(__aarch64__)
        float32x4_t v = vdupq_n_f32(0);
        for (int i = 0; i < group; i += 4) v = vmaxq_f32(v, vabsq_f32(vld1q_f32(x + i)));
        mx = vmaxvq_f32(v);
#elif defined(__SSE2__)
        const __m128 abs = _mm_castsi128_ps(_mm_set1_epi32(0x7fffffff));
        __m128 v = _mm_setzero_ps();
        for (int i = 0; i < group; i += 4) v = _mm_max_ps(v, _mm_and_ps(abs, _mm_loadu_ps(x + i)));
        float t[4];
        _mm_storeu_ps(t, v);
        mx = BL_MAX(BL_MAX(t[0], t[1]), BL_MAX(t[2], t[3]));
#else
        for (int i = 0; i < group; i++) { const float t = fabsf(x[i]); mx = t > mx ? t : mx; }
#endif
        const float inv = mx > 0 ? 127.0f / mx : 0;
        s[c] = mx / 127.0f;
#if defined(__aarch64__)
        for (int i = 0; i < group; i += 16) {
            const int32x4_t a0 = vcvtaq_s32_f32(vmulq_n_f32(vld1q_f32(x + i), inv)), a1 = vcvtaq_s32_f32(vmulq_n_f32(vld1q_f32(x + i + 4), inv));
            const int32x4_t a2 = vcvtaq_s32_f32(vmulq_n_f32(vld1q_f32(x + i + 8), inv)), a3 = vcvtaq_s32_f32(vmulq_n_f32(vld1q_f32(x + i + 12), inv));
            vst1q_s8(q + i, vcombine_s8(vqmovn_s16(vcombine_s16(vqmovn_s32(a0), vqmovn_s32(a1))), vqmovn_s16(vcombine_s16(vqmovn_s32(a2), vqmovn_s32(a3)))));
        }
#elif defined(__SSE2__)
        const __m128 f = _mm_set1_ps(inv);
#define Q4(o) _mm_cvtps_epi32(_mm_mul_ps(_mm_loadu_ps(x + i + (o)), f))
        for (int i = 0; i < group; i += 16)
            _mm_storeu_si128((__m128i *)(q + i), _mm_packs_epi16(_mm_packs_epi32(Q4(0), Q4(4)), _mm_packs_epi32(Q4(8), Q4(12))));
#undef Q4
#else
        for (int i = 0; i < group; i++) { const float t = x[i] * inv; q[i] = (int8_t)(int32_t)(t + (t < 0 ? -0.5f : 0.5f)); }
#endif
    }
}

/* ---- layers */

/* `fine` layers get each row twice: its int8 codes, then the codes of what those missed (about 16 bits together) */
static void quantize_rows(const Linear *l, const float *x, int rows, int8_t *q, float *s) {
    const int ng = l->k / l->group;
    for (int r = 0; r < rows; r++, x += l->k, q += l->k, s += ng) {
        quantize_row(x, l->k, l->group, q, s);
        if (!l->fine) continue;
        float rest[FINE_MAX];
        for (int c = 0; c < ng; c++) for (int i = c * l->group; i < (c + 1) * l->group; i++) rest[i] = x[i] - (float)q[i] * s[c];
        q += l->k;
        s += ng;
        quantize_row(rest, l->k, l->group, q, s);
    }
}

typedef struct {
    const Linear *l;
    const float *x;
    float *out;
    int m, np, per, rows_mode, rows_per;
    int8_t *q;
    float *sa;
} Job;

static void quant_block(const Job *j, int r0, int r1, int p0, int p1) {
    const Linear *l = j->l;
    const int ng = l->k / l->group;
    const size_t pb = (size_t)l->k * 8 / (l->int4 ? 2 : 1);
    const QuantKernel kern = kernels()->quant;
    const int each = l->fine ? 2 : 1, step = 4 / each;
    float t[32];
    for (int r = r0; r < r1; r += step) {
        const int rr = BL_MIN(step, r1 - r);
        for (int jp = p0; jp < p1; jp++) {
            kern(j->q + (size_t)r * each * l->k, j->sa + (size_t)r * each * ng, rr * each, l->w + jp * pb, l->s + (size_t)jp * ng * 8, l->k, l->group, l->int4, t);
            const int cols = BL_MIN(8, l->n - jp * 8);
            for (int i = 0; i < rr; i++) {
                float *o = j->out + (size_t)(r + i) * l->n + jp * 8, *v = t + i * each * 8;
                if (l->fine) for (int c = 0; c < 8; c++) v[c] += v[8 + c];
                if (l->b) for (int c = 0; c < cols; c++) o[c] = v[c] + l->b[jp * 8 + c];
                else memcpy(o, v, (size_t)cols * sizeof(float));
            }
        }
    }
}

static void job_task(void *u, int i) {
    const Job *j = u;
    const Linear *l = j->l;
    if (l->kind == LIN_QUANT) {
        if (j->rows_mode) {
            const int r0 = i * j->rows_per, r1 = BL_MIN(j->m, r0 + j->rows_per), each = l->fine ? 2 : 1;
            quantize_rows(l, j->x + (size_t)r0 * l->k, r1 - r0, j->q + (size_t)r0 * each * l->k, j->sa + (size_t)r0 * each * (l->k / l->group));
            quant_block(j, r0, r1, 0, j->np);
        } else {
            quant_block(j, 0, j->m, i * j->per, BL_MIN(j->np, (i + 1) * j->per));
        }
        return;
    }
    for (int jp = i * j->per; jp < BL_MIN(j->np, (i + 1) * j->per); jp++) {
        const int cols = BL_MIN(NR, l->n - jp * NR);
        const float *b = l->b ? l->b + jp * NR : NULL;
        f32_panel(j->x, j->m, l->k, l->p + (size_t)jp * l->k * NR, b, cols, j->out + jp * NR, l->n);
    }
}

void lin_apply(const Linear *l, const float *x, int m, float *out, Exec *ex) {
    if (m <= 0) return;
    const ArenaMark mark = arena_mark(ex->ar);
    const int threads = pool_threads(ex->pool);
    const int width = l->kind == LIN_QUANT ? 8 : NR;
    Job j = {.l = l, .x = x, .out = out, .m = m, .np = (l->n + width - 1) / width};
    const double work = (double)m * l->n * l->k;
    const int par = threads > 1 && work > 60000;
    int tasks = 1;
    j.per = j.np;
    if (l->kind == LIN_QUANT) {
        const size_t each = l->fine ? 2 : 1;
        j.q = arena_alloc(ex->ar, each * m * l->k);
        j.sa = arena_f(ex->ar, each * m * (l->k / l->group));
        /* rows in cache-sized blocks when there are enough of them, else output panels */
        j.rows_mode = !par || m >= 8 * threads;
        if (j.rows_mode) {
            j.rows_per = par ? BL_MAX(4, BL_MIN(32, (m / (threads * 2) + 3) / 4 * 4)) : 32;
            tasks = (m + j.rows_per - 1) / j.rows_per;
        } else {
            quantize_rows(l, x, m, j.q, j.sa);
        }
    }
    if (!j.rows_mode && par) j.per = BL_MAX(1, (j.np + 2 * threads - 1) / (2 * threads));
    if (!j.rows_mode) tasks = (j.np + j.per - 1) / j.per;
    pool_run(par ? ex->pool : NULL, tasks, job_task, &j);
    arena_reset(ex->ar, mark);
}

void lin_init_f32(Linear *l, const float *w, int n, int k) {
    *l = (Linear){.kind = LIN_F32, .n = n, .k = k};
    l->p = bl_aligned((size_t)((n + NR - 1) / NR) * NR * k * sizeof(float));
    for (int j = 0; j < n; j++)
        for (int p = 0; p < k; p++) l->p[((size_t)(j / NR) * k + p) * NR + j % NR] = w[(size_t)j * k + p];
}

void lin_init_quant(Linear *l, int n, int k, int group, int int4, int fine, int (*code)(void *, int, int),
                    float (*scale)(void *, int, int), void *u) {
    *l = (Linear){.kind = LIN_QUANT, .n = n, .k = k, .group = group, .int4 = int4, .fine = fine && k <= FINE_MAX};
    const int np = (n + 7) / 8, ng = k / group;
    const size_t pb = (size_t)k * 8 / (int4 ? 2 : 1);
    l->w = bl_aligned(np * pb);
    l->s = bl_aligned((size_t)np * ng * 8 * sizeof(float));
    for (int j = 0; j < n; j++) {
        uint8_t *w = l->w + (j / 8) * pb;
        const int o = j % 8;
        for (int kk = 0; kk < k; kk++) {
            const int v = code(u, j, kk);
            if (int4) {
                uint8_t *d = w + (kk / 8) * 32 + o * 4 + kk % 4;
                *d |= (uint8_t)((kk / 4) % 2 ? (v & 15) << 4 : v & 15);
            } else {
                w[(kk / 4) * 32 + o * 4 + kk % 4] = (uint8_t)v;
            }
        }
        for (int c = 0; c < ng; c++) l->s[((size_t)(j / 8) * ng + c) * 8 + o] = scale(u, j, c) / (int4 ? 16.0f : 1.0f);
    }
}

void lin_free(Linear *l) {
    bl_aligned_free(l->w);
    bl_aligned_free(l->s);
    bl_aligned_free(l->p);
    bl_aligned_free(l->b);
    memset(l, 0, sizeof *l);
}

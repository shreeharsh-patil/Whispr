/* Shared helpers of the Bolipi speech engine: scratch arena, thread pool, matrix kernels.
 *
 * The network, file formats and decoding rules follow TinyASR (https://github.com/dkaraush/tinyasr,
 * revision c2e03f26442a, Apache-2.0). This is an independent C implementation, modified from that design. */
#ifndef BL_COMMON_H
#define BL_COMMON_H
#include <math.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#define BL_MIN(a, b) ((a) < (b) ? (a) : (b))
#define BL_MAX(a, b) ((a) > (b) ? (a) : (b))
#define BL_ALIGN 64

/* ---- memory: aligned heap blocks (weights) and a stack-like arena (activations) */
void *bl_aligned(size_t bytes); /* zeroed; aborts on out of memory */
void bl_aligned_free(void *p);

typedef struct ArenaBlock ArenaBlock;
typedef struct { ArenaBlock *head; } Arena;
typedef struct { ArenaBlock *block; size_t used; } ArenaMark;
void *arena_alloc(Arena *a, size_t bytes);
float *arena_f(Arena *a, size_t n);  /* uninitialised */
float *arena_fz(Arena *a, size_t n); /* zeroed */
ArenaMark arena_mark(Arena *a);
void arena_reset(Arena *a, ArenaMark m); /* keeps the memory for reuse */
void arena_free(Arena *a);

/* ---- threads */
typedef struct Pool Pool;
typedef void (*PoolTask)(void *ctx, int i);
Pool *pool_new(int threads); /* NULL for one thread */
void pool_free(Pool *p);
int pool_threads(const Pool *p);
/* Runs task(ctx, i) for i in 0..n and returns when all are done. Not reentrant. */
void pool_run(Pool *p, int n, PoolTask task, void *ctx);

/* ---- linear layers: y = x W^T + b, W is n x k */
typedef enum { LIN_F32, LIN_QUANT } LinKind;
typedef struct {
    LinKind kind;
    int n, k;
    int group, int4; /* LIN_QUANT: activations become int8 with one scale per group of inputs */
    int fine;        /* ... and a second int8 correction, for long rows that share one scale */
    uint8_t *w;      /* LIN_QUANT: panels of 8 outputs, 4 inputs per output at a time */
    float *s;        /* scales */
    float *p;        /* LIN_F32: panels of 16 outputs, k-major */
    float *b;        /* bias or NULL */
} Linear;

typedef struct { Arena *ar; Pool *pool; } Exec;

void lin_init_f32(Linear *l, const float *w, int n, int k);
/* code and scale callbacks give weight (row, column) and the scale of (row, group). */
void lin_init_quant(Linear *l, int n, int k, int group, int int4, int fine, int (*code)(void *, int, int),
                    float (*scale)(void *, int, int), void *u);
void lin_apply(const Linear *l, const float *x, int m, float *out, Exec *ex);
void lin_free(Linear *l);

/* out (m x n) = a (m x k) * B^T; b(j, p) at bdata[j * row_stride + p * col_stride]. Single threaded, for attention. */
void gemm_strided(const float *a, int m, int k, const float *bdata, int n, int row_stride, int col_stride,
                  float *out, int out_stride, float *scratch);
size_t gemm_strided_scratch(int n, int k); /* floats */

/* Integer kernel of one CPU: rows (1..4) int8 rows of k values against one panel of 8 outputs. */
typedef void (*QuantKernel)(const int8_t *a, const float *sa, int rows, const uint8_t *w, const float *sw, int k,
                            int group, int int4, float *out /* rows x 8 */);
void quant_kernel_generic(const int8_t *, const float *, int, const uint8_t *, const float *, int, int, int, float *);
void quant_kernel_dotprod(const int8_t *, const float *, int, const uint8_t *, const float *, int, int, int, float *);
void quant_kernel_avx2(const int8_t *, const float *, int, const uint8_t *, const float *, int, int, int, float *);
/* rows (1..4) of a against a k-major panel of 16 outputs; out is rows x 16 */
typedef void (*F32Kernel)(const float *a, int lda, int rows, int k, const float *p, const float *init, float *out);
void f32_kernel_generic(const float *, int, int, int, const float *, const float *, float *);
void f32_kernel_avx2(const float *, int, int, int, const float *, const float *, float *);
const char *bl_kernel_name(void);

/* ---- scalar maths written so that loops over them vectorise */
static inline float bits_f(uint32_t u) { float f; memcpy(&f, &u, 4); return f; }
static inline uint32_t f_bits(float f) { uint32_t u; memcpy(&u, &f, 4); return u; }

static inline float exp_f(float x) {
    float t = x * 1.44269504f;
    t = t < -126.0f ? -126.0f : t;
    t = t > 126.0f ? 126.0f : t;
    float r = (t + 12582912.0f) - 12582912.0f;
    float i = r > t ? r - 1.0f : r;
    float f = t - i;
    float p = 1.0f + f * (0.6931472f + f * (0.2402265f + f * (0.05550411f + f * (0.009618129f + f * 0.001333355f))));
    return bits_f((f_bits(i + 127.0f + 8388608.0f) - 0x4b000000u) << 23) * p;
}
static inline float ln_f(float x) {
    uint32_t b = f_bits(x);
    int32_t e = (int32_t)(b - 0x3f3504f3u) >> 23;
    float m = bits_f(b - ((uint32_t)e << 23));
    float s = (m - 1.0f) / (m + 1.0f), z = s * s;
    float p = 2.0f * s * (1.0f + z * (0.33333333f + z * (0.2f + z * (0.14285714f + z * (0.11111111f + z * 0.09090909f)))));
    return (float)e * 0.69314718f + p;
}
static inline float sigmoid_f(float x) { return 1.0f / (1.0f + exp_f(-x)); }
static inline float tanh_f(float x) { return 1.0f - 2.0f / (exp_f(2.0f * x) + 1.0f); }
#endif

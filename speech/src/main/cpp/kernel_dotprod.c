/* sdot kernel, compiled with -march=armv8.2-a+dotprod and used only when the CPU reports the feature. */
#include "common.h"
#if defined(__aarch64__) && defined(__ARM_FEATURE_DOTPROD)
#include <arm_neon.h>

#define ROW_LOAD(r) const int8x8_t x##r = vld1_s8(a + (size_t)(r) * k + kk)
#define ROW_I4(r)                                                                     \
    c##r##0 = vdotq_lane_s32(vdotq_lane_s32(c##r##0, l0, x##r, 0), h0, x##r, 1);       \
    c##r##1 = vdotq_lane_s32(vdotq_lane_s32(c##r##1, l1, x##r, 0), h1, x##r, 1)
#define ROW_I8(r)                                                                     \
    c##r##0 = vdotq_lane_s32(vdotq_lane_s32(c##r##0, w0, x##r, 0), w2, x##r, 1);       \
    c##r##1 = vdotq_lane_s32(vdotq_lane_s32(c##r##1, w1, x##r, 0), w3, x##r, 1)
#define ROW_ZERO(r) int32x4_t c##r##0 = vdupq_n_s32(0), c##r##1 = vdupq_n_s32(0)
#define ROW_SUM(r)                                                                    \
    f##r##0 = vfmaq_f32(f##r##0, vcvtq_f32_s32(c##r##0), vmulq_n_f32(s0, sa[(r) * ng + c])); \
    f##r##1 = vfmaq_f32(f##r##1, vcvtq_f32_s32(c##r##1), vmulq_n_f32(s1, sa[(r) * ng + c]))
#define ROW_ACC(r) float32x4_t f##r##0 = vdupq_n_f32(0), f##r##1 = vdupq_n_f32(0)
#define ROW_STORE(r) vst1q_f32(out + 8 * (r), f##r##0); vst1q_f32(out + 8 * (r) + 4, f##r##1)

#define BODY(EACH)                                                                    \
    EACH(ROW_ACC);                                                                    \
    for (int c = 0; c < ng; c++) {                                                    \
        EACH(ROW_ZERO);                                                               \
        if (int4) {                                                                   \
            for (int kk = c * group; kk < (c + 1) * group; kk += 8, w += 32) {        \
                const int8x16_t v0 = vld1q_s8((const int8_t *)w), v1 = vld1q_s8((const int8_t *)w + 16); \
                const int8x16_t l0 = vshlq_n_s8(v0, 4), l1 = vshlq_n_s8(v1, 4);       \
                const int8x16_t h0 = vandq_s8(v0, hi), h1 = vandq_s8(v1, hi);         \
                EACH(ROW_LOAD);                                                       \
                EACH(ROW_I4);                                                         \
            }                                                                         \
        } else {                                                                      \
            for (int kk = c * group; kk < (c + 1) * group; kk += 8, w += 64) {        \
                const int8_t *q = (const int8_t *)w;                                  \
                const int8x16_t w0 = vld1q_s8(q), w1 = vld1q_s8(q + 16), w2 = vld1q_s8(q + 32), w3 = vld1q_s8(q + 48); \
                EACH(ROW_LOAD);                                                       \
                EACH(ROW_I8);                                                         \
            }                                                                         \
        }                                                                             \
        const float32x4_t s0 = vld1q_f32(sw + 8 * c), s1 = vld1q_f32(sw + 8 * c + 4); \
        EACH(ROW_SUM);                                                                \
    }                                                                                 \
    EACH(ROW_STORE)
#define EACH1(M) M(0)
#define EACH4(M) M(0); M(1); M(2); M(3)

void quant_kernel_dotprod(const int8_t *a, const float *sa, int rows, const uint8_t *w, const float *sw, int k,
                          int group, int int4, float *out) {
    const int ng = k / group;
    const int8x16_t hi = vdupq_n_s8((int8_t)0xf0);
    if (rows == 4) { BODY(EACH4); return; }
    const uint8_t *w0_ = w;
    for (int r = 0; r < rows; r++, a += k, sa += ng, out += 8) { w = w0_; BODY(EACH1); }
}
#endif

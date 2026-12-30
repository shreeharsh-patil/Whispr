/* Reader for TinyASR's .tzf model files (TZF3 to TZF7). Every size is checked against the file. */
#ifndef BL_TZF_H
#define BL_TZF_H
#include "common.h"

typedef struct {
    char *name;
    int nd, dims[8];
    int64_t count;
    int bits; /* 0: f32 */
    int group, row, half;
    const uint8_t *raw, *scale;
} Tensor;

typedef struct { char *key; int32_t val; } IntSetting;
typedef struct { char *key, *val; } TextSetting;

typedef struct {
    uint8_t *data; size_t len; int mapped;
    IntSetting *cfg; int ncfg;
    TextSetting *text; int ntext;
    Tensor *t; int nt;
    char **pieces; int npieces;
    const char *err; /* first failure; loaders below then return zeros */
} Tzf;

int tzf_open(Tzf *f, const char *path); /* 1 on success, else f->err */
void tzf_drop_weights(Tzf *f);          /* the file bytes, once every tensor is converted */
void tzf_close(Tzf *f);
int tzf_cfg(Tzf *f, const char *key, int lo, int hi); /* required */
int tzf_has_cfg(const Tzf *f, const char *key);
const char *tzf_text(const Tzf *f, const char *key);
const Tensor *tzf_find(const Tzf *f, const char *name);
const Tensor *tzf_need(Tzf *f, const char *name);
int tensor_code(const Tensor *t, int r, int c);
float half_to_float(uint16_t h);
float tensor_scale(const Tensor *t, int r, int group_index);
/* n values (0: any), freshly allocated with bl_aligned */
float *tzf_vec(Tzf *f, const char *name, int64_t n);
float tzf_scalar(Tzf *f, const char *name);
/* n: rows (0: any); bias may be NULL */
void tzf_linear(Tzf *f, Linear *l, const char *weight, const char *bias, int n, int k);
/* the same with input column p read from the file's column (p % inner) * outer + p / inner (k = inner * outer) */
void tzf_linear_swapped(Tzf *f, Linear *l, const char *weight, const char *bias, int n, int inner, int outer);
/* only the given rows, in that order; int8 activations (the joiner's output: inputs within [-1, 1]) */
void tzf_linear_rows(Tzf *f, Linear *l, const char *weight, const char *bias, const int32_t *rows, int n, int k);
#endif

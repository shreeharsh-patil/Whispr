/* Small Marian translation models (transformer encoder, SSRU decoder) as published for Firefox by Mozilla. */
#ifndef BL_MT_H
#define BL_MT_H
#include <stddef.h>
#include <stdint.h>

typedef struct Mt Mt;
Mt *mt_load(const char *path, int threads, char *err, size_t errlen); /* NULL on failure */
void mt_free(Mt *m);
int mt_vocab(const Mt *m);
void mt_set_cancel(Mt *m, const volatile int32_t *flag);
/* Translates token ids that end with 0 (</s>). Ids 1..reserved-1 are never written. Returns how many of out[max] were
 * filled, without the end mark, or -1 if cancelled. */
int mt_translate(Mt *m, const int32_t *src, int n, int reserved, int32_t *out, int max);
#endif

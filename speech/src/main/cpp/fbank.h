#ifndef BL_FBANK_H
#define BL_FBANK_H
#include "common.h"
#define BINS 80
int fbank_num_frames(int n);
int fbank_num_ready(int n);
/* frames lo..hi of the audio whose samples from `off` on are x (len of them) */
void fbank_frames(const float *x, int len, int off, int lo, int hi, float *out, Exec *ex);
#endif

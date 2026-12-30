/* Translates lines of token ids (each ending with 0) from a file and prints the ids written: translate model ids threads */
#include "../src/main/cpp/mt.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

int main(int argc, char **argv) {
    if (argc < 4) return 2;
    char err[200], line[16384];
    Mt *m = mt_load(argv[1], atoi(argv[3]), err, sizeof err);
    FILE *f = fopen(argv[2], "rb");
    if (!m || !f) { fprintf(stderr, "%s\n", m ? "no ids" : err); return 1; }
    struct timespec a, b;
    clock_gettime(CLOCK_MONOTONIC, &a);
    int lines = 0;
    while (fgets(line, sizeof line, f)) {
        int32_t in[1024], out[1024];
        int n = 0;
        for (char *p = strtok(line, " \r\n"); p && n < 1024; p = strtok(NULL, " \r\n")) in[n++] = atoi(p);
        if (!n) continue;
        int k = mt_translate(m, in, n, 0, out, 1024);
        for (int i = 0; i < k; i++) printf("%d ", out[i]);
        printf("\n");
        lines++;
    }
    clock_gettime(CLOCK_MONOTONIC, &b);
    fprintf(stderr, "%d lines, %.0f ms each\n", lines, ((b.tv_sec - a.tv_sec) * 1e3 + (b.tv_nsec - a.tv_nsec) / 1e6) / lines);
    mt_free(m);
    return 0;
}

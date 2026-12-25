/* ARM matrix kernels against the plain loops, and their speed. Includes the engine to reach its statics. */
#include "../../app/src/main/cpp/DCRNeuralVC.c"
#include <assert.h>

static float rnd(void) { return (float)rand() / (float)RAND_MAX * 2.f - 1.f; }

int main(void) {
#if NVC_NEON
    int bad = 0;
    for (int K = 32; K <= 2048; K *= 4)
        for (int M = 1; M <= 9; M++) {
            const int N = 37;
            float *x = malloc(sizeof(float) * M * K), *w = malloc(sizeof(float) * N * K);
            uint8_t *q = malloc((size_t)N * K / 32 * 34);
            float *y = calloc((size_t)M * N, 4), *z = calloc((size_t)M * N, 4);
            for (int i = 0; i < M * K; i++) x[i] = rnd();
            for (int b = 0; b < N * K / 32; b++) {
                uint16_t h = (uint16_t)(0x2000 + rand() % 0x800); /* 2^-7 .. 2^-5 */
                memcpy(q + b * 34, &h, 2);
                for (int j = 0; j < 32; j++) {
                    int8_t v = (int8_t)(rand() % 255 - 127);
                    q[b * 34 + 2 + j] = (uint8_t)v;
                    w[b * 32 + j] = h2f(h) * v;
                }
            }
            neon_mul(M, 0, N, K, x, K, q, 0, 1, y, N);
            neon_mul(M, 0, N, K, x, K, w, K, 0, z, N);
            for (int m = 0; m < M; m++)
                for (int n = 0; n < N; n++) {
                    double s = 0;
                    for (int k = 0; k < K; k++) s += (double)x[m * K + k] * w[n * K + k];
                    if (fabs(s - y[m * N + n]) > 2e-3 || fabs(s - z[m * N + n]) > 2e-3) bad++;
                }
            free(x); free(w); free(q); free(y); free(z);
        }
    printf("kernel mismatches: %d\n", bad);
    assert(!bad);
    /* speed on the sizes the network uses */
    static const int sz[][3] = {{4, 256, 2048}, {16, 512, 1024}, {14, 320, 1536}};
    for (int s = 0; s < 3; s++) {
        int M = sz[s][0], K = sz[s][1], N = sz[s][2];
        float *x = calloc((size_t)M * K, 4), *y = calloc((size_t)M * N, 4);
        uint8_t *q = calloc(1, (size_t)N * K / 32 * 34);
        Lin L = {GT_Q8_0, K, N, q, NULL};
        double t = now_ms();
        int r = 0;
        while (now_ms() - t < 300) { lin(NULL, &L, x, M, y); r++; }
        t = now_ms() - t;
        printf("q8 %2d x %4d x %4d: %.1f GMAC/s\n", M, K, N, (double)r * M * K * N / t / 1e6);
        free(x); free(y); free(q);
    }
#else
    puts("no NEON here");
#endif
    return 0;
}

// DCRNeuralVC — see DCRNeuralVC.h.
/* clock_gettime, M_PI, sem_timedwait under -std=c11 on Linux (Apple headers expose them anyway) */
#if !defined(__APPLE__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#include "DCRNeuralVC.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#if defined(__APPLE__)
/* The classic CBLAS entry points exist on every iOS/macOS version; newer SDKs mark them
   deprecated in favour of the ILP64 headers (iOS 16.4+), which would break iOS 15. */
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
#include <Accelerate/Accelerate.h>
#pragma clang diagnostic pop
#define NVC_BLAS 1
#elif defined(NVC_USE_CBLAS)
#include <cblas.h>
#define NVC_BLAS 1
#elif defined(__aarch64__) && !defined(NVC_PORTABLE)
#include <arm_neon.h>
#define NVC_NEON 1
#endif

// ---------------------------------------------------------------------------
// Fixed architecture
// ---------------------------------------------------------------------------
enum {
    A_D = 256, A_H = 4, A_DK = 64, A_FF = 2048, A_NL = 6, A_KC = 9, A_CC = 8,
    D_D = 512, D_H = 2, D_DH = 64, D_IN = 128, D_FF = 1024, D_NB = 4,
    MEL = 80, SPK = 256, SLOTS = 32, T_H = 4, T_DH = 32,
    V_D = 320, V_I = 1536, V_NL = 8, V_K = 7, NFFT = 640, HOP = 160, NBIN = 321,
    FB_LEN = 400, FB_HOP = 160, FB_PAD = 512,
    SMP_CAP = 8192, FBQ_CAP = 96, BNB_CAP = 96, OUT_CAP = 65536,
    VOC_OV = 2,
};
static const int kTp[D_NB] = {2, 2, 1, 1};
static const int kTf[D_NB] = {1, 0, 0, 0};
enum { NSCHED = DCR_NVC_MAX_STEPS * (DCR_NVC_MAX_STEPS + 1) / 2 };
#define DCR_NVC_ASR_HISTORY 48  /* content-encoder attention history, frames of 40 ms */
#define NVC_NOISE_TEMP 0.6f     /* sigma of the flow's starting noise */

enum { GT_F32 = 0, GT_F16 = 1, GT_Q8_0 = 8 };

typedef struct {
    const char *name;
    size_t nlen;
    int type, ndim;
    uint64_t ne[4], n;
    const uint8_t *data;
} GTensor;

typedef struct {
    int type, in, out;  // weight is torch [out][in]
    const void *w;
    const float *b;
} Lin;

typedef struct { const float *w, *b; } Norm;

typedef struct {
    Norm ffm, mha, conv, ff, fin, cn;
    Lin ffm1, ffm2, ff1, ff2, q, k, v, o, pos, pw1, pw2;
    const float *pbu, *pbv, *dww, *dwb;
} AsrLayer;

typedef struct {
    Lin q, k, v, o, f1, f2;
    const float *qn, *kn;
} DitBlock;

typedef struct {
    const float *dww, *dwb, *gamma;
    Norm n;
    Lin p1, p2;
} VocBlock;

typedef struct { float r, i; } cpx;

struct DCRNvc {
    const uint8_t *base;
    size_t len;
    GTensor *t;
    int nt;
    void **owned;
    int nowned, capowned;

    // hyper-parameters
    int chunk, block, L, bn_win, bn_stride, off_init, off_step, rcs;
    int t1, f1, t2, f2, nbn;  // subsampling shapes; nbn = content frames per call
    int maxkv[D_NB];

    // content encoder
    Lin emb_out;
    const float *c0w, *c0b, *c2w, *c2b, *pe;
    int pe_rows;
    AsrLayer al[A_NL];
    Norm after;

    // DiT
    Lin gk0, gk2, gv0, gv2, tq, tk, tv, to, proj;
    const float *kprior, *vprior, *inb, *inv_freq;
    Norm gnk, gnv, tn;
    float *Wx, *Wc;  // input projection split: [512][80], [512][512]
    DitBlock db[D_NB];
    // adaLN modulation per (step count n = 1..DCR_NVC_MAX_STEPS, step s < n), at slot n*(n-1)/2 + s
    float mod[NSCHED][D_NB][6 * D_D];
    float modf[NSCHED][2 * D_D];
    int nsteps;
    int adaptive;          // drop to fewer flow steps when the phone cannot keep up
    double win_ms;         // compute time and mel frames since the last check
    int win_frames;

    // vocoder
    float *vemb_w;  // [320][80*7]
    const float *vemb_b;
    Norm vnorm, vfin;
    VocBlock vb[V_NL];
    Lin vhead;
    float win[NFFT];
    cpx tw640[NFFT], tw512[FB_PAD];

    // voice
    float tvk[SLOTS * D_IN], tvv[SLOTS * D_IN], spkin[D_D];
    int has_spk;

    // ---- streaming state ----
    float smp[SMP_CAP];
    int smp_pos, smp_len;
    float fbq[FBQ_CAP][MEL];
    int fbn;
    float *attK, *attV;  // [layer][head][rcs][64]
    float cnn[A_NL][A_CC][A_D];
    int asr_off;
    float enc_prev[A_D];
    int has_prev;
    float bnb[BNB_CAP][A_D];
    int bnn;
    float *kvK, *kvV;  // [block][maxkv][128] pre-RoPE
    int kvlen[D_NB];
    float noise_cache[4 * MEL];
    int has_noise;
    uint64_t rng;
    float voc_cache[VOC_OV][MEL];
    int has_voc;
    float last_wav[HOP];
    int has_last;
    float *outq;
    size_t out_r, out_n;

    // scratch
    float *ws;  // dequantized weight tile
    size_t ws_cap;
    float *s_a, *s_b, *s_c, *s_d, *s_e, *s_f, *s_g, *s_h;
    size_t s_cap;

    DCRNvcStats st;
    DCRNvcDebugFn dbg;
    void *dbg_ctx;
};

// ---------------------------------------------------------------------------
// Small helpers
// ---------------------------------------------------------------------------
static double now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1e3 + ts.tv_nsec / 1e6;
}

static inline float h2f(uint16_t h) {
#if defined(__aarch64__)
    __fp16 v;
    memcpy(&v, &h, 2);
    return (float)v;
#else
    uint32_t s = (uint32_t)(h & 0x8000u) << 16, e = (h >> 10) & 0x1fu, m = h & 0x3ffu, u;
    if (e == 0) {
        if (m == 0) {
            u = s;
        } else {
            e = 113;
            while (!(m & 0x400u)) { m <<= 1; e--; }
            m &= 0x3ffu;
            u = s | (e << 23) | (m << 13);
        }
    } else if (e == 31) {
        u = s | 0x7f800000u | (m << 13);
    } else {
        u = s | ((e + 112) << 23) | (m << 13);
    }
    float f;
    memcpy(&f, &u, 4);
    return f;
#endif
}

static inline float silu(float x) { return x / (1.f + expf(-x)); }
static inline float sigm(float x) { return 1.f / (1.f + expf(-x)); }
static inline float gelu_erf(float x) { return 0.5f * x * (1.f + erff(x * 0.70710678118654752f)); }
static inline float gelu_tanh(float x) {
    return 0.5f * x * (1.f + tanhf(0.7978845608028654f * (x + 0.044715f * x * x * x)));
}

#if NVC_NEON
// Android has no system BLAS. Rows of A go four at a time against one row of B: each weight is
// loaded (and, for Q8_0, expanded) once per four rows and nothing is written back to memory.
#define NEON_ROWS 4

static inline float32x4_t cvt_lo(int16x8_t v) { return vcvtq_f32_s32(vmovl_s16(vget_low_s16(v))); }
static inline float32x4_t cvt_hi(int16x8_t v) { return vcvtq_f32_s32(vmovl_high_s16(v)); }

static inline __attribute__((always_inline))
void neon_dot_f32(const float *const *a, int rows, const float *b, int K, float *res) {
    float32x4_t s0[NEON_ROWS], s1[NEON_ROWS];
    for (int m = 0; m < rows; m++) s0[m] = s1[m] = vdupq_n_f32(0);
    int k = 0;
    for (; k + 8 <= K; k += 8) {
        float32x4_t b0 = vld1q_f32(b + k), b1 = vld1q_f32(b + k + 4);
        for (int m = 0; m < rows; m++) {
            s0[m] = vfmaq_f32(s0[m], vld1q_f32(a[m] + k), b0);
            s1[m] = vfmaq_f32(s1[m], vld1q_f32(a[m] + k + 4), b1);
        }
    }
    for (int m = 0; m < rows; m++) {
        float s = vaddvq_f32(vaddq_f32(s0[m], s1[m]));
        for (int j = k; j < K; j++) s += a[m][j] * b[j];
        res[m] = s;
    }
}

// one Q8_0 row: K / 32 blocks of {half scale, 32 x int8}
static inline __attribute__((always_inline))
void neon_dot_q8(const float *const *a, int rows, const uint8_t *q, int K, float *res) {
    float32x4_t acc[NEON_ROWS];
    for (int m = 0; m < rows; m++) acc[m] = vdupq_n_f32(0);
    for (int k = 0; k < K; k += 32, q += 34) {
        uint16_t h;
        memcpy(&h, q, 2);
        const float d = h2f(h);
        const int8x16_t v0 = vld1q_s8((const int8_t *)q + 2), v1 = vld1q_s8((const int8_t *)q + 18);
        const int16x8_t w[4] = {vmovl_s8(vget_low_s8(v0)), vmovl_high_s8(v0), vmovl_s8(vget_low_s8(v1)), vmovl_high_s8(v1)};
        float32x4_t s0[NEON_ROWS], s1[NEON_ROWS];
        for (int p = 0; p < 4; p++) {
            const float32x4_t b0 = cvt_lo(w[p]), b1 = cvt_hi(w[p]);
            for (int m = 0; m < rows; m++) {
                const float *x = a[m] + k + p * 8;
                s0[m] = p ? vfmaq_f32(s0[m], vld1q_f32(x), b0) : vmulq_f32(vld1q_f32(x), b0);
                s1[m] = p ? vfmaq_f32(s1[m], vld1q_f32(x + 4), b1) : vmulq_f32(vld1q_f32(x + 4), b1);
            }
        }
        for (int m = 0; m < rows; m++) acc[m] = vfmaq_n_f32(acc[m], vaddq_f32(s0[m], s1[m]), d);
    }
    for (int m = 0; m < rows; m++) res[m] = vaddvq_f32(acc[m]);
}

// y[M][N] = x[M][K] * W[N][K]^T for output rows [n0, n1); W is F32 (q8 == 0, ldb floats a row) or Q8_0
static void neon_mul(int M, int n0, int n1, int K, const float *A, int lda, const void *W, int ldb, int q8, float *C, int ldc) {
    const size_t rb = q8 ? (size_t)K / 32 * 34 : (size_t)ldb * 4;
    for (int m = 0; m < M; m += NEON_ROWS) {
        const int rows = M - m < NEON_ROWS ? M - m : NEON_ROWS;
        const float *a[NEON_ROWS];
        float res[NEON_ROWS];
        for (int i = 0; i < rows; i++) a[i] = A + (size_t)(m + i) * lda;
        for (int n = n0; n < n1; n++) {
            const uint8_t *b = (const uint8_t *)W + (size_t)n * rb;
            if (rows == 4) { if (q8) neon_dot_q8(a, 4, b, K, res); else neon_dot_f32(a, 4, (const float *)(const void *)b, K, res); }
            else if (q8) neon_dot_q8(a, rows, b, K, res);
            else neon_dot_f32(a, rows, (const float *)(const void *)b, K, res);
            for (int i = 0; i < rows; i++) C[(size_t)(m + i) * ldc + n] = res[i];
        }
    }
}
#endif

// C[M][N] = A[M][K] * B[N][K]^T
static void gemm_nt(int M, int N, int K, const float *A, int lda, const float *B, int ldb, float *C, int ldc) {
#if NVC_BLAS
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
    cblas_sgemm(CblasRowMajor, CblasNoTrans, CblasTrans, M, N, K, 1.f, A, lda, B, ldb, 0.f, C, ldc);
#pragma clang diagnostic pop
#elif NVC_NEON
    neon_mul(M, 0, N, K, A, lda, B, ldb, 0, C, ldc);
#else
    for (int m = 0; m < M; m++) {
        const float *a = A + (size_t)m * lda;
        float *c = C + (size_t)m * ldc;
        int n = 0;
        for (; n + 4 <= N; n += 4) {
            const float *b0 = B + (size_t)n * ldb, *b1 = b0 + ldb, *b2 = b1 + ldb, *b3 = b2 + ldb;
            float s0 = 0, s1 = 0, s2 = 0, s3 = 0;
            for (int k = 0; k < K; k++) {
                float av = a[k];
                s0 += av * b0[k];
                s1 += av * b1[k];
                s2 += av * b2[k];
                s3 += av * b3[k];
            }
            c[n] = s0; c[n + 1] = s1; c[n + 2] = s2; c[n + 3] = s3;
        }
        for (; n < N; n++) {
            const float *b = B + (size_t)n * ldb;
            float s = 0;
            for (int k = 0; k < K; k++) s += a[k] * b[k];
            c[n] = s;
        }
    }
#endif
}

static void layer_norm(float *x, int rows, int d, const float *w, const float *b, float eps) {
    for (int r = 0; r < rows; r++) {
        float *v = x + (size_t)r * d;
        double mean = 0, var = 0;
        for (int i = 0; i < d; i++) mean += v[i];
        mean /= d;
        for (int i = 0; i < d; i++) { double t = v[i] - mean; var += t * t; }
        var /= d;
        float inv = (float)(1.0 / sqrt(var + eps)), mu = (float)mean;
        for (int i = 0; i < d; i++) {
            float y = (v[i] - mu) * inv;
            v[i] = w ? y * w[i] + (b ? b[i] : 0.f) : y;
        }
    }
}

static void softmax_row(float *v, int n) {
    float mx = -3.0e38f;
    for (int i = 0; i < n; i++) if (v[i] > mx) mx = v[i];
    float s = 0;
    for (int i = 0; i < n; i++) { v[i] = expf(v[i] - mx); s += v[i]; }
    float is = 1.f / s;
    for (int i = 0; i < n; i++) v[i] *= is;
}

// ---------------------------------------------------------------------------
// FFT (mixed radix 2/4/5, in place, for 512 and 640 points)
// ---------------------------------------------------------------------------
static void fft_rec(const cpx *in, int stride, cpx *out, int n, const cpx *tw, int N, int tws, int inv) {
    if (n == 1) { out[0] = in[0]; return; }
    int p = (n % 4 == 0) ? 4 : (n % 2 == 0) ? 2 : (n % 5 == 0) ? 5 : (n % 3 == 0) ? 3 : n;
    int m = n / p;
    for (int q = 0; q < p; q++) fft_rec(in + q * stride, stride * p, out + q * m, m, tw, N, tws * p, inv);
    cpx y[8];
    for (int k = 0; k < m; k++) {
        for (int q = 0; q < p; q++) y[q] = out[q * m + k];
        for (int r = 0; r < p; r++) {
            float sr = 0, si = 0;
            for (int q = 0; q < p; q++) {
                size_t idx = ((size_t)q * (size_t)(k + r * m) * (size_t)tws) % (size_t)N;
                float wr = tw[idx].r, wi = inv ? -tw[idx].i : tw[idx].i;
                sr += y[q].r * wr - y[q].i * wi;
                si += y[q].r * wi + y[q].i * wr;
            }
            out[r * m + k].r = sr;
            out[r * m + k].i = si;
        }
    }
}

static void fft_init(cpx *tw, int N) {
    for (int j = 0; j < N; j++) {
        double a = -2.0 * M_PI * j / N;
        tw[j].r = (float)cos(a);
        tw[j].i = (float)sin(a);
    }
}

// ---------------------------------------------------------------------------
// Kaldi fbank (povey window, preemphasis 0.97, DC removal, 80 mel, power, log)
// ---------------------------------------------------------------------------
static float g_fb_win[FB_LEN];
static float g_fb_mel[MEL][FB_PAD / 2 + 1];
static int g_fb_lo[MEL], g_fb_hi[MEL];
static cpx g_fb_tw[FB_PAD];
static int g_fb_ready;

static double mel_scale(double f) { return 1127.0 * log(1.0 + f / 700.0); }

static void fb_init(void) {
    if (g_fb_ready) return;
    for (int i = 0; i < FB_LEN; i++)
        g_fb_win[i] = (float)pow(0.5 - 0.5 * cos(2.0 * M_PI * i / (FB_LEN - 1)), 0.85);
    double lo = mel_scale(20.0), hi = mel_scale(8000.0), dl = (hi - lo) / (MEL + 1);
    for (int b = 0; b < MEL; b++) {
        double l = lo + b * dl, c = lo + (b + 1) * dl, r = lo + (b + 2) * dl;
        g_fb_lo[b] = FB_PAD / 2;
        g_fb_hi[b] = 0;
        for (int k = 0; k <= FB_PAD / 2; k++) {
            float w = 0.f;
            if (k < FB_PAD / 2) {
                double m = mel_scale(16000.0 / FB_PAD * k);
                double up = (m - l) / (c - l), dn = (r - m) / (r - c);
                double v = up < dn ? up : dn;
                w = v > 0 ? (float)v : 0.f;
            }
            g_fb_mel[b][k] = w;
            if (w > 0) {
                if (k < g_fb_lo[b]) g_fb_lo[b] = k;
                if (k + 1 > g_fb_hi[b]) g_fb_hi[b] = k + 1;
            }
        }
    }
    fft_init(g_fb_tw, FB_PAD);
    g_fb_ready = 1;
}

void dcr_nvc_fbank_frame(const float *x, float out[MEL]) {
    fb_init();
    float f[FB_LEN];
    double mean = 0;
    for (int i = 0; i < FB_LEN; i++) mean += x[i];
    mean /= FB_LEN;
    for (int i = 0; i < FB_LEN; i++) f[i] = x[i] - (float)mean;
    cpx in[FB_PAD], sp[FB_PAD];
    for (int i = FB_LEN - 1; i >= 1; i--) in[i].r = (f[i] - 0.97f * f[i - 1]) * g_fb_win[i];
    in[0].r = (f[0] - 0.97f * f[0]) * g_fb_win[0];
    for (int i = 0; i < FB_LEN; i++) in[i].i = 0;
    for (int i = FB_LEN; i < FB_PAD; i++) in[i].r = in[i].i = 0;
    fft_rec(in, 1, sp, FB_PAD, g_fb_tw, FB_PAD, 1, 0);
    float pw[FB_PAD / 2 + 1];
    for (int k = 0; k <= FB_PAD / 2; k++) pw[k] = sp[k].r * sp[k].r + sp[k].i * sp[k].i;
    for (int b = 0; b < MEL; b++) {
        float s = 0;
        for (int k = g_fb_lo[b]; k < g_fb_hi[b]; k++) s += pw[k] * g_fb_mel[b][k];
        out[b] = logf(s > 1.1920928955078125e-07f ? s : 1.1920928955078125e-07f);
    }
}

// ---------------------------------------------------------------------------
// GGUF
// ---------------------------------------------------------------------------
typedef struct { const uint8_t *p; size_t len, pos; int bad; } Rd;

static uint64_t rd_u(Rd *r, int bytes) {
    if (r->bad || r->pos + (size_t)bytes > r->len) { r->bad = 1; return 0; }
    uint64_t v = 0;
    for (int i = 0; i < bytes; i++) v |= (uint64_t)r->p[r->pos + i] << (8 * i);
    r->pos += bytes;
    return v;
}

static void rd_skip(Rd *r, uint64_t n) {
    if (r->bad || n > r->len - r->pos) { r->bad = 1; return; }
    r->pos += (size_t)n;
}

static int gg_scalar_size(uint32_t t) {
    switch (t) {
        case 0: case 1: case 7: return 1;
        case 2: case 3: return 2;
        case 4: case 5: case 6: return 4;
        case 10: case 11: case 12: return 8;
        default: return -1;
    }
}

static void gg_skip_value(Rd *r, uint32_t t, int depth) {
    if (depth > 3) { r->bad = 1; return; }
    int s = gg_scalar_size(t);
    if (s > 0) { rd_skip(r, (uint64_t)s); return; }
    if (t == 8) { uint64_t n = rd_u(r, 8); rd_skip(r, n); return; }
    if (t == 9) {
        uint32_t et = (uint32_t)rd_u(r, 4);
        uint64_t n = rd_u(r, 8);
        int es = gg_scalar_size(et);
        if (es > 0) {
            if (n > (r->len - r->pos) / (uint64_t)es) { r->bad = 1; return; }
            rd_skip(r, n * (uint64_t)es);
            return;
        }
        for (uint64_t i = 0; i < n && !r->bad; i++) gg_skip_value(r, et, depth + 1);
        return;
    }
    r->bad = 1;
}

static int64_t gg_int_value(Rd *r, uint32_t t, int *ok) {
    *ok = 1;
    switch (t) {
        case 0: return (int64_t)rd_u(r, 1);
        case 1: return (int8_t)rd_u(r, 1);
        case 2: return (int64_t)rd_u(r, 2);
        case 3: return (int16_t)rd_u(r, 2);
        case 4: return (int64_t)rd_u(r, 4);
        case 5: return (int32_t)rd_u(r, 4);
        case 10: return (int64_t)rd_u(r, 8);
        case 11: return (int64_t)rd_u(r, 8);
        default: *ok = 0; gg_skip_value(r, t, 0); return 0;
    }
}

static void seterr(char *err, size_t el, const char *fmt, const char *a) {
    if (err && el) snprintf(err, el, fmt, a ? a : "");
}

static int gg_parse(DCRNvc *v, char *err, size_t el) {
    Rd r = {v->base, v->len, 0, 0};
    if (rd_u(&r, 4) != 0x46554747u) { seterr(err, el, "not a GGUF file%s", NULL); return 0; }
    uint32_t ver = (uint32_t)rd_u(&r, 4);
    if (ver < 2 || ver > 3) { seterr(err, el, "unsupported GGUF version%s", NULL); return 0; }
    uint64_t nt = rd_u(&r, 8), nkv = rd_u(&r, 8);
    if (r.bad || nt == 0 || nt > 100000 || nkv > 100000) { seterr(err, el, "bad GGUF header%s", NULL); return 0; }
    uint64_t align = 32;
    struct { const char *k; int *dst; } want[] = {
        {"meanvc2.chunk_size", &v->chunk}, {"meanvc2.block_size", &v->block},
        {"meanvc2.asr_bn_window", &v->bn_win}, {"meanvc2.asr_bn_stride", &v->bn_stride},
        {"meanvc2.asr_offset_init", &v->off_init}, {"meanvc2.asr_offset_step", &v->off_step},
        {"meanvc2.asr_req_cache", &v->rcs},
    };
    for (uint64_t i = 0; i < nkv && !r.bad; i++) {
        uint64_t kl = rd_u(&r, 8);
        if (r.bad || kl > 4096 || kl > r.len - r.pos) { r.bad = 1; break; }
        const char *key = (const char *)r.p + r.pos;
        r.pos += (size_t)kl;
        uint32_t t = (uint32_t)rd_u(&r, 4);
        int matched = 0;
        for (size_t w = 0; w < sizeof(want) / sizeof(want[0]); w++) {
            if (strlen(want[w].k) == kl && !memcmp(key, want[w].k, kl)) {
                int ok;
                int64_t val = gg_int_value(&r, t, &ok);
                if (ok && val > 0 && val < 100000) *want[w].dst = (int)val;
                matched = 1;
            }
        }
        if (!matched && kl == 17 && !memcmp(key, "general.alignment", 17)) {
            int ok;
            int64_t val = gg_int_value(&r, t, &ok);
            if (ok && val > 0 && val <= 4096) align = (uint64_t)val;
            matched = 1;
        }
        if (!matched) gg_skip_value(&r, t, 0);
    }
    if (r.bad) { seterr(err, el, "corrupt GGUF metadata%s", NULL); return 0; }
    v->t = (GTensor *)calloc((size_t)nt, sizeof(GTensor));
    if (!v->t) { seterr(err, el, "out of memory%s", NULL); return 0; }
    v->nt = (int)nt;
    uint64_t *offs = (uint64_t *)calloc((size_t)nt, sizeof(uint64_t));
    if (!offs) { seterr(err, el, "out of memory%s", NULL); return 0; }
    for (uint64_t i = 0; i < nt && !r.bad; i++) {
        GTensor *g = &v->t[i];
        uint64_t nl = rd_u(&r, 8);
        if (r.bad || nl > 512 || nl > r.len - r.pos) { r.bad = 1; break; }
        g->name = (const char *)r.p + r.pos;
        g->nlen = (size_t)nl;
        r.pos += (size_t)nl;
        g->ndim = (int)rd_u(&r, 4);
        if (g->ndim < 1 || g->ndim > 4) { r.bad = 1; break; }
        g->n = 1;
        for (int d = 0; d < g->ndim; d++) {
            g->ne[d] = rd_u(&r, 8);
            if (g->ne[d] == 0 || g->ne[d] > (1u << 28)) r.bad = 1;
            g->n *= g->ne[d];
        }
        g->type = (int)rd_u(&r, 4);
        offs[i] = rd_u(&r, 8);
    }
    if (r.bad) { free(offs); seterr(err, el, "corrupt GGUF tensor table%s", NULL); return 0; }
    uint64_t data = (r.pos + align - 1) / align * align;
    for (int i = 0; i < v->nt; i++) {
        GTensor *g = &v->t[i];
        uint64_t bytes;
        if (g->type == GT_F32) bytes = g->n * 4;
        else if (g->type == GT_F16) bytes = g->n * 2;
        else if (g->type == GT_Q8_0) bytes = (g->ne[0] % 32) ? UINT64_MAX : g->n / 32 * 34;
        else bytes = 0;  // unsupported types are kept unbound; binding fails if needed
        if (bytes == UINT64_MAX || data + offs[i] > v->len || bytes > v->len - (data + offs[i])) {
            free(offs);
            seterr(err, el, "GGUF tensor out of bounds%s", NULL);
            return 0;
        }
        g->data = v->base + data + offs[i];
    }
    free(offs);
    return 1;
}

static const GTensor *gg_find(const DCRNvc *v, const char *name) {
    size_t l = strlen(name);
    for (int i = 0; i < v->nt; i++)
        if (v->t[i].nlen == l && !memcmp(v->t[i].name, name, l)) return &v->t[i];
    return NULL;
}

typedef struct { DCRNvc *v; char *err; size_t el; int bad; } Binder;

static void *own_alloc(DCRNvc *v, size_t bytes) {
    if (v->nowned == v->capowned) {
        int nc = v->capowned ? v->capowned * 2 : 64;
        void **np = (void **)realloc(v->owned, (size_t)nc * sizeof(void *));
        if (!np) return NULL;
        v->owned = np;
        v->capowned = nc;
    }
    void *p = calloc(1, bytes ? bytes : 1);
    if (p) v->owned[v->nowned++] = p;
    return p;
}

static const GTensor *bind_t(Binder *b, const char *name, uint64_t n) {
    if (b->bad) return NULL;
    const GTensor *g = gg_find(b->v, name);
    if (!g || g->n != n || !g->data) {
        b->bad = 1;
        seterr(b->err, b->el, g ? "tensor has wrong shape: %s" : "tensor missing: %s", name);
        return NULL;
    }
    return g;
}

// A float vector/array: direct pointer for F32, converted copy otherwise.
static const float *bind_f32(Binder *b, const char *name, uint64_t n) {
    const GTensor *g = bind_t(b, name, n);
    if (!g) return NULL;
    if (g->type == GT_F32 && ((uintptr_t)g->data & 3) == 0) return (const float *)g->data;
    float *o = (float *)own_alloc(b->v, (size_t)n * sizeof(float));
    if (!o) { b->bad = 1; seterr(b->err, b->el, "out of memory%s", NULL); return NULL; }
    if (g->type == GT_F32) memcpy(o, g->data, (size_t)n * 4);
    else if (g->type == GT_F16) for (uint64_t i = 0; i < n; i++) { uint16_t h; memcpy(&h, g->data + 2 * i, 2); o[i] = h2f(h); }
    else if (g->type == GT_Q8_0) {
        for (uint64_t blk = 0; blk < n / 32; blk++) {
            const uint8_t *q = g->data + blk * 34;
            uint16_t h; memcpy(&h, q, 2);
            float d = h2f(h);
            for (int j = 0; j < 32; j++) o[blk * 32 + j] = d * (float)(int8_t)q[2 + j];
        }
    } else { b->bad = 1; seterr(b->err, b->el, "unsupported tensor type: %s", name); return NULL; }
    return o;
}

static float *bind_f32_owned(Binder *b, const char *name, uint64_t n) {
    const float *p = bind_f32(b, name, n);
    if (!p) return NULL;
    for (int i = 0; i < b->v->nowned; i++) if (b->v->owned[i] == p) return (float *)p;
    float *o = (float *)own_alloc(b->v, (size_t)n * sizeof(float));
    if (!o) { b->bad = 1; return NULL; }
    memcpy(o, p, (size_t)n * sizeof(float));
    return o;
}

static Lin bind_lin(Binder *b, const char *pre, int in, int out, int bias) {
    Lin L = {0};
    char nm[160];
    snprintf(nm, sizeof nm, "%s.weight", pre);
    const GTensor *g = bind_t(b, nm, (uint64_t)in * out);
    if (!g) return L;
    if (g->type != GT_F32 && g->type != GT_F16 && g->type != GT_Q8_0) {
        b->bad = 1; seterr(b->err, b->el, "unsupported weight type: %s", nm); return L;
    }
    if (g->type == GT_Q8_0 && in % 32) { b->bad = 1; seterr(b->err, b->el, "bad Q8_0 row: %s", nm); return L; }
    if (g->type == GT_F32 && ((uintptr_t)g->data & 3)) {
        L.w = bind_f32(b, nm, (uint64_t)in * out);
        L.type = GT_F32;
    } else {
        L.w = g->data;
        L.type = g->type;
    }
    L.in = in;
    L.out = out;
    if (bias) {
        snprintf(nm, sizeof nm, "%s.bias", pre);
        L.b = bind_f32(b, nm, (uint64_t)out);
    }
    if (b->v->ws_cap < (size_t)in * 64) b->v->ws_cap = (size_t)in * 64;
    return L;
}

static Norm bind_norm(Binder *b, const char *pre, int d) {
    Norm n;
    char nm[160];
    snprintf(nm, sizeof nm, "%s.weight", pre);
    n.w = bind_f32(b, nm, (uint64_t)d);
    snprintf(nm, sizeof nm, "%s.bias", pre);
    n.b = bind_f32(b, nm, (uint64_t)d);
    return n;
}

// y[M][out] = x[M][in] * W^T + b
// Rows [r0, r0 + nr) of a quantized/half weight as floats.
static void dequant_rows(const Lin *L, int r0, int nr, float *dst) {
    if (L->type == GT_F16) {
        const uint8_t *src = (const uint8_t *)L->w + (size_t)r0 * L->in * 2;
        size_t cnt = (size_t)nr * L->in;
#if defined(__aarch64__)
        const __fp16 *hp = (const __fp16 *)(const void *)src;
        for (size_t i = 0; i < cnt; i++) dst[i] = (float)hp[i];
#else
        for (size_t i = 0; i < cnt; i++) { uint16_t h; memcpy(&h, src + 2 * i, 2); dst[i] = h2f(h); }
#endif
    } else {
        size_t bpr = (size_t)L->in / 32;
        const uint8_t *src = (const uint8_t *)L->w + (size_t)r0 * bpr * 34;
        size_t nb = (size_t)nr * bpr;
        for (size_t blk = 0; blk < nb; blk++) {
            const uint8_t *q = src + blk * 34;
            uint16_t h;
            memcpy(&h, q, 2);
            float d = h2f(h);
            const int8_t *qs = (const int8_t *)(q + 2);
            float *o = dst + blk * 32;
            for (int j = 0; j < 32; j++) o[j] = d * (float)qs[j];
        }
    }
}

static void lin(DCRNvc *v, const Lin *L, const float *x, int M, float *y) {
    if (L->type == GT_F32) {
        gemm_nt(M, L->out, L->in, x, L->in, (const float *)L->w, L->in, y, L->out);
#if NVC_NEON
    } else if (L->type == GT_Q8_0) {
        // sixteen outputs at a time: the weights of one tile stay in L1 for all rows of x
        for (int r0 = 0; r0 < L->out; r0 += 16)
            neon_mul(M, r0, L->out - r0 < 16 ? L->out : r0 + 16, L->in, x, L->in, L->w, 0, 1, y, L->out);
#endif
    } else {
        int tile = (int)(v->ws_cap / (size_t)L->in);
        if (tile < 1) tile = 1;
        if (tile > L->out) tile = L->out;
        for (int r0 = 0; r0 < L->out; r0 += tile) {
            int nr = L->out - r0 < tile ? L->out - r0 : tile;
            dequant_rows(L, r0, nr, v->ws);
            gemm_nt(M, nr, L->in, x, L->in, v->ws, L->in, y + r0, L->out);
        }
    }
    if (L->b)
        for (int m = 0; m < M; m++) {
            float *r = y + (size_t)m * L->out;
            for (int o = 0; o < L->out; o++) r[o] += L->b[o];
        }
}

// ---------------------------------------------------------------------------
// Create / destroy
// ---------------------------------------------------------------------------
static inline int sched_slot(int n, int s) { return n * (n - 1) / 2 + s; }

static void precompute_time(DCRNvc *v, const Lin tm[2][2], const Lin *adaln, const Lin *fin) {
    for (int n = 1; n <= DCR_NVC_MAX_STEPS; n++)
    for (int s = 0; s < n; s++) {
        const float dt = 1.f / (float)n;
        float tv[2] = {1.f - dt * (float)s, 0.f};  // (t, r) of the MeanFlow step
        tv[1] = tv[0] - dt > 0.f ? tv[0] - dt : 0.f;
        const int slot = sched_slot(n, s);
        float emb[D_D] = {0};
        for (int w = 0; w < 2; w++) {
            float fe[256], h1[D_D], h2[D_D];
            const float lg = logf(10000.f) / 127.f;
            for (int i = 0; i < 128; i++) {
                float f = expf((float)i * -lg);
                float a = 1000.f * tv[w] * f;
                fe[i] = sinf(a);
                fe[128 + i] = cosf(a);
            }
            lin(v, &tm[w][0], fe, 1, h1);
            for (int i = 0; i < D_D; i++) h1[i] = silu(h1[i]);
            lin(v, &tm[w][1], h1, 1, h2);
            for (int i = 0; i < D_D; i++) emb[i] += h2[i];
        }
        for (int i = 0; i < D_D; i++) emb[i] = silu(emb[i]);
        for (int bl = 0; bl < D_NB; bl++) lin(v, &adaln[bl], emb, 1, v->mod[slot][bl]);
        lin(v, fin, emb, 1, v->modf[slot]);
    }
}

void dcr_nvc_destroy(DCRNvc *v) {
    if (!v) return;
    for (int i = 0; i < v->nowned; i++) free(v->owned[i]);
    free(v->owned);
    free(v->t);
    free(v->attK); free(v->attV); free(v->kvK); free(v->kvV); free(v->outq); free(v->ws);
    free(v->s_a); free(v->s_b); free(v->s_c); free(v->s_d); free(v->s_e); free(v->s_f); free(v->s_g); free(v->s_h);
    free(v);
}

DCRNvc *dcr_nvc_create(const void *gguf, size_t len, char *err, size_t el) {
    if (err && el) err[0] = 0;
    if (!gguf || len < 64) { seterr(err, el, "no model data%s", NULL); return NULL; }
    fb_init();
    DCRNvc *v = (DCRNvc *)calloc(1, sizeof(DCRNvc));
    if (!v) { seterr(err, el, "out of memory%s", NULL); return NULL; }
    v->base = (const uint8_t *)gguf;
    v->len = len;
    if (!gg_parse(v, err, el)) { dcr_nvc_destroy(v); return NULL; }
    /* The authors' runtime keeps 8 content frames (~0.3 s) of encoder history. 48 (~1.9 s) reads
       Russian much better: Whisper CER on 24 FLEURS-ru phrases x 4 voices 17.7% -> 13.3%, with
       the same compute per call (attention over 52 instead of 12 keys is a rounding error). */
    if (v->rcs > 0 && v->rcs < DCR_NVC_ASR_HISTORY) {
        v->off_init += DCR_NVC_ASR_HISTORY - v->rcs;
        v->rcs = DCR_NVC_ASR_HISTORY;
    }
#ifdef NVC_EXPERIMENT
    if (getenv("NVC_RCS")) { v->rcs = atoi(getenv("NVC_RCS")); v->off_init = v->rcs; }
#endif
    if (v->chunk <= 0 || v->block <= 0 || v->block > 4 || v->chunk > 28 || v->bn_win < 11 || v->bn_stride <= 0 ||
        v->rcs <= 0 || v->rcs > 56 || v->off_step <= 0 || v->off_init < v->rcs) {
        seterr(err, el, "model parameters missing or unsupported%s", NULL);
        dcr_nvc_destroy(v);
        return NULL;
    }
    v->L = v->chunk + v->block;
    v->t1 = (v->bn_win - 3) / 2 + 1;
    v->f1 = (MEL - 3) / 2 + 1;
    v->t2 = (v->t1 - 3) / 2 + 1;
    v->f2 = (v->f1 - 3) / 2 + 1;
    v->nbn = v->t2;
    if (v->nbn * 4 != v->bn_stride || v->nbn != v->off_step || v->nbn > 8 || A_D * v->f2 != 4864) {
        seterr(err, el, "model shape mismatch%s", NULL);
        dcr_nvc_destroy(v);
        return NULL;
    }
    for (int b = 0; b < D_NB; b++) v->maxkv[b] = (kTp[b] + 1) * v->chunk;

    Binder B = {v, err, el, 0};
    char nm[160];
    // content encoder
    v->c0w = bind_f32(&B, "asr.m.encoder.embed.conv.0.weight", 256 * 9);
    v->c0b = bind_f32(&B, "asr.m.encoder.embed.conv.0.bias", 256);
    v->c2w = bind_f32(&B, "asr.m.encoder.embed.conv.2.weight", 256 * 256 * 9);
    v->c2b = bind_f32(&B, "asr.m.encoder.embed.conv.2.bias", 256);
    v->emb_out = bind_lin(&B, "asr.m.encoder.embed.out.0", 4864, A_D, 1);
    {
        const GTensor *pe = gg_find(v, "asr.m.encoder.embed.pos_enc.pe");
        if (pe && pe->n % A_D == 0 && pe->n / A_D >= 4096) {
            v->pe_rows = (int)(pe->n / A_D);
            v->pe = bind_f32(&B, "asr.m.encoder.embed.pos_enc.pe", pe->n);
        } else {
            v->pe_rows = 4096 + 64;
            float *p = (float *)own_alloc(v, (size_t)v->pe_rows * A_D * sizeof(float));
            if (!p) B.bad = 1;
            else
                for (int pos = 0; pos < v->pe_rows; pos++)
                    for (int i = 0; i < A_D / 2; i++) {
                        double dv = exp(-(2.0 * i) * log(10000.0) / A_D);
                        p[pos * A_D + 2 * i] = (float)sin(pos * dv);
                        p[pos * A_D + 2 * i + 1] = (float)cos(pos * dv);
                    }
            v->pe = p;
        }
    }
    for (int l = 0; l < A_NL; l++) {
        AsrLayer *a = &v->al[l];
        char p[96];
#define AP(s) (snprintf(p, sizeof p, "asr.m.encoder.encoders.%d.%s", l, s), p)
        a->ffm = bind_norm(&B, AP("norm_ff_macaron"), A_D);
        a->mha = bind_norm(&B, AP("norm_mha"), A_D);
        a->conv = bind_norm(&B, AP("norm_conv"), A_D);
        a->ff = bind_norm(&B, AP("norm_ff"), A_D);
        a->fin = bind_norm(&B, AP("norm_final"), A_D);
        a->ffm1 = bind_lin(&B, AP("feed_forward_macaron.w_1"), A_D, A_FF, 1);
        a->ffm2 = bind_lin(&B, AP("feed_forward_macaron.w_2"), A_FF, A_D, 1);
        a->ff1 = bind_lin(&B, AP("feed_forward.w_1"), A_D, A_FF, 1);
        a->ff2 = bind_lin(&B, AP("feed_forward.w_2"), A_FF, A_D, 1);
        a->q = bind_lin(&B, AP("self_attn.linear_q"), A_D, A_D, 1);
        a->k = bind_lin(&B, AP("self_attn.linear_k"), A_D, A_D, 1);
        a->v = bind_lin(&B, AP("self_attn.linear_v"), A_D, A_D, 1);
        a->o = bind_lin(&B, AP("self_attn.linear_out"), A_D, A_D, 1);
        a->pos = bind_lin(&B, AP("self_attn.linear_pos"), A_D, A_D, 0);
        a->pbu = bind_f32(&B, AP("self_attn.pos_bias_u"), A_H * A_DK);
        a->pbv = bind_f32(&B, AP("self_attn.pos_bias_v"), A_H * A_DK);
        a->pw1 = bind_lin(&B, AP("conv_module.streaming_conv.pointwise_conv1"), A_D, 2 * A_D, 1);
        a->pw2 = bind_lin(&B, AP("conv_module.streaming_conv.pointwise_conv2"), A_D, A_D, 1);
        a->dww = bind_f32(&B, AP("conv_module.streaming_conv.depthwise_conv.weight"), A_D * A_KC);
        a->dwb = bind_f32(&B, AP("conv_module.streaming_conv.depthwise_conv.bias"), A_D);
        a->cn = bind_norm(&B, AP("conv_module.streaming_conv.norm"), A_D);
#undef AP
    }
    v->after = bind_norm(&B, "asr.m.encoder.after_norm", A_D);

    // DiT
    v->gk0 = bind_lin(&B, "vc.gtm.mlp_k.0", SPK, SPK, 1);
    v->gk2 = bind_lin(&B, "vc.gtm.mlp_k.2", SPK, SLOTS * SPK, 1);
    v->gv0 = bind_lin(&B, "vc.gtm.mlp_v.0", SPK, SPK, 1);
    v->gv2 = bind_lin(&B, "vc.gtm.mlp_v.2", SPK, SLOTS * SPK, 1);
    v->kprior = bind_f32(&B, "vc.gtm.k_prior", SLOTS * SPK);
    v->vprior = bind_f32(&B, "vc.gtm.v_prior", SLOTS * SPK);
    v->gnk = bind_norm(&B, "vc.gtm.norm_k", SPK);
    v->gnv = bind_norm(&B, "vc.gtm.norm_v", SPK);
    v->tq = bind_lin(&B, "vc.temporal_timbre.q_proj", A_D, D_IN, 1);
    v->tk = bind_lin(&B, "vc.temporal_timbre.k_proj", SPK, D_IN, 1);
    v->tv = bind_lin(&B, "vc.temporal_timbre.v_proj", SPK, D_IN, 1);
    v->to = bind_lin(&B, "vc.temporal_timbre.out_proj", D_IN, A_D, 1);
    v->tn = bind_norm(&B, "vc.temporal_timbre.attn_norm", A_D);
    {
        const float *w = bind_f32(&B, "vc.input_embed.proj.weight", (uint64_t)D_D * 592);
        v->inb = bind_f32(&B, "vc.input_embed.proj.bias", D_D);
        v->Wx = (float *)own_alloc(v, (size_t)D_D * MEL * sizeof(float));
        v->Wc = (float *)own_alloc(v, (size_t)D_D * 512 * sizeof(float));
        if (w && v->Wx && v->Wc)
            for (int o = 0; o < D_D; o++) {
                memcpy(v->Wx + (size_t)o * MEL, w + (size_t)o * 592, MEL * sizeof(float));
                memcpy(v->Wc + (size_t)o * 512, w + (size_t)o * 592 + MEL, 512 * sizeof(float));
            }
        else B.bad = 1;
    }
    Lin adaln[D_NB], fin, tm[2][2];
    for (int b = 0; b < D_NB; b++) {
        DitBlock *d = &v->db[b];
        char p[96];
#define DP(s) (snprintf(p, sizeof p, "vc.transformer_blocks.%d.%s", b, s), p)
        d->q = bind_lin(&B, DP("attn.to_q"), D_D, D_IN, 1);
        d->k = bind_lin(&B, DP("attn.to_k"), D_D, D_IN, 1);
        d->v = bind_lin(&B, DP("attn.to_v"), D_D, D_IN, 1);
        d->o = bind_lin(&B, DP("attn.to_out.0"), D_IN, D_D, 1);
        d->qn = bind_f32(&B, DP("attn.q_norm.weight"), D_DH);
        d->kn = bind_f32(&B, DP("attn.k_norm.weight"), D_DH);
        d->f1 = bind_lin(&B, DP("ff.ff.0.0"), D_D, D_FF, 1);
        d->f2 = bind_lin(&B, DP("ff.ff.2"), D_FF, D_D, 1);
        adaln[b] = bind_lin(&B, DP("attn_norm.linear"), D_D, 6 * D_D, 1);
#undef DP
    }
    fin = bind_lin(&B, "vc.norm_out.linear", D_D, 2 * D_D, 1);
    tm[0][0] = bind_lin(&B, "vc.t_time_embed.time_mlp.0", 256, D_D, 1);
    tm[0][1] = bind_lin(&B, "vc.t_time_embed.time_mlp.2", D_D, D_D, 1);
    tm[1][0] = bind_lin(&B, "vc.r_time_embed.time_mlp.0", 256, D_D, 1);
    tm[1][1] = bind_lin(&B, "vc.r_time_embed.time_mlp.2", D_D, D_D, 1);
    v->proj = bind_lin(&B, "vc.proj_out", D_D, MEL, 1);
    v->inv_freq = bind_f32(&B, "vc.rotary_embed.inv_freq", D_DH / 2);

    // vocoder
    {
        const float *w = bind_f32(&B, "vocos.backbone.embed.weight", (uint64_t)V_D * MEL * V_K);
        v->vemb_w = (float *)own_alloc(v, (size_t)V_D * MEL * V_K * sizeof(float));
        if (w && v->vemb_w) memcpy(v->vemb_w, w, (size_t)V_D * MEL * V_K * sizeof(float));
        else B.bad = 1;
    }
    v->vemb_b = bind_f32(&B, "vocos.backbone.embed.bias", V_D);
    v->vnorm = bind_norm(&B, "vocos.backbone.norm", V_D);
    v->vfin = bind_norm(&B, "vocos.backbone.final_layer_norm", V_D);
    for (int l = 0; l < V_NL; l++) {
        VocBlock *c = &v->vb[l];
        char p[96];
#define VP(s) (snprintf(p, sizeof p, "vocos.backbone.convnext.%d.%s", l, s), p)
        c->dww = bind_f32(&B, VP("dwconv.weight"), V_D * V_K);
        c->dwb = bind_f32(&B, VP("dwconv.bias"), V_D);
        c->gamma = bind_f32(&B, VP("gamma"), V_D);
        c->n = bind_norm(&B, VP("norm"), V_D);
        c->p1 = bind_lin(&B, VP("pwconv1"), V_D, V_I, 1);
        c->p2 = bind_lin(&B, VP("pwconv2"), V_I, V_D, 1);
#undef VP
    }
    v->vhead = bind_lin(&B, "vocos.head.out", V_D, 2 * NBIN, 1);
    (void)nm;
    (void)bind_f32_owned;
    if (B.bad) { dcr_nvc_destroy(v); return NULL; }

    for (int i = 0; i < NFFT; i++) v->win[i] = (float)(0.5 - 0.5 * cos(2.0 * M_PI * i / NFFT));
    fft_init(v->tw640, NFFT);

    // buffers
    if (v->ws_cap < 262144) v->ws_cap = 262144;
    v->ws = (float *)malloc(v->ws_cap * sizeof(float));
    v->attK = (float *)calloc((size_t)A_NL * A_H * v->rcs * A_DK, sizeof(float));
    v->attV = (float *)calloc((size_t)A_NL * A_H * v->rcs * A_DK, sizeof(float));
    v->kvK = (float *)calloc((size_t)D_NB * 64 * D_IN, sizeof(float));
    v->kvV = (float *)calloc((size_t)D_NB * 64 * D_IN, sizeof(float));
    v->outq = (float *)calloc(OUT_CAP, sizeof(float));
    size_t s1 = (size_t)256 * v->t1 * v->f1;                 // conv0 output
    size_t s2 = (size_t)v->t2 * v->f2 * 256 * 9;              // im2col
    size_t s3 = (size_t)(v->L + 64) * D_FF;                   // DiT/ASR hidden
    size_t s4 = (size_t)(2 * VOC_OV + 32) * V_I;              // vocoder hidden
    size_t s5 = (size_t)(NFFT + HOP * 48);                    // iSTFT
    size_t cap = s1;
    if (s2 > cap) cap = s2;
    if (s3 > cap) cap = s3;
    if (s4 > cap) cap = s4;
    if (s5 > cap) cap = s5;
    if ((size_t)64 * 2 * NBIN > cap) cap = (size_t)64 * 2 * NBIN;
    v->s_cap = cap;
    v->s_a = (float *)calloc(cap, sizeof(float));
    v->s_b = (float *)calloc(cap, sizeof(float));
    v->s_c = (float *)calloc(cap, sizeof(float));
    v->s_d = (float *)calloc(cap, sizeof(float));
    v->s_e = (float *)calloc(cap, sizeof(float));
    v->s_f = (float *)calloc(cap, sizeof(float));
    v->s_g = (float *)calloc(cap, sizeof(float));
    v->s_h = (float *)calloc(cap, sizeof(float));
    if (!v->ws || !v->attK || !v->attV || !v->kvK || !v->kvV || !v->outq || !v->s_a || !v->s_b || !v->s_c ||
        !v->s_d || !v->s_e || !v->s_f || !v->s_g || !v->s_h || v->maxkv[0] + v->L > 64) {
        seterr(err, el, "out of memory%s", NULL);
        dcr_nvc_destroy(v);
        return NULL;
    }
    precompute_time(v, tm, adaln, &fin);
    v->nsteps = 2;
    dcr_nvc_reset(v, 1);
    return v;
}

void dcr_nvc_set_steps(DCRNvc *v, int steps) {
    if (!v) return;
    v->nsteps = steps < 1 ? 1 : steps > DCR_NVC_MAX_STEPS ? DCR_NVC_MAX_STEPS : steps;
}

int dcr_nvc_get_steps(const DCRNvc *v) { return v ? v->nsteps : 0; }

void dcr_nvc_set_adaptive(DCRNvc *v, int on) { if (v) v->adaptive = on; }

void dcr_nvc_set_debug(DCRNvc *v, DCRNvcDebugFn fn, void *ctx) {
    if (!v) return;
    v->dbg = fn;
    v->dbg_ctx = ctx;
}

void dcr_nvc_set_speaker(DCRNvc *v, const float spk[SPK]) {
    if (!v || !spk) return;
    float h[SPK], *kv = v->s_a, *mem = v->s_b;
    for (int pass = 0; pass < 2; pass++) {
        const Lin *l0 = pass ? &v->gv0 : &v->gk0, *l2 = pass ? &v->gv2 : &v->gk2;
        const float *prior = pass ? v->vprior : v->kprior;
        const Norm *nn = pass ? &v->gnv : &v->gnk;
        lin(v, l0, spk, 1, h);
        for (int i = 0; i < SPK; i++) h[i] = silu(h[i]);
        lin(v, l2, h, 1, kv);
        for (int i = 0; i < SLOTS * SPK; i++) kv[i] += tanhf(prior[i]);
        layer_norm(kv, SLOTS, SPK, nn->w, nn->b, 1e-5f);
        lin(v, pass ? &v->tv : &v->tk, kv, SLOTS, mem);
        memcpy(pass ? v->tvv : v->tvk, mem, sizeof(float) * SLOTS * D_IN);
    }
    // speaker part of the input projection (+ bias)
    for (int o = 0; o < D_D; o++) {
        const float *w = v->Wc + (size_t)o * 512 + 256;
        float s = v->inb[o];
        for (int i = 0; i < SPK; i++) s += w[i] * spk[i];
        v->spkin[o] = s;
    }
    v->has_spk = 1;
}

static uint64_t rng_next(uint64_t *s) {
    uint64_t x = *s;
    x ^= x >> 12;
    x ^= x << 25;
    x ^= x >> 27;
    *s = x;
    return x * 0x2545F4914F6CDD1DULL;
}

static void rng_normal(uint64_t *s, float *o, int n) {
    for (int i = 0; i < n; i += 2) {
        double u1 = ((double)(rng_next(s) >> 11) + 0.5) * (1.0 / 9007199254740992.0);
        double u2 = ((double)(rng_next(s) >> 11) + 0.5) * (1.0 / 9007199254740992.0);
        double r = sqrt(-2.0 * log(u1)), a = 2.0 * M_PI * u2;
        o[i] = (float)(r * cos(a));
        if (i + 1 < n) o[i + 1] = (float)(r * sin(a));
    }
}

void dcr_nvc_reset(DCRNvc *v, uint64_t seed) {
    if (!v) return;
    v->smp_pos = v->smp_len = 0;
    v->fbn = 0;
    memset(v->attK, 0, sizeof(float) * A_NL * A_H * v->rcs * A_DK);
    memset(v->attV, 0, sizeof(float) * A_NL * A_H * v->rcs * A_DK);
    memset(v->cnn, 0, sizeof v->cnn);
    v->asr_off = v->off_init;
    v->has_prev = 0;
    v->bnn = 0;
    memset(v->kvlen, 0, sizeof v->kvlen);
    v->has_noise = 0;
    uint64_t s = seed * 0x9E3779B97F4A7C15ULL + 0x632BE59BD9B4E019ULL;
    v->rng = s ? s : 1;
    v->has_voc = 0;
    v->has_last = 0;
    v->out_r = v->out_n = 0;
}

// ---------------------------------------------------------------------------
// Content encoder (one call: bn_win fbank frames -> nbn content frames)
// ---------------------------------------------------------------------------
static void asr_call(DCRNvc *v, float out[][A_D]) {
    const int T = v->bn_win, t1 = v->t1, f1 = v->f1, t2 = v->t2, f2 = v->f2, n = v->nbn, C = v->rcs;
    float *c0 = v->s_a;  // [256][t1][f1]
    for (int o = 0; o < 256; o++) {
        const float *w = v->c0w + o * 9;
        for (int t = 0; t < t1; t++)
            for (int f = 0; f < f1; f++) {
                float s = v->c0b[o];
                for (int kh = 0; kh < 3; kh++)
                    for (int kw = 0; kw < 3; kw++) s += w[kh * 3 + kw] * v->fbq[2 * t + kh][2 * f + kw];
                c0[((size_t)o * t1 + t) * f1 + f] = s > 0 ? s : 0;
            }
    }
    (void)T;
    float *col = v->s_b;  // [t2*f2][256*9]
    for (int t = 0; t < t2; t++)
        for (int f = 0; f < f2; f++) {
            float *r = col + ((size_t)t * f2 + f) * 2304;
            for (int c = 0; c < 256; c++) {
                const float *src = c0 + (size_t)c * t1 * f1;
                for (int kh = 0; kh < 3; kh++)
                    for (int kw = 0; kw < 3; kw++) r[c * 9 + kh * 3 + kw] = src[(2 * t + kh) * f1 + 2 * f + kw];
            }
        }
    float *c2 = v->s_c;  // [t2*f2][256]
    gemm_nt(t2 * f2, 256, 2304, col, 2304, v->c2w, 2304, c2, 256);
    float *flat = v->s_a;  // [n][4864] laid out c*f2 + f
    for (int t = 0; t < t2; t++)
        for (int f = 0; f < f2; f++) {
            const float *r = c2 + ((size_t)t * f2 + f) * 256;
            for (int c = 0; c < 256; c++) {
                float s = r[c] + v->c2b[c];
                flat[(size_t)t * 4864 + c * f2 + f] = s > 0 ? s : 0;
            }
        }
    float *x = v->s_d;  // [n][256]
    lin(v, &v->emb_out, flat, n, x);
    for (int i = 0; i < n * A_D; i++) x[i] *= 16.f;

    // positional rows: pe[off - C .. off + n)
    if (v->asr_off >= 4000) v->asr_off = (v->asr_off - 4000 > C) ? v->asr_off - 4000 : C;
    int p0 = v->asr_off - C, np = C + n;
    if (p0 < 0) p0 = 0;
    if (p0 + np > v->pe_rows) p0 = v->pe_rows - np;
    const float *pe = v->pe + (size_t)p0 * A_D;

    float *h = v->s_e, *hid = v->s_b, *q = v->s_f, *k = v->s_g, *vv = v->s_h, *pp = v->s_c;
    for (int l = 0; l < A_NL; l++) {
        AsrLayer *a = &v->al[l];
        // macaron feed-forward
        memcpy(h, x, sizeof(float) * n * A_D);
        layer_norm(h, n, A_D, a->ffm.w, a->ffm.b, 1e-5f);
        lin(v, &a->ffm1, h, n, hid);
        for (int i = 0; i < n * A_FF; i++) hid[i] = silu(hid[i]);
        lin(v, &a->ffm2, hid, n, h);
        for (int i = 0; i < n * A_D; i++) x[i] += 0.5f * h[i];
        // relative-position self attention over [cache, chunk]
        memcpy(h, x, sizeof(float) * n * A_D);
        layer_norm(h, n, A_D, a->mha.w, a->mha.b, 1e-5f);
        lin(v, &a->q, h, n, q);
        lin(v, &a->k, h, n, k);
        lin(v, &a->v, h, n, vv);
        lin(v, &a->pos, pe, np, pp);
        float *att = hid;  // [n][256]
        float *cK = v->attK + (size_t)l * A_H * C * A_DK, *cV = v->attV + (size_t)l * A_H * C * A_DK;
        for (int hd = 0; hd < A_H; hd++) {
            float *hK = cK + (size_t)hd * C * A_DK, *hV = cV + (size_t)hd * C * A_DK;
            const float *bu = a->pbu + hd * A_DK, *bv = a->pbv + hd * A_DK;
            for (int i = 0; i < n; i++) {
                const float *qi = q + (size_t)i * A_D + hd * A_DK;
                float sc[64];
                for (int j = 0; j < C + n; j++) {
                    const float *kj = j < C ? hK + (size_t)j * A_DK : k + (size_t)(j - C) * A_D + hd * A_DK;
                    const float *pj = pp + (size_t)j * A_D + hd * A_DK;
                    float ac = 0, bd = 0;
                    for (int d = 0; d < A_DK; d++) {
                        ac += (qi[d] + bu[d]) * kj[d];
                        bd += (qi[d] + bv[d]) * pj[d];
                    }
                    sc[j] = (ac + bd) * 0.125f;
                }
                softmax_row(sc, C + n);
                float *oi = att + (size_t)i * A_D + hd * A_DK;
                for (int d = 0; d < A_DK; d++) oi[d] = 0;
                for (int j = 0; j < C + n; j++) {
                    const float *vj = j < C ? hV + (size_t)j * A_DK : vv + (size_t)(j - C) * A_D + hd * A_DK;
                    float pj = sc[j];
                    for (int d = 0; d < A_DK; d++) oi[d] += pj * vj[d];
                }
            }
            // keep the last C keys/values of [cache, chunk]
            float tmpK[64 * A_DK], tmpV[64 * A_DK];
            for (int j = 0; j < C; j++) {
                int src = j + n;  // index into [cache(C), chunk(n)]
                const float *ks = src < C ? hK + (size_t)src * A_DK : k + (size_t)(src - C) * A_D + hd * A_DK;
                const float *vs = src < C ? hV + (size_t)src * A_DK : vv + (size_t)(src - C) * A_D + hd * A_DK;
                memcpy(tmpK + j * A_DK, ks, sizeof(float) * A_DK);
                memcpy(tmpV + j * A_DK, vs, sizeof(float) * A_DK);
            }
            memcpy(hK, tmpK, sizeof(float) * C * A_DK);
            memcpy(hV, tmpV, sizeof(float) * C * A_DK);
        }
        lin(v, &a->o, att, n, h);
        for (int i = 0; i < n * A_D; i++) x[i] += h[i];
        // streaming convolution module (causal depthwise k9 over cache + chunk)
        memcpy(h, x, sizeof(float) * n * A_D);
        layer_norm(h, n, A_D, a->conv.w, a->conv.b, 1e-5f);
        float *xc = q;  // [8+n][256]
        memcpy(xc, v->cnn[l], sizeof(float) * A_CC * A_D);
        memcpy(xc + A_CC * A_D, h, sizeof(float) * n * A_D);
        memcpy(v->cnn[l], xc + (size_t)n * A_D, sizeof(float) * A_CC * A_D);
        float *pw = hid;  // [8+n][512]
        lin(v, &a->pw1, xc, A_CC + n, pw);
        float *g = k;  // [8+n][256]
        for (int t = 0; t < A_CC + n; t++)
            for (int c = 0; c < A_D; c++) g[t * A_D + c] = pw[t * 512 + c] * sigm(pw[t * 512 + 256 + c]);
        float *dw = vv;  // [n][256]
        for (int t = 0; t < n; t++)
            for (int c = 0; c < A_D; c++) {
                float s = a->dwb[c];
                const float *w = a->dww + c * A_KC;
                for (int kk = 0; kk < A_KC; kk++) s += w[kk] * g[(t + kk) * A_D + c];
                dw[t * A_D + c] = s;
            }
        layer_norm(dw, n, A_D, a->cn.w, a->cn.b, 1e-5f);
        for (int i = 0; i < n * A_D; i++) dw[i] = silu(dw[i]);
        lin(v, &a->pw2, dw, n, h);
        for (int i = 0; i < n * A_D; i++) x[i] += h[i];
        // feed-forward
        memcpy(h, x, sizeof(float) * n * A_D);
        layer_norm(h, n, A_D, a->ff.w, a->ff.b, 1e-5f);
        lin(v, &a->ff1, h, n, hid);
        for (int i = 0; i < n * A_FF; i++) hid[i] = silu(hid[i]);
        lin(v, &a->ff2, hid, n, h);
        for (int i = 0; i < n * A_D; i++) x[i] += 0.5f * h[i];
        layer_norm(x, n, A_D, a->fin.w, a->fin.b, 1e-5f);
    }
    layer_norm(x, n, A_D, v->after.w, v->after.b, 1e-5f);
    memcpy(out, x, sizeof(float) * n * A_D);
    v->asr_off += v->off_step;
}

// ---------------------------------------------------------------------------
// DiT step: L condition frames -> chunk mel frames
// ---------------------------------------------------------------------------
static void rope_vec(float *t, int pos, const float *inv_freq) {
    for (int i = 0; i < D_DH / 2; i++) {
        float a = (float)pos * inv_freq[i];
        float c = cosf(a), s = sinf(a);
        float x0 = t[2 * i], x1 = t[2 * i + 1];
        t[2 * i] = x0 * c - x1 * s;
        t[2 * i + 1] = x1 * c + x0 * s;
    }
}

static void rms_head(float *t, const float *w) {
    float s = 0;
    for (int d = 0; d < D_DH; d++) s += t[d] * t[d];
    float inv = 1.f / sqrtf(s / D_DH + 1e-6f);
    for (int d = 0; d < D_DH; d++) t[d] = t[d] * inv * w[d];
}

static void dit_step(DCRNvc *v, const float *cond, float *mel_out) {
    const int L = v->L, CH = v->chunk, BL = v->block;
    // timbre condition (depends only on content): TVT cross-attention to GTM slots
    float *tq = v->s_a, *tatt = v->s_b, *tc = v->s_c;
    lin(v, &v->tq, cond, L, tq);
    const float scale = 1.f / sqrtf((float)T_DH);
    for (int i = 0; i < L; i++)
        for (int hd = 0; hd < T_H; hd++) {
            const float *qi = tq + (size_t)i * D_IN + hd * T_DH;
            float sc[SLOTS];
            for (int s = 0; s < SLOTS; s++) {
                const float *ks = v->tvk + s * D_IN + hd * T_DH;
                float d = 0;
                for (int e = 0; e < T_DH; e++) d += qi[e] * ks[e];
                sc[s] = d * scale;
            }
            softmax_row(sc, SLOTS);
            float *o = tatt + (size_t)i * D_IN + hd * T_DH;
            for (int e = 0; e < T_DH; e++) o[e] = 0;
            for (int s = 0; s < SLOTS; s++) {
                const float *vs = v->tvv + s * D_IN + hd * T_DH;
                for (int e = 0; e < T_DH; e++) o[e] += sc[s] * vs[e];
            }
        }
    lin(v, &v->to, tatt, L, tc);
    layer_norm(tc, L, A_D, v->tn.w, v->tn.b, 1e-5f);
    // static part of the input projection: Wc[:, :256] * timbre + speaker part
    float *stat = v->s_d;  // [L][512]
    gemm_nt(L, D_D, 256, tc, 256, v->Wc, 512, stat, D_D);
    for (int i = 0; i < L; i++)
        for (int o = 0; o < D_D; o++) stat[(size_t)i * D_D + o] += v->spkin[o];

    float x[32 * MEL];
    rng_normal(&v->rng, x, L * MEL);
    /* Starting the flow from narrower noise (0.6 sigma) gives clearer words: Whisper CER on the
       24-phrase set 13.3-14.0% -> 11.7% on two noise seeds. It also dulls the top of the voice a
       little, which the core's clarity shelf puts back. */
    float temp = NVC_NOISE_TEMP;
#ifdef NVC_EXPERIMENT
    if (getenv("NVC_TEMP")) temp = (float)atof(getenv("NVC_TEMP"));
#endif
    for (int i = 0; i < L * MEL; i++) x[i] *= temp;
    if (v->has_noise) memcpy(x, v->noise_cache, sizeof(float) * BL * MEL);
    memcpy(v->noise_cache, x + (size_t)(L - BL) * MEL, sizeof(float) * BL * MEL);
    v->has_noise = 1;

    float *h = v->s_e, *nrm = v->s_f, *big = v->s_g, *aux = v->s_h;
    const int ns = v->nsteps;
    const float dt = 1.f / (float)ns;
    for (int s = 0; s < ns; s++) {
        const int last = (s == ns - 1), slot = sched_slot(ns, s);
        gemm_nt(L, D_D, MEL, x, MEL, v->Wx, MEL, h, D_D);
        for (int i = 0; i < L * D_D; i++) h[i] += stat[i];
        for (int b = 0; b < D_NB; b++) {
            DitBlock *d = &v->db[b];
            const float *m = v->mod[slot][b];
            const float *sh1 = m, *sc1 = m + D_D, *g1 = m + 2 * D_D, *sh2 = m + 3 * D_D, *sc2 = m + 4 * D_D,
                        *g2 = m + 5 * D_D;
            memcpy(nrm, h, sizeof(float) * L * D_D);
            layer_norm(nrm, L, D_D, NULL, NULL, 1e-6f);
            for (int i = 0; i < L; i++)
                for (int o = 0; o < D_D; o++) {
                    float *p = nrm + (size_t)i * D_D + o;
                    *p = *p * (1.f + sc1[o]) + sh1[o];
                }
            const int clen = v->kvlen[b], Lk = clen + L;
            float *Kall = big, *Vall = big + (size_t)64 * D_IN, *q = big + (size_t)128 * D_IN;
            float *cK = v->kvK + (size_t)b * 64 * D_IN, *cV = v->kvV + (size_t)b * 64 * D_IN;
            memcpy(Kall, cK, sizeof(float) * clen * D_IN);
            memcpy(Vall, cV, sizeof(float) * clen * D_IN);
            lin(v, &d->q, nrm, L, q);
            lin(v, &d->k, nrm, L, Kall + (size_t)clen * D_IN);
            lin(v, &d->v, nrm, L, Vall + (size_t)clen * D_IN);
            for (int i = 0; i < L; i++)
                for (int hd = 0; hd < D_H; hd++) {
                    rms_head(q + (size_t)i * D_IN + hd * D_DH, d->qn);
                    rms_head(Kall + (size_t)(clen + i) * D_IN + hd * D_DH, d->kn);
                }
            if (last) {  // cache = keys/values without the future block, newest maxkv rows
                int keep = Lk - BL, from = 0;
                if (keep > v->maxkv[b]) { from = keep - v->maxkv[b]; keep = v->maxkv[b]; }
                memmove(cK, Kall + (size_t)from * D_IN, sizeof(float) * keep * D_IN);
                memmove(cV, Vall + (size_t)from * D_IN, sizeof(float) * keep * D_IN);
                v->kvlen[b] = keep;
            }
            // RoPE (positions relative to the oldest cached key)
            for (int j = 0; j < Lk; j++)
                for (int hd = 0; hd < D_H; hd++) rope_vec(Kall + (size_t)j * D_IN + hd * D_DH, j, v->inv_freq);
            for (int i = 0; i < L; i++)
                for (int hd = 0; hd < D_H; hd++) rope_vec(q + (size_t)i * D_IN + hd * D_DH, Lk - L + i, v->inv_freq);
            float *att = aux;  // [L][128]
            const int tp = kTp[b], tf = kTf[b];
            for (int i = 0; i < L; i++) {
                int qi = Lk - L + i, ci = qi / CH;
                for (int hd = 0; hd < D_H; hd++) {
                    const float *qq = q + (size_t)i * D_IN + hd * D_DH;
                    float sc[64];
                    for (int j = 0; j < Lk; j++) {
                        int cj = j / CH;
                        int ok = (cj == ci) || (cj >= ci - tp && cj < ci) || (cj == ci + 1 && (j % CH) < BL * tf);
                        if (!ok) { sc[j] = -1.0e30f; continue; }
                        const float *kk = Kall + (size_t)j * D_IN + hd * D_DH;
                        float dd = 0;
                        for (int e = 0; e < D_DH; e++) dd += qq[e] * kk[e];
                        sc[j] = dd * 0.125f;
                    }
                    softmax_row(sc, Lk);
                    float *o = att + (size_t)i * D_IN + hd * D_DH;
                    for (int e = 0; e < D_DH; e++) o[e] = 0;
                    for (int j = 0; j < Lk; j++) {
                        if (sc[j] == 0.f) continue;
                        const float *vj = Vall + (size_t)j * D_IN + hd * D_DH;
                        for (int e = 0; e < D_DH; e++) o[e] += sc[j] * vj[e];
                    }
                }
            }
            lin(v, &d->o, att, L, nrm);
            for (int i = 0; i < L; i++)
                for (int o = 0; o < D_D; o++) h[(size_t)i * D_D + o] += g1[o] * nrm[(size_t)i * D_D + o];
            memcpy(nrm, h, sizeof(float) * L * D_D);
            layer_norm(nrm, L, D_D, NULL, NULL, 1e-6f);
            for (int i = 0; i < L; i++)
                for (int o = 0; o < D_D; o++) {
                    float *p = nrm + (size_t)i * D_D + o;
                    *p = *p * (1.f + sc2[o]) + sh2[o];
                }
            float *ff = big;  // [L][1024]
            lin(v, &d->f1, nrm, L, ff);
            for (int i = 0; i < L * D_FF; i++) ff[i] = gelu_tanh(ff[i]);
            lin(v, &d->f2, ff, L, nrm);
            for (int i = 0; i < L; i++)
                for (int o = 0; o < D_D; o++) h[(size_t)i * D_D + o] += g2[o] * nrm[(size_t)i * D_D + o];
        }
        const float *fsc = v->modf[slot], *fsh = v->modf[slot] + D_D;
        memcpy(nrm, h, sizeof(float) * L * D_D);
        layer_norm(nrm, L, D_D, NULL, NULL, 1e-6f);
        for (int i = 0; i < L; i++)
            for (int o = 0; o < D_D; o++) {
                float *p = nrm + (size_t)i * D_D + o;
                *p = *p * (1.f + fsc[o]) + fsh[o];
            }
        float u[32 * MEL];
        lin(v, &v->proj, nrm, L, u);
        for (int i = 0; i < L * MEL; i++) x[i] -= dt * u[i];
    }
    memcpy(mel_out, x, sizeof(float) * CH * MEL);
}

// ---------------------------------------------------------------------------
// Vocoder: T mel frames -> (T-1)*HOP samples (iSTFT, center=True)
// ---------------------------------------------------------------------------
static int vocode(DCRNvc *v, const float *mel, int T, float *wav) {
    float *col = v->s_a, *x = v->s_b, *hb = v->s_c, *big = v->s_d;
    // embed conv (k7, pad 3) via im2col: col[t][c*7+k] = mel[t+k-3][c]
    for (int t = 0; t < T; t++)
        for (int c = 0; c < MEL; c++)
            for (int k = 0; k < V_K; k++) {
                int tt = t + k - 3;
                col[(size_t)t * MEL * V_K + c * V_K + k] = (tt >= 0 && tt < T) ? (mel[(size_t)tt * MEL + c] + 1.f) * 0.5f : 0.f;
            }
    gemm_nt(T, V_D, MEL * V_K, col, MEL * V_K, v->vemb_w, MEL * V_K, x, V_D);
    for (int t = 0; t < T; t++)
        for (int o = 0; o < V_D; o++) x[(size_t)t * V_D + o] += v->vemb_b[o];
    layer_norm(x, T, V_D, v->vnorm.w, v->vnorm.b, 1e-6f);
    for (int l = 0; l < V_NL; l++) {
        VocBlock *c = &v->vb[l];
        for (int t = 0; t < T; t++)
            for (int ch = 0; ch < V_D; ch++) {
                float s = c->dwb[ch];
                const float *w = c->dww + ch * V_K;
                for (int k = 0; k < V_K; k++) {
                    int tt = t + k - 3;
                    if (tt >= 0 && tt < T) s += w[k] * x[(size_t)tt * V_D + ch];
                }
                hb[(size_t)t * V_D + ch] = s;
            }
        layer_norm(hb, T, V_D, c->n.w, c->n.b, 1e-6f);
        lin(v, &c->p1, hb, T, big);
        for (int i = 0; i < T * V_I; i++) big[i] = gelu_erf(big[i]);
        lin(v, &c->p2, big, T, hb);
        for (int i = 0; i < T * V_D; i++) x[i] += c->gamma[i % V_D] * hb[i];
    }
    layer_norm(x, T, V_D, v->vfin.w, v->vfin.b, 1e-6f);
    float *ho = big;  // [T][642]
    lin(v, &v->vhead, x, T, ho);
    // iSTFT
    const int olen = NFFT + HOP * (T - 1);
    float *ola = v->s_e, *env = v->s_f;
    memset(ola, 0, sizeof(float) * olen);
    memset(env, 0, sizeof(float) * olen);
    cpx sp[NFFT], td[NFFT];
    for (int t = 0; t < T; t++) {
        const float *r = ho + (size_t)t * 2 * NBIN;
        for (int kb = 0; kb < NBIN; kb++) {
            float mg = expf(r[kb]);
            if (mg > 100.f) mg = 100.f;
            float ph = r[NBIN + kb];
            sp[kb].r = mg * cosf(ph);
            sp[kb].i = mg * sinf(ph);
        }
        sp[0].i = 0;
        sp[NBIN - 1].i = 0;
        for (int kb = 1; kb < NBIN - 1; kb++) { sp[NFFT - kb].r = sp[kb].r; sp[NFFT - kb].i = -sp[kb].i; }
        fft_rec(sp, 1, td, NFFT, v->tw640, NFFT, 1, 1);
        float *dst = ola + t * HOP, *ev = env + t * HOP;
        for (int i = 0; i < NFFT; i++) {
            dst[i] += td[i].r * (1.f / NFFT) * v->win[i];
            ev[i] += v->win[i] * v->win[i];
        }
    }
    const int pad = NFFT / 2, n = olen - 2 * pad;
    for (int i = 0; i < n; i++) {
        float e = env[pad + i];
        wav[i] = e > 1e-11f ? ola[pad + i] / e : 0.f;
    }
    return n;
}

// ---------------------------------------------------------------------------
// Streaming driver
// ---------------------------------------------------------------------------
static void out_push(DCRNvc *v, const float *x, int n) {
    for (int i = 0; i < n; i++) {
        if (v->out_n == OUT_CAP) { v->out_r = (v->out_r + 1) % OUT_CAP; v->out_n--; }
        v->outq[(v->out_r + v->out_n) % OUT_CAP] = x[i];
        v->out_n++;
    }
    v->st.out_samples += (uint64_t)n;
}

static void run_dit_and_vocoder(DCRNvc *v) {
    while (v->bnn >= v->L) {
        float mel[32 * MEL];
        double t0 = now_ms();
        dit_step(v, &v->bnb[0][0], mel);
        double t1 = now_ms();
        v->st.dit_ms += t1 - t0;
        v->st.dit_steps++;
        if (v->dbg) v->dbg(v->dbg_ctx, 2, mel, v->chunk, MEL);
        memmove(v->bnb[0], v->bnb[v->chunk], sizeof(float) * (v->bnn - v->chunk) * A_D);
        v->bnn -= v->chunk;
        // vocoder with 2-frame overlap and a 160-sample crossfade
        float vin[(VOC_OV + 32) * MEL];
        int T = 0;
        if (v->has_voc) { memcpy(vin, v->voc_cache, sizeof v->voc_cache); T = VOC_OV; }
        memcpy(vin + (size_t)T * MEL, mel, sizeof(float) * v->chunk * MEL);
        T += v->chunk;
        memcpy(v->voc_cache, vin + (size_t)(T - VOC_OV) * MEL, sizeof v->voc_cache);
        v->has_voc = 1;
        float *wav = v->s_g;
        int n = vocode(v, vin, T, wav);
        if (v->has_last) {
            float tmp[HOP];
            for (int i = 0; i < HOP; i++) {
                float dn = 1.f - (float)i / (HOP - 1), up = (float)i / (HOP - 1);
                tmp[i] = v->last_wav[i] * dn + wav[i] * up;
            }
            out_push(v, tmp, HOP);
            out_push(v, wav + HOP, n - 2 * HOP);
        } else {
            out_push(v, wav, n - HOP);
        }
        memcpy(v->last_wav, wav + n - HOP, sizeof v->last_wav);
        v->has_last = 1;
        v->st.voc_ms += now_ms() - t1;
    }
}

static void on_frame_net(DCRNvc *v, const float *fb);

static void on_frame(DCRNvc *v, const float *fb) {
    const double t0 = now_ms();
    on_frame_net(v, fb);
    v->win_ms += now_ms() - t0;
    if (++v->win_frames < 150) return;  // 1.5 s of speech
    if (v->adaptive && v->win_ms > 0.8 * 10.0 * v->win_frames && v->nsteps > 1) v->nsteps--;
    v->win_ms = 0;
    v->win_frames = 0;
}

static void on_frame_net(DCRNvc *v, const float *fb) {
    memcpy(v->fbq[v->fbn++], fb, sizeof(float) * MEL);
    if (v->fbn < v->bn_win) return;
    float enc[16][A_D];
    double t0 = now_ms();
    asr_call(v, enc);
    v->st.asr_ms += now_ms() - t0;
    v->st.asr_calls++;
    memmove(v->fbq[0], v->fbq[v->bn_stride], sizeof(float) * (v->fbn - v->bn_stride) * MEL);
    v->fbn -= v->bn_stride;
    const int n = v->nbn, up = v->nbn * 4;
    if (v->dbg) v->dbg(v->dbg_ctx, 0, &enc[0][0], n, A_D);
    // linear upsampling to 4 frames per content frame (align_corners, drop first)
    float pts[17][A_D];
    int P = 0;
    if (v->has_prev) memcpy(pts[P++], v->enc_prev, sizeof v->enc_prev);
    for (int i = 0; i < n; i++) memcpy(pts[P++], enc[i], sizeof(float) * A_D);
    memcpy(v->enc_prev, enc[n - 1], sizeof v->enc_prev);
    v->has_prev = 1;
    if (v->bnn + up > BNB_CAP) {  // cannot happen in normal flow; keep the newest frames
        int drop = v->bnn + up - BNB_CAP;
        memmove(v->bnb[0], v->bnb[drop], sizeof(float) * (v->bnn - drop) * A_D);
        v->bnn -= drop;
    }
    float *dst0 = v->bnb[v->bnn];
    for (int m = 1; m <= up; m++) {
        float pos = (float)m * (float)(P - 1) / (float)up;
        int i0 = (int)pos;
        if (i0 >= P - 1) i0 = P - 1;
        float fr = pos - (float)i0;
        float *dst = dst0 + (size_t)(m - 1) * A_D;
        if (i0 == P - 1)
            memcpy(dst, pts[i0], sizeof(float) * A_D);
        else
            for (int c = 0; c < A_D; c++) dst[c] = pts[i0][c] + (pts[i0 + 1][c] - pts[i0][c]) * fr;
    }
    if (v->dbg) v->dbg(v->dbg_ctx, 1, dst0, up, A_D);
    v->bnn += up;
    if (v->has_spk) run_dit_and_vocoder(v);
    else v->bnn = 0;
}

size_t dcr_nvc_process(DCRNvc *v, const float *in, size_t n, float *out, size_t cap) {
    if (!v) return 0;
    v->st.in_samples += n;
    size_t i = 0;
    while (i < n) {
        if (v->smp_pos > 0 && v->smp_len + (SMP_CAP / 4) > SMP_CAP) {
            memmove(v->smp, v->smp + v->smp_pos, sizeof(float) * (v->smp_len - v->smp_pos));
            v->smp_len -= v->smp_pos;
            v->smp_pos = 0;
        }
        size_t room = (size_t)(SMP_CAP - v->smp_len), take = n - i < room ? n - i : room;
        for (size_t k = 0; k < take; k++) v->smp[v->smp_len + k] = in[i + k] * 32768.f;
        v->smp_len += (int)take;
        i += take;
        while (v->smp_len - v->smp_pos >= FB_LEN) {
            float fb[MEL];
            dcr_nvc_fbank_frame(v->smp + v->smp_pos, fb);
            v->smp_pos += FB_HOP;
            on_frame(v, fb);
        }
    }
    size_t w = 0;
    while (w < cap && v->out_n > 0) {
        out[w++] = v->outq[v->out_r];
        v->out_r = (v->out_r + 1) % OUT_CAP;
        v->out_n--;
    }
    return w;
}

size_t dcr_nvc_pending(const DCRNvc *v) { return v ? v->out_n : 0; }

int dcr_nvc_hop_samples(const DCRNvc *v) { return v ? v->bn_stride * FB_HOP : 0; }

void dcr_nvc_get_stats(const DCRNvc *v, DCRNvcStats *st) {
    if (!v || !st) return;
    *st = v->st;
}

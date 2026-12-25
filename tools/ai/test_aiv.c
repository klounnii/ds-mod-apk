/* AI voice plumbing: resampler, fbank sanity, and the threaded core driven like a mic callback
   with a stand-in network that has the real one's bursty output timing (no model file needed). */
#if !defined(__APPLE__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#include "../../app/src/main/cpp/DCRAIVoiceCore.h"
#include "../../app/src/main/cpp/DCRNeuralVC.h"
#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define PI 3.14159265358979323846

static double tone_amp(const float *x, size_t n, double f, double sr) {
    double c = 0, s = 0;
    for (size_t i = 0; i < n; ++i) {
        c += x[i] * cos(2 * PI * f * i / sr);
        s += x[i] * sin(2 * PI * f * i / sr);
    }
    return 2.0 * sqrt(c * c + s * s) / (double)n;
}

static void test_resampler(void) {
    static float in[48000], out[48000];
    /* 48k -> 16k: 1 kHz passes at unity, 12 kHz (would alias to 4 kHz) is removed */
    for (int k = 0; k < 2; ++k) {
        double f = k ? 12000.0 : 1000.0;
        for (int i = 0; i < 48000; ++i) in[i] = (float)(0.5 * sin(2 * PI * f * i / 48000.0));
        DCRAIVResampler *r = dcr_aiv_rs_create(48000, 16000, 2048);
        size_t m = 0;
        for (int i = 0; i < 48000; i += 480) m += dcr_aiv_rs_process(r, in + i, 480, out + m, 48000 - m);
        assert(m >= 15990 && m <= 16000);
        double a = tone_amp(out + 1000, 14000, k ? 4000.0 : 1000.0, 16000.0);
        printf("down %5.0f Hz -> amplitude %.4f\n", f, a);
        assert(k ? a < 0.005 : fabs(a - 0.5) < 0.01);
        dcr_aiv_rs_destroy(r);
    }
    /* 16k -> 48k: 1 kHz at unity, the 15 kHz image is small */
    for (int i = 0; i < 16000; ++i) in[i] = (float)(0.5 * sin(2 * PI * 1000.0 * i / 16000.0));
    DCRAIVResampler *r = dcr_aiv_rs_create(16000, 48000, 1024);
    size_t m = 0;
    for (int i = 0; i < 16000; i += 160) m += dcr_aiv_rs_process(r, in + i, 160, out + m, 48000 - m);
    assert(m >= 47950 && m <= 48000);
    double a = tone_amp(out + 3000, 42000, 1000.0, 48000.0), img = tone_amp(out + 3000, 42000, 15000.0, 48000.0);
    printf("up 1 kHz amplitude %.4f, 15 kHz image %.5f\n", a, img);
    assert(fabs(a - 0.5) < 0.01 && img < 0.005);
    dcr_aiv_rs_destroy(r);
    /* 44.1k -> 16k keeps the long-run ratio */
    DCRAIVResampler *q = dcr_aiv_rs_create(44100, 16000, 2048);
    m = 0;
    for (int i = 0; i < 44100; i += 441) m += dcr_aiv_rs_process(q, in, 441, out, 48000);
    assert(m >= 15980 && m <= 16000);
    dcr_aiv_rs_destroy(q);
}

static void test_fbank(void) {
    /* 1 kHz tone: mel(1000) on a 20..8000 Hz, 80-band scale lands on band ~27 */
    float fr[400], mel[80];
    for (int i = 0; i < 400; ++i) fr[i] = (float)(8000.0 * sin(2 * PI * 1000.0 * i / 16000.0));
    dcr_nvc_fbank_frame(fr, mel);
    int best = 0;
    for (int i = 1; i < 80; ++i) if (mel[i] > mel[best]) best = i;
    printf("fbank 1 kHz peak bin %d (%.1f)\n", best, mel[best]);
    assert(best >= 25 && best <= 30);
    memset(fr, 0, sizeof fr);
    dcr_nvc_fbank_frame(fr, mel);
    for (int i = 0; i < 80; ++i) assert(isfinite(mel[i]));
}

/* Stand-in network: output = input, released in the real model's bursts (1600 after 3360 in,
   then 1920, 1920, 3840 per 2560 in) with a little compute time per burst. */
typedef struct { float *hist; size_t in, out, next; int k; int calls_busy; } Fake;

static size_t fake_process(void *ctx, const float *x, size_t n, float *y, size_t cap) {
    Fake *f = ctx;
    memcpy(f->hist + f->in, x, n * sizeof(float));
    f->in += n;
    size_t m = 0;
    while (f->in >= f->next) {
        size_t burst = f->k == 0 ? 1600 : (f->k % 3 == 0 ? 3840 : 1920);
        if (m + burst > cap) break;
        memcpy(y + m, f->hist + f->out, burst * sizeof(float));
        f->out += burst;
        m += burst;
        f->next += f->k == 0 ? 2560 : 2560;
        f->k++;
        struct timespec ts = {0, 8 * 1000000L}; /* 8 ms of "compute" */
        nanosleep(&ts, NULL);
    }
    return m;
}
static void fake_reset(void *ctx, uint64_t seed) {
    (void)seed;
    Fake *f = ctx;
    f->in = f->out = 0;
    f->next = 3360;
    f->k = 0;
}
static void fake_speaker(void *ctx, const float *spk) { (void)ctx; (void)spk; }

static void sleep_ms(double ms) {
    struct timespec ts = {(time_t)(ms / 1000), (long)(fmod(ms, 1000.0) * 1e6)};
    nanosleep(&ts, NULL);
}

static void test_core(void) {
    Fake fk = {0};
    fk.hist = calloc(16000 * 30, sizeof(float));
    DCRAIVEngine e = {&fk, fake_process, fake_reset, fake_speaker, 5600};
    DCRAIVCore *c = dcr_aiv_create(&e);
    assert(c);
    float spk[256] = {0};
    dcr_aiv_set_voice(c, spk, 1.0f);
    dcr_aiv_set_input_agc(c, false); /* the waveform must come back unchanged here */
    dcr_aiv_set_clarity(c, false);

    const double sr = 48000;
    const int cb = 480, total = (int)(sr * 5.2);
    float *in = calloc((size_t)total, sizeof(float)), *out = calloc((size_t)total, sizeof(float));
    /* 0.5 s quiet, 1.5 s of a 300 Hz tone with a slow wobble, 1.4 s quiet, 1.0 s tone, quiet */
    for (int i = 0; i < total; ++i) {
        double t = i / sr;
        bool on = (t >= 0.5 && t < 2.0) || (t >= 3.4 && t < 4.4);
        in[i] = on ? (float)(0.3 * sin(2 * PI * 300.0 * t + 2.0 * sin(2 * PI * 3.0 * t))) : 0.0f;
    }
    double delay1 = 0;
    struct timespec t0;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    for (int i = 0; i + cb <= total; i += cb) {
        memcpy(out + i, in + i, cb * sizeof(float));
        dcr_aiv_render(c, out + i, cb, sr);
        /* real-time pacing */
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        double el = (now.tv_sec - t0.tv_sec) * 1e3 + (now.tv_nsec - t0.tv_nsec) / 1e6;
        double due = (i + cb) / sr * 1e3;
        if (due > el) sleep_ms(due - el);
        if (i == (int)(sr * 3.2) / cb * cb) {
            DCRAIVStats st;
            dcr_aiv_get_stats(c, &st);
            printf("after first tone: state %d sessions %llu\n", st.state, (unsigned long long)st.sessions);
            assert(st.state == DCRAIVStateListening); /* asleep again in the quiet */
            assert(st.sessions == 1);
            delay1 = st.delay_ms;
        }
    }
    DCRAIVStats st;
    dcr_aiv_get_stats(c, &st);
    printf("sessions %llu delay %.0f ms late %.1f ms overruns %llu converted %.2f s of %.2f s heard\n",
           (unsigned long long)st.sessions, st.delay_ms, st.late_ms, (unsigned long long)st.overruns,
           st.converted_seconds, st.heard_seconds);
    assert(st.sessions == 2);
    assert(st.overruns == 0);
    assert(st.late_ms < 60.0);
    assert(st.delay_ms > 350 && st.delay_ms < 700);
    /* the battery saver skipped the quiet: 0.2 s of the lead-in (0.5 s minus 0.3 s pre-roll) and
       0.3 s of the gap (1.4 s minus 0.8 s hang and 0.3 s pre-roll) */
    assert(st.converted_seconds < st.heard_seconds - 0.4);

    /* each word comes out as the input, delayed by that utterance's planned delay: playback starts
       on the callback that crosses it, so up to one callback earlier */
    for (int w = 0; w < 2; ++w) {
        double a = w ? 3.6 : 0.7, b = w ? 4.3 : 1.7, planned = w ? st.delay_ms : delay1;
        int best = 0;
        double bv = -1;
        for (int lag = (int)(0.3 * sr); lag < (int)(0.75 * sr); ++lag) {
            double acc = 0;
            for (int i = (int)(a * sr); i < (int)(b * sr); i += 7) acc += in[i] * out[i + lag];
            if (acc > bv) { bv = acc; best = lag; }
        }
        double err = 0, ref = 0;
        for (int i = (int)(a * sr); i < (int)(b * sr); ++i) {
            double d = out[i + best] - in[i];
            err += d * d;
            ref += in[i] * in[i];
        }
        double lag_ms = best * 1000.0 / sr;
        printf("word %d: lag %.1f ms (planned %.1f), mismatch %.4f\n", w + 1, lag_ms, planned, sqrt(err / ref));
        assert(sqrt(err / ref) < 0.03);
        assert(lag_ms > planned - 1000.0 * cb / sr - 3.0 && lag_ms < planned + 3.0);
    }
    /* quiet before the first word stays quiet */
    for (int i = 0; i < (int)(0.45 * sr); ++i) assert(fabsf(out[i]) < 1e-6f);

    dcr_aiv_destroy(c);
    free(in);
    free(out);
    free(fk.hist);
}

/* Level control: a quiet tone is raised (capped at +21.6 dB), a loud one lowered, off = untouched. */
static double agc_run(float amp, bool agc, double *gain_db, double hz, bool clarity) {
    Fake fk = {0};
    fk.hist = calloc(16000 * 30, sizeof(float));
    DCRAIVEngine e = {&fk, fake_process, fake_reset, fake_speaker, 5600};
    DCRAIVCore *c = dcr_aiv_create(&e);
    assert(c);
    float spk[256] = {0};
    dcr_aiv_set_voice(c, spk, 1.0f);
    dcr_aiv_set_input_agc(c, agc);
    dcr_aiv_set_clarity(c, clarity);
    const double sr = 48000;
    const int cb = 480, total = (int)(sr * 3.0);
    float *buf = calloc((size_t)total, sizeof(float));
    struct timespec t0;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    for (int i = 0; i + cb <= total; i += cb) {
        for (int j = 0; j < cb; ++j) /* 0.3 s of silence first: the detector learns the floor */
            buf[i + j] = i + j < (int)(0.3 * sr) ? 0.0f : (float)(amp * sin(2 * PI * hz * (i + j) / sr));
        dcr_aiv_render(c, buf + i, cb, sr);
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        double el = (now.tv_sec - t0.tv_sec) * 1e3 + (now.tv_nsec - t0.tv_nsec) / 1e6;
        double due = (i + cb) / sr * 1e3;
        if (due > el) sleep_ms(due - el);
    }
    DCRAIVStats st;
    dcr_aiv_get_stats(c, &st);
    *gain_db = st.input_gain_db;
    double acc = 0;
    int n0 = (int)(sr * 2.2);
    for (int i = n0; i < total; ++i) acc += (double)buf[i] * buf[i];
    dcr_aiv_destroy(c);
    free(buf);
    free(fk.hist);
    return sqrt(acc / (total - n0));
}

static void test_agc(void) {
    double g, r;
    r = agc_run(0.01f, true, &g, 220.0, false); /* rms 0.0071, -43 dBFS */
    printf("agc quiet: out rms %.4f, gain %+.1f dB\n", r, g);
    assert(g > 21.0 && g < 21.7);
    assert(fabs(r - 0.00707 * 12.0) < 0.01);
    r = agc_run(0.1f, true, &g, 220.0, false); /* rms 0.0707 -> target 0.09 */
    printf("agc normal: out rms %.4f, gain %+.1f dB\n", r, g);
    assert(fabs(r - 0.09) < 0.006);
    r = agc_run(0.6f, true, &g, 220.0, false); /* rms 0.42 -> lowered, at most -6 dB */
    printf("agc loud: out rms %.4f, gain %+.1f dB\n", r, g);
    assert(g > -6.1 && g < -5.9);
    r = agc_run(0.01f, false, &g, 220.0, false);
    printf("agc off: out rms %.4f, gain %+.1f dB\n", r, g);
    assert(fabs(r - 0.00707) < 0.0005 && fabs(g) < 0.01);
    /* clarity shelf: the low voice band is left alone, the top gets about +6 dB */
    double lo = agc_run(0.1f, false, &g, 300.0, true), hi = agc_run(0.1f, false, &g, 6000.0, true);
    double ref = agc_run(0.1f, false, &g, 6000.0, false);
    printf("clarity: 300 Hz %+.2f dB, 6 kHz %+.2f dB\n", 20 * log10(lo / 0.0707), 20 * log10(hi / ref));
    assert(fabs(20 * log10(lo / 0.0707)) < 0.5);
    assert(20 * log10(hi / ref) > 5.0 && 20 * log10(hi / ref) < 6.5);
}

int main(void) {
    setvbuf(stdout, NULL, _IONBF, 0);
    test_resampler();
    test_fbank();
    test_core();
    test_agc();
    printf("test_aiv: OK\n");
    return 0;
}

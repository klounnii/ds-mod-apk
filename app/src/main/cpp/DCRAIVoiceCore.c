/* clock_gettime, M_PI, sem_timedwait under -std=c11 on Linux (Apple headers expose them anyway) */
#if !defined(__APPLE__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#include "DCRAIVoiceCore.h"
#include "DCRNeuralVC.h"

#include <math.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#ifdef __APPLE__
#include <dispatch/dispatch.h>
#include <pthread/qos.h>
#else
#include <errno.h>
#include <semaphore.h>
#include <sys/resource.h>
#endif

#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif

#define SR16        16000
#define FRAME16     160              /* 10 ms detector frame */
#define PREROLL16   4800             /* 300 ms kept while asleep, fed first on wake */
#define ONSET_FR    2                /* 20 ms above threshold wakes the network */
#define HANG_FR     80               /* 800 ms of quiet puts it to sleep */
#define VAD_ABS_MIN 0.0015f          /* ~-56 dBFS: below this a frame is never speech */
/* input level control: the content encoder reads quiet speech much worse (Whisper CER on the
   output roughly doubles at -20 dB), so speech is brought to the level the model was tested at */
#define AGC_TARGET  0.09f            /* rms of speech frames (power average), ~-21 dBFS */
#define AGC_GMIN    0.5f
#define AGC_GMAX    12.0f            /* +21.6 dB */
#define CLARITY_HZ  3500.0           /* shelf corner */
#define CLARITY_DB  6.0              /* boost above it */

typedef struct { float b0, b1, b2, a1, a2, z1, z2; } DCRAIVBiquad;
#define RING_CAP    (1u << 17)       /* 2.7 s at 48 kHz, both directions */
#define MAX_POP     2048
#define ENG_OUT_CAP 16384
#define UP_PIECE    1024
#define SPK_DIM     256

static void soft_limit(float *x, size_t n, float knee) {
    const float range = 1.0f - knee;
    for (size_t i = 0; i < n; ++i) {
        float a = fabsf(x[i]);
        if (!(a < 1e6f)) { x[i] = 0.0f; continue; } /* NaN or a blow-up never reaches the call */
        if (a > knee) x[i] = copysignf(knee + range * tanhf((a - knee) / range), x[i]);
    }
}

/* ---------------------------------------------------------------- resampler */

struct DCRAIVResampler {
    double step;   /* input samples per output sample */
    double pos;    /* centre of the next output, in buf coordinates */
    int half, taps, phases;
    float *table;  /* (phases + 1) x taps, rows sum to 1 */
    float *buf;
    size_t len, cap;
};

static void rs_reset(DCRAIVResampler *r) {
    memset(r->buf, 0, r->cap * sizeof(float));
    r->len = (size_t)r->half; /* zeros before the first sample; output 0 is centred on input 0 */
    r->pos = (double)r->half;
}

DCRAIVResampler *dcr_aiv_rs_create(double in_rate, double out_rate, size_t max_in) {
    if (!(in_rate > 0) || !(out_rate > 0)) return NULL;
    DCRAIVResampler *r = calloc(1, sizeof *r);
    if (!r) return NULL;
    r->step = in_rate / out_rate;
    double fc = 0.5 * fmin(1.0, out_rate / in_rate) * 0.92; /* cycles per input sample */
    int half = (int)ceil(6.0 / (2.0 * fc));                   /* six sinc lobes each side */
    if (half < 4) half = 4;
    if (half > 64) half = 64;
    r->half = half;
    r->taps = 2 * half;
    r->phases = 480; /* divisible by 2, 3, 4, 5, 6, 8: exact phases for 48k <-> 16k */
    r->cap = max_in + (size_t)r->taps + 8;
    r->table = malloc(sizeof(float) * (size_t)(r->phases + 1) * (size_t)r->taps);
    r->buf = malloc(sizeof(float) * r->cap);
    if (!r->table || !r->buf) { dcr_aiv_rs_destroy(r); return NULL; }
    for (int p = 0; p <= r->phases; ++p) {
        double f = (double)p / r->phases, sum = 0;
        float *row = r->table + (size_t)p * (size_t)r->taps;
        for (int j = 0; j < r->taps; ++j) {
            double u = (double)(j - half + 1) - f;
            double x = 2.0 * fc * u;
            double s = fabs(x) < 1e-12 ? 1.0 : sin(M_PI * x) / (M_PI * x);
            double w = fabs(u) >= half ? 0.0
                     : 0.42 + 0.5 * cos(M_PI * u / half) + 0.08 * cos(2.0 * M_PI * u / half);
            row[j] = (float)(s * w);
            sum += row[j];
        }
        for (int j = 0; j < r->taps; ++j) row[j] = (float)(row[j] / sum); /* unity gain at DC */
    }
    rs_reset(r);
    return r;
}

void dcr_aiv_rs_destroy(DCRAIVResampler *r) {
    if (!r) return;
    free(r->table);
    free(r->buf);
    free(r);
}

int dcr_aiv_rs_lookahead(const DCRAIVResampler *r) { return r ? r->half : 0; }

size_t dcr_aiv_rs_process(DCRAIVResampler *r, const float *in, size_t n, float *out, size_t cap) {
    if (n > r->cap - r->len) n = r->cap - r->len;
    memcpy(r->buf + r->len, in, n * sizeof(float));
    r->len += n;
    size_t m = 0;
    while (m < cap) {
        long ip = (long)r->pos;
        if ((size_t)(ip + r->half) >= r->len) break;
        int p = (int)((r->pos - (double)ip) * r->phases + 0.5);
        const float *row = r->table + (size_t)p * (size_t)r->taps;
        const float *x = r->buf + ip - r->half + 1;
        float acc = 0.0f;
        for (int j = 0; j < r->taps; ++j) acc += x[j] * row[j];
        out[m++] = acc;
        r->pos += r->step;
    }
    long drop = (long)r->pos - r->half + 1;
    if (drop > 0) {
        size_t k = (size_t)drop > r->len ? r->len : (size_t)drop;
        memmove(r->buf, r->buf + k, (r->len - k) * sizeof(float));
        r->len -= k;
        r->pos -= (double)k;
    }
    return m;
}

/* ---------------------------------------------------------------- rings */

typedef struct {
    float *d;
    uint64_t mask;
    _Atomic uint64_t w;
    _Atomic uint64_t r; /* output ring only; the input ring's reader index is worker-private */
} Ring;

static void ring_copy_in(Ring *g, uint64_t at, const float *x, size_t n) {
    size_t i0 = (size_t)(at & g->mask), first = (size_t)g->mask + 1 - i0;
    if (first > n) first = n;
    memcpy(g->d + i0, x, first * sizeof(float));
    if (n > first) memcpy(g->d, x + first, (n - first) * sizeof(float));
}

static void ring_copy_out(const Ring *g, uint64_t at, float *x, size_t n) {
    size_t i0 = (size_t)(at & g->mask), first = (size_t)g->mask + 1 - i0;
    if (first > n) first = n;
    memcpy(x, g->d + i0, first * sizeof(float));
    if (n > first) memcpy(x + first, g->d, (n - first) * sizeof(float));
}

/* ---------------------------------------------------------------- core */

struct DCRAIVCore {
    DCRAIVEngine eng;

    /* audio thread -> worker */
    Ring in;                    /* never blocks the writer; the worker detects overwrites */
    _Atomic uint32_t rate;      /* mic sample rate */
    _Atomic uint32_t cb_frames; /* last callback size */
    _Atomic int wake_pending;

    /* worker -> audio thread */
    Ring out;
    _Atomic uint32_t gen;         /* utterance number */
    _Atomic uint64_t sess_origin; /* input-ring index of the utterance's first network sample */
    _Atomic uint64_t sess_w0;     /* output-ring index where the utterance begins */
    _Atomic uint64_t sess_delay;  /* playback delay, mic samples */
    _Atomic int active;           /* network running (1) or asleep (0) */
    _Atomic uint64_t late;        /* mic samples that came late (audio thread writes) */

    /* audio thread private */
    uint32_t a_rate, a_gen;
    bool a_valid, a_started;
    uint64_t a_origin, a_delay, a_signal_at;
    float a_last;

    /* settings (any thread) */
    pthread_mutex_t mu;
    float spk[SPK_DIM];
    float gain;
    bool has_voice;
    _Atomic uint32_t voice_gen;
    _Atomic int saver;
    _Atomic int agc_on;
    _Atomic int clarity;
    _Atomic uint32_t st_gain_milli;

    /* worker */
    pthread_t th;
    bool th_ok;
    _Atomic int stop;
#ifdef __APPLE__
    dispatch_semaphore_t sem;
#else
    sem_t sem;
#endif
    uint64_t w_r;          /* input-ring read index */
    uint32_t w_rate;
    DCRAIVResampler *down, *up;
    double rs_base;        /* input index of 16 kHz sample 0 */
    uint64_t n16;          /* 16 kHz samples made since rs_base */
    float frame[FRAME16];
    int frame_n;
    float pre[PREROLL16];
    size_t pre_head, pre_n;
    float floor_rms;
    DCRAIVBiquad shelf;
    float agc_lp, agc_g;   /* speech power estimate, applied gain (kept across utterances) */
    uint32_t agc_n;
    int run_speech, hang;
    bool w_active;
    uint32_t w_voice_gen, w_spk_applied;
    float w_spk[SPK_DIM], w_gain;
    bool w_has_voice;
    uint64_t seed;
    double cmax_ms;        /* compute margin for the next utterance */
    double sess_max_ms;    /* slowest network call in this utterance */
    double extra16;        /* learned extra delay */
    uint64_t late_seen;
    double last_input_t;
    bool qos_raised;
    double win_audio, win_compute;
    float pop[MAX_POP], x16[2 * MAX_POP + 16], eo[ENG_OUT_CAP], uo[UP_PIECE * 12 + 64];

    /* stats (worker writes, readers take the mutex-free snapshot; doubles are informational) */
    _Atomic uint64_t st_sessions, st_overruns, st_heard, st_conv16, st_compute_us;
    _Atomic uint64_t st_rtf_milli, st_delay_us;
};

static double now_s(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

static void sem_signal(DCRAIVCore *c) {
#ifdef __APPLE__
    dispatch_semaphore_signal(c->sem);
#else
    sem_post(&c->sem);
#endif
}

static void sem_wait_ms(DCRAIVCore *c, int ms) {
#ifdef __APPLE__
    dispatch_semaphore_wait(c->sem, dispatch_time(DISPATCH_TIME_NOW, (int64_t)ms * 1000000));
#else
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    ts.tv_sec += ms / 1000;
    ts.tv_nsec += (long)(ms % 1000) * 1000000L;
    if (ts.tv_nsec >= 1000000000L) { ts.tv_sec++; ts.tv_nsec -= 1000000000L; }
    while (sem_timedwait(&c->sem, &ts) != 0 && errno == EINTR) {}
#endif
}

/* ---------------------------------------------------------------- worker */

static void out_push(DCRAIVCore *c, const float *x, size_t n) {
    Ring *g = &c->out;
    uint64_t r = atomic_load_explicit(&g->r, memory_order_acquire);
    uint64_t w = atomic_load_explicit(&g->w, memory_order_relaxed);
    size_t space = (size_t)(g->mask + 1 - (w - r));
    if (n > space) n = space; /* audio thread stalled: drop */
    if (!n) return;
    ring_copy_in(g, w, x, n);
    atomic_store_explicit(&g->w, w + n, memory_order_release);
}

/* "Clarity": the network's speech carries 2-5x less energy above 4 kHz than natural recordings
   (LibriTTS-R 3.7% of speech energy, the voices 1-2%), which is heard as a dull, muffled voice.
   An RBJ high shelf at 16 kHz puts most of it back. */
static void shelf_init(DCRAIVBiquad *q, double fs, double f0, double gain_db) {
    double A = pow(10.0, gain_db / 40.0), w = 2.0 * M_PI * f0 / fs, cw = cos(w), sw = sin(w);
    double alpha = sw / 2.0 * sqrt(2.0); /* shelf slope S = 1 */
    double sa = 2.0 * sqrt(A) * alpha;
    double b0 = A * ((A + 1) + (A - 1) * cw + sa), b1 = -2 * A * ((A - 1) + (A + 1) * cw), b2 = A * ((A + 1) + (A - 1) * cw - sa);
    double a0 = (A + 1) - (A - 1) * cw + sa, a1 = 2 * ((A - 1) - (A + 1) * cw), a2 = (A + 1) - (A - 1) * cw - sa;
    q->b0 = (float)(b0 / a0); q->b1 = (float)(b1 / a0); q->b2 = (float)(b2 / a0);
    q->a1 = (float)(a1 / a0); q->a2 = (float)(a2 / a0);
    q->z1 = q->z2 = 0;
}

/* network output (16 kHz) -> gain (+ clarity shelf) -> mic rate -> soft limit -> output ring */
static void emit16(DCRAIVCore *c, float *y, size_t n) {
    if (atomic_load_explicit(&c->clarity, memory_order_relaxed)) {
        DCRAIVBiquad *q = &c->shelf;
        const float g = c->w_gain;
        for (size_t i = 0; i < n; ++i) {
            float x = y[i] * g, o = q->b0 * x + q->z1;
            q->z1 = q->b1 * x - q->a1 * o + q->z2;
            q->z2 = q->b2 * x - q->a2 * o;
            y[i] = o;
        }
    } else {
        for (size_t i = 0; i < n; ++i) y[i] *= c->w_gain;
    }
    for (size_t off = 0; off < n;) {
        size_t k = n - off > UP_PIECE ? UP_PIECE : n - off;
        size_t m = dcr_aiv_rs_process(c->up, y + off, k, c->uo, sizeof(c->uo) / sizeof(c->uo[0]));
        soft_limit(c->uo, m, 0.85f);
        out_push(c, c->uo, m);
        off += k;
    }
}

static void run_net(DCRAIVCore *c, const float *x, size_t n) {
    double t0 = now_s();
    size_t m = c->eng.process(c->eng.ctx, x, n, c->eo, ENG_OUT_CAP);
    double dt = now_s() - t0;
    if (dt * 1000.0 > c->sess_max_ms) c->sess_max_ms = dt * 1000.0;
    atomic_fetch_add_explicit(&c->st_compute_us, (uint64_t)(dt * 1e6), memory_order_relaxed);
    atomic_fetch_add_explicit(&c->st_conv16, n, memory_order_relaxed);
    c->win_audio += (double)n / SR16;
    c->win_compute += dt;
    if (c->win_audio >= 1.0) {
        double rtf = c->win_compute / c->win_audio;
        atomic_store_explicit(&c->st_rtf_milli, (uint64_t)(rtf * 1000.0), memory_order_relaxed);
#ifdef __APPLE__
        /* start on the efficient side; only ask for the fast cores when the network falls behind */
        if (rtf > 0.6 && !c->qos_raised) {
            pthread_set_qos_class_self_np(QOS_CLASS_USER_INTERACTIVE, 0);
            c->qos_raised = true;
        }
#endif
        c->win_audio = c->win_compute = 0;
    }
    if (m) emit16(c, c->eo, m);
}

static void end_session(DCRAIVCore *c) {
    if (!c->w_active) return;
    c->w_active = false;
    atomic_store_explicit(&c->active, 0, memory_order_release);
    /* next margin: what this utterance needed, forgetting an older slow spell by halves */
    c->cmax_ms = fmax(c->sess_max_ms, 0.5 * c->cmax_ms);
    if (c->cmax_ms < 5.0) c->cmax_ms = 5.0;
}

static void start_session(DCRAIVCore *c) {
    if (!c->w_has_voice) return;
    if (c->w_spk_applied != c->w_voice_gen) {
        c->eng.set_speaker(c->eng.ctx, c->w_spk);
        c->w_spk_applied = c->w_voice_gen;
    }
    c->eng.reset(c->eng.ctx, ++c->seed);
    c->shelf.z1 = c->shelf.z2 = 0;

    /* late output during the last utterance -> start the next one with that much more margin */
    uint64_t late = atomic_load_explicit(&c->late, memory_order_relaxed);
    double late16 = (double)(late - c->late_seen) * SR16 / (double)c->w_rate;
    c->late_seen = late;
    c->extra16 = late16 > 0 ? fmin(c->extra16 + late16, 8000.0) : c->extra16 * 0.8;

    double step = (double)c->w_rate / SR16; /* mic samples per 16 kHz sample */
    double cb16 = (double)atomic_load_explicit(&c->cb_frames, memory_order_relaxed) / step;
    if (cb16 < 64) cb16 = 64;
    if (cb16 > 4096) cb16 = 4096;
    double delay16 = (double)c->eng.lag_samples + 2.0 * cb16 + 1.5 * c->cmax_ms * 16.0 + FRAME16 + c->extra16;
    rs_reset(c->up);
    double delay_mic = (delay16 + dcr_aiv_rs_lookahead(c->up)) * step + dcr_aiv_rs_lookahead(c->down);

    /* the utterance starts at the oldest pre-roll sample */
    double origin = c->rs_base + (double)(c->n16 - c->pre_n) * step;
    if (origin < 0) origin = 0;
    atomic_store_explicit(&c->sess_origin, (uint64_t)origin, memory_order_relaxed);
    atomic_store_explicit(&c->sess_w0, atomic_load_explicit(&c->out.w, memory_order_relaxed), memory_order_relaxed);
    atomic_store_explicit(&c->sess_delay, (uint64_t)delay_mic, memory_order_relaxed);
    atomic_store_explicit(&c->st_delay_us, (uint64_t)(delay_mic / c->w_rate * 1e6), memory_order_relaxed);
    atomic_fetch_add_explicit(&c->gen, 1, memory_order_release);
    c->w_active = true;
    atomic_store_explicit(&c->active, 1, memory_order_release);
    atomic_fetch_add_explicit(&c->st_sessions, 1, memory_order_relaxed);
    c->hang = 0;
    c->sess_max_ms = 0;

    /* pre-roll, oldest first, one detector frame at a time (keeps each call to one network pass) */
    size_t start = (c->pre_head + PREROLL16 - c->pre_n) % PREROLL16;
    float tmp[FRAME16];
    for (size_t done = 0; done < c->pre_n;) {
        size_t k = c->pre_n - done > FRAME16 ? FRAME16 : c->pre_n - done;
        for (size_t i = 0; i < k; ++i) tmp[i] = c->pre[(start + done + i) % PREROLL16];
        run_net(c, tmp, k);
        done += k;
    }
    c->pre_n = 0;
}

static void preroll_push(DCRAIVCore *c, const float *x, size_t n) {
    for (size_t i = 0; i < n; ++i) {
        c->pre[c->pre_head] = x[i];
        c->pre_head = (c->pre_head + 1) % PREROLL16;
    }
    c->pre_n = c->pre_n + n > PREROLL16 ? PREROLL16 : c->pre_n + n;
}

static void on_frame(DCRAIVCore *c) {
    float e = 0;
    for (int i = 0; i < FRAME16; ++i) e += c->frame[i] * c->frame[i];
    e = sqrtf(e / FRAME16);
    if (c->floor_rms <= 0) c->floor_rms = e;
    if (e < c->floor_rms) c->floor_rms = 0.8f * c->floor_rms + 0.2f * e;
    else c->floor_rms = fminf(c->floor_rms * 1.003f, e);  /* rises ~2.6 dB/s: a pause re-learns it */
    if (c->floor_rms < 1e-5f) c->floor_rms = 1e-5f;
    bool speech = e > fmaxf(c->floor_rms * 3.0f, VAD_ABS_MIN);

    /* level control, learnt only on speech frames so pauses and noise never pump it up */
    float g0 = c->agc_g, g1 = 1.0f;
    if (atomic_load_explicit(&c->agc_on, memory_order_relaxed)) {
        if (speech) {
            float a = c->agc_n < 50 ? 0.9f : 0.985f; /* first half second learns fast, then ~0.7 s */
            c->agc_lp = c->agc_lp > 0 ? a * c->agc_lp + (1.0f - a) * e * e : e * e;
            c->agc_n++;
        }
        if (c->agc_lp > 0) {
            float gt = AGC_TARGET / sqrtf(c->agc_lp);
            gt = gt < AGC_GMIN ? AGC_GMIN : gt > AGC_GMAX ? AGC_GMAX : gt;
            g1 = g0 + 0.05f * (gt - g0); /* ~200 ms glide, ramped inside the frame: no zipper noise */
        }
    }
    c->agc_g = g1;
    atomic_store_explicit(&c->st_gain_milli, (uint32_t)(g1 * 1000.0f), memory_order_relaxed);
    if (g0 != 1.0f || g1 != 1.0f)
        for (int i = 0; i < FRAME16; ++i) c->frame[i] *= g0 + (g1 - g0) * (float)(i + 1) / FRAME16;

    bool saver = atomic_load_explicit(&c->saver, memory_order_relaxed);
    if (!saver) speech = true;
    c->run_speech = speech ? c->run_speech + 1 : 0;

    if (!c->w_active) {
        preroll_push(c, c->frame, FRAME16);
        if (c->run_speech >= ONSET_FR) start_session(c);
        return;
    }
    run_net(c, c->frame, FRAME16);
    c->hang = speech ? 0 : c->hang + 1;
    if (c->hang >= HANG_FR) end_session(c);
}

static void reset_input(DCRAIVCore *c, uint64_t at) {
    end_session(c);
    c->w_r = at;
    rs_reset(c->down);
    c->rs_base = (double)at;
    c->n16 = 0;
    c->frame_n = 0;
    c->pre_n = 0;
    c->run_speech = 0;
}

static void drain(DCRAIVCore *c) {
    uint32_t R = c->w_rate;
    for (;;) {
        uint64_t w = atomic_load_explicit(&c->in.w, memory_order_acquire);
        uint64_t avail = w - c->w_r;
        if (!avail) return;
        /* more than 1.2 s behind (or overwritten): drop the backlog, keep the last 0.2 s */
        if (avail > (uint64_t)R * 6 / 5 || avail > c->in.mask + 1) {
            atomic_fetch_add_explicit(&c->st_overruns, 1, memory_order_relaxed);
            reset_input(c, w - R / 5);
            continue;
        }
        size_t n = avail > MAX_POP ? MAX_POP : (size_t)avail;
        ring_copy_out(&c->in, c->w_r, c->pop, n);
        uint64_t w2 = atomic_load_explicit(&c->in.w, memory_order_acquire);
        if (w2 - c->w_r > c->in.mask + 1) { /* torn while copying */
            atomic_fetch_add_explicit(&c->st_overruns, 1, memory_order_relaxed);
            reset_input(c, w2 - R / 5);
            continue;
        }
        c->w_r += n;
        atomic_fetch_add_explicit(&c->st_heard, n, memory_order_relaxed);
        size_t m = dcr_aiv_rs_process(c->down, c->pop, n, c->x16, sizeof(c->x16) / sizeof(c->x16[0]));
        for (size_t i = 0; i < m; ++i) {
            c->frame[c->frame_n++] = c->x16[i];
            c->n16++;
            if (c->frame_n == FRAME16) {
                on_frame(c);
                c->frame_n = 0;
            }
        }
    }
}

static void *worker(void *arg) {
    DCRAIVCore *c = arg;
#ifdef __APPLE__
    pthread_set_qos_class_self_np(QOS_CLASS_USER_INITIATED, 0);
#endif
#ifdef __ANDROID__
    setpriority(PRIO_PROCESS, 0, -16); /* audio priority: the big cores, not the background ones */
#endif
    c->last_input_t = now_s();
    while (!atomic_load_explicit(&c->stop, memory_order_acquire)) {
        sem_wait_ms(c, 1000);
        if (atomic_load_explicit(&c->stop, memory_order_acquire)) break;
        atomic_store_explicit(&c->wake_pending, 0, memory_order_release);

        uint32_t vg = atomic_load_explicit(&c->voice_gen, memory_order_acquire);
        if (vg != c->w_voice_gen) {
            pthread_mutex_lock(&c->mu);
            memcpy(c->w_spk, c->spk, sizeof c->w_spk);
            c->w_gain = c->gain;
            c->w_has_voice = c->has_voice;
            c->w_voice_gen = atomic_load_explicit(&c->voice_gen, memory_order_relaxed);
            pthread_mutex_unlock(&c->mu);
            end_session(c); /* the next word starts in the new voice */
        }

        uint32_t R = atomic_load_explicit(&c->rate, memory_order_acquire);
        if (!R) continue;
        if (R != c->w_rate) {
            dcr_aiv_rs_destroy(c->down);
            dcr_aiv_rs_destroy(c->up);
            c->down = dcr_aiv_rs_create(R, SR16, MAX_POP);
            c->up = dcr_aiv_rs_create(SR16, R, UP_PIECE);
            if (!c->down || !c->up) {
                dcr_aiv_rs_destroy(c->down);
                dcr_aiv_rs_destroy(c->up);
                c->down = c->up = NULL;
                c->w_rate = 0;
                continue;
            }
            c->w_rate = R;
            reset_input(c, atomic_load_explicit(&c->in.w, memory_order_acquire));
        }
        uint64_t before = c->w_r;
        drain(c);
        double t = now_s();
        if (c->w_r != before) c->last_input_t = t;
        else if (t - c->last_input_t > 2.0) end_session(c); /* call ended / mic stopped */
    }
    return NULL;
}

/* ---------------------------------------------------------------- public */

DCRAIVCore *dcr_aiv_create(const DCRAIVEngine *eng) {
    if (!eng || !eng->process || !eng->reset || !eng->set_speaker) return NULL;
    DCRAIVCore *c = calloc(1, sizeof *c);
    if (!c) return NULL;
    c->eng = *eng;
    c->in.d = calloc(RING_CAP, sizeof(float));
    c->out.d = calloc(RING_CAP, sizeof(float));
    c->in.mask = c->out.mask = RING_CAP - 1;
    c->gain = c->w_gain = 1.0f;
    c->cmax_ms = 60.0; /* until measured */
    atomic_init(&c->saver, 1);
    atomic_init(&c->agc_on, 1);
    atomic_init(&c->clarity, 1);
    shelf_init(&c->shelf, SR16, CLARITY_HZ, CLARITY_DB);
    atomic_init(&c->st_gain_milli, 1000);
    c->agc_g = 1.0f;
    pthread_mutex_init(&c->mu, NULL);
#ifdef __APPLE__
    c->sem = dispatch_semaphore_create(0);
    bool sem_ok = c->sem != NULL;
#else
    bool sem_ok = sem_init(&c->sem, 0, 0) == 0;
#endif
    if (!c->in.d || !c->out.d || !sem_ok) { dcr_aiv_destroy(c); return NULL; }
    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 512 * 1024);
    c->th_ok = pthread_create(&c->th, &at, worker, c) == 0;
    pthread_attr_destroy(&at);
    if (!c->th_ok) { dcr_aiv_destroy(c); return NULL; }
    return c;
}

void dcr_aiv_destroy(DCRAIVCore *c) {
    if (!c) return;
    if (c->th_ok) {
        atomic_store_explicit(&c->stop, 1, memory_order_release);
        sem_signal(c);
        pthread_join(c->th, NULL);
    }
#ifdef __APPLE__
    if (c->sem) dispatch_release(c->sem);
#else
    sem_destroy(&c->sem);
#endif
    dcr_aiv_rs_destroy(c->down);
    dcr_aiv_rs_destroy(c->up);
    pthread_mutex_destroy(&c->mu);
    free(c->in.d);
    free(c->out.d);
    free(c);
}

void dcr_aiv_set_voice(DCRAIVCore *c, const float *spk, float gain) {
    if (!c) return;
    pthread_mutex_lock(&c->mu);
    c->has_voice = spk != NULL;
    if (spk) memcpy(c->spk, spk, sizeof c->spk);
    c->gain = gain > 0 ? gain : 1.0f;
    atomic_fetch_add_explicit(&c->voice_gen, 1, memory_order_release);
    pthread_mutex_unlock(&c->mu);
    sem_signal(c);
}

void dcr_aiv_set_clarity(DCRAIVCore *c, bool on) {
    if (c) atomic_store_explicit(&c->clarity, on ? 1 : 0, memory_order_relaxed);
}

void dcr_aiv_set_input_agc(DCRAIVCore *c, bool on) {
    if (c) atomic_store_explicit(&c->agc_on, on ? 1 : 0, memory_order_relaxed);
}

void dcr_aiv_set_battery_saver(DCRAIVCore *c, bool on) {
    if (c) atomic_store_explicit(&c->saver, on ? 1 : 0, memory_order_relaxed);
}

void dcr_aiv_render(DCRAIVCore *c, float *mono, uint32_t n, double sample_rate) {
    if (!c || !mono || !n || !(sample_rate >= 8000.0) || sample_rate > 192000.0) return;
    uint32_t R = (uint32_t)(sample_rate + 0.5);
    if (n > RING_CAP / 4) n = RING_CAP / 4;
    if (R != c->a_rate) {
        c->a_rate = R;
        c->a_valid = false;
        c->a_gen = atomic_load_explicit(&c->gen, memory_order_acquire); /* wait for an utterance at this rate */
        atomic_store_explicit(&c->out.r, atomic_load_explicit(&c->out.w, memory_order_acquire), memory_order_release);
        atomic_store_explicit(&c->rate, R, memory_order_release);
    }
    atomic_store_explicit(&c->cb_frames, n, memory_order_relaxed);

    /* mic in */
    uint64_t w = atomic_load_explicit(&c->in.w, memory_order_relaxed);
    ring_copy_in(&c->in, w, mono, n);
    uint64_t T = w + n;
    atomic_store_explicit(&c->in.w, T, memory_order_release);
    int act = atomic_load_explicit(&c->active, memory_order_acquire);
    /* speaking: wake the worker every callback; quiet: every 50 ms is plenty for the detector */
    if ((act || T - c->a_signal_at >= R / 20) &&
        atomic_exchange_explicit(&c->wake_pending, 1, memory_order_acq_rel) == 0) {
        c->a_signal_at = T;
        sem_signal(c);
    }

    /* a new utterance? */
    uint32_t g = atomic_load_explicit(&c->gen, memory_order_acquire);
    if (g != c->a_gen) {
        uint64_t o = atomic_load_explicit(&c->sess_origin, memory_order_relaxed);
        uint64_t w0 = atomic_load_explicit(&c->sess_w0, memory_order_relaxed);
        uint64_t d = atomic_load_explicit(&c->sess_delay, memory_order_relaxed);
        if (atomic_load_explicit(&c->gen, memory_order_acquire) == g) {
            c->a_gen = g;
            c->a_origin = o;
            c->a_delay = d;
            c->a_valid = true;
            c->a_started = false;
            if (w0 > atomic_load_explicit(&c->out.r, memory_order_relaxed))
                atomic_store_explicit(&c->out.r, w0, memory_order_release);
        }
    }

    /* converted voice out */
    size_t got = 0;
    if (c->a_valid) {
        if (!c->a_started && (int64_t)(T - c->a_origin) >= (int64_t)c->a_delay) c->a_started = true;
        if (c->a_started) {
            uint64_t ow = atomic_load_explicit(&c->out.w, memory_order_acquire);
            uint64_t orr = atomic_load_explicit(&c->out.r, memory_order_relaxed);
            got = ow - orr < n ? (size_t)(ow - orr) : n;
            if (got) {
                ring_copy_out(&c->out, orr, mono, got);
                atomic_store_explicit(&c->out.r, orr + got, memory_order_release);
            }
        }
    }
    if (got < n) {
        if (c->a_valid && c->a_started && act)
            atomic_fetch_add_explicit(&c->late, n - got, memory_order_relaxed);
        float v = got ? mono[got - 1] : c->a_last; /* fade instead of a click */
        for (size_t i = got; i < n; ++i) { v *= 0.95f; mono[i] = v; }
    }
    c->a_last = mono[n - 1];
}

void dcr_aiv_get_stats(DCRAIVCore *c, DCRAIVStats *st) {
    if (!st) return;
    memset(st, 0, sizeof *st);
    if (!c) return;
    uint32_t R = atomic_load_explicit(&c->rate, memory_order_relaxed);
    st->sample_rate = R;
    uint32_t gm = atomic_load_explicit(&c->st_gain_milli, memory_order_relaxed);
    st->input_gain_db = gm ? 20.0 * log10((double)gm / 1000.0) : 0.0;
    st->sessions = atomic_load_explicit(&c->st_sessions, memory_order_relaxed);
    st->overruns = atomic_load_explicit(&c->st_overruns, memory_order_relaxed);
    st->heard_seconds = R ? (double)atomic_load_explicit(&c->st_heard, memory_order_relaxed) / R : 0;
    st->converted_seconds = (double)atomic_load_explicit(&c->st_conv16, memory_order_relaxed) / SR16;
    st->compute_seconds = (double)atomic_load_explicit(&c->st_compute_us, memory_order_relaxed) * 1e-6;
    st->rtf = (double)atomic_load_explicit(&c->st_rtf_milli, memory_order_relaxed) / 1000.0;
    st->delay_ms = (double)atomic_load_explicit(&c->st_delay_us, memory_order_relaxed) / 1000.0;
    st->late_ms = R ? (double)atomic_load_explicit(&c->late, memory_order_relaxed) * 1000.0 / R : 0;
    st->state = !R ? DCRAIVStateIdle
              : atomic_load_explicit(&c->active, memory_order_relaxed) ? DCRAIVStateConverting
              : DCRAIVStateListening;
}

/* ---------------------------------------------------------------- DCRNeuralVC adapter */

static size_t nvc_process(void *ctx, const float *in, size_t n, float *out, size_t cap) {
    return dcr_nvc_process((DCRNvc *)ctx, in, n, out, cap);
}
static void nvc_reset(void *ctx, uint64_t seed) { dcr_nvc_reset((DCRNvc *)ctx, seed); }
static void nvc_speaker(void *ctx, const float *spk) { dcr_nvc_set_speaker((DCRNvc *)ctx, spk); }

void dcr_aiv_engine_from_nvc(DCRAIVEngine *e, DCRNvc *nvc) {
    memset(e, 0, sizeof *e);
    e->ctx = nvc;
    e->process = nvc_process;
    e->reset = nvc_reset;
    e->set_speaker = nvc_speaker;
    /* 120 ms DiT chunks fed by 160 ms content steps: output comes as 1920/1920/3840 samples per
       2560 in, and the longest wait between bursts is 5600 input samples (measured). */
    e->lag_samples = 5600;
    dcr_nvc_set_adaptive(nvc, 1);
}

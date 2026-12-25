/*
 * DCRAIVoiceCore — runs a streaming voice-conversion network next to the mic render callback.
 *
 *   audio thread:  mic samples -> lock-free ring -> (worker) ... -> ring -> converted samples
 *   worker thread: mic rate -> 16 kHz, speech detector, network, 16 kHz -> mic rate
 *
 * Battery: the worker sleeps on a semaphore; while you are quiet it only runs a cheap level
 * detector and the network does nothing. Speech wakes it (with 300 ms of pre-roll so the first
 * syllable is kept); 0.8 s of quiet puts it back to sleep. The audio thread never blocks,
 * never allocates and never takes a lock.
 *
 * Playback delay is fixed per utterance: network lag + two callbacks + measured compute time,
 * and grows by itself if output ever arrives late (the next utterance starts with that margin).
 *
 * Portable C11 + pthreads (Linux for tests, Android in the module).
 */
#ifndef DCR_AI_VOICE_CORE_H
#define DCR_AI_VOICE_CORE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* The network, seen as a 16 kHz stream processor. */
typedef struct {
    void *ctx;
    size_t (*process)(void *ctx, const float *in, size_t n, float *out, size_t cap);
    void (*reset)(void *ctx, uint64_t seed);
    void (*set_speaker)(void *ctx, const float *spk); /* 256 floats */
    int lag_samples; /* worst wait for the next output, 16 kHz samples (input ahead of output) */
} DCRAIVEngine;

typedef struct DCRNvc DCRNvc;
/* Engine view of a DCRNeuralVC instance (MeanVC2 120+40 ms). */
void dcr_aiv_engine_from_nvc(DCRAIVEngine *e, DCRNvc *nvc);

typedef struct DCRAIVCore DCRAIVCore;

enum { DCRAIVStateIdle = 0, DCRAIVStateListening = 1, DCRAIVStateConverting = 2 };

typedef struct {
    int      state;            /* DCRAIVState* */
    uint64_t sessions;         /* utterances converted */
    double   heard_seconds;    /* mic audio seen */
    double   converted_seconds;/* audio the network actually ran on */
    double   compute_seconds;  /* wall time inside the network */
    double   rtf;              /* compute / audio time, last second of speech */
    double   delay_ms;         /* playback delay of the current utterance */
    double   late_ms;          /* total output that came late (heard as gaps) */
    uint64_t overruns;         /* times the backlog was dropped because the network fell behind */
    double   sample_rate;      /* mic rate */
    double   input_gain_db;    /* level control applied to the mic before the network */
} DCRAIVStats;

/* Starts the worker thread. eng is copied; its ctx must outlive the core. */
DCRAIVCore *dcr_aiv_create(const DCRAIVEngine *eng);
/* Stops the worker. No dcr_aiv_render may be running or start afterwards. */
void dcr_aiv_destroy(DCRAIVCore *c);

/* Target voice (256-d embedding) and output gain. Any thread; applied at the next utterance. */
void dcr_aiv_set_voice(DCRAIVCore *c, const float *spk, float gain);
/* Sleep in silence (default on). Off: the network runs all the time. Any thread. */
void dcr_aiv_set_battery_saver(DCRAIVCore *c, bool on);

/* Brings speech to the level the network reads best (default on): quiet mics lose words.
   Learns from speech frames only, +21.6 dB at most. Off keeps the mic level untouched. Any thread. */
void dcr_aiv_set_input_agc(DCRAIVCore *c, bool on);
/* Lifts the top of the converted voice (+6 dB shelf above 3.5 kHz), which the network leaves
   dull. Default on. Any thread. */
void dcr_aiv_set_clarity(DCRAIVCore *c, bool on);

/* Audio thread: replaces mono[0..n) (mic samples at sample_rate) with converted voice. */
void dcr_aiv_render(DCRAIVCore *c, float *mono, uint32_t n, double sample_rate);

void dcr_aiv_get_stats(DCRAIVCore *c, DCRAIVStats *st);

/* Exposed for tests: windowed-sinc streaming resampler. */
typedef struct DCRAIVResampler DCRAIVResampler;
DCRAIVResampler *dcr_aiv_rs_create(double in_rate, double out_rate, size_t max_in);
void dcr_aiv_rs_destroy(DCRAIVResampler *r);
size_t dcr_aiv_rs_process(DCRAIVResampler *r, const float *in, size_t n, float *out, size_t cap);
int dcr_aiv_rs_lookahead(const DCRAIVResampler *r); /* input samples */

#ifdef __cplusplus
}
#endif

#endif

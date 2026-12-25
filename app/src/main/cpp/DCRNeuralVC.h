// DCRNeuralVC — streaming neural voice conversion engine (plain C).
//
// Runs the MeanVC2 "120 ms + 40 ms" model (ASLP@NPU, Apache-2.0):
//   16 kHz mic audio -> Kaldi fbank -> streaming Fast-U2++ conformer (content)
//   -> chunked DiT flow matching, 2 ODE steps (timbre of the chosen voice)
// Two deliberate departures from the authors' runtime, both measured on 24 FLEURS-ru phrases x 4
// voices (Whisper CER): 48 content frames of encoder history instead of 8, and the flow starts
// from 0.6-sigma noise. Together 17.7% -> 11.7%.
//   -> Vocos + iSTFT -> 16 kHz audio.
//
// Weights come from a GGUF file (F32 / F16 / Q8_0 tensors), read straight from
// a memory map: the quantized matrices are expanded in small tiles right before
// each matrix product, so resident memory stays near the file's used pages and
// memory traffic is a quarter of FP32. On Apple platforms the products go
// through Accelerate (cblas_sgemm, AMX); elsewhere a portable loop is used.
//
// Battery notes: everything that depends only on the voice (timbre memory,
// speaker part of the input projection) or only on the ODE step (adaLN
// modulation) is computed once, so the per-chunk work is the bare network.
//
// Not thread-safe: one engine is driven from one thread.
#ifndef DCR_NEURAL_VC_H
#define DCR_NEURAL_VC_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define DCR_NVC_SAMPLE_RATE 16000
#define DCR_NVC_SPK_DIM 256
#define DCR_NVC_MAX_STEPS 4

typedef struct DCRNvc DCRNvc;

typedef struct {
    double asr_ms;       // total time spent in the content encoder
    double dit_ms;       // total time in the DiT (both ODE steps)
    double voc_ms;       // total time in the vocoder
    uint64_t asr_calls;
    uint64_t dit_steps;  // one step = chunk_size mel frames (120 ms)
    uint64_t in_samples;
    uint64_t out_samples;
} DCRNvcStats;

// gguf/len must stay valid (e.g. a read-only mmap) until dcr_nvc_destroy.
// Returns NULL and fills err on failure.
DCRNvc *dcr_nvc_create(const void *gguf, size_t len, char *err, size_t errlen);
void dcr_nvc_destroy(DCRNvc *nvc);

// Target voice: a 256-d speaker embedding (WavLM-ECAPA space).
void dcr_nvc_set_speaker(DCRNvc *nvc, const float spk[DCR_NVC_SPK_DIM]);

// Clears all streaming state (keeps weights and voice). seed drives the noise.
void dcr_nvc_reset(DCRNvc *nvc, uint64_t seed);

// Feeds n samples (16 kHz, [-1, 1]) and copies up to cap converted samples to
// out. Returns the number written. Output lags input by a fixed amount.
size_t dcr_nvc_process(DCRNvc *nvc, const float *in, size_t n, float *out, size_t cap);

// Samples buffered inside the engine waiting to be read.
size_t dcr_nvc_pending(const DCRNvc *nvc);

// Flow-matching steps per 120 ms chunk (1..DCR_NVC_MAX_STEPS, default 2). More steps give
// cleaner speech at the cost of DiT time (each step is one full DiT pass). Takes effect on
// the next chunk; call between process calls from the same thread.
void dcr_nvc_set_steps(DCRNvc *nvc, int steps);
int dcr_nvc_get_steps(const DCRNvc *nvc);
// Lowers the step count by itself when 1.5 s of speech took over 80% of real time.
void dcr_nvc_set_adaptive(DCRNvc *nvc, int on);

// Input samples consumed per network pass (one content-encoder call).
int dcr_nvc_hop_samples(const DCRNvc *nvc);

void dcr_nvc_get_stats(const DCRNvc *nvc, DCRNvcStats *st);

// Debug taps for tests: kind 0 = content frames per encoder call (rows x 256),
// 1 = upsampled condition frames (rows x 256), 2 = mel per DiT step (rows x 80).
typedef void (*DCRNvcDebugFn)(void *ctx, int kind, const float *data, int rows, int cols);
void dcr_nvc_set_debug(DCRNvc *nvc, DCRNvcDebugFn fn, void *ctx);

// Exposed for tests: Kaldi-compatible 80-bin log-mel of one 400-sample frame
// (samples already scaled like int16, i.e. x * 32768).
void dcr_nvc_fbank_frame(const float *frame400, float out80[80]);

#ifdef __cplusplus
}
#endif

#endif

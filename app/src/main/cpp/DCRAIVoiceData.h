#ifndef DCR_AI_VOICE_DATA_H
#define DCR_AI_VOICE_DATA_H

/* Built-in AI voices (synthetic speaker embeddings for DCRNeuralVC). */

#define DCR_AI_VOICE_COUNT 23
#define DCR_AI_VOICE_DIM 256

typedef struct {
    const char *key;     /* stable id, saved in settings */
    const char *name;    /* Russian display name (UTF-8) */
    int female;
    int f0_hz;           /* measured median pitch of converted speech */
    float gain;          /* output level match (measured on test speech) */
    float spk[DCR_AI_VOICE_DIM];
} DCRAIVoiceInfo;

extern const DCRAIVoiceInfo kDCRAIVoices[DCR_AI_VOICE_COUNT];

#endif

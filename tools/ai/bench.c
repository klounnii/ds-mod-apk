/* bench model.gguf in.wav out-prefix [voice ...]: converts 16 kHz mono speech, prints speed per voice. */
#include "../../app/src/main/cpp/DCRNeuralVC.h"
#include "../../app/src/main/cpp/DCRAIVoiceData.h"
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>

static void wav_write(const char *fn, const float *x, int n) {
    FILE *f = fopen(fn, "wb");
    int h[11] = {0x46464952, 36 + n * 2, 0x45564157, 0x20746d66, 16, 1 | 1 << 16, 16000, 32000, 2 | 16 << 16, 0x61746164, n * 2};
    fwrite(h, 4, 11, f);
    for (int i = 0; i < n; i++) {
        float v = x[i] > 1 ? 1 : x[i] < -1 ? -1 : x[i];
        short s = (short)(v * 32767);
        fwrite(&s, 2, 1, f);
    }
    fclose(f);
}

int main(int ac, char **av) {
    if (ac < 4) return 2;
    int fd = open(av[1], O_RDONLY);
    struct stat st;
    if (fd < 0 || fstat(fd, &st)) return 3;
    void *map = mmap(NULL, st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    char err[256] = "";
    DCRNvc *v = dcr_nvc_create(map, st.st_size, err, sizeof err);
    if (!v) { printf("load: %s\n", err); return 4; }
    FILE *f = fopen(av[2], "rb");
    fseek(f, 0, SEEK_END);
    int n = (int)(ftell(f) - 44) / 2;
    fseek(f, 44, SEEK_SET);
    short *s = malloc(n * 2);
    if (fread(s, 2, n, f) != (size_t)n) return 5;
    float *x = calloc(n + 16000, 4), *y = calloc(n + 32000, 4);
    for (int i = 0; i < n; i++) x[i] = s[i] / 32768.f;
    n += 16000; /* a second of silence flushes the tail */
    for (int k = 0; k < DCR_AI_VOICE_COUNT; k++) {
        int want = ac == 4;
        for (int a = 4; a < ac; a++) want |= !strcmp(av[a], kDCRAIVoices[k].key);
        if (!want) continue;
        DCRNvcStats a, b;
        dcr_nvc_reset(v, 1);
        dcr_nvc_set_speaker(v, kDCRAIVoices[k].spk);
        dcr_nvc_get_stats(v, &a);
        size_t m = 0;
        for (int i = 0; i + 160 <= n; i += 160) m += dcr_nvc_process(v, x + i, 160, y + m, n + 16000 - m);
        dcr_nvc_get_stats(v, &b);
        double sec = n / 16000.0, ca = b.asr_ms - a.asr_ms, cd = b.dit_ms - a.dit_ms, cv = b.voc_ms - a.voc_ms;
        for (size_t i = 0; i < m; i++) y[i] *= kDCRAIVoices[k].gain;
        printf("%s %-12s load %.1f%% (asr %.1f dit %.1f voc %.1f)\n", kDCRAIVoices[k].key, kDCRAIVoices[k].name,
               (ca + cd + cv) / sec / 10, ca / sec / 10, cd / sec / 10, cv / sec / 10);
        char fn[512];
        snprintf(fn, sizeof fn, "%s%s.wav", av[3], kDCRAIVoices[k].key);
        wav_write(fn, y, (int)m);
    }
    dcr_nvc_destroy(v);
    return 0;
}

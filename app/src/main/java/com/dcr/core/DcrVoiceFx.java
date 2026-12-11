package com.dcr.core;

/**
 * Войсмод в реальном времени (порт DCRVoiceFX.c): питч-шифтер, биквады, линии задержки.
 * Используется только из одного аудио-потока (микрофон), без аллокаций в горячем пути
 * (скретч-буфер растёт один раз).
 */
public final class DcrVoiceFx {
    public static final int PRESET_OFF = 0;
    public static final int PRESET_GIANT = 1;      // Великан: pitch 0.62x + bass shelf + эхо
    public static final int PRESET_DEMON = 2;      // Демон: pitch 0.72x + sub-ring + drive
    public static final int PRESET_CHIPMUNK = 3;   // Бурундук / гелий: pitch 1.55x
    public static final int PRESET_ROBOT = 4;      // Робот: ring mod 115 Гц + comb
    public static final int PRESET_RADIO = 5;      // Рация: bandpass 380-3100 Гц + overdrive
    public static final int PRESET_CAVE = 6;       // Пещера: multi-tap echo
    public static final int PRESET_BASS_BOOST = 7; // Перегруз / earrape
    public static final int PRESET_COUNT = 8;

    private static final int PITCH_BUF_SIZE = 4096;
    private static final int PITCH_MASK = PITCH_BUF_SIZE - 1;
    private static final int DELAY_BUF_SIZE = 32768;
    private static final int DELAY_MASK = DELAY_BUF_SIZE - 1;
    private static final float PITCH_WIN = 1024f;
    private static final float TWO_PI = (float) (2.0 * Math.PI);

    private static final class Biquad {
        float b0 = 1f, b1, b2, a1, a2, z1, z2;

        void identity() {
            b0 = 1f; b1 = 0f; b2 = 0f; a1 = 0f; a2 = 0f; z1 = 0f; z2 = 0f;
        }

        void lowShelf(double sr, double freq, double gainDb) {
            double A = Math.pow(10.0, gainDb / 40.0);
            double w0 = 2.0 * Math.PI * freq / sr;
            double c = Math.cos(w0), s = Math.sin(w0);
            double alpha = s / 2.0 * Math.sqrt(2.0);
            double k = 2.0 * Math.sqrt(A) * alpha;
            double nb0 = A * ((A + 1.0) - (A - 1.0) * c + k);
            double nb1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * c);
            double nb2 = A * ((A + 1.0) - (A - 1.0) * c - k);
            double a0 = (A + 1.0) + (A - 1.0) * c + k;
            double na1 = -2.0 * ((A - 1.0) + (A + 1.0) * c);
            double na2 = (A + 1.0) + (A - 1.0) * c - k;
            set(nb0 / a0, nb1 / a0, nb2 / a0, na1 / a0, na2 / a0);
        }

        void highPass(double sr, double freq, double q) {
            double w0 = 2.0 * Math.PI * freq / sr;
            double c = Math.cos(w0), s = Math.sin(w0);
            double alpha = s / (2.0 * q);
            double a0 = 1.0 + alpha;
            set(((1.0 + c) / 2.0) / a0, (-(1.0 + c)) / a0, ((1.0 + c) / 2.0) / a0,
                    (-2.0 * c) / a0, (1.0 - alpha) / a0);
        }

        void lowPass(double sr, double freq, double q) {
            double w0 = 2.0 * Math.PI * freq / sr;
            double c = Math.cos(w0), s = Math.sin(w0);
            double alpha = s / (2.0 * q);
            double a0 = 1.0 + alpha;
            set(((1.0 - c) / 2.0) / a0, (1.0 - c) / a0, ((1.0 - c) / 2.0) / a0,
                    (-2.0 * c) / a0, (1.0 - alpha) / a0);
        }

        private void set(double nb0, double nb1, double nb2, double na1, double na2) {
            b0 = (float) nb0; b1 = (float) nb1; b2 = (float) nb2;
            a1 = (float) na1; a2 = (float) na2;
            z1 = 0f; z2 = 0f;
        }

        float step(float x) {
            float y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
    }

    private final float[] pitchBuf = new float[PITCH_BUF_SIZE];
    private int pitchWrite;
    private float phasor;

    private final float[] delayBuf = new float[DELAY_BUF_SIZE];
    private int delayWrite;
    private float lpState;

    private final Biquad eq1 = new Biquad();
    private final Biquad eq2 = new Biquad();
    private float oscPhase;
    private int rngState = 0x9E3779B9;

    private double sampleRate = DcrPcm.TARGET_SAMPLE_RATE;
    private int activePreset = PRESET_OFF;
    private float[] mono = new float[1024];

    public int activePreset() {
        return activePreset;
    }

    public void resetBuffers() {
        java.util.Arrays.fill(pitchBuf, 0f);
        java.util.Arrays.fill(delayBuf, 0f);
        pitchWrite = 0;
        phasor = 0f;
        delayWrite = 0;
        lpState = 0f;
        eq1.z1 = eq1.z2 = 0f;
        eq2.z1 = eq2.z2 = 0f;
        oscPhase = 0f;
    }

    public void configure(int preset, double sr) {
        if (Double.isNaN(sr) || sr < 8000.0 || sr > 192000.0) sr = DcrPcm.TARGET_SAMPLE_RATE;
        if (preset < 0 || preset >= PRESET_COUNT) preset = PRESET_OFF;
        boolean changed = activePreset != preset || Math.abs(sampleRate - sr) > 1.0;
        activePreset = preset;
        sampleRate = sr;
        if (!changed) return;

        resetBuffers();
        eq1.identity();
        eq2.identity();
        switch (preset) {
            case PRESET_GIANT:
                eq1.lowShelf(sr, 190.0, 9.0);
                eq2.lowPass(sr, 2600.0, 0.707);
                break;
            case PRESET_DEMON:
                eq1.lowShelf(sr, 220.0, 7.0);
                break;
            case PRESET_RADIO:
                eq1.highPass(sr, 380.0, 0.8);
                eq2.lowPass(sr, 3100.0, 0.8);
                break;
            default:
                break;
        }
    }

    private float pitchReadInterp(float delaySamples) {
        float rp = pitchWrite - delaySamples;
        while (rp < 0f) rp += PITCH_BUF_SIZE;
        int i0 = ((int) rp) & PITCH_MASK;
        int i1 = (i0 + 1) & PITCH_MASK;
        float frac = rp - (float) Math.floor(rp);
        return pitchBuf[i0] * (1f - frac) + pitchBuf[i1] * frac;
    }

    private float pitchStep(float x, float ratio) {
        pitchBuf[pitchWrite] = x;
        float p1 = phasor;
        float p2 = p1 + 0.5f;
        if (p2 >= 1f) p2 -= 1f;
        float d1 = p1 * PITCH_WIN + 2f;
        float d2 = p2 * PITCH_WIN + 2f;
        /* Комплементарный кроссфейд Ханна: w1 + w2 == 1 */
        float w1 = 0.5f * (1f - (float) Math.cos(TWO_PI * p1));
        float w2 = 1f - w1;
        float y = w1 * pitchReadInterp(d1) + w2 * pitchReadInterp(d2);
        pitchWrite = (pitchWrite + 1) & PITCH_MASK;
        phasor += (1f - ratio) / PITCH_WIN;
        while (phasor >= 1f) phasor -= 1f;
        while (phasor < 0f) phasor += 1f;
        return y;
    }

    private float delayRead(int delaySamples) {
        if (delaySamples >= DELAY_BUF_SIZE) delaySamples = DELAY_BUF_SIZE - 1;
        return delayBuf[(delayWrite - delaySamples) & DELAY_MASK];
    }

    private void delayWrite(float x) {
        delayBuf[delayWrite] = x;
        delayWrite = (delayWrite + 1) & DELAY_MASK;
    }

    private float noise() {
        int x = rngState;
        x ^= x << 13;
        x ^= x >>> 17;
        x ^= x << 5;
        rngState = x;
        return ((x & 0xFFFF) / 32768f) - 1f;
    }

    private static float tanh(float x) {
        return (float) Math.tanh(x);
    }

    /** Обрабатывает моно float-блок на месте. */
    public void processMono(float[] s, int n) {
        if (s == null || n <= 0 || activePreset == PRESET_OFF) return;
        final float sr = (float) sampleRate;
        switch (activePreset) {
            case PRESET_GIANT: {
                int tap = (int) (sr * 0.085f);
                for (int i = 0; i < n; i++) {
                    float p = pitchStep(s[i], 0.62f);
                    float eq = eq2.step(eq1.step(p));
                    float delayed = delayRead(tap);
                    lpState = 0.65f * lpState + 0.35f * delayed;
                    delayWrite(eq + 0.28f * lpState);
                    s[i] = DcrPcm.clamp(tanh(eq * 1.25f + lpState * 0.32f));
                }
                break;
            }
            case PRESET_DEMON: {
                float inc = TWO_PI * 30f / sr;
                for (int i = 0; i < n; i++) {
                    float eq = eq1.step(pitchStep(s[i], 0.72f));
                    float mod = 0.72f + 0.28f * (float) Math.sin(oscPhase);
                    oscPhase += inc;
                    if (oscPhase >= TWO_PI) oscPhase -= TWO_PI;
                    s[i] = DcrPcm.clamp(tanh(eq * mod * 1.6f));
                }
                break;
            }
            case PRESET_CHIPMUNK: {
                for (int i = 0; i < n; i++) s[i] = DcrPcm.clamp(pitchStep(s[i], 1.55f) * 1.15f);
                break;
            }
            case PRESET_ROBOT: {
                float inc = TWO_PI * 115f / sr;
                int comb = (int) (sr * 0.0075f);
                for (int i = 0; i < n; i++) {
                    float carrier = (float) Math.sin(oscPhase);
                    oscPhase += inc;
                    if (oscPhase >= TWO_PI) oscPhase -= TWO_PI;
                    float y = s[i] * carrier + 0.52f * delayRead(comb);
                    delayWrite(DcrPcm.clamp(y));
                    s[i] = DcrPcm.clamp(tanh(y * 1.35f));
                }
                break;
            }
            case PRESET_RADIO: {
                for (int i = 0; i < n; i++) {
                    float x = eq2.step(eq1.step(s[i]));
                    s[i] = DcrPcm.clamp(tanh(x * 3.2f) * 0.85f + noise() * 0.006f);
                }
                break;
            }
            case PRESET_CAVE: {
                int d1 = (int) (sr * 0.145f);
                int d2 = (int) (sr * 0.275f);
                for (int i = 0; i < n; i++) {
                    float x = s[i];
                    float wet = 0.55f * delayRead(d1) + 0.35f * delayRead(d2);
                    lpState = 0.5f * lpState + 0.5f * wet;
                    delayWrite(DcrPcm.clamp(x + 0.45f * lpState));
                    s[i] = DcrPcm.clamp(x * 0.8f + lpState * 0.55f);
                }
                break;
            }
            case PRESET_BASS_BOOST: {
                for (int i = 0; i < n; i++) {
                    float b = s[i] * 7.5f;
                    if (b > 0.92f) b = 0.92f;
                    if (b < -0.92f) b = -0.92f;
                    s[i] = b;
                }
                break;
            }
            default:
                break;
        }
    }

    /**
     * Interleaved float-буфер на месте: берёт канал 0 как моно, применяет эффект (если applyFx),
     * подмешивает/заменяет саундпадом и пишет результат во все каналы
     * (порт dcr_fx_process_buffers_inplace).
     */
    public void processInterleaved(float[] buf, int frames, int channels, boolean applyFx,
                                   float[] soundpad, int soundpadFrames,
                                   boolean soundpadReplace, float soundpadGain) {
        if (buf == null || frames <= 0 || channels <= 0 || buf.length < frames * channels) return;
        boolean hasFx = applyFx && activePreset != PRESET_OFF;
        boolean hasSp = soundpad != null && soundpadFrames > 0;
        if (!hasFx && !hasSp) return;

        if (mono.length < frames) mono = new float[frames];
        float[] m = mono;
        for (int i = 0; i < frames; i++) m[i] = buf[i * channels];

        if (hasFx) processMono(m, frames);

        if (hasSp) {
            int n = Math.min(frames, soundpadFrames);
            for (int i = 0; i < n; i++) {
                float sp = soundpad[i] * soundpadGain;
                m[i] = DcrPcm.clamp(soundpadReplace ? sp : m[i] + sp);
            }
        }

        for (int i = 0; i < frames; i++) {
            float v = DcrPcm.clamp(m[i]);
            int base = i * channels;
            for (int c = 0; c < channels; c++) buf[base + c] = v;
        }
    }

    /** Подмешивает моно-сигнал во все каналы без изменения остального звука (для мониторинга). */
    public static void addMonoToInterleaved(float[] buf, int frames, int channels,
                                            float[] mono, int monoFrames, float gain) {
        int n = Math.min(frames, monoFrames);
        for (int i = 0; i < n; i++) {
            float add = mono[i] * gain;
            int base = i * channels;
            for (int c = 0; c < channels; c++) buf[base + c] = DcrPcm.clamp(buf[base + c] + add);
        }
    }

    public static String presetNameRu(int preset) {
        switch (preset) {
            case PRESET_OFF:        return "Выкл (обычный голос)";
            case PRESET_GIANT:      return "🗿 Великан (низкий бас + эхо)";
            case PRESET_DEMON:      return "👹 Демон";
            case PRESET_CHIPMUNK:   return "🐿 Бурундук (гелий)";
            case PRESET_ROBOT:      return "🤖 Робот";
            case PRESET_RADIO:      return "📻 Рация / мегафон";
            case PRESET_CAVE:       return "🏔 Пещера (эхо)";
            case PRESET_BASS_BOOST: return "🔊 Перегруз (earrape)";
            default:                return "Выкл";
        }
    }
}

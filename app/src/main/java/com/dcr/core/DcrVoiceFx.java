package com.dcr.core;

/**
 * Войсмод в реальном времени (полный порт DCRVoiceFX.c iOS-версии, 16 голосов):
 * питч-шифтер, TD-PSOLA для «Женского», биквады, линии задержки, реверб.
 * Используется только из одного аудио-потока (микрофон), без аллокаций в горячем пути.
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
    public static final int PRESET_FEMALE = 8;     // Женский: PSOLA pitch 1.65x, форманты 1.18x
    public static final int PRESET_MALE_DEEP = 9;  // Низкий мужской
    public static final int PRESET_KID = 10;       // Ребёнок
    public static final int PRESET_ALIEN = 11;     // Пришелец
    public static final int PRESET_TELEPHONE = 12; // Телефон
    public static final int PRESET_UNDERWATER = 13;// Под водой
    public static final int PRESET_HALL = 14;      // Зал
    public static final int PRESET_VILLAIN = 15;   // Злодей
    public static final int PRESET_COUNT = 16;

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

        void highShelf(double sr, double freq, double gainDb) {
            double A = Math.pow(10.0, gainDb / 40.0);
            double w0 = 2.0 * Math.PI * freq / sr;
            double c = Math.cos(w0), s = Math.sin(w0);
            double alpha = s / 2.0 * Math.sqrt(2.0);
            double k = 2.0 * Math.sqrt(A) * alpha;
            double nb0 = A * ((A + 1.0) + (A - 1.0) * c + k);
            double nb1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * c);
            double nb2 = A * ((A + 1.0) + (A - 1.0) * c - k);
            double a0 = (A + 1.0) - (A - 1.0) * c + k;
            double na1 = 2.0 * ((A - 1.0) - (A + 1.0) * c);
            double na2 = (A + 1.0) - (A - 1.0) * c - k;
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

    /** TD-PSOLA: двигает тон, сохраняя форманты (голос звучит как другой человек). */
    private static final class Psola {
        static final int BUF = 8192, MASK = BUF - 1;
        static final int DEC = 2048, DMASK = DEC - 1;
        final float[] in = new float[BUF];
        final float[] out = new float[BUF];
        final float[] dec = new float[DEC];
        final float[] nc = new float[1002];
        long inN, decN;
        double synNext, anaMark;
        float period, voiced, lp1, lp2;
        int hopCount, delay;

        void reset(double sr) {
            java.util.Arrays.fill(in, 0f);
            java.util.Arrays.fill(out, 0f);
            java.util.Arrays.fill(dec, 0f);
            inN = 0; decN = 0;
            synNext = 0; anaMark = 0;
            voiced = 0; lp1 = 0; lp2 = 0; hopCount = 0;
            delay = (int) (sr * 0.036);
            period = (float) (sr / 140.0);
        }

        void track(double sr) {
            double srd = sr / 4.0;
            int lagMin = (int) (srd / 450.0);
            int lagMax = (int) (srd / 80.0);
            if (lagMin < 2) lagMin = 2;
            if (lagMax > 1000) lagMax = 1000;
            int W = (int) (srd * 0.04);
            if (W > DEC - lagMax - 4) W = DEC - lagMax - 4;
            if (W < 32 || lagMax <= lagMin + 2) return;
            if (decN < W + lagMax + 2) return;

            long end = decN;
            long x0 = end - W;
            float e1 = 0f;
            for (int i = 0; i < W; i++) {
                float v = dec[(int) ((x0 + i) & DMASK)];
                e1 += v * v;
            }
            if (e1 / W < 4e-6f) {
                voiced *= 0.5f;
                return;
            }
            float e2 = 0f;
            long y0 = x0 - lagMin;
            for (int i = 0; i < W; i++) {
                float v = dec[(int) ((y0 + i) & DMASK)];
                e2 += v * v;
            }
            float best = -1f;
            for (int l = lagMin; l <= lagMax; l++) {
                long yb = x0 - l;
                if (l > lagMin) {
                    float add = dec[(int) (yb & DMASK)];
                    float drop = dec[(int) ((yb + W) & DMASK)];
                    e2 += add * add - drop * drop;
                    if (e2 < 0f) e2 = 0f;
                }
                float r = 0f;
                for (int i = 0; i < W; i++) {
                    r += dec[(int) ((x0 + i) & DMASK)] * dec[(int) ((yb + i) & DMASK)];
                }
                float v = (float) (r / Math.sqrt(e1 * e2 + 1e-12f));
                nc[l] = v;
                if (v > best) best = v;
            }
            int pick = -1;
            for (int l = lagMin + 1; l < lagMax; l++) {
                if (nc[l] >= 0.86f * best && nc[l] >= nc[l - 1] && nc[l] >= nc[l + 1]) {
                    pick = l;
                    break;
                }
            }
            boolean isVoiced = pick > 0 && best > 0.55f;
            voiced = 0.55f * voiced + 0.45f * (isVoiced ? 1f : 0f);
            if (!isVoiced) return;
            float a = nc[pick - 1], b = nc[pick], c = nc[pick + 1];
            float den = a - 2f * b + c;
            float off = Math.abs(den) > 1e-9f ? 0.5f * (a - c) / den : 0f;
            if (off > 0.5f) off = 0.5f;
            if (off < -0.5f) off = -0.5f;
            float T = (pick + off) * 4f;
            float rel = Math.abs(T - period) / period;
            period = rel < 0.25f ? 0.6f * period + 0.4f * T : T;
        }

        float step(double sr, float x, float ratio, float formant) {
            final long k = inN;
            in[(int) (k & MASK)] = x;
            inN = k + 1;

            lp1 += 0.3f * (x - lp1);
            lp2 += 0.3f * (lp1 - lp2);
            if ((k & 3) == 3) {
                dec[(int) (decN & DMASK)] = lp2;
                decN++;
                int hop = (int) (sr / 4.0 * 0.008);
                if (hop < 8) hop = 8;
                if (++hopCount >= hop) {
                    hopCount = 0;
                    track(sr);
                }
            }

            float tmax = (float) (sr / 80.0), tmin = (float) (sr / 450.0);
            for (int guard = 0; guard < 8; guard++) {
                float T = period;
                if (T < tmin) T = tmin;
                if (T > tmax) T = tmax;
                double s = synNext;
                if ((double) k < s + 1.5 * T + 2.0) break;
                boolean v = voiced > 0.5f;
                if (!v) T = (float) (sr * 0.006);
                if (v) {
                    if (anaMark < s - 4.0 * T || anaMark > s + 4.0 * T) anaMark = s;
                    while (anaMark + 0.5 * T < s) anaMark += T;
                    while (anaMark - 0.5 * T > s) anaMark -= T;
                } else {
                    anaMark = s;
                }
                float f = v ? formant : 1f;
                float g = v ? f / ratio : 1f;
                double a = anaMark;
                double h = (double) T / f;
                long u0 = (long) Math.ceil(s - h), u1 = (long) Math.floor(s + h);
                for (long u = u0; u <= u1; u++) {
                    if (u < 0) continue;
                    double din = (u - s) * f;
                    if (din <= -T || din >= T) continue;
                    float w = 0.5f * (1f + (float) Math.cos(Math.PI * din / T));
                    double pos = a + din;
                    if (pos < 0.0 || pos >= (double) (k + 1) - 1.0 || pos < (double) (k + 1) - BUF + 2.0) continue;
                    long i0 = (long) pos;
                    float fr = (float) (pos - i0);
                    float val = in[(int) (i0 & MASK)] * (1f - fr) + in[(int) ((i0 + 1) & MASK)] * fr;
                    out[(int) (u & MASK)] += g * w * val;
                }
                synNext = s + (v ? (double) T / ratio : (double) T);
            }

            float y = 0f;
            if (k >= delay) {
                int t = (int) ((k - delay) & MASK);
                y = out[t];
                out[t] = 0f;
            }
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
    private final Biquad eq3 = new Biquad();
    private final Psola psola = new Psola();
    private float oscPhase, oscPhase2;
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
        eq3.z1 = eq3.z2 = 0f;
        oscPhase = 0f;
        oscPhase2 = 0f;
        psola.reset(sampleRate);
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
        eq3.identity();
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
            case PRESET_FEMALE:
                eq1.highPass(sr, 165.0, 0.707);
                eq2.lowShelf(sr, 320.0, -2.5);
                eq3.highShelf(sr, 3800.0, 3.5);
                break;
            case PRESET_MALE_DEEP:
                eq1.lowShelf(sr, 160.0, 5.0);
                eq2.lowPass(sr, 6000.0, 0.707);
                break;
            case PRESET_KID:
                eq1.highPass(sr, 230.0, 0.707);
                eq2.lowPass(sr, 7500.0, 0.707);
                break;
            case PRESET_ALIEN:
                eq1.highPass(sr, 180.0, 0.707);
                break;
            case PRESET_TELEPHONE:
                eq1.highPass(sr, 320.0, 1.0);
                eq2.lowPass(sr, 3300.0, 1.0);
                break;
            case PRESET_UNDERWATER:
                eq1.lowPass(sr, 650.0, 1.1);
                eq2.lowPass(sr, 900.0, 0.707);
                break;
            case PRESET_HALL:
                eq1.highPass(sr, 120.0, 0.707);
                eq2.lowPass(sr, 5200.0, 0.707);
                break;
            case PRESET_VILLAIN:
                eq1.lowShelf(sr, 140.0, 8.0);
                eq2.lowPass(sr, 3600.0, 0.707);
                break;
            default:
                break;
        }
    }

    private float pitchRead(float delaySamples) {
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
        float w1 = 0.5f * (1f - (float) Math.cos(TWO_PI * p1));
        float w2 = 1f - w1;
        float y = w1 * pitchRead(d1) + w2 * pitchRead(d2);
        pitchWrite = (pitchWrite + 1) & PITCH_MASK;
        phasor += (1f - ratio) / PITCH_WIN;
        while (phasor >= 1f) phasor -= 1f;
        while (phasor < 0f) phasor += 1f;
        return y;
    }

    private float delayRead(int d) {
        if (d >= DELAY_BUF_SIZE) d = DELAY_BUF_SIZE - 1;
        return delayBuf[(delayWrite - d) & DELAY_MASK];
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

    private static float clamp(float x) {
        return DcrPcm.clamp(x);
    }

    private float advance(float phase, float inc) {
        phase += inc;
        if (phase >= TWO_PI) phase -= TWO_PI;
        return phase;
    }

    public void processMono(float[] s, int n) {
        if (s == null || n <= 0 || activePreset == PRESET_OFF) return;
        final float sr = (float) sampleRate;
        switch (activePreset) {
            case PRESET_GIANT: {
                int dTap = (int) (sr * 0.085f);
                for (int i = 0; i < n; i++) {
                    float p = pitchStep(s[i], 0.62f);
                    float eq = eq2.step(eq1.step(p));
                    float delayed = delayRead(dTap);
                    lpState = 0.65f * lpState + 0.35f * delayed;
                    delayWrite(eq + 0.28f * lpState);
                    s[i] = clamp(tanh(eq * 1.25f + lpState * 0.32f));
                }
                break;
            }
            case PRESET_DEMON: {
                float inc = TWO_PI * 30f / sr;
                for (int i = 0; i < n; i++) {
                    float eq = eq1.step(pitchStep(s[i], 0.72f));
                    float mod = 0.72f + 0.28f * (float) Math.sin(oscPhase);
                    oscPhase = advance(oscPhase, inc);
                    s[i] = clamp(tanh(eq * mod * 1.6f));
                }
                break;
            }
            case PRESET_CHIPMUNK:
                for (int i = 0; i < n; i++) s[i] = clamp(pitchStep(s[i], 1.55f) * 1.15f);
                break;
            case PRESET_ROBOT: {
                float inc = TWO_PI * 115f / sr;
                int combD = (int) (sr * 0.0075f);
                for (int i = 0; i < n; i++) {
                    float carrier = (float) Math.sin(oscPhase);
                    oscPhase = advance(oscPhase, inc);
                    float y = s[i] * carrier + 0.52f * delayRead(combD);
                    delayWrite(clamp(y));
                    s[i] = clamp(tanh(y * 1.35f));
                }
                break;
            }
            case PRESET_RADIO:
                for (int i = 0; i < n; i++) {
                    float x = eq2.step(eq1.step(s[i]));
                    s[i] = clamp(tanh(x * 3.2f) * 0.85f + noise() * 0.006f);
                }
                break;
            case PRESET_CAVE: {
                int d1 = (int) (sr * 0.145f), d2 = (int) (sr * 0.275f);
                for (int i = 0; i < n; i++) {
                    float x = s[i];
                    float wet = 0.55f * delayRead(d1) + 0.35f * delayRead(d2);
                    lpState = 0.5f * lpState + 0.5f * wet;
                    delayWrite(clamp(x + 0.45f * lpState));
                    s[i] = clamp(x * 0.8f + lpState * 0.55f);
                }
                break;
            }
            case PRESET_BASS_BOOST:
                for (int i = 0; i < n; i++) {
                    float b = s[i] * 7.5f;
                    s[i] = b > 0.92f ? 0.92f : (b < -0.92f ? -0.92f : b);
                }
                break;
            case PRESET_FEMALE:
                for (int i = 0; i < n; i++) {
                    float p = psola.step(sampleRate, s[i], 1.65f, 1.18f);
                    float y = eq3.step(eq2.step(eq1.step(p))) * 1.15f;
                    float a = Math.abs(y);
                    if (a > 0.8f) {
                        float c = 0.8f + 0.2f * tanh((a - 0.8f) / 0.2f);
                        y = y < 0f ? -c : c;
                    }
                    s[i] = clamp(y);
                }
                break;
            case PRESET_MALE_DEEP:
                for (int i = 0; i < n; i++) {
                    float y = eq2.step(eq1.step(pitchStep(s[i], 0.80f)));
                    s[i] = clamp(tanh(y * 1.15f));
                }
                break;
            case PRESET_KID:
                for (int i = 0; i < n; i++) {
                    float y = eq2.step(eq1.step(pitchStep(s[i], 1.45f)));
                    s[i] = clamp(y * 1.15f);
                }
                break;
            case PRESET_ALIEN: {
                float vibInc = TWO_PI * 6.5f / sr, ringInc = TWO_PI * 55f / sr;
                for (int i = 0; i < n; i++) {
                    float ratio = 1.15f + 0.06f * (float) Math.sin(oscPhase);
                    oscPhase = advance(oscPhase, vibInc);
                    float p = pitchStep(s[i], ratio);
                    float ring = p * (float) Math.sin(oscPhase2);
                    oscPhase2 = advance(oscPhase2, ringInc);
                    s[i] = clamp(eq1.step(0.65f * p + 0.45f * ring) * 1.2f);
                }
                break;
            }
            case PRESET_TELEPHONE:
                for (int i = 0; i < n; i++) {
                    float y = eq2.step(eq1.step(s[i]));
                    s[i] = clamp(tanh(y * 2.2f) * 0.8f);
                }
                break;
            case PRESET_UNDERWATER: {
                float inc = TWO_PI * 3.2f / sr;
                for (int i = 0; i < n; i++) {
                    float ratio = 1f + 0.035f * (float) Math.sin(oscPhase);
                    oscPhase = advance(oscPhase, inc);
                    float y = eq2.step(eq1.step(pitchStep(s[i], ratio)));
                    s[i] = clamp(y * 1.6f);
                }
                break;
            }
            case PRESET_HALL: {
                int t0 = (int) (sr * 0.037f), t1 = (int) (sr * 0.053f), t2 = (int) (sr * 0.079f),
                        t3 = (int) (sr * 0.113f), t4 = (int) (sr * 0.151f);
                for (int i = 0; i < n; i++) {
                    float x = eq1.step(s[i]);
                    float wet = 0.32f * delayRead(t0) + 0.27f * delayRead(t1) + 0.22f * delayRead(t2)
                            + 0.18f * delayRead(t3) + 0.14f * delayRead(t4);
                    lpState = 0.55f * lpState + 0.45f * wet;
                    delayWrite(clamp(x + 0.62f * lpState));
                    s[i] = clamp(eq2.step(x * 0.85f + lpState * 0.7f));
                }
                break;
            }
            case PRESET_VILLAIN:
                for (int i = 0; i < n; i++) {
                    float y = eq2.step(eq1.step(pitchStep(s[i], 0.70f)));
                    s[i] = clamp(tanh(y * 1.9f) * 0.9f);
                }
                break;
            default:
                break;
        }
        for (int i = 0; i < n; i++) if (Float.isNaN(s[i]) || Float.isInfinite(s[i])) s[i] = 0f;
    }

    /**
     * Interleaved float-буфер на месте: берёт канал 0 как моно, применяет эффект (если applyFx),
     * подмешивает/заменяет саундпадом (голос приглушается под звуком, мягкий лимитер)
     * и пишет результат во все каналы (порт dcr_fx_process_buffers_inplace).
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
                float mix = soundpadReplace ? sp : (m[i] * 0.55f + sp);
                float a = Math.abs(mix);
                if (a > 0.85f) {
                    float y = 0.85f + 0.15f * tanh((a - 0.85f) / 0.15f);
                    mix = mix < 0f ? -y : y;
                }
                m[i] = clamp(mix);
            }
        }

        for (int i = 0; i < frames; i++) {
            float v = clamp(m[i]);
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
            case PRESET_GIANT:      return "Великан";
            case PRESET_DEMON:      return "Демон";
            case PRESET_CHIPMUNK:   return "Бурундук";
            case PRESET_ROBOT:      return "Робот";
            case PRESET_RADIO:      return "Рация";
            case PRESET_CAVE:       return "Пещера";
            case PRESET_BASS_BOOST: return "Перегруз";
            case PRESET_FEMALE:     return "Женский";
            case PRESET_MALE_DEEP:  return "Низкий";
            case PRESET_KID:        return "Ребёнок";
            case PRESET_ALIEN:      return "Пришелец";
            case PRESET_TELEPHONE:  return "Телефон";
            case PRESET_UNDERWATER: return "Под водой";
            case PRESET_HALL:       return "Зал";
            case PRESET_VILLAIN:    return "Злодей";
            default:                return "Обычный";
        }
    }
}

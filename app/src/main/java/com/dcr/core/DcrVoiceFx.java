package com.dcr.core;

/**
 * Войсмод в реальном времени (порт DCRVoiceFX.c iOS-версии, 23 голоса): TD-PSOLA с подстройкой
 * под твой собственный тон, шёпот через LPC, биквады, линии задержки, реверб.
 * Великан, Демон, Злодей, Бурундук, Ребёнок и Пришелец тоже идут через PSOLA: прежний
 * сдвиг тона двумя линиями задержки дрожал и «булькал».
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
    public static final int PRESET_GIRL = 16;      // Девушка
    public static final int PRESET_OLD = 17;       // Дед: дрожь, хрипотца
    public static final int PRESET_LADY = 18;      // Женщина
    public static final int PRESET_TEEN = 19;      // Подросток
    public static final int PRESET_MAN = 20;       // Мужчина
    public static final int PRESET_ANNOUNCER = 21; // Диктор: низкий, с компрессией
    public static final int PRESET_WHISPER = 22;   // Шёпот
    public static final int PRESET_COUNT = 23;

    /** Порядок в меню — как в iOS: сначала живые голоса, потом эффекты. */
    public static final int[] ORDER = {
            PRESET_OFF, PRESET_FEMALE, PRESET_GIRL, PRESET_LADY, PRESET_MAN, PRESET_MALE_DEEP, PRESET_TEEN,
            PRESET_ANNOUNCER, PRESET_OLD, PRESET_KID, PRESET_WHISPER, PRESET_TELEPHONE, PRESET_GIANT, PRESET_DEMON,
            PRESET_VILLAIN, PRESET_ROBOT, PRESET_CHIPMUNK, PRESET_ALIEN, PRESET_RADIO, PRESET_CAVE, PRESET_HALL,
            PRESET_UNDERWATER, PRESET_BASS_BOOST};

    /** Эффекты, которые шумоподавление Discord принимает за шум и вырезает. */
    public static boolean needsRawMic(int p) {
        switch (p) {
            case PRESET_WHISPER: case PRESET_ROBOT: case PRESET_RADIO: case PRESET_CAVE: case PRESET_BASS_BOOST:
            case PRESET_ALIEN: case PRESET_UNDERWATER: case PRESET_HALL: case PRESET_DEMON:
                return true;
            default:
                return false;
        }
    }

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

        void peak(double sr, double freq, double gainDb, double q) {
            double A = Math.pow(10.0, gainDb / 40.0);
            double w0 = 2.0 * Math.PI * freq / sr;
            double c = Math.cos(w0), alpha = Math.sin(w0) / (2.0 * q);
            double a0 = 1.0 + alpha / A;
            set((1.0 + alpha * A) / a0, -2.0 * c / a0, (1.0 - alpha * A) / a0, -2.0 * c / a0, (1.0 - alpha / A) / a0);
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
    static final class Psola {
        /** Анализ опережает синтез: начало слога не проскакивает своим голосом. */
        static final double LOOKAHEAD = 0.012;
        static final int BUF = 8192, MASK = BUF - 1;
        static final int DEC = 2048, DMASK = DEC - 1;
        final float[] in = new float[BUF];
        final float[] out = new float[BUF];
        final float[] dec = new float[DEC];
        final float[] nc = new float[1002];
        long inN, decN;
        double synNext, anaMark;
        float period, voiced, lp1, lp2, f0Avg, jitter, shimmer;
        int hopCount, delay, rng, f0N;

        void reset(double sr) {
            java.util.Arrays.fill(in, 0f);
            java.util.Arrays.fill(out, 0f);
            java.util.Arrays.fill(dec, 0f);
            inN = 0; decN = 0;
            synNext = 0; anaMark = 0;
            voiced = 0; wasVoiced = false; lp1 = 0; lp2 = 0; hopCount = 0;
            delay = (int) (sr * (0.036 + LOOKAHEAD));
            f0Avg = 0; f0N = 0; jitter = 0; shimmer = 0; rng = 0x2545F491;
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
            if (isVoiced && voiced < 0.6f) voiced = 0.6f;       // быстро включается, медленно отпускает
            else voiced = 0.55f * voiced + 0.45f * (isVoiced ? 1f : 0f);
            if (!isVoiced) return;
            float a = nc[pick - 1], b = nc[pick], c = nc[pick + 1];
            float den = a - 2f * b + c;
            float off = Math.abs(den) > 1e-9f ? 0.5f * (a - c) / den : 0f;
            if (off > 0.5f) off = 0.5f;
            if (off < -0.5f) off = -0.5f;
            float T = (pick + off) * 4f;
            float rel = Math.abs(T - period) / period;
            period = rel < 0.25f ? 0.6f * period + 0.4f * T : T;
            // обычный тон говорящего: любой голос приходит к одной цели. Это медиана, а не среднее —
            // высокие ударные слоги и ошибки на октаву тянули среднее вверх, и «женский» выходил на 40 Гц ниже нужного
            float f0 = (float) (sr / T);
            if (best > 0.7f && f0 > 65f && f0 < 400f) {
                if (f0Avg <= 0f) f0Avg = f0;
                float k = f0N < 120 ? 0.02f - 0.00014f * f0N : 0.002f;
                f0N++;
                float d = (f0 - f0Avg) / (0.06f * f0Avg);
                f0Avg *= 1f + k * Math.max(-1f, Math.min(1f, d));
            }
        }

        private boolean wasVoiced;

        /**
         * Ставит метку на голосовой импульс (пик энергии периода рядом с ней). Метки «просто через период»
         * уплывают от импульсов, кусочки режут голос в случайном месте — отсюда гул и «робот».
         */
        private double align(double mark, float T, double range) {
            int hw = Math.max(2, Math.round(0.1f * T)), r = (int) Math.round(range / 4);   // dec — каждый 4-й отсчёт
            long c = Math.round((mark + 1.67) / 4);
            double best = -1, left = 0, right = 0, prev = 0;
            int at = 0;
            for (int d = -r; d <= r; d++) {
                if (c + d + hw >= decN || c + d - hw < 0) continue;
                double e = 0;
                for (int i = -hw; i <= hw; i++) {
                    float v = dec[(int) ((c + d + i) & DMASK)];
                    e += v * v * (1 + Math.cos(Math.PI * i / (hw + 1)));
                }
                double u = r > 0 ? d / (double) r : 0;
                e *= 1 - 0.3 * u * u;
                if (best >= 0 && d == at + 1) right = e;
                if (e > best) {
                    best = e;
                    at = d;
                    left = prev;
                    right = 0;
                }
                prev = e;
            }
            if (best <= 0) return mark;
            double den = left - 2 * best + right, off = 0;
            if (left > 0 && right > 0 && Math.abs(den) > 1e-12) off = Math.max(-0.5, Math.min(0.5, 0.5 * (left - right) / den));
            return mark + (at + off) * 4;
        }

        private float rnd() {
            rng = xorshift(rng);
            return ((rng & 0xFFFF) / 32768f) - 1f;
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
                if ((double) k < s + 1.5 * T + 2.0 + LOOKAHEAD * sr) break;
                boolean v = voiced > 0.5f;
                if (!v) T = (float) (sr * 0.006);
                if (v) {
                    if (anaMark < s - 4.0 * T || anaMark > s + 4.0 * T) anaMark = s;
                    boolean moved = false;
                    while (anaMark + 0.5 * T < s) {
                        anaMark += T;
                        moved = true;
                    }
                    while (anaMark - 0.5 * T > s) {
                        anaMark -= T;
                        moved = true;
                    }
                    if (!wasVoiced) anaMark = align(anaMark, T, 0.5 * T);
                    else if (moved) anaMark = align(anaMark, T, 0.2 * T);
                } else {
                    anaMark = s;
                }
                wasVoiced = v;
                float f = v ? formant : 1f;
                // при повышении тона окно короче: иначе под новым голосом слышен старый
                float W = v && ratio > 1f ? T / (float) Math.sqrt(ratio) : T;
                float g = v ? f * T / (W * ratio) : 1f;
                if (v && shimmer > 0f) g *= 1f + shimmer * rnd();
                double a = anaMark;
                double h = (double) W / f;
                long u0 = (long) Math.ceil(s - h), u1 = (long) Math.floor(s + h);
                for (long u = u0; u <= u1; u++) {
                    if (u < 0) continue;
                    double din = (u - s) * f;
                    if (din <= -W || din >= W) continue;
                    float w = 0.5f * (1f + (float) Math.cos(Math.PI * din / W));
                    double pos = a + din;
                    if (pos < 0.0 || pos >= (double) (k + 1) - 1.0 || pos < (double) (k + 1) - BUF + 2.0) continue;
                    long i0 = (long) pos;
                    float fr = (float) (pos - i0);
                    float val = in[(int) (i0 & MASK)] * (1f - fr) + in[(int) ((i0 + 1) & MASK)] * fr;
                    out[(int) (u & MASK)] += g * w * val;
                }
                double st = v ? (double) T / ratio : (double) T;
                if (v && jitter > 0f) st *= 1.0 + jitter * rnd();
                synNext = s + st;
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

    /** Огибающая голоса (LPC): возбуждаем её шумом вместо связок — получается шёпот. */
    private static final class Lpc {
        static final int ORDER = 28, WIN = 1024;
        final float[] hist = new float[WIN], w = new float[WIN];
        final float[] kCur = new float[ORDER + 1], kTgt = new float[ORDER + 1], bp = new float[ORDER + 1];
        final double[] r = new double[ORDER + 1], a = new double[ORDER + 1], tmp = new double[ORDER + 1];
        int pos, since;
        float gCur, gTgt, emphIn, emphOut;

        void reset() {
            for (float[] x : new float[][]{hist, kCur, kTgt, bp}) java.util.Arrays.fill(x, 0f);
            pos = 0; since = 0; gCur = 0; gTgt = 0; emphIn = 0; emphOut = 0;
        }

        void analyze(double sr, int order) {
            int N = Math.max(64, Math.min(WIN, (int) (sr * 0.02)));
            float wsum = 0;
            for (int i = 0; i < N; i++) {
                float h = 0.5f - 0.5f * (float) Math.cos(TWO_PI * (i + 0.5f) / N);
                w[i] = h * hist[(pos + WIN - N + i) % WIN];
                wsum += h * h;
            }
            for (int k = 0; k <= order; k++) {
                double acc = 0;
                for (int i = k; i < N; i++) acc += (double) w[i] * w[i - k];
                double lag = 2.0 * Math.PI * 60.0 * k / sr;
                r[k] = acc * Math.exp(-0.5 * lag * lag);
            }
            if (r[0] < 1e-9 * N) {
                java.util.Arrays.fill(kTgt, 0f);
                gTgt = 0;
                return;
            }
            r[0] *= 1.0001;
            java.util.Arrays.fill(a, 0);
            double E = r[0];
            for (int i = 1; i <= order; i++) {
                double acc = r[i];
                for (int j = 1; j < i; j++) acc += a[j] * r[i - j];
                double k = Math.max(-0.995, Math.min(0.995, -acc / E));
                for (int j = 1; j < i; j++) tmp[j] = a[j] + k * a[i - j];
                System.arraycopy(tmp, 1, a, 1, i - 1);
                a[i] = k;
                E *= 1.0 - k * k;
                kTgt[i] = (float) k;
            }
            gTgt = (float) Math.sqrt(E / Math.max(wsum, 1e-6f));
        }
    }

    private static int xorshift(int x) {
        x ^= x << 13;
        x ^= x >>> 17;
        x ^= x << 5;
        return x;
    }

    private static volatile float femSemitones = 0f, femTimbre = 1f;

    /** Подстройка женских голосов: тон в полутонах (-8..8) и тембр (0.85..1.25). */
    public static void setFemaleTuning(float semitones, float timbre) {
        femSemitones = Math.max(-8f, Math.min(8f, semitones));
        femTimbre = Math.max(0.85f, Math.min(1.25f, timbre));
    }

    /** Реверберация Шрёдера — Мурера (8 гребёнок + 4 фазовых звена): плотный хвост вместо отдельных повторов. */
    private static final class Reverb {
        private static final int[] C = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617}, A = {556, 441, 341, 225};
        private float[][] c, a;
        private final int[] ci = new int[8], ai = new int[4];
        private final float[] lp = new float[8];
        private float[] pre;
        private int pi;
        private float feedback, damp;

        void configure(double sr, double preMs, float feedback, float damp) {
            double k = sr / 44100.0;
            c = new float[8][];
            a = new float[4][];
            for (int i = 0; i < 8; i++) c[i] = new float[Math.max(1, (int) (C[i] * k))];
            for (int i = 0; i < 4; i++) a[i] = new float[Math.max(1, (int) (A[i] * k))];
            pre = new float[Math.max(1, (int) (sr * preMs / 1000))];
            java.util.Arrays.fill(ci, 0);
            java.util.Arrays.fill(ai, 0);
            java.util.Arrays.fill(lp, 0f);
            pi = 0;
            this.feedback = feedback;
            this.damp = damp;
        }

        float step(float x) {
            float in = pre[pi] * 0.06f, y = 0;
            pre[pi] = x;
            if (++pi == pre.length) pi = 0;
            for (int i = 0; i < 8; i++) {
                float[] b = c[i];
                float o = b[ci[i]];
                y += o;
                lp[i] = o * (1 - damp) + lp[i] * damp + 1e-18f;
                b[ci[i]] = in + lp[i] * feedback;
                if (++ci[i] == b.length) ci[i] = 0;
            }
            for (int i = 0; i < 4; i++) {
                float[] b = a[i];
                float o = b[ai[i]], v = y + 0.5f * o;
                b[ai[i]] = v;
                y = o - 0.5f * v;
                if (++ai[i] == b.length) ai[i] = 0;
            }
            return y;
        }
    }

    private final Reverb reverb = new Reverb();
    private final Psola psola2 = new Psola();       // второй слой голоса у «Демона»
    private float lvIn, lvOut, lvGain = 1f;

    /** Громкость эффекта подтягивается к громкости говорящего: ни шёпота, ни крика после переключения. */
    private void level(float[] s, int n, float inPow) {
        float o = 0;
        for (int i = 0; i < n; i++) o += s[i] * s[i];
        o /= n;
        if (inPow > 1e-5f) {
            float k = Math.min(1f, n / (float) (sampleRate * 0.4));
            lvIn += k * (inPow - lvIn);
            lvOut += k * (o - lvOut);
        }
        float want = lvOut > 1e-7f ? (float) Math.sqrt(lvIn / lvOut) : 1f, from = lvGain;
        want = Math.max(0.5f, Math.min(2.5f, want));
        lvGain += Math.min(1f, n / (float) (sampleRate * 0.15)) * (want - lvGain);
        for (int i = 0; i < n; i++) s[i] = clamp(softClip(s[i] * (from + (lvGain - from) * i / n), 0.85f));
    }

    private final Lpc lpc = new Lpc();
    private float ratioCur, env, nzPrev, nzLp, tremDepth, nzBp1, nzBp2, compEnv, duck = 1f;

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
        ratioCur = 0; env = 0; nzPrev = 0; nzLp = 0; tremDepth = 0; nzBp1 = 0; nzBp2 = 0; compEnv = 0;
        lpc.reset();
        psola.reset(sampleRate);
        psola2.reset(sampleRate);
        lvIn = 0; lvOut = 0; lvGain = 1f;
    }

    /** true — после саундпада голос ещё возвращается к полной громкости. */
    public boolean settling() { return duck < 0.999f; }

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
                eq1.lowShelf(sr, 200.0, 5.0);
                eq2.lowPass(sr, 5200.0, 0.707);
                reverb.configure(sr, 18, 0.80f, 0.35f);
                break;
            case PRESET_RADIO:
                eq1.highPass(sr, 420.0, 0.9);
                eq2.lowPass(sr, 3000.0, 1.1);
                eq3.lowPass(sr, 3200.0, 0.6);
                break;
            case PRESET_ROBOT:
                eq1.highPass(sr, 90.0, 0.707);
                eq2.peak(sr, 2600.0, 4.0, 0.9);
                break;
            case PRESET_CAVE:
                eq1.highPass(sr, 90.0, 0.707);
                reverb.configure(sr, 70, 0.90f, 0.40f);
                break;
            case PRESET_FEMALE:
                eq1.highPass(sr, 100.0, 0.707);
                eq2.peak(sr, 230.0, 4.0, 0.9);
                eq3.highShelf(sr, 3000.0, -3.0);
                break;
            case PRESET_GIRL:
                eq1.highPass(sr, 120.0, 0.707);
                eq2.peak(sr, 265.0, 3.5, 0.9);
                eq3.highShelf(sr, 3400.0, -2.0);
                break;
            case PRESET_LADY:
                eq1.highPass(sr, 90.0, 0.707);
                eq2.peak(sr, 200.0, 3.0, 0.9);
                eq3.highShelf(sr, 3000.0, -3.5);
                break;
            case PRESET_TEEN:
                eq1.highPass(sr, 110.0, 0.707);
                eq2.lowShelf(sr, 220.0, -2.0);
                eq3.highShelf(sr, 4500.0, -1.0);
                break;
            case PRESET_MAN:
                eq1.highPass(sr, 70.0, 0.707);
                eq2.lowShelf(sr, 160.0, 2.5);
                eq3.highShelf(sr, 5000.0, -1.5);
                break;
            case PRESET_ANNOUNCER:
                eq1.highPass(sr, 60.0, 0.707);
                eq2.lowShelf(sr, 140.0, 6.0);
                eq3.peak(sr, 3200.0, 2.5, 1.0);
                break;
            case PRESET_WHISPER:
                eq1.highPass(sr, 350.0, 0.707);
                eq2.highShelf(sr, 6500.0, -2.0);
                break;
            case PRESET_OLD:
                eq1.highPass(sr, 130.0, 0.707);
                eq2.lowShelf(sr, 300.0, -3.0);
                eq3.lowPass(sr, 4600.0, 0.707);
                break;
            case PRESET_MALE_DEEP:
                eq1.lowShelf(sr, 160.0, 4.0);
                eq2.lowPass(sr, 6500.0, 0.707);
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
                eq2.lowPass(sr, 3300.0, 1.2);
                eq3.lowPass(sr, 3400.0, 0.55);
                break;
            case PRESET_UNDERWATER:
                eq1.lowPass(sr, 650.0, 1.1);
                eq2.lowPass(sr, 900.0, 0.707);
                break;
            case PRESET_HALL:
                eq1.highPass(sr, 120.0, 0.707);
                reverb.configure(sr, 25, 0.85f, 0.25f);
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
        rngState = xorshift(rngState);
        return ((rngState & 0xFFFF) / 32768f) - 1f;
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

    /** Во сколько раз сдвинуть тон, чтобы обычный тон говорящего попал в targetHz. */
    private float psolaRatio(float targetHz, float fallback, float lo, float hi) {
        float want = psola.f0Avg > 0f ? targetHz / psola.f0Avg : fallback;
        want = Math.max(lo, Math.min(hi, want));
        if (ratioCur <= 0f) ratioCur = want;
        else ratioCur += 0.08f * (want - ratioCur);
        return ratioCur;
    }

    /** Дыхание в полосе ~2,5–7 кГц: белый шум звучал бы шипением. */
    private float breath(float aHi, float aLo) {
        nzBp1 += aHi * (noise() - nzBp1);
        nzBp2 += aLo * (nzBp1 - nzBp2);
        return 2.2f * (nzBp1 - nzBp2);
    }

    private float onePole(double fc) {
        return (float) Math.min(1.0, 1.0 - Math.exp(-2.0 * Math.PI * fc / sampleRate));
    }

    private static float softClip(float y, float knee) {
        float m = Math.abs(y);
        if (m <= knee) return y;
        float c = knee + (1f - knee) * tanh((m - knee) / (1f - knee));
        return y < 0f ? -c : c;
    }

    /** Отклонение текущего тона от обычного (интонация), 0 — неизвестно. */
    private float intonation() {
        if (psola.voiced <= 0.5f || psola.f0Avg <= 0f || psola.period <= 0f) return 0f;
        float inst = (float) (sampleRate / psola.period) / psola.f0Avg;
        return inst > 0.6f && inst < 1.6f ? inst : 0f;
    }

    /** Живой другой человек, а не эффект: тон к цели, форманты меньше тона, своя интонация, немного дыхания. */
    private void natural(float[] s, int n, float target, float lo, float hi, float fExp, float fMul, float fLo, float fHi,
                         float inton, float breath, boolean compress, float drive) {
        float ratio = psolaRatio(target, 1f, lo, hi);
        float formant = Math.max(fLo, Math.min(fHi, (float) Math.pow(ratio, fExp) * fMul));
        float inst = intonation();
        if (inton != 0f && inst > 0f) {
            ratio = Math.max(lo * 0.9f, Math.min(hi * 1.1f, ratio * (float) Math.pow(inst, inton)));
        }
        float aHi = onePole(7000.0), aLo = onePole(2500.0);
        for (int i = 0; i < n; i++) {
            float y = eq3.step(eq2.step(eq1.step(psola.step(sampleRate, s[i], ratio, formant))));
            float a = Math.abs(y);
            env += (a > env ? 0.02f : 0.0015f) * (a - env);
            if (breath > 0f) y += breath * env * breath(aHi, aLo);
            if (compress) {
                float c = Math.abs(y);
                compEnv += (c > compEnv ? 0.01f : 0.0004f) * (c - compEnv);
                if (compEnv > 0.10f) y *= (float) Math.pow(0.10f / compEnv, 0.6f);
            }
            s[i] = clamp(softClip(y * drive, 0.8f));
        }
    }

    private void whisper(float[] s, int n) {
        Lpc l = lpc;
        int order = Math.min(Lpc.ORDER, 4 + (int) (sampleRate / 2000.0));
        int hop = (int) (sampleRate * 0.005);
        final float emph = 0.92f;
        for (int i = 0; i < n; i++) {
            float x = s[i];
            l.hist[l.pos] = x - emph * l.emphIn;
            l.emphIn = x;
            l.pos = (l.pos + 1) % Lpc.WIN;
            if (++l.since >= hop) {
                l.since = 0;
                l.analyze(sampleRate, order);
            }
            l.gCur += 0.01f * (l.gTgt - l.gCur);
            float f = 1.73f * noise() * l.gCur;
            for (int k = order; k >= 1; k--) {
                l.kCur[k] += 0.02f * (l.kTgt[k] - l.kCur[k]);
                float kk = l.kCur[k];
                f -= kk * l.bp[k - 1];
                l.bp[k] = kk * f + l.bp[k - 1];
            }
            if (Float.isNaN(f) || Float.isInfinite(f)) {
                java.util.Arrays.fill(l.bp, 0f);
                f = 0f;
            }
            l.bp[0] = f;
            l.emphOut = clamp(f + emph * l.emphOut);
            s[i] = clamp(softClip(eq2.step(eq1.step(l.emphOut)) * 1.1f, 0.8f));
        }
    }

    public void processMono(float[] s, int n) {
        if (s == null || n <= 0 || activePreset == PRESET_OFF) return;
        final float sr = (float) sampleRate;
        float inPow = 0;
        for (int i = 0; i < n; i++) inPow += s[i] * s[i];
        inPow /= n;
        switch (activePreset) {
            case PRESET_GIANT: {
                float giant = psolaRatio(75f, 0.62f, 0.45f, 0.75f);
                int dTap = (int) (sr * 0.085f);
                for (int i = 0; i < n; i++) {
                    float eq = eq2.step(eq1.step(psola.step(sampleRate, s[i], giant, 0.75f)));
                    lpState = 0.65f * lpState + 0.35f * delayRead(dTap);
                    delayWrite(eq + 0.28f * lpState);
                    s[i] = clamp(tanh(eq * 1.25f + lpState * 0.24f));
                }
                break;
            }
            case PRESET_DEMON: {
                // два голоса сразу: низкий и ещё более низкий рык под ним, плюс немного зала
                float demon = psolaRatio(88f, 0.70f, 0.5f, 0.85f), inc = TWO_PI * 27f / sr;
                for (int i = 0; i < n; i++) {
                    float hi = psola.step(sampleRate, s[i], demon, 0.82f);
                    float lo = psola2.step(sampleRate, s[i], demon * 0.5f, 0.70f);
                    float mod = 0.85f + 0.15f * (float) Math.sin(oscPhase);
                    oscPhase = advance(oscPhase, inc);
                    float y = tanh(eq2.step(eq1.step(hi + 0.28f * lo * mod)) * 1.5f);
                    s[i] = clamp(0.95f * y + 0.07f * reverb.step(y));
                }
                break;
            }
            case PRESET_CHIPMUNK:
                for (int i = 0; i < n; i++) s[i] = clamp(softClip(psola.step(sampleRate, s[i], 1.75f, 1.50f) * 1.15f, 0.8f));
                break;
            case PRESET_ROBOT: {
                // голос на одной ноте (интонация убрана совсем) и металлический резонанс; слова остаются понятными
                int combD = (int) (sr / 208f);
                for (int i = 0; i < n; i++) {
                    float mono = psola.voiced > 0.5f ? Math.max(0.4f, Math.min(1.8f, 104f * psola.period / sr)) : 1f;
                    float v = psola.step(sampleRate, s[i], mono, 1f);
                    float y = v + 0.45f * delayRead(combD);
                    delayWrite(clamp(y));
                    s[i] = clamp(tanh(eq2.step(eq1.step(y)) * 1.3f));
                }
                break;
            }
            case PRESET_RADIO: {
                float hiss = onePole(4000.0);
                for (int i = 0; i < n; i++) {
                    float x = eq3.step(eq2.step(eq1.step(s[i])));
                    float a = Math.abs(x);
                    env += (a > env ? 0.02f : 0.0004f) * (a - env);
                    float g = 0.22f / Math.max(env, 0.03f);         // рация выравнивает тихое и громкое
                    nzLp += hiss * (noise() - nzLp);
                    s[i] = clamp(tanh(x * g * 1.8f) * 0.7f + nzLp * (env > 0.004f ? 0.02f : 0.006f));
                }
                break;
            }
            case PRESET_CAVE: {
                int d1 = (int) (sr * 0.21f);
                for (int i = 0; i < n; i++) {
                    float x = eq1.step(s[i]);
                    lpState = 0.55f * lpState + 0.45f * delayRead(d1);
                    delayWrite(clamp(x + 0.38f * lpState));
                    s[i] = clamp(softClip(x * 0.75f + lpState * 0.28f + 0.42f * reverb.step(x + 0.5f * lpState), 0.8f));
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
            case PRESET_GIRL: {
                boolean girl = activePreset == PRESET_GIRL;
                float tune = (float) Math.pow(2.0, femSemitones / 12.0);
                float ratio = psolaRatio((girl ? 245f : 205f) * tune, 1.65f, 1.15f, girl ? 2.5f : 2.2f);
                float inst = intonation();
                if (inst > 0f) {
                    ratio = Math.max(1.1f, Math.min(2.7f, ratio * (float) Math.pow(inst, girl ? 0.45f : 0.35f)));
                }
                float formant = (girl ? 1.24f : 1.17f) * femTimbre;
                float br = girl ? 0.03f : 0.025f;
                float aHi = onePole(7000.0), aLo = onePole(2500.0);
                for (int i = 0; i < n; i++) {
                    float y = eq3.step(eq2.step(eq1.step(psola.step(sampleRate, s[i], ratio, formant))));
                    float a = Math.abs(y);
                    env += (a > env ? 0.02f : 0.0015f) * (a - env);
                    s[i] = clamp(softClip(y * 1.15f + br * env * breath(aHi, aLo), 0.8f));
                }
                break;
            }
            case PRESET_OLD: {
                psola.jitter = 0.03f;
                psola.shimmer = 0.22f;
                float base = psolaRatio(112f, 1f, 0.78f, 1.12f);
                float w = TWO_PI * 5.4f / sr;
                for (int i = 0; i < n; i++) {
                    if ((i & 63) == 0) tremDepth += 0.05f * (0.5f + 0.5f * noise() - tremDepth);
                    oscPhase = advance(oscPhase, w);
                    float tr = (float) Math.sin(oscPhase);
                    float d = 0.5f + tremDepth;
                    float y = eq3.step(eq2.step(eq1.step(
                            psola.step(sampleRate, s[i], base * (1f + 0.028f * d * tr), 0.93f))));
                    y *= 1f + 0.14f * d * tr;
                    float a = Math.abs(y);
                    env += (a > env ? 0.02f : 0.0015f) * (a - env);
                    nzLp += 0.45f * (noise() - nzLp);
                    float band = nzLp - nzPrev;
                    nzPrev = nzLp;
                    s[i] = clamp(tanh((y * 1.2f + 0.16f * env * band) * 1.25f) * 0.9f);
                }
                break;
            }
            case PRESET_LADY:
                natural(s, n, 185f * (float) Math.pow(2.0, femSemitones / 12.0), 0.85f, 2.0f, 0.33f, femTimbre,
                        1.11f * femTimbre, 1.18f * femTimbre, 0.30f, 0.028f, false, 1.12f);
                break;
            case PRESET_TEEN:
                natural(s, n, 160f, 0.75f, 1.7f, 0.30f, 1.03f, 0.95f, 1.12f, 0.15f, 0.012f, false, 1.1f);
                break;
            case PRESET_MAN:
                natural(s, n, 112f, 0.5f, 1.1f, 0.30f, 0.97f, 0.84f, 1.0f, -0.10f, 0f, false, 1.1f);
                break;
            case PRESET_ANNOUNCER:
                natural(s, n, 95f, 0.45f, 1.0f, 0.30f, 0.96f, 0.80f, 0.97f, 0.10f, 0f, true, 1.8f);
                break;
            case PRESET_WHISPER:
                whisper(s, n);
                break;
            case PRESET_MALE_DEEP: {
                float ratio = psolaRatio(88f, 0.78f, 0.55f, 0.95f);
                for (int i = 0; i < n; i++) {
                    float y = eq2.step(eq1.step(psola.step(sampleRate, s[i], ratio, 0.90f)));
                    s[i] = clamp(tanh(y * 1.2f));
                }
                break;
            }
            case PRESET_KID:
                float kid = psolaRatio(290f, 1.7f, 1.2f, 2.6f);
                for (int i = 0; i < n; i++) {
                    float y = eq2.step(eq1.step(psola.step(sampleRate, s[i], kid, 1.30f)));
                    s[i] = clamp(y * 1.15f);
                }
                break;
            case PRESET_ALIEN: {
                float vibInc = TWO_PI * 6.5f / sr, ringInc = TWO_PI * 55f / sr;
                for (int i = 0; i < n; i++) {
                    float ratio = 1.15f + 0.06f * (float) Math.sin(oscPhase);
                    oscPhase = advance(oscPhase, vibInc);
                    float p = psola.step(sampleRate, s[i], ratio, 1.18f);
                    float ring = p * (float) Math.sin(oscPhase2);
                    oscPhase2 = advance(oscPhase2, ringInc);
                    s[i] = clamp(eq1.step(0.65f * p + 0.45f * ring) * 1.2f);
                }
                break;
            }
            case PRESET_TELEPHONE:
                for (int i = 0; i < n; i++) {
                    float y = eq3.step(eq2.step(eq1.step(s[i])));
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
            case PRESET_HALL:
                for (int i = 0; i < n; i++) {
                    float x = eq1.step(s[i]);
                    s[i] = clamp(softClip(x * 0.8f + 0.38f * reverb.step(x), 0.8f));
                }
                break;
            case PRESET_VILLAIN:
                float villain = psolaRatio(78f, 0.68f, 0.5f, 0.9f);
                for (int i = 0; i < n; i++) {
                    float y = eq2.step(eq1.step(psola.step(sampleRate, s[i], villain, 0.84f)));
                    s[i] = clamp(tanh(y * 1.9f) * 0.9f);
                }
                break;
            default:
                break;
        }
        for (int i = 0; i < n; i++) if (Float.isNaN(s[i]) || Float.isInfinite(s[i])) s[i] = 0f;
        if (activePreset != PRESET_BASS_BOOST && activePreset != PRESET_WHISPER) level(s, n, inPow);
    }

    /**
     * Interleaved float-буфер на месте: берёт канал 0 как моно, применяет эффект (если applyFx),
     * подмешивает/заменяет саундпадом (голос приглушается под звуком, мягкий лимитер)
     * и пишет результат во все каналы (порт dcr_fx_process_buffers_inplace).
     */
    /** Если задан — сюда кладётся голос без саундпада (для записи, где звуки выключены). */
    public float[] voiceOnly;

    public void processInterleaved(float[] buf, int frames, int channels, boolean applyFx,
                                   float[] soundpad, int soundpadFrames,
                                   boolean soundpadReplace, float soundpadGain) {
        if (buf == null || frames <= 0 || channels <= 0 || buf.length < frames * channels) return;
        boolean hasFx = applyFx && activePreset != PRESET_OFF;
        boolean hasSp = soundpad != null && soundpadFrames > 0;
        if (!hasFx && !hasSp && duck >= 0.999f) return;

        if (mono.length < frames) mono = new float[frames];
        float[] m = mono;
        for (int i = 0; i < frames; i++) m[i] = buf[i * channels];

        if (hasFx) processMono(m, frames);
        if (voiceOnly != null && voiceOnly.length >= frames) System.arraycopy(m, 0, voiceOnly, 0, frames);

        if (hasSp || duck < 0.999f) {
            // голос приглушается под звуком плавно (~15 мс): резкий скачок громкости щёлкает
            float k = onePole(12.0);
            for (int i = 0; i < frames; i++) {
                boolean on = hasSp && i < soundpadFrames;
                duck += k * ((on ? (soundpadReplace ? 0f : 0.55f) : 1f) - duck);
                m[i] = clamp(softClip(m[i] * duck + (on ? soundpad[i] * soundpadGain : 0f), 0.85f));
            }
            if (!hasSp && duck > 0.995f) duck = 1f;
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
            case PRESET_GIRL:       return "Девушка";
            case PRESET_OLD:        return "Дед";
            case PRESET_LADY:       return "Женщина";
            case PRESET_TEEN:       return "Подросток";
            case PRESET_MAN:        return "Мужчина";
            case PRESET_ANNOUNCER:  return "Диктор";
            case PRESET_WHISPER:    return "Шёпот";
            default:                return "Обычный";
        }
    }
}

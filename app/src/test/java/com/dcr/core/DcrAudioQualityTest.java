package com.dcr.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

/** Качество звука: треск в записи, ресемплер, саундпад, голоса войсмода. */
public class DcrAudioQualityTest {
    /** Самый громкий «посторонний» призвук после вычитания тона f (амплитуда, 0..1). */
    private static double residual(double[] x, int from, int to, double f) {
        double max = 0;
        // локальная проверка: гармоника удовлетворяет x[n+1] = 2cos(w)x[n] - x[n-1]; щелчок — нет
        double c = 2 * Math.cos(2 * Math.PI * f / 48000);
        for (int i = from + 1; i < to - 1; i++) max = Math.max(max, Math.abs(x[i + 1] - c * x[i] + x[i - 1]));
        return max;
    }

    private static short[] tone(int frames, long at, double f) {
        short[] s = new short[frames * 2];
        for (int i = 0; i < frames; i++) s[i * 2] = s[i * 2 + 1] = (short) Math.round(12000 * Math.sin(2 * Math.PI * f * (at + i) / 48000));
        return s;
    }

    /** Подача рывками: 10-мс порции приходят пачками по 1–4 с опозданием до 40 мс, часы спешат на 0,1 %. */
    private interface Reader { void pull(short[] out, int frames, long behind); }

    private static double[] simulate(DcrRingBuffer ring, Reader reader, double seconds) {
        Random rnd = new Random(7);
        long fed = 0, read = 0;
        double nextFeed = 0;
        int total = (int) (seconds * 48000);
        double[] out = new double[total + 4096];
        short[] buf = new short[960 * 2];
        for (int ms = 0; read < total; ms += 10) {
            while (nextFeed <= ms) {
                int packs = 1 + rnd.nextInt(4);
                for (int k = 0; k < packs; k++) {
                    ring.write(tone(480, fed, 440), 0, 960);
                    fed += 480;
                }
                nextFeed = fed / 48.048 + rnd.nextInt(10);
            }
            if (ms % 700 == 690) ms += 60;                      // рекордер тоже иногда задерживается
            long target = ms * 48L;
            while (target - read >= 960) {
                reader.pull(buf, 960, target - read - 960);
                for (int i = 0; i < 960 && read + i < out.length; i++) out[(int) read + i] = buf[i * 2] / 32768.0;
                read += 960;
            }
        }
        return out;
    }

    @Test
    public void unevenDeliveryDoesNotCrackle() {
        DcrRingBuffer ring = new DcrRingBuffer();
        DcrMixSource src = new DcrMixSource(ring, 4800);
        double[] x = simulate(ring, src::pull, 30);
        double now = residual(x, 48000, 29 * 48000, 440);
        assertEquals("обрывы", 0, src.underruns());

        DcrRingBuffer r2 = new DcrRingBuffer();                  // как было: «сколько есть, столько и взяли»
        double[] y = simulate(r2, (b, n, behind) -> {
            java.util.Arrays.fill(b, (short) 0);
            r2.read(b, 0, n * 2);
        }, 30);
        double old = residual(y, 48000, 29 * 48000, 440);
        System.out.printf("щелчки: было %.4f, стало %.5f%n", old, now);
        assertTrue("стало " + now, now < 0.002);
        assertTrue("контроль ловит треск: " + old, old > 0.05);
    }

    @Test
    public void mixSourceEndsAndRestartsSoftly() {
        DcrRingBuffer ring = new DcrRingBuffer();
        DcrMixSource src = new DcrMixSource(ring, 4800);
        double[] x = new double[48000 * 2];
        short[] b = new short[1920];
        long fed = 0;
        int n = 0;
        for (int t = 0; t < 100; t++) {
            boolean on = t < 40 || t > 60;                       // собеседник замолчал и вернулся
            if (on) { ring.write(tone(960, fed, 440), 0, 1920); fed += 960; }
            src.pull(b, 960, 0);
            for (int i = 0; i < 960; i++) x[n++] = b[i * 2] / 32768.0;
        }
        double worst = 0;
        for (int i = 1; i < n; i++) worst = Math.max(worst, Math.abs(x[i] - x[i - 1]));
        assertTrue("скачок " + worst, worst < 0.03);             // сам тон даёт 0,021
        assertEquals(1, src.underruns());
    }

    @Test
    public void resamplerIsCleanAcrossBlocks() {
        for (int rate : new int[]{16000, 24000, 44100}) {
            DcrResampler r = new DcrResampler(rate, 48000, 1);
            float[] in = new float[rate / 100], out = new float[r.maxOutput(in.length)];
            double[] x = new double[48000 * 2];
            int n = 0;
            long at = 0;
            for (int k = 0; k < 150; k++) {
                for (int i = 0; i < in.length; i++) in[i] = (float) (0.4 * Math.sin(2 * Math.PI * 1000 * at++ / rate));
                int got = r.process(in, in.length, out);
                for (int i = 0; i < got; i++) x[n++] = out[i];
            }
            assertTrue(rate + ": кадров " + n, Math.abs(n - 72000) < 100);
            double res = residual(x, 2000, n - 2000, 1000);
            assertTrue(rate + ": призвук " + res, res < 0.0005);
        }
        // 15 кГц при переводе в 16 кГц не должны превращаться в «песок» на 1 кГц
        float[] hi = new float[48000];
        for (int i = 0; i < hi.length; i++) hi[i] = (float) Math.sin(2 * Math.PI * 15000 * i / 48000.0);
        float[] lo = DcrResampler.convert(hi, hi.length, 48000, 16000);
        assertEquals(16000, lo.length);
        for (int i = 200; i < 15800; i++) assertTrue(Math.abs(lo[i]) < 0.01);
    }

    @Test
    public void loudnessAndLimiter() {
        float[] quiet = new float[48000];
        for (int i = 0; i < quiet.length; i++) quiet[i] = (float) (0.02 * Math.sin(i * 0.06) * (i % 12000 < 300 ? 8 : 1));
        float g = DcrPcm.loudnessGain(quiet, 48000, 0.22f, 32f);
        assertTrue("усиление " + g, g > 5 && g <= 32);
        for (int i = 0; i < quiet.length; i++) quiet[i] *= g;
        DcrPcm.limit(quiet, 48000, 0.95f);
        for (float v : quiet) assertTrue(Math.abs(v) <= 0.9501f);
        assertEquals(1f, DcrPcm.loudnessGain(new float[4800], 48000, 0.22f, 32f), 0f);
    }

    /* ---------------- голоса ---------------- */

    /** Синтетическая речь: 120 Гц с интонацией, форманты «а», слоги с паузами, немного шума. */
    private static float[] speech(double f0, int sec) { return speech(f0, sec, 0); }

    /** accent — во сколько раз (сверх 1) подскакивает тон на ударных слогах, пятая часть времени. */
    private static float[] speech(double f0, int sec, double accent) {
        int n = 48000 * sec;
        float[] x = new float[n];
        Random rnd = new Random(3);
        double ph = 0;
        double[][] st = new double[3][2];
        double[] fr = {750, 1250, 2600}, bw = {90, 110, 160}, amp = {1, 0.6, 0.35};
        for (int i = 0; i < n; i++) {
            double t = i / 48000.0, f = f0 * (1 + 0.08 * Math.sin(2 * Math.PI * 0.7 * t));
            if (t % 1.5 < 0.3) f *= 1 + accent;
            ph += f / 48000;
            double e = 0;
            if (ph >= 1) { ph -= 1; e = 1; }
            double syl = Math.min(1, Math.max(0, Math.sin(2 * Math.PI * 1.5 * t) * 3 + 1.5));
            e = e * syl + 0.0005 * rnd.nextGaussian();
            double y = 0;
            for (int k = 0; k < 3; k++) {
                double r = Math.exp(-Math.PI * bw[k] / 48000), c = 2 * r * Math.cos(2 * Math.PI * fr[k] / 48000);
                double v = amp[k] * e + c * st[k][0] - r * r * st[k][1];
                st[k][1] = st[k][0];
                st[k][0] = v;
                y += v;
            }
            x[i] = (float) (y * 0.12);
        }
        return x;
    }

    /** {тон Гц, гармоничность 0..1} по самому громкому участку. */
    private static double[] pitch(float[] x) {
        int win = 4800, best = 0;
        double be = -1;
        for (int s = x.length / 2; s + win * 2 < x.length; s += 1200) {
            double e = 0;
            for (int i = 0; i < win; i++) e += x[s + i] * x[s + i];
            if (e > be) { be = e; best = s; }
        }
        double bc = 0;
        int bl = 1;
        double[] cs = new double[1000];
        for (int lag = 90; lag < 1000; lag++) {
            double a = 0, b = 1e-12, c = 1e-12;
            for (int i = 0; i < win; i++) {
                a += x[best + i] * x[best + i + lag];
                b += x[best + i] * x[best + i];
                c += x[best + i + lag] * x[best + i + lag];
            }
            cs[lag] = a / Math.sqrt(b * c);
            bc = Math.max(bc, cs[lag]);
        }
        for (int lag = 91; lag < 999; lag++) if (cs[lag] > bc * 0.93 && cs[lag] >= cs[lag - 1] && cs[lag] >= cs[lag + 1]) { bl = lag; break; }
        return new double[]{48000.0 / bl, bc};
    }

    /** Высокие ударные слоги не должны сдвигать «обычный тон»: иначе «Женский» на мужском голосе недотягивает. */
    @Test
    public void habitualPitchIgnoresAccents() {
        for (double f0 : new double[]{95, 115, 190}) {
            DcrVoiceFx.Psola p = new DcrVoiceFx.Psola();
            p.reset(48000);
            for (float v : speech(f0, 6, 0.7)) p.step(48000, v, 1.5f, 1.1f);
            System.out.printf("обычный тон %.0f -> %.0f%n", f0, p.f0Avg);
            assertEquals(f0, p.f0Avg, f0 * 0.08);
        }
    }

    @Test
    public void naturalVoicesHitTheirPitchAndStayClean() {
        int[][] want = {
                {DcrVoiceFx.PRESET_FEMALE, 175, 240}, {DcrVoiceFx.PRESET_GIRL, 205, 290}, {DcrVoiceFx.PRESET_LADY, 155, 215},
                {DcrVoiceFx.PRESET_TEEN, 135, 185}, {DcrVoiceFx.PRESET_MAN, 95, 130}, {DcrVoiceFx.PRESET_MALE_DEEP, 75, 105},
                {DcrVoiceFx.PRESET_ANNOUNCER, 80, 112}, {DcrVoiceFx.PRESET_KID, 230, 330}, {DcrVoiceFx.PRESET_VILLAIN, 65, 95},
                {DcrVoiceFx.PRESET_GIANT, 65, 85}, {DcrVoiceFx.PRESET_CHIPMUNK, 185, 240}, {DcrVoiceFx.PRESET_DEMON, 70, 100}};
        StringBuilder bad = new StringBuilder();
        for (int[] w : want) {
            for (double f0 : new double[]{120, 130}) {
                float[] x = speech(f0, 5);
                DcrVoiceFx fx = new DcrVoiceFx();
                fx.configure(w[0], 48000);
                float[] b = new float[480];
                for (int at = 0; at + 480 <= x.length; at += 480) {
                    System.arraycopy(x, at, b, 0, 480);
                    fx.processMono(b, 480);
                    System.arraycopy(b, 0, x, at, 480);
                }
                double[] p = pitch(x);
                double rms = 0;
                for (float v : x) rms += v * v;
                rms = Math.sqrt(rms / x.length);
                System.out.printf("%-12s вход %.0f Гц -> %.0f Гц, чистота %.2f, громкость %.3f%n",
                        DcrVoiceFx.presetNameRu(w[0]), f0, p[0], p[1], rms);
                if (p[0] < w[1] || p[0] > w[2] || p[1] < 0.75 || rms < 0.02) {
                    bad.append(DcrVoiceFx.presetNameRu(w[0])).append(' ').append(p[0]).append(' ').append(p[1]).append("; ");
                }
            }
        }
        assertEquals("", bad.toString());
    }

    /** Голос с настоящими голосовыми импульсами: тон f0 плавает, гласные сменяются; tract — длина тракта (форманты). */
    private static float[] glottal(double f0, double tract, int sec) {
        double[][] vowels = {{750, 1250, 2600, 3500}, {400, 2000, 2600, 3500}, {300, 2250, 3000, 3600}, {450, 850, 2500, 3400}};
        double[] bw = {80, 100, 140, 200}, gain = {1, 0.7, 0.45, 0.3};
        double[][] st = new double[4][2];
        float[] x = new float[48000 * sec];
        Random r = new Random(5);
        double ph = 0, pg = 0, jit = 0, sum = 0;
        for (int i = 0; i < x.length; i++) {
            double t = i / 48000.0;
            ph += f0 * Math.pow(2, 0.25 * Math.sin(3.8 * t)) / 48000 * (1 + jit);
            if (ph >= 1) {
                ph -= 1;
                jit = 0.008 * r.nextGaussian();
            }
            double g = ph < 0.4 ? 0.5 * (1 - Math.cos(Math.PI * ph / 0.4)) : ph < 0.56 ? Math.cos(Math.PI / 2 * (ph - 0.4) / 0.16) : 0;
            double e = g - pg, y = 0, seg = t * 2.2, m = Math.min(1, Math.max(0, (seg % 1 - 0.6) / 0.3));
            pg = g;
            double[] a = vowels[(int) seg % 4], b = vowels[((int) seg + 1) % 4];
            for (int k = 0; k < 4; k++) {
                double q = Math.exp(-Math.PI * bw[k] * tract / 48000);
                double c = 2 * q * Math.cos(2 * Math.PI * (a[k] * (1 - m) + b[k] * m) * tract / 48000);
                double v = (1 - c + q * q) * gain[k] * e + c * st[k][0] - q * q * st[k][1];
                st[k][1] = st[k][0];
                st[k][0] = v;
                y += k % 2 == 0 ? v : -v;
            }
            x[i] = (float) y;
            sum += y * y;
        }
        float k = (float) (0.12 / Math.sqrt(sum / x.length));
        for (int i = 0; i < x.length; i++) x[i] *= k;
        return x;
    }

    /** Энергия (дБ) в 24 полосах слуха 150–5500 Гц (алгоритм Гёрцеля по сетке частот). */
    private static double[] bands(float[] x, int at) {
        final int n = 2048, per = 6;
        double[] out = new double[24];
        double lo = Math.log10(1 + 150 / 700.0), hi = Math.log10(1 + 5500 / 700.0);
        for (int j = 0; j < 24 * per; j++) {
            double f = 700 * (Math.pow(10, lo + (hi - lo) * (j + 0.5) / (24 * per)) - 1), c = 2 * Math.cos(2 * Math.PI * f / 48000), s1 = 0, s2 = 0;
            for (int i = 0; i < n; i++) {
                double s = x[at + i] * (0.5 - 0.5 * Math.cos(2 * Math.PI * i / n)) + c * s1 - s2;
                s2 = s1;
                s1 = s;
            }
            out[j / per] += s1 * s1 + s2 * s2 - c * s1 * s2;
        }
        for (int j = 0; j < 24; j++) out[j] = 10 * Math.log10(out[j] + 1e-6);
        return out;
    }

    /** Сдвинутый голос сравниваем с «настоящим» голосом нужного тона и тракта: чем меньше разница, тем живее. */
    @Test
    public void shiftedVoiceSoundsLikeARealOne() {
        double[][] cases = {{1.5, 1.13, 2.8}, {0.75, 0.90, 1.9}};
        for (double[] cs : cases) {
            float[] x = glottal(120, 1, 3), ref = glottal(120 * cs[0], cs[1], 3), y = new float[x.length];
            DcrVoiceFx.Psola p = new DcrVoiceFx.Psola();
            p.reset(48000);
            for (int i = 0; i < x.length; i++) {
                float v = p.step(48000, x[i], (float) cs[0], (float) cs[1]);
                if (i >= p.delay) y[i - p.delay] = v;
            }
            double sum = 0;
            int frames = 0;
            for (int at = 24000; at + 2048 < x.length - 4800; at += 2400, frames++) {
                double[] a = bands(y, at), b = bands(ref, at);
                double m = 0, d = 0;
                for (int j = 0; j < 24; j++) m += (a[j] - b[j]) / 24;
                for (int j = 0; j < 24; j++) d += (a[j] - b[j] - m) * (a[j] - b[j] - m) / 24;
                sum += Math.sqrt(d);
            }
            System.out.printf("тон x%.2f: отличие от настоящего голоса %.2f дБ%n", cs[0], sum / frames);
            assertTrue("x" + cs[0] + ": " + sum / frames, sum / frames < cs[2]);
        }
    }

    @Test
    public void whisperHasNoPitch() {
        float[] x = speech(120, 4);
        DcrVoiceFx fx = new DcrVoiceFx();
        fx.configure(DcrVoiceFx.PRESET_WHISPER, 48000);
        fx.processMono(x, x.length);
        double[] p = pitch(x);
        double e = 0;
        for (float v : x) e += v * v;
        assertTrue("слышен тон: " + p[1], p[1] < 0.6);
        assertTrue(Math.sqrt(e / x.length) > 0.01);
    }

    @Test
    public void menuOrderListsEveryVoiceOnce() {
        boolean[] seen = new boolean[DcrVoiceFx.PRESET_COUNT];
        for (int p : DcrVoiceFx.ORDER) {
            assertTrue(!seen[p]);
            seen[p] = true;
        }
        assertEquals(DcrVoiceFx.PRESET_COUNT, DcrVoiceFx.ORDER.length);
    }

    @Test
    public void voicesAreFastEnoughForAPhone() {
        float[] src = speech(120, 2);
        for (int p = 0; p < DcrVoiceFx.PRESET_COUNT; p++) {
            DcrVoiceFx fx = new DcrVoiceFx();
            fx.configure(p, 48000);
            float[] x = src.clone();
            long t = System.nanoTime();
            fx.processMono(x, x.length);
            double share = (System.nanoTime() - t) / 2e9;
            System.out.printf("%-12s %.1f%% ядра%n", DcrVoiceFx.presetNameRu(p), share * 100);
            assertTrue(DcrVoiceFx.presetNameRu(p) + " " + share, share < 0.25);
        }
    }
}

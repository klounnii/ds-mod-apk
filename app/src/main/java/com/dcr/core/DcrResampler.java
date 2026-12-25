package com.dcr.core;

/**
 * Потоковый пересчёт частоты дискретизации (windowed sinc): держит историю между блоками,
 * поэтому на стыках блоков нет щелчков, а при понижении частоты — «песка» от наложения спектра.
 */
public final class DcrResampler {
    private static final int PHASES = 256;

    private final int channels;
    private final int half;          // половина ширины фильтра во входных кадрах
    private final int taps;
    private final double step;       // входных кадров на один выходной
    private final float[] table;     // (PHASES + 1) * taps
    private float[] hist;            // interleaved, ещё не отработанные входные кадры
    private int histFrames;
    private double pos;              // позиция следующего выходного кадра внутри hist (в кадрах)

    public DcrResampler(double inRate, double outRate, int channels) {
        this.channels = Math.max(1, channels);
        step = inRate / outRate;
        double cut = Math.min(1.0, outRate / inRate) * 0.94;
        half = (int) Math.ceil(16 * Math.max(1.0, step));
        taps = half * 2;
        table = new float[(PHASES + 1) * taps];
        for (int p = 0; p <= PHASES; p++) {
            double frac = (double) p / PHASES, sum = 0;
            for (int t = 0; t < taps; t++) {
                double x = t - (half - 1) - frac;
                double v = Math.abs(x) < 1e-9 ? 1 : Math.sin(Math.PI * cut * x) / (Math.PI * cut * x);
                double w = Math.abs(x) >= half ? 0
                        : 0.42 + 0.5 * Math.cos(Math.PI * x / half) + 0.08 * Math.cos(2 * Math.PI * x / half);
                table[p * taps + t] = (float) (v * w);
                sum += v * w;
            }
            for (int t = 0; t < taps; t++) table[p * taps + t] /= (float) sum;
        }
        reset();
    }

    public void reset() {
        hist = new float[(taps + 4096) * channels];
        histFrames = half - 1;       // тишина «до начала», чтобы первый выходной кадр лёг на первый входной
        pos = half - 1;
    }

    public int maxOutput(int inFrames) {
        return (int) Math.ceil((inFrames + taps) / step) + 2;
    }

    /** Возвращает число записанных кадров; out — interleaved с тем же числом каналов. */
    public int process(float[] in, int frames, float[] out) {
        if ((histFrames + frames) * channels > hist.length) {
            hist = java.util.Arrays.copyOf(hist, (histFrames + frames) * 2 * channels);
        }
        System.arraycopy(in, 0, hist, histFrames * channels, frames * channels);
        histFrames += frames;
        int cap = out.length / channels, n = 0;
        while (n < cap) {
            int i = (int) pos;
            if (i + half >= histFrames) break;
            double ph = (pos - i) * PHASES;
            int p = (int) ph;
            float f = (float) (ph - p);
            int a = p * taps, b = a + taps, base = i - half + 1;
            for (int c = 0; c < channels; c++) {
                float acc = 0;
                int h = base * channels + c;
                for (int t = 0; t < taps; t++, h += channels) {
                    acc += hist[h] * (table[a + t] + f * (table[b + t] - table[a + t]));
                }
                out[n * channels + c] = acc;
            }
            n++;
            pos += step;
        }
        int drop = Math.min((int) pos - (half - 1), histFrames);
        if (drop > 0) {
            System.arraycopy(hist, drop * channels, hist, 0, (histFrames - drop) * channels);
            histFrames -= drop;
            pos -= drop;
        }
        return n;
    }

    /** Весь клип сразу (моно). */
    public static float[] convert(float[] src, int len, double inRate, double outRate) {
        if (len <= 0) return new float[0];
        if (Math.abs(inRate - outRate) < 0.5) return java.util.Arrays.copyOf(src, len);
        DcrResampler r = new DcrResampler(inRate, outRate, 1);
        int want = (int) Math.max(1, Math.round(len * outRate / inRate));
        float[] out = new float[want + 8192];
        float[] in = new float[2048];
        float[] tmp = new float[r.maxOutput(in.length)];
        int done = 0;
        for (int off = 0; off < len + r.taps && done < want; off += in.length) {
            java.util.Arrays.fill(in, 0f);
            if (off < len) System.arraycopy(src, off, in, 0, Math.min(in.length, len - off));
            int n = r.process(in, in.length, tmp);
            int take = Math.min(n, out.length - done);
            System.arraycopy(tmp, 0, out, done, take);
            done += take;
        }
        return java.util.Arrays.copyOf(out, Math.min(want, done));
    }
}

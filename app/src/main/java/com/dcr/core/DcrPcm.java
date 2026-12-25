package com.dcr.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Конвертация PCM-буферов Android (byte[] / short[] / float[] / ByteBuffer) в float и обратно,
 * пересэмплирование в 48 кГц стерео int16 и микширование (порт DCRCore.c).
 * Чистая Java, без зависимостей от Android — покрыто unit-тестами.
 */
public final class DcrPcm {
    public static final int TARGET_SAMPLE_RATE = 48000;
    public static final int TARGET_CHANNELS = 2;
    public static final int MAX_INPUT_FRAMES = 16384;

    /* Значения совпадают с android.media.AudioFormat.ENCODING_* */
    public static final int ENCODING_DEFAULT = 1;
    public static final int ENCODING_PCM_16BIT = 2;
    public static final int ENCODING_PCM_8BIT = 3;
    public static final int ENCODING_PCM_FLOAT = 4;

    private DcrPcm() {}

    public static boolean isFormatSupported(int sampleRate, int channels, int encoding) {
        if (sampleRate < 8000 || sampleRate > 192000) return false;
        if (channels < 1 || channels > 8) return false;
        return bytesPerSample(encoding) > 0;
    }

    /** 0 = кодировка не поддерживается. */
    public static int bytesPerSample(int encoding) {
        switch (encoding) {
            case ENCODING_DEFAULT:
            case ENCODING_PCM_16BIT: return 2;
            case ENCODING_PCM_8BIT:  return 1;
            case ENCODING_PCM_FLOAT: return 4;
            default:                 return 0;
        }
    }

    public static float clamp(float f) {
        if (Float.isNaN(f) || Float.isInfinite(f)) return 0f;
        if (f > 1f) return 1f;
        if (f < -1f) return -1f;
        return f;
    }

    public static short floatToI16(float f) {
        int v = Math.round(clamp(f) * 32768f);
        if (v > 32767) return 32767;
        if (v < -32768) return -32768;
        return (short) v;
    }

    public static short clampI32(int v) {
        if (v > 32767) return 32767;
        if (v < -32768) return -32768;
        return (short) v;
    }

    /* ----------------------------- чтение в float ----------------------------- */

    public static void read(short[] src, int off, int count, float[] dst) {
        for (int i = 0; i < count; i++) dst[i] = src[off + i] / 32768f;
    }

    public static void read(float[] src, int off, int count, float[] dst) {
        for (int i = 0; i < count; i++) dst[i] = clamp(src[off + i]);
    }

    public static void read(byte[] src, int byteOff, int count, int encoding, float[] dst) {
        switch (encoding) {
            case ENCODING_PCM_8BIT:
                for (int i = 0; i < count; i++) dst[i] = ((src[byteOff + i] & 0xFF) - 128) / 128f;
                break;
            case ENCODING_PCM_FLOAT:
                for (int i = 0; i < count; i++) {
                    int p = byteOff + i * 4;
                    int bits = (src[p] & 0xFF) | ((src[p + 1] & 0xFF) << 8)
                            | ((src[p + 2] & 0xFF) << 16) | ((src[p + 3] & 0xFF) << 24);
                    dst[i] = clamp(Float.intBitsToFloat(bits));
                }
                break;
            default:
                for (int i = 0; i < count; i++) {
                    int p = byteOff + i * 2;
                    dst[i] = (short) ((src[p] & 0xFF) | (src[p + 1] << 8)) / 32768f;
                }
                break;
        }
    }

    /** Абсолютное чтение из ByteBuffer (позиция буфера не меняется), little-endian. */
    public static void read(ByteBuffer src, int byteOff, int count, int encoding, float[] dst) {
        ByteBuffer b = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        switch (encoding) {
            case ENCODING_PCM_8BIT:
                for (int i = 0; i < count; i++) dst[i] = ((b.get(byteOff + i) & 0xFF) - 128) / 128f;
                break;
            case ENCODING_PCM_FLOAT:
                for (int i = 0; i < count; i++) dst[i] = clamp(b.getFloat(byteOff + i * 4));
                break;
            default:
                for (int i = 0; i < count; i++) dst[i] = b.getShort(byteOff + i * 2) / 32768f;
                break;
        }
    }

    /* ----------------------------- запись из float ----------------------------- */

    public static void write(float[] src, int count, short[] dst, int off) {
        for (int i = 0; i < count; i++) dst[off + i] = floatToI16(src[i]);
    }

    public static void write(float[] src, int count, float[] dst, int off) {
        for (int i = 0; i < count; i++) dst[off + i] = clamp(src[i]);
    }

    public static void write(float[] src, int count, byte[] dst, int byteOff, int encoding) {
        switch (encoding) {
            case ENCODING_PCM_8BIT:
                for (int i = 0; i < count; i++) {
                    int v = Math.round(clamp(src[i]) * 127f) + 128;
                    dst[byteOff + i] = (byte) Math.max(0, Math.min(255, v));
                }
                break;
            case ENCODING_PCM_FLOAT:
                for (int i = 0; i < count; i++) {
                    int bits = Float.floatToRawIntBits(clamp(src[i]));
                    int p = byteOff + i * 4;
                    dst[p] = (byte) bits;
                    dst[p + 1] = (byte) (bits >> 8);
                    dst[p + 2] = (byte) (bits >> 16);
                    dst[p + 3] = (byte) (bits >> 24);
                }
                break;
            default:
                for (int i = 0; i < count; i++) {
                    short s = floatToI16(src[i]);
                    int p = byteOff + i * 2;
                    dst[p] = (byte) s;
                    dst[p + 1] = (byte) (s >> 8);
                }
                break;
        }
    }

    /** Абсолютная запись в ByteBuffer (позиция буфера не меняется), little-endian. */
    public static void write(float[] src, int count, ByteBuffer dst, int byteOff, int encoding) {
        ByteBuffer b = dst.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        switch (encoding) {
            case ENCODING_PCM_8BIT:
                for (int i = 0; i < count; i++) {
                    int v = Math.round(clamp(src[i]) * 127f) + 128;
                    b.put(byteOff + i, (byte) Math.max(0, Math.min(255, v)));
                }
                break;
            case ENCODING_PCM_FLOAT:
                for (int i = 0; i < count; i++) b.putFloat(byteOff + i * 4, clamp(src[i]));
                break;
            default:
                for (int i = 0; i < count; i++) b.putShort(byteOff + i * 2, floatToI16(src[i]));
                break;
        }
    }

    /* ----------------------------- 48 кГц стерео ----------------------------- */

    /**
     * Interleaved float (sampleRate, channels) -> 48 кГц стерео interleaved int16.
     * Моно дублируется в оба канала, для >2 каналов берутся первые два.
     * @return число записанных стерео-кадров (0 при некорректном входе).
     */
    public static int toStereo48k(float[] in, int frames, int sampleRate, int channels,
                                  short[] out, int outCapacityFrames) {
        if (in == null || out == null) return 0;
        if (sampleRate < 8000 || sampleRate > 192000 || channels < 1 || channels > 8) return 0;
        if (frames <= 0 || frames > MAX_INPUT_FRAMES || outCapacityFrames <= 0) return 0;
        if (in.length < frames * channels) return 0;
        outCapacityFrames = Math.min(outCapacityFrames, out.length / 2);

        int chL = 0;
        int chR = channels >= 2 ? 1 : 0;

        if (sampleRate == TARGET_SAMPLE_RATE) {
            int n = Math.min(frames, outCapacityFrames);
            for (int i = 0; i < n; i++) {
                out[i * 2] = floatToI16(in[i * channels + chL]);
                out[i * 2 + 1] = floatToI16(in[i * channels + chR]);
            }
            return n;
        }

        double ratio = (double) TARGET_SAMPLE_RATE / sampleRate;
        int outFrames = (int) Math.round(frames * ratio);
        if (outFrames == 0) outFrames = 1;
        if (outFrames > outCapacityFrames) outFrames = outCapacityFrames;

        double step = (double) frames / (double) outFrames;
        for (int i = 0; i < outFrames; i++) {
            double srcPos = i * step;
            int i0 = (int) srcPos;
            if (i0 >= frames) i0 = frames - 1;
            int i1 = (i0 + 1 < frames) ? i0 + 1 : i0;
            float frac = (float) (srcPos - i0);
            float l = in[i0 * channels + chL] * (1f - frac) + in[i1 * channels + chL] * frac;
            float r = in[i0 * channels + chR] * (1f - frac) + in[i1 * channels + chR] * frac;
            out[i * 2] = floatToI16(l);
            out[i * 2 + 1] = floatToI16(r);
        }
        return outFrames;
    }

    /** Микширование собеседников + микрофона с насыщением int32 -> int16. */
    public static void mix(short[] remote, int remoteSamples, short[] mic, int micSamples,
                           boolean includeMic, short[] out, int sampleCount) {
        if (out == null || sampleCount <= 0) return;
        for (int i = 0; i < sampleCount; i++) {
            int acc = 0;
            if (remote != null && i < remoteSamples) acc += remote[i];
            if (includeMic && mic != null && i < micSamples) acc += mic[i];
            out[i] = acc > 32767 || acc < -32768 || (both(remote, remoteSamples, mic, micSamples, includeMic, i))
                    ? softI16(acc) : (short) acc;
        }
    }

    private static boolean both(short[] r, int nr, short[] m, int nm, boolean on, int i) {
        return on && r != null && i < nr && r[i] != 0 && m != null && i < nm && m[i] != 0;
    }

    /** Сумма голосов громче предела мягко сжимается, а не срезается: срез слышен как хрип. */
    static short softI16(int v) {
        int a = Math.abs(v);
        if (a <= 24576) return (short) v;
        float y = 0.75f + 0.25f * (float) Math.tanh((a / 32768f - 0.75f) / 0.25f);
        return clampI32(Math.round((v < 0 ? -y : y) * 32767f));
    }

    /* ----------------------------- громкость клипов ----------------------------- */

    /** Усиление до targetRms по громким участкам: паузы в клипе не завышают его. */
    public static float loudnessGain(float[] x, int rate, float targetRms, float maxGain) {
        int win = Math.max(1, rate / 20);
        double sum = 0;
        int loud = 0;
        for (int s = 0; s < x.length; s += win) {
            int n = Math.min(win, x.length - s);
            double acc = 0;
            for (int i = 0; i < n; i++) acc += x[s + i] * x[s + i];
            acc /= n;
            if (acc >= 1e-5) {
                sum += acc;
                loud++;
            }
        }
        if (loud == 0) return 1f;
        return (float) Math.max(0.1, Math.min(maxGain, targetRms / Math.sqrt(sum / loud)));
    }

    /** Мягкое ограничение: до 0.8 без изменений, выше — плавно к 1 (без хрипа жёсткой срезки). */
    public static float softLimit(float x) {
        float a = Math.abs(x);
        if (a <= 0.8f) return x;
        float y = 0.8f + 0.2f * (float) Math.tanh((a - 0.8f) / 0.2f);
        return x < 0 ? -y : y;
    }

    /**
     * Ограничитель с упреждением 5 мс: заранее плавно убавляет громкость перед пиком,
     * поэтому усиленный звук не хрипит. На месте.
     */
    public static void limit(float[] x, int rate, float ceiling) {
        int look = Math.max(1, rate / 200);
        float rel = (float) Math.exp(-1.0 / (0.08 * rate));
        int n = x.length;
        float[] g = new float[n];
        float cur = 1f;
        for (int i = n - 1; i >= 0; i--) {          // справа налево: нарастание перед пиком
            float a = Math.abs(x[i]);
            float need = a > ceiling ? ceiling / a : 1f;
            cur = Math.min(need, cur + 1f / look);
            g[i] = cur;
        }
        cur = 1f;
        for (int i = 0; i < n; i++) {               // слева направо: плавное восстановление
            cur = Math.min(g[i], 1f - (1f - cur) * rel);
            x[i] *= cur;
        }
    }
}

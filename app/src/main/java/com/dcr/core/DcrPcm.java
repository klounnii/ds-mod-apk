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
            out[i] = clampI32(acc);
        }
    }
}

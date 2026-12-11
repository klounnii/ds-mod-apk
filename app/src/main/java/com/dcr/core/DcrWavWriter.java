package com.dcr.core;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/** Потоковая запись 16-bit PCM WAV с периодическим обновлением заголовка (порт dcr_wav_*). */
public final class DcrWavWriter {
    private static final long MAX_DATA_BYTES = 0xFFFFFFFFL - 44L;

    private RandomAccessFile file;
    private int sampleRate;
    private int channels;
    private long dataBytes;
    private boolean overflowed;
    private byte[] scratch = new byte[0];

    public boolean open(File path, int sampleRate, int channels) {
        if (path == null || sampleRate <= 0 || channels <= 0 || channels > 8) return false;
        close();
        try {
            RandomAccessFile f = new RandomAccessFile(path, "rw");
            f.setLength(0);
            f.write(buildHeader(sampleRate, channels, 0));
            file = f;
            this.sampleRate = sampleRate;
            this.channels = channels;
            dataBytes = 0;
            overflowed = false;
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public boolean isOpen() {
        return file != null;
    }

    public long dataBytesWritten() {
        return dataBytes;
    }

    public boolean writeSamples(short[] samples, int offset, int count) {
        if (file == null || samples == null || count <= 0 || overflowed) return false;
        long bytes = (long) count * 2L;
        if (dataBytes + bytes > MAX_DATA_BYTES) {
            overflowed = true;
            return false;
        }
        if (scratch.length < count * 2) scratch = new byte[count * 2];
        for (int i = 0; i < count; i++) {
            short s = samples[offset + i];
            scratch[i * 2] = (byte) s;
            scratch[i * 2 + 1] = (byte) (s >> 8);
        }
        try {
            file.write(scratch, 0, count * 2);
            dataBytes += bytes;
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public boolean flushHeader() {
        if (file == null) return false;
        try {
            long end = file.getFilePointer();
            file.seek(0);
            file.write(buildHeader(sampleRate, channels, (int) Math.min(dataBytes, 0xFFFFFFFFL - 36L)));
            file.seek(end);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public boolean close() {
        if (file == null) return false;
        boolean ok = flushHeader();
        try {
            file.close();
        } catch (IOException e) {
            ok = false;
        }
        file = null;
        return ok;
    }

    static byte[] buildHeader(int sampleRate, int channels, int dataBytes) {
        int bitsPerSample = 16;
        int blockAlign = channels * bitsPerSample / 8;
        int byteRate = sampleRate * blockAlign;
        long riff = Math.min(0xFFFFFFFFL, 36L + (dataBytes & 0xFFFFFFFFL));
        byte[] h = new byte[44];
        putAscii(h, 0, "RIFF");
        putU32(h, 4, (int) riff);
        putAscii(h, 8, "WAVE");
        putAscii(h, 12, "fmt ");
        putU32(h, 16, 16);
        putU16(h, 20, 1);
        putU16(h, 22, channels);
        putU32(h, 24, sampleRate);
        putU32(h, 28, byteRate);
        putU16(h, 32, blockAlign);
        putU16(h, 34, bitsPerSample);
        putAscii(h, 36, "data");
        putU32(h, 40, dataBytes);
        return h;
    }

    private static void putAscii(byte[] b, int off, String s) {
        for (int i = 0; i < s.length(); i++) b[off + i] = (byte) s.charAt(i);
    }

    private static void putU16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
    }

    private static void putU32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }
}

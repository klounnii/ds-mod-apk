package com.dcr.core;

/**
 * Кольцевой буфер int16-сэмплов (порт DCRRingBuffer из iOS-версии).
 * Пишет аудио-поток Discord, читает рабочий поток рекордера.
 * Ёмкость обязана быть степенью двойки.
 */
public final class DcrRingBuffer {
    /** 262144 int16 = 131072 стерео-кадров (~2.73 c при 48 кГц), как в iOS. */
    public static final int DEFAULT_CAPACITY = 262144;

    private final short[] data;
    private final int mask;
    private long writePos;
    private long readPos;
    private long droppedSamples;

    public DcrRingBuffer() {
        this(DEFAULT_CAPACITY);
    }

    public DcrRingBuffer(int capacity) {
        if (capacity <= 0 || (capacity & (capacity - 1)) != 0) {
            throw new IllegalArgumentException("capacity must be a power of two");
        }
        data = new short[capacity];
        mask = capacity - 1;
    }

    public int capacity() {
        return data.length;
    }

    public synchronized void reset() {
        writePos = 0;
        readPos = 0;
        droppedSamples = 0;
    }

    public synchronized int availableRead() {
        return (int) (writePos - readPos);
    }

    public synchronized int availableWrite() {
        return data.length - (int) (writePos - readPos);
    }

    public synchronized long droppedSamples() {
        return droppedSamples;
    }

    public synchronized int write(short[] samples, int offset, int count) {
        if (samples == null || count <= 0) return 0;
        int avail = data.length - (int) (writePos - readPos);
        int toWrite = Math.min(count, avail);
        if (toWrite < count) droppedSamples += (count - toWrite);
        if (toWrite == 0) return 0;

        int start = (int) (writePos & mask);
        int first = Math.min(data.length - start, toWrite);
        System.arraycopy(samples, offset, data, start, first);
        if (toWrite > first) {
            System.arraycopy(samples, offset + first, data, 0, toWrite - first);
        }
        writePos += toWrite;
        return toWrite;
    }

    public synchronized int read(short[] out, int offset, int maxCount) {
        if (out == null || maxCount <= 0) return 0;
        int avail = (int) (writePos - readPos);
        int toRead = Math.min(maxCount, avail);
        if (toRead == 0) return 0;

        int start = (int) (readPos & mask);
        int first = Math.min(data.length - start, toRead);
        System.arraycopy(data, start, out, offset, first);
        if (toRead > first) {
            System.arraycopy(data, 0, out, offset + first, toRead - first);
        }
        readPos += toRead;
        return toRead;
    }
}

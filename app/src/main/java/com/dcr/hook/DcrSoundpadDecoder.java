package com.dcr.hook;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import com.dcr.core.DcrPcm;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Декодирует аудиофайл в 48 кГц моно float32 (аналог AVAudioFile + AVAudioConverter из iOS).
 * Поддерживает всё, что умеет MediaCodec устройства: MP3, AAC/M4A, OGG/Opus, FLAC, WAV.
 */
final class DcrSoundpadDecoder {
    private DcrSoundpadDecoder() {}

    static float[] decodeToMono48k(File file, int maxFrames) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(file.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (track < 0) throw new IllegalArgumentException("Нет аудиодорожки");
            ex.selectTrack(track);

            int srcRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int srcCh = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int pcmEnc = AudioFormat.ENCODING_PCM_16BIT;

            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();

            // Сначала собираем моно на исходной частоте, затем линейно пересэмплируем в 48 кГц.
            int maxSrcFrames = (int) Math.min(Integer.MAX_VALUE - 16,
                    (long) maxFrames * Math.max(8000, srcRate) / DcrPcm.TARGET_SAMPLE_RATE + 4096);
            float[] mono = new float[Math.min(maxSrcFrames, 1 << 16)];
            int monoLen = 0;

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int idleSpins = 0;
            while (!outputDone && monoLen < maxSrcFrames) {
                if (!inputDone) {
                    int in = codec.dequeueInputBuffer(10_000);
                    if (in >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(in);
                        int size = buf == null ? -1 : ex.readSampleData(buf, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(in, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }

                int out = codec.dequeueOutputBuffer(info, 10_000);
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) srcRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) srcCh = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) pcmEnc = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                } else if (out >= 0) {
                    idleSpins = 0;
                    ByteBuffer ob = codec.getOutputBuffer(out);
                    if (ob != null && info.size > 0 && srcCh > 0) {
                        ob = ob.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                        int bps = pcmEnc == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2;
                        int frames = info.size / (bps * srcCh);
                        if (monoLen + frames > mono.length) {
                            int newLen = Math.min(maxSrcFrames, Math.max(mono.length * 2, monoLen + frames));
                            float[] grown = new float[newLen];
                            System.arraycopy(mono, 0, grown, 0, monoLen);
                            mono = grown;
                        }
                        frames = Math.min(frames, mono.length - monoLen);
                        for (int f = 0; f < frames; f++) {
                            float acc = 0f;
                            for (int c = 0; c < srcCh; c++) {
                                int pos = info.offset + (f * srcCh + c) * bps;
                                acc += bps == 4 ? ob.getFloat(pos) : ob.getShort(pos) / 32768f;
                            }
                            mono[monoLen++] = DcrPcm.clamp(acc / srcCh);
                        }
                    }
                    codec.releaseOutputBuffer(out, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                } else if (inputDone && ++idleSpins > 200) {
                    break; // декодер завис — отдаём то, что есть
                }
            }

            return resampleTo48k(mono, monoLen, srcRate, maxFrames);
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) { }
                try { codec.release(); } catch (Throwable ignored) { }
            }
            ex.release();
        }
    }

    static float[] resampleTo48k(float[] src, int len, int srcRate, int maxFrames) {
        if (len <= 0) return new float[0];
        if (srcRate == DcrPcm.TARGET_SAMPLE_RATE) {
            float[] out = new float[Math.min(len, maxFrames)];
            System.arraycopy(src, 0, out, 0, out.length);
            return out;
        }
        double step = (double) srcRate / DcrPcm.TARGET_SAMPLE_RATE;
        int outLen = (int) Math.min(maxFrames, (long) Math.floor((len - 1) / step) + 1);
        float[] out = new float[outLen];
        for (int i = 0; i < outLen; i++) {
            double pos = i * step;
            int i0 = (int) pos;
            int i1 = Math.min(i0 + 1, len - 1);
            float frac = (float) (pos - i0);
            out[i] = src[i0] * (1f - frac) + src[i1] * frac;
        }
        return out;
    }
}

package com.dcr.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.Test;

/** Порт tests/test_core.c + проверки войсмода и PCM-конвертеров. */
public class DcrCoreTest {

    @Test
    public void ringBufferWrapAround() {
        DcrRingBuffer rb = new DcrRingBuffer();
        assertEquals(0, rb.availableRead());
        assertEquals(DcrRingBuffer.DEFAULT_CAPACITY, rb.availableWrite());

        short[] in = new short[1024];
        for (int i = 0; i < in.length; i++) in[i] = (short) (i - 512);
        short[] out = new short[1024];
        for (int round = 0; round < 300; round++) {
            assertEquals(1024, rb.write(in, 0, 1024));
            assertEquals(1024, rb.read(out, 0, 1024));
            assertArrayEquals(in, out);
        }
        assertEquals(0, rb.availableRead());
    }

    @Test
    public void ringBufferDropsWhenFull() {
        DcrRingBuffer rb = new DcrRingBuffer(8);
        short[] in = new short[12];
        assertEquals(8, rb.write(in, 0, 12));
        assertEquals(4, rb.droppedSamples());
        rb.reset();
        assertEquals(0, rb.availableRead());
    }

    @Test
    public void convertMonoResampleTo48kStereo() {
        float[] mono = {0.0f, 0.5f, 1.0f, -1.0f};
        short[] out = new short[32];
        int frames = DcrPcm.toStereo48k(mono, 4, 24000, 1, out, 16);
        assertEquals(8, frames);
        for (int i = 0; i < frames; i++) assertEquals(out[i * 2], out[i * 2 + 1]);
        assertEquals(0, out[0]);
        assertEquals(-32768, out[14]);

        /* Некорректный вход -> 0 */
        assertEquals(0, DcrPcm.toStereo48k(mono, 8, 24000, 1, out, 16));
        assertEquals(0, DcrPcm.toStereo48k(mono, 4, 4000, 1, out, 16));
    }

    @Test
    public void convertStereo48kFastPath() {
        float[] st = {0.25f, -0.25f, 0.5f, -0.5f};
        short[] out = new short[4];
        assertEquals(2, DcrPcm.toStereo48k(st, 2, 48000, 2, out, 2));
        assertEquals(8192, out[0]);
        assertEquals(-8192, out[1]);
        assertEquals(16384, out[2]);
        assertEquals(-16384, out[3]);
    }

    @Test
    public void pcm16RoundTripIsExact() {
        short[] src = {-32768, -1, 0, 1, 12345, 32767};
        float[] f = new float[src.length];
        DcrPcm.read(src, 0, src.length, f);
        short[] back = new short[src.length];
        DcrPcm.write(f, src.length, back, 0);
        assertArrayEquals(src, back);

        byte[] bytes = new byte[src.length * 2];
        DcrPcm.write(f, src.length, bytes, 0, DcrPcm.ENCODING_PCM_16BIT);
        float[] f2 = new float[src.length];
        DcrPcm.read(bytes, 0, src.length, DcrPcm.ENCODING_PCM_16BIT, f2);
        assertArrayEquals(f, f2, 0f);

        ByteBuffer bb = ByteBuffer.allocateDirect(bytes.length + 4).order(ByteOrder.nativeOrder());
        bb.position(4);
        DcrPcm.write(f, src.length, bb, 4, DcrPcm.ENCODING_PCM_16BIT);
        float[] f3 = new float[src.length];
        DcrPcm.read(bb, 4, src.length, DcrPcm.ENCODING_PCM_16BIT, f3);
        assertArrayEquals(f, f3, 0f);
        assertEquals(4, bb.position());
    }

    @Test
    public void floatBytesRoundTrip() {
        float[] src = {-1f, -0.5f, 0f, 0.75f, 1f};
        byte[] bytes = new byte[src.length * 4];
        DcrPcm.write(src, src.length, bytes, 0, DcrPcm.ENCODING_PCM_FLOAT);
        float[] back = new float[src.length];
        DcrPcm.read(bytes, 0, src.length, DcrPcm.ENCODING_PCM_FLOAT, back);
        assertArrayEquals(src, back, 0f);
    }

    @Test
    public void mixerSaturation() {
        short[] remote = {30000, -30000, 1000, 0};
        short[] mic = {10000, -10000, 500, 2000};
        short[] out = new short[4];
        DcrPcm.mix(remote, 4, mic, 4, true, out, 4);
        // громкая сумма мягко сжимается, а не срезается; тихая складывается как есть
        assertTrue(out[0] > 30000 && out[0] < 32767 && out[1] < -30000 && out[1] > -32768);
        assertEquals(1500, out[2]);
        assertEquals(2000, out[3]);
        DcrPcm.mix(remote, 4, mic, 4, false, out, 4);
        assertEquals(30000, out[0]);
        assertEquals(0, out[3]);
    }

    @Test
    public void wavWriter() throws Exception {
        File f = File.createTempFile("dcr_test", ".wav");
        try {
            DcrWavWriter w = new DcrWavWriter();
            assertTrue(w.open(f, 48000, 2));
            short[] pcm = new short[480 * 2];
            for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (i % 1000);
            assertTrue(w.writeSamples(pcm, 0, pcm.length));
            assertTrue(w.close());

            byte[] hdr = new byte[44];
            try (FileInputStream in = new FileInputStream(f)) {
                assertEquals(44, in.read(hdr));
            }
            assertEquals("RIFF", new String(hdr, 0, 4, "US-ASCII"));
            assertEquals("WAVE", new String(hdr, 8, 4, "US-ASCII"));
            assertEquals("data", new String(hdr, 36, 4, "US-ASCII"));
            int dataSize = (hdr[40] & 0xFF) | ((hdr[41] & 0xFF) << 8) | ((hdr[42] & 0xFF) << 16) | ((hdr[43] & 0xFF) << 24);
            assertEquals(480 * 2 * 2, dataSize);
            assertEquals(44 + dataSize, f.length());
        } finally {
            f.delete();
        }
    }

    @Test
    public void voiceFxAllPresetsStayBounded() {
        DcrVoiceFx fx = new DcrVoiceFx();
        for (int p = 0; p < DcrVoiceFx.PRESET_COUNT; p++) {
            fx.configure(p, 48000);
            float[] buf = new float[4800];
            for (int i = 0; i < buf.length; i++) buf[i] = (float) Math.sin(i * 0.05) * 0.8f;
            for (int block = 0; block < 10; block++) fx.processMono(buf, buf.length);
            for (float v : buf) {
                assertTrue("preset " + p, !Float.isNaN(v) && v >= -1f && v <= 1f);
            }
            assertTrue(DcrVoiceFx.presetNameRu(p).length() > 0);
        }
    }

    @Test
    public void soundpadReplaceAndMix() {
        DcrVoiceFx fx = new DcrVoiceFx();
        fx.configure(DcrVoiceFx.PRESET_OFF, 48000);
        float[] stereo = {0.1f, 0.1f, 0.2f, 0.2f};
        float[] sp = {0.5f, 0.5f};
        fx.processInterleaved(stereo, 2, 2, true, sp, 2, true, 1f);
        // голос уходит под звук плавно, без щелчка
        assertTrue(stereo[0] >= 0.5f && stereo[0] <= 0.6f);
        float[] voice = new float[9600], pad = new float[9600];
        java.util.Arrays.fill(voice, 0.1f);
        java.util.Arrays.fill(pad, 0.5f);
        fx.processInterleaved(voice, 9600, 1, true, pad, 9600, true, 1f);
        assertEquals(0.5f, voice[9599], 1e-3f);
        java.util.Arrays.fill(voice, 0.1f);
        fx.processInterleaved(voice, 9600, 1, true, null, 0, true, 1f);
        assertEquals(0.1f, voice[9599], 1e-3f);

        float[] st2 = {0.1f, 0.3f};
        DcrVoiceFx.addMonoToInterleaved(st2, 1, 2, new float[]{0.5f}, 1, 0.5f);
        assertArrayEquals(new float[]{0.35f, 0.55f}, st2, 1e-6f);
    }
}

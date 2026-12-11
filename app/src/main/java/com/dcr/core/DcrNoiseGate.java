package com.dcr.core;

/**
 * Шумодав своего микрофона (порт dcr_gate_* из DCRCore.c): ФВЧ ~90 Гц + шумовой гейт
 * с плавающим порогом. Применяется только к записи — собеседники слышат тебя как обычно.
 */
public final class DcrNoiseGate {
    private final float sr;
    private final float[] hpX1 = new float[2], hpY1 = new float[2];
    private float env, noiseFloor = 0.002f, gain = 1f, hold;

    public DcrNoiseGate(float sampleRate) {
        sr = sampleRate > 8000f ? sampleRate : DcrPcm.TARGET_SAMPLE_RATE;
    }

    /** На месте, interleaved stereo int16. Возвращает RMS (0..1) после обработки. */
    public float processStereo(short[] s, int off, int frames) {
        if (s == null || frames <= 0) return 0f;
        final float hpA = (float) Math.exp(-2.0 * Math.PI * 90.0 / sr);
        final float envAtt = 1f - (float) Math.exp(-1.0 / (0.002 * sr));
        final float envRel = 1f - (float) Math.exp(-1.0 / (0.060 * sr));
        final float gainAtt = 1f - (float) Math.exp(-1.0 / (0.004 * sr));
        final float gainRel = 1f - (float) Math.exp(-1.0 / (0.150 * sr));
        final float floorRise = 1f + 1f / (1.5f * sr);
        final float closedGain = 0.1f;
        final float holdTime = 0.12f;
        double acc = 0;
        float x0, x1;
        for (int i = 0; i < frames; i++) {
            int b = off + i * 2;
            float in0 = s[b] / 32768f, in1 = s[b + 1] / 32768f;
            x0 = hpA * (hpY1[0] + in0 - hpX1[0]);
            hpX1[0] = in0; hpY1[0] = x0;
            x1 = hpA * (hpY1[1] + in1 - hpX1[1]);
            hpX1[1] = in1; hpY1[1] = x1;
            float level = 0.5f * (Math.abs(x0) + Math.abs(x1));
            env += (level > env ? envAtt : envRel) * (level - env);
            if (env < noiseFloor) noiseFloor = env;
            else noiseFloor *= floorRise;
            if (noiseFloor < 0.0003f) noiseFloor = 0.0003f;
            if (noiseFloor > 0.05f) noiseFloor = 0.05f;
            float threshold = Math.max(0.004f, noiseFloor * 3.5f);
            float target;
            if (env > threshold) {
                target = 1f;
                hold = holdTime;
            } else if (hold > 0f) {
                target = 1f;
                hold -= 1f / sr;
            } else {
                target = closedGain;
            }
            gain += (target > gain ? gainAtt : gainRel) * (target - gain);
            float v0 = x0 * gain, v1 = x1 * gain;
            acc += v0 * v0 + v1 * v1;
            s[b] = DcrPcm.floatToI16(v0);
            s[b + 1] = DcrPcm.floatToI16(v1);
        }
        return (float) Math.sqrt(acc / (frames * 2.0));
    }
}

package com.dcr.core;

/**
 * Один источник звука для записи (собеседники или микрофон) с запасом на неровную подачу.
 *
 * Голос приходит порциями со своего потока, а рекордер забирает его по часам. Если брать «сколько есть»,
 * в запись попадают микропаузы — треск. Здесь источник сначала копит запас, потом читается непрерывно;
 * расхождение часов звуковой карты и телефона компенсируется незаметным (до 0,4 %) изменением скорости.
 * Начало, конец и обрыв потока сглаживаются, поэтому не щёлкают.
 */
public final class DcrMixSource {
    private static final int FADE = 240;                 // 5 мс
    private static final double MAX_DRIFT = 0.004;

    private final DcrRingBuffer ring;
    private final int target;                            // запас в кадрах
    private final short[] tmp = new short[8192 * 2];
    private float[] buf = new float[8192 * 2];           // непрочитанный хвост, interleaved stereo
    private int have;                                    // кадров в buf
    private double pos;
    private boolean running;
    private boolean fadeIn;
    private double level;                                // сглаженный запас
    private int underruns;

    public DcrMixSource(DcrRingBuffer ring, int targetFrames) {
        this.ring = ring;
        this.target = targetFrames;
    }

    public void reset() {
        have = 0;
        pos = 0;
        running = false;
        underruns = 0;
    }

    public int underruns() { return underruns; }

    private void fill() {
        while (have < 8192 - 1024) {
            int n = ring.read(tmp, 0, Math.min(2048, 8192 - have) * 2) / 2;
            if (n <= 0) return;
            for (int i = 0; i < n * 2; i++) buf[have * 2 + i] = tmp[i];
            have += n;
        }
    }

    private void drop(int frames) {
        if (frames <= 0) return;
        frames = Math.min(frames, have);
        System.arraycopy(buf, frames * 2, buf, 0, (have - frames) * 2);
        have -= frames;
    }

    /**
     * Пишет ровно frames стерео-кадров; false — источник сейчас молчит (out заполнен нулями).
     * behind — сколько ещё кадров рекордер заберёт сразу следом (он отставал от часов): они не «лишний» запас.
     */
    public boolean pull(short[] out, int frames, long behind) {
        fill();
        double ready = have - pos + ring.availableRead() / 2.0, avail = ready - behind;
        if (!running) {
            if (avail < target) {
                java.util.Arrays.fill(out, 0, frames * 2, (short) 0);
                return false;
            }
            running = true;
            fadeIn = true;
            level = avail;
        }
        level += 0.05 * (avail - level);
        double err = (level - target) / target;
        double ratio = Math.abs(err) < 0.25 ? 1.0 : 1.0 + Math.max(-MAX_DRIFT, Math.min(MAX_DRIFT, err * 0.004));

        // Последняя порция перед обрывом: доигрываем остаток с затуханием и снова копим запас.
        boolean last = ready < frames * ratio + FADE + 4;
        boolean skip = avail > target * 4.0 + frames;
        int play = last ? (int) Math.max(0, Math.min(frames, Math.floor((ready - 4) / ratio))) : frames;
        int fadeOutAt = last || skip ? Math.max(0, play - FADE) : Integer.MAX_VALUE;
        int fadeLen = Math.max(1, play - Math.max(0, play - FADE));
        for (int i = 0; i < frames; i++) {
            if (i >= play) {
                out[i * 2] = 0;
                out[i * 2 + 1] = 0;
                continue;
            }
            int k = (int) pos;
            float f = (float) (pos - k);
            float g = 1f;
            if (fadeIn && i < FADE) g = i / (float) FADE;
            if (i >= fadeOutAt) g *= (play - i) / (float) fadeLen;
            for (int c = 0; c < 2; c++) {
                float v;
                if (f == 0f) {
                    v = buf[k * 2 + c];
                } else {
                    float a = buf[(k > 0 ? k - 1 : 0) * 2 + c], b = buf[k * 2 + c],
                            d = buf[(k + 1) * 2 + c], e = buf[(k + 2) * 2 + c];
                    v = b + 0.5f * f * (d - a + f * (2 * a - 5 * b + 4 * d - e + f * (3 * (b - d) + e - a)));
                }
                out[i * 2 + c] = DcrPcm.clampI32(Math.round(v * g));
            }
            pos += ratio;
        }
        if (play > 0) fadeIn = false;
        int used = Math.max(0, (int) pos - 1);           // один кадр истории для интерполяции
        drop(used);
        pos -= used;
        if (last) {
            running = false;
            underruns++;
            drop((int) pos);
            pos = 0;
        } else if (skip) {
            // рекордер надолго отставал: догоняем одним сглаженным скачком
            int extra = (int) (avail - frames - target);
            while (extra > 0) {
                fill();
                int d = Math.min(extra, have);
                if (d <= 0) break;
                drop(d);
                extra -= d;
            }
            pos = 0;
            fadeIn = true;
            level = target;
        }
        return play > 0;
    }
}

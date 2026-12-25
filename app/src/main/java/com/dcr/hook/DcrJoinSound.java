package com.dcr.hook;

import java.util.HashSet;
import java.util.Set;

/** Короткий звук, когда кто-то заходит в твой войс или выходит (порт DCRJoinSound.m). Слышишь только ты. */
final class DcrJoinSound {
    private DcrJoinSound() {}

    private static final int SR = 48000;
    private static String channel;
    private static Set<String> present = new HashSet<>(), pending;
    private static long quietUntil, pendingAt, lastCue;

    static boolean enabled() { return DcrPrefs.bool("join_sound", true); }

    static void setEnabled(boolean on) {
        DcrPrefs.putBool("join_sound", on);
        if (on) DcrAudioHook.playCue(cue(true));
    }

    /** Два колокольчика: вверх — зашёл, вниз — вышел. */
    static float[] cue(boolean join) {
        double[] f = join ? new double[]{659.25, 987.77} : new double[]{987.77, 587.33};
        double note = 0.16, second = 0.10;
        float[] out = new float[(int) ((second + note + 0.04) * SR)];
        for (int k = 0; k < 2; k++) {
            int from = (int) (k * second * SR), n = (int) (note * SR);
            for (int i = 0; i < n && from + i < out.length; i++) {
                double t = i / (double) SR, a = Math.min(1, t / 0.006) * Math.min(1, (note - t) / 0.03) * Math.exp(-t * 9);
                double w = 2 * Math.PI * f[k] * t;
                out[from + i] += (float) (0.20 * a * (Math.sin(w) + 0.28 * Math.sin(2 * w) + 0.10 * Math.sin(3 * w)));
            }
        }
        return out;
    }

    /** Раз в 0.4 с из главного потока. */
    static void tick(long now) {
        DcrGateway.VoiceRoom r = enabled() && DcrAudioHook.isCallActive() ? DcrGateway.voiceRoom() : null;
        if (r == null) {
            channel = null;
            pending = null;
            return;
        }
        Set<String> cur = new HashSet<>();
        for (DcrGateway.VoiceMember m : r.members) if (!m.me) cur.add(m.id);
        if (!r.channelId.equals(channel)) {
            channel = r.channelId;
            present = cur;
            pending = null;
            quietUntil = now + 2000;
            return;
        }
        if (now < quietUntil) {
            present.addAll(cur);
            return;
        }
        if (cur.equals(present)) {
            pending = null;
            return;
        }
        if (!cur.equals(pending)) {         // состав должен продержаться: переподключение не считается
            pending = cur;
            pendingAt = now;
            return;
        }
        if (now - pendingAt < 800 || now - lastCue < 600) return;
        boolean joined = !present.containsAll(cur);
        present = cur;
        pending = null;
        lastCue = now;
        DcrAudioHook.playCue(cue(joined));
    }
}

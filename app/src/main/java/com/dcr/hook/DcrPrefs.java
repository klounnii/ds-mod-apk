package com.dcr.hook;

import android.content.Context;
import android.content.SharedPreferences;

/** Настройки мода (сохраняются между запусками Discord). */
final class DcrPrefs {
    static final int[] REPLAY_STEPS = {1, 5, 10, 15, 30, 45};

    private static SharedPreferences sp;
    private static volatile Context app;

    static Context app() { return app; }

    private DcrPrefs() {}

    /** Подстройка женских голосов: сдвиг тона в полутонах и тембр в процентах от обычного. */
    static float femaleTone() { return getInt("fem_tone2", getInt("fem_tone", 0) * 2) / 2f; }
    static int femaleTimbre() { return getInt("fem_timbre", 100); }

    static void setFemaleTuning(float tone, int timbre) {
        sp.edit().putInt("fem_tone2", Math.round(tone * 2)).putInt("fem_timbre", timbre).apply();
        applyFemaleTuning();
    }

    private static void applyFemaleTuning() {
        com.dcr.core.DcrVoiceFx.setFemaleTuning(femaleTone(), femaleTimbre() / 100f);
    }

    static void saveSoundpadVolume(int percent) { sp.edit().putInt("sp_volume", percent).apply(); }

    static synchronized void init(Context ctx) {
        app = ctx.getApplicationContext();
        if (sp == null) sp = ctx.getApplicationContext().getSharedPreferences("dcr_prefs", Context.MODE_PRIVATE);
        DcrAudioHook.setVoiceFxPreset(getInt("fx_preset", 0));
        DcrAiVoice.restore();
        DcrAudioHook.setSoundpadReplaceMic(getBool("sp_replace", false));
        DcrAudioHook.setSoundpadLocalMonitor(getBool("sp_monitor", true));
        DcrAudioHook.setSoundpadInRecording(getBool("sp_in_record", true));
        DcrAudioHook.setSoundpadVolume(getInt("sp_volume", 100) / 100f);
        applyFemaleTuning();
    }

    private static boolean getBool(String k, boolean def) {
        return sp == null ? def : sp.getBoolean(k, def);
    }

    private static int getInt(String k, int def) {
        return sp == null ? def : sp.getInt(k, def);
    }

    private static void put(String k, boolean v) {
        if (sp != null) sp.edit().putBoolean(k, v).apply();
    }

    private static void put(String k, int v) {
        if (sp != null) sp.edit().putInt(k, v).apply();
    }

    static boolean bool(String k, boolean def) { return getBool(k, def); }
    static void putBool(String k, boolean v) { put(k, v); }
    /** Сразу на диск: пригодится, если следующая строка уронит процесс. */
    static void commitBool(String k, boolean v) { if (sp != null) sp.edit().putBoolean(k, v).commit(); }
    static String string(String k, String def) { return sp == null ? def : sp.getString(k, def); }
    static void putString(String k, String v) { if (sp != null) sp.edit().putString(k, v).apply(); }
    static long longVal(String k, long def) { return sp == null ? def : sp.getLong(k, def); }
    static void putLong(String k, long v) { if (sp != null) sp.edit().putLong(k, v).apply(); }

    static boolean replayEnabled() { return getBool("replay_enabled", true); }
    static void setReplayEnabled(boolean v) { put("replay_enabled", v); }

    /** «Откат с видео»: выкл — сохраняется только звук (m4a), меньше нагрузка на телефон. */
    static boolean replayVideo() { return getBool("replay_video", true); }

    /* Длина сохраняемого кусочка в секундах (0 — весь звонок). Чипсы как на iOS. */
    static final int[] REPLAY_LENGTHS = {30, 60, 300, 600, 900, 1800, 0};
    static final String[] REPLAY_LEN_LABELS = {"30с", "1м", "5м", "10м", "15м", "30м", "всё"};

    static int replayLengthSec() { return getInt("replay_length_sec", 60); }
    static void setReplayLengthSec(int v) { put("replay_length_sec", v); }

    static boolean voiceWindow() { return getBool("voice_window", true); }
    static void setVoiceWindow(boolean v) { put("voice_window", v); }

    static boolean includeMic() { return getBool("include_mic", true); }
    static void setIncludeMic(boolean v) { put("include_mic", v); }

    static boolean noiseGate() { return getBool("noise_gate", true); }
    static void setNoiseGate(boolean v) { put("noise_gate", v); }

    static void saveFxPreset(int p) { put("fx_preset", p); }
    static void saveSoundpad(boolean replace, boolean monitor) {
        put("sp_replace", replace);
        put("sp_monitor", monitor);
    }
}

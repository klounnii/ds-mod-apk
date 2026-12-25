package com.dcr.hook;

import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ИИ-голоса (порт DCRAIVoice iOS-версии): нейросеть MeanVC2 на самом телефоне меняет голос на другой человеческий.
 * Модель (111 МБ) качается один раз и проверяется по SHA-256. Пока нейросеть загружается, микрофон молчит,
 * чтобы не выдать настоящий голос.
 */
final class DcrAiVoice {
    private DcrAiVoice() {}

    /** {ключ, название, женский ли, средняя высота в Гц} — порядок как в DCRAIVoiceData.c. */
    static final String[][] VOICES = {
            {"G01", "Бархатная", "1", "167"}, {"G04", "Низкая", "1", "168"}, {"G00", "Тёплая", "1", "170"},
            {"G06", "Спокойная", "1", "179"}, {"G13", "Мягкая", "1", "182"}, {"G19", "Строгая", "1", "183"},
            {"G05", "Ясная", "1", "186"}, {"G17", "Нежная", "1", "190"}, {"G12", "Лёгкая", "1", "192"},
            {"G07", "Звонкая", "1", "193"}, {"G21", "Певучая", "1", "193"}, {"G15", "Юная", "1", "198"},
            {"N01", "Бас", "0", "103"}, {"N00", "Глубокий", "0", "103"}, {"N02", "Солидный", "0", "106"},
            {"N05", "Баритон", "0", "109"}, {"N06", "Уверенный", "0", "114"}, {"N04", "Спокойный", "0", "115"},
            {"N16", "Мягкий", "0", "118"}, {"N10", "Бодрый", "0", "120"}, {"N21", "Молодой", "0", "122"},
            {"N23", "Звонкий", "0", "128"}, {"N22", "Тенор", "0", "132"}};

    static final int MISSING = 0, DOWNLOADING = 1, VERIFYING = 2, PRESENT = 3, FAILED = 4;
    static final long BYTES = 116_299_968L;
    private static final String SHA = "dffc404302b358fbd4260861107ed797cbfd0d671c952bafc13ff1187168bc86";
    private static final String[] URLS = {
            "https://huggingface.co/cstr/MeanVC2-GGUF/resolve/a3d8bd51a26ab7dc7c718d75d0934b1293013ed8/meanvc2-120ms-40ms-q8_0.gguf",
            "https://github.com/klounnii/ds-mod-apk/releases/download/ai-model/meanvc2-120ms-40ms-q8_0.gguf"};
    private static final long UNLOAD_MS = 60_000;

    private static final ExecutorService io = Executors.newSingleThreadExecutor(r -> new Thread(r, "dcr-ai"));
    private static final Object lock = new Object();
    private static String modulePath;

    /* поток микрофона читает эти поля; handle — только под lock */
    private static volatile boolean on;
    private static volatile int voice = -1;
    private static long handle;
    private static volatile long usedAt;
    private static volatile boolean loading, tried;

    private static volatile int state = MISSING;
    private static volatile long got;
    private static volatile String error;
    private static volatile boolean cancel;
    private static int pending = -1;
    private static Boolean library;

    static void setModulePath(String p) { if (p != null) modulePath = p; }

    /* ------------------------------ настройки ------------------------------ */

    static void restore() {
        state = onDisk() ? PRESENT : MISSING;
        if (DcrPrefs.bool("ai_loading", false)) {           // в прошлый раз Discord упал прямо на загрузке нейросети
            DcrPrefs.putBool("ai_loading", false);
            DcrPrefs.putString("ai_voice", "");
            state = PRESENT;
            error = "В прошлый раз нейросеть не запустилась и закрыла Discord. Можно попробовать ещё раз.";
            return;
        }
        int v = index(DcrPrefs.string("ai_voice", ""));
        if (v >= 0 && state == PRESENT) {
            voice = v;
            on = true;                                      // в память загрузится, когда включится микрофон
        }
    }

    private static int index(String key) {
        for (int i = 0; i < VOICES.length; i++) if (VOICES[i][0].equals(key)) return i;
        return -1;
    }

    static boolean supported() {
        for (String a : Build.SUPPORTED_64_BIT_ABIS) if (a.equals("arm64-v8a")) return Process.is64Bit();
        return false;
    }

    static boolean isOn() { return on; }
    static int voice() { return on ? voice : -1; }
    static int pending() { return pending; }
    static int state() { return state; }
    static long received() { return got; }
    static String error() { return error; }
    static boolean loading() { return loading; }
    static boolean loaded() { synchronized (lock) { return handle != 0; } }
    static String name(int i) { return i < 0 || i >= VOICES.length ? "" : VOICES[i][1]; }
    static boolean female(int i) { return VOICES[i][2].equals("1"); }
    static String currentName() { return on ? name(voice) : null; }
    static boolean saver() { return DcrPrefs.bool("ai_saver", true); }
    static boolean clarity() { return DcrPrefs.bool("ai_clarity", true); }

    static void setOption(String key, boolean v) {
        DcrPrefs.putBool(key, v);
        synchronized (lock) { if (handle != 0) nOptions(handle, saver(), clarity()); }
    }

    /* --------------------------------- выбор --------------------------------- */

    static void select(int i) {
        error = null;
        if (!supported()) {
            state = FAILED;
            error = "Нужен 64-битный телефон (arm64)";
            return;
        }
        if (!onDisk()) {
            pending = i;
            download();
            return;
        }
        voice = i;
        DcrPrefs.putString("ai_voice", VOICES[i][0]);
        DcrAudioHook.setVoiceFxPreset(0);                   // один войсмод за раз
        DcrPrefs.saveFxPreset(0);
        synchronized (lock) { if (handle != 0) nVoice(handle, i); }
        on = true;
        tried = false;
        usedAt = SystemClock.elapsedRealtime();
        load();
        DcrEngine.refreshProcessing(0);
        DcrOverlay.refreshPills();
    }

    static void turnOff() {
        pending = -1;
        if (!on) return;
        on = false;
        DcrPrefs.putString("ai_voice", "");
        usedAt = SystemClock.elapsedRealtime();
        DcrSheet.main.postDelayed(DcrAiVoice::unloadIfIdle, UNLOAD_MS + 500);
        DcrOverlay.refreshPills();
    }

    static void deleteModel() {
        turnOff();
        io.execute(() -> {
            unload();
            File f = model();
            if (f != null) f.delete();
            state = MISSING;
        });
    }

    /* ------------------------------ поток микрофона ------------------------------ */

    /** Заменяет голос в порции микрофона (n кадров по ch каналов). Никогда не пропускает настоящий голос. */
    static void process(float[] pcm, int frames, int ch, int rate, float[] mono) {
        for (int i = 0; i < frames; i++) mono[i] = pcm[i * ch];
        boolean ready;
        synchronized (lock) {
            ready = handle != 0;
            if (ready) nRender(handle, mono, frames, rate);
        }
        usedAt = SystemClock.elapsedRealtime();
        if (!ready && !loading && !tried) DcrSheet.main.post(DcrAiVoice::load);
        for (int i = 0; i < frames; i++) {
            float v = ready ? Math.max(-1f, Math.min(1f, mono[i])) : 0f;
            for (int c = 0; c < ch; c++) pcm[i * ch + c] = v;
        }
    }

    /** {состояние, фраз, задержка мс, нагрузка, опоздания мс, обработано с, услышано с, сбросов} или null. */
    static double[] stats() {
        synchronized (lock) {
            if (handle == 0) return null;
            double[] v = new double[8];
            nStats(handle, v);
            return v;
        }
    }

    /* ------------------------------ загрузка в память ------------------------------ */

    private static void load() {
        if (loading || loaded() || !onDisk()) return;
        loading = true;
        io.execute(() -> {
            String err = null;
            long h = 0;
            try {
                if (!library()) err = "нет библиотеки под этот телефон";
                else {
                    DcrPrefs.commitBool("ai_loading", true);
                    String[] e = new String[1];
                    h = nLoad(model().getPath(), e);
                    DcrPrefs.commitBool("ai_loading", false);
                    err = h == 0 ? e[0] : null;
                }
            } catch (Throwable t) {
                DcrPrefs.commitBool("ai_loading", false);
                err = String.valueOf(t.getMessage());
            }
            if (h != 0) {
                nOptions(h, saver(), clarity());
                if (voice >= 0) nVoice(h, voice);
                synchronized (lock) { handle = h; }
                DcrLog.i("ИИ голос: нейросеть загружена");
                DcrSheet.main.postDelayed(DcrAiVoice::unloadIfIdle, UNLOAD_MS + 500);
            } else {
                tried = true;
                error = "Нейросеть не загрузилась: " + err;
                DcrLog.i("ИИ голос: " + error);
                DcrBanner.show(DcrUi.IconView.CPU, DcrUi.RED, "ИИ голос не включился", "Микрофон молчит, пока голос не выключить");
            }
            loading = false;
        });
    }

    /** Выгружает нейросеть, если минуту не нужна: выключена или нет звонка. */
    private static void unloadIfIdle() {
        if (!loaded()) return;
        if (SystemClock.elapsedRealtime() - usedAt < UNLOAD_MS) {
            DcrSheet.main.postDelayed(DcrAiVoice::unloadIfIdle, UNLOAD_MS / 2);
            return;
        }
        io.execute(DcrAiVoice::unload);
    }

    private static void unload() {
        long h;
        synchronized (lock) {
            h = handle;
            handle = 0;
        }
        if (h != 0) nFree(h);
    }

    private static synchronized boolean library() {
        if (library != null) return library;
        try {
            System.loadLibrary("dcrai");
            return library = true;
        } catch (Throwable ignored) {
            // модуль встроен в чужой APK: система не знает, где его библиотеки, — достаём сами
        }
        try {
            Context ctx = DcrPrefs.app();
            File out = new File(ctx.getNoBackupFilesDir(), "dcr_ai/libdcrai-" + new File(modulePath).length() + ".so");
            if (!out.exists()) {
                out.getParentFile().mkdirs();
                File[] old = out.getParentFile().listFiles((d, n) -> n.endsWith(".so"));
                if (old != null) for (File f : old) f.delete();
                File tmp = new File(out.getPath() + ".tmp");
                try (ZipFile z = new ZipFile(modulePath)) {
                    ZipEntry e = z.getEntry("lib/arm64-v8a/libdcrai.so");
                    if (e == null) throw new IOException("в модуле нет библиотеки");
                    try (InputStream in = z.getInputStream(e); FileOutputStream o = new FileOutputStream(tmp)) {
                        byte[] b = new byte[65536];
                        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
                    }
                }
                tmp.setReadOnly();
                if (!tmp.renameTo(out)) throw new IOException("не сохранить библиотеку");
            }
            System.load(out.getPath());
            return library = true;
        } catch (Throwable t) {
            DcrLog.e("ИИ голос: библиотека", t);
            return library = false;
        }
    }

    /* ------------------------------ скачивание ------------------------------ */

    private static File model() {
        Context c = DcrPrefs.app();
        return c == null ? null : new File(c.getNoBackupFilesDir(), "dcr_ai/meanvc2-120ms-40ms-q8_0.gguf");
    }

    static boolean onDisk() {
        File f = model();
        return f != null && f.length() == BYTES;
    }

    static void cancel() {
        cancel = true;
        pending = -1;
    }

    static void download() {
        if (state == DOWNLOADING || state == VERIFYING) return;
        cancel = false;
        error = null;
        File dst = model(), part = new File(dst.getPath() + ".part");
        dst.getParentFile().mkdirs();
        got = part.length();
        if (dst.getParentFile().getUsableSpace() < BYTES - got + (60L << 20)) {
            state = FAILED;
            error = "Мало места: нужно около 180 МБ свободно";
            return;
        }
        state = DOWNLOADING;
        new Thread(() -> {
            String why = null;
            for (int k = 0; k < URLS.length * 2 && !cancel; k++) {      // оборвалось — продолжаем с того же места, с другого адреса
                try {
                    fetch(URLS[k % URLS.length], part);
                    why = null;
                    break;
                } catch (Throwable t) {
                    why = t instanceof IOException && t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                    DcrLog.i("ИИ модель: " + why);
                }
            }
            if (cancel) {
                state = MISSING;
                return;
            }
            if (why != null) {
                error = "Загрузка прервалась: " + why;
                state = FAILED;
                return;
            }
            state = VERIFYING;
            boolean ok = false;
            try {
                ok = part.length() == BYTES && SHA.equals(sha(part)) && part.renameTo(dst);
            } catch (Throwable t) {
                DcrLog.e("ИИ модель", t);
            }
            if (!ok) {
                part.delete();
                error = "Файл пришёл повреждённым, попробуй ещё раз";
                state = FAILED;
                return;
            }
            state = PRESENT;
            DcrSheet.main.post(() -> {
                int v = pending;
                pending = -1;
                if (v < 0) return;
                select(v);
                DcrBanner.show(DcrUi.IconView.CHECK, DcrUi.GREEN, "ИИ голос включён", "«" + name(v) + "» — слышат все в войсе");
            });
        }, "dcr-ai-load").start();
    }

    private static void fetch(String url, File part) throws IOException {
        long have = part.length();
        if (have == BYTES) return;
        if (have > BYTES) {
            part.delete();
            have = 0;
        }
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(30_000);
        c.setRequestProperty("Accept-Encoding", "identity");
        if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
        try {
            int code = c.getResponseCode();
            if (code != 200 && code != 206) throw new IOException("сервер ответил " + code);
            if (code == 200) have = 0;
            try (InputStream in = c.getInputStream(); RandomAccessFile o = new RandomAccessFile(part, "rw")) {
                o.setLength(have);
                o.seek(have);
                byte[] b = new byte[1 << 16];
                got = have;
                for (int n; (n = in.read(b)) > 0; ) {
                    if (cancel) return;
                    o.write(b, 0, n);
                    got += n;
                    if (got > BYTES) throw new IOException("не тот файл");
                }
            }
            if (got < BYTES) throw new IOException("связь оборвалась");
        } finally {
            c.disconnect();
        }
    }

    private static String sha(File f) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[1 << 20];
            for (int n; (n = in.read(b)) > 0; ) d.update(b, 0, n);
        }
        StringBuilder s = new StringBuilder();
        for (byte x : d.digest()) s.append(Character.forDigit(x >> 4 & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    private static native long nLoad(String path, String[] err);
    private static native void nFree(long h);
    private static native void nVoice(long h, int i);
    private static native void nOptions(long h, boolean saver, boolean clarity);
    private static native void nRender(long h, float[] mono, int n, int rate);
    private static native void nStats(long h, double[] out);
}

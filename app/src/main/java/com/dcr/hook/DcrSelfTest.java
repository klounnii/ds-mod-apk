package com.dcr.hook;

import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import com.dcr.core.DcrVoiceFx;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Проверка для тестового стенда (tools/emu). На телефоне не запускается: нужен
 * `adb shell setprop debug.dcr.selftest 1` до старта Discord.
 * Гоняет настоящий голосовой движок Discord без аккаунта и пишет результат в logcat с тегом DCRTEST.
 */
final class DcrSelfTest {
    private DcrSelfTest() {}

    static boolean flag(String name) {
        try {
            Object v = Class.forName("android.os.SystemProperties").getMethod("get", String.class)
                    .invoke(null, "debug.dcr." + name);
            return "1".equals(v);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void out(String s) { Log.i("DCRTEST", s); }

    static void start(Application app) {
        if (!flag("selftest")) return;
        new Thread(() -> {
            try {
                Thread.sleep(12000);
                audio(app);
            } catch (Throwable t) {
                out("audio FAIL " + Log.getStackTraceString(t));
            }
            try {
                if (!flag("nojava")) pictures();
            } catch (Throwable t) {
                out("pictures FAIL " + Log.getStackTraceString(t));
            }
            try {
                crop(app);
            } catch (Throwable t) {
                out("crop FAIL " + Log.getStackTraceString(t));
            }
            try {
                if (!flag("nojava")) ai();
            } catch (Throwable t) {
                out("ai FAIL " + Log.getStackTraceString(t));
            }
            out("DONE");
        }, "dcr-selftest").start();
    }

    /** ИИ голос целиком: скачать модель, проверить, загрузить библиотеку и прогнать через неё звук как с микрофона. */
    private static void ai() throws Exception {
        new Handler(Looper.getMainLooper()).post(() -> DcrAiVoice.select(0));
        long t0 = android.os.SystemClock.elapsedRealtime();
        while (!DcrAiVoice.loaded() && android.os.SystemClock.elapsedRealtime() - t0 < 100_000) {
            Thread.sleep(500);
            if (DcrAiVoice.state() == DcrAiVoice.FAILED || DcrAiVoice.error() != null) break;
        }
        out("ai loaded=" + DcrAiVoice.loaded() + " state=" + DcrAiVoice.state() + " got=" + DcrAiVoice.received()
                + " error=" + DcrAiVoice.error() + " ms=" + (android.os.SystemClock.elapsedRealtime() - t0));
        if (!DcrAiVoice.loaded()) { out("ai FAIL"); return; }
        final int rate = 48000, n = 480;
        float[] pcm = new float[n], mono = new float[n];
        double in = 0, outE = 0, ph = 0;
        long next = android.os.SystemClock.elapsedRealtime();
        for (int k = 0; k < 700; k++) {                     // 7 секунд «голоса»: гудок 120 Гц с обертонами, слоги 4 раза в секунду
            for (int i = 0; i < n; i++) {
                double t = (k * n + i) / (double) rate, v = 0;
                ph += 2 * Math.PI * (120 + 15 * Math.sin(2 * Math.PI * 0.7 * t)) / rate;
                for (int h = 1; h < 25; h++) v += Math.sin(ph * h) / h;
                pcm[i] = (float) (0.12 * v * Math.max(0, Math.sin(2 * Math.PI * 4 * t)));
                in += pcm[i] * pcm[i];
            }
            DcrAiVoice.process(pcm, n, 1, rate, mono);
            for (float v : pcm) outE += v * v;
            next += 10;
            long w = next - android.os.SystemClock.elapsedRealtime();
            if (w > 0) Thread.sleep(w);
        }
        double[] s = DcrAiVoice.stats();
        out("ai rms in=" + Math.sqrt(in / 700 / n) + " out=" + Math.sqrt(outE / 700 / n) + " stats=" + java.util.Arrays.toString(s));
        out(s != null && s[1] > 0 && s[5] > 1 && outE > 0.001 * in ? "ai OK" : "ai FAIL");
        new Handler(Looper.getMainLooper()).post(DcrAiVoice::turnOff);
    }

    private static Object call(Object target, String name, Object... args) throws Exception {
        for (Method m : target.getClass().getMethods()) {
            if (m.getName().equals(name) && m.getParameterTypes().length == args.length) return m.invoke(target, args);
        }
        throw new NoSuchMethodException(name);
    }

    private static Object callback(Object target, String method, int arg, CountDownLatch done) {
        for (Method m : target.getClass().getMethods()) {
            if (!m.getName().equals(method)) continue;
            Class<?> cb = m.getParameterTypes()[arg];
            return Proxy.newProxyInstance(cb.getClassLoader(), new Class<?>[]{cb}, (self, mm, a) -> {
                if (mm.getDeclaringClass() == Object.class) return mm.getName().equals("hashCode") ? (Object) 1 : mm.getName().equals("equals") ? (Object) (self == a[0]) : "cb";
                out(mm.getName() + " " + java.util.Arrays.toString(a));
                done.countDown();
                return null;
            });
        }
        return null;
    }

    private static void audio(Application app) throws Exception {
        ClassLoader cl = app.getClassLoader();
        out("low_latency feature=" + app.getPackageManager().hasSystemFeature("android.hardware.audio.low_latency"));
        Object eng = DcrEngine.engine;
        out("engine created by Discord: " + (eng != null));
        if (eng == null) {
            Class<?> ec = Class.forName("com.discord.native.engine.NativeEngine", true, cl);
            eng = ec.getConstructor(android.content.Context.class, int.class).newInstance(app, 2);
        }
        Thread.sleep(1500);
        out("layer=" + DcrEngine.audioLayer());

        // собеседники: голосовой трек, как у WebRTC
        final int rate = 48000;
        final AudioTrack tr = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(rate / 5 * 2).build();
        final boolean[] run = {true};
        Thread tone = new Thread(() -> {
            short[] b = new short[480];
            long n = 0;
            tr.play();
            while (run[0]) {
                for (int i = 0; i < b.length; i++, n++) b[i] = (short) (8000 * Math.sin(2 * Math.PI * 440 * n / rate));
                if (tr.write(b, 0, b.length) < 0) break;
            }
            tr.release();
        });
        tone.start();

        DcrAudioHook.resetSessionCounters();
        DcrAudioHook.setVoiceFxPreset(DcrVoiceFx.PRESET_OFF);
        fakeMicTone();
        File pad = new File(app.getCacheDir(), "dcr_pad.wav");
        writeTone(pad, 2000, 4);
        CountDownLatch started = new CountDownLatch(1), stopped = new CountDownLatch(1);
        call(eng, "setAudioInputEnabled", true);
        call(eng, "startLocalAudioRecording", "{\"echoCancellation\":false,\"noiseCancellation\":false}",
                callback(eng, "startLocalAudioRecording", 1, started));
        started.await(5, TimeUnit.SECONDS);
        call(eng, "setTransportOptions", "{\"noiseSuppression\":false,\"automaticGainControl\":false,\"echoCancellation\":false}");
        // запись движка Discord: 0–4 c чистый голос, 4–8 c «Великан», 8–12 c саундпад (частоты сверяет audio.sh)
        long t0 = android.os.SystemClock.elapsedRealtime();
        sleepUntil(t0 + 4000);
        DcrAudioHook.setVoiceFxPreset(DcrVoiceFx.PRESET_GIANT);
        sleepUntil(t0 + 8000);
        DcrAudioHook.setVoiceFxPreset(DcrVoiceFx.PRESET_OFF);
        DcrAudioHook.playSoundpadFile(pad);
        Thread.sleep(1000);
        out("processing sound: " + DcrEngine.processingState());
        sleepUntil(t0 + 12000);
        DcrAudioHook.Stats st = DcrAudioHook.getStats();
        out("mic frames=" + st.micFramesCaptured + " rate=" + st.lastMicSampleRate + " remote frames=" + st.remoteFramesCaptured
                + " call=" + DcrAudioHook.isCallActive() + " mic=" + DcrAudioHook.isMicActive());
        out(st.micFramesCaptured > 48000 ? "mic OK" : "mic FAIL");

        DcrRecorderEngine re = DcrRecorderEngine.get();
        Thread.sleep(1500);
        out("processing after: " + DcrEngine.processingState());
        out("replay recording=" + re.isReplayRecording() + " available=" + re.replayAvailableSec());
        CountDownLatch saved = new CountDownLatch(1);
        re.saveReplay((item, err) -> {
            out(err == null && item != null ? "replay OK " + item.name + " " + item.size : "replay FAIL " + err);
            saved.countDown();
        });
        if (!saved.await(25, TimeUnit.SECONDS)) out("replay FAIL timeout");
        call(eng, "stopLocalAudioRecording", callback(eng, "stopLocalAudioRecording", 0, stopped));
        stopped.await(5, TimeUnit.SECONDS);
        run[0] = false;
        tone.join(3000);
        DcrAudioHook.setVoiceFxPreset(0);
    }

    /** Картинки активности: каталог игр, логотипы заготовок, путь запроса к API (без входа ждём отказ 401). */
    private static void pictures() throws Exception {
        java.util.List<String[]> all = new java.util.ArrayList<>();
        for (Object[] sec : DcrActivity.PRESETS) java.util.Collections.addAll(all, (String[][]) sec[1]);
        CountDownLatch done = new CountDownLatch(all.size());
        for (String[] it : all) {
            DcrActivity.defaultPicture(Integer.parseInt(it[0]), it[1], (id, url) -> {
                if (url == null) {
                    out("picture none: " + it[1] + " app=" + id);
                    done.countDown();
                    return;
                }
                DcrGames.picture(url, b -> {
                    out("picture " + (b != null ? "OK " + b.getWidth() + "x" + b.getHeight() : "FAIL") + ": " + it[1] + " app=" + id + " " + url.length());
                    done.countDown();
                });
            });
        }
        out("pictures done=" + done.await(60, TimeUnit.SECONDS));
        for (int k = 0; k < 15 && !DcrRest.ready(); k++) Thread.sleep(1000);
        CountDownLatch rest = new CountDownLatch(1);
        DcrRest.post("v9/applications/1/external-assets", "{\"urls\":[\"https://discord.com/assets/x.png\"]}", (status, body) -> {
            out("rest ready=" + DcrRest.ready() + " status=" + status);
            rest.countDown();
        });
        rest.await(25, TimeUnit.SECONDS);
    }

    private static void sleepUntil(long at) throws InterruptedException {
        long d = at - android.os.SystemClock.elapsedRealtime();
        if (d > 0) Thread.sleep(d);
    }

    /** У стенда нет микрофона: подставляем «голос» — 400 Гц — раньше, чем до звука дойдёт мод. */
    private static void fakeMicTone() throws Exception {
        final long[] n = {0};
        XposedBridge.hookMethod(AudioRecord.class.getDeclaredMethod("read", ByteBuffer.class, int.class),
                new XC_MethodHook(-10000) {
                    @Override
                    protected void afterHookedMethod(MethodHookParam p) {
                        int len = (Integer) p.getResult();
                        int rate = ((AudioRecord) p.thisObject).getSampleRate();
                        ByteBuffer b = ((ByteBuffer) p.args[0]).duplicate().order(ByteOrder.nativeOrder());
                        int pos = b.position();
                        for (int i = 0; i + 1 < len; i += 2)
                            b.putShort(pos + i, (short) (9000 * Math.sin(2 * Math.PI * 400 * n[0]++ / rate)));
                    }
                });
    }

    private static void writeTone(File f, int hz, int sec) throws Exception {
        int rate = 48000, n = rate * sec;
        ByteBuffer b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(36 + n * 2).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1)
                .putShort((short) 1).putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes()).putInt(n * 2);
        for (int i = 0; i < n; i++) b.putShort((short) (9000 * Math.sin(2 * Math.PI * hz * i / rate)));
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(b.array()); }
    }

    /** Экран обрезки, через который Discord меняет аватарку. */
    private static void crop(Application app) throws Exception {
        Activity a = DcrOverlay.currentActivity();
        if (a == null) { out("crop FAIL нет экрана"); return; }
        File in = new File(app.getCacheDir(), "dcr_in.jpg"), res = new File(app.getCacheDir(), "dcr_out.jpg");
        //noinspection ResultOfMethodCallIgnored
        res.delete();
        Bitmap b = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888);
        b.eraseColor(Color.rgb(88, 101, 242));
        try (FileOutputStream o = new FileOutputStream(in)) { b.compress(Bitmap.CompressFormat.JPEG, 90, o); }
        String p = "com.yalantis.ucrop.";
        Intent i = new Intent().setClassName(app, p + "UCropActivity")
                .putExtra(p + "InputUri", Uri.fromFile(in)).putExtra(p + "OutputUri", Uri.fromFile(res))
                .putExtra(p + "AspectRatioX", 1f).putExtra(p + "AspectRatioY", 1f)
                .putExtra(p + "MaxSizeX", 512).putExtra(p + "MaxSizeY", 512);
        Handler main = new Handler(Looper.getMainLooper());
        main.post(() -> a.startActivityForResult(i, 69));
        Thread.sleep(6000);
        Activity c = DcrOverlay.currentActivity();
        out("crop screen=" + (c == null ? null : c.getClass().getName()));
        if (c == null || c == a) { out("crop FAIL экран не открылся"); return; }
        Thread.sleep(6000);                       // время на скриншот стенда
        main.post(() -> {
            View v = c.findViewById(c.getResources().getIdentifier("menu_crop", "id", app.getPackageName()));
            out("crop button=" + v + " click=" + (v != null && v.performClick()));
        });
        for (int k = 0; k < 20 && res.length() == 0; k++) Thread.sleep(500);
        Thread.sleep(1000);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(res.getPath(), o);
        out((o.outWidth > 0 ? "crop OK " : "crop FAIL ") + o.outWidth + "x" + o.outHeight + " " + res.length() + " байт");
    }
}

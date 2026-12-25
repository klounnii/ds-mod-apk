package ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

/** Снимки интерфейса: iPhone-размер 393×852 dp, @3x. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, qualifiers = "w393dp-h852dp-night-xxxhdpi")
public class ShotTest {
    private static final File DIR = new File(System.getProperty("shots.dir", "shots"));

    private static void savePng(Bitmap b, String name) throws Exception {
        DIR.mkdirs();
        try (FileOutputStream o = new FileOutputStream(new File(DIR, name + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
        }
        System.out.println("shot: " + name + " " + b.getWidth() + "x" + b.getHeight());
    }

    /** Отрисовать view шириной экрана (или своей), на фоне bg. */
    private static void shot(View v, String name, int width, int bg, int pad) throws Exception {
        v.measure(width > 0 ? View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
                        : View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        v.layout(0, 0, v.getMeasuredWidth(), v.getMeasuredHeight());
        Bitmap b = Bitmap.createBitmap(v.getMeasuredWidth() + pad * 2, v.getMeasuredHeight() + pad * 2, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(bg);
        c.translate(pad, pad);
        v.draw(c);
        savePng(b, name);
    }

    private static void set(Class<?> cl, String field, Object value) throws Exception {
        Field f = cl.getDeclaredField(field);
        f.setAccessible(true);
        f.set(null, value);
    }

    private static void idle(long ms) {
        ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS);
    }

    private static void simulateCall(boolean on) throws Exception {
        Class<?> hook = Class.forName("com.dcr.hook.DcrAudioHook");
        long now = on ? System.nanoTime() + 3_600_000_000_000L : 0L;
        set(hook, "lastRemoteVoiceNs", now);
        set(hook, "lastRemoteAnyNs", now);
        set(hook, "lastMicNs", now);
        set(hook, "remoteLevel", on ? 0.2f : 0f);
        set(hook, "micLevel", 0f);
        set(hook, "lastRemoteSr", 48000);
        Method g = Class.forName("com.dcr.hook.DcrRecorderEngine").getDeclaredMethod("get");
        g.setAccessible(true);
        Object eng = g.invoke(null);
        Field cs = eng.getClass().getDeclaredField("callStartMs");
        cs.setAccessible(true);
        cs.setLong(eng, on ? SystemClock.elapsedRealtime() - 754_000L : 0L);
        if (on) seedReplay(eng);
    }

    /** Наполняет «Откат» фейковой волной, чтобы таймлайн был виден на скриншоте. */
    private static void seedReplay(Object eng) throws Exception {
        Field lvF = eng.getClass().getDeclaredField("levels");
        lvF.setAccessible(true);
        Object track = lvF.get(eng);
        Field secF = track.getClass().getDeclaredField("sec");
        secF.setAccessible(true);
        byte[] sec = (byte[]) secF.get(track);
        int total = 300;
        for (int i = 0; i < total && i < sec.length; i++) {
            double v = 0.18 + 0.7 * Math.abs(Math.sin(i * 0.21)) * Math.abs(Math.cos(i * 0.07));
            sec[i] = (byte) Math.round(Math.min(1, v) * 255);
        }
        Field totF = track.getClass().getDeclaredField("total");
        totF.setAccessible(true);
        totF.setLong(track, total);
        Field rr = eng.getClass().getDeclaredField("replayRecording");
        rr.setAccessible(true);
        rr.setBoolean(eng, true);
        Field av = eng.getClass().getDeclaredField("replayAvailableUs");
        av.setAccessible(true);
        av.setLong(eng, total * 1_000_000L);
    }

    private static Dialog openSheet(Activity a, int tab) throws Exception {
        Class<?> sheet = Class.forName("com.dcr.hook.DcrSheet");
        set(sheet, "lastTab", tab);
        set(sheet, "openMain", null);
        Method show = sheet.getDeclaredMethod("show", Activity.class);
        show.setAccessible(true);
        show.invoke(null, a);
        idle(1500);
        Field om = sheet.getDeclaredField("openMain");
        om.setAccessible(true);
        return (Dialog) om.get(null);
    }

    /** Весь экран ровно как на телефоне: окно диалога в размер дисплея (ловит растянутые элементы). */
    private static void screen(Dialog d, String name) throws Exception {
        View sheet = d.getWindow().getDecorView().findViewWithTag("dcr_sheet");
        sheet.animate().cancel();
        sheet.setTranslationY(0);
        sheet.setVisibility(View.VISIBLE);
        View root = (View) sheet.getParent();
        android.util.DisplayMetrics dm = root.getResources().getDisplayMetrics();
        root.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, dm.widthPixels, dm.heightPixels);
        Bitmap b = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(0xFF313338);
        root.draw(c);
        savePng(b, name);
    }

    private static void shootSheet(Dialog d, String name) throws Exception {
        screen(d, name);
        View sheet = d.getWindow().getDecorView().findViewWithTag("dcr_sheet");
        int w = sheet.getResources().getDisplayMetrics().widthPixels;
        // всё содержимое вкладки целиком (без ограничения высоты прокрутки)
        ViewGroup scroll = (ViewGroup) sheet.getClass().getClassLoader()
                .loadClass("com.dcr.hook.DcrSheet$DragScroll").cast(findScroll(sheet));
        View body = scroll.getChildAt(0);
        scroll.removeView(body);
        android.widget.FrameLayout holder = new android.widget.FrameLayout(sheet.getContext());
        holder.setBackgroundColor(0xFF08080A);
        int p = (int) (16 * sheet.getResources().getDisplayMetrics().density);
        holder.setPadding(p, p, p, p);
        holder.addView(body);
        shot(holder, name + "_full", w, 0xFF08080A, 0);
    }

    private static View findScroll(View v) {
        if (v.getClass().getName().endsWith("DragScroll")) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findScroll(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    private static Object call(String cls, String m, Class<?>[] sig, Object... args) throws Exception {
        Method mm = Class.forName(cls).getDeclaredMethod(m, sig);
        mm.setAccessible(true);
        return mm.invoke(null, args);
    }

    /** Подсовываем gateway-события, как будто Discord подключился: войс, скрытый канал, удалённые/изменённые. */
    private static void fakeGateway(Activity a) throws Exception {
        String gw = "com.dcr.hook.DcrGateway";
        call(gw, "init", new Class<?>[]{Context.class}, a);
        Class<?>[] sig = {Object.class, double.class, String.class};
        String me = "100", gid = "500";
        String ready = "{\"t\":\"READY\",\"s\":1,\"op\":0,\"d\":{\"user\":{\"id\":\"" + me + "\",\"username\":\"klounnii\"},"
                + "\"users\":[{\"id\":\"101\",\"username\":\"mrkot\",\"global_name\":\"Кот\"},{\"id\":\"102\",\"username\":\"zxc\",\"global_name\":\"Лёха\"},"
                + "{\"id\":\"103\",\"username\":\"anya\",\"global_name\":\"Аня\"}],"
                + "\"guilds\":[{\"id\":\"" + gid + "\",\"name\":\"Наш сервер\",\"owner_id\":\"999\",\"roles\":[{\"id\":\"" + gid + "\",\"permissions\":\"1049600\"}],"
                + "\"channels\":[{\"id\":\"600\",\"type\":2,\"name\":\"Общий войс\",\"guild_id\":\"" + gid + "\"},"
                + "{\"id\":\"601\",\"type\":0,\"name\":\"админка\",\"topic\":\"только для своих\",\"permission_overwrites\":[{\"id\":\"" + gid + "\",\"type\":0,\"allow\":\"0\",\"deny\":\"1024\"}]},"
                + "{\"id\":\"602\",\"type\":2,\"name\":\"Приват\",\"permission_overwrites\":[{\"id\":\"" + gid + "\",\"type\":0,\"allow\":\"0\",\"deny\":\"1024\"}]},"
                + "{\"id\":\"603\",\"type\":0,\"name\":\"чат\"}],"
                + "\"voice_states\":[{\"user_id\":\"" + me + "\",\"channel_id\":\"600\",\"self_mute\":false},"
                + "{\"user_id\":\"101\",\"channel_id\":\"600\",\"self_mute\":true},{\"user_id\":\"102\",\"channel_id\":\"600\",\"self_stream\":true},"
                + "{\"user_id\":\"103\",\"channel_id\":\"602\"}]}],"
                + "\"merged_members\":[[{\"user_id\":\"" + me + "\",\"roles\":[]}]],"
                + "\"presences\":[{\"user\":{\"id\":\"101\"},\"client_status\":{\"desktop\":\"online\"}},"
                + "{\"user\":{\"id\":\"102\"},\"client_status\":{\"mobile\":\"online\"}},{\"user\":{\"id\":\"103\"},\"client_status\":{\"web\":\"online\"}}]}}";
        Object readyOut = call(gw, "onIncoming", sig, null, 1.0, ready);
        System.out.println("reveal: " + (readyOut != null && ((String) readyOut).contains("🔒 админка")));
        if (readyOut == null || !((String) readyOut).contains("🔒 Приват")) throw new AssertionError("скрытые каналы не открыты в READY");
        String au = "\"author\":{\"id\":\"101\",\"username\":\"mrkot\",\"global_name\":\"Кот\"}";
        call(gw, "onIncoming", sig, null, 1.0, "{\"t\":\"MESSAGE_CREATE\",\"op\":0,\"d\":{\"id\":\"700\",\"channel_id\":\"603\",\"guild_id\":\"" + gid + "\"," + au + ",\"content\":\"завтра в 8 заходим\"}}");
        call(gw, "onIncoming", sig, null, 1.0, "{\"t\":\"MESSAGE_UPDATE\",\"op\":0,\"d\":{\"id\":\"700\",\"channel_id\":\"603\",\"guild_id\":\"" + gid + "\"," + au + ",\"content\":\"завтра в 9 заходим\",\"edited_timestamp\":\"2026-12-11T10:00:00Z\"}}");
        call(gw, "onIncoming", sig, null, 1.0, "{\"t\":\"MESSAGE_CREATE\",\"op\":0,\"d\":{\"id\":\"701\",\"channel_id\":\"603\",\"guild_id\":\"" + gid + "\"," + au + ",\"content\":\"ой это не сюда\"}}");
        call(gw, "onIncoming", sig, null, 1.0, "{\"t\":\"MESSAGE_DELETE\",\"op\":0,\"d\":{\"id\":\"701\",\"channel_id\":\"603\",\"guild_id\":\"" + gid + "\"}}");
        String page = "[{\"id\":\"702\",\"channel_id\":\"603\",\"type\":0,\"content\":\"ок\"," + au + ",\"timestamp\":\"2026-12-11T10:00:00Z\",\"edited_timestamp\":null},"
                + "{\"id\":\"700\",\"channel_id\":\"603\",\"type\":0,\"content\":\"завтра в 9 заходим\"," + au + ",\"timestamp\":\"2026-12-11T09:00:00Z\",\"edited_timestamp\":\"2026-12-11T10:00:00Z\"}]";
        Object restOut = call(gw, "onMessagesPage", new Class<?>[]{String.class, String.class},
                "https://discord.com/api/v9/channels/603/messages?limit=50", page);
        System.out.println("rest page: " + restOut);
        if (restOut == null || !((String) restOut).contains("🗑️ удалено\\nой это не сюда") || !((String) restOut).contains("✏️ было"))
            throw new AssertionError("удалённое не вернулось в историю канала");
        Thread.sleep(1500);
        idle(1000);
    }

    private static void shootLatest(String name, String cls, String method, Activity a) throws Exception {
        call(cls, method, new Class<?>[]{Activity.class}, a);
        idle(1500);
        Dialog d = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        shootSheet(d, name);
        d.dismiss();
        idle(500);
    }

    private static Field field(String cl, String name) throws Exception {
        Field f = Class.forName(cl).getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @Test
    public void shots() throws Exception {
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        call("com.dcr.hook.DcrPrefs", "init", new Class<?>[]{Context.class}, a.getApplication());
        String[] names = {"1_record", "2_voice", "3_sounds", "4_more"};
        for (int t = 0; t < 4; t++) {
            Dialog d = openSheet(a, t);
            shootSheet(d, names[t]);
            d.dismiss();
            idle(500);
        }
        simulateCall(true);
        fakeGateway(a);
        Dialog d = openSheet(a, 0);
        shootSheet(d, "1_record_in_call");
        d.dismiss();
        idle(500);
        d = openSheet(a, 3);
        shootSheet(d, "4_more_connected");
        d.dismiss();
        idle(500);
        String sc = "com.dcr.hook.DcrScreens";
        shootLatest("8_messages", sc, "showMessageLog", a);
        shootLatest("9_hidden", sc, "showHidden", a);
        shootLatest("10_activity", sc, "showActivity", a);
        shootLatest("11_diagnostics", sc, "showDiagnostics", a);

        // шторка «Сохранено»
        Class<?> itemCl = Class.forName("com.dcr.hook.DcrRecordingStore$Item");
        java.lang.reflect.Constructor<?> ctor = itemCl.getDeclaredConstructor();
        ctor.setAccessible(true);
        Object item = ctor.newInstance();
        for (String[] kv : new String[][]{{"name", "Replay_20261211_143000.mp4"}, {"mime", "video/mp4"}}) {
            Field fl = itemCl.getDeclaredField(kv[0]);
            fl.setAccessible(true);
            fl.set(item, kv[1]);
        }
        Field size = itemCl.getDeclaredField("size");
        size.setAccessible(true);
        size.setLong(item, 48L * 1024 * 1024);
        Method saved = Class.forName("com.dcr.hook.DcrSheet").getDeclaredMethod("showSaved", Activity.class, itemCl);
        saved.setAccessible(true);
        saved.invoke(null, a, item);
        idle(1500);
        Dialog sd = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        View sv = sd.getWindow().getDecorView().findViewWithTag("dcr_sheet");
        sv.setTranslationY(0);
        sv.setVisibility(View.VISIBLE);
        shot(sv, "7_saved", sv.getResources().getDisplayMetrics().widthPixels, 0xFF000000, 0);
        sd.dismiss();
        idle(500);

        Class<?> ov = Class.forName("com.dcr.hook.DcrOverlay");
        Method pill = ov.getDeclaredMethod("makePillPreview", Context.class, int.class);
        pill.setAccessible(true);
        String[] st = {"idle", "recording", "voicefx", "replay"};
        for (int s = 0; s < 4; s++) {
            View b = (View) pill.invoke(null, a, s);
            idle(600);
            shot(b, "5_button_" + st[s], 0, 0xFF313338, 24);
        }

        Class<?> vw = Class.forName("com.dcr.hook.DcrVoiceWindow");
        Method build = vw.getDeclaredMethod("buildView", Context.class);
        build.setAccessible(true);
        View win = (View) build.invoke(null, a);
        Method upd = vw.getDeclaredMethod("update");
        upd.setAccessible(true);
        upd.invoke(null);
        shot(win, "6_voice_window", 0, 0xFF1E1F22, 0);

        // кадр записи «как на ПК»
        Class<?> cc = Class.forName("com.dcr.hook.DcrCallCanvas");
        java.lang.reflect.Constructor<?> ck = cc.getDeclaredConstructor();
        ck.setAccessible(true);
        Object canvas = ck.newInstance();
        Method dr = cc.getDeclaredMethod("draw", Canvas.class, float.class, float.class, boolean.class);
        dr.setAccessible(true);
        Bitmap fr = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888);
        dr.invoke(canvas, new Canvas(fr), 1280f, 720f, true);
        savePng(fr, "12_call_frame");

        // идёт запись
        Method eg = Class.forName("com.dcr.hook.DcrRecorderEngine").getDeclaredMethod("get");
        eg.setAccessible(true);
        Object eng = eg.invoke(null);
        Field mode = eng.getClass().getDeclaredField("mode"), st0 = eng.getClass().getDeclaredField("startElapsedMs");
        mode.setAccessible(true);
        st0.setAccessible(true);
        st0.setLong(eng, SystemClock.elapsedRealtime() - 192_000L);
        mode.setInt(eng, 2);
        d = openSheet(a, 0);
        shootSheet(d, "1_record_recording");
        d.dismiss();
        idle(500);
        mode.setInt(eng, 0);

        // звуки: файлы, папка, избранное
        Method lc = ov.getDeclaredMethod("soundpadDir", Context.class);
        lc.setAccessible(true);
        File dir = (File) lc.invoke(null, a);
        for (String n : new String[]{"Бананы.mp3", "Радиация.wav", "Вжух.ogg", "Смех.mp3", "Аплодисменты.m4a"}) {
            try (FileOutputStream o = new FileOutputStream(new File(dir, n))) {
                o.write(new byte[300_000]);
            }
        }
        String ds = "com.dcr.hook.DcrSounds";
        String fid = (String) call(ds, "createFolder", new Class<?>[]{String.class}, "Мемы");
        for (String n : new String[]{"Бананы.mp3", "Вжух.ogg"}) call(ds, "setInFolder", new Class<?>[]{String.class, String.class, boolean.class}, fid, n, true);
        call(ds, "set", new Class<?>[]{String.class, String.class, Object.class}, "Бананы.mp3", "fav", true);
        call(ds, "set", new Class<?>[]{String.class, String.class, Object.class}, "Смех.mp3", "loop", true);
        d = openSheet(a, 2);
        shootSheet(d, "3_sounds_filled");
        d.dismiss();
        idle(500);
        shootLatest("13_sounds_all", "com.dcr.hook.DcrSoundsUi", "showAll", a);
        call("com.dcr.hook.DcrSoundsUi", "settings", new Class<?>[]{Activity.class, File.class}, a, new File(dir, "Бананы.mp3"));
        idle(1500);
        d = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        shootSheet(d, "14_sound_settings");
        d.dismiss();
        idle(500);
        View card = (View) call("com.dcr.hook.DcrSoundDot", "buildCard", new Class<?>[]{Activity.class}, a);
        shot(card, "15_sound_dot_card", (int) (264 * a.getResources().getDisplayMetrics().density), 0xFF313338, 24);
        shootLatest("16_female_tuning", "com.dcr.hook.DcrTabs", "showTuning", a);

        // ИИ голоса: не скачано → скачивается → включён голос
        String ai = "com.dcr.hook.DcrAiVoice";
        shootLatest("20_ai_missing", "com.dcr.hook.DcrAiUi", "show", a);
        field(ai, "state").setInt(null, 1);
        field(ai, "got").setLong(null, 47L << 20);
        field(ai, "pending").setInt(null, 7);
        shootLatest("21_ai_downloading", "com.dcr.hook.DcrAiUi", "show", a);
        field(ai, "state").setInt(null, 3);
        field(ai, "pending").setInt(null, -1);
        field(ai, "voice").setInt(null, 7);
        field(ai, "on").setBoolean(null, true);
        call("com.dcr.hook.DcrAiUi", "show", new Class<?>[]{Activity.class}, a);
        idle(1500);
        d = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        java.util.ArrayList<View> named = new java.util.ArrayList<>();
        d.getWindow().getDecorView().findViewsWithText(named, "Нежная", View.FIND_VIEWS_WITH_TEXT);
        org.junit.Assert.assertTrue("плитки голосов пустые", named.size() >= 2);   // строка состояния и сама плитка
        shootSheet(d, "22_ai_on");
        d.dismiss();
        idle(500);
        d = openSheet(a, 1);
        shootSheet(d, "2_voice_ai");
        d.dismiss();
        idle(500);
        field(ai, "on").setBoolean(null, false);
        field(ai, "state").setInt(null, 0);

        // статистика
        Object room = call("com.dcr.hook.DcrGateway", "voiceRoom", new Class<?>[0]);
        for (int i = 0; i < 7; i++) {
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.add(java.util.Calendar.DAY_OF_YEAR, -i);
            call("com.dcr.hook.DcrVoiceStats", "add", new Class<?>[]{room.getClass(), double.class, String.class}, room,
                    1800.0 * (1 + (i * 5) % 4), new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(cal.getTime()));
        }
        shootLatest("17_voice_stats", "com.dcr.hook.DcrVoiceStats", "showScreen", a);
        shootLatest("18_recordings", "com.dcr.hook.DcrSheet", "showRecordings", a);
        View ban = (View) call("com.dcr.hook.DcrBanner", "build", new Class<?>[]{Context.class, int.class, int.class, String.class, String.class, String.class, Runnable.class},
                a, 17, 0xFFE5484D, "Кот удалил сообщение", "ой это не сюда\nНаш сервер · #чат", null, null);
        shot(ban, "19_banner", (int) (369 * a.getResources().getDisplayMetrics().density), 0xFF313338, 24);
        simulateCall(false);
    }
}

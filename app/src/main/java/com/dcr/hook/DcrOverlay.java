package com.dcr.hook;

import android.app.Activity;
import android.app.Application;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.res.TypedArray;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.dcr.core.DcrVoiceFx;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Порт DCROverlayUI.m: плавающая перетаскиваемая кнопка «● REC» поверх Discord и все меню —
 * запись, войсмод, саундпад, сохранённые записи. UI собран кодом на стандартных ресурсах Android,
 * поэтому работает внутри чужого APK (LSPatch) без ресурсов модуля.
 */
public final class DcrOverlay {
    private DcrOverlay() {}

    static final int REQ_PICK_AUDIO = 0x4DC5;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<Activity, LogoButton> pills = new WeakHashMap<>();
    private static WeakReference<Activity> current = new WeakReference<>(null);
    private static WeakReference<Activity> resumed = new WeakReference<>(null);
    private static int startedCount;
    private static Application application;
    private static boolean refresherRunning;

    /* ============================ жизненный цикл ============================ */

    static synchronized void init(Application app) {
        if (application != null || app == null) return;
        application = app;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { startedCount++; }
            @Override public void onActivityResumed(Activity a) {
                current = new WeakReference<>(a);
                resumed = new WeakReference<>(a);
                // только свои экраны Discord: на выборе и обрезке фото, входе через браузер и т. п. кнопка мешает
                if (a.getClass().getName().startsWith("com.discord.")) attachPill(a);
            }
            @Override public void onActivityPaused(Activity a) {
                if (resumed.get() == a) resumed = new WeakReference<>(null);
                DcrBanner.ownerGone(a);
                DcrSoundDot.ownerGone(a);
            }
            @Override public void onActivityStopped(Activity a) { startedCount = Math.max(0, startedCount - 1); }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) {
                detachPill(a);
                DcrSheet.forget(a);
                if (current.get() == a) current = new WeakReference<>(null);
            }
        });
        DcrPrefs.init(app);
        DcrCrash.init(app);
        DcrRecorderEngine.get().init(app);
        DcrVoiceWindow.init(app);
        DcrGateway.init(app);
        startWatchers();
        DcrLog.i("overlay initialized for " + app.getPackageName());
        DcrSelfTest.start(app);
    }

    static Activity currentActivity() {
        Activity a = current.get();
        return (a == null || a.isFinishing()) ? null : a;
    }

    /** Активити Discord на экране прямо сейчас (null — Discord свёрнут). */
    static Activity resumedActivity() {
        Activity a = resumed.get();
        return (a == null || a.isFinishing()) ? null : a;
    }

    static boolean isAppInForeground() {
        return startedCount > 0;
    }

    /* ============================ плавающая кнопка-логотип ============================ */

    private static int dp(Context c, float v) {
        return DcrUi.dp(c, v);
    }

    /** Кнопка как на iPhone: чёрный круг 46 с «дышащим» логотипом; во время записи краснеет и растягивается с таймером. */
    static final class LogoButton extends FrameLayout {
        final LinearLayout body;
        final DcrUi.IconView logo;
        final View dot;
        final TextView time, fx;
        DcrDrag drag;
        private android.animation.ObjectAnimator pulse;
        private int state = -1;

        LogoButton(Context c) {
            super(c);
            setClipChildren(false);
            setClipToPadding(false);
            int pad = dp(c, 5);
            setPadding(pad, pad, pad, pad);
            body = new LinearLayout(c);
            body.setGravity(Gravity.CENTER_VERTICAL);
            body.setMinimumWidth(dp(c, 46));
            body.setElevation(dp(c, 5));
            addView(body, new LayoutParams(-2, dp(c, 46)));

            FrameLayout face = new FrameLayout(c);
            face.setClipChildren(false);
            logo = new DcrUi.IconView(c, DcrUi.IconView.LOGO, Color.WHITE);
            face.addView(logo, new LayoutParams(dp(c, 34), dp(c, 34), Gravity.CENTER));
            DcrSheet.breathe(logo, 0.96f, 1.04f, 1800);
            dot = new View(c);
            dot.setBackground(DcrUi.roundStroke(DcrUi.RED, dp(c, 7.5f), dp(c, 2), 0xFF101014));
            dot.setVisibility(GONE);
            LayoutParams dl = new LayoutParams(dp(c, 15), dp(c, 15), Gravity.TOP | Gravity.START);
            dl.setMargins(dp(c, 28), dp(c, 3), 0, 0);
            face.addView(dot, dl);
            body.addView(face, new LinearLayout.LayoutParams(dp(c, 46), dp(c, 46)));
            time = DcrUi.mono(DcrUi.text(c, "", 15, Color.WHITE, true));
            time.setPadding(0, 0, dp(c, 14), 0);
            time.setVisibility(GONE);
            body.addView(time);

            fx = DcrUi.text(c, "FX", 9, Color.WHITE, true);
            fx.setTypeface(DcrUi.heavy());
            fx.setGravity(Gravity.CENTER);
            fx.setIncludeFontPadding(false);
            fx.setBackground(DcrUi.round(DcrUi.PURPLE, dp(c, 7)));
            fx.setElevation(dp(c, 6));
            fx.setVisibility(GONE);
            LayoutParams fl = new LayoutParams(dp(c, 24), dp(c, 14), Gravity.TOP | Gravity.END);
            fl.setMargins(0, -dp(c, 2), -dp(c, 3), 0);
            addView(fx, fl);
        }

        /** 0 — ждёт, 1 — запись, 2 — войсмод, 3 — откат пишется. */
        void setState(int s, String timeText) { setState(s == 1, s == 2, timeText); }

        void setState(boolean rec, boolean mod, String timeText) {
            if (rec && !timeText.contentEquals(time.getText())) time.setText(timeText);
            int s = (rec ? 1 : 0) + (mod ? 2 : 0);
            if (s == state) return;
            boolean first = state < 0;
            state = s;
            Context c = getContext();
            body.setBackground(DcrUi.roundStroke(rec ? 0xDB3A1619 : 0xCC101014, dp(c, 23), dp(c, 1), 0x1FFFFFFF));
            show(dot, rec);
            show(fx, mod);
            time.setVisibility(rec ? VISIBLE : GONE);
            if (rec) {
                if (pulse == null) {
                    pulse = android.animation.ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.3f);
                    pulse.setDuration(800);
                    pulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                    pulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
                    pulse.setInterpolator(DcrUi.EASE);
                }
                pulse.start();
            } else if (pulse != null) {
                pulse.cancel();
            }
            if (!first) wiggle();
        }

        /** Лёгкое покачивание, когда состояние сменилось. */
        void wiggle() {
            android.animation.ObjectAnimator w = android.animation.ObjectAnimator.ofFloat(logo, View.ROTATION, 0f, -12f, 10f, -6f, 3f, 0f);
            w.setDuration(520);
            w.start();
        }

        private static void show(View v, boolean on) {
            if ((v.getVisibility() == VISIBLE) == on) return;
            v.setVisibility(on ? VISIBLE : GONE);
            if (!on) return;
            v.setScaleX(0.4f);
            v.setScaleY(0.4f);
            v.animate().scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(new android.view.animation.OvershootInterpolator(2f)).start();
        }
    }

    /** Для превью-скриншотов: кнопка в заданном состоянии. */
    static View makePillPreview(Context c, int state) {
        LogoButton b = new LogoButton(c);
        b.setState(state, "03:12");
        for (View v : new View[]{b.dot, b.fx}) {
            v.animate().cancel();
            v.setAlpha(1f);
            v.setScaleX(1f);
            v.setScaleY(1f);
        }
        return b;
    }

    /** Экран Discord, на котором сейчас стоит кнопка (null — такого нет). */
    static Activity pillActivity() {
        Activity a = resumedActivity();
        return a != null && pills.containsKey(a) ? a : null;
    }

    private static void attachPill(Activity a) {
        if (pills.containsKey(a)) {
            refreshPills();
            return;
        }
        View decor = a.getWindow().getDecorView();
        decor.post(() -> {
            if (a.isFinishing() || pills.containsKey(a)) return;
            try {
                LogoButton pill = new LogoButton(a);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.windowAnimations = 0;
                lp.setTitle("DCRPill");

                pill.drag = new DcrDrag(a, lp, pill.body, "pill", 140, false, () -> DcrSheet.show(a), DcrOverlay::quickSave);
                pill.setOnTouchListener(pill.drag);
                pill.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                    if (r - l != or - ol) pill.post(() -> pill.drag.keepEdge(pill));
                });
                a.getWindowManager().addView(pill, lp);
                pills.put(a, pill);
                pill.setAlpha(0f);
                pill.setScaleX(0.7f);
                pill.setScaleY(0.7f);
                pill.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(DcrUi.EASE_OUT).start();
                refreshPills();
                startRefresher();
            } catch (Throwable t) {
                DcrLog.e("attachPill", t);
            }
        });
    }

    private static void detachPill(Activity a) {
        LogoButton p = pills.remove(a);
        if (p == null) return;
        try {
            a.getWindowManager().removeViewImmediate(p);
        } catch (Throwable ignored) {
            // окно уже снято системой
        }
    }

    /** Удержание кнопки: откат сохраняется сразу, без меню. */
    private static void quickSave() {
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        if (!DcrPrefs.replayEnabled()) {
            DcrBanner.show(DcrUi.IconView.HISTORY, DcrUi.YELLOW, "Откат выключен", "Включи его во вкладке «Ещё»");
            return;
        }
        if (eng.isReplaySaving()) return;
        if (eng.replayAvailableSec() < 1) {
            DcrBanner.show(DcrUi.IconView.HISTORY, DcrUi.YELLOW, "Пока нечего сохранять", "Откат пишется, когда ты в войсе");
            return;
        }
        int len = DcrPrefs.replayLengthSec();
        long av = eng.replayAvailableSec();
        DcrBanner.show(DcrUi.IconView.HISTORY, DcrUi.YELLOW, "Сохраняю откат…", len <= 0 || len >= av
                ? "весь звонок · " + DcrSheet.mmss(av) : "последние " + DcrTabs.shortSpan(len));
        eng.saveReplay(len, 0, (item, err) -> {
            if (err != null) DcrBanner.show(DcrUi.IconView.HISTORY, DcrUi.RED, "Откат не сохранился", err);
            else DcrBanner.show(DcrUi.IconView.CHECK, DcrUi.GREEN, "Откат сохранён", item.name, "Смотреть", () -> {
                Activity a = resumedActivity();
                if (a != null) DcrViewer.open(a, item, null);
            });
        });
    }

    private static void startRefresher() {
        if (refresherRunning) return;
        refresherRunning = true;
        main.post(new Runnable() {
            @Override
            public void run() {
                refreshPills();
                if (pills.isEmpty()) {
                    refresherRunning = false;
                    return;
                }
                main.postDelayed(this, 500);
            }
        });
    }

    static void refreshPills() {
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        boolean rec = eng.isRecording(), mod = DcrAudioHook.getVoiceFxPreset() != DcrVoiceFx.PRESET_OFF || DcrAiVoice.isOn();
        String time = rec ? DcrSheet.mmss(eng.elapsedSeconds()) : "";
        for (LogoButton p : pills.values()) if (p != null) p.setState(rec, mod, time);
        DcrSoundDot.sync();
    }

    /** Фоновые дела звонка: звук входа/выхода, статистика, автопросмотр демок. */
    private static void startWatchers() {
        main.post(new Runnable() {
            private int n;

            @Override
            public void run() {
                try {
                    long now = android.os.SystemClock.elapsedRealtime();
                    DcrJoinSound.tick(now);
                    if (n % 2 == 0) DcrAutoWatch.tick(now);
                    if (n++ % 10 == 0) DcrVoiceStats.tick(now);
                } catch (Throwable t) {
                    DcrLog.e("watchers", t);
                }
                main.postDelayed(this, 400);
            }
        });
    }

    private static void toast(Context c, String msg) {
        Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
    }

    /* ================================== саундпад ================================== */

    static File soundpadDir(Context c) {
        File dir = new File(c.getFilesDir(), "DiscordSoundpad");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    static List<File> listClips(Context c) {
        File[] files = soundpadDir(c).listFiles();
        List<File> out = new ArrayList<>();
        if (files != null) {
            for (File f : files) if (f.isFile() && !f.getName().startsWith(".")) out.add(f);
        }
        out.sort((x, y) -> x.getName().compareToIgnoreCase(y.getName()));
        return out;
    }

    static void pickAudio(Activity a) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            a.startActivityForResult(i, REQ_PICK_AUDIO);
        } catch (ActivityNotFoundException e) {
            Intent g = new Intent(Intent.ACTION_GET_CONTENT);
            g.addCategory(Intent.CATEGORY_OPENABLE);
            g.setType("audio/*");
            g.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            try {
                a.startActivityForResult(Intent.createChooser(g, "Выбери звуки"), REQ_PICK_AUDIO);
            } catch (Throwable t) {
                toast(a, "Нет приложения для выбора файлов");
            }
        }
    }

    /** Вызывается из хука Activity.dispatchActivityResult для нашего requestCode. */
    static void handlePickResult(Activity a, int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) uris.add(u);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            int ok = 0;
            List<String> names = new ArrayList<>();
            for (Uri u : uris) {
                String name = displayName(app, u);
                File dst = new File(soundpadDir(app), name);
                try (InputStream in = app.getContentResolver().openInputStream(u);
                     OutputStream out = new FileOutputStream(dst)) {
                    if (in == null) continue;
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    ok++;
                    names.add(name);
                } catch (Throwable t) {
                    DcrLog.e("import sound", t);
                    //noinspection ResultOfMethodCallIgnored
                    dst.delete();
                }
            }
            final int added = ok;
            main.post(() -> {
                String folder = DcrSounds.selected(DcrSounds.PANEL_FOLDER);
                if (folder != null) for (String n : names) DcrSounds.setInFolder(folder, n, true);
                DcrBanner.show(DcrUi.IconView.NOTE, DcrUi.PURPLE, "Добавлено звуков: " + added, null);
                DcrSheet.onSoundsChanged();
            });
        }, "dcr-import").start();
    }

    private static String displayName(Context c, Uri u) {
        String name = null;
        try (Cursor cur = c.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) name = cur.getString(0);
        } catch (Throwable ignored) {
            // имя не обязательно
        }
        if (name == null || name.trim().isEmpty()) name = "sound_" + System.currentTimeMillis();
        return name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }
}

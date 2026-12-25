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
    private static int pillX = -1;
    private static int pillY = -1;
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
            }
            @Override public void onActivityStopped(Activity a) { startedCount = Math.max(0, startedCount - 1); }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) {
                detachPill(a);
                if (current.get() == a) current = new WeakReference<>(null);
            }
        });
        DcrPrefs.init(app);
        DcrCrash.init(app);
        DcrRecorderEngine.get().init(app);
        DcrVoiceWindow.init(app);
        DcrGateway.init(app);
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

    /** Кнопка как на iPhone: чёрная скруглённая плитка с логотипом; во время записи — красное кольцо и таймер. */
    static final class LogoButton extends LinearLayout {
        final FrameLayout tile;
        final View ring;
        final View dot;
        final TextView time;
        private android.animation.ObjectAnimator pulse;
        private int state = -1;

        LogoButton(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
            setClipChildren(false);
            setClipToPadding(false);
            int pad = dp(c, 6);
            setPadding(pad, pad, pad, pad);

            FrameLayout holder = new FrameLayout(c);
            holder.setClipChildren(false);
            ring = new View(c);
            ring.setBackground(DcrUi.roundStroke(Color.TRANSPARENT, dp(c, 19), dp(c, 2.5f), DcrUi.RED));
            ring.setAlpha(0f);
            holder.addView(ring, new FrameLayout.LayoutParams(dp(c, 60), dp(c, 60), Gravity.CENTER));

            tile = new FrameLayout(c);
            tile.setBackground(DcrUi.roundStroke(0xFF0B0B0D, dp(c, 15), dp(c, 1), 0x2EFFFFFF));
            tile.setElevation(dp(c, 10));
            DcrUi.IconView logo = new DcrUi.IconView(c, DcrUi.IconView.LOGO, Color.WHITE);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -1);
            int m = dp(c, 11);
            lp.setMargins(m, m, m, m);
            tile.addView(logo, lp);
            holder.addView(tile, new FrameLayout.LayoutParams(dp(c, 52), dp(c, 52), Gravity.CENTER));

            dot = new View(c);
            dot.setBackground(DcrUi.roundStroke(DcrUi.RED, dp(c, 7), dp(c, 2), 0xFF0B0B0D));
            dot.setElevation(dp(c, 11));
            dot.setVisibility(GONE);
            FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dp(c, 14), dp(c, 14), Gravity.TOP | Gravity.END);
            holder.addView(dot, dotLp);
            addView(holder, new LinearLayout.LayoutParams(dp(c, 60), dp(c, 60)));

            time = DcrUi.text(c, "", 11, Color.WHITE, true);
            time.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            time.setGravity(Gravity.CENTER);
            time.setPadding(dp(c, 7), dp(c, 3), dp(c, 7), dp(c, 3));
            time.setBackground(DcrUi.round(DcrUi.RED, dp(c, 9)));
            time.setElevation(dp(c, 10));
            time.setVisibility(GONE);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-2, -2);
            tp.topMargin = dp(c, 2);
            addView(time, tp);
        }

        /** 0 — ждёт, 1 — запись, 2 — войсмод, 3 — откат пишется. */
        void setState(int s, String timeText) {
            if (s == 1) {
                if (!timeText.contentEquals(time.getText())) time.setText(timeText);
            }
            if (s == state) return;
            state = s;
            int dotColor = s == 1 ? DcrUi.RED : s == 2 ? DcrUi.BLURPLE : DcrUi.YELLOW;
            if (s == 0) {
                fadeOut(dot);
            } else {
                ((GradientDrawable) dot.getBackground()).setColor(dotColor);
                fadeIn(dot);
            }
            ring.animate().alpha(s == 1 ? 1f : 0f).setDuration(260).setInterpolator(DcrUi.EASE).start();
            if (s == 1) {
                fadeIn(time);
                if (pulse == null) {
                    pulse = android.animation.ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.25f);
                    pulse.setDuration(800);
                    pulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                    pulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
                    pulse.setInterpolator(DcrUi.EASE);
                }
                pulse.start();
            } else {
                fadeOut(time);
                if (pulse != null) pulse.cancel();
                dot.setAlpha(1f);
            }
        }

        private static void fadeIn(View v) {
            if (v.getVisibility() == VISIBLE) return;
            v.setVisibility(VISIBLE);
            v.setAlpha(0f);
            v.setScaleX(0.6f);
            v.setScaleY(0.6f);
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(DcrUi.EASE_OUT).start();
        }

        private static void fadeOut(View v) {
            if (v.getVisibility() != VISIBLE) return;
            v.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(200).setInterpolator(DcrUi.EASE_IN)
                    .withEndAction(() -> v.setVisibility(GONE)).start();
        }
    }

    /** Для превью-скриншотов: кнопка в заданном состоянии. */
    static View makePillPreview(Context c, int state) {
        LogoButton b = new LogoButton(c);
        b.setState(state, "03:12");
        b.dot.setAlpha(1f);
        b.dot.setScaleX(1f);
        b.dot.setScaleY(1f);
        b.time.setAlpha(1f);
        b.time.setScaleX(1f);
        b.time.setScaleY(1f);
        b.ring.setAlpha(state == 1 ? 1f : 0f);
        return b;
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
                lp.x = pillX >= 0 ? pillX : dp(a, 8);
                lp.y = pillY >= 0 ? pillY : dp(a, 140);
                lp.windowAnimations = 0;
                lp.setTitle("DCRPill");

                pill.setOnTouchListener(new PillTouch(a, lp));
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

    /** Перетаскивание как у AssistiveTouch: кнопка идёт за пальцем, отпустил — плавно прилипает к краю. */
    private static final class PillTouch implements View.OnTouchListener {
        private final Activity activity;
        private final WindowManager.LayoutParams lp;
        private final int slop;
        private float downX, downY;
        private int startX, startY;
        private boolean dragging;
        private android.view.VelocityTracker vt;
        private android.animation.ValueAnimator snap;

        PillTouch(Activity activity, WindowManager.LayoutParams lp) {
            this.activity = activity;
            this.lp = lp;
            this.slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        }

        private void update(View v) {
            try {
                activity.getWindowManager().updateViewLayout(v, lp);
            } catch (Throwable ignored) {
                // окно снято
            }
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            LogoButton b = (LogoButton) v;
            if (vt == null) vt = android.view.VelocityTracker.obtain();
            MotionEvent raw = MotionEvent.obtain(e);
            raw.setLocation(e.getRawX(), e.getRawY());
            vt.addMovement(raw);
            raw.recycle();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (snap != null) snap.cancel();
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    dragging = false;
                    b.tile.animate().scaleX(0.9f).scaleY(0.9f).setDuration(120).setInterpolator(DcrUi.EASE).start();
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (!dragging && Math.hypot(dx, dy) > slop) {
                        dragging = true;
                        b.tile.animate().scaleX(1.06f).scaleY(1.06f).setDuration(160).setInterpolator(DcrUi.EASE_OUT).start();
                    }
                    if (dragging) {
                        lp.x = startX + (int) dx;
                        lp.y = startY + (int) dy;
                        update(v);
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    b.tile.animate().scaleX(1f).scaleY(1f).setDuration(280).setInterpolator(DcrUi.EASE_OUT).start();
                    vt.computeCurrentVelocity(1000);
                    float vx = vt.getXVelocity();
                    float vy = vt.getYVelocity();
                    vt.recycle();
                    vt = null;
                    if (!dragging) {
                        if (e.getActionMasked() == MotionEvent.ACTION_UP) DcrSheet.show(activity);
                        return true;
                    }
                    snapToEdge(v, vx, vy);
                    return true;
                }
                default:
                    return false;
            }
        }

        private void snapToEdge(View v, float vx, float vy) {
            View decor = activity.getWindow().getDecorView();
            int w = decor.getWidth();
            int h = decor.getHeight();
            int margin = dp(activity, 4);
            float projX = lp.x + v.getWidth() / 2f + vx * 0.12f;
            int toX = projX < w / 2f ? margin : Math.max(margin, w - v.getWidth() - margin);
            int toY = (int) Math.max(dp(activity, 40), Math.min(h - v.getHeight() - dp(activity, 40), lp.y + vy * 0.08f));
            int fromX = lp.x;
            int fromY = lp.y;
            snap = android.animation.ValueAnimator.ofFloat(0f, 1f);
            snap.setDuration(420);
            snap.setInterpolator(DcrSheet.SPRING);
            snap.addUpdateListener(x -> {
                float t = (Float) x.getAnimatedValue();
                lp.x = (int) (fromX + (toX - fromX) * t);
                lp.y = (int) (fromY + (toY - fromY) * t);
                update(v);
            });
            snap.start();
            pillX = toX;
            pillY = toY;
        }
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
        int state;
        String time = "";
        if (eng.isRecording()) {
            state = 1;
            time = DcrSheet.mmss(eng.elapsedSeconds());
        } else if (DcrAudioHook.getVoiceFxPreset() != DcrVoiceFx.PRESET_OFF) {
            state = 2;
        } else if (eng.isReplayRecording()) {
            state = 3;
        } else {
            state = 0;
        }
        for (LogoButton p : pills.values()) {
            if (p != null) p.setState(state, time);
        }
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
                } catch (Throwable t) {
                    DcrLog.e("import sound", t);
                    //noinspection ResultOfMethodCallIgnored
                    dst.delete();
                }
            }
            final int added = ok;
            main.post(() -> {
                toast(app, "Добавлено звуков: " + added);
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

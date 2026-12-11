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
    private static final int COLOR_IDLE = 0xF01E1F22;
    private static final int COLOR_REC = Color.argb(240, 224, 46, 56);
    private static final int COLOR_FX = Color.argb(240, 140, 61, 224);

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<Activity, TextView> pills = new WeakHashMap<>();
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
                attachPill(a);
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
        DcrRecorderEngine.get().init(app);
        DcrVoiceWindow.init(app);
        DcrLog.i("overlay initialized for " + app.getPackageName());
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

    /* ============================ плавающая кнопка ============================ */

    private static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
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
                TextView pill = new TextView(a);
                pill.setTextColor(Color.WHITE);
                pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                pill.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                pill.setGravity(Gravity.CENTER);
                pill.setMinWidth(dp(a, 102));
                pill.setMinHeight(dp(a, 36));
                pill.setPadding(dp(a, 14), dp(a, 6), dp(a, 14), dp(a, 6));
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(a, 18));
                bg.setColor(COLOR_IDLE);
                bg.setStroke(dp(a, 1), 0x33FFFFFF);
                pill.setElevation(dp(a, 6));
                pill.setBackground(bg);
                pill.setText(idleLabel());

                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.x = pillX >= 0 ? pillX : dp(a, 16);
                lp.y = pillY >= 0 ? pillY : dp(a, 120);
                lp.setTitle("DCRPill");

                pill.setOnTouchListener(new PillTouch(a, lp));
                a.getWindowManager().addView(pill, lp);
                pills.put(a, pill);
                refreshPills();
                startRefresher();
            } catch (Throwable t) {
                DcrLog.e("attachPill", t);
            }
        });
    }

    private static void detachPill(Activity a) {
        TextView p = pills.remove(a);
        if (p == null) return;
        try {
            a.getWindowManager().removeViewImmediate(p);
        } catch (Throwable ignored) {
            // окно уже снято системой
        }
    }

    private static final class PillTouch implements View.OnTouchListener {
        private final Activity activity;
        private final WindowManager.LayoutParams lp;
        private final int slop;
        private float downX, downY;
        private int startX, startY;
        private boolean dragging;

        PillTouch(Activity activity, WindowManager.LayoutParams lp) {
            this.activity = activity;
            this.lp = lp;
            this.slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    dragging = false;
                    v.setAlpha(0.8f);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (!dragging && Math.hypot(dx, dy) > slop) dragging = true;
                    if (dragging) {
                        View decor = activity.getWindow().getDecorView();
                        int maxX = Math.max(0, decor.getWidth() - v.getWidth() - dp(activity, 6));
                        int maxY = Math.max(0, decor.getHeight() - v.getHeight() - dp(activity, 34));
                        lp.x = clamp(startX + (int) dx, dp(activity, 6), maxX);
                        lp.y = clamp(startY + (int) dy, dp(activity, 44), maxY);
                        pillX = lp.x;
                        pillY = lp.y;
                        try {
                            activity.getWindowManager().updateViewLayout(v, lp);
                        } catch (Throwable ignored) {
                            // окно снято
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    v.setAlpha(1f);
                    if (!dragging) DcrSheet.show(activity);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    v.setAlpha(1f);
                    return true;
                default:
                    return false;
            }
        }

        private static int clamp(int v, int lo, int hi) {
            return Math.max(lo, Math.min(hi, v));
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

    private static CharSequence idleLabel() {
        android.text.SpannableString ss = new android.text.SpannableString("● REC");
        ss.setSpan(new android.text.style.ForegroundColorSpan(DcrUi.RED), 0, 1, 0);
        return ss;
    }

    static void refreshPills() {
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        String label;
        int color;
        if (eng.isRecording()) {
            long sec = eng.elapsedSeconds();
            String prefix = eng.activeMode() == DcrRecorderEngine.MODE_SCREEN ? "🎬" : "🎙";
            label = String.format(Locale.US, "%s %02d:%02d", prefix, sec / 60, sec % 60);
            color = COLOR_REC;
        } else if (DcrAudioHook.getVoiceFxPreset() != DcrVoiceFx.PRESET_OFF) {
            label = "🎛 FX ON";
            color = COLOR_FX;
        } else if (eng.isReplayRecording()) {
            label = "⟲ " + DcrSheet.mmss(eng.replayAvailableSec());
            color = COLOR_IDLE;
        } else {
            label = "● REC";
            color = COLOR_IDLE;
        }
        CharSequence styled = label.startsWith("● ") ? idleLabel() : label;
        for (TextView p : pills.values()) {
            if (p == null) continue;
            if (!styled.toString().contentEquals(p.getText())) p.setText(styled);
            if (p.getBackground() instanceof GradientDrawable) ((GradientDrawable) p.getBackground()).setColor(color);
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

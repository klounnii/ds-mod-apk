package com.dcr.hook;

import android.app.Activity;
import android.app.AlertDialog;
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
    private static final int THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert;
    private static final int COLOR_IDLE = Color.argb(235, 89, 102, 242);   // Discord blurple
    private static final int COLOR_REC = Color.argb(240, 224, 46, 56);
    private static final int COLOR_FX = Color.argb(240, 140, 61, 224);

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<Activity, TextView> pills = new WeakHashMap<>();
    private static WeakReference<Activity> current = new WeakReference<>(null);
    private static Application application;
    private static int pillX = -1;
    private static int pillY = -1;
    private static Runnable soundpadRefresh;
    private static boolean refresherRunning;

    /* ============================ жизненный цикл ============================ */

    static synchronized void init(Application app) {
        if (application != null || app == null) return;
        application = app;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityResumed(Activity a) {
                current = new WeakReference<>(a);
                attachPill(a);
            }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) {
                detachPill(a);
                if (current.get() == a) current = new WeakReference<>(null);
            }
        });
        DcrLog.i("overlay initialized for " + app.getPackageName());
    }

    static Activity currentActivity() {
        Activity a = current.get();
        return (a == null || a.isFinishing()) ? null : a;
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
                pill.setBackground(bg);
                pill.setText("● REC");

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
                    if (!dragging) showMainMenu(activity);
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

    private static void refreshPills() {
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
        } else {
            label = "● REC";
            color = COLOR_IDLE;
        }
        for (TextView p : pills.values()) {
            if (p == null) continue;
            if (!label.contentEquals(p.getText())) p.setText(label);
            if (p.getBackground() instanceof GradientDrawable) ((GradientDrawable) p.getBackground()).setColor(color);
        }
    }

    /* ============================ общие хелперы UI ============================ */

    private static int themeColor(Context c, int attr, int fallback) {
        TypedArray ta = c.obtainStyledAttributes(new int[]{attr});
        try {
            return ta.getColor(0, fallback);
        } finally {
            ta.recycle();
        }
    }

    private static View titleView(Context tc, String title, String subtitle) {
        LinearLayout box = new LinearLayout(tc);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(tc, 24), dp(tc, 20), dp(tc, 24), dp(tc, 8));
        TextView t = new TextView(tc);
        t.setText(title);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(themeColor(tc, android.R.attr.textColorPrimary, Color.WHITE));
        box.addView(t);
        if (subtitle != null) {
            TextView s = new TextView(tc);
            s.setText(subtitle);
            s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            s.setTextColor(themeColor(tc, android.R.attr.textColorSecondary, Color.LTGRAY));
            s.setPadding(0, dp(tc, 6), 0, 0);
            box.addView(s);
        }
        return box;
    }

    /** Показывает диалог шторкой снизу на всю ширину — как action sheet в iOS-версии. */
    private static AlertDialog sheet(AlertDialog.Builder b) {
        return sheet(b.create());
    }

    private static AlertDialog sheet(AlertDialog d) {
        Window w = d.getWindow();
        if (w != null) {
            w.setGravity(Gravity.BOTTOM);
            w.setWindowAnimations(android.R.style.Animation_InputMethod);
        }
        d.show();
        if (w != null) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            w.setAttributes(lp);
        }
        return d;
    }

    private static void alert(Activity a, String title, String message) {
        if (a == null || a.isFinishing()) return;
        new AlertDialog.Builder(a, THEME).setTitle(title).setMessage(message)
                .setPositiveButton("OK", null).show();
    }

    private static void toast(Context c, String msg) {
        Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
    }

    private static void startSafely(Activity a, Intent i) {
        try {
            a.startActivity(i);
        } catch (ActivityNotFoundException e) {
            toast(a, "Нет приложения для этого действия");
        } catch (Throwable t) {
            DcrLog.e("startActivity", t);
            toast(a, "Ошибка: " + t.getMessage());
        }
    }

    /* ================================ главное меню ================================ */

    static void showMainMenu(Activity a) {
        if (a == null || a.isFinishing()) return;
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        DcrAudioHook.Stats st = DcrAudioHook.getStats();
        String fxName = DcrVoiceFx.presetNameRu(DcrAudioHook.getVoiceFxPreset());

        String status = String.format(Locale.US,
                "Хук: %s (%d) | Участники: %s (%d Гц)\nМикрофон: %s (%d Гц) | Запись мик: %s\nВойсмод: %s",
                st.hooksInstalled ? "OK" : "ERR", st.hookedMethods,
                st.remoteFramesCaptured > 0 ? "активен" : "нет", st.lastRemoteSampleRate,
                st.micFramesCaptured > 0 ? "активен" : "нет", st.lastMicSampleRate,
                eng.includeMicrophone ? "ВКЛ" : "ВЫКЛ",
                fxName);

        List<String> titles = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        if (eng.isRecording()) {
            titles.add("⏹ Остановить и сохранить");
            actions.add(() -> eng.stop((item, error) -> {
                refreshPills();
                Activity top = currentActivity() != null ? currentActivity() : a;
                if (error != null) {
                    alert(top, "Ошибка остановки", error);
                } else if (item != null) {
                    showSaved(top, item);
                }
            }));
        } else {
            titles.add("🎙 Записать войс (все участники, WAV)");
            actions.add(() -> eng.startVoice(a, error -> {
                refreshPills();
                if (error != null) alert(a, "Ошибка старта", error);
            }));
            titles.add("🎬 Записать экран + войс (MP4)");
            actions.add(() -> eng.startScreen(a, error -> {
                refreshPills();
                if (error != null) alert(a, "Ошибка записи экрана", error);
            }));
        }

        titles.add("🎛 Войсмод (Великан / Демон / Робот...)");
        actions.add(() -> showVoiceFxMenu(a));

        titles.add("🎵 Саундпад в микрофон");
        actions.add(() -> showSoundpad(a));

        titles.add(eng.includeMicrophone ? "🎤 Выключить мой микрофон в записи" : "🎤 Включить мой микрофон в записи");
        actions.add(() -> eng.includeMicrophone = !eng.includeMicrophone);

        titles.add("📁 Сохранённые записи");
        actions.add(() -> showRecordings(a));

        AlertDialog.Builder b = new AlertDialog.Builder(a, THEME);
        b.setCustomTitle(titleView(b.getContext(), "Discord Call Recorder + FX", status));
        b.setItems(titles.toArray(new String[0]), (d, which) -> actions.get(which).run());
        b.setNegativeButton("Отмена", null);
        sheet(b);
    }

    private static void showSaved(Activity a, DcrRecordingStore.Item item) {
        if (a == null || a.isFinishing()) return;
        new AlertDialog.Builder(a, THEME)
                .setTitle("Сохранено")
                .setMessage(item.name + "\n\nПапка: " + item.locationLabel())
                .setPositiveButton("Поделиться", (d, w) -> startSafely(a, DcrRecordingStore.shareIntent(item)))
                .setNeutralButton("Открыть", (d, w) -> startSafely(a, DcrRecordingStore.openIntent(item)))
                .setNegativeButton("Готово", null)
                .show();
    }

    /* ================================== войсмод ================================== */

    private static void showVoiceFxMenu(Activity a) {
        String[] names = new String[DcrVoiceFx.PRESET_COUNT];
        for (int p = 0; p < names.length; p++) names[p] = DcrVoiceFx.presetNameRu(p);
        AlertDialog.Builder b = new AlertDialog.Builder(a, THEME);
        b.setCustomTitle(titleView(b.getContext(), "🎛 Войсмод (эффект на микрофон)",
                "Для чистого эффекта отключи шумоподавление Krisp в настройках голоса Discord"));
        b.setSingleChoiceItems(names, DcrAudioHook.getVoiceFxPreset(), (d, which) -> {
            DcrAudioHook.setVoiceFxPreset(which);
            refreshPills();
            d.dismiss();
        });
        b.setNegativeButton("Отмена", null);
        sheet(b);
    }

    /* ================================== саундпад ================================== */

    private static File soundpadDir(Context c) {
        File dir = new File(c.getFilesDir(), "DiscordSoundpad");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    private static List<File> listClips(Context c) {
        File[] files = soundpadDir(c).listFiles();
        List<File> out = new ArrayList<>();
        if (files != null) {
            for (File f : files) if (f.isFile() && !f.getName().startsWith(".")) out.add(f);
        }
        out.sort((x, y) -> x.getName().compareToIgnoreCase(y.getName()));
        return out;
    }

    private static void showSoundpad(Activity a) {
        AlertDialog.Builder b = new AlertDialog.Builder(a, THEME);
        Context tc = b.getContext();
        ListView lv = new ListView(tc);
        List<String> rows = new ArrayList<>();
        List<File> clips = new ArrayList<>();
        ArrayAdapter<String> adapter = new ArrayAdapter<>(tc, android.R.layout.simple_list_item_1, rows);
        lv.setAdapter(adapter);
        final int fixedRows = 4;

        Runnable rebuild = () -> {
            rows.clear();
            clips.clear();
            rows.add(DcrAudioHook.getSoundpadReplaceMic()
                    ? "🔁 Режим: заменять микрофон" : "🔁 Режим: подмешивать к голосу");
            rows.add(DcrAudioHook.getSoundpadLocalMonitor()
                    ? "🎧 Слышать звук самому: ВКЛ" : "🎧 Слышать звук самому: ВЫКЛ");
            rows.add("➕ Добавить звуки (MP3 / WAV / M4A / OGG)");
            rows.add(DcrAudioHook.isSoundpadPlaying() ? "⏹ Остановить звук (играет)" : "⏹ Остановить звук");
            clips.addAll(listClips(a));
            for (File f : clips) rows.add("▶️ " + f.getName());
            if (clips.isEmpty()) rows.add("Звуков пока нет — нажми «Добавить звуки»");
            adapter.notifyDataSetChanged();
        };

        lv.setOnItemClickListener((parent, view, pos, id) -> {
            switch (pos) {
                case 0:
                    DcrAudioHook.setSoundpadReplaceMic(!DcrAudioHook.getSoundpadReplaceMic());
                    rebuild.run();
                    return;
                case 1:
                    DcrAudioHook.setSoundpadLocalMonitor(!DcrAudioHook.getSoundpadLocalMonitor());
                    rebuild.run();
                    return;
                case 2:
                    pickAudio(a);
                    return;
                case 3:
                    DcrAudioHook.stopSoundpad();
                    rebuild.run();
                    return;
                default:
                    break;
            }
            int ci = pos - fixedRows;
            if (ci < 0 || ci >= clips.size()) return;
            File clip = clips.get(ci);
            new Thread(() -> {
                try {
                    DcrAudioHook.playSoundpadFile(clip);
                    main.post(rebuild);
                } catch (Throwable t) {
                    DcrLog.e("soundpad", t);
                    main.post(() -> alert(a, "Не удалось открыть звук",
                            t.getMessage() != null ? t.getMessage() : "Неподдерживаемый формат"));
                }
            }, "dcr-soundpad").start();
        });

        lv.setOnItemLongClickListener((parent, view, pos, id) -> {
            int ci = pos - fixedRows;
            if (ci < 0 || ci >= clips.size()) return false;
            File clip = clips.get(ci);
            new AlertDialog.Builder(a, THEME)
                    .setTitle("Удалить звук?")
                    .setMessage(clip.getName())
                    .setPositiveButton("Удалить", (d, w) -> {
                        //noinspection ResultOfMethodCallIgnored
                        clip.delete();
                        rebuild.run();
                    })
                    .setNegativeButton("Отмена", null)
                    .show();
            return true;
        });

        b.setCustomTitle(titleView(tc, "🎵 Саундпад в войс",
                "Нажми на звук — он пойдёт в твой микрофон. Долгое нажатие — удалить."));
        b.setView(lv);
        b.setPositiveButton("Готово", null);
        AlertDialog d = b.create();
        soundpadRefresh = rebuild;
        d.setOnDismissListener(x -> soundpadRefresh = null);
        rebuild.run();
        sheet(d);
    }

    private static void pickAudio(Activity a) {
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
                if (soundpadRefresh != null) soundpadRefresh.run();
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

    /* ============================ сохранённые записи ============================ */

    private static void showRecordings(Activity a) {
        AlertDialog.Builder b = new AlertDialog.Builder(a, THEME);
        Context tc = b.getContext();
        ListView lv = new ListView(tc);
        List<String> rows = new ArrayList<>(Arrays.asList("Загрузка…"));
        List<DcrRecordingStore.Item> items = new ArrayList<>();
        ArrayAdapter<String> adapter = new ArrayAdapter<>(tc, android.R.layout.simple_list_item_1, rows);
        lv.setAdapter(adapter);

        Runnable[] reload = new Runnable[1];
        reload[0] = () -> {
            final Context app = a.getApplicationContext();
            new Thread(() -> {
                List<DcrRecordingStore.Item> list = DcrRecordingStore.list(app, DcrRecorderEngine.get().activeFileName());
                main.post(() -> {
                    items.clear();
                    items.addAll(list);
                    rows.clear();
                    for (DcrRecordingStore.Item it : list) {
                        rows.add(String.format(Locale.US, "%s %s\n%.2f МБ — нажми, чтобы отправить / открыть",
                                it.name.endsWith(".mp4") ? "🎬" : "🎙", it.name, it.size / (1024.0 * 1024.0)));
                    }
                    if (list.isEmpty()) rows.add("Записей пока нет");
                    adapter.notifyDataSetChanged();
                });
            }, "dcr-list").start();
        };

        lv.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos < 0 || pos >= items.size()) return;
            DcrRecordingStore.Item it = items.get(pos);
            new AlertDialog.Builder(a, THEME)
                    .setTitle(it.name)
                    .setItems(new String[]{"📤 Поделиться / отправить", "▶️ Открыть", "🗑 Удалить"}, (d, which) -> {
                        if (which == 0) {
                            startSafely(a, DcrRecordingStore.shareIntent(it));
                        } else if (which == 1) {
                            startSafely(a, DcrRecordingStore.openIntent(it));
                        } else {
                            new Thread(() -> {
                                boolean ok = DcrRecordingStore.delete(a.getApplicationContext(), it);
                                main.post(() -> {
                                    if (!ok) toast(a, "Не удалось удалить");
                                    reload[0].run();
                                });
                            }, "dcr-delete").start();
                        }
                    })
                    .setNegativeButton("Отмена", null)
                    .show();
        });

        b.setCustomTitle(titleView(tc, "📁 Записи Discord", "Папка: Загрузки/" + DcrRecordingStore.FOLDER));
        b.setView(lv);
        b.setPositiveButton("Готово", null);
        sheet(b);
        reload[0].run();
    }
}

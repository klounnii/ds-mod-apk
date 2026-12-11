package com.dcr.hook;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import static com.dcr.hook.DcrUi.*;

/**
 * «Окно войса»: маленькое плавающее окно поверх других приложений. Появляется само, когда во время
 * звонка выходишь из Discord: время звонка, кто говорит, «Сохранить откат», вернуться в Discord.
 */
final class DcrVoiceWindow {
    private DcrVoiceWindow() {}

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Context app;
    private static View root;
    private static WindowManager.LayoutParams lp;
    private static TextView title, remote, me, replay;
    private static boolean hiddenForThisCall;
    private static boolean wasInCall;

    static boolean isShowing() {
        return root != null;
    }

    static boolean canDraw(Context c) {
        return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c);
    }

    static void init(Context ctx) {
        if (app != null) return;
        app = ctx.getApplicationContext();
        main.post(new Runnable() {
            @Override
            public void run() {
                try {
                    tick();
                } catch (Throwable t) {
                    DcrLog.e("voice window", t);
                }
                main.postDelayed(this, 700);
            }
        });
    }

    private static void tick() {
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        boolean inCall = eng.callSeconds() > 0;
        if (!inCall) hiddenForThisCall = false;
        if (inCall && !wasInCall) hiddenForThisCall = false;
        wasInCall = inCall;
        boolean want = inCall && !hiddenForThisCall && DcrPrefs.voiceWindow()
                && !DcrOverlay.isAppInForeground() && canDraw(app);
        if (want && root == null) show();
        else if (!want && root != null) hide();
        if (root != null) update();
    }

    private static View headView;

    /** Содержимое окна (отдельно — для превью-скриншотов). */
    static FrameLayout buildView(Context c) {
        FrameLayout outer = new FrameLayout(c);
        int sh = dp(c, 12);
        outer.setPadding(sh, sh, sh, sh);
        outer.setClipToPadding(false);
        LinearLayout box = vbox(c);
        box.setBackground(roundStroke(0xF2141517, dp(c, 22), dp(c, 1), 0xFF2B2D31));
        box.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 14));
        box.setElevation(dp(c, 10));
        outer.addView(box, new FrameLayout.LayoutParams(dp(c, 232), -2));

        LinearLayout head = hbox(c);
        headView = head;
        title = text(c, "", 15, TEXT, true);
        head.addView(title, weight(1));
        FrameLayout close = new FrameLayout(c);
        close.setBackground(round(0xFF2B2D31, dp(c, 13)));
        close.addView(new IconView(c, IconView.CLOSE, 0xFFB5BAC1),
                new FrameLayout.LayoutParams(dp(c, 10), dp(c, 10), Gravity.CENTER));
        onTap(close, v -> {
            hiddenForThisCall = true;
            hide();
        });
        head.addView(close, lp(dp(c, 26), dp(c, 26)));
        box.addView(head);

        remote = text(c, "", 13, TEXT2, false);
        me = text(c, "", 13, TEXT2, false);
        box.addView(remote, lpMargins(-1, -2, 0, dp(c, 10), 0, 0));
        box.addView(me, lpMargins(-1, -2, 0, dp(c, 6), 0, 0));
        replay = text(c, "", 12, TEXT3, false);
        box.addView(replay, lpMargins(-1, -2, 0, dp(c, 8), 0, 0));

        LinearLayout btns = hbox(c);
        LinearLayout save = bigButton(c, IconView.DOWNLOAD, "Откат", YELLOW, Color.BLACK);
        save.setMinimumHeight(dp(c, 40));
        save.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));
        LinearLayout open = bigButton(c, IconView.BACK, "Discord", BLURPLE, Color.WHITE);
        open.setMinimumHeight(dp(c, 40));
        open.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));
        LinearLayout.LayoutParams l1 = weight(1);
        l1.setMargins(0, 0, dp(c, 4), 0);
        LinearLayout.LayoutParams l2 = weight(1);
        l2.setMargins(dp(c, 4), 0, 0, 0);
        btns.addView(save, l1);
        btns.addView(open, l2);
        box.addView(btns, lpMargins(-1, -2, 0, dp(c, 12), 0, 0));

        onTap(save, v -> {
            DcrRecorderEngine eng = DcrRecorderEngine.get();
            if (eng.replayAvailableSec() <= 0) {
                Toast.makeText(c, "Откату пока нечего сохранять", Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(c, "Сохраняю откат…", Toast.LENGTH_SHORT).show();
            eng.saveReplay((item, err) -> Toast.makeText(c,
                    err != null ? err : "Сохранено: Загрузки/" + DcrRecordingStore.FOLDER + "/" + item.name,
                    Toast.LENGTH_LONG).show());
        });
        onTap(open, v -> openDiscord(c));
        return outer;
    }

    private static void show() {
        Context c = app;
        FrameLayout box = buildView(c);
        View head = headView;
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(c, 12);
        lp.y = dp(c, 140);
        lp.setTitle("DCRVoiceWindow");
        attachDrag(head, box);
        try {
            ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).addView(box, lp);
            root = box;
            update();
            View card = box.getChildAt(0);
            card.setAlpha(0f);
            card.setScaleX(0.85f);
            card.setScaleY(0.85f);
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(340).setInterpolator(DcrSheet.SPRING).start();
        } catch (Throwable t) {
            DcrLog.e("voice window add", t);
            root = null;
        }
    }

    private static void attachDrag(View handle, View win) {
        final float[] d = new float[2];
        final int[] start = new int[2];
        handle.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    d[0] = e.getRawX();
                    d[1] = e.getRawY();
                    start[0] = lp.x;
                    start[1] = lp.y;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    lp.x = start[0] + (int) (e.getRawX() - d[0]);
                    lp.y = Math.max(0, start[1] + (int) (e.getRawY() - d[1]));
                    try {
                        ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).updateViewLayout(win, lp);
                    } catch (Throwable ignored) {
                        // окно снято
                    }
                    return true;
                default:
                    return true;
            }
        });
    }

    static void update() {
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        setStatus(title, "В войсе · " + DcrSheet.mmss(eng.callSeconds()), GREEN);
        boolean rs = DcrAudioHook.isRemoteSpeaking();
        boolean ms = DcrAudioHook.isMicSpeaking();
        setStatus(remote, "Собеседники — " + (rs ? "говорят" : "тишина"), rs ? GREEN : TEXT3);
        setStatus(me, "Ты — " + (ms ? "говоришь" : "молчишь"), ms ? GREEN : TEXT3);
        if (eng.isRecording()) {
            setStatus(replay, "Запись · " + DcrSheet.mmss(eng.elapsedSeconds()), RED);
        } else if (eng.isReplayRecording()) {
            replay.setText("Откат: " + DcrSheet.mmss(eng.replayAvailableSec()) + " из " + DcrPrefs.replayMinutes() + " мин");
        } else {
            replay.setText("Откат выключен");
        }
    }

    private static void hide() {
        View r = root;
        root = null;
        if (r == null) return;
        Runnable remove = () -> {
            try {
                ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).removeViewImmediate(r);
            } catch (Throwable ignored) {
                // уже снято
            }
        };
        View card = ((FrameLayout) r).getChildAt(0);
        card.animate().alpha(0f).scaleX(0.85f).scaleY(0.85f).setDuration(200).setInterpolator(EASE_IN)
                .withEndAction(remove).start();
    }

    private static void openDiscord(Context c) {
        try {
            Intent i = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
            if (i == null) return;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            Activity a = DcrOverlay.currentActivity();
            if (a != null) {
                Intent back = new Intent(c, a.getClass());
                back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                c.startActivity(back);
            } else {
                c.startActivity(i);
            }
        } catch (Throwable t) {
            DcrLog.e("open discord", t);
        }
    }
}

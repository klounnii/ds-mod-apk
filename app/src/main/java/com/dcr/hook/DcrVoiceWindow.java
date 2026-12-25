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
    private static View picture;
    private static final DcrCallCanvas canvas = new DcrCallCanvas();
    private static TextView replay;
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
                main.postDelayed(this, root != null ? 200 : 700);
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

    /** Содержимое окна (отдельно — для превью-скриншотов): канал, аватарки, кто говорит — как на iPhone. */
    static FrameLayout buildView(Context c) {
        FrameLayout outer = new FrameLayout(c);
        int sh = dp(c, 12);
        outer.setPadding(sh, sh, sh, sh);
        outer.setClipToPadding(false);
        LinearLayout box = vbox(c);
        box.setBackground(roundStroke(0xF5000000, dp(c, 22), dp(c, 1), 0x1FFFFFFF));
        box.setClipToOutline(true);
        box.setElevation(dp(c, 10));
        outer.addView(box, new FrameLayout.LayoutParams(dp(c, 264), -2));

        FrameLayout head = new FrameLayout(c);
        picture = new View(c) {
            @Override
            protected void onDraw(android.graphics.Canvas cv) { canvas.drawWindow(cv, getWidth(), getHeight()); }
        };
        head.addView(picture, new FrameLayout.LayoutParams(-1, dp(c, 172)));
        headView = head;
        FrameLayout close = new FrameLayout(c);
        close.setBackground(round(0x24FFFFFF, dp(c, 12)));
        close.addView(new IconView(c, IconView.CLOSE, TEXT2), new FrameLayout.LayoutParams(dp(c, 10), dp(c, 10), Gravity.CENTER));
        onTap(close, v -> {
            hiddenForThisCall = true;
            hide();
        });
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(dp(c, 24), dp(c, 24), Gravity.TOP | Gravity.END);
        cl.setMargins(0, dp(c, 5), dp(c, 8), 0);
        head.addView(close, cl);
        box.addView(head);

        replay = DcrUi.mono(text(c, "", 12, TEXT2, true));
        replay.setGravity(Gravity.CENTER);
        box.addView(replay, lpMargins(-1, -2, dp(c, 12), dp(c, 4), dp(c, 12), 0));

        LinearLayout btns = hbox(c);
        LinearLayout save = bigButton(c, IconView.HISTORY, "Откат", DcrTabs.alpha(YELLOW, 0.18f), 0xFFF3BE5E);
        LinearLayout open = bigButton(c, IconView.BACK, "Discord", SEL, Color.WHITE);
        for (LinearLayout b : new LinearLayout[]{save, open}) {
            b.setMinimumHeight(dp(c, 38));
            b.setPadding(dp(c, 10), dp(c, 7), dp(c, 10), dp(c, 7));
            LinearLayout.LayoutParams l = weight(1);
            l.setMargins(b == save ? 0 : dp(c, 4), 0, b == save ? dp(c, 4) : 0, 0);
            btns.addView(b, l);
        }
        box.addView(btns, lpMargins(-1, -2, dp(c, 12), dp(c, 8), dp(c, 12), dp(c, 12)));

        onTap(save, v -> {
            DcrRecorderEngine eng = DcrRecorderEngine.get();
            if (eng.replayAvailableSec() <= 0) {
                Toast.makeText(c, "Откату пока нечего сохранять", Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(c, "Сохраняю откат…", Toast.LENGTH_SHORT).show();
            eng.saveReplay(DcrPrefs.replayLengthSec(), 0, (item, err) -> Toast.makeText(c,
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
        picture.invalidate();
        replay.setText(eng.isRecording() ? "● Запись " + DcrSheet.mmss(eng.elapsedSeconds())
                : eng.isReplayRecording() ? "Откат: " + DcrSheet.mmss(eng.replayAvailableSec()) : "В войсе " + DcrSheet.mmss(eng.callSeconds()));
        replay.setTextColor(eng.isRecording() ? RED : TEXT2);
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

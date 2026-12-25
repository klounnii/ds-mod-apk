package com.dcr.hook;

import android.app.Activity;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import static com.dcr.hook.DcrUi.*;

/** Плашка сверху, как в iOS: круглая иконка, заголовок, подпись и, если нужно, кнопка. */
final class DcrBanner {
    private DcrBanner() {}

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static View shown;
    private static Activity owner;
    private static Runnable timer;

    static View build(Context a, int icon, int color, String title, String sub, String action, Runnable onAction) {
        LinearLayout card = hbox(a);
        card.setBackground(roundStroke(0xF20D0D10, dp(a, 20), dp(a, 1), 0x1AFFFFFF));
        card.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
        card.setElevation(dp(a, 8));
        FrameLayout ic = new FrameLayout(a);
        ic.setBackground(round(DcrTabs.alpha(color, 0.18f), dp(a, 18)));
        ic.addView(new IconView(a, icon, color), new FrameLayout.LayoutParams(dp(a, 17), dp(a, 17), Gravity.CENTER));
        card.addView(ic, lp(dp(a, 36), dp(a, 36)));
        LinearLayout t = vbox(a);
        t.setPadding(dp(a, 12), 0, dp(a, 8), 0);
        TextView h = text(a, title, 15, TEXT, true);
        h.setMaxLines(2);
        h.setEllipsize(TextUtils.TruncateAt.END);
        t.addView(h);
        if (sub != null && !sub.isEmpty()) {
            TextView s = text(a, sub, 12, TEXT2, false);
            s.setMaxLines(2);
            s.setEllipsize(TextUtils.TruncateAt.END);
            s.setPadding(0, dp(a, 1), 0, 0);
            t.addView(s);
        }
        card.addView(t, weight(1));
        if (action != null) {
            TextView b = text(a, action, 13, TEXT, true);
            b.setBackground(round(SEL, dp(a, 12)));
            b.setPadding(dp(a, 12), dp(a, 8), dp(a, 12), dp(a, 8));
            onTap(b, v -> {
                hide();
                if (onAction != null) onAction.run();
            });
            card.addView(b);
        }
        return card;
    }

    static void show(int icon, int color, String title, String sub) { show(icon, color, title, sub, null, null); }

    static void show(int icon, int color, String title, String sub, String action, Runnable onAction) {
        main.post(() -> {
            Activity a = DcrOverlay.resumedActivity();
            if (a == null) {
                Context c = DcrPrefs.app();
                if (c != null) Toast.makeText(c, sub == null || sub.isEmpty() ? title : title + "\n" + sub, Toast.LENGTH_LONG).show();
                return;
            }
            try {
                remove();
                FrameLayout box = new FrameLayout(a);
                box.setClipToPadding(false);
                box.setPadding(dp(a, 12), dp(a, 8), dp(a, 12), dp(a, 12));
                View card = build(a, icon, color, title, sub, action, onAction);
                box.addView(card);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-1, -2,
                        WindowManager.LayoutParams.TYPE_APPLICATION,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP;
                lp.y = dp(a, 28);
                lp.setTitle("DCRBanner");
                float[] down = new float[1];
                box.setOnTouchListener((v, e) -> {
                    if (e.getActionMasked() == MotionEvent.ACTION_DOWN) down[0] = e.getRawY();
                    else if (e.getActionMasked() == MotionEvent.ACTION_UP && down[0] - e.getRawY() > dp(a, 12)) hide();
                    return true;
                });
                a.getWindowManager().addView(box, lp);
                shown = box;
                owner = a;
                card.setAlpha(0f);
                card.setTranslationY(-dp(a, 40));
                card.animate().alpha(1f).translationY(0).setDuration(420).setInterpolator(DcrSheet.SPRING).start();
                timer = DcrBanner::hide;
                main.postDelayed(timer, action != null ? 5000 : 3200);
            } catch (Throwable t) {
                DcrLog.e("banner", t);
            }
        });
    }

    private static void hide() {
        if (!(shown instanceof FrameLayout)) return;
        View v = shown;
        ((FrameLayout) v).getChildAt(0).animate().alpha(0f).translationY(-v.getHeight() / 2f).setDuration(220).setInterpolator(EASE_IN)
                .withEndAction(() -> {
                    if (shown == v) remove();
                }).start();
    }

    /** Снять сразу: активити закрывается или показываем новую плашку. */
    static void remove() {
        if (timer != null) main.removeCallbacks(timer);
        timer = null;
        View v = shown;
        shown = null;
        if (v == null) return;
        try {
            owner.getWindowManager().removeViewImmediate(v);
        } catch (Throwable ignored) {
            // окно уже снято
        }
        owner = null;
    }

    static void ownerGone(Activity a) {
        if (owner == a) remove();
    }
}

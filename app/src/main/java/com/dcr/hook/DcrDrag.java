package com.dcr.hook;

import android.app.Activity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;

/** Плавающая кнопка: идёт за пальцем, отпустил — прилипает к краю; тап и удержание. Место помнится. */
final class DcrDrag implements View.OnTouchListener {
    private final Activity activity;
    final WindowManager.LayoutParams lp;
    private final View body;
    private final String key;
    private final Runnable tap, hold;
    private final int slop;
    private float downX, downY;
    private int startX, startY;
    private boolean dragging, held;
    private VelocityTracker vt;
    private android.animation.ValueAnimator snap;
    private Runnable holdTimer;

    DcrDrag(Activity a, WindowManager.LayoutParams lp, View body, String key, int defYdp, boolean defRight, Runnable tap, Runnable hold) {
        this.activity = a;
        this.lp = lp;
        this.body = body;
        this.key = key;
        this.tap = tap;
        this.hold = hold;
        slop = ViewConfiguration.get(a).getScaledTouchSlop();
        right = DcrPrefs.bool(key + "_right", defRight);
        lp.x = right ? 1 << 14 : DcrUi.dp(a, 4);
        lp.y = Math.round(DcrPrefs.longVal(key + "_y", defYdp) * a.getResources().getDisplayMetrics().density);
    }

    boolean right;

    private void update(View v) {
        try {
            activity.getWindowManager().updateViewLayout(v, lp);
        } catch (Throwable ignored) {
            // окно снято
        }
    }

    private int edgeX(View v) {
        int m = DcrUi.dp(activity, 4), w = activity.getWindow().getDecorView().getWidth();
        return right ? Math.max(m, w - v.getWidth() - m) : m;
    }

    /** Ширина поменялась (таймер появился или ушёл) — снова к своему краю. */
    void keepEdge(View v) {
        if (dragging || snap != null && snap.isRunning() || v.getWidth() == 0) return;
        int x = edgeX(v);
        if (x != lp.x) {
            lp.x = x;
            update(v);
        }
    }

    @Override
    public boolean onTouch(View v, MotionEvent e) {
        if (vt == null) vt = VelocityTracker.obtain();
        MotionEvent raw = MotionEvent.obtain(e);
        raw.setLocation(e.getRawX(), e.getRawY());
        vt.addMovement(raw);
        raw.recycle();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (snap != null) snap.cancel();
                downX = e.getRawX();
                downY = e.getRawY();
                startX = Math.min(lp.x, edgeX(v));
                startY = lp.y;
                dragging = held = false;
                body.animate().scaleX(0.9f).scaleY(0.9f).setDuration(120).setInterpolator(DcrUi.EASE).start();
                holdTimer = () -> {
                    held = true;
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    body.animate().scaleX(1.12f).scaleY(1.12f).setDuration(160).setInterpolator(DcrUi.EASE_OUT).start();
                    hold.run();
                };
                v.postDelayed(holdTimer, 450);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                if (!dragging && !held && Math.hypot(dx, dy) > slop) {
                    dragging = true;
                    v.removeCallbacks(holdTimer);
                    body.animate().scaleX(1.06f).scaleY(1.06f).setDuration(160).setInterpolator(DcrUi.EASE_OUT).start();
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
                v.removeCallbacks(holdTimer);
                body.animate().scaleX(1f).scaleY(1f).setDuration(280).setInterpolator(DcrUi.EASE_OUT).start();
                vt.computeCurrentVelocity(1000);
                float vx = vt.getXVelocity(), vy = vt.getYVelocity();
                vt.recycle();
                vt = null;
                if (dragging) snapToEdge(v, vx, vy);
                else if (!held && e.getActionMasked() == MotionEvent.ACTION_UP) tap.run();
                return true;
            }
            default:
                return false;
        }
    }

    private void snapToEdge(View v, float vx, float vy) {
        dragging = false;
        View decor = activity.getWindow().getDecorView();
        right = lp.x + v.getWidth() / 2f + vx * 0.12f >= decor.getWidth() / 2f;
        int toX = edgeX(v), edge = DcrUi.dp(activity, 40);
        int toY = (int) Math.max(edge, Math.min(decor.getHeight() - v.getHeight() - edge, lp.y + vy * 0.08f));
        int fromX = lp.x, fromY = lp.y;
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
        DcrPrefs.putBool(key + "_right", right);
        DcrPrefs.putLong(key + "_y", Math.round(toY / activity.getResources().getDisplayMetrics().density));
    }
}

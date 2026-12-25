package com.dcr.hook;

import android.app.Activity;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** «Открывать демку сама»: находит кнопку «Смотреть стрим» в открытом войсе и нажимает (порт DCRAutoWatch.m). */
final class DcrAutoWatch {
    private DcrAutoWatch() {}

    private static final String[] NEVER = {"stop", "останов", "прекрат", "leave", "покину", "выйти", "выход", "закры", "close",
            "start", "начать", "запуст", "share", "поделит", "together", "вместе", "invite", "приглас", "setting", "настро", "hide", "скрыть"};
    private static final String[] STREAM = {"stream", "стрим", "трансляц", "демонстрац", "go live", "эфир", "демк"};
    private static final String[] WATCH = {"watch", "смотр", "присоедин", "join", "view", "открыть"};

    private static String diag = "ещё не срабатывало", room = "";
    private static Set<String> streamers = new HashSet<>();
    private static long lastPress, videoAt, lastWalk;
    private static int attempts;
    private static boolean buttonLast, userClosed;

    static boolean enabled() { return DcrPrefs.bool("auto_watch", true); }
    static void setEnabled(boolean on) { DcrPrefs.putBool("auto_watch", on); }

    private static boolean has(String s, String[] w) {
        for (String x : w) if (s.contains(x)) return true;
        return false;
    }

    static boolean matches(String label) {
        if (label == null || label.length() < 4 || label.length() > 60) return false;
        String s = label.toLowerCase(Locale.ROOT);
        if (has(s, NEVER)) return false;
        return s.equals("смотреть") || s.equals("watch") || has(s, STREAM) && has(s, WATCH);
    }

    private static View find(View v, int[] budget) {
        if (v == null || budget[0]-- <= 0 || v.getVisibility() != View.VISIBLE || v.getAlpha() < 0.01f) return null;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View r = find(g.getChildAt(i), budget);
                if (r != null) return r;
            }
        }
        CharSequence l = v.getContentDescription();
        if ((l == null || l.length() == 0) && v instanceof TextView) l = ((TextView) v).getText();
        if (l == null || !matches(l.toString())) return null;
        Rect r = new Rect();
        float d = v.getResources().getDisplayMetrics().density;
        return v.getGlobalVisibleRect(r) && r.width() > 20 * d && r.height() > 14 * d ? v : null;
    }

    private static void press(Activity a, View v, int attempt) {
        CharSequence l = v.getContentDescription() != null ? v.getContentDescription() : v instanceof TextView ? ((TextView) v).getText() : "";
        if (attempt % 2 == 0) {
            for (View p = v; p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) {
                if (!p.isClickable()) continue;
                if (p.performClick()) {
                    diag = "открыл «" + l + "» (кнопка)";
                    return;
                }
                break;
            }
        }
        View decor = a.getWindow().peekDecorView();
        if (decor == null) return;
        int[] at = new int[2], base = new int[2];
        v.getLocationOnScreen(at);
        decor.getLocationOnScreen(base);
        float x = at[0] - base[0] + v.getWidth() / 2f, y = at[1] - base[1] + v.getHeight() / 2f;
        long t = SystemClock.uptimeMillis();
        MotionEvent d = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0);
        decor.dispatchTouchEvent(d);
        d.recycle();
        decor.postDelayed(() -> {
            MotionEvent u = MotionEvent.obtain(t, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0);
            decor.dispatchTouchEvent(u);
            u.recycle();
        }, 70);
        diag = "открыл «" + l + "» (касание)";
    }

    /** Раз в 0.8 с из главного потока. */
    static void tick(long now) {
        Activity a = DcrOverlay.resumedActivity();
        if (!enabled() || a == null || DcrSheet.isOpen()) return;
        DcrGateway.VoiceRoom r = DcrAudioHook.isCallActive() ? DcrGateway.voiceRoom() : null;
        Set<String> cur = new HashSet<>();
        if (r != null) for (DcrGateway.VoiceMember m : r.members) if (m.streaming && !m.me) cur.add(m.id);
        String ch = r != null ? r.channelId : "";
        if (!streamers.containsAll(cur) || !ch.isEmpty() && !ch.equals(room)) {
            userClosed = false;
            lastPress = 0;
            attempts = 0;
        }
        streamers = cur;
        room = ch;
        if (cur.isEmpty()) {
            buttonLast = false;
            return;
        }
        boolean video = DcrVideoGrab.onScreen();
        if (video && lastPress > 0 && !buttonLast && now - lastWalk < 2400) {
            videoAt = now;
            return;
        }
        lastWalk = now;
        View b = find(a.getWindow().peekDecorView(), new int[]{8000});
        boolean was = now - videoAt < 1600;
        if (video) videoAt = now;
        if (b == null) {
            buttonLast = false;
            attempts = 0;
            return;
        }
        boolean appeared = !buttonLast;
        buttonLast = true;
        if (appeared && lastPress > 0 && attempts == 0 && was) {
            userClosed = true;
            diag = "демку закрыли вручную — не открываю, пока не начнётся новая";
        }
        if (userClosed || now - lastPress < 2500) return;
        if (attempts >= 4) {
            diag = "кнопка «Смотреть» не нажимается — открой демку сам";
            return;
        }
        press(a, b, attempts++);
        lastPress = now;
    }

    static String diagnostics() { return "Открывать демку сама: " + (enabled() ? "вкл" : "выкл") + " · " + diag; }
}

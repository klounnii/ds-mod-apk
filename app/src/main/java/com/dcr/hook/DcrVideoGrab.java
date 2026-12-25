package com.dcr.hook;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;

import java.util.ArrayList;
import java.util.List;

/**
 * Картинки демок и камер, которые сейчас открыты в Discord: снимаются прямо с видеовьюшек, без остального экрана.
 * Закрытая демка остаётся последним кадром, пока человек ещё стримит.
 */
final class DcrVideoGrab {
    private DcrVideoGrab() {}

    static final class Feed {
        final TextureView view;
        volatile String owner;           // id участника или null
        Bitmap front, back;              // front читает поток записи, back пишет главный
        volatile long seenMs;
        int w, h;

        Feed(TextureView v) { view = v; }

        boolean live() { return SystemClock.elapsedRealtime() - seenMs <= 2000; }
    }

    private static final List<Feed> feeds = new ArrayList<>();
    private static long lastWalk;
    private static int turn;
    static volatile long lastVideoMs;

    /** Главный поток, на каждый кадр записи. */
    static void grab() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastWalk > 500) {
            lastWalk = now;
            find();
        }
        List<Feed> live = new ArrayList<>();
        synchronized (feeds) {
            for (Feed f : feeds) if (visible(f.view)) live.add(f);
        }
        if (live.isEmpty()) return;
        int side = live.size() == 1 ? 1280 : 800;
        turn++;
        for (int i = 0; i < live.size(); i++) {
            if (live.size() > 2 && (i + turn) % 2 != 0) continue;      // много видео — через кадр, чтобы Discord не тормозил
            Feed f = live.get(i);
            try {
                int vw = f.view.getWidth(), vh = f.view.getHeight();
                float k = Math.min(1f, side / (float) Math.max(vw, vh));
                int w = Math.max(2, Math.round(vw * k)), h = Math.max(2, Math.round(vh * k));
                if (f.back == null || f.back.getWidth() != w || f.back.getHeight() != h) {
                    f.back = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                }
                f.view.getBitmap(f.back);
                synchronized (f) {
                    Bitmap t = f.front;
                    f.front = f.back;
                    f.back = t;
                    f.seenMs = now;
                }
                String o = DcrSpeaking.ownerOf(f.view);
                if (o != null) f.owner = o;
                lastVideoMs = now;
            } catch (Throwable t) {
                DcrLog.e("кадр видео", t);
            }
        }
    }

    private static boolean visible(View v) {
        if (!v.isAttachedToWindow() || !v.isShown() || v.getWidth() < 60 || v.getHeight() < 60) return false;
        if (!((TextureView) v).isAvailable()) return false;
        Rect r = new Rect();
        return v.getGlobalVisibleRect(r) && r.width() > 40 && r.height() > 40;
    }

    private static void find() {
        List<TextureView> found = new ArrayList<>();
        if (DcrSpeaking.videoHooked) {
            for (View v : DcrSpeaking.videoViews()) if (v instanceof TextureView) found.add((TextureView) v);
        } else {
            Activity a = DcrOverlay.resumedActivity();
            if (a != null) collect(a.getWindow().peekDecorView(), found, new int[]{6000});
        }
        synchronized (feeds) {
            for (TextureView v : found) {
                boolean have = false;
                for (Feed f : feeds) have |= f.view == v;
                if (!have && visible(v)) feeds.add(new Feed(v));
            }
            while (feeds.size() > 12) feeds.remove(0);
        }
    }

    private static void collect(View v, List<TextureView> out, int[] budget) {
        if (v == null || budget[0]-- <= 0 || v.getVisibility() != View.VISIBLE) return;
        if (v instanceof TextureView) out.add((TextureView) v);
        else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out, budget);
        }
    }

    /** Все видео для кадра: живые и последние кадры тех, кто ещё стримит. */
    static List<Feed> current(List<DcrGateway.VoiceMember> members) {
        List<Feed> out = new ArrayList<>();
        synchronized (feeds) {
            attribute(members);
            for (int i = feeds.size() - 1; i >= 0; i--) {
                Feed f = feeds.get(i);
                if (f.seenMs == 0 || f.live()) continue;
                boolean held = false, again = false;
                for (DcrGateway.VoiceMember m : members) held |= m.id.equals(f.owner) && (m.streaming || m.video);
                for (Feed o : feeds) again |= o != f && o.live() && f.owner != null && f.owner.equals(o.owner);
                long age = SystemClock.elapsedRealtime() - f.seenMs;
                if (again || !held && age > (DcrOverlay.isAppInForeground() ? 3000 : 20000)) feeds.remove(i);
            }
            for (Feed f : feeds) if (f.seenMs != 0 && out.size() < 9) out.add(f);
        }
        return out;
    }

    /** Одно видео без хозяина и один стримящий без видео — это его демка. */
    private static void attribute(List<DcrGateway.VoiceMember> members) {
        Feed free = null;
        int n = 0;
        for (Feed f : feeds) if (f.live() && f.owner == null) {
            free = f;
            n++;
        }
        if (n != 1) return;
        String who = null;
        int k = 0;
        for (DcrGateway.VoiceMember m : members) {
            if (m.me || !(m.streaming || m.video)) continue;
            boolean taken = false;
            for (Feed f : feeds) taken |= f.live() && m.id.equals(f.owner);
            if (!taken) {
                who = m.id;
                k++;
            }
        }
        if (k == 1) free.owner = who;
    }

    /** Видно ли сейчас на экране хоть одно видео звонка (и когда запись не идёт). */
    static boolean onScreen() {
        for (View v : DcrSpeaking.videoViews()) if (v instanceof TextureView && visible(v)) return true;
        return recentVideo();
    }

    static boolean recentVideo() { return lastVideoMs != 0 && SystemClock.elapsedRealtime() - lastVideoMs < 2000; }

    static void clear() {
        synchronized (feeds) {
            feeds.clear();
        }
        lastVideoMs = 0;
    }
}

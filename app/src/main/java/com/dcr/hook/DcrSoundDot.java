package com.dcr.hook;

import android.app.Activity;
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
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.List;

import static com.dcr.hook.DcrTabs.alpha;
import static com.dcr.hook.DcrUi.*;

/** «Точка быстрых звуков»: вторая плавающая кнопка; тап — карточка с ★ и папками, удержание — стоп. */
final class DcrSoundDot {
    private DcrSoundDot() {}

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Activity owner;
    private static FrameLayout dot, circle;
    private static DcrDrag drag;
    private static View card;
    private static Boolean paintedPlaying;
    private static final Runnable autoClose = DcrSoundDot::collapse;

    static boolean enabled() { return DcrPrefs.bool("sp_dot", false); }

    static void setEnabled(boolean on) {
        DcrPrefs.putBool("sp_dot", on);
        sync();
    }

    /** Главный поток: показать на текущем экране Discord или убрать. */
    static void sync() {
        Activity a = DcrOverlay.pillActivity();
        if (dot != null && (a != owner || !enabled())) remove();
        if (a == null || !enabled()) return;
        if (dot == null) attach(a);
        else drag.keepEdge(dot);
        paint();
    }

    private static WindowManager.LayoutParams params(String title, int flags) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | flags, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.setTitle(title);
        return lp;
    }

    private static void attach(Activity a) {
        try {
            FrameLayout box = new FrameLayout(a);
            box.setPadding(dp(a, 4), dp(a, 4), dp(a, 4), dp(a, 4));
            circle = new FrameLayout(a);
            box.addView(circle, new FrameLayout.LayoutParams(dp(a, 46), dp(a, 46)));
            WindowManager.LayoutParams lp = params("DCRSoundDot", 0);
            drag = new DcrDrag(a, lp, circle, "dot", 250, true, () -> {
                if (card != null) collapse();
                else expand();
            }, () -> {
                if (DcrAudioHook.isSoundpadPlaying()) DcrSounds.stop();
            });
            box.setOnTouchListener(drag);
            a.getWindowManager().addView(box, lp);
            box.post(() -> drag.keepEdge(box));
            dot = box;
            owner = a;
            paintedPlaying = null;
        } catch (Throwable t) {
            DcrLog.e("sound dot", t);
        }
    }

    private static void paint() {
        if (dot == null) return;
        boolean on = DcrAudioHook.isSoundpadPlaying() || card != null;
        if (paintedPlaying != null && paintedPlaying == on) return;
        paintedPlaying = on;
        circle.removeAllViews();
        circle.setBackground(roundStroke(androidMix(), dp(owner, 23), dp(owner, 1), 0x24FFFFFF));
        IconView iv = new IconView(owner, on ? IconView.WAVE : IconView.NOTE, on ? YELLOW : 0xFFFFFFFF);
        circle.addView(iv, new FrameLayout.LayoutParams(dp(owner, 20), dp(owner, 20), Gravity.CENTER));
    }

    /** Фиолетовый поверх почти чёрного: виден на любом фоне. */
    private static int androidMix() { return 0xE0000000 | lerpColor(0x101014, 0x8E7CF0, 0.38f) & 0xFFFFFF; }

    static void ownerGone(Activity a) {
        if (owner == a) remove();
    }

    private static void remove() {
        collapseNow();
        View v = dot;
        dot = null;
        if (v != null) detach(v);
        owner = null;
    }

    private static void detach(View v) {
        try {
            ((Activity) v.getContext()).getWindowManager().removeViewImmediate(v);
        } catch (Throwable ignored) {
            // окно уже снято
        }
    }

    /* ================================ карточка ================================ */

    static LinearLayout buildCard(Activity a) {
        LinearLayout c = vbox(a);
        c.setBackground(roundStroke(0xF50D0D10, dp(a, 20), dp(a, 1), 0x1AFFFFFF));
        c.setClipToOutline(true);
        fill(a, c);
        return c;
    }

    private static void fill(Activity a, LinearLayout c) {
        c.removeAllViews();
        String sel = DcrSounds.selected(DcrSounds.DOT_FOLDER);
        List<File> sounds = sel == null ? DcrSounds.quick() : DcrSounds.list(sel);
        LinearLayout head = hbox(a);
        head.setPadding(dp(a, 14), 0, dp(a, 6), 0);
        head.setMinimumHeight(dp(a, 40));
        TextView t = text(a, sel == null ? "Быстрые звуки" : DcrSounds.folder(sel).name + " · " + sounds.size(), 14, TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(t, weight(1));
        FrameLayout all = new FrameLayout(a);
        all.setContentDescription("Весь саундпад");
        all.addView(new IconView(a, IconView.LIST, TEXT2), new FrameLayout.LayoutParams(dp(a, 17), dp(a, 17), Gravity.CENTER));
        onTap(all, v -> {
            collapse();
            DcrSoundsUi.showAll(a);
        });
        head.addView(all, lp(dp(a, 36), dp(a, 36)));
        c.addView(head);
        if (!DcrSounds.folders().isEmpty()) {
            c.addView(DcrSoundsUi.folderBar(a, DcrSounds.DOT_FOLDER, true), lpMargins(-1, -2, dp(a, 10), 0, dp(a, 4), dp(a, 6)));
        }
        String playing = DcrAudioHook.soundpadName();
        if (sounds.isEmpty()) {
            TextView e = text(a, sel == null ? "Отметь звуки ★ в саундпаде — появятся здесь. Недавние тоже тут."
                    : "Папка пустая — добавь звуки в саундпаде", 13, TEXT3, false);
            e.setPadding(dp(a, 14), dp(a, 6), dp(a, 14), dp(a, 14));
            c.addView(e);
        } else {
            LinearLayout list = vbox(a);
            for (File s : sounds) {
                boolean on = s.getName().equals(playing);
                LinearLayout row = hbox(a);
                row.setMinimumHeight(dp(a, 48));
                row.setPadding(dp(a, 12), 0, dp(a, 14), 0);
                FrameLayout ic = new FrameLayout(a);
                ic.setBackground(round(alpha(on ? GREEN : PURPLE, 0.2f), dp(a, 15)));
                ic.addView(new IconView(a, on ? IconView.STOP : DcrSounds.loop(s.getName()) ? IconView.REPEAT : IconView.PLAY, on ? GREEN : PURPLE),
                        new FrameLayout.LayoutParams(dp(a, 13), dp(a, 13), Gravity.CENTER));
                row.addView(ic, lp(dp(a, 30), dp(a, 30)));
                TextView n = text(a, DcrSounds.title(s), 15, on ? GREEN : TEXT, true);
                n.setSingleLine(true);
                n.setEllipsize(TextUtils.TruncateAt.END);
                n.setPadding(dp(a, 10), 0, 0, 0);
                row.addView(n, weight(1));
                if (sel != null && DcrSounds.fav(s.getName())) row.addView(new IconView(a, IconView.STAR, YELLOW), lp(dp(a, 10), dp(a, 10)));
                DcrTabs.tappable(row, v -> DcrSounds.toggle(s, err ->
                        DcrBanner.show(IconView.NOTE, RED, "Не удалось открыть звук", err)));
                list.addView(row);
            }
            ScrollView sv = new ScrollView(a);
            sv.setVerticalScrollBarEnabled(false);
            sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            sv.addView(list);
            int free = a.getResources().getDisplayMetrics().heightPixels / dp(a, 48) - 6;
            int rows = Math.min(sounds.size(), Math.max(3, Math.min(7, free)));
            c.addView(sv, new LinearLayout.LayoutParams(-1, dp(a, 48) * rows));
        }
        if (playing != null) {
            LinearLayout stop = bigButton(a, IconView.STOP, "Остановить", alpha(RED, 0.16f), 0xFFFF9A9D);
            stop.setMinimumHeight(dp(a, 42));
            onTap(stop, v -> DcrSounds.stop());
            c.addView(stop, lpMargins(-1, -2, dp(a, 10), dp(a, 8), dp(a, 10), dp(a, 10)));
        }
    }

    private static void expand() {
        Activity a = owner;
        if (a == null) return;
        try {
            FrameLayout box = new FrameLayout(a);
            LinearLayout c = buildCard(a);
            box.addView(c, new FrameLayout.LayoutParams(dp(a, 264), -2));
            WindowManager.LayoutParams lp = params("DCRSoundCard", WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH);
            int w = a.getWindow().getDecorView().getWidth(), side = dp(a, 58);
            lp.x = drag.right ? Math.max(dp(a, 8), w - dp(a, 264) - side) : side;
            lp.y = drag.lp.y;
            box.setOnTouchListener((v, e) -> {
                if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                    // тап по самой точке закрывает карточку сам — не открываем её тут же снова
                    main.postDelayed(DcrSoundDot::collapse, 120);
                }
                keepOpen();
                return false;
            });
            a.getWindowManager().addView(box, lp);
            card = box;
            c.setPivotX(drag.right ? dp(a, 264) : 0);
            c.setPivotY(dp(a, 20));
            c.setAlpha(0f);
            c.setScaleX(0.8f);
            c.setScaleY(0.8f);
            c.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(DcrSheet.SPRING).start();
            box.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int maxY = a.getWindow().getDecorView().getHeight() - v.getHeight() - dp(a, 40);
                if (lp.y > maxY) {
                    lp.y = Math.max(dp(a, 40), maxY);
                    v.post(() -> {
                        try {
                            a.getWindowManager().updateViewLayout(v, lp);
                        } catch (Throwable ignored) {
                            // окно снято
                        }
                    });
                }
            });
            keepOpen();
            paint();
        } catch (Throwable t) {
            DcrLog.e("sound card", t);
        }
    }

    private static void keepOpen() {
        main.removeCallbacks(autoClose);
        main.postDelayed(autoClose, 20_000);
    }

    private static void collapse() {
        View v = card;
        if (v == null) return;
        card = null;
        main.removeCallbacks(autoClose);
        ((FrameLayout) v).getChildAt(0).animate().alpha(0f).scaleX(0.85f).scaleY(0.85f).setDuration(180).setInterpolator(EASE_IN)
                .withEndAction(() -> detach(v)).start();
        paint();
    }

    private static void collapseNow() {
        View v = card;
        card = null;
        main.removeCallbacks(autoClose);
        if (v != null) detach(v);
    }

    /** Звук начался, кончился, переименован — обновить карточку и точку. */
    static void refresh() {
        main.post(() -> {
            if (card != null && owner != null) {
                fill(owner, (LinearLayout) ((FrameLayout) card).getChildAt(0));
                keepOpen();
            }
            paint();
        });
    }
}

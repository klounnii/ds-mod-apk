package com.dcr.hook;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.dcr.core.DcrVoiceFx;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import static com.dcr.hook.DcrUi.*;

/**
 * Главное меню в стиле iOS-версии: шторка «klounnii» с вкладками Запись / Голос / Звуки / Ещё,
 * карточки «Записать звонок», «В войсе», «Окно войса», «Откат», «Сохранённые записи».
 */
final class DcrSheet {
    private DcrSheet() {}

    static final Handler main = new Handler(Looper.getMainLooper());
    private static int lastTab;
    private static Dialog openMain;
    private static Runnable soundsChanged;

    static String fxName(int p) {
        return DcrVoiceFx.presetNameRu(p);
    }

    /* =============================== каркас шторки =============================== */

    static final class Frame {
        final Activity activity;
        final Dialog dialog;
        final FrameLayout root;
        final View scrim;
        final LinearLayout sheet;
        final LinearLayout extra;
        final LinearLayout body;
        final DragScroll scroll;
        final List<Runnable> updaters = new ArrayList<>();
        private final Runnable ticker;
        private final int maxScrollH;
        private boolean closing;
        private Runnable afterClose;

        Frame(Activity a, View tile, String title, String subtitle) {
            activity = a;
            Context c = a;
            dialog = new Dialog(a, android.R.style.Theme_Translucent_NoTitleBar) {
                @Override
                public void onBackPressed() {
                    close();
                }
            };
            root = new FrameLayout(c);
            scrim = new View(c);
            scrim.setBackgroundColor(0x8C000000);
            scrim.setAlpha(0f);
            scrim.setOnClickListener(v -> close());
            root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

            sheet = vbox(c);
            sheet.setTag("dcr_sheet");
            float r = dp(c, 30);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF50C0C0E);
            bg.setCornerRadius(r);
            bg.setStroke(Math.max(1, dp(c, 1)), 0x16FFFFFF);
            sheet.setBackground(bg);
            sheet.setClipToOutline(true);
            sheet.setElevation(dp(c, 12));
            sheet.setClickable(true);
            sheet.setPadding(dp(c, 16), dp(c, 6), dp(c, 16), dp(c, 16));
            FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
            slp.setMargins(dp(c, 10), 0, dp(c, 10), dp(c, 10));
            root.addView(sheet, slp);

            LinearLayout grab = vbox(c);
            View handle = new View(c);
            handle.setBackground(round(0xFF48494E, dp(c, 2.5f)));
            LinearLayout.LayoutParams hp = lpMargins(dp(c, 36), dp(c, 5), 0, 0, 0, dp(c, 14));
            hp.gravity = Gravity.CENTER_HORIZONTAL;
            grab.addView(handle, hp);

            LinearLayout header = hbox(c);
            if (tile != null) header.addView(tile);
            LinearLayout texts = vbox(c);
            texts.setPadding(tile != null ? dp(c, 12) : dp(c, 4), 0, dp(c, 8), 0);
            TextView t = text(c, title, 20, TEXT, true);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            texts.addView(t);
            if (subtitle != null) {
                TextView s = text(c, subtitle, 13, TEXT2, false);
                s.setPadding(0, dp(c, 4), 0, 0);
                texts.addView(s);
            }
            header.addView(texts, weight(1));
            FrameLayout close = new FrameLayout(c);
            close.setBackground(round(0xFF2B2C30, dp(c, 15)));
            IconView x = new IconView(c, IconView.CLOSE, 0xFFA1A5AD);
            close.addView(x, new FrameLayout.LayoutParams(dp(c, 11), dp(c, 11), Gravity.CENTER));
            onTap(close, v -> close());
            header.addView(close, lp(dp(c, 30), dp(c, 30)));
            grab.addView(header);
            sheet.addView(grab);

            extra = vbox(c);
            sheet.addView(extra, lpMargins(-1, -2, 0, dp(c, 16), 0, 0));

            int screenH = c.getResources().getDisplayMetrics().heightPixels;
            maxScrollH = (int) (screenH * 0.70f);
            scroll = new DragScroll(c, this, maxScrollH);
            body = vbox(c);
            body.setPadding(0, dp(c, 2), 0, dp(c, 4));
            scroll.addView(body);
            sheet.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
            DragHelper drag = new DragHelper(this);
            grab.setOnTouchListener((v, e) -> drag.onTouch(e));

            final int gapBottom = dp(c, 10);
            root.setOnApplyWindowInsetsListener((v, ins) -> {
                FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) sheet.getLayoutParams();
                int want = gapBottom + ins.getSystemWindowInsetBottom();
                if (p.bottomMargin != want) {
                    p.bottomMargin = want;
                    sheet.setLayoutParams(p);
                }
                return ins;
            });
            dialog.setContentView(root);
            ticker = new Runnable() {
                @Override
                public void run() {
                    if (!dialog.isShowing()) return;
                    runUpdaters();
                    main.postDelayed(this, 500);
                }
            };
        }

        /** Насколько уехать вниз, чтобы карточка полностью скрылась (учитывая отступ снизу). */
        float offscreen() {
            return sheet.getHeight() + ((FrameLayout.LayoutParams) sheet.getLayoutParams()).bottomMargin + dp(activity, 8);
        }

        void runUpdaters() {
            for (Runnable u : new ArrayList<>(updaters)) {
                try {
                    u.run();
                } catch (Throwable t) {
                    DcrLog.e("ui update", t);
                }
            }
        }

        void show() {
            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setWindowAnimations(0);
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                w.setStatusBarColor(Color.TRANSPARENT);
                w.setNavigationBarColor(Color.TRANSPARENT);
                if (Build.VERSION.SDK_INT >= 30) {
                    w.setDecorFitsSystemWindows(false);
                } else {
                    w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
                }
            }
            sheet.setVisibility(View.INVISIBLE);
            try {
                dialog.show();
            } catch (Throwable t) {
                DcrLog.e("sheet show", t);
                return;
            }
            if (w != null) w.setLayout(-1, -1);
            runUpdaters();
            main.postDelayed(ticker, 500);
            sheet.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    sheet.getViewTreeObserver().removeOnPreDrawListener(this);
                    sheet.setTranslationY(offscreen());
                    sheet.setVisibility(View.VISIBLE);
                    sheet.animate().translationY(0).setDuration(460).setInterpolator(SPRING).start();
                    scrim.animate().alpha(1f).setDuration(320).setInterpolator(EASE).start();
                    return true;
                }
            });
        }

        /** Плавно убрать шторку вниз (как в iOS) и закрыть окно. */
        void close() {
            closeWithVelocity(0);
        }

        void dismiss() {
            close();
        }

        /** Закрыть, а после анимации выполнить действие (например, открыть другую шторку). */
        void closeThen(Runnable r) {
            afterClose = r;
            close();
        }

        void closeWithVelocity(float vy) {
            if (closing) return;
            closing = true;
            float dist = Math.max(1, offscreen() - sheet.getTranslationY());
            long dur = vy > 0 ? (long) Math.max(140, Math.min(300, dist / vy * 1000f)) : 300;
            sheet.animate().translationY(offscreen()).setDuration(dur)
                    .setInterpolator(vy > 0 ? EASE_OUT : EASE_IN).withEndAction(() -> {
                        try {
                            dialog.dismiss();
                        } catch (Throwable ignored) {
                            // окно уже снято
                        }
                        if (afterClose != null) afterClose.run();
                    }).start();
            scrim.animate().alpha(0f).setDuration(dur).setInterpolator(EASE).start();
        }

        void dragTo(float dy) {
            float ty = dy >= 0 ? dy : -rubber(-dy);
            sheet.setTranslationY(ty);
            scrim.setAlpha(1f - Math.max(0f, Math.min(1f, ty / Math.max(1, sheet.getHeight()))) * 0.9f);
        }

        private float rubber(float d) {
            float lim = dp(activity, 24);
            return lim * (1f - 1f / (d / lim * 0.55f + 1f));
        }

        void release(float vy) {
            float ty = sheet.getTranslationY();
            if (ty > sheet.getHeight() * 0.28f || vy > dp(activity, 900)) {
                closeWithVelocity(Math.max(vy, dp(activity, 900)));
            } else {
                sheet.animate().translationY(0).setDuration(380).setInterpolator(SPRING).start();
                scrim.animate().alpha(1f).setDuration(250).start();
            }
        }

        /** Сменить содержимое с плавной сменой высоты шторки и проявлением. */
        void swapBody(Runnable rebuild) {
            int oldH = scroll.getHeight();
            rebuild.run();
            if (oldH <= 0 || !dialog.isShowing()) return;
            int w = scroll.getWidth();
            scroll.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(maxScrollH, View.MeasureSpec.AT_MOST));
            int newH = scroll.getMeasuredHeight();
            body.setAlpha(0f);
            body.animate().alpha(1f).setDuration(220).setInterpolator(EASE).start();
            if (newH == oldH) return;
            ViewGroup.LayoutParams p = scroll.getLayoutParams();
            p.height = oldH;
            scroll.setLayoutParams(p);
            ValueAnimator an = ValueAnimator.ofInt(oldH, newH);
            an.setDuration(340);
            an.setInterpolator(EASE_OUT);
            an.addUpdateListener(x -> {
                p.height = (Integer) x.getAnimatedValue();
                scroll.setLayoutParams(p);
            });
            an.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    p.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                    scroll.setLayoutParams(p);
                }
            });
            an.start();
        }
    }

    /** iOS-подобная «пружина» без отскока. */
    static final android.view.animation.Interpolator SPRING = new android.view.animation.PathInterpolator(0.16f, 1f, 0.3f, 1f);

    /** Перетаскивание шторки пальцем: следует за пальцем, учитывает скорость броска. */
    static final class DragHelper {
        private final Frame f;
        private float startY;
        private android.view.VelocityTracker vt;

        DragHelper(Frame f) { this.f = f; }

        boolean onTouch(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startY = e.getRawY();
                    f.sheet.animate().cancel();
                    vt = android.view.VelocityTracker.obtain();
                    track(e);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    track(e);
                    f.dragTo(e.getRawY() - startY);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    track(e);
                    float vy = 0;
                    if (vt != null) {
                        vt.computeCurrentVelocity(1000);
                        vy = vt.getYVelocity();
                        vt.recycle();
                        vt = null;
                    }
                    f.release(vy);
                    return true;
                }
                default:
                    return false;
            }
        }

        void begin(float rawY) {
            startY = rawY;
            if (vt == null) vt = android.view.VelocityTracker.obtain();
        }

        void track(MotionEvent e) {
            if (vt == null) return;
            MotionEvent c = MotionEvent.obtain(e);
            c.setLocation(e.getRawX(), e.getRawY());
            vt.addMovement(c);
            c.recycle();
        }
    }

    /** Прокрутка, из которой можно потянуть шторку вниз, когда список уже наверху (как в iOS). */
    static final class DragScroll extends android.widget.ScrollView {
        private final int maxH;
        private final DragHelper drag;
        private final int slop;
        private float downY;
        private boolean dragging;

        DragScroll(Context c, Frame f, int maxH) {
            super(c);
            this.maxH = maxH;
            this.drag = new DragHelper(f);
            this.slop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
        }

        @Override
        protected void onMeasure(int w, int h) {
            int mode = MeasureSpec.getMode(h);
            int size = MeasureSpec.getSize(h);
            if (mode == MeasureSpec.EXACTLY) super.onMeasure(w, MeasureSpec.makeMeasureSpec(Math.min(size, maxH), MeasureSpec.EXACTLY));
            else super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY = e.getRawY();
                    dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging && getScrollY() <= 0 && e.getRawY() - downY > slop) {
                        dragging = true;
                        drag.begin(e.getRawY());
                        return true;
                    }
                    break;
                default:
                    break;
            }
            return super.onInterceptTouchEvent(e);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!dragging && e.getActionMasked() == MotionEvent.ACTION_MOVE && getScrollY() <= 0
                    && e.getRawY() - downY > slop) {
                dragging = true;
                drag.begin(e.getRawY());
            }
            if (dragging) {
                drag.track(e);
                if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    dragging = false;
                    MotionEvent up = MotionEvent.obtain(e);
                    drag.onTouch(up);
                    up.recycle();
                } else if (e.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    drag.onTouch(e);
                }
                return true;
            }
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) downY = e.getRawY();
            return super.onTouchEvent(e);
        }
    }

    static String mmss(long sec) {
        if (sec < 0) sec = 0;
        if (sec >= 3600) return String.format(Locale.US, "%d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60);
        return String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
    }

    static void toast(Context c, String s) {
        Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
    }

    static Activity top(Activity fallback) {
        Activity a = DcrOverlay.currentActivity();
        return a != null ? a : fallback;
    }

    /* ================================ главное меню ================================ */

    /** Панель вкладок как в iOS: высота 50, белая плашка под выбранной, иконка над подписью. */
    static final class TabBar extends FrameLayout {
        final View indicator;
        final LinearLayout row;
        final List<View> cells = new ArrayList<>();
        final List<IconView> icons = new ArrayList<>();
        final List<TextView> labels = new ArrayList<>();
        final TextView badge;
        int selected;
        private boolean moving;

        TabBar(Context c, String[] names, int[] iconIds, int sel) {
            super(c);
            selected = sel;
            setBackground(round(0x0DFFFFFF, dp(c, 16)));
            setClipChildren(false);
            indicator = new View(c);
            indicator.setBackground(round(Color.WHITE, dp(c, 12)));
            addView(indicator, new FrameLayout.LayoutParams(0, 0));
            row = hbox(c);
            row.setClipChildren(false);
            addView(row, new FrameLayout.LayoutParams(-1, -1));
            for (int i = 0; i < names.length; i++) {
                FrameLayout cell = new FrameLayout(c);
                cell.setClipChildren(false);
                LinearLayout tab = vbox(c);
                tab.setGravity(Gravity.CENTER);
                IconView iv = new IconView(c, iconIds[i], i == sel ? 0xFF0A0A0B : TEXT2);
                LinearLayout.LayoutParams ip = lp(dp(c, 15), dp(c, 15));
                ip.gravity = Gravity.CENTER_HORIZONTAL;
                tab.addView(iv, ip);
                TextView tl = text(c, names[i], 11, i == sel ? 0xFF0A0A0B : TEXT2, true);
                tl.setSingleLine(true);
                tl.setGravity(Gravity.CENTER);
                tab.addView(tl, lpMargins(-2, -2, 0, dp(c, 2), 0, 0));
                cell.addView(tab, new FrameLayout.LayoutParams(-1, -1));
                row.addView(cell, new LinearLayout.LayoutParams(0, -1, 1f));
                cells.add(cell);
                icons.add(iv);
                labels.add(tl);
            }
            badge = text(c, "", 10, Color.WHITE, true);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(round(RED, dp(c, 8)));
            badge.setMinWidth(dp(c, 16));
            badge.setPadding(dp(c, 4), 0, dp(c, 4), 0);
            badge.setVisibility(View.GONE);
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, dp(c, 16), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            bp.setMargins(dp(c, 20), dp(c, 5), 0, 0);
            ((FrameLayout) cells.get(cells.size() - 1)).addView(badge, bp);
        }

        @Override
        protected void onMeasure(int w, int h) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(dp(getContext(), 50), MeasureSpec.EXACTLY));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            int inset = dp(getContext(), 4);
            int cellW = (r - l) / Math.max(1, cells.size());
            int iw = cellW - inset * 2, ih = (b - t) - inset * 2;
            indicator.measure(MeasureSpec.makeMeasureSpec(iw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ih, MeasureSpec.EXACTLY));
            indicator.layout(inset, inset, inset + iw, inset + ih);
            if (!moving) indicator.setTranslationX(cellW * selected);
        }

        void select(int idx, boolean animate) {
            int prev = selected;
            selected = idx;
            int cellW = getWidth() / Math.max(1, cells.size());
            if (animate && cellW > 0) {
                moving = true;
                indicator.animate().translationX(cellW * idx).setDuration(380).setInterpolator(SPRING)
                        .withEndAction(() -> moving = false).start();
                ValueAnimator ca = ValueAnimator.ofFloat(0f, 1f);
                ca.setDuration(240);
                ca.addUpdateListener(x -> {
                    float tt = (Float) x.getAnimatedValue();
                    tint(prev, lerpColor(0xFF0A0A0B, TEXT2, tt));
                    tint(idx, lerpColor(TEXT2, 0xFF0A0A0B, tt));
                });
                ca.start();
            } else {
                indicator.setTranslationX(cellW * idx);
                for (int i = 0; i < cells.size(); i++) tint(i, i == idx ? 0xFF0A0A0B : TEXT2);
            }
        }

        private void tint(int i, int color) {
            icons.get(i).setColor(color);
            labels.get(i).setTextColor(color);
        }
    }

    static void show(Activity a) {
        if (a == null || a.isFinishing()) return;
        if (openMain != null && openMain.isShowing()) return;
        FrameLayout logo = new FrameLayout(a);
        logo.setBackground(roundStroke(Color.BLACK, dp(a, 12), dp(a, 1), 0x2EFFFFFF));
        logo.addView(new IconView(a, IconView.LOGO, Color.WHITE), new FrameLayout.LayoutParams(dp(a, 30), dp(a, 30), Gravity.CENTER));
        logo.setLayoutParams(lp(dp(a, 44), dp(a, 44)));
        Frame f = new Frame(a, logo, "klounnii", "запись · голос · звуки · логи");
        openMain = f.dialog;

        String[] names = {"Запись", "Голос", "Звуки", "Ещё"};
        int[] icons = {IconView.RECORD, IconView.WAVE, IconView.NOTE, IconView.MORE};
        TabBar bar = new TabBar(a, names, icons, lastTab);
        f.extra.addView(bar, lpMargins(-1, dp(a, 50), 0, 0, 0, dp(a, 14)));

        java.util.function.IntConsumer build = idx -> {
            f.updaters.clear();
            f.body.removeAllViews();
            f.scroll.scrollTo(0, 0);
            soundsChanged = null;
            try {
                switch (idx) {
                    case 1: DcrTabs.buildVoice(f); break;
                    case 2: DcrTabs.buildSounds(f); break;
                    case 3: DcrTabs.buildMore(f); break;
                    default: DcrTabs.buildRecord(f); break;
                }
            } catch (Throwable t) {
                DcrLog.e("tab " + idx, t);
                f.body.addView(text(a, "Ошибка вкладки: " + t, 13, RED, false));
            }
            f.runUpdaters();
        };
        Runnable badgeUpdate = () -> {
            int del = DcrGateway.logCount(DcrGateway.KIND_DELETED);
            int seen = (int) DcrPrefs.longVal("seen_deleted", 0);
            int unseen = Math.max(0, del - seen);
            if (bar.selected == 3 && unseen > 0) {
                DcrPrefs.putLong("seen_deleted", del);
                unseen = 0;
            }
            bar.badge.setText(unseen > 99 ? "99+" : String.valueOf(unseen));
            bar.badge.setVisibility(unseen > 0 ? View.VISIBLE : View.GONE);
        };
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            bar.cells.get(i).setOnClickListener(v -> {
                if (bar.selected == idx) return;
                lastTab = idx;
                v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                bar.select(idx, true);
                f.swapBody(() -> build.accept(idx));
                badgeUpdate.run();
            });
        }
        bar.select(lastTab, false);
        build.accept(lastTab);
        badgeUpdate.run();
        Runnable gwListener = () -> {
            badgeUpdate.run();
            f.runUpdaters();
        };
        DcrGateway.addListener(gwListener);

        f.dialog.setOnDismissListener(d -> {
            if (openMain == f.dialog) openMain = null;
            soundsChanged = null;
            DcrGateway.removeListener(gwListener);
        });
        f.show();
    }

    static void onSoundsChanged() {
        if (soundsChanged != null) soundsChanged.run();
    }

    static void setSoundsChanged(Runnable r) {
        soundsChanged = r;
    }

    /* =============================== вспомогательные шторки =============================== */

    static void message(Activity a, String title, String text) {
        if (a == null || a.isFinishing()) return;
        Frame f = new Frame(a, null, title, null);
        TextView t = text(a, text, 15, TEXT2, false);
        t.setLineSpacing(0, 1.15f);
        t.setPadding(dp(a, 4), 0, dp(a, 4), dp(a, 14));
        f.body.addView(t);
        LinearLayout ok = bigButton(a, 0, "Понятно", CHIP, TEXT);
        onTap(ok, v -> f.dismiss());
        f.body.addView(ok);
        f.show();
    }

    static void confirm(Activity a, String title, String text, String action, Runnable onYes) {
        if (a == null || a.isFinishing()) return;
        Frame f = new Frame(a, null, title, text);
        LinearLayout yes = bigButton(a, IconView.TRASH, action, RED, Color.WHITE);
        onTap(yes, v -> f.closeThen(onYes));
        f.body.addView(yes, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout no = bigButton(a, 0, "Отмена", CHIP, TEXT);
        onTap(no, v -> f.dismiss());
        f.body.addView(no);
        f.show();
    }

    static void startSafely(Activity a, Intent i) {
        try {
            a.startActivity(i);
        } catch (Throwable t) {
            DcrLog.e("startActivity", t);
            toast(a, "Нет приложения для этого действия");
        }
    }

    private static View itemTile(Activity a, DcrRecordingStore.Item it, int size) {
        if (it.name.startsWith("Replay_")) return tile(a, YELLOW, IconView.HISTORY, Color.BLACK, size);
        if (it.name.toLowerCase(Locale.US).endsWith(".mp4")) return tile(a, RED, IconView.VIDEO, Color.WHITE, size);
        return tile(a, 0xFF23A55A, IconView.WAVE, Color.WHITE, size);
    }

    static void showSaved(Activity a, DcrRecordingStore.Item item) {
        if (a == null || a.isFinishing()) return;
        Frame f = new Frame(a, tile(a, GREEN, IconView.CHECK, Color.WHITE, 44), "Сохранено",
                "Загрузки/" + DcrRecordingStore.FOLDER);
        LinearLayout c = card(a);
        Row r = row(a, itemTile(a, item, 40), item.name,
                String.format(Locale.US, "%.1f МБ", item.size / (1024.0 * 1024.0)), null);
        r.title.setTextSize(14);
        c.addView(r.root);
        f.body.addView(c, cardLp(a));
        LinearLayout share = bigButton(a, IconView.SHARE, "Поделиться", BLURPLE, Color.WHITE);
        onTap(share, v -> startSafely(a, DcrRecordingStore.shareIntent(item)));
        f.body.addView(share, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout open = bigButton(a, IconView.PLAY, "Открыть", CHIP, TEXT);
        onTap(open, v -> startSafely(a, DcrRecordingStore.openIntent(item)));
        f.body.addView(open, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout done = bigButton(a, 0, "Готово", CHIP, TEXT2);
        onTap(done, v -> f.dismiss());
        f.body.addView(done);
        f.show();
    }

    static void showRecordings(Activity a) {
        if (a == null || a.isFinishing()) return;
        Frame f = new Frame(a, tile(a, FOLDER_BG, IconView.FOLDER, YELLOW, 44), "Сохранённые записи",
                "Загрузки/" + DcrRecordingStore.FOLDER);
        TextView loading = text(a, "Загрузка…", 14, TEXT2, false);
        loading.setPadding(dp(a, 4), dp(a, 8), 0, dp(a, 8));
        f.body.addView(loading);
        f.show();
        final Context app = a.getApplicationContext();
        SimpleDateFormat df = new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US);
        Runnable[] reload = new Runnable[1];
        reload[0] = () -> new Thread(() -> {
            List<DcrRecordingStore.Item> list = DcrRecordingStore.list(app, DcrRecorderEngine.get().activeFileName());
            main.post(() -> {
                f.body.removeAllViews();
                if (list.isEmpty()) {
                    LinearLayout e = card(a);
                    e.addView(text(a, "Записей пока нет. Нажми «Записать звонок» или сохрани откат.", 14, TEXT2, false));
                    f.body.addView(e, cardLp(a));
                    return;
                }
                for (DcrRecordingStore.Item it : list) {
                    LinearLayout c = card(a);
                    c.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
                    Row r = row(a, itemTile(a, it, 40), it.name, String.format(Locale.US, "%.1f МБ · %s",
                            it.size / (1024.0 * 1024.0), df.format(new Date(it.dateMs))), chevron(a));
                    r.title.setTextSize(14);
                    r.title.setSingleLine(true);
                    r.title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                    c.addView(r.root);
                    c.setBackground(pressable(roundStroke(CARD, dp(a, 18), dp(a, 1), CARD_STROKE), dp(a, 18)));
                    onTap(c, v -> itemActions(a, it, reload[0]));
                    f.body.addView(c, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
                }
            });
        }, "dcr-list").start();
        reload[0].run();
    }

    private static void itemActions(Activity a, DcrRecordingStore.Item it, Runnable reload) {
        Frame f = new Frame(a, itemTile(a, it, 44), it.name,
                String.format(Locale.US, "%.1f МБ", it.size / (1024.0 * 1024.0)));
        LinearLayout share = bigButton(a, IconView.SHARE, "Поделиться / отправить", BLURPLE, Color.WHITE);
        onTap(share, v -> {
            f.dismiss();
            startSafely(a, DcrRecordingStore.shareIntent(it));
        });
        f.body.addView(share, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout open = bigButton(a, IconView.PLAY, "Открыть", CHIP, TEXT);
        onTap(open, v -> {
            f.dismiss();
            startSafely(a, DcrRecordingStore.openIntent(it));
        });
        f.body.addView(open, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout del = bigButton(a, IconView.TRASH, "Удалить", 0xFF3A1E20, RED);
        onTap(del, v -> f.closeThen(() -> confirm(a, "Удалить запись?", it.name, "Удалить", () -> new Thread(() -> {
                boolean ok = DcrRecordingStore.delete(a.getApplicationContext(), it);
                main.post(() -> {
                    if (!ok) toast(a, "Не удалось удалить");
                    reload.run();
                });
            }, "dcr-delete").start())));
        f.body.addView(del);
        f.show();
    }
}

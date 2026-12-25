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
    private static long openMainAt;
    /** Все показанные шторки: вместе со своим экраном Discord они обязаны закрыться. */
    private static final List<Frame> shownFrames = new ArrayList<>();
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
        private boolean closing, finished;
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
            scrim.setBackgroundColor(0x9E000000);
            scrim.setAlpha(0f);
            scrim.setOnClickListener(v -> close());
            root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

            sheet = vbox(c);
            sheet.setTag("dcr_sheet");
            float r = dp(c, 30);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF008080A);
            bg.setCornerRadius(r);
            bg.setStroke(Math.max(1, dp(c, 1)), 0x12FFFFFF);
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
            handle.setBackground(round(0x33FFFFFF, dp(c, 2.5f)));
            LinearLayout.LayoutParams hp = lpMargins(dp(c, 36), dp(c, 5), 0, 0, 0, dp(c, 14));
            hp.gravity = Gravity.CENTER_HORIZONTAL;
            grab.addView(handle, hp);

            LinearLayout header = hbox(c);
            if (tile != null) header.addView(tile);
            LinearLayout texts = vbox(c);
            texts.setPadding(tile != null ? dp(c, 12) : dp(c, 4), 0, dp(c, 8), 0);
            TextView t = text(c, title, 21, TEXT, true);
            t.setTypeface(heavy());
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(t);
            if (subtitle != null) {
                TextView s = text(c, subtitle, 12, TEXT3, false);
                s.setPadding(0, dp(c, 3), 0, 0);
                texts.addView(s);
            }
            header.addView(texts, weight(1));
            FrameLayout close = new FrameLayout(c);
            close.setBackground(round(0x14FFFFFF, dp(c, 15)));
            IconView x = new IconView(c, IconView.CLOSE, TEXT2);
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
                w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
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
                kill();
                return;
            }
            shownFrames.add(this);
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
            // первый кадр мог не прийти (экран ещё не нарисован): невидимая шторка перехватывала бы все нажатия
            main.postDelayed(() -> {
                if (closing || finished || sheet.getVisibility() == View.VISIBLE) return;
                sheet.setTranslationY(0);
                sheet.setVisibility(View.VISIBLE);
                scrim.setAlpha(1f);
            }, 900);
        }

        /** Убрать окно сразу, без анимации. */
        void kill() {
            closing = true;
            sheet.animate().cancel();
            finish();
        }

        private void finish() {
            if (finished) return;
            finished = true;
            shownFrames.remove(this);
            try {
                dialog.dismiss();
            } catch (Throwable ignored) {
                // окно уже снято
            }
            Runnable next = afterClose;
            afterClose = null;
            if (next != null && !activity.isFinishing() && !activity.isDestroyed()) next.run();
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
                    .setInterpolator(vy > 0 ? EASE_OUT : EASE_IN).withEndAction(this::finish).start();
            scrim.animate().alpha(0f).setDuration(dur).setInterpolator(EASE).start();
            main.postDelayed(this::finish, dur + 250);      // анимацию могли прервать
        }

        void dragTo(float dy) {
            if (closing) return;
            float ty = dy >= 0 ? dy : -rubber(-dy);
            sheet.setTranslationY(ty);
            scrim.setAlpha(1f - Math.max(0f, Math.min(1f, ty / Math.max(1, sheet.getHeight()))) * 0.9f);
        }

        private float rubber(float d) {
            float lim = dp(activity, 24);
            return lim * (1f - 1f / (d / lim * 0.55f + 1f));
        }

        void release(float vy) {
            if (closing) return;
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
                    if (!f.closing) f.sheet.animate().cancel();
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
        private float downX, downY;
        private boolean dragging, swiping;
        /** Смахивание вбок: +1 — следующая вкладка, −1 — предыдущая. */
        java.util.function.IntConsumer onSwipe;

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
                    downX = e.getRawX();
                    downY = e.getRawY();
                    dragging = swiping = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (onSwipe != null && !swiping && Math.abs(e.getRawX() - downX) > slop * 3
                            && Math.abs(e.getRawX() - downX) > 2 * Math.abs(e.getRawY() - downY)) {
                        swiping = true;
                        return true;
                    }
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
            if (swiping) {
                if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                    float dx = e.getRawX() - downX;
                    if (Math.abs(dx) > getWidth() * 0.18f) onSwipe.accept(dx < 0 ? 1 : -1);
                    swiping = false;
                } else if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    swiping = false;
                }
                return true;
            }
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
        return String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60);
    }

    static void toast(Context c, String s) {
        if (DcrOverlay.resumedActivity() != null) DcrBanner.show(IconView.CHECK, TEXT2, s, null);
        else Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
    }

    static boolean isOpen() { return !shownFrames.isEmpty(); }

    /** Окно с одной строкой ввода. */
    static void prompt(Activity a, String title, String sub, String initial, String hint, String action, java.util.function.Consumer<String> ok) {
        if (a == null || a.isFinishing()) return;
        Frame f = new Frame(a, null, title, sub);
        android.widget.EditText e = DcrScreens.field(a, hint, initial);
        e.setSelection(e.getText().length());
        f.body.addView(e, lpMargins(-1, -2, 0, 0, 0, dp(a, 12)));
        LinearLayout yes = bigButton(a, IconView.CHECK, action, SEL, Color.WHITE);
        Runnable done = () -> f.closeThen(() -> ok.accept(e.getText().toString()));
        onTap(yes, v -> done.run());
        e.setOnEditorActionListener((v, id, ev) -> {
            done.run();
            return true;
        });
        f.body.addView(yes);
        f.show();
        e.postDelayed(() -> {
            e.requestFocus();
            android.view.inputmethod.InputMethodManager im =
                    (android.view.inputmethod.InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (im != null) im.showSoftInput(e, 0);
        }, 350);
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
            indicator.setBackground(roundStroke(SEL, dp(c, 12), dp(c, 1), 0x14FFFFFF));
            addView(indicator, new FrameLayout.LayoutParams(0, 0));
            row = hbox(c);
            row.setClipChildren(false);
            addView(row, new FrameLayout.LayoutParams(-1, -1));
            for (int i = 0; i < names.length; i++) {
                FrameLayout cell = new FrameLayout(c);
                cell.setClipChildren(false);
                LinearLayout tab = vbox(c);
                tab.setGravity(Gravity.CENTER);
                IconView iv = new IconView(c, iconIds[i], i == sel ? Color.WHITE : TEXT3);
                LinearLayout.LayoutParams ip = lp(dp(c, 15), dp(c, 15));
                ip.gravity = Gravity.CENTER_HORIZONTAL;
                tab.addView(iv, ip);
                TextView tl = text(c, names[i], 11, i == sel ? Color.WHITE : TEXT3, true);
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
                pop(icons.get(idx));
                indicator.animate().translationX(cellW * idx).setDuration(420).setInterpolator(SPRING)
                        .withEndAction(() -> moving = false).start();
                ValueAnimator ca = ValueAnimator.ofFloat(0f, 1f);
                ca.setDuration(240);
                ca.addUpdateListener(x -> {
                    float tt = (Float) x.getAnimatedValue();
                    tint(prev, lerpColor(Color.WHITE, TEXT3, tt));
                    tint(idx, lerpColor(TEXT3, Color.WHITE, tt));
                });
                ca.start();
            } else {
                indicator.setTranslationX(cellW * idx);
                for (int i = 0; i < cells.size(); i++) tint(i, i == idx ? Color.WHITE : TEXT3);
            }
        }

        /** Иконка «подпрыгивает», как в iOS: 1 → 1.3 → 0.95 → 1. */
        private static void pop(View v) {
            ValueAnimator a = ValueAnimator.ofFloat(1f, 1.3f, 0.95f, 1f);
            a.setDuration(350);
            a.addUpdateListener(x -> {
                float k = (Float) x.getAnimatedValue();
                v.setScaleX(k);
                v.setScaleY(k);
            });
            a.start();
        }

        void setBadge(int n) {
            badge.setText(n > 99 ? "99+" : String.valueOf(n));
            boolean show = n > 0;
            if (show == (badge.getVisibility() == View.VISIBLE)) return;
            badge.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) pop(badge);
        }

        private void tint(int i, int color) {
            icons.get(i).setColor(color);
            labels.get(i).setTextColor(color);
        }
    }

    static void show(Activity a) {
        if (a == null || a.isFinishing()) return;
        if (openMain != null) {
            // до кнопки дотянулись — значит, прежнее меню на экране не видно, что бы ни говорил Dialog
            if (openMain.isShowing() && android.os.SystemClock.uptimeMillis() - openMainAt < 500) return;
            for (Frame f : new ArrayList<>(shownFrames)) f.kill();
            try {
                openMain.dismiss();
            } catch (Throwable ignored) {
                // окно уже снято
            }
            openMain = null;
        }
        try {
            open(a);
        } catch (Throwable t) {
            DcrLog.e("меню", t);
            openMain = null;
            Toast.makeText(a, "Меню не открылось: " + t, Toast.LENGTH_LONG).show();
        }
    }

    /** Экран Discord закрыт: его шторки система уже сняла, а Dialog об этом не знает. */
    static void forget(Activity a) {
        for (Frame f : new ArrayList<>(shownFrames)) if (f.activity == a) f.kill();
    }

    private static void open(Activity a) {
        FrameLayout logo = new FrameLayout(a);
        logo.setBackground(roundStroke(0xFF18181D, dp(a, 14), dp(a, 1), 0x14FFFFFF));
        IconView face = new IconView(a, IconView.LOGO, Color.WHITE);
        logo.addView(face, new FrameLayout.LayoutParams(dp(a, 34), dp(a, 34), Gravity.CENTER));
        breathe(face, 0.95f, 1.05f, 1800);
        logo.setLayoutParams(lp(dp(a, 44), dp(a, 44)));
        Frame f = new Frame(a, logo, "klounnii", "запись · голос · звуки · логи");
        openMain = f.dialog;
        openMainAt = android.os.SystemClock.uptimeMillis();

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
                    case 2: DcrSoundsUi.build(f); break;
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
            bar.setBadge(unseen);
        };
        java.util.function.IntConsumer go = idx -> {
            if (idx < 0 || idx >= names.length || bar.selected == idx) return;
            int dir = idx > bar.selected ? 1 : -1;
            lastTab = idx;
            bar.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            bar.select(idx, true);
            f.swapBody(() -> build.accept(idx));
            f.body.setTranslationX(dir * dp(a, 44));       // новая вкладка въезжает сбоку
            f.body.animate().translationX(0).alpha(1f).setDuration(420).setInterpolator(SPRING).start();
            badgeUpdate.run();
        };
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            bar.cells.get(i).setOnClickListener(v -> go.accept(idx));
        }
        f.scroll.onSwipe = dir -> go.accept(bar.selected + dir);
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

    /** Плавное «дыхание» логотипа; останавливается само, когда вид убран с экрана. */
    static void breathe(View v, float from, float to, long ms) {
        ValueAnimator an = ValueAnimator.ofFloat(from, to);
        an.setDuration(ms);
        an.setRepeatMode(ValueAnimator.REVERSE);
        an.setRepeatCount(ValueAnimator.INFINITE);
        an.setInterpolator(EASE);
        an.addUpdateListener(x -> {
            float k = (Float) x.getAnimatedValue();
            v.setScaleX(k);
            v.setScaleY(k);
        });
        whileAttached(v, an);
    }

    /** Анимация живёт, только пока вид на экране. */
    static void whileAttached(View v, ValueAnimator an) {
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View x) { an.start(); }
            @Override public void onViewDetachedFromWindow(View x) { an.cancel(); }
        });
        if (v.isAttachedToWindow()) an.start();
    }

    private static final List<Runnable> soundListeners = new ArrayList<>();

    static void addSoundsListener(Runnable r) { soundListeners.add(r); }

    static void removeSoundsListener(Runnable r) { soundListeners.remove(r); }

    static void onSoundsChanged() {
        if (soundsChanged != null) soundsChanged.run();
        for (Runnable r : new ArrayList<>(soundListeners)) r.run();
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
        LinearLayout yes = bigButton(a, IconView.TRASH, action, 0x38E5484D, 0xFFFF9A9D);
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

    private static View itemTile(Activity a, DcrRecordingStore.Item it) {
        String k = DcrRecordingStore.kind(it);
        return DcrScreens.iconTile(a, k.equals("replay") ? IconView.HISTORY : k.equals("call") ? IconView.RECORD : IconView.WAVE,
                k.equals("replay") ? YELLOW : k.equals("call") ? RED : GREEN);
    }

    private static String kindName(DcrRecordingStore.Item it) {
        String k = DcrRecordingStore.kind(it);
        boolean video = it.name.toLowerCase(Locale.US).endsWith(".mp4");
        return k.equals("replay") ? (video ? "Откат · видео как на ПК" : "Откат · звук") : k.equals("call") ? "Звонок · как на ПК" : "Войс · WAV";
    }

    private static String mb(long size) { return String.format(Locale.US, "%.1f МБ", size / (1024.0 * 1024.0)); }

    /** Запись сохранена: плашка с кнопкой «Смотреть», как в iOS. */
    static void showSaved(Activity a, DcrRecordingStore.Item item) {
        if (a == null || a.isFinishing()) return;
        Frame f = new Frame(a, DcrScreens.iconTile(a, IconView.CHECK, GREEN), "Сохранено", "Загрузки/" + DcrRecordingStore.FOLDER);
        f.body.addView(itemCell(a, item, null, null), lpMargins(-1, -2, 0, 0, 0, dp(a, 12)));
        LinearLayout open = bigButton(a, IconView.PLAY, "Смотреть и обрезать", SEL, Color.WHITE);
        onTap(open, v -> f.closeThen(() -> DcrViewer.open(a, item, null)));
        f.body.addView(open, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout share = bigButton(a, IconView.SHARE, "Отправить", CHIP, TEXT);
        onTap(share, v -> startSafely(a, DcrRecordingStore.shareIntent(item)));
        f.body.addView(share, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
        LinearLayout done = bigButton(a, 0, "Готово", CHIP, TEXT2);
        onTap(done, v -> f.dismiss());
        f.body.addView(done);
        f.show();
    }

    private static View itemCell(Activity a, DcrRecordingStore.Item it, View.OnClickListener tap, View.OnClickListener more) {
        LinearLayout c = hbox(a);
        c.setPadding(dp(a, 12), dp(a, 10), dp(a, 6), dp(a, 10));
        c.setMinimumHeight(dp(a, 64));
        c.setBackground(pressable(roundStroke(SURFACE, dp(a, 18), dp(a, 1), CARD_STROKE), dp(a, 18)));
        c.addView(itemTile(a, it));
        LinearLayout t = vbox(a);
        t.setPadding(dp(a, 12), 0, dp(a, 6), 0);
        int dot = it.name.lastIndexOf('.');
        TextView n = text(a, dot > 0 ? it.name.substring(0, dot) : it.name, 16, TEXT, true);
        n.setSingleLine(true);
        n.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        t.addView(n);
        String date = new SimpleDateFormat("d MMM HH:mm", new Locale("ru")).format(new Date(it.dateMs));
        TextView m = text(a, kindName(it) + " · " + mb(it.size) + " · " + date, 13, TEXT2, false);
        m.setMaxLines(2);
        m.setPadding(0, dp(a, 2), 0, 0);
        t.addView(m);
        c.addView(t, weight(1));
        new Thread(() -> {
            long ms = DcrRecordingStore.durationMs(a.getApplicationContext(), it);
            if (ms > 0) main.post(() -> m.setText(kindName(it) + " · " + mmss(Math.round(ms / 1000.0)) + " · " + mb(it.size) + " · " + date));
        }, "dcr-duration").start();
        if (more != null) {
            FrameLayout b = new FrameLayout(a);
            b.addView(new IconView(a, IconView.MORE, TEXT3), new FrameLayout.LayoutParams(dp(a, 18), dp(a, 18), Gravity.CENTER));
            onTap(b, more);
            c.addView(b, lp(dp(a, 40), dp(a, 40)));
        }
        if (tap != null) onTap(c, tap);
        return c;
    }

    static void showRecordings(Activity a) {
        if (a == null || a.isFinishing()) return;
        Frame f = new Frame(a, DcrScreens.iconTile(a, IconView.FOLDER, YELLOW), "Записи", "Загрузки/" + DcrRecordingStore.FOLDER);
        LinearLayout box = vbox(a);
        f.body.addView(box);
        f.show();
        final Context app = a.getApplicationContext();
        Runnable[] reload = new Runnable[1];
        reload[0] = () -> new Thread(() -> {
            List<DcrRecordingStore.Item> list = DcrRecordingStore.list(app, DcrRecorderEngine.get().activeFileName());
            main.post(() -> {
                box.removeAllViews();
                if (list.isEmpty()) {
                    TextView e = text(a, "Пока пусто.\nНажми «Записать звонок» или сохрани откат.", 15, TEXT3, false);
                    e.setGravity(Gravity.CENTER);
                    e.setPadding(0, dp(a, 40), 0, dp(a, 40));
                    box.addView(e, new LinearLayout.LayoutParams(-1, -2));
                    return;
                }
                for (DcrRecordingStore.Item it : list) {
                    View c = itemCell(a, it, v -> DcrViewer.open(a, it, reload[0]), v -> itemActions(a, it, reload[0]));
                    c.setOnLongClickListener(v -> {
                        itemActions(a, it, reload[0]);
                        return true;
                    });
                    box.addView(c, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
                }
                box.addView(DcrTabs.hint(a, "Нажми — смотреть и обрезать прямо тут. «···» или удержание — отправить, переименовать, удалить."));
            });
        }, "dcr-list").start();
        reload[0].run();
    }

    private static void itemActions(Activity a, DcrRecordingStore.Item it, Runnable reload) {
        Frame f = new Frame(a, itemTile(a, it), it.name, kindName(it) + " · " + mb(it.size));
        DcrTabs.ListRow view = DcrTabs.listRow(a, IconView.PLAY, GREEN, "Смотреть и обрезать", null, null);
        DcrTabs.tappable(view.root, v -> f.closeThen(() -> DcrViewer.open(a, it, reload)));
        DcrTabs.ListRow share = DcrTabs.listRow(a, IconView.SHARE, DcrTabs.SKY, "Отправить", null, null);
        DcrTabs.tappable(share.root, v -> f.closeThen(() -> startSafely(a, DcrRecordingStore.shareIntent(it))));
        DcrTabs.ListRow open = DcrTabs.listRow(a, IconView.WINDOW, TEXT2, "Открыть в другом приложении", null, null);
        DcrTabs.tappable(open.root, v -> f.closeThen(() -> startSafely(a, DcrRecordingStore.openIntent(it))));
        int dot = it.name.lastIndexOf('.');
        DcrTabs.ListRow ren = DcrTabs.listRow(a, IconView.PENCIL, TEXT2, "Переименовать", null, null);
        DcrTabs.tappable(ren.root, v -> f.closeThen(() -> prompt(a, "Название записи", null, dot > 0 ? it.name.substring(0, dot) : it.name,
                "Например: «Созвон с Димой — план на неделю»", "Готово", t -> {
                    if (!DcrRecordingStore.rename(a.getApplicationContext(), it, t)) toast(a, "Не получилось переименовать");
                    reload.run();
                })));
        DcrTabs.ListRow del = DcrTabs.listRow(a, IconView.TRASH, RED, "Удалить", null, null);
        del.title.setTextColor(RED);
        DcrTabs.tappable(del.root, v -> f.closeThen(() -> confirm(a, "Удалить запись?", it.name, "Удалить", () -> new Thread(() -> {
            boolean ok = DcrRecordingStore.delete(a.getApplicationContext(), it);
            main.post(() -> {
                if (!ok) toast(a, "Не удалось удалить");
                reload.run();
            });
        }, "dcr-delete").start())));
        f.body.addView(DcrTabs.group(a, view.root, share.root, open.root, ren.root, del.root));
        f.show();
    }
}

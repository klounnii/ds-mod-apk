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

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static int lastTab;
    private static Dialog openMain;
    private static Runnable soundsChanged;

    static final String[] FX_NAME = {"Обычный", "Великан", "Демон", "Бурундук", "Робот", "Рация", "Пещера", "Перегруз"};
    static final String[] FX_EMOJI = {"🎙", "🗿", "👹", "🐿", "🤖", "📻", "🏔", "🔊"};
    static final String[] FX_DESC = {
            "без эффекта", "низкий бас + эхо", "низкий + перегруз", "высокий, как гелий",
            "металлический", "как по рации", "многократное эхо", "громко, earrape"};

    static String fxName(int p) {
        return p >= 0 && p < FX_NAME.length ? FX_NAME[p] : DcrVoiceFx.presetNameRu(p);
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
            bg.setColor(BG);
            bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
            sheet.setBackground(bg);
            sheet.setClickable(true);
            sheet.setPadding(dp(c, 16), dp(c, 6), dp(c, 16), dp(c, 16));
            root.addView(sheet, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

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

            final int padBottom = dp(c, 16);
            root.setOnApplyWindowInsetsListener((v, ins) -> {
                sheet.setPadding(sheet.getPaddingLeft(), sheet.getPaddingTop(), sheet.getPaddingRight(),
                        padBottom + ins.getSystemWindowInsetBottom());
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
                    sheet.setTranslationY(sheet.getHeight());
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
            float dist = Math.max(1, sheet.getHeight() - sheet.getTranslationY());
            long dur = vy > 0 ? (long) Math.max(140, Math.min(300, dist / vy * 1000f)) : 300;
            sheet.animate().translationY(sheet.getHeight()).setDuration(dur)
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

    private static void toast(Context c, String s) {
        Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
    }

    private static Activity top(Activity fallback) {
        Activity a = DcrOverlay.currentActivity();
        return a != null ? a : fallback;
    }

    /* ================================ главное меню ================================ */

    static void show(Activity a) {
        if (a == null || a.isFinishing()) return;
        if (openMain != null && openMain.isShowing()) return;
        Frame f = new Frame(a, tile(a, Color.BLACK, IconView.LOGO, Color.WHITE, 48),
                "klounnii", "запись · голос · звуки · логи");
        openMain = f.dialog;

        final boolean[] thumbMoving = {false};
        // Сегментированные вкладки: белая плашка плавно переезжает под выбранную вкладку (как UISegmentedControl).
        FrameLayout seg = new FrameLayout(a);
        seg.setBackground(round(SEGMENT, dp(a, 15)));
        int sp = dp(a, 3);
        seg.setPadding(sp, sp, sp, sp);
        seg.setClipChildren(false);
        seg.setClipToPadding(false);
        View thumb = new View(a);
        thumb.setBackground(round(Color.WHITE, dp(a, 12)));
        seg.addView(thumb, new FrameLayout.LayoutParams(0, -1));
        LinearLayout segRow = hbox(a);
        segRow.setClipChildren(false);
        seg.addView(segRow, new FrameLayout.LayoutParams(-1, -2));
        String[] names = {"Запись", "Голос", "Звуки", "Ещё"};
        int[] icons = {IconView.TARGET, IconView.WAVE, IconView.NOTE, IconView.MORE};
        List<FrameLayout> cells = new ArrayList<>();
        List<IconView> tabIcons = new ArrayList<>();
        List<TextView> tabLabels = new ArrayList<>();
        TextView badge = text(a, "", 11, Color.WHITE, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(roundStroke(RED, dp(a, 9), dp(a, 2), BG));
        badge.setMinWidth(dp(a, 20));
        badge.setPadding(dp(a, 5), 0, dp(a, 5), 0);
        badge.setVisibility(View.GONE);
        badge.setElevation(dp(a, 3));

        final int[] current = {lastTab};
        final java.util.function.BiConsumer<Integer, Boolean> select[] = new java.util.function.BiConsumer[1];
        for (int i = 0; i < names.length; i++) {
            FrameLayout cell = new FrameLayout(a);
            cell.setClipChildren(false);
            LinearLayout tab = hbox(a);
            tab.setGravity(Gravity.CENTER);
            tab.setMinimumHeight(dp(a, 38));
            tab.setPadding(dp(a, 2), dp(a, 8), dp(a, 2), dp(a, 8));
            IconView iv = new IconView(a, icons[i], TEXT);
            tab.addView(iv, lpMargins(dp(a, 14), dp(a, 14), 0, 0, dp(a, 5), 0));
            TextView tl = text(a, names[i], 14, TEXT, true);
            tl.setSingleLine(true);
            tab.addView(tl);
            cell.addView(tab, new FrameLayout.LayoutParams(-1, -2));
            if (i == names.length - 1) {
                FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, dp(a, 20), Gravity.TOP | Gravity.END);
                bp.setMargins(0, -dp(a, 10), -dp(a, 6), 0);
                cell.addView(badge, bp);
            }
            final int idx = i;
            cell.setOnClickListener(v -> {
                if (current[0] == idx) return;
                current[0] = idx;
                lastTab = idx;
                v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                select[0].accept(idx, true);
            });
            segRow.addView(cell, weight(1));
            cells.add(cell);
            tabIcons.add(iv);
            tabLabels.add(tl);
        }
        segRow.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            View cell = cells.get(current[0]);
            ViewGroup.LayoutParams p = thumb.getLayoutParams();
            if (p.width != cell.getWidth()) {
                p.width = cell.getWidth();
                thumb.setLayoutParams(p);
            }
            if (!thumbMoving[0]) thumb.setTranslationX(cell.getLeft());
        });
        f.extra.setClipChildren(false);
        f.sheet.setClipChildren(false);
        f.extra.addView(seg, lpMargins(-1, -2, 0, 0, 0, dp(a, 14)));

        final int[] colorNow = new int[names.length];
        select[0] = (idx, animate) -> {
            for (int i = 0; i < cells.size(); i++) {
                final int ti = i;
                int from = colorNow[i] == 0 ? TEXT : colorNow[i];
                int to = i == idx ? Color.BLACK : TEXT;
                colorNow[i] = to;
                if (!animate) {
                    tabIcons.get(i).setColor(to);
                    tabLabels.get(i).setTextColor(to);
                } else if (from != to) {
                    ValueAnimator ca = ValueAnimator.ofFloat(0f, 1f);
                    ca.setDuration(260);
                    ca.addUpdateListener(x -> {
                        int c = lerpColor(from, to, (Float) x.getAnimatedValue());
                        tabIcons.get(ti).setColor(c);
                        tabLabels.get(ti).setTextColor(c);
                    });
                    ca.start();
                }
            }
            View target = cells.get(idx);
            if (animate) {
                thumbMoving[0] = true;
                thumb.animate().translationX(target.getLeft()).setDuration(340).setInterpolator(SPRING)
                        .withEndAction(() -> thumbMoving[0] = false).start();
            } else {
                thumb.setTranslationX(target.getLeft());
            }
            Runnable rebuild = () -> {
                f.updaters.clear();
                f.body.removeAllViews();
                f.scroll.scrollTo(0, 0);
                soundsChanged = null;
                switch (idx) {
                    case 1: buildVoiceTab(f); break;
                    case 2: buildSoundsTab(f); break;
                    case 3: buildMoreTab(f); break;
                    default: buildRecordTab(f); break;
                }
                f.runUpdaters();
            };
            if (animate) f.swapBody(rebuild);
            else rebuild.run();
        };
        select[0].accept(current[0], false);

        f.dialog.setOnDismissListener(d -> {
            if (openMain == f.dialog) openMain = null;
            soundsChanged = null;
        });
        f.show();

        // Бейдж «Ещё» — сколько записей сохранено.
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            int n = DcrRecordingStore.list(app, DcrRecorderEngine.get().activeFileName()).size();
            main.post(() -> {
                if (n > 0) {
                    badge.setText(n > 99 ? "99+" : String.valueOf(n));
                    badge.setVisibility(View.VISIBLE);
                }
            });
        }, "dcr-count").start();
    }

    static void onSoundsChanged() {
        if (soundsChanged != null) soundsChanged.run();
    }

    /* ================================ вкладка «Запись» ================================ */

    private static void buildRecordTab(Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;
        DcrRecorderEngine eng = DcrRecorderEngine.get();

        // Статус: хук / голоса / микрофон.
        LinearLayout chips = hbox(a);
        TextView hook = statusChip(a, "Хук", GREEN);
        TextView voices = statusChip(a, "Голоса —", YELLOW);
        TextView mic = statusChip(a, "Микрофон —", YELLOW);
        chips.addView(hook, lpMargins(-2, -2, 0, 0, dp(a, 8), 0));
        chips.addView(voices, lpMargins(-2, -2, 0, 0, dp(a, 8), 0));
        chips.addView(mic);
        android.widget.HorizontalScrollView chipScroll = new android.widget.HorizontalScrollView(a);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chipScroll.addView(chips);
        body.addView(chipScroll, lpMargins(-1, -2, 0, 0, 0, dp(a, 12)));
        f.updaters.add(() -> {
            DcrAudioHook.Stats st = DcrAudioHook.getStats();
            setStatus(hook, "Хук", st.hooksInstalled ? GREEN : RED);
            boolean r = DcrAudioHook.isRemoteActive();
            setStatus(voices, r ? "Голоса " + st.lastRemoteSampleRate / 1000 + " кГц" : "Голоса —", r ? GREEN : YELLOW);
            boolean m = DcrAudioHook.isMicActive();
            setStatus(mic, m ? "Микрофон ✓" : "Микрофон —", m ? GREEN : YELLOW);
        });

        // Записать звонок (MP4).
        LinearLayout recCard = card(a);
        Row rec = row(a, tile(a, RED, IconView.RECORD, Color.WHITE, 44), "Записать звонок",
                "MP4 как на ПК: все демки, участники, кто говорит, дата и время", chevron(a));
        recCard.addView(rec.root);
        recCard.setBackground(pressable(roundStroke(CARD, dp(a, 20), dp(a, 1), CARD_STROKE), dp(a, 20)));
        onTap(recCard, v -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_SCREEN) {
                stopAndShow(a);
            } else if (eng.activeMode() == DcrRecorderEngine.MODE_VOICE) {
                toast(a, "Сейчас идёт запись звука — останови её во вкладке «Ещё»");
            } else {
                eng.startScreen(a, err -> {
                    DcrOverlay.refreshPills();
                    if (err != null) message(top(a), "Не получилось начать запись", err);
                    else toast(a, "Запись пошла — кнопка REC покажет время");
                });
                f.dismiss();
            }
        });
        body.addView(recCard, cardLp(a));
        f.updaters.add(() -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_SCREEN) {
                rec.title.setText("Идёт запись · " + mmss(eng.elapsedSeconds()));
                rec.subtitle.setText("Нажми, чтобы остановить и сохранить MP4");
                rec.title.setTextColor(RED);
            } else {
                rec.title.setText("Записать звонок");
                rec.subtitle.setText("MP4 как на ПК: все демки, участники, кто говорит, дата и время");
                rec.title.setTextColor(TEXT);
            }
        });

        // В войсе.
        body.addView(sectionHeader(a, "В войсе"));
        LinearLayout voiceCard = card(a);
        TextView vTitle = text(a, "", 15, TEXT, true);
        TextView vText = text(a, "", 14, TEXT2, false);
        vText.setLineSpacing(0, 1.15f);
        vTitle.setPadding(0, 0, 0, dp(a, 8));
        LinearLayout people = vbox(a);
        TextView pRemote = text(a, "", 14, TEXT, false);
        TextView pMe = text(a, "", 14, TEXT, false);
        people.addView(pRemote, lpMargins(-1, -2, 0, dp(a, 10), 0, 0));
        people.addView(pMe, lpMargins(-1, -2, 0, dp(a, 8), 0, 0));
        voiceCard.addView(vTitle);
        voiceCard.addView(vText);
        voiceCard.addView(people);
        body.addView(voiceCard, cardLp(a));
        f.updaters.add(() -> {
            long cs = eng.callSeconds();
            if (cs <= 0 && !DcrAudioHook.isCallActive()) {
                vTitle.setVisibility(View.GONE);
                people.setVisibility(View.GONE);
                vText.setText("Ты не в войсе. Зайди — тут будет видно, что звонок идёт, сколько он длится и кто сейчас говорит.");
                vText.setTextColor(TEXT2);
            } else {
                vTitle.setVisibility(View.VISIBLE);
                people.setVisibility(View.VISIBLE);
                setStatus(vTitle, "В войсе · " + mmss(cs), GREEN);
                vText.setText("Звук канала и твой микрофон ловятся — откат и запись работают.");
                boolean rs = DcrAudioHook.isRemoteSpeaking();
                boolean ms = DcrAudioHook.isMicSpeaking();
                setStatus(pRemote, "Собеседники — " + (rs ? "говорят" : "тишина"), rs ? GREEN : TEXT3);
                setStatus(pMe, "Ты — " + (ms ? "говоришь" : "молчишь")
                        + (DcrAudioHook.getVoiceFxPreset() != DcrVoiceFx.PRESET_OFF
                        ? " · " + fxName(DcrAudioHook.getVoiceFxPreset()) : ""), ms ? GREEN : TEXT3);
            }
        });

        // Окно войса.
        LinearLayout winCard = card(a);
        IosSwitch winSw = toggle(a, DcrPrefs.voiceWindow());
        Row win = row(a, tile(a, Color.WHITE, IconView.WINDOW, Color.BLACK, 44), "Окно войса",
                "Откроется само, когда выйдешь из Discord во время звонка", winSw);
        winCard.addView(win.root);
        winSw.setOnChange(on -> {
            DcrPrefs.setVoiceWindow(on);
            if (on && !DcrVoiceWindow.canDraw(a)) requestOverlayPermission(a);
            f.runUpdaters();
        });
        onTap(winCard, v -> {
            if (DcrPrefs.voiceWindow() && !DcrVoiceWindow.canDraw(a)) requestOverlayPermission(a);
            else winSw.toggle();
        });
        body.addView(winCard, cardLp(a));
        f.updaters.add(() -> {
            if (DcrPrefs.voiceWindow() && !DcrVoiceWindow.canDraw(a)) {
                win.subtitle.setText("Нужно разрешение «Поверх других окон» — нажми сюда");
                win.subtitle.setTextColor(YELLOW);
            } else {
                win.subtitle.setText("Откроется само, когда выйдешь из Discord во время звонка");
                win.subtitle.setTextColor(TEXT2);
            }
        });

        // Откат.
        body.addView(replayCard(f), cardLp(a));

        // Сохранённые записи.
        body.addView(savedCard(a), cardLp(a));
    }

    static LinearLayout replayCard(Frame f) {
        Activity a = f.activity;
        DcrRecorderEngine eng = DcrRecorderEngine.get();
        LinearLayout card = card(a);
        Row head = row(a, tile(a, YELLOW, IconView.HISTORY, Color.BLACK, 44), "Откат",
                "пишется само во время звонка, до 45 мин · видео как на ПК", null);
        card.addView(head.root);

        LinearLayout sliderRow = hbox(a);
        IosSlider bar = new IosSlider(a, REPLAY_STEPS_LEN);
        sliderRow.addView(bar, weight(1));
        TextView value = text(a, "", 16, YELLOW, true);
        value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        value.setMinWidth(dp(a, 62));
        sliderRow.addView(value);
        card.addView(sliderRow, lpMargins(-1, -2, 0, dp(a, 10), 0, 0));

        LinearLayout chips = hbox(a);
        List<TextView> chipViews = new ArrayList<>();
        for (int i = 0; i < DcrPrefs.REPLAY_STEPS.length; i++) {
            int m = DcrPrefs.REPLAY_STEPS[i];
            TextView c = text(a, String.valueOf(m), 14, TEXT, true);
            c.setGravity(Gravity.CENTER);
            c.setMinHeight(dp(a, 34));
            LinearLayout.LayoutParams p = weight(1);
            p.setMargins(i == 0 ? 0 : dp(a, 4), 0, i == DcrPrefs.REPLAY_STEPS.length - 1 ? 0 : dp(a, 4), 0);
            chips.addView(c, p);
            chipViews.add(c);
        }
        card.addView(chips, lpMargins(-1, -2, 0, dp(a, 10), 0, 0));

        TextView status = text(a, "", 13, TEXT2, false);
        card.addView(status, lpMargins(-1, -2, dp(a, 2), dp(a, 12), 0, 0));

        LinearLayout save = bigButton(a, IconView.DOWNLOAD, "Пока нечего сохранять", YELLOW, Color.BLACK);
        card.addView(save, lpMargins(-1, -2, 0, dp(a, 12), 0, 0));

        final boolean[] first = {true};
        Runnable refreshPick = () -> {
            int cur = DcrPrefs.replayMinutes();
            for (int i = 0; i < chipViews.size(); i++) {
                boolean on = DcrPrefs.REPLAY_STEPS[i] == cur;
                TextView c = chipViews.get(i);
                int bgTo = on ? YELLOW : CHIP;
                int fgTo = on ? Color.BLACK : TEXT;
                GradientDrawable g = c.getBackground() instanceof GradientDrawable
                        ? (GradientDrawable) c.getBackground() : null;
                Object prev = c.getTag();
                if (g == null) {
                    g = round(bgTo, dp(a, 12));
                    c.setBackground(g);
                    c.setTextColor(fgTo);
                } else if (prev == null || (Integer) prev != bgTo) {
                    final GradientDrawable gg = g;
                    final int bgFrom = prev == null ? bgTo : (Integer) prev;
                    final int fgFrom = bgFrom == YELLOW ? Color.BLACK : TEXT;
                    ValueAnimator ca = ValueAnimator.ofFloat(0f, 1f);
                    ca.setDuration(220);
                    ca.addUpdateListener(x -> {
                        float t = (Float) x.getAnimatedValue();
                        gg.setColor(lerpColor(bgFrom, bgTo, t));
                        c.setTextColor(lerpColor(fgFrom, fgTo, t));
                    });
                    ca.start();
                }
                c.setTag(bgTo);
                if (on && bar.index() != i) bar.setIndex(i, !first[0]);
            }
            first[0] = false;
            value.setText(cur + " мин");
        };
        for (int i = 0; i < chipViews.size(); i++) {
            final int m = DcrPrefs.REPLAY_STEPS[i];
            onTap(chipViews.get(i), v -> {
                DcrPrefs.setReplayMinutes(m);
                eng.onReplayMinutesChanged();
                refreshPick.run();
                f.runUpdaters();
            });
        }
        bar.setOnChange((idx, done) -> {
            DcrPrefs.setReplayMinutes(DcrPrefs.REPLAY_STEPS[idx]);
            refreshPick.run();
            if (done) {
                eng.onReplayMinutesChanged();
                f.runUpdaters();
            }
        });
        refreshPick.run();

        onTap(save, v -> {
            if (eng.isReplaySaving()) return;
            if (eng.replayAvailableSec() <= 0) {
                toast(a, DcrPrefs.replayEnabled()
                        ? "Откат пишется сам во время звонка — зайди в войс"
                        : "Откат выключен — включи во вкладке «Ещё»");
                return;
            }
            eng.saveReplay((item, err) -> {
                Activity t = top(a);
                if (err != null) message(t, "Откат", err);
                else if (item != null) showSaved(t, item);
                f.runUpdaters();
            });
            f.runUpdaters();
        });

        f.updaters.add(() -> {
            long avail = eng.replayAvailableSec();
            long want = DcrPrefs.replayMinutes() * 60L;
            if (!DcrPrefs.replayEnabled()) {
                setStatus(status, "Откат выключен (вкладка «Ещё»)", TEXT3);
            } else if (eng.isReplayRecording()) {
                setStatus(status, "Пишется · накоплено " + mmss(avail) + " из " + mmss(want), RED);
            } else if (avail > 0) {
                setStatus(status, "Звонок закончился · можно сохранить " + mmss(avail), YELLOW);
            } else {
                setStatus(status, "Включится сам, когда зайдёшь в войс", TEXT3);
            }
            String label;
            if (eng.isReplaySaving()) label = "Сохраняю…";
            else if (avail <= 0) label = "Пока нечего сохранять";
            else if (avail >= want) label = "Сохранить последние " + DcrPrefs.replayMinutes() + " мин";
            else label = "Сохранить откат · " + mmss(avail);
            setBigButton(save, label, YELLOW, Color.BLACK);
        });
        return card;
    }

    private static final int REPLAY_STEPS_LEN = DcrPrefs.REPLAY_STEPS.length;

    private static LinearLayout savedCard(Activity a) {
        LinearLayout card = card(a);
        Row r = row(a, tile(a, FOLDER_BG, IconView.FOLDER, YELLOW, 44), "Сохранённые записи",
                "Загрузки/" + DcrRecordingStore.FOLDER, chevron(a));
        card.addView(r.root);
        card.setBackground(pressable(roundStroke(CARD, dp(a, 20), dp(a, 1), CARD_STROKE), dp(a, 20)));
        onTap(card, v -> showRecordings(a));
        return card;
    }

    private static void requestOverlayPermission(Activity a) {
        if (Build.VERSION.SDK_INT < 23) return;
        toast(a, "Разреши Discord «Поверх других окон»");
        try {
            a.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + a.getPackageName())));
        } catch (Throwable t) {
            try {
                a.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Throwable t2) {
                toast(a, "Открой настройки → Приложения → Discord → Поверх других окон");
            }
        }
    }

    private static void stopAndShow(Activity a) {
        DcrRecorderEngine.get().stop((item, err) -> {
            DcrOverlay.refreshPills();
            Activity t = top(a);
            if (err != null) message(t, "Ошибка остановки", err);
            else if (item != null) showSaved(t, item);
        });
    }

    /* ================================ вкладка «Голос» ================================ */

    private static void buildVoiceTab(Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;
        body.addView(sectionHeader(a, "Войсмод · эффект на микрофон"));
        List<LinearLayout> cells = new ArrayList<>();
        List<IconView> checks = new ArrayList<>();
        LinearLayout rowL = null;
        for (int p = 0; p < DcrVoiceFx.PRESET_COUNT; p++) {
            if (p % 2 == 0) {
                rowL = hbox(a);
                rowL.setBaselineAligned(false);
                rowL.setGravity(Gravity.NO_GRAVITY);
                body.addView(rowL, lpMargins(-1, -2, 0, 0, 0, dp(a, 10)));
            }
            LinearLayout cell = vbox(a);
            cell.setPadding(dp(a, 14), dp(a, 14), dp(a, 14), dp(a, 14));
            LinearLayout top = hbox(a);
            TextView emoji = text(a, FX_EMOJI[p], 20, TEXT, false);
            emoji.setGravity(Gravity.CENTER);
            emoji.setBackground(round(0xFF26272B, dp(a, 11)));
            top.addView(emoji, lp(dp(a, 38), dp(a, 38)));
            top.addView(new View(a), weight(1));
            IconView chk = new IconView(a, IconView.CHECK, BLURPLE);
            top.addView(chk, lp(dp(a, 18), dp(a, 18)));
            cell.addView(top);
            TextView name = text(a, fxName(p), 15, TEXT, true);
            name.setSingleLine(true);
            cell.addView(name, lpMargins(-1, -2, 0, dp(a, 12), 0, 0));
            TextView d = text(a, FX_DESC[p], 12.5f, TEXT2, false);
            d.setSingleLine(true);
            d.setEllipsize(android.text.TextUtils.TruncateAt.END);
            cell.addView(d, lpMargins(-1, -2, 0, dp(a, 4), 0, 0));
            final int preset = p;
            onTap(cell, v -> {
                DcrAudioHook.setVoiceFxPreset(preset);
                DcrPrefs.saveFxPreset(preset);
                DcrOverlay.refreshPills();
                f.runUpdaters();
            });
            LinearLayout.LayoutParams lpc = new LinearLayout.LayoutParams(0, -1, 1f);
            lpc.setMargins(p % 2 == 0 ? 0 : dp(a, 5), 0, p % 2 == 0 ? dp(a, 5) : 0, 0);
            rowL.addView(cell, lpc);
            cells.add(cell);
            checks.add(chk);
        }
        f.updaters.add(() -> {
            int cur = DcrAudioHook.getVoiceFxPreset();
            for (int i = 0; i < cells.size(); i++) {
                boolean on = i == cur;
                Object was = cells.get(i).getTag();
                if (was != null && (Boolean) was == on) continue;
                cells.get(i).setTag(on);
                cells.get(i).setBackground(roundStroke(on ? 0xFF1E2140 : CARD, dp(a, 18),
                        dp(a, on ? 2 : 1), on ? BLURPLE : CARD_STROKE));
                View ck = checks.get(i);
                if (on) {
                    ck.setVisibility(View.VISIBLE);
                    ck.setScaleX(0.4f);
                    ck.setScaleY(0.4f);
                    ck.setAlpha(0f);
                    ck.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(260).setInterpolator(SPRING).start();
                } else {
                    ck.animate().cancel();
                    ck.setVisibility(View.INVISIBLE);
                }
            }
        });
        LinearLayout note = card(a);
        TextView nt = text(a, "Эффект идёт прямо в твой микрофон в Discord — собеседники слышат изменённый голос. "
                + "Для чистого звука выключи шумоподавление Krisp: Настройки → Голос и видео.", 13, TEXT2, false);
        nt.setLineSpacing(0, 1.15f);
        note.addView(nt);
        body.addView(note, cardLp(a));
    }

    /* ================================ вкладка «Звуки» ================================ */

    private static void buildSoundsTab(Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;

        LinearLayout modes = card(a);
        IosSwitch rep = toggle(a, DcrAudioHook.getSoundpadReplaceMic());
        Row r1 = row(a, null, "Заменять микрофон", "Вкл — слышно только звук. Выкл — звук поверх голоса", rep);
        modes.addView(r1.root);
        View div = new View(a);
        div.setBackgroundColor(CARD_STROKE);
        modes.addView(div, lpMargins(-1, dp(a, 1), 0, dp(a, 12), 0, dp(a, 12)));
        IosSwitch mon = toggle(a, DcrAudioHook.getSoundpadLocalMonitor());
        Row r2 = row(a, null, "Слышать самому", "Звук играет и у тебя в динамике", mon);
        modes.addView(r2.root);
        rep.setOnChange(on -> {
            DcrAudioHook.setSoundpadReplaceMic(on);
            DcrPrefs.saveSoundpad(on, DcrAudioHook.getSoundpadLocalMonitor());
        });
        mon.setOnChange(on -> {
            DcrAudioHook.setSoundpadLocalMonitor(on);
            DcrPrefs.saveSoundpad(DcrAudioHook.getSoundpadReplaceMic(), on);
        });
        body.addView(modes, cardLp(a));

        LinearLayout btns = hbox(a);
        LinearLayout add = bigButton(a, IconView.PLUS, "Добавить", BLURPLE, Color.WHITE);
        LinearLayout stop = bigButton(a, IconView.STOP, "Стоп", CHIP, TEXT);
        LinearLayout.LayoutParams l1 = weight(1);
        l1.setMargins(0, 0, dp(a, 5), 0);
        LinearLayout.LayoutParams l2 = weight(1);
        l2.setMargins(dp(a, 5), 0, 0, 0);
        btns.addView(add, l1);
        btns.addView(stop, l2);
        body.addView(btns, lpMargins(-1, -2, 0, 0, 0, dp(a, 4)));
        onTap(add, v -> DcrOverlay.pickAudio(a));
        onTap(stop, v -> {
            DcrAudioHook.stopSoundpad();
            f.runUpdaters();
        });
        f.updaters.add(() -> {
            boolean playing = DcrAudioHook.isSoundpadPlaying();
            setBigButton(stop, playing ? "Стоп · играет" : "Стоп", playing ? RED : CHIP, playing ? Color.WHITE : TEXT);
        });

        body.addView(sectionHeader(a, "Твои звуки · нажми — пойдёт в микрофон"));
        LinearLayout list = vbox(a);
        body.addView(list);
        Runnable rebuild = new Runnable() {
            @Override
            public void run() {
                list.removeAllViews();
                List<File> clips = DcrOverlay.listClips(a);
                if (clips.isEmpty()) {
                    LinearLayout empty = card(a);
                    TextView t = text(a, "Звуков пока нет. Нажми «Добавить» и выбери MP3 / WAV / M4A / OGG — "
                            + "потом жми на звук прямо в звонке.", 14, TEXT2, false);
                    t.setLineSpacing(0, 1.15f);
                    empty.addView(t);
                    list.addView(empty, cardLp(a));
                    return;
                }
                for (File clip : clips) {
                    LinearLayout c = card(a);
                    c.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
                    Row r = row(a, tile(a, 0xFF2B2D52, IconView.PLAY, BLURPLE, 38), clip.getName(),
                            String.format(Locale.US, "%.1f МБ · держи, чтобы удалить", clip.length() / (1024.0 * 1024.0)), null);
                    r.title.setSingleLine(true);
                    r.title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    r.title.setTextSize(15);
                    c.addView(r.root);
                    c.setBackground(pressable(roundStroke(CARD, dp(a, 18), dp(a, 1), CARD_STROKE), dp(a, 18)));
                    onTap(c, v -> new Thread(() -> {
                        try {
                            DcrAudioHook.playSoundpadFile(clip);
                            main.post(f::runUpdaters);
                        } catch (Throwable t) {
                            DcrLog.e("soundpad", t);
                            main.post(() -> message(a, "Не удалось открыть звук",
                                    t.getMessage() != null ? t.getMessage() : "Неподдерживаемый формат"));
                        }
                    }, "dcr-soundpad").start());
                    final Runnable self = this;
                    c.setOnLongClickListener(v -> {
                        confirm(a, "Удалить звук?", clip.getName(), "Удалить", () -> {
                            //noinspection ResultOfMethodCallIgnored
                            clip.delete();
                            self.run();
                        });
                        return true;
                    });
                    list.addView(c, lpMargins(-1, -2, 0, 0, 0, dp(a, 8)));
                }
            }
        };
        soundsChanged = rebuild;
        rebuild.run();
    }

    /* ================================ вкладка «Ещё» ================================ */

    private static void buildMoreTab(Frame f) {
        Activity a = f.activity;
        LinearLayout body = f.body;
        DcrRecorderEngine eng = DcrRecorderEngine.get();

        LinearLayout opts = card(a);
        IosSwitch micSw = toggle(a, eng.includeMicrophone);
        opts.addView(row(a, tile(a, BLURPLE, IconView.MIC, Color.WHITE, 44), "Мой микрофон в записи",
                "Твой голос попадёт в запись и откат", micSw).root);
        micSw.setOnChange(on -> {
            eng.includeMicrophone = on;
            DcrPrefs.setIncludeMic(on);
        });
        View div = new View(a);
        div.setBackgroundColor(CARD_STROKE);
        opts.addView(div, lpMargins(-1, dp(a, 1), 0, dp(a, 12), 0, dp(a, 12)));
        IosSwitch repSw = toggle(a, DcrPrefs.replayEnabled());
        opts.addView(row(a, tile(a, YELLOW, IconView.HISTORY, Color.BLACK, 44), "Откат во время звонка",
                "Последние минуты звонка всегда можно сохранить", repSw).root);
        repSw.setOnChange(on -> DcrPrefs.setReplayEnabled(on));
        body.addView(opts, cardLp(a));

        // Только звук (WAV).
        LinearLayout wavCard = card(a);
        Row wav = row(a, tile(a, 0xFF23A55A, IconView.WAVE, Color.WHITE, 44), "Записать только звук",
                "WAV без сжатия: все участники + ты", chevron(a));
        wavCard.addView(wav.root);
        wavCard.setBackground(pressable(roundStroke(CARD, dp(a, 20), dp(a, 1), CARD_STROKE), dp(a, 20)));
        onTap(wavCard, v -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_VOICE) {
                stopAndShow(a);
            } else if (eng.activeMode() == DcrRecorderEngine.MODE_SCREEN) {
                toast(a, "Сейчас идёт запись видео — останови её на вкладке «Запись»");
            } else {
                eng.startVoice(a, err -> {
                    DcrOverlay.refreshPills();
                    if (err != null) message(top(a), "Не получилось начать запись", err);
                });
            }
        });
        body.addView(wavCard, cardLp(a));
        f.updaters.add(() -> {
            if (eng.activeMode() == DcrRecorderEngine.MODE_VOICE) {
                wav.title.setText("Идёт запись звука · " + mmss(eng.elapsedSeconds()));
                wav.title.setTextColor(RED);
                wav.subtitle.setText("Нажми, чтобы остановить и сохранить WAV");
            } else {
                wav.title.setText("Записать только звук");
                wav.title.setTextColor(TEXT);
                wav.subtitle.setText("WAV без сжатия: все участники + ты");
            }
        });

        body.addView(savedCard(a), cardLp(a));

        LinearLayout clr = card(a);
        clr.addView(row(a, tile(a, 0xFF3A1E20, IconView.TRASH, RED, 44), "Очистить откат",
                "Удалить накопленные минуты звонка", null).root);
        clr.setBackground(pressable(roundStroke(CARD, dp(a, 20), dp(a, 1), CARD_STROKE), dp(a, 20)));
        onTap(clr, v -> confirm(a, "Очистить откат?", "Накопленные минуты будут удалены",
                "Очистить", () -> eng.clearReplay(() -> toast(a, "Откат очищен"))));
        body.addView(clr, cardLp(a));

        // Диагностика.
        body.addView(sectionHeader(a, "Диагностика"));
        LinearLayout diag = card(a);
        TextView dt = text(a, "", 12.5f, TEXT2, false);
        dt.setTypeface(Typeface.MONOSPACE);
        dt.setLineSpacing(0, 1.2f);
        diag.addView(dt);
        body.addView(diag, cardLp(a));
        f.updaters.add(() -> {
            DcrAudioHook.Stats st = DcrAudioHook.getStats();
            dt.setText(String.format(Locale.US,
                    "Хук:        %s (%d методов)\nЗвук канала: %s · %d Гц · %d кан\nМикрофон:    %s · %d Гц · %d кан\n"
                            + "Звонок:      %s\nОткат:       %s · %s\nВойсмод:     %s",
                    st.hooksInstalled ? "OK" : "ОШИБКА", st.hookedMethods,
                    DcrAudioHook.isRemoteActive() ? "идёт" : "нет", st.lastRemoteSampleRate, st.lastRemoteChannels,
                    DcrAudioHook.isMicActive() ? "идёт" : "нет", st.lastMicSampleRate, st.lastMicChannels,
                    DcrAudioHook.isCallActive() ? "да · " + mmss(eng.callSeconds()) : "нет",
                    eng.isReplayRecording() ? "пишется" : "ждёт", mmss(eng.replayAvailableSec()),
                    fxName(DcrAudioHook.getVoiceFxPreset())));
        });

        // Логи.
        LinearLayout logHead = hbox(a);
        logHead.addView(sectionHeader(a, "Логи"), weight(1));
        TextView copy = text(a, "Копировать", 13, BLURPLE, true);
        copy.setPadding(dp(a, 10), dp(a, 8), dp(a, 6), dp(a, 8));
        logHead.addView(copy);
        body.addView(logHead);
        LinearLayout logs = card(a);
        TextView lt = text(a, "", 11, TEXT2, false);
        lt.setTypeface(Typeface.MONOSPACE);
        lt.setTextIsSelectable(true);
        logs.addView(lt);
        body.addView(logs, cardLp(a));
        final int[] lastCount = {-1};
        f.updaters.add(() -> {
            int n = DcrLog.count();
            if (n == lastCount[0]) return;
            lastCount[0] = n;
            List<String> lines = DcrLog.snapshot();
            StringBuilder sb = new StringBuilder();
            int from = Math.max(0, lines.size() - 60);
            for (int i = lines.size() - 1; i >= from; i--) sb.append(lines.get(i)).append('\n');
            lt.setText(sb.length() == 0 ? "пусто" : sb.toString().trim());
        });
        onTap(copy, v -> {
            StringBuilder sb = new StringBuilder();
            for (String s : DcrLog.snapshot()) sb.append(s).append('\n');
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("klounnii logs", sb.toString()));
            toast(a, "Логи скопированы");
        });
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

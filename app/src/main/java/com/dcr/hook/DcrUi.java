package com.dcr.hook;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.animation.PathInterpolator;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Общие элементы интерфейса в стиле iOS-версии: тёмная шторка, карточки, плитки с иконками,
 * чипы, переключатели. Иконки рисуются кодом — у модуля в чужом APK нет своих ресурсов.
 */
final class DcrUi {
    private DcrUi() {}

    /* Палитра iOS-версии (DCROverlayUI.m): почти чёрный графит, без «белых плит». */
    static final int BG = 0xFF08080A;
    static final int CARD = 0xF50D0D10;
    static final int SURFACE = 0xFF121215;
    static final int CARD_STROKE = 0x0FFFFFFF;
    static final int SEGMENT = 0xFF1E1E23;
    static final int CHIP = 0xFF1E1E23;
    static final int SEL = 0xFF34343D;
    static final int TEXT = 0xFFEDEDF0;
    static final int TEXT2 = 0xFFA6A8B0;
    static final int TEXT3 = 0xFF7C7F89;
    static final int GREEN = 0xFF30A46C;
    static final int YELLOW = 0xFFE2A336;
    static final int RED = 0xFFE5484D;
    static final int PURPLE = 0xFF8E7CF0;
    static final int BLURPLE = 0xFF5865F2;
    static final int FOLDER_BG = 0xFF2C2414;

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    static GradientDrawable roundStroke(int color, float radiusPx, int strokePx, int strokeColor) {
        GradientDrawable g = round(color, radiusPx);
        g.setStroke(strokePx, strokeColor);
        return g;
    }

    /** iOS-кривые анимаций. */
    static final PathInterpolator EASE_OUT = new PathInterpolator(0.2f, 0.9f, 0.1f, 1f);   // выезд шторки
    static final PathInterpolator EASE_IN = new PathInterpolator(0.4f, 0f, 1f, 1f);        // уход
    static final PathInterpolator EASE = new PathInterpolator(0.25f, 0.1f, 0.25f, 1f);     // обычная

    /** Фон кнопки (отклик — анимацией, как в iOS, без «волны» Android). */
    static Drawable pressable(Drawable content, float radiusPx) {
        return content;
    }

    /** Нажатие как в iOS: элемент слегка уменьшается и тускнеет, потом плавно возвращается. */
    static void pressFx(View v) {
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.animate().scaleX(0.97f).scaleY(0.97f).alpha(0.72f).setDuration(110)
                            .setInterpolator(EASE).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.animate().scaleX(1f).scaleY(1f).alpha(view.isEnabled() ? 1f : 0.6f).setDuration(260)
                            .setInterpolator(EASE_OUT).start();
                    break;
                default:
                    break;
            }
            return false;
        });
    }

    static void onTap(View v, View.OnClickListener l) {
        pressFx(v);
        v.setOnClickListener(x -> {
            try {
                l.onClick(x);
            } catch (Throwable t) {         // ошибка в меню мода не должна закрывать Discord
                DcrLog.e("нажатие", t);
                DcrBanner.show(IconView.CLOSE, RED, "Не получилось открыть", String.valueOf(t.getMessage()));
            }
        });
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        return t;
    }

    static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    static LinearLayout.LayoutParams lpMargins(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }

    static LinearLayout vbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout hbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    /** Карточка: скруглённый прямоугольник чуть светлее фона шторки. */
    static LinearLayout card(Context c) {
        LinearLayout l = vbox(c);
        l.setBackground(roundStroke(SURFACE, dp(c, 20), dp(c, 1), CARD_STROKE));
        int p = dp(c, 14);
        l.setPadding(p, p, p, p);
        return l;
    }

    static LinearLayout.LayoutParams cardLp(Context c) {
        return lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                0, 0, 0, dp(c, 10));
    }

    /** Квадратная плитка с иконкой (как у пунктов в iOS-меню). */
    static View tile(Context c, int bg, int icon, int iconColor, int sizeDp) {
        FrameLayout f = new FrameLayout(c);
        f.setBackground(round(bg, dp(c, sizeDp * 0.3f)));
        IconView iv = new IconView(c, icon, iconColor);
        int pad = dp(c, sizeDp * 0.22f);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        p.setMargins(pad, pad, pad, pad);
        f.addView(iv, p);
        f.setLayoutParams(lp(dp(c, sizeDp), dp(c, sizeDp)));
        return f;
    }

    /** Строка карточки: плитка, заголовок + подзаголовок, справа — accessory (стрелка, свитч…). */
    static final class Row {
        final LinearLayout root;
        final TextView title;
        final TextView subtitle;

        Row(LinearLayout root, TextView title, TextView subtitle) {
            this.root = root;
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    static Row row(Context c, View tile, String title, String subtitle, View accessory) {
        LinearLayout r = hbox(c);
        if (tile != null) r.addView(tile);
        LinearLayout texts = vbox(c);
        texts.setPadding(tile != null ? dp(c, 12) : 0, 0, dp(c, 8), 0);
        TextView t = text(c, title, 16, TEXT, true);
        texts.addView(t);
        TextView s = null;
        if (subtitle != null) {
            s = text(c, subtitle, 13, TEXT2, false);
            s.setLineSpacing(0, 1.12f);
            s.setPadding(0, dp(c, 4), 0, 0);
            texts.addView(s);
        }
        r.addView(texts, weight(1));
        if (accessory != null) r.addView(accessory);
        return new Row(r, t, s);
    }

    static View chevron(Context c) {
        IconView iv = new IconView(c, IconView.CHEVRON, TEXT3);
        iv.setLayoutParams(lp(dp(c, 18), dp(c, 18)));
        return iv;
    }

    static IosSwitch toggle(Context c, boolean on) {
        IosSwitch sw = new IosSwitch(c);
        sw.setChecked(on, false);
        return sw;
    }

    static int lerpColor(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF, aa = a >>> 24;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF, ba = b >>> 24;
        return ((int) (aa + (ba - aa) * t) << 24) | ((int) (ar + (br - ar) * t) << 16)
                | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }

    /** Переключатель как UISwitch: 51×31, зелёная дорожка, белый круг с тенью, плавный ход. */
    static final class IosSwitch extends View {
        interface OnChange { void changed(boolean on); }

        static final int ON = GREEN;
        static final int OFF = 0xFF39393D;
        private boolean checked;
        private float pos;
        private float press;
        private ValueAnimator anim;
        private OnChange listener;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        IosSwitch(Context c) {
            super(c);
            knob.setColor(Color.WHITE);
            knob.setShadowLayer(dp(c, 2.5f), 0, dp(c, 1.5f), 0x40000000);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            setClickable(true);
            setOnClickListener(v -> toggle());
            setOnTouchListener((v, e) -> {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) animPress(1f);
                else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) animPress(0f);
                return false;
            });
        }

        private void animPress(float to) {
            ValueAnimator a = ValueAnimator.ofFloat(press, to);
            a.setDuration(180);
            a.setInterpolator(EASE);
            a.addUpdateListener(x -> {
                press = (Float) x.getAnimatedValue();
                invalidate();
            });
            a.start();
        }

        void setOnChange(OnChange l) { listener = l; }

        boolean isChecked() { return checked; }

        void toggle() {
            setChecked(!checked, true);
            if (listener != null) listener.changed(checked);
        }

        void setChecked(boolean on, boolean animate) {
            checked = on;
            if (anim != null) anim.cancel();
            float to = on ? 1f : 0f;
            if (!animate) {
                pos = to;
                invalidate();
                return;
            }
            anim = ValueAnimator.ofFloat(pos, to);
            anim.setDuration(280);
            anim.setInterpolator(EASE_OUT);
            anim.addUpdateListener(x -> {
                pos = (Float) x.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(dp(getContext(), 51) + dp(getContext(), 4), dp(getContext(), 31) + dp(getContext(), 4));
        }

        @Override
        protected void onDraw(Canvas c) {
            float inset = dp(getContext(), 2);
            float w = dp(getContext(), 51);
            float h = dp(getContext(), 31);
            r.set(inset, inset, inset + w, inset + h);
            p.setColor(lerpColor(OFF, ON, pos));
            c.drawRoundRect(r, h / 2, h / 2, p);
            float m = dp(getContext(), 2);
            float kr = (h - m * 2) / 2;
            float stretch = dp(getContext(), 6) * press;
            float minX = inset + m + kr;
            float maxX = inset + w - m - kr;
            float cx = minX + (maxX - minX) * pos;
            float left = cx - kr - stretch * pos;
            float right = cx + kr + stretch * (1 - pos);
            r.set(left, inset + m, right, inset + m + kr * 2);
            c.drawRoundRect(r, kr, kr, knob);
        }
    }

    /** Ползунок как UISlider: тонкая дорожка, белый круглый бегунок, щёлкает по шагам. */
    static final class IosSlider extends View {
        interface OnChange { void changed(int index, boolean done); }

        private final int steps;
        private float pos;      // 0..steps-1
        private int index;
        private int fillColor = YELLOW;
        private OnChange listener;
        private ValueAnimator anim;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        IosSlider(Context c, int steps) {
            super(c);
            this.steps = Math.max(2, steps);
            knob.setColor(Color.WHITE);
            knob.setShadowLayer(dp(c, 3), 0, dp(c, 2), 0x55000000);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        void setOnChange(OnChange l) { listener = l; }

        IosSlider tint(int color) {
            fillColor = color;
            return this;
        }

        int index() { return index; }

        void setIndex(int i, boolean animate) {
            i = Math.max(0, Math.min(steps - 1, i));
            index = i;
            if (anim != null) anim.cancel();
            if (!animate) {
                pos = i;
                invalidate();
                return;
            }
            anim = ValueAnimator.ofFloat(pos, i);
            anim.setDuration(260);
            anim.setInterpolator(EASE_OUT);
            anim.addUpdateListener(x -> {
                pos = (Float) x.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        private float knobR() { return dp(getContext(), 14); }

        private float trackL() { return getPaddingLeft() + knobR(); }

        private float trackR() { return getWidth() - getPaddingRight() - knobR(); }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), dp(getContext(), 40));
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX();
            float f = (x - trackL()) / Math.max(1f, trackR() - trackL());
            float v = Math.max(0, Math.min(steps - 1, f * (steps - 1)));
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    if (anim != null) anim.cancel();
                    // fallthrough
                case MotionEvent.ACTION_MOVE: {
                    pos = v;
                    int i = Math.round(v);
                    if (i != index) {
                        index = i;
                        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                        if (listener != null) listener.changed(index, false);
                    }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    setIndex(Math.round(v), true);
                    if (listener != null) listener.changed(index, true);
                    return true;
                default:
                    return false;
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float cy = getHeight() / 2f;
            float th = dp(getContext(), 4);
            float l = trackL();
            float rr = trackR();
            float kx = l + (rr - l) * (pos / (steps - 1));
            p.setColor(0xFF3A3A3C);
            r.set(l - th / 2, cy - th / 2, rr + th / 2, cy + th / 2);
            c.drawRoundRect(r, th / 2, th / 2, p);
            p.setColor(fillColor);
            r.set(l - th / 2, cy - th / 2, kx, cy + th / 2);
            c.drawRoundRect(r, th / 2, th / 2, p);
            c.drawCircle(kx, cy, knobR(), knob);
        }
    }

    static TextView sectionHeader(Context c, String s) {
        TextView t = text(c, s.toUpperCase(), 12, TEXT3, true);
        t.setLetterSpacing(0.08f);
        t.setPadding(dp(c, 6), dp(c, 10), 0, dp(c, 10));
        return t;
    }

    /** Чип статуса как в iOS: высота 24, точка 7, подпись 12. */
    static TextView statusChip(Context c, String label, int dotColor) {
        TextView t = text(c, "", 12, TEXT2, true);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setSingleLine(true);
        t.setPadding(dp(c, 9), 0, dp(c, 10), 0);
        t.setMinHeight(dp(c, 24));
        t.setBackground(round(0x0FFFFFFF, dp(c, 12)));
        setStatus(t, label, dotColor);
        return t;
    }

    /** Цветная точка + подпись; точку рисуем сами, чтобы она не зависела от шрифта. */
    static void setStatus(TextView chip, String label, int dotColor) {
        String key = label + dotColor;
        if (key.equals(chip.getTag())) return;
        chip.setTag(key);
        Context c = chip.getContext();
        GradientDrawable d = round(dotColor, dp(c, 4));
        d.setBounds(0, 0, dp(c, 7), dp(c, 7));
        chip.setCompoundDrawables(d, null, null, null);
        chip.setCompoundDrawablePadding(dp(c, 6));
        chip.setText(label);
    }

    /** Самое жирное начертание для заголовков (heavy на iOS). */
    static Typeface heavy() {
        return Build.VERSION.SDK_INT >= 28 ? Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 800, false)
                : Typeface.create("sans-serif", Typeface.BOLD);
    }

    static Typeface semibold() {
        return Build.VERSION.SDK_INT >= 28 ? Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 600, false)
                : Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    /** Цифры одной ширины — таймер не «прыгает». */
    static TextView mono(TextView t) {
        t.setFontFeatureSettings("tnum");
        return t;
    }

    /** Большая кнопка на всю ширину. */
    static LinearLayout bigButton(Context c, int icon, String label, int bg, int fg) {
        LinearLayout b = hbox(c);
        b.setGravity(Gravity.CENTER);
        b.setMinimumHeight(dp(c, 50));
        b.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12));
        b.setBackground(round(bg, dp(c, 16)));
        pressFx(b);
        if (icon != 0) {
            IconView iv = new IconView(c, icon, fg);
            b.addView(iv, lpMargins(dp(c, 18), dp(c, 18), 0, 0, dp(c, 8), 0));
        }
        TextView t = text(c, label, 15, fg, true);
        b.addView(t);
        b.setClickable(true);
        return b;
    }

    static void setBigButton(LinearLayout b, String label, int bg, int fg) {
        Context c = b.getContext();
        if (b.getBackground() instanceof GradientDrawable) ((GradientDrawable) b.getBackground()).setColor(bg);
        else b.setBackground(round(bg, dp(c, 16)));
        for (int i = 0; i < b.getChildCount(); i++) {
            View v = b.getChildAt(i);
            if (v instanceof TextView) {
                TextView t = (TextView) v;
                if (!label.contentEquals(t.getText())) t.setText(label);
                t.setTextColor(fg);
            } else if (v instanceof IconView) {
                ((IconView) v).setColor(fg);
            }
        }
    }

    /** ScrollView, который не выше заданной высоты (шторка не выше ~85% экрана). */
    static final class MaxScroll extends ScrollView {
        private final int maxH;

        MaxScroll(Context c, int maxH) {
            super(c);
            this.maxH = maxH;
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
        }

        @Override
        protected void onMeasure(int w, int h) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
        }
    }

    /* ================================ иконки ================================ */

    static final class IconView extends View {
        static final int LOGO = 1, TARGET = 2, WAVE = 3, NOTE = 4, MORE = 5, RECORD = 6, WINDOW = 7,
                HISTORY = 8, FOLDER = 9, CLOSE = 10, CHEVRON = 11, DOWNLOAD = 12, PLAY = 13, STOP = 14,
                PLUS = 15, MIC = 16, TRASH = 17, SHARE = 18, VIDEO = 19, CHECK = 20, LOGS = 21, BACK = 22,
                STAR = 23, PERSON = 24, FLAME = 25, HARE = 26, CPU = 27, ANTENNA = 28, WAVEPATH = 29, SPEAKER = 30,
                SPARKLES = 31, FACE = 32, MOON = 33, PHONE = 34, DROP = 35, COLUMNS = 36, MASKS = 37, GAMEPAD = 38,
                EYE = 39, TRAY = 40, BUBBLE = 41, PULSE = 42, DESKTOP = 43, EYE_SLASH = 44, SWAP = 45, REPEAT = 46,
                MIC_OFF = 47, DEAF = 48, LIVE = 49, GLOBE = 50, MOBILE = 51, GATE = 52,
                TV = 53, CHART = 54, PENCIL = 55, LIST = 56, SLIDERS = 57, PEOPLE = 58, PHOTO = 59, BELL = 60,
                DOT = 61, CUT = 62, USERS_CARD = 63, SEARCH = 64, BRAIN = 65;

        private final Glyph glyph;

        IconView(Context c, int icon, int color) {
            super(c);
            glyph = new Glyph(icon, color);
        }

        void setColor(int c) {
            if (c != glyph.color) {
                glyph.color = c;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas cv) {
            glyph.draw(cv, getWidth(), getHeight());
        }
    }

    /** Сам рисунок значка — отдельно от View, чтобы рисовать и в кадр записи. */
    static final class Glyph {
        private static final int LOGO = IconView.LOGO, TARGET = IconView.TARGET, WAVE = IconView.WAVE, NOTE = IconView.NOTE, MORE = IconView.MORE, RECORD = IconView.RECORD, WINDOW = IconView.WINDOW, HISTORY = IconView.HISTORY, FOLDER = IconView.FOLDER, CLOSE = IconView.CLOSE, CHEVRON = IconView.CHEVRON, DOWNLOAD = IconView.DOWNLOAD, PLAY = IconView.PLAY, STOP = IconView.STOP, PLUS = IconView.PLUS, MIC = IconView.MIC, TRASH = IconView.TRASH, SHARE = IconView.SHARE, VIDEO = IconView.VIDEO, CHECK = IconView.CHECK, LOGS = IconView.LOGS, BACK = IconView.BACK, STAR = IconView.STAR, PERSON = IconView.PERSON, FLAME = IconView.FLAME, HARE = IconView.HARE, CPU = IconView.CPU, ANTENNA = IconView.ANTENNA, WAVEPATH = IconView.WAVEPATH, SPEAKER = IconView.SPEAKER, SPARKLES = IconView.SPARKLES, FACE = IconView.FACE, MOON = IconView.MOON, PHONE = IconView.PHONE, DROP = IconView.DROP, COLUMNS = IconView.COLUMNS, MASKS = IconView.MASKS, GAMEPAD = IconView.GAMEPAD, EYE = IconView.EYE, TRAY = IconView.TRAY, BUBBLE = IconView.BUBBLE, PULSE = IconView.PULSE, DESKTOP = IconView.DESKTOP, EYE_SLASH = IconView.EYE_SLASH, SWAP = IconView.SWAP, REPEAT = IconView.REPEAT, MIC_OFF = IconView.MIC_OFF, DEAF = IconView.DEAF, LIVE = IconView.LIVE, GLOBE = IconView.GLOBE, MOBILE = IconView.MOBILE, GATE = IconView.GATE, TV = IconView.TV, CHART = IconView.CHART, PENCIL = IconView.PENCIL, LIST = IconView.LIST, SLIDERS = IconView.SLIDERS, PEOPLE = IconView.PEOPLE, PHOTO = IconView.PHOTO, BELL = IconView.BELL, DOT = IconView.DOT, CUT = IconView.CUT, USERS_CARD = IconView.USERS_CARD, SEARCH = IconView.SEARCH, BRAIN = IconView.BRAIN;

        private final int icon;
        int color;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF r = new RectF();

        Glyph(int icon, int color) {
            this.icon = icon;
            this.color = color;
            fill.setStyle(Paint.Style.FILL);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
        }

        void draw(Canvas cv, float w, float h) {
            float s = Math.min(w, h);
            cv.save();
            cv.translate((w - s) / 2f, (h - s) / 2f);
            fill.setColor(color);
            stroke.setColor(color);
            stroke.setStrokeWidth(Math.max(1.5f, s * 0.1f));
            path.reset();
            switch (icon) {
                case LOGO: {
                    // лицо с объёмным градиентом и светящимися глазами — как DCRDrawLogo из iOS
                    float fw = s * 0.88f, fh = fw * (540f / 580f);
                    float fx = (s - fw) / 2f, fy = (s - fh) / 2f;
                    float rad = fw * 0.26f;
                    r.set(fx, fy, fx + fw, fy + fh);
                    android.graphics.LinearGradient body = new android.graphics.LinearGradient(
                            0, fy, 0, fy + fh, 0xFF5E5E6B, 0xFF25252D, android.graphics.Shader.TileMode.CLAMP);
                    fill.setShader(body);
                    cv.drawRoundRect(r, rad, rad, fill);
                    fill.setShader(null);
                    // светлый ободок, ярче сверху
                    float line = Math.max(0.75f, fw * 0.016f);
                    stroke.setShader(new android.graphics.LinearGradient(
                            0, fy, 0, fy + fh, 0x99FFFFFF, 0x12FFFFFF, android.graphics.Shader.TileMode.CLAMP));
                    stroke.setStrokeWidth(line);
                    RectF rim = new RectF(fx + line / 2, fy + line / 2, fx + fw - line / 2, fy + fh - line / 2);
                    cv.drawRoundRect(rim, rad, rad, stroke);
                    stroke.setShader(null);
                    // глаза со свечением (цвет = color)
                    float e = fw * 0.214f, ey = fy + fh * 0.367f;
                    float ex1 = fx + fw * 0.2f, ex2 = fx + fw * 0.586f;
                    int glow = (color & 0x00FFFFFF) | 0x40000000;
                    fill.setColor(glow);
                    float gi = e * 0.5f;
                    r.set(ex1 - gi, ey - gi, ex1 + e + gi, ey + e + gi);
                    cv.drawRoundRect(r, (e + gi) * 0.27f, (e + gi) * 0.27f, fill);
                    r.set(ex2 - gi, ey - gi, ex2 + e + gi, ey + e + gi);
                    cv.drawRoundRect(r, (e + gi) * 0.27f, (e + gi) * 0.27f, fill);
                    fill.setColor(color);
                    r.set(ex1, ey, ex1 + e, ey + e);
                    cv.drawRoundRect(r, e * 0.27f, e * 0.27f, fill);
                    r.set(ex2, ey, ex2 + e, ey + e);
                    cv.drawRoundRect(r, e * 0.27f, e * 0.27f, fill);
                    break;
                }
                case TARGET: {
                    stroke.setStrokeWidth(s * 0.09f);
                    cv.drawCircle(s / 2, s / 2, s * 0.42f, stroke);
                    cv.drawCircle(s / 2, s / 2, s * 0.2f, fill);
                    break;
                }
                case WAVE: {
                    stroke.setStrokeWidth(s * 0.11f);
                    float[] hs = {0.3f, 0.6f, 0.85f, 0.55f, 0.3f};
                    for (int i = 0; i < hs.length; i++) {
                        float x = s * (0.12f + i * 0.19f);
                        cv.drawLine(x, s * (0.5f - hs[i] / 2), x, s * (0.5f + hs[i] / 2), stroke);
                    }
                    break;
                }
                case NOTE: {
                    cv.drawOval(new RectF(s * 0.12f, s * 0.62f, s * 0.46f, s * 0.9f), fill);
                    stroke.setStrokeWidth(s * 0.09f);
                    cv.drawLine(s * 0.42f, s * 0.76f, s * 0.42f, s * 0.12f, stroke);
                    path.moveTo(s * 0.42f, s * 0.12f);
                    path.cubicTo(s * 0.6f, s * 0.2f, s * 0.82f, s * 0.24f, s * 0.78f, s * 0.48f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case MORE: {
                    stroke.setStrokeWidth(s * 0.08f);
                    cv.drawCircle(s / 2, s / 2, s * 0.43f, stroke);
                    for (int i = -1; i <= 1; i++) cv.drawCircle(s / 2 + i * s * 0.2f, s / 2, s * 0.065f, fill);
                    break;
                }
                case RECORD: {
                    stroke.setStrokeWidth(s * 0.09f);
                    cv.drawCircle(s / 2, s / 2, s * 0.42f, stroke);
                    cv.drawCircle(s / 2, s / 2, s * 0.24f, fill);
                    break;
                }
                case WINDOW: {
                    stroke.setStrokeWidth(s * 0.09f);
                    r.set(s * 0.06f, s * 0.26f, s * 0.7f, s * 0.84f);
                    cv.drawRoundRect(r, s * 0.1f, s * 0.1f, stroke);
                    path.moveTo(s * 0.3f, s * 0.26f);
                    path.lineTo(s * 0.3f, s * 0.16f);
                    path.lineTo(s * 0.94f, s * 0.16f);
                    path.lineTo(s * 0.94f, s * 0.7f);
                    path.lineTo(s * 0.7f, s * 0.7f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case HISTORY: {
                    stroke.setStrokeWidth(s * 0.09f);
                    r.set(s * 0.12f, s * 0.12f, s * 0.88f, s * 0.88f);
                    cv.drawArc(r, 200, 290, false, stroke);
                    path.moveTo(s * 0.04f, s * 0.3f);
                    path.lineTo(s * 0.16f, s * 0.44f);
                    path.lineTo(s * 0.32f, s * 0.32f);
                    cv.drawPath(path, stroke);
                    cv.drawLine(s * 0.5f, s * 0.3f, s * 0.5f, s * 0.52f, stroke);
                    cv.drawLine(s * 0.5f, s * 0.52f, s * 0.64f, s * 0.62f, stroke);
                    break;
                }
                case FOLDER: {
                    path.moveTo(s * 0.06f, s * 0.24f);
                    path.lineTo(s * 0.38f, s * 0.24f);
                    path.lineTo(s * 0.46f, s * 0.33f);
                    path.lineTo(s * 0.94f, s * 0.33f);
                    path.lineTo(s * 0.94f, s * 0.82f);
                    path.lineTo(s * 0.06f, s * 0.82f);
                    path.close();
                    cv.drawPath(path, fill);
                    break;
                }
                case CLOSE: {
                    stroke.setStrokeWidth(s * 0.11f);
                    cv.drawLine(s * 0.25f, s * 0.25f, s * 0.75f, s * 0.75f, stroke);
                    cv.drawLine(s * 0.75f, s * 0.25f, s * 0.25f, s * 0.75f, stroke);
                    break;
                }
                case CHEVRON: {
                    stroke.setStrokeWidth(s * 0.12f);
                    path.moveTo(s * 0.38f, s * 0.2f);
                    path.lineTo(s * 0.66f, s * 0.5f);
                    path.lineTo(s * 0.38f, s * 0.8f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case BACK: {
                    stroke.setStrokeWidth(s * 0.12f);
                    path.moveTo(s * 0.62f, s * 0.2f);
                    path.lineTo(s * 0.34f, s * 0.5f);
                    path.lineTo(s * 0.62f, s * 0.8f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case DOWNLOAD: {
                    stroke.setStrokeWidth(s * 0.1f);
                    cv.drawLine(s * 0.5f, s * 0.1f, s * 0.5f, s * 0.62f, stroke);
                    path.moveTo(s * 0.28f, s * 0.42f);
                    path.lineTo(s * 0.5f, s * 0.64f);
                    path.lineTo(s * 0.72f, s * 0.42f);
                    path.moveTo(s * 0.12f, s * 0.66f);
                    path.lineTo(s * 0.12f, s * 0.88f);
                    path.lineTo(s * 0.88f, s * 0.88f);
                    path.lineTo(s * 0.88f, s * 0.66f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case PLAY: {
                    path.moveTo(s * 0.26f, s * 0.14f);
                    path.lineTo(s * 0.86f, s * 0.5f);
                    path.lineTo(s * 0.26f, s * 0.86f);
                    path.close();
                    cv.drawPath(path, fill);
                    break;
                }
                case STOP: {
                    r.set(s * 0.2f, s * 0.2f, s * 0.8f, s * 0.8f);
                    cv.drawRoundRect(r, s * 0.1f, s * 0.1f, fill);
                    break;
                }
                case PLUS: {
                    stroke.setStrokeWidth(s * 0.11f);
                    cv.drawLine(s * 0.5f, s * 0.16f, s * 0.5f, s * 0.84f, stroke);
                    cv.drawLine(s * 0.16f, s * 0.5f, s * 0.84f, s * 0.5f, stroke);
                    break;
                }
                case MIC: {
                    r.set(s * 0.34f, s * 0.06f, s * 0.66f, s * 0.6f);
                    cv.drawRoundRect(r, s * 0.16f, s * 0.16f, fill);
                    stroke.setStrokeWidth(s * 0.08f);
                    r.set(s * 0.2f, s * 0.26f, s * 0.8f, s * 0.74f);
                    cv.drawArc(r, 0, 180, false, stroke);
                    cv.drawLine(s * 0.5f, s * 0.74f, s * 0.5f, s * 0.92f, stroke);
                    break;
                }
                case TRASH: {
                    stroke.setStrokeWidth(s * 0.08f);
                    cv.drawLine(s * 0.14f, s * 0.24f, s * 0.86f, s * 0.24f, stroke);
                    cv.drawLine(s * 0.38f, s * 0.12f, s * 0.62f, s * 0.12f, stroke);
                    path.moveTo(s * 0.24f, s * 0.24f);
                    path.lineTo(s * 0.3f, s * 0.88f);
                    path.lineTo(s * 0.7f, s * 0.88f);
                    path.lineTo(s * 0.76f, s * 0.24f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case SHARE: {
                    stroke.setStrokeWidth(s * 0.09f);
                    cv.drawLine(s * 0.5f, s * 0.08f, s * 0.5f, s * 0.6f, stroke);
                    path.moveTo(s * 0.3f, s * 0.26f);
                    path.lineTo(s * 0.5f, s * 0.08f);
                    path.lineTo(s * 0.7f, s * 0.26f);
                    path.moveTo(s * 0.32f, s * 0.42f);
                    path.lineTo(s * 0.16f, s * 0.42f);
                    path.lineTo(s * 0.16f, s * 0.9f);
                    path.lineTo(s * 0.84f, s * 0.9f);
                    path.lineTo(s * 0.84f, s * 0.42f);
                    path.lineTo(s * 0.68f, s * 0.42f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case VIDEO: {
                    r.set(s * 0.06f, s * 0.26f, s * 0.68f, s * 0.74f);
                    cv.drawRoundRect(r, s * 0.1f, s * 0.1f, fill);
                    path.moveTo(s * 0.72f, s * 0.46f);
                    path.lineTo(s * 0.94f, s * 0.3f);
                    path.lineTo(s * 0.94f, s * 0.7f);
                    path.lineTo(s * 0.72f, s * 0.54f);
                    path.close();
                    cv.drawPath(path, fill);
                    break;
                }
                case CHECK: {
                    stroke.setStrokeWidth(s * 0.13f);
                    path.moveTo(s * 0.18f, s * 0.52f);
                    path.lineTo(s * 0.42f, s * 0.76f);
                    path.lineTo(s * 0.84f, s * 0.26f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case LOGS: {
                    stroke.setStrokeWidth(s * 0.09f);
                    r.set(s * 0.14f, s * 0.08f, s * 0.86f, s * 0.92f);
                    cv.drawRoundRect(r, s * 0.1f, s * 0.1f, stroke);
                    cv.drawLine(s * 0.32f, s * 0.34f, s * 0.68f, s * 0.34f, stroke);
                    cv.drawLine(s * 0.32f, s * 0.52f, s * 0.68f, s * 0.52f, stroke);
                    cv.drawLine(s * 0.32f, s * 0.7f, s * 0.54f, s * 0.7f, stroke);
                    break;
                }
                case STAR: {
                    for (int i = 0; i < 10; i++) {
                        double a = -Math.PI / 2 + i * Math.PI / 5;
                        float rr = (i % 2 == 0) ? s * 0.46f : s * 0.2f;
                        float x = s / 2 + (float) Math.cos(a) * rr, y = s * 0.53f + (float) Math.sin(a) * rr;
                        if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                    }
                    path.close();
                    stroke.setStrokeWidth(s * 0.06f);
                    cv.drawPath(path, fill);
                    cv.drawPath(path, stroke);
                    break;
                }
                case PERSON: {
                    cv.drawCircle(s / 2, s * 0.28f, s * 0.18f, fill);
                    r.set(s * 0.16f, s * 0.52f, s * 0.84f, s * 1.18f);
                    cv.drawArc(r, 180, 180, true, fill);
                    break;
                }
                case FLAME: {
                    path.moveTo(s * 0.5f, s * 0.04f);
                    path.cubicTo(s * 0.62f, s * 0.26f, s * 0.86f, s * 0.4f, s * 0.84f, s * 0.64f);
                    path.cubicTo(s * 0.82f, s * 0.86f, s * 0.66f, s * 0.96f, s * 0.5f, s * 0.96f);
                    path.cubicTo(s * 0.32f, s * 0.96f, s * 0.16f, s * 0.84f, s * 0.16f, s * 0.62f);
                    path.cubicTo(s * 0.16f, s * 0.46f, s * 0.26f, s * 0.36f, s * 0.32f, s * 0.3f);
                    path.cubicTo(s * 0.34f, s * 0.42f, s * 0.38f, s * 0.48f, s * 0.44f, s * 0.5f);
                    path.cubicTo(s * 0.42f, s * 0.34f, s * 0.46f, s * 0.18f, s * 0.5f, s * 0.04f);
                    path.close();
                    cv.drawPath(path, fill);
                    break;
                }
                case HARE: {
                    r.set(s * 0.22f, s * 0.04f, s * 0.42f, s * 0.5f);
                    cv.drawOval(r, fill);
                    r.set(s * 0.5f, s * 0.04f, s * 0.7f, s * 0.5f);
                    cv.drawOval(r, fill);
                    cv.drawCircle(s * 0.46f, s * 0.6f, s * 0.24f, fill);
                    r.set(s * 0.3f, s * 0.7f, s * 0.86f, s * 0.98f);
                    cv.drawOval(r, fill);
                    break;
                }
                case CPU: {
                    stroke.setStrokeWidth(s * 0.07f);
                    r.set(s * 0.24f, s * 0.24f, s * 0.76f, s * 0.76f);
                    cv.drawRoundRect(r, s * 0.08f, s * 0.08f, stroke);
                    r.set(s * 0.38f, s * 0.38f, s * 0.62f, s * 0.62f);
                    cv.drawRect(r, fill);
                    for (int i = 0; i < 3; i++) {
                        float k = s * (0.34f + i * 0.16f);
                        cv.drawLine(k, s * 0.06f, k, s * 0.22f, stroke);
                        cv.drawLine(k, s * 0.78f, k, s * 0.94f, stroke);
                        cv.drawLine(s * 0.06f, k, s * 0.22f, k, stroke);
                        cv.drawLine(s * 0.78f, k, s * 0.94f, k, stroke);
                    }
                    break;
                }
                case ANTENNA: {
                    stroke.setStrokeWidth(s * 0.08f);
                    cv.drawCircle(s / 2, s * 0.42f, s * 0.08f, fill);
                    cv.drawLine(s / 2, s * 0.5f, s / 2, s * 0.94f, stroke);
                    r.set(s * 0.26f, s * 0.18f, s * 0.74f, s * 0.66f);
                    cv.drawArc(r, 135, 90, false, stroke);
                    cv.drawArc(r, -45, 90, false, stroke);
                    r.set(s * 0.08f, s * 0.0f, s * 0.92f, s * 0.84f);
                    cv.drawArc(r, 140, 80, false, stroke);
                    cv.drawArc(r, -40, 80, false, stroke);
                    break;
                }
                case WAVEPATH: {
                    stroke.setStrokeWidth(s * 0.09f);
                    path.moveTo(s * 0.04f, s * 0.5f);
                    for (int i = 0; i <= 24; i++) {
                        float x = s * (0.04f + i * 0.0383f);
                        float env = (float) Math.sin(Math.PI * i / 24.0);
                        float y = s * (0.5f - 0.36f * env * (float) Math.sin(i * 1.3));
                        path.lineTo(x, y);
                    }
                    cv.drawPath(path, stroke);
                    break;
                }
                case SPEAKER: {
                    path.moveTo(s * 0.06f, s * 0.36f);
                    path.lineTo(s * 0.24f, s * 0.36f);
                    path.lineTo(s * 0.48f, s * 0.14f);
                    path.lineTo(s * 0.48f, s * 0.86f);
                    path.lineTo(s * 0.24f, s * 0.64f);
                    path.lineTo(s * 0.06f, s * 0.64f);
                    path.close();
                    cv.drawPath(path, fill);
                    stroke.setStrokeWidth(s * 0.08f);
                    r.set(s * 0.36f, s * 0.3f, s * 0.76f, s * 0.7f);
                    cv.drawArc(r, -50, 100, false, stroke);
                    r.set(s * 0.3f, s * 0.12f, s * 0.96f, s * 0.88f);
                    cv.drawArc(r, -50, 100, false, stroke);
                    break;
                }
                case SPARKLES: {
                    drawSpark(cv, s * 0.42f, s * 0.54f, s * 0.36f);
                    drawSpark(cv, s * 0.78f, s * 0.22f, s * 0.18f);
                    drawSpark(cv, s * 0.8f, s * 0.8f, s * 0.13f);
                    break;
                }
                case BRAIN: {                       // два полушария и бороздки
                    stroke.setStrokeWidth(s * 0.08f);
                    for (int side = -1; side <= 1; side += 2) {
                        path.moveTo(s * 0.5f, s * 0.14f);
                        path.cubicTo(s * (0.5f + side * 0.1f), s * 0.02f, s * (0.5f + side * 0.3f), s * 0.08f, s * (0.5f + side * 0.29f), s * 0.24f);
                        path.cubicTo(s * (0.5f + side * 0.46f), s * 0.28f, s * (0.5f + side * 0.49f), s * 0.48f, s * (0.5f + side * 0.39f), s * 0.56f);
                        path.cubicTo(s * (0.5f + side * 0.46f), s * 0.74f, s * (0.5f + side * 0.32f), s * 0.86f, s * (0.5f + side * 0.22f), s * 0.83f);
                        path.cubicTo(s * (0.5f + side * 0.16f), s * 0.96f, s * (0.5f + side * 0.04f), s * 0.95f, s * 0.5f, s * 0.86f);
                    }
                    path.moveTo(s * 0.5f, s * 0.14f);
                    path.lineTo(s * 0.5f, s * 0.86f);
                    path.moveTo(s * 0.5f, s * 0.42f);
                    path.quadTo(s * 0.36f, s * 0.44f, s * 0.33f, s * 0.32f);
                    path.moveTo(s * 0.5f, s * 0.6f);
                    path.quadTo(s * 0.64f, s * 0.6f, s * 0.67f, s * 0.48f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case FACE: {
                    stroke.setStrokeWidth(s * 0.08f);
                    cv.drawCircle(s / 2, s / 2, s * 0.42f, stroke);
                    cv.drawCircle(s * 0.36f, s * 0.4f, s * 0.06f, fill);
                    cv.drawCircle(s * 0.64f, s * 0.4f, s * 0.06f, fill);
                    r.set(s * 0.3f, s * 0.38f, s * 0.7f, s * 0.72f);
                    cv.drawArc(r, 25, 130, false, stroke);
                    break;
                }
                case MOON: {
                    path.addCircle(s * 0.46f, s * 0.54f, s * 0.38f, Path.Direction.CW);
                    Path cut = new Path();
                    cut.addCircle(s * 0.66f, s * 0.38f, s * 0.32f, Path.Direction.CW);
                    path.op(cut, Path.Op.DIFFERENCE);
                    cv.drawPath(path, fill);
                    drawSpark(cv, s * 0.8f, s * 0.14f, s * 0.12f);
                    break;
                }
                case PHONE: {
                    stroke.setStrokeWidth(s * 0.2f);
                    path.moveTo(s * 0.24f, s * 0.16f);
                    path.cubicTo(s * 0.12f, s * 0.42f, s * 0.48f, s * 0.86f, s * 0.82f, s * 0.78f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case DROP: {
                    path.moveTo(s * 0.5f, s * 0.06f);
                    path.cubicTo(s * 0.64f, s * 0.3f, s * 0.82f, s * 0.46f, s * 0.82f, s * 0.64f);
                    path.cubicTo(s * 0.82f, s * 0.84f, s * 0.66f, s * 0.96f, s * 0.5f, s * 0.96f);
                    path.cubicTo(s * 0.34f, s * 0.96f, s * 0.18f, s * 0.84f, s * 0.18f, s * 0.64f);
                    path.cubicTo(s * 0.18f, s * 0.46f, s * 0.36f, s * 0.3f, s * 0.5f, s * 0.06f);
                    path.close();
                    cv.drawPath(path, fill);
                    break;
                }
                case COLUMNS: {
                    path.moveTo(s * 0.5f, s * 0.06f);
                    path.lineTo(s * 0.94f, s * 0.3f);
                    path.lineTo(s * 0.06f, s * 0.3f);
                    path.close();
                    cv.drawPath(path, fill);
                    for (int i = 0; i < 4; i++) {
                        float x = s * (0.16f + i * 0.22f);
                        cv.drawRect(x, s * 0.36f, x + s * 0.12f, s * 0.78f, fill);
                    }
                    cv.drawRect(s * 0.06f, s * 0.82f, s * 0.94f, s * 0.94f, fill);
                    break;
                }
                case MASKS: {
                    path.moveTo(s * 0.1f, s * 0.14f);
                    path.lineTo(s * 0.62f, s * 0.14f);
                    path.lineTo(s * 0.62f, s * 0.44f);
                    path.cubicTo(s * 0.62f, s * 0.7f, s * 0.1f, s * 0.7f, s * 0.1f, s * 0.44f);
                    path.close();
                    cv.drawPath(path, fill);
                    Path p2 = new Path();
                    p2.moveTo(s * 0.4f, s * 0.36f);
                    p2.lineTo(s * 0.92f, s * 0.36f);
                    p2.lineTo(s * 0.92f, s * 0.66f);
                    p2.cubicTo(s * 0.92f, s * 0.94f, s * 0.4f, s * 0.94f, s * 0.4f, s * 0.66f);
                    p2.close();
                    cv.drawPath(p2, fill);
                    break;
                }
                case GAMEPAD: {
                    r.set(s * 0.04f, s * 0.26f, s * 0.96f, s * 0.8f);
                    Paint hole = new Paint(Paint.ANTI_ALIAS_FLAG);
                    hole.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
                    int sl = cv.saveLayer(0, 0, s, s, null);
                    cv.drawRoundRect(r, s * 0.26f, s * 0.26f, fill);
                    cv.drawRect(s * 0.2f, s * 0.48f, s * 0.42f, s * 0.56f, hole);
                    cv.drawRect(s * 0.27f, s * 0.41f, s * 0.35f, s * 0.63f, hole);
                    cv.drawCircle(s * 0.66f, s * 0.46f, s * 0.05f, hole);
                    cv.drawCircle(s * 0.76f, s * 0.58f, s * 0.05f, hole);
                    cv.restoreToCount(sl);
                    break;
                }
                case EYE:
                case EYE_SLASH: {
                    stroke.setStrokeWidth(s * 0.08f);
                    path.moveTo(s * 0.04f, s * 0.5f);
                    path.cubicTo(s * 0.3f, s * 0.12f, s * 0.7f, s * 0.12f, s * 0.96f, s * 0.5f);
                    path.cubicTo(s * 0.7f, s * 0.88f, s * 0.3f, s * 0.88f, s * 0.04f, s * 0.5f);
                    cv.drawPath(path, stroke);
                    cv.drawCircle(s / 2, s / 2, s * 0.14f, fill);
                    if (icon == EYE_SLASH) cv.drawLine(s * 0.14f, s * 0.12f, s * 0.86f, s * 0.88f, stroke);
                    break;
                }
                case TRAY: {
                    stroke.setStrokeWidth(s * 0.08f);
                    path.moveTo(s * 0.08f, s * 0.56f);
                    path.lineTo(s * 0.3f, s * 0.56f);
                    path.lineTo(s * 0.36f, s * 0.68f);
                    path.lineTo(s * 0.64f, s * 0.68f);
                    path.lineTo(s * 0.7f, s * 0.56f);
                    path.lineTo(s * 0.92f, s * 0.56f);
                    path.lineTo(s * 0.92f, s * 0.9f);
                    path.lineTo(s * 0.08f, s * 0.9f);
                    path.close();
                    cv.drawPath(path, stroke);
                    cv.drawLine(s / 2, s * 0.06f, s / 2, s * 0.46f, stroke);
                    Path ar = new Path();
                    ar.moveTo(s * 0.34f, s * 0.32f);
                    ar.lineTo(s * 0.5f, s * 0.48f);
                    ar.lineTo(s * 0.66f, s * 0.32f);
                    cv.drawPath(ar, stroke);
                    break;
                }
                case BUBBLE: {
                    r.set(s * 0.06f, s * 0.1f, s * 0.94f, s * 0.72f);
                    cv.drawRoundRect(r, s * 0.18f, s * 0.18f, fill);
                    path.moveTo(s * 0.22f, s * 0.66f);
                    path.lineTo(s * 0.2f, s * 0.92f);
                    path.lineTo(s * 0.44f, s * 0.7f);
                    path.close();
                    cv.drawPath(path, fill);
                    break;
                }
                case PULSE: {
                    stroke.setStrokeWidth(s * 0.09f);
                    path.moveTo(s * 0.04f, s * 0.54f);
                    path.lineTo(s * 0.28f, s * 0.54f);
                    path.lineTo(s * 0.38f, s * 0.24f);
                    path.lineTo(s * 0.54f, s * 0.82f);
                    path.lineTo(s * 0.66f, s * 0.44f);
                    path.lineTo(s * 0.72f, s * 0.54f);
                    path.lineTo(s * 0.96f, s * 0.54f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case DESKTOP: {
                    stroke.setStrokeWidth(s * 0.08f);
                    r.set(s * 0.06f, s * 0.12f, s * 0.94f, s * 0.7f);
                    cv.drawRoundRect(r, s * 0.08f, s * 0.08f, stroke);
                    cv.drawLine(s / 2, s * 0.7f, s / 2, s * 0.86f, stroke);
                    cv.drawLine(s * 0.3f, s * 0.88f, s * 0.7f, s * 0.88f, stroke);
                    break;
                }
                case MOBILE: {
                    stroke.setStrokeWidth(s * 0.08f);
                    r.set(s * 0.26f, s * 0.06f, s * 0.74f, s * 0.94f);
                    cv.drawRoundRect(r, s * 0.1f, s * 0.1f, stroke);
                    cv.drawLine(s * 0.42f, s * 0.8f, s * 0.58f, s * 0.8f, stroke);
                    break;
                }
                case GLOBE: {
                    stroke.setStrokeWidth(s * 0.07f);
                    cv.drawCircle(s / 2, s / 2, s * 0.42f, stroke);
                    r.set(s * 0.32f, s * 0.08f, s * 0.68f, s * 0.92f);
                    cv.drawOval(r, stroke);
                    cv.drawLine(s * 0.08f, s / 2, s * 0.92f, s / 2, stroke);
                    break;
                }
                case SWAP: {
                    stroke.setStrokeWidth(s * 0.09f);
                    cv.drawLine(s * 0.1f, s * 0.32f, s * 0.86f, s * 0.32f, stroke);
                    cv.drawLine(s * 0.66f, s * 0.14f, s * 0.86f, s * 0.32f, stroke);
                    cv.drawLine(s * 0.9f, s * 0.68f, s * 0.14f, s * 0.68f, stroke);
                    cv.drawLine(s * 0.34f, s * 0.86f, s * 0.14f, s * 0.68f, stroke);
                    break;
                }
                case REPEAT: {
                    stroke.setStrokeWidth(s * 0.09f);
                    r.set(s * 0.12f, s * 0.22f, s * 0.88f, s * 0.78f);
                    cv.drawArc(r, 200, 250, false, stroke);
                    path.moveTo(s * 0.04f, s * 0.34f);
                    path.lineTo(s * 0.14f, s * 0.5f);
                    path.lineTo(s * 0.3f, s * 0.38f);
                    cv.drawPath(path, stroke);
                    break;
                }
                case MIC_OFF:
                case DEAF: {
                    if (icon == MIC_OFF) {
                        r.set(s * 0.34f, s * 0.06f, s * 0.66f, s * 0.6f);
                        cv.drawRoundRect(r, s * 0.16f, s * 0.16f, fill);
                        stroke.setStrokeWidth(s * 0.08f);
                        r.set(s * 0.2f, s * 0.26f, s * 0.8f, s * 0.74f);
                        cv.drawArc(r, 0, 180, false, stroke);
                        cv.drawLine(s * 0.5f, s * 0.74f, s * 0.5f, s * 0.92f, stroke);
                    } else {
                        stroke.setStrokeWidth(s * 0.09f);
                        r.set(s * 0.14f, s * 0.14f, s * 0.86f, s * 0.86f);
                        cv.drawArc(r, 180, 180, false, stroke);
                        cv.drawRoundRect(s * 0.1f, s * 0.5f, s * 0.3f, s * 0.86f, s * 0.06f, s * 0.06f, fill);
                        cv.drawRoundRect(s * 0.7f, s * 0.5f, s * 0.9f, s * 0.86f, s * 0.06f, s * 0.06f, fill);
                    }
                    stroke.setStrokeWidth(s * 0.1f);
                    cv.drawLine(s * 0.1f, s * 0.08f, s * 0.9f, s * 0.92f, stroke);
                    break;
                }
                case LIVE: {
                    stroke.setStrokeWidth(s * 0.08f);
                    cv.drawCircle(s / 2, s / 2, s * 0.12f, fill);
                    r.set(s * 0.24f, s * 0.24f, s * 0.76f, s * 0.76f);
                    cv.drawArc(r, 135, 90, false, stroke);
                    cv.drawArc(r, -45, 90, false, stroke);
                    r.set(s * 0.06f, s * 0.06f, s * 0.94f, s * 0.94f);
                    cv.drawArc(r, 140, 80, false, stroke);
                    cv.drawArc(r, -40, 80, false, stroke);
                    break;
                }
                case GATE: {
                    stroke.setStrokeWidth(s * 0.09f);
                    float[] hs = {0.2f, 0.5f, 0.8f, 0.5f, 0.2f};
                    for (int i = 0; i < hs.length; i++) {
                        float x = s * (0.12f + i * 0.14f);
                        cv.drawLine(x, s * (0.42f - hs[i] / 2.6f), x, s * (0.42f + hs[i] / 2.6f), stroke);
                    }
                    cv.drawLine(s * 0.6f, s * 0.84f, s * 0.94f, s * 0.84f, stroke);
                    break;
                }
                case TV: {
                    stroke.setStrokeWidth(s * 0.085f);
                    r.set(s * 0.06f, s * 0.16f, s * 0.94f, s * 0.74f);
                    cv.drawRoundRect(r, s * 0.1f, s * 0.1f, stroke);
                    cv.drawLine(s * 0.32f, s * 0.89f, s * 0.68f, s * 0.89f, stroke);
                    path.moveTo(s * 0.42f, s * 0.31f);
                    path.lineTo(s * 0.64f, s * 0.45f);
                    path.lineTo(s * 0.42f, s * 0.59f);
                    path.close();
                    cv.drawPath(path, fill);
                    break;
                }
                case CHART: {
                    float[] hs = {0.34f, 0.58f, 0.82f};
                    for (int i = 0; i < 3; i++) {
                        float x = s * (0.1f + i * 0.29f);
                        r.set(x, s * (0.92f - hs[i]), x + s * 0.21f, s * 0.92f);
                        cv.drawRoundRect(r, s * 0.05f, s * 0.05f, fill);
                    }
                    break;
                }
                case PENCIL: {
                    cv.save();
                    cv.rotate(45, s / 2, s / 2);
                    r.set(s * 0.39f, s * 0.02f, s * 0.61f, s * 0.16f);
                    cv.drawRoundRect(r, s * 0.05f, s * 0.05f, fill);
                    cv.drawRect(s * 0.39f, s * 0.21f, s * 0.61f, s * 0.76f, fill);
                    path.moveTo(s * 0.39f, s * 0.8f);
                    path.lineTo(s * 0.61f, s * 0.8f);
                    path.lineTo(s * 0.5f, s * 1.0f);
                    path.close();
                    cv.drawPath(path, fill);
                    cv.restore();
                    break;
                }
                case LIST: {
                    stroke.setStrokeWidth(s * 0.09f);
                    for (int i = 0; i < 3; i++) {
                        float y = s * (0.22f + i * 0.28f);
                        cv.drawCircle(s * 0.13f, y, s * 0.065f, fill);
                        cv.drawLine(s * 0.32f, y, s * 0.92f, y, stroke);
                    }
                    break;
                }
                case SLIDERS: {
                    stroke.setStrokeWidth(s * 0.085f);
                    float[] kx = {0.66f, 0.34f, 0.58f};
                    for (int i = 0; i < 3; i++) {
                        float y = s * (0.2f + i * 0.3f);
                        cv.drawLine(s * 0.06f, y, s * (kx[i] - 0.13f), y, stroke);
                        cv.drawLine(s * (kx[i] + 0.13f), y, s * 0.94f, y, stroke);
                        cv.drawCircle(s * kx[i], y, s * 0.09f, stroke);
                    }
                    break;
                }
                case PEOPLE: {
                    cv.drawCircle(s * 0.36f, s * 0.33f, s * 0.15f, fill);
                    r.set(s * 0.06f, s * 0.54f, s * 0.66f, s * 1.1f);
                    cv.drawArc(r, 180, 180, true, fill);
                    cv.drawCircle(s * 0.71f, s * 0.37f, s * 0.12f, fill);
                    path.moveTo(s * 0.7f, s * 0.82f);
                    path.lineTo(s * 0.97f, s * 0.82f);
                    path.quadTo(s * 0.97f, s * 0.55f, s * 0.71f, s * 0.55f);
                    path.lineTo(s * 0.65f, s * 0.56f);
                    path.quadTo(s * 0.72f, s * 0.68f, s * 0.7f, s * 0.82f);
                    cv.drawPath(path, fill);
                    break;
                }
                case PHOTO: {
                    stroke.setStrokeWidth(s * 0.085f);
                    r.set(s * 0.06f, s * 0.14f, s * 0.94f, s * 0.86f);
                    cv.drawRoundRect(r, s * 0.13f, s * 0.13f, stroke);
                    cv.drawCircle(s * 0.32f, s * 0.38f, s * 0.08f, fill);
                    path.moveTo(s * 0.14f, s * 0.76f);
                    path.lineTo(s * 0.38f, s * 0.54f);
                    path.lineTo(s * 0.5f, s * 0.64f);
                    path.lineTo(s * 0.68f, s * 0.44f);
                    path.lineTo(s * 0.88f, s * 0.66f);
                    path.lineTo(s * 0.88f, s * 0.78f);
                    path.lineTo(s * 0.14f, s * 0.78f);
                    path.close();
                    cv.drawPath(path, fill);
                    break;
                }
                case BELL: {
                    path.moveTo(s * 0.12f, s * 0.74f);
                    path.quadTo(s * 0.24f, s * 0.64f, s * 0.24f, s * 0.44f);
                    path.cubicTo(s * 0.24f, s * 0.04f, s * 0.76f, s * 0.04f, s * 0.76f, s * 0.44f);
                    path.quadTo(s * 0.76f, s * 0.64f, s * 0.88f, s * 0.74f);
                    path.close();
                    cv.drawPath(path, fill);
                    r.set(s * 0.39f, s * 0.72f, s * 0.61f, s * 0.94f);
                    cv.drawArc(r, 0, 180, true, fill);
                    break;
                }
                case DOT: {
                    stroke.setStrokeWidth(s * 0.085f);
                    cv.drawCircle(s / 2, s / 2, s * 0.4f, stroke);
                    cv.drawCircle(s / 2, s / 2, s * 0.18f, fill);
                    break;
                }
                case CUT: {
                    stroke.setStrokeWidth(s * 0.085f);
                    cv.drawCircle(s * 0.25f, s * 0.78f, s * 0.13f, stroke);
                    cv.drawCircle(s * 0.75f, s * 0.78f, s * 0.13f, stroke);
                    cv.drawLine(s * 0.32f, s * 0.67f, s * 0.7f, s * 0.1f, stroke);
                    cv.drawLine(s * 0.68f, s * 0.67f, s * 0.3f, s * 0.1f, stroke);
                    break;
                }
                case USERS_CARD: {
                    stroke.setStrokeWidth(s * 0.085f);
                    r.set(s * 0.04f, s * 0.16f, s * 0.96f, s * 0.84f);
                    cv.drawRoundRect(r, s * 0.12f, s * 0.12f, stroke);
                    cv.drawCircle(s * 0.33f, s * 0.42f, s * 0.09f, fill);
                    r.set(s * 0.18f, s * 0.54f, s * 0.48f, s * 0.84f);
                    cv.drawArc(r, 180, 180, true, fill);
                    cv.drawLine(s * 0.62f, s * 0.42f, s * 0.8f, s * 0.42f, stroke);
                    cv.drawLine(s * 0.62f, s * 0.6f, s * 0.8f, s * 0.6f, stroke);
                    break;
                }
                case SEARCH: {
                    stroke.setStrokeWidth(s * 0.1f);
                    cv.drawCircle(s * 0.42f, s * 0.42f, s * 0.28f, stroke);
                    cv.drawLine(s * 0.64f, s * 0.64f, s * 0.88f, s * 0.88f, stroke);
                    break;
                }
                default:
                    break;
            }
            cv.restore();
        }

        private void drawSpark(Canvas cv, float cx, float cy, float rr) {
            Path p = new Path();
            p.moveTo(cx, cy - rr);
            p.quadTo(cx, cy, cx + rr, cy);
            p.quadTo(cx, cy, cx, cy + rr);
            p.quadTo(cx, cy, cx - rr, cy);
            p.quadTo(cx, cy, cx, cy - rr);
            p.close();
            cv.drawPath(p, fill);
        }
    }
}

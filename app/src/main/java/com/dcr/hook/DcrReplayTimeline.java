package com.dcr.hook;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import static com.dcr.hook.DcrUi.dp;

/**
 * Звонок — полоской-«волной» (где говорили), с выделенным кусочком, который сохранится.
 * Один в один с DCRReplayTimeline из iOS-версии: тащи кусочек, чтобы подвинуть, тяни за край,
 * чтобы сделать длиннее или короче. В длинном звонке сверху — часть вокруг кусочка, снизу тонкая
 * полоска всего звонка: тапни по ней, чтобы перепрыгнуть. Все времена — время звонка (0 — начало).
 */
final class DcrReplayTimeline extends View {

    interface OnChange {
        /** resized=true, если менялся край (а не позиция). done=true по отпусканию. */
        void changed(boolean resized, boolean done);
    }

    private static final int YELLOW = DcrUi.YELLOW;
    private static final float CLIP_MIN = 5f;   // секунд

    // всё в секундах времени звонка
    double oldest, now;
    double clipStart, clipEnd;
    boolean followNow = true;
    boolean resized;

    private double viewStart, viewSpan;
    private double grab;
    private int drag = DRAG_NONE;
    private long lastSnap = Long.MIN_VALUE;

    private static final int DRAG_NONE = 0, DRAG_MOVE = 1, DRAG_START = 2, DRAG_END = 3, DRAG_OVERVIEW = 4;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float[] bars = new float[512];
    private OnChange listener;

    private float waveH, overviewY, overviewH;

    DcrReplayTimeline(Context c) {
        super(c);
        waveH = dp(c, 58);
        overviewY = dp(c, 66);
        overviewH = dp(c, 14);
        setContentDescription("Момент отката");
    }

    void setOnChange(OnChange l) { listener = l; }

    @Override
    protected void onMeasure(int w, int h) {
        setMeasuredDimension(MeasureSpec.getSize(w), Math.round(tall ? overviewY + overviewH : waveH));
    }

    /** Место под обзорную полоску — только когда звонок не влезает в волну целиком. */
    private boolean tall;

    private void fitHeight() {
        if (drag != DRAG_NONE || tall == zoomed()) return;
        tall = zoomed();
        requestLayout();
    }

    boolean dragging() { return drag != DRAG_NONE; }

    private double held() { return Math.max(0, now - oldest); }

    private boolean zoomed() { return viewSpan < held() - 1; }

    private void updateView() {
        double held = held(), len = clipEnd - clipStart;
        if (drag == DRAG_NONE || viewSpan <= 0) {
            double span = Math.max(1, Math.min(held, Math.max(120, len * 6)));
            if (Math.abs(span - viewSpan) > 0.5 && !(followNow || span >= held - 1))
                viewStart = (clipStart + clipEnd - span) / 2;
            viewSpan = span;
        }
        if (followNow && drag == DRAG_NONE) viewStart = now - viewSpan;
        if (drag == DRAG_OVERVIEW || clipStart < viewStart || clipEnd > viewStart + viewSpan) {
            if (drag == DRAG_NONE || drag == DRAG_OVERVIEW)
                viewStart = (clipStart + clipEnd - viewSpan) / 2;
        }
        viewStart = Math.max(oldest, Math.min(now - viewSpan, viewStart));
    }

    /** Вызывать после изменения now/oldest/clip снаружи. */
    void refresh() {
        updateView();
        fitHeight();
        invalidate();
    }

    private float xFor(double t) {
        return (float) ((t - viewStart) / viewSpan) * getWidth();
    }

    private void drawBars(Canvas c, RectF box, double from, double span, float pitch, float bw) {
        if (span <= 0 || box.width() < 10) return;
        double[] steps = {1, 2, 3, 5, 10, 15, 20, 30, 60, 120, 300, 600};
        double want = span / (box.width() / pitch), step = steps[0];
        for (int i = 0; i < steps.length && step < want; i++) step = steps[i];
        if (step < want) step = want;
        double first = Math.floor(from / step) * step;
        int n = (int) Math.min(512, Math.ceil((from + span - first) / step));
        if (n < 1) return;
        DcrRecorderEngine.get().replayLevels(bars, n, first, step);
        float w = Math.max(bw, (float) (step / span) * box.width() * 0.6f);
        float gripL = xFor(clipStart), gripR = xFor(clipEnd);
        float clear = box.height() > dp(getContext(), 20) && gripR - gripL >= dp(getContext(), 24) ? dp(getContext(), 9) : 0;
        float midY = box.centerY();
        for (int i = 0; i < n; i++) {
            double t = first + step * i;
            float x = box.left + (float) ((t + step / 2 - from) / span) * box.width() - w / 2;
            boolean in = t + step / 2 >= clipStart && t + step / 2 <= clipEnd;
            if (clear > 0 && ((x + w > gripL && x < gripL + clear) || (x + w > gripR - clear && x < gripR))) continue;
            float h = Math.max(dp(getContext(), 2), bars[i] * (box.height() - dp(getContext(), 4)));
            p.setColor(in ? YELLOW : 0x33FFFFFF);
            r.set(x, midY - h / 2, x + w, midY + h / 2);
            float rad = Math.min(w, h) / 2;
            c.drawRoundRect(r, rad, rad, p);
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth();
        RectF wave = new RectF(0, 0, W, waveH);
        p.setStyle(Paint.Style.FILL);
        p.setColor(DcrUi.BG);
        c.drawRoundRect(wave, dp(getContext(), 12), dp(getContext(), 12), p);

        boolean empty = held() < 1;
        c.save();
        android.graphics.Path clip = new android.graphics.Path();
        clip.addRoundRect(wave, dp(getContext(), 12), dp(getContext(), 12), android.graphics.Path.Direction.CW);
        c.clipPath(clip);
        if (!empty) {
            float x0 = xFor(clipStart), x1 = xFor(clipEnd);
            p.setColor(alpha(YELLOW, 0.13f));
            c.drawRect(x0, 0, Math.max(x0 + dp(getContext(), 4), x1), waveH, p);
            RectF inner = new RectF(wave);
            inner.inset(0, dp(getContext(), 6));
            drawBars(c, inner, viewStart, viewSpan, dp(getContext(), 2.5f), dp(getContext(), 2.5f));
        }
        c.restore();
        if (empty) return;

        float x0 = xFor(clipStart), x1 = xFor(clipEnd);
        RectF sel = new RectF(x0, 0, Math.max(x0 + dp(getContext(), 4), x1), waveH);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(getContext(), 1.5f));
        p.setColor(alpha(YELLOW, 0.75f));
        RectF selFrame = new RectF(sel);
        selFrame.inset(dp(getContext(), 0.75f), dp(getContext(), 0.75f));
        c.drawRoundRect(selFrame, dp(getContext(), 11), dp(getContext(), 11), p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(YELLOW);
        if (sel.width() >= dp(getContext(), 24)) {
            for (int i = 0; i < 2; i++) {
                float gx = i == 1 ? sel.right - dp(getContext(), 6.5f) : sel.left + dp(getContext(), 3.5f);
                r.set(gx, waveH / 2 - dp(getContext(), 8), gx + dp(getContext(), 3), waveH / 2 + dp(getContext(), 8));
                c.drawRoundRect(r, dp(getContext(), 1.5f), dp(getContext(), 1.5f), p);
            }
        }

        if (!zoomed()) return;
        RectF ov = new RectF(0, overviewY, W, overviewY + overviewH);
        p.setColor(0x0AFFFFFF);
        c.drawRoundRect(ov, overviewH / 2, overviewH / 2, p);
        RectF ovInner = new RectF(ov);
        ovInner.inset(dp(getContext(), 7), dp(getContext(), 1));
        drawBars(c, ovInner, oldest, held(), dp(getContext(), 3), dp(getContext(), 1.5f));
        float ow = W - dp(getContext(), 14);
        float vx = dp(getContext(), 7) + (float) ((viewStart - oldest) / held()) * ow;
        float vw = Math.max(dp(getContext(), 8), (float) (viewSpan / held()) * ow);
        RectF lens = new RectF(Math.min(vx, W - dp(getContext(), 7) - vw), overviewY + 0.5f,
                Math.min(vx, W - dp(getContext(), 7) - vw) + vw, overviewY + overviewH - 0.5f);
        p.setColor(0x1FFFFFFF);
        c.drawRoundRect(lens, dp(getContext(), 5), dp(getContext(), 5), p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp(getContext(), 1));
        p.setColor(0x66FFFFFF);
        c.drawRoundRect(lens, dp(getContext(), 5), dp(getContext(), 5), p);
        p.setStyle(Paint.Style.FILL);
    }

    private static int alpha(int color, float a) {
        return (Math.round(a * 255) << 24) | (color & 0x00FFFFFF);
    }

    // ---------------- касания ----------------

    private void placeEnd(double end, double len) {
        double snap = viewSpan <= 600 ? 1 : viewSpan <= 3600 ? 5 : 15;
        end = Math.round(end / snap) * snap;
        double near = Math.max(1.5, viewSpan * 7 / Math.max(1, getWidth()));
        followNow = end >= now - near;
        if (followNow) end = now;
        end = Math.max(oldest + len, Math.min(now, end));
        clipEnd = end;
        clipStart = Math.max(oldest, end - len);
    }

    private void dragTo(float px) {
        float W = Math.max(1, getWidth());
        double len = clipEnd - clipStart;
        double snap = viewSpan <= 600 ? 1 : viewSpan <= 3600 ? 5 : 15;
        if (drag == DRAG_OVERVIEW) {
            double t = oldest + (px - dp(getContext(), 7)) / Math.max(1, W - dp(getContext(), 14)) * held();
            placeEnd(t + len / 2, len);
        } else {
            double t = viewStart + px / W * viewSpan + grab;
            t = Math.max(viewStart, Math.min(viewStart + viewSpan, t));
            double min = Math.min(CLIP_MIN, held());
            if (drag == DRAG_MOVE) {
                t = Math.max(t, viewStart + len);
                placeEnd(t, len);
            } else if (drag == DRAG_START) {
                clipStart = Math.max(oldest, Math.min(clipEnd - min, Math.round(t / snap) * snap));
            } else if (drag == DRAG_END) {
                double keep = clipStart;
                placeEnd(Math.max(t, keep + min), 0);
                clipStart = Math.min(keep, clipEnd - min);
            }
        }
        resized = drag == DRAG_START || drag == DRAG_END;
        long tick = Math.round((drag == DRAG_START ? clipStart : clipEnd) / snap);
        if (tick != lastSnap) {
            lastSnap = tick;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        refresh();
        if (listener != null) listener.changed(resized, false);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float px = e.getX(), py = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (held() < CLIP_MIN) return false;
                getParent().requestDisallowInterceptTouchEvent(true);
                lastSnap = Long.MIN_VALUE;
                if (zoomed() && py > waveH + dp(getContext(), 2)) {
                    drag = DRAG_OVERVIEW;
                    dragTo(px);
                    return true;
                }
                float x0 = xFor(clipStart), x1 = xFor(clipEnd);
                float inner = Math.min(dp(getContext(), 18), (x1 - x0) * 0.3f);
                double t = viewStart + px / Math.max(1, getWidth()) * viewSpan;
                lastSnap = Math.round(clipEnd);
                if (px >= x0 - dp(getContext(), 18) && px <= x0 + inner) {
                    drag = DRAG_START;
                    grab = clipStart - t;
                } else if (px <= x1 + dp(getContext(), 18) && px >= x1 - inner) {
                    drag = DRAG_END;
                    grab = clipEnd - t;
                } else {
                    drag = DRAG_MOVE;
                    boolean inside = px > x0 && px < x1;
                    grab = inside ? clipEnd - t : (clipEnd - clipStart) / 2;
                    if (!inside) dragTo(px);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                if (drag != DRAG_NONE) dragTo(px);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                drag = DRAG_NONE;
                refresh();
                if (listener != null) listener.changed(resized, true);
                return true;
            default:
                return false;
        }
    }
}

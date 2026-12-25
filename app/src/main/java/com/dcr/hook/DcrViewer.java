package com.dcr.hook;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.Locale;

import static com.dcr.hook.DcrTabs.alpha;
import static com.dcr.hook.DcrUi.*;

/** Просмотр записи и обрезка прямо в меню (порт DCRMediaViewer.m): жёлтые края, тап — перейти, «Сохранить кусок». */
final class DcrViewer {
    private DcrViewer() {}

    static String time(double s) {
        long t = (long) Math.floor(Math.max(0, s) + 0.05);
        return t >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60)
                : String.format(Locale.US, "%d:%02d", t / 60, t % 60);
    }

    /* ================================ полоса ================================ */

    static final class TrimBar extends View {
        interface Listener { void moved(boolean seek, boolean done); }

        static final int NONE = 0, START = 1, END = 2, SEEK = 3;
        double duration, start, end, playhead, seekTo;
        boolean audioOnly;
        final Bitmap[] thumbs = new Bitmap[10];
        Listener listener;
        private int edge;
        private float downX;
        private boolean moving, atMin;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF r = new RectF();
        private final Path clip = new Path();

        TrimBar(Context c) { super(c); }

        private float hw() { return dp(getContext(), 16); }
        private float w() { return Math.max(1, getWidth() - 2 * hw()); }
        private float x(double t) { return hw() + (duration > 0 ? (float) (t / duration) : 0) * w(); }
        private double t(float x) { return Math.max(0, Math.min(1, (x - hw()) / w())) * duration; }

        @Override
        protected void onDraw(Canvas c) {
            float top = dp(getContext(), 4), bot = getHeight() - top, h = bot - top, rad = dp(getContext(), 8);
            c.save();
            clip.reset();
            r.set(hw(), top, getWidth() - hw(), bot);
            clip.addRoundRect(r, rad, rad, Path.Direction.CW);
            c.clipPath(clip);
            c.drawColor(SURFACE);
            p.setStyle(Paint.Style.FILL);
            if (audioOnly) {
                p.setColor(0x38FFFFFF);
                float bar = dp(getContext(), 3), gap = dp(getContext(), 2);
                int i = 0;
                for (float x = hw(); x < getWidth() - hw(); x += bar + gap, i++) {
                    float bh = (float) (0.25 + 0.55 * Math.abs(Math.sin(i * 0.37) * Math.cos(i * 0.11 + 1.3))) * h * 0.8f;
                    c.drawRect(x, top + (h - bh) / 2, x + bar, top + (h + bh) / 2, p);
                }
            } else {
                float cw = w() / thumbs.length;
                for (int i = 0; i < thumbs.length; i++) {
                    Bitmap b = thumbs[i];
                    if (b == null) continue;
                    float l = hw() + i * cw, s = Math.max(cw / b.getWidth(), h / b.getHeight()), bw = b.getWidth() * s, bh = b.getHeight() * s;
                    c.save();
                    c.clipRect(l, top, l + cw + 1, bot);
                    r.set(l + (cw - bw) / 2, top + (h - bh) / 2, l + (cw + bw) / 2, top + (h + bh) / 2);
                    p.setColor(Color.WHITE);
                    c.drawBitmap(b, null, r, p);
                    c.restore();
                }
            }
            float xs = x(start), xe = x(end);
            p.setColor(0x9E000000);
            c.drawRect(hw(), top, xs, bot, p);
            c.drawRect(xe, top, getWidth() - hw(), bot, p);
            c.restore();
            p.setColor(YELLOW);
            float line = dp(getContext(), 3), hh = hw();
            c.drawRect(xs, top - line, xe, top, p);
            c.drawRect(xs, bot, xe, bot + line, p);
            r.set(xs - hh, top - line, xs + rad / 2, bot + line);
            c.save();
            c.clipRect(xs - hh, 0, xs, getHeight());
            c.drawRoundRect(r, rad, rad, p);
            c.restore();
            r.set(xe - rad / 2, top - line, xe + hh, bot + line);
            c.save();
            c.clipRect(xe, 0, xe + hh, getHeight());
            c.drawRoundRect(r, rad, rad, p);
            c.restore();
            p.setColor(0xFF1A1408);
            float g = dp(getContext(), 1.5f), gh = dp(getContext(), 9), cy = getHeight() / 2f;
            c.drawRoundRect(xs - hh / 2 - g, cy - gh, xs - hh / 2 + g, cy + gh, g, g, p);
            c.drawRoundRect(xe + hh / 2 - g, cy - gh, xe + hh / 2 + g, cy + gh, g, g, p);
            float px = x(Math.max(start, Math.min(end, playhead)));
            p.setColor(Color.WHITE);
            c.drawRoundRect(px - g, top - line, px + g, bot + line, g, g, p);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (duration <= 0) return false;
            float x = e.getX(), hh = hw();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    getParent().requestDisallowInterceptTouchEvent(true);
                    float ds = Math.abs(x - (x(start) - hh / 2)), de = Math.abs(x - (x(end) + hh / 2));
                    edge = Math.min(ds, de) > dp(getContext(), 34) ? SEEK : ds <= de ? START : END;
                    downX = x;
                    moving = atMin = false;
                    return true;
                }
                case MotionEvent.ACTION_MOVE:
                    if (!moving && Math.abs(x - downX) < ViewConfiguration.get(getContext()).getScaledTouchSlop()) return true;
                    moving = true;
                    apply(edge, x);
                    if (listener != null) listener.moved(edge == SEEK, false);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (!moving) {
                        edge = SEEK;
                        apply(SEEK, x);
                    }
                    if (listener != null) listener.moved(edge == SEEK, true);
                    edge = NONE;
                    return true;
                default:
                    return false;
            }
        }

        private void apply(int edge, float x) {
            double min = Math.min(1, duration);
            boolean clamp = false;
            if (edge == START) {
                double v = t(x + hw() / 2), lim = end - min;
                clamp = v >= lim;
                start = Math.max(0, Math.min(v, lim));
                seekTo = start;
            } else if (edge == END) {
                double v = t(x - hw() / 2), lim = start + min;
                clamp = v <= lim;
                end = Math.min(duration, Math.max(v, lim));
                seekTo = Math.max(start, end - 0.4);
            } else {
                seekTo = Math.max(start, Math.min(end, t(x)));
            }
            if (clamp && !atMin) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            atMin = clamp;
            playhead = seekTo;
            invalidate();
        }
    }

    /* ================================ экран ================================ */

    static void open(Activity a, DcrRecordingStore.Item item, Runnable changed) {
        if (a == null || a.isFinishing()) return;
        Context app = a.getApplicationContext();
        new Thread(() -> {
            File f = null;
            String err = null;
            try {
                f = DcrRecordingStore.local(app, item);
            } catch (Throwable t) {
                DcrLog.e("viewer", t);
                err = t.getMessage() != null ? t.getMessage() : "Файл не читается";
            }
            File file = f;
            String fe = err;
            DcrSheet.main.post(() -> {
                Activity t = DcrSheet.top(a);
                if (fe != null) DcrSheet.message(t, "Не удалось открыть файл", fe);
                else new Player(t, file, item, changed).show();
            });
        }, "dcr-open").start();
    }

    /** Вложение из лога удалённых: без обрезки и «Отправить». */
    static void openFile(Activity a, File f, String title) { new Player(a, f, null, null, title).show(); }

    static final class Player {
        final DcrSheet.Frame f;
        final TrimBar bar;
        private final Activity a;
        private final File file;
        private final DcrRecordingStore.Item item;
        private final Runnable changed;
        private final boolean video;
        private final MediaPlayer mp = new MediaPlayer();
        private final IconView playIcon;
        private final FrameLayout play;
        private final TextView time, range;
        private final LinearLayout save;
        private boolean ready, busy, released;

        Player(Activity a, File file, DcrRecordingStore.Item item, Runnable changed) { this(a, file, item, changed, null); }

        Player(Activity a, File file, DcrRecordingStore.Item item, Runnable changed, String title) {
            this.a = a;
            this.file = file;
            this.item = item;
            this.changed = changed;
            String n = item != null ? item.name : title;
            int dot = n.lastIndexOf('.');
            f = new DcrSheet.Frame(a, null, dot > 0 && item != null ? n.substring(0, dot) : n, null);
            String e = DcrMediaKeep.ext(file.getName());
            video = e.equals("mp4") || e.equals("mov") || e.equals("webm");

            FrameLayout stage = new FrameLayout(a) {
                @Override
                protected void onMeasure(int w, int h) {
                    int width = MeasureSpec.getSize(w);
                    super.onMeasure(w, MeasureSpec.makeMeasureSpec((int) (width * (video ? 9f / 16f : 0.42f)), MeasureSpec.EXACTLY));
                }
            };
            stage.setBackground(round(Color.BLACK, dp(a, 16)));
            stage.setClipToOutline(true);
            if (video) {
                TextureView tv = new TextureView(a);
                stage.addView(tv, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
                tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                    @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) {
                        if (!released) mp.setSurface(new Surface(s));
                    }
                    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { }
                    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
                    @Override public void onSurfaceTextureUpdated(SurfaceTexture s) { }
                });
                mp.setOnVideoSizeChangedListener((m, w, h) -> {
                    if (w <= 0 || h <= 0 || stage.getWidth() == 0) return;
                    float k = Math.min(stage.getWidth() / (float) w, stage.getHeight() / (float) h);
                    tv.setLayoutParams(new FrameLayout.LayoutParams(Math.round(w * k), Math.round(h * k), Gravity.CENTER));
                });
            } else {
                stage.addView(new IconView(a, IconView.WAVE, 0x59FFFFFF), new FrameLayout.LayoutParams(dp(a, 110), dp(a, 110), Gravity.CENTER));
            }
            play = new FrameLayout(a);
            play.setBackground(round(0x73000000, dp(a, 30)));
            playIcon = new IconView(a, IconView.PLAY, Color.WHITE);
            play.addView(playIcon, new FrameLayout.LayoutParams(dp(a, 22), dp(a, 22), Gravity.CENTER));
            stage.addView(play, new FrameLayout.LayoutParams(dp(a, 60), dp(a, 60), Gravity.CENTER));
            onTap(play, v -> toggle());
            stage.setOnClickListener(v -> toggle());
            f.body.addView(stage, new LinearLayout.LayoutParams(-1, -2));

            time = DcrUi.mono(text(a, "0:00", 13, TEXT3, true));
            time.setGravity(Gravity.END);
            f.body.addView(time, lpMargins(-1, -2, 0, dp(a, 10), dp(a, 2), 0));
            bar = new TrimBar(a);
            bar.audioOnly = !video;
            f.body.addView(bar, lpMargins(-1, dp(a, 60), 0, dp(a, 8), 0, 0));
            range = text(a, "Открываю…", 15, TEXT, true);
            range.setGravity(Gravity.CENTER);
            f.body.addView(range, lpMargins(-1, -2, 0, dp(a, 12), 0, 0));

            save = bigButton(a, IconView.CUT, "Сохранить кусок", SEL, Color.WHITE);
            if (item != null) {
                TextView hint = text(a, "Тяни жёлтые края — выбери кусок. Тап по полосе — перейти. Сохраняется без пережатия, оригинал остаётся.", 12, TEXT3, false);
                hint.setGravity(Gravity.CENTER);
                f.body.addView(hint, lpMargins(-1, -2, dp(a, 8), dp(a, 6), dp(a, 8), dp(a, 18)));
                f.body.addView(save, DcrTabs.gap(a, 10));
                onTap(save, v -> saveCut());
                LinearLayout share = bigButton(a, IconView.SHARE, "Отправить", SURFACE, TEXT);
                onTap(share, v -> {
                    pause();
                    DcrSheet.startSafely(a, DcrRecordingStore.shareIntent(item));
                });
                f.body.addView(share);
            }

            bar.listener = (seek, done) -> {
                if (!ready) return;
                seek(bar.seekTo);
                labels();
            };
            mp.setOnCompletionListener(m -> icon());
            mp.setOnPreparedListener(m -> {
                ready = true;
                bar.duration = Math.max(0.05, m.getDuration() / 1000.0);
                bar.end = bar.duration;
                bar.invalidate();
                seek(0);
                labels();
                if (video) thumbs();
            });
            mp.setOnErrorListener((m, x, y) -> {
                ready = false;
                range.setText("Не удалось открыть файл");
                return true;
            });
            f.dialog.setOnDismissListener(d -> {
                released = true;
                mp.release();
            });
        }

        void show() {
            f.show();
            try {
                mp.setDataSource(file.getAbsolutePath());
                mp.prepareAsync();
            } catch (Throwable t) {
                DcrLog.e("viewer", t);
                range.setText("Не удалось открыть файл");
            }
            DcrSheet.main.post(new Runnable() {
                @Override
                public void run() {
                    if (released) return;
                    if (ready && mp.isPlaying()) {
                        bar.playhead = mp.getCurrentPosition() / 1000.0;
                        if (bar.playhead >= bar.end - 0.03) pause();
                        bar.invalidate();
                        labels();
                    }
                    DcrSheet.main.postDelayed(this, 50);
                }
            });
        }

        private void seek(double s) {
            if (released) return;
            if (android.os.Build.VERSION.SDK_INT >= 26) mp.seekTo((long) (s * 1000), MediaPlayer.SEEK_CLOSEST);
            else mp.seekTo((int) (s * 1000));
        }

        private void toggle() {
            if (!ready || released) return;
            if (mp.isPlaying()) {
                pause();
                return;
            }
            if (bar.playhead >= bar.end - 0.1 || bar.playhead < bar.start) {
                bar.playhead = bar.start;
                seek(bar.start);
            }
            mp.start();
            icon();
        }

        private void pause() {
            if (!released && ready && mp.isPlaying()) mp.pause();
            icon();
        }

        private void icon() {
            if (released) return;
            boolean on = ready && mp.isPlaying();
            play.animate().alpha(on ? 0f : 1f).setDuration(180).start();
        }

        private void labels() {
            time.setText(time(bar.playhead) + " / " + time(bar.duration));
            boolean whole = bar.start < 0.05 && bar.end > bar.duration - 0.05;
            range.setText(item == null ? "" : whole ? "Вся запись · " + time(bar.duration)
                    : time(bar.start) + " – " + time(bar.end) + " · " + time(bar.end - bar.start));
            if (!busy) save.setAlpha(whole ? 0.5f : 1f);
        }

        private void thumbs() {
            new Thread(() -> {
                MediaMetadataRetriever r = new MediaMetadataRetriever();
                try {
                    r.setDataSource(file.getAbsolutePath());
                    for (int i = 0; i < bar.thumbs.length && !released; i++) {
                        Bitmap b = r.getFrameAtTime((long) (bar.duration * (i + 0.5) / bar.thumbs.length * 1e6), MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                        if (b == null) continue;
                        float k = 160f / Math.max(b.getWidth(), b.getHeight());
                        bar.thumbs[i] = k < 1 ? Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)), Math.max(1, Math.round(b.getHeight() * k)), true) : b;
                        bar.postInvalidate();
                    }
                } catch (Throwable t) {
                    DcrLog.e("thumbs", t);
                } finally {
                    try { r.release(); } catch (Throwable ignored) { }
                }
            }, "dcr-thumbs").start();
        }

        private void saveCut() {
            if (!ready || busy) return;
            if (bar.start < 0.05 && bar.end > bar.duration - 0.05) {
                DcrSheet.toast(a, "Сначала сдвинь жёлтые края");
                return;
            }
            busy = true;
            pause();
            setBigButton(save, "Сохраняю…", SEL, Color.WHITE);
            Context app = a.getApplicationContext();
            long from = Math.round(bar.start * 1000), to = Math.round(bar.end * 1000);
            int dot = item.name.lastIndexOf('.');
            String base = dot > 0 ? item.name.substring(0, dot) : item.name, ext = dot > 0 ? item.name.substring(dot) : ".mp4";
            String kind = DcrRecordingStore.kind(item);
            new Thread(() -> {
                File out = new File(DcrRecordingStore.privateDir(app), base + " " + time(from / 1000.0).replace(':', '.') + "-" + time(to / 1000.0).replace(':', '.') + ext);
                DcrRecordingStore.Item done = null;
                String err = null;
                try {
                    if (ext.equalsIgnoreCase(".wav")) trimWav(file, from, to, out);
                    else DcrRecorderEngine.trim(file, from, to, out);
                    done = DcrRecordingStore.export(app, out);
                    DcrRecordingStore.keepKind(done.name, kind);
                } catch (Throwable t) {
                    DcrLog.e("trim", t);
                    err = t.getMessage() != null ? t.getMessage() : "Не вышло обрезать";
                    //noinspection ResultOfMethodCallIgnored
                    out.delete();
                }
                DcrRecordingStore.Item it = done;
                String fe = err;
                DcrSheet.main.post(() -> {
                    busy = false;
                    if (released) {
                        if (changed != null) changed.run();
                        return;
                    }
                    setBigButton(save, "Сохранить кусок", SEL, Color.WHITE);
                    if (fe != null) DcrSheet.message(DcrSheet.top(a), "Не удалось обрезать", fe);
                    else DcrBanner.show(IconView.CHECK, GREEN, "Кусок сохранён", it.name);
                    if (changed != null) changed.run();
                });
            }, "dcr-trim").start();
        }
    }

    /** Кусок WAV: заголовок fmt тот же, данные — с точностью до сэмпла. */
    static void trimWav(File src, long fromMs, long toMs, File out) throws Exception {
        try (RandomAccessFile in = new RandomAccessFile(src, "r")) {
            byte[] h = new byte[12];
            in.readFully(h);
            if (h[0] != 'R' || h[8] != 'W') throw new java.io.IOException("Это не WAV");
            byte[] fmt = null;
            long data = -1, len = 0;
            while (in.getFilePointer() + 8 <= in.length()) {
                byte[] c = new byte[8];
                in.readFully(c);
                long n = le(c, 4, 4);
                if (c[0] == 'd' && c[1] == 'a') {
                    data = in.getFilePointer();
                    len = Math.min(n, in.length() - data);
                    break;
                }
                if (c[0] == 'f' && c[1] == 'm') {
                    if (n < 16 || n > 256) throw new java.io.IOException("Повреждённый WAV");
                    fmt = new byte[(int) n];
                    in.readFully(fmt);
                    if ((n & 1) == 1) in.skipBytes(1);
                } else {
                    in.seek(in.getFilePointer() + n + (n & 1));
                }
            }
            if (fmt == null || data < 0) throw new java.io.IOException("Повреждённый WAV");
            long rate = le(fmt, 4, 4), block = Math.max(1, le(fmt, 12, 2));
            long a = Math.min(len, fromMs * rate / 1000 * block), b = Math.min(len, toMs * rate / 1000 * block), n = b - a;
            if (n <= 0) throw new java.io.IOException("Пустой кусок");
            try (java.io.OutputStream o = new java.io.BufferedOutputStream(new java.io.FileOutputStream(out), 1 << 16)) {
                o.write(new byte[]{'R', 'I', 'F', 'F'});
                put(o, 4 + 8 + fmt.length + (fmt.length & 1) + 8 + n);
                o.write(new byte[]{'W', 'A', 'V', 'E', 'f', 'm', 't', ' '});
                put(o, fmt.length);
                o.write(fmt);
                if ((fmt.length & 1) == 1) o.write(0);
                o.write(new byte[]{'d', 'a', 't', 'a'});
                put(o, n);
                in.seek(data + a);
                byte[] buf = new byte[1 << 16];
                while (n > 0) {
                    int k = in.read(buf, 0, (int) Math.min(buf.length, n));
                    if (k <= 0) throw new java.io.EOFException();
                    o.write(buf, 0, k);
                    n -= k;
                }
            }
        }
    }

    private static long le(byte[] b, int at, int n) {
        long v = 0;
        for (int i = n - 1; i >= 0; i--) v = v << 8 | b[at + i] & 0xFF;
        return v;
    }

    private static void put(java.io.OutputStream o, long v) throws java.io.IOException {
        for (int i = 0; i < 4; i++) o.write((int) (v >> 8 * i));
    }

    /* ================================ картинки ================================ */

    static Bitmap decode(File f, int maxPx) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > maxPx * 2) o.inSampleSize *= 2;
        return BitmapFactory.decodeFile(f.getPath(), o);
    }

    /** Миниатюра сохранённого вложения; тап — открыть. */
    static View attachment(Activity a, String path) {
        File file = new File(path);
        if (DcrMediaKeep.isImage(path)) {
            ImageView iv = new ImageView(a);
            iv.setAdjustViewBounds(true);
            iv.setMaxHeight(dp(a, 180));
            iv.setBackground(round(0x14FFFFFF, dp(a, 12)));
            iv.setClipToOutline(true);
            iv.setMinimumHeight(dp(a, 40));
            new Thread(() -> {
                Bitmap b = decode(file, 700);
                if (b != null) iv.post(() -> iv.setImageBitmap(b));
            }, "dcr-thumb").start();
            onTap(iv, v -> {
                DcrSheet.Frame f = new DcrSheet.Frame(a, null, "Фото", "сохранено на этом телефоне");
                ImageView big = new ImageView(a);
                big.setAdjustViewBounds(true);
                big.setBackground(round(Color.BLACK, dp(a, 16)));
                big.setClipToOutline(true);
                f.body.addView(big, new LinearLayout.LayoutParams(-1, -2));
                new Thread(() -> {
                    Bitmap b = decode(file, 1600);
                    big.post(() -> big.setImageBitmap(b));
                }, "dcr-photo").start();
                f.show();
            });
            return iv;
        }
        LinearLayout row = hbox(a);
        row.setBackground(round(alpha(PURPLE, 0.14f), dp(a, 12)));
        row.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
        boolean play = DcrMediaKeep.isPlayable(path);
        row.addView(new IconView(a, play ? IconView.PLAY : IconView.TRAY, PURPLE), lp(dp(a, 14), dp(a, 14)));
        TextView t = text(a, play ? (DcrMediaKeep.ext(path).equals("ogg") ? "Голосовое" : "Открыть запись") : "Файл ." + DcrMediaKeep.ext(path) + " сохранён", 13, TEXT, true);
        t.setPadding(dp(a, 8), 0, 0, 0);
        row.addView(t);
        if (play) onTap(row, v -> openFile(a, file, t.getText().toString()));
        return row;
    }
}

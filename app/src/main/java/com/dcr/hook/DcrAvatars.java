package com.dcr.hook;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Аватарки участников с CDN Discord: память, повтор неудачных через 30 секунд, средний цвет для плитки записи. */
final class DcrAvatars {
    private DcrAvatars() {}

    private static final int[] PALETTE = {0xFF5865F2, 0xFF757E8A, 0xFF3BA55C, 0xFFFAA61A, 0xFFED4245, 0xFFEB459E};
    private static final long RETRY_MS = 30_000;

    static final class Pic {
        final Bitmap bmp;
        final int tint;

        Pic(Bitmap b) {
            bmp = b;
            tint = average(b);
        }
    }

    private static final LruCache<String, Pic> cache = new LruCache<>(120);
    private static final Map<String, Long> failed = new ConcurrentHashMap<>();
    private static final Set<String> loading = new HashSet<>();
    private static final ExecutorService io = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "dcr-avatars");
        t.setDaemon(true);
        return t;
    });

    static int fallbackColor(String uid) {
        try {
            return PALETTE[(int) ((Long.parseUnsignedLong(uid) >>> 22) % 6)];
        } catch (Throwable t) {
            return PALETTE[0];
        }
    }

    static String url(String uid, String hash, String gid, String guildHash) {
        if (gid != null && guildHash != null) {
            return "https://cdn.discordapp.com/guilds/" + gid + "/users/" + uid + "/avatars/" + guildHash + ".png?size=128";
        }
        if (hash != null) return "https://cdn.discordapp.com/avatars/" + uid + "/" + hash + ".png?size=128";
        int i = 0;
        try {
            i = (int) ((Long.parseUnsignedLong(uid) >>> 22) % 6);
        } catch (Throwable ignored) {
            // нулевая стандартная картинка
        }
        return "https://cdn.discordapp.com/embed/avatars/" + i + ".png";
    }

    /** Картинка из памяти или null; null — загрузка уже поставлена в очередь. */
    static Pic get(String url) {
        if (url == null) return null;
        Pic p = cache.get(url);
        if (p != null) return p;
        Long f = failed.get(url);
        if (f != null && SystemClock.elapsedRealtime() - f < RETRY_MS) return null;
        synchronized (loading) {
            if (!loading.add(url)) return null;
        }
        io.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(12000);
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    byte[] b = new byte[8192];
                    for (int n; (n = in.read(b)) > 0 && o.size() < 1 << 20; ) o.write(b, 0, n);
                    Bitmap bmp = BitmapFactory.decodeByteArray(o.toByteArray(), 0, o.size());
                    if (bmp == null) throw new IllegalStateException("не картинка");
                    cache.put(url, new Pic(bmp));
                    failed.remove(url);
                } finally {
                    c.disconnect();
                }
            } catch (Throwable t) {
                failed.put(url, SystemClock.elapsedRealtime());
            } finally {
                synchronized (loading) {
                    loading.remove(url);
                }
            }
        });
        return null;
    }

    /** Средний цвет, приглушённый до спокойного фона (как плитки Discord на ПК). */
    private static int average(Bitmap b) {
        Bitmap s = Bitmap.createScaledBitmap(b, 8, 8, true);
        int[] px = new int[64];
        s.getPixels(px, 0, 8, 0, 0, 8, 8);
        long r = 0, g = 0, bl = 0;
        int n = 0;
        for (int p : px) {
            if (Color.alpha(p) < 40) continue;
            r += Color.red(p);
            g += Color.green(p);
            bl += Color.blue(p);
            n++;
        }
        if (n == 0) return 0xFF2B2D31;
        float[] hsv = new float[3];
        Color.RGBToHSV((int) (r / n), (int) (g / n), (int) (bl / n), hsv);
        hsv[1] = Math.min(hsv[1], 0.55f);
        hsv[2] = Math.max(0.16f, Math.min(hsv[2] * 0.5f, 0.38f));
        return Color.HSVToColor(hsv);
    }

    private static final ThreadLocal<Paint> paints = new ThreadLocal<Paint>() {
        @Override
        protected Paint initialValue() {
            return new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        }
    };

    /** Круглая аватарка (или цветной круг с первой буквой) в центре cx, cy. */
    static void draw(Canvas c, String url, String uid, String name, float cx, float cy, float d) {
        Paint p = paints.get();
        p.reset();
        p.setAntiAlias(true);
        p.setFilterBitmap(true);
        Pic pic = get(url);
        if (pic != null) {
            BitmapShader sh = new BitmapShader(pic.bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            float k = d / Math.min(pic.bmp.getWidth(), pic.bmp.getHeight());
            m.setScale(k, k);
            m.postTranslate(cx - pic.bmp.getWidth() * k / 2, cy - pic.bmp.getHeight() * k / 2);
            sh.setLocalMatrix(m);
            p.setShader(sh);
            c.drawCircle(cx, cy, d / 2, p);
            p.setShader(null);
            return;
        }
        p.setColor(fallbackColor(uid));
        c.drawCircle(cx, cy, d / 2, p);
        String ini = name == null || name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase();
        p.setColor(Color.WHITE);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(DcrUi.semibold());
        p.setTextSize(d * 0.42f);
        c.drawText(ini, cx, cy - (p.ascent() + p.descent()) / 2, p);
        p.setTextAlign(Paint.Align.LEFT);
    }

    /** Аватарка в меню: круг + зелёное кольцо, которое мягко загорается, когда человек говорит. */
    static final class AvatarView extends View {
        private final String url, uid, name;
        private final int size;
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float glow;
        private boolean talking, waiting;

        AvatarView(Context c, String url, String uid, String name, int sizeDp) {
            super(c);
            this.url = url;
            this.uid = uid;
            this.name = name;
            size = DcrUi.dp(c, sizeDp);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(DcrUi.dp(c, 2.5f));
        }

        void setTalking(boolean on) {
            if (waiting && cache.get(url) != null) invalidate();
            if (on == talking) return;
            talking = on;
            invalidate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            int s = size + DcrUi.dp(getContext(), 6);
            setMeasuredDimension(s, s);
        }

        @Override
        protected void onDraw(Canvas c) {
            float to = talking ? 1f : 0f;
            if (glow != to) {
                glow += Math.signum(to - glow) * Math.min(Math.abs(to - glow), 0.12f);     // ~0.15 с
                postInvalidateOnAnimation();
            }
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            waiting = cache.get(url) == null;
            DcrAvatars.draw(c, url, uid, name, cx, cy, size);
            if (glow > 0) {
                ring.setColor(DcrTabs.alpha(DcrUi.GREEN, glow));
                c.drawCircle(cx, cy, getWidth() / 2f - ring.getStrokeWidth() / 2, ring);
            }
        }
    }
}

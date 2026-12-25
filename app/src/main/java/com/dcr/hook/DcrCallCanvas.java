package com.dcr.hook;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.dcr.hook.DcrUi.IconView.*;

/**
 * Кадр записи «как на ПК» — порт DCRCallCanvas.m: шапка с каналом и часами, большие демки,
 * плитки участников с аватарками, зелёная рамка у говорящего. Экран телефона в запись не попадает.
 * Вызывается только из потока записи.
 */
final class DcrCallCanvas {
    private static final int TILE = 0xFF2B2D31, TALK = 0xFF23A55A, LIVE_RED = 0xFFED4245, MUTED = 0xFFB5BAC1;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint t = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final RectF r = new RectF();
    private final Path clip = new Path();
    private final Map<Long, DcrUi.Glyph> glyphs = new HashMap<>();
    private final SimpleDateFormat clock = new SimpleDateFormat("dd.MM.yyyy  HH:mm:ss", Locale.US);
    private final Typeface heavy = DcrUi.heavy(), bold = Typeface.create("sans-serif", Typeface.BOLD), semi = DcrUi.semibold(),
            medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final List<String> slots = new ArrayList<>();
    private final Map<String, Long> spokeAt = new HashMap<>();
    private Canvas c;
    private float S;

    /** Сколько демок и камер попало в последний кадр. */
    volatile int videosDrawn;

    /* ================================ мелочи ================================ */

    private void icon(int id, int color, float x, float y, float size) {
        long key = (long) id << 32 | color & 0xFFFFFFFFL;
        DcrUi.Glyph g = glyphs.get(key);
        if (g == null) glyphs.put(key, g = new DcrUi.Glyph(id, color));
        c.save();
        c.translate(x, y);
        g.draw(c, size, size);
        c.restore();
    }

    private void font(Typeface f, float size, int color) {
        t.setTypeface(f);
        t.setTextSize(size);
        t.setColor(color);
    }

    private float lineH() { return t.descent() - t.ascent(); }

    /** Текст, вертикальный центр которого в cy. */
    private void textMid(String s, float x, float cy) { c.drawText(s, x, cy - (t.ascent() + t.descent()) / 2, t); }

    private String fit(String s, float max) {
        if (s == null) return "";
        if (t.measureText(s) <= max) return s;
        int n = t.breakText(s, true, Math.max(0, max - t.measureText("…")), null);
        if (n > 0 && Character.isHighSurrogate(s.charAt(n - 1))) n--;
        return s.substring(0, Math.max(0, n)) + "…";
    }

    private void fillRound(RectF b, float rad, int color) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawRoundRect(b, rad, rad, p);
    }

    private void ring(float cx, float cy, float rad, float w, int color) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(w);
        p.setColor(color);
        c.drawCircle(cx, cy, rad, p);
        p.setStyle(Paint.Style.FILL);
    }

    private void border(RectF tile, float rad, float w) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(w);
        p.setColor(TALK);
        r.set(tile);
        r.inset(w / 2, w / 2);
        c.drawRoundRect(r, rad, rad, p);
        p.setStyle(Paint.Style.FILL);
    }

    /** Лучшая сетка из n плиток нужных пропорций, ряды по центру. */
    static List<RectF> grid(int n, RectF area, float aspect, float gap) {
        List<RectF> out = new ArrayList<>();
        if (n <= 0) return out;
        int cols = 1;
        float bw = 0;
        for (int k = 1; k <= n; k++) {
            int rows = (n + k - 1) / k;
            float w = (area.width() - gap * (k - 1)) / k, h = (area.height() - gap * (rows - 1)) / rows;
            if (w / h > aspect) w = h * aspect;
            if (w > bw) {
                bw = w;
                cols = k;
            }
        }
        int rows = (n + cols - 1) / cols;
        float h = bw / aspect, y = area.top + (area.height() - rows * h - (rows - 1) * gap) / 2;
        for (int i = 0; i < rows; i++) {
            int in = Math.min(cols, n - i * cols);
            float x = area.left + (area.width() - in * bw - (in - 1) * gap) / 2;
            for (int k = 0; k < in; k++) {
                float l = x + k * (bw + gap), top = y + i * (h + gap);
                out.add(new RectF(l, top, l + bw, top + h));
            }
        }
        return out;
    }

    private static int platformIcon(int pl) {
        return pl == DcrGateway.PLATFORM_DESKTOP ? DESKTOP : pl == DcrGateway.PLATFORM_MOBILE ? MOBILE
                : pl == DcrGateway.PLATFORM_WEB ? GLOBE : 0;
    }

    /* ================================ плитки ================================ */

    private void plate(RectF tile, String name, int platform, DcrGateway.VoiceMember m) {
        float fs = Math.max(11 * S, Math.min(17 * S, tile.height() * 0.085f)), pad = fs * 0.5f, h = fs * 1.75f, ic = fs * 1.05f;
        int pi = platformIcon(platform);
        float iconW = pi != 0 ? ic + pad * 0.6f : 0;
        boolean deaf = m != null && (m.selfDeaf || m.serverDeaf), mute = m != null && (m.selfMute || m.serverMute || deaf);
        float statusW = (mute ? pad * 0.7f + ic : 0) + (deaf ? pad * 0.7f + ic : 0);
        font(semi, fs, Color.WHITE);
        String s = fit(name, Math.max(fs * 2, tile.width() - 2 * pad - iconW - statusW - fs));
        float nw = t.measureText(s);
        r.set(tile.left + fs * 0.5f, tile.bottom - h - fs * 0.5f, 0, tile.bottom - fs * 0.5f);
        r.right = r.left + pad * 2 + iconW + nw + statusW;
        float cy = r.centerY(), x = r.left + pad;
        fillRound(r, h * 0.3f, 0x99000000);
        if (pi != 0) {
            icon(pi, MUTED, x, cy - ic / 2, ic);
            x += iconW;
        }
        textMid(s, x, cy);
        x += nw;
        if (mute) {
            x += pad * 0.7f;
            icon(MIC_OFF, m.serverMute || m.serverDeaf ? LIVE_RED : Color.WHITE, x, cy - ic / 2, ic);
            x += ic;
        }
        if (deaf) icon(DEAF, m.serverDeaf ? LIVE_RED : Color.WHITE, x + pad * 0.7f, cy - ic / 2, ic);
    }

    private void liveBadge(RectF tile) {
        float fs = Math.max(10 * S, Math.min(15 * S, tile.height() * 0.07f));
        font(heavy, fs, Color.WHITE);
        String s = "В ЭФИРЕ";
        float w = t.measureText(s);
        r.set(tile.right - w - fs * 2.2f, tile.top + fs * 0.6f, tile.right - fs * 0.6f, tile.top + fs * 2.2f);
        float x = r.centerX() - w / 2, y = r.centerY();
        fillRound(r, fs * 0.35f, LIVE_RED);
        textMid(s, x, y);
    }

    private int tint(DcrGateway.VoiceMember m) {
        DcrAvatars.Pic pic = DcrAvatars.get(m.avatarUrl);
        return pic != null ? pic.tint : TILE;
    }

    private void avatar(DcrGateway.VoiceMember m, float cx, float cy, float d) {
        DcrAvatars.draw(c, m.avatarUrl, m.id, m.name, cx, cy, d);
    }

    private void member(RectF tile, DcrGateway.VoiceMember m, boolean talk) {
        fillRound(tile, 10 * S, tint(m));
        float d = Math.min(tile.height() * 0.42f, tile.width() * 0.32f), cx = tile.centerX(), cy = tile.centerY() - tile.height() * 0.03f;
        if (talk) ring(cx, cy, d / 2 + 4 * S, 3.5f * S, TALK);
        avatar(m, cx, cy, d);
        if (m.streaming || m.video) {
            float bd = d * 0.36f, bx = cx + d / 2 - bd * 0.3f, by = cy + d / 2 - bd * 0.3f;
            p.setColor(m.streaming ? LIVE_RED : 0xFF4E5058);
            c.drawCircle(bx, by, bd / 2, p);
            icon(m.streaming ? DESKTOP : VIDEO, Color.WHITE, bx - bd * 0.29f, by - bd * 0.29f, bd * 0.58f);
        }
        plate(tile, m.name, m.platform, m);
        if (talk) border(tile, 10 * S, 3 * S);
    }

    /** Демка, которая сейчас не открыта на этом телефоне. */
    private void placeholder(RectF tile, DcrGateway.VoiceMember m, boolean talk) {
        p.setShader(new LinearGradient(0, tile.top, 0, tile.bottom, tint(m), 0xFF0E0F11, Shader.TileMode.CLAMP));
        p.setColor(Color.WHITE);
        c.drawRoundRect(tile, 10 * S, 10 * S, p);
        p.setShader(null);
        float d = Math.min(tile.height() * 0.26f, tile.width() * 0.2f);
        float ts = Math.max(12 * S, Math.min(24 * S, tile.height() * 0.075f)), hs = Math.max(10 * S, Math.min(16 * S, tile.height() * 0.048f));
        float y = tile.centerY() - (d + 18 * S + (ts + hs) * 1.17f) / 2, cx = tile.centerX(), cy = y + d / 2;
        ring(cx, cy, d / 2 + 4 * S, 3.5f * S, talk ? TALK : LIVE_RED);
        avatar(m, cx, cy, d);
        float bd = d * 0.38f, bx = cx + d / 2 - bd * 0.3f, by = cy + d / 2 - bd * 0.3f;
        p.setColor(0xFF111214);
        c.drawCircle(bx, by, bd / 2 + 2.5f * S, p);
        p.setColor(LIVE_RED);
        c.drawCircle(bx, by, bd / 2, p);
        icon(DESKTOP, Color.WHITE, bx - bd * 0.29f, by - bd * 0.29f, bd * 0.58f);
        y += d + 12 * S;
        t.setTextAlign(Paint.Align.CENTER);
        font(bold, ts, Color.WHITE);
        textMid(fit("Демка · " + m.name, tile.width() - 40 * S), cx, y + ts * 0.6f);
        y += ts * 1.17f + 6 * S;
        font(medium, hs, MUTED);
        textMid(fit(DcrOverlay.isAppInForeground() ? "Открой демку в Discord — она сама попадёт в откат"
                : "Discord свёрнут — картинка вернётся, когда откроешь его", tile.width() - 40 * S), cx, y + hs * 0.6f);
        t.setTextAlign(Paint.Align.LEFT);
        liveBadge(tile);
        if (talk) border(tile, 10 * S, 3 * S);
    }

    private void video(RectF tile, DcrVideoGrab.Feed f, DcrGateway.VoiceMember m, boolean talk, float badge) {
        fillRound(tile, 10 * S, Color.BLACK);
        c.save();
        clip.reset();
        clip.addRoundRect(tile, 10 * S, 10 * S, Path.Direction.CW);
        c.clipPath(clip);
        Bitmap b = f.front;
        if (b != null) {
            float iw = b.getWidth(), ih = b.getHeight();
            float fit = Math.min(tile.width() / iw, tile.height() / ih), fill = Math.max(tile.width() / iw, tile.height() / ih);
            p.setColor(Color.WHITE);
            if (m != null && m.video && !m.streaming && fill / fit < 2.2f) {
                float w = iw * fill, h = ih * fill;       // камера — во всю плитку, лицо обычно сверху
                float top = h > tile.height() ? tile.top - (h - tile.height()) * 0.25f : tile.centerY() - h / 2;
                r.set(tile.centerX() - w / 2, top, tile.centerX() + w / 2, top + h);
            } else {
                if (fill / fit > 1.15f) {
                    r.set(tile.centerX() - iw * fill / 2, tile.centerY() - ih * fill / 2, tile.centerX() + iw * fill / 2, tile.centerY() + ih * fill / 2);
                    p.setAlpha(89);
                    c.drawBitmap(b, null, r, p);
                    p.setColor(0x8C000000);
                    c.drawRect(tile, p);
                    p.setColor(Color.WHITE);
                }
                r.set(tile.centerX() - iw * fit / 2, tile.centerY() - ih * fit / 2, tile.centerX() + iw * fit / 2, tile.centerY() + ih * fit / 2);
            }
            c.drawBitmap(b, null, r, p);
        }
        c.restore();
        boolean demo = m == null || m.streaming || !m.video;
        plate(tile, m == null ? "Демка" : demo ? "Демка · " + m.name : m.name, m != null ? m.platform : 0, m);
        if (demo) liveBadge(tile);
        if (talk) border(tile, 10 * S, 3 * S);
        if (!f.live()) {
            float k = S * badge;
            font(bold, 13 * k, Color.WHITE);
            String s = fit(DcrOverlay.isAppInForeground() ? "Демка закрыта в Discord · последний кадр" : "Discord свёрнут · последний кадр",
                    Math.max(40 * k, tile.width() - 40 * k));
            r.set(tile.left + 10 * k, tile.top + 10 * k, tile.left + 30 * k + t.measureText(s), tile.top + 20 * k + lineH());
            float x = r.left + 10 * k, y = r.centerY();
            fillRound(r, r.height() / 2, 0xA6000000);
            textMid(s, x, y);
        }
    }

    private void more(RectF tile, int n) {
        fillRound(tile, 10 * S, TILE);
        font(bold, Math.min(tile.height() * 0.3f, 40 * S), Color.WHITE);
        t.setTextAlign(Paint.Align.CENTER);
        textMid("+" + n, tile.centerX(), tile.centerY());
        t.setTextAlign(Paint.Align.LEFT);
    }

    /* ================================ порядок ================================ */

    private static final class Item {
        DcrVideoGrab.Feed feed;
        DcrGateway.VoiceMember m;

        Item(DcrVideoGrab.Feed f, DcrGateway.VoiceMember m) {
            feed = f;
            this.m = m;
        }

        String key() { return (m != null ? m.id : "?") + (feed != null ? "#v" : ""); }
    }

    /** Плитки стоят на местах, но говорящий из «+N» меняется с тем, кто дольше всех молчит. */
    private List<Item> arrange(List<Item> items, int visible, Set<String> talking) {
        long now = SystemClock.elapsedRealtime();
        Map<String, Item> by = new HashMap<>();
        for (Item it : items) {
            by.put(it.key(), it);
            if (it.m != null && talking.contains(it.m.id)) spokeAt.put(it.key(), now);
        }
        List<String> keys = new ArrayList<>();
        for (String k : slots) if (by.containsKey(k)) keys.add(k);
        for (Item it : items) if (!keys.contains(it.key())) keys.add(it.key());
        for (int i = visible; i < keys.size(); i++) {
            Item it = by.get(keys.get(i));
            if (it.m == null || !talking.contains(it.m.id)) continue;
            int pick = -1;
            long oldest = Long.MAX_VALUE;
            for (int j = 0; j < visible; j++) {
                Item o = by.get(keys.get(j));
                if (o.m != null && talking.contains(o.m.id)) continue;
                Long at = spokeAt.get(keys.get(j));
                long a = at == null ? 0 : at;
                if (a > now - 2000 || a >= oldest) continue;
                oldest = a;
                pick = j;
            }
            if (pick >= 0) java.util.Collections.swap(keys, i, pick);
        }
        List<String> mem = new ArrayList<>(keys);
        for (String k : slots) if (!by.containsKey(k) && mem.size() < 400) mem.add(k);
        slots.clear();
        slots.addAll(mem);
        List<Item> out = new ArrayList<>();
        for (String k : keys) out.add(by.get(k));
        return out;
    }

    /* ================================ кадр ================================ */

    void draw(Canvas canvas, float w, float h, boolean includeMic) {
        c = canvas;
        S = h / 720f;
        c.drawColor(Color.BLACK);
        DcrGateway.VoiceRoom room = DcrGateway.voiceRoom();
        List<DcrGateway.VoiceMember> members = room != null ? room.members : new ArrayList<>();
        if (members.isEmpty()) members = stubs();
        boolean[] un = new boolean[1];
        Set<String> talking = DcrSpeaking.talking(members, includeMic, un);

        header(w, room, un[0]);

        float barH = 56 * S, gap = 10 * S;
        RectF content = new RectF(16 * S, barH + 14 * S, w - 16 * S, h - 16 * S);
        List<DcrVideoGrab.Feed> feeds = DcrVideoGrab.current(members);
        Map<String, DcrGateway.VoiceMember> by = new HashMap<>();
        boolean sharer = false;
        for (DcrGateway.VoiceMember m : members) {
            by.put(m.id, m);
            sharer |= m.streaming || m.video;
        }
        List<Item> focus = new ArrayList<>(), strip = new ArrayList<>();
        Set<String> drawn = new HashSet<>(), camOf = new HashSet<>();
        int videos = 0;
        for (DcrVideoGrab.Feed f : feeds) {
            DcrGateway.VoiceMember m = f.owner != null ? by.get(f.owner) : null;
            boolean live = f.live(), shares = m != null && (m.streaming || m.video);
            if (m == null && room != null && !sharer || !live && !shares && (m != null || room != null)) continue;
            videos++;
            if (m != null && m.video && !m.streaming) {
                strip.add(new Item(f, m));
                camOf.add(m.id);
            } else {
                focus.add(new Item(f, m));
                if (m != null) drawn.add(m.id);
            }
        }
        for (DcrGateway.VoiceMember m : members) {
            if (focus.size() < 9 && m.streaming && !m.me && !drawn.contains(m.id)) focus.add(new Item(null, m));
        }
        if (focus.isEmpty()) {
            focus.addAll(strip);
            strip.clear();
        }
        for (DcrGateway.VoiceMember m : members) if (!camOf.contains(m.id)) strip.add(new Item(null, m));

        if (!focus.isEmpty()) {
            float sh = strip.isEmpty() ? 0 : 120 * S;
            RectF area = new RectF(content.left, content.top, content.right, content.bottom - (sh > 0 ? sh + gap : 0));
            List<RectF> rects = grid(focus.size(), area, 16f / 9f, gap);
            for (int i = 0; i < focus.size(); i++) {
                Item it = focus.get(i);
                boolean talk = it.m != null && talking.contains(it.m.id);
                if (it.feed != null) video(rects.get(i), it.feed, it.m, talk, 1f);
                else placeholder(rects.get(i), it.m, talk);
            }
            if (sh > 0) {
                float tw = sh * 16f / 9f;
                int fit = Math.max(1, (int) ((content.width() + gap) / (tw + gap)));
                int n = Math.min(strip.size(), fit);
                strip = arrange(strip, strip.size() > fit ? fit - 1 : n, talking);
                float x = content.centerX() - (n * tw + (n - 1) * gap) / 2;
                for (int i = 0; i < n; i++, x += tw + gap) {
                    tile(new RectF(x, content.bottom - sh, x + tw, content.bottom), strip, i, n, talking);
                }
            }
        } else {
            int n = Math.min(16, strip.size());
            strip = arrange(strip, strip.size() > 16 ? 15 : n, talking);
            List<RectF> rects = grid(n, content, 16f / 9f, gap);
            for (int i = 0; i < n; i++) tile(rects.get(i), strip, i, n, talking);
        }
        videosDrawn = videos;
        c = null;
    }

    private void tile(RectF r0, List<Item> items, int i, int n, Set<String> talking) {
        if (items.size() > n && i == n - 1) {
            more(r0, items.size() - (n - 1));
            return;
        }
        Item it = items.get(i);
        boolean talk = it.m != null && talking.contains(it.m.id);
        if (it.feed != null) video(r0, it.feed, it.m, talk, 0.7f);
        else member(r0, it.m, talk);
    }

    private void header(float w, DcrGateway.VoiceRoom room, boolean unattributed) {
        float barH = 56 * S, cy = barH / 2, x = 20 * S, is = 22 * S;
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x14FFFFFF);
        c.drawRect(0, barH - Math.max(1, S), w, barH, p);
        icon(room != null && room.guildName != null ? SPEAKER : PHONE, MUTED, x, cy - is / 2, is);
        x += is + 10 * S;
        String stamp = clock.format(new Date());
        t.setFontFeatureSettings("tnum");
        font(semi, 17 * S, Color.WHITE);
        float cw = t.measureText(stamp);
        textMid(stamp, w - 20 * S - cw, cy);
        t.setFontFeatureSettings(null);
        font(bold, 20 * S, Color.WHITE);
        String title = fit(room != null ? room.channelName : "Звонок Discord", w * 0.45f);
        textMid(title, x, cy);
        x += t.measureText(title) + 12 * S;
        StringBuilder sub = new StringBuilder();
        if (room != null) {
            if (room.guildName != null) sub.append(room.guildName).append("  ·  ");
            sub.append("в войсе: ").append(room.members.size());
        }
        if (unattributed) sub.append(sub.length() > 0 ? "  ·  " : "").append("говорят собеседники");
        font(medium, 17 * S, unattributed ? TALK : MUTED);
        textMid(fit(sub.toString(), Math.max(40 * S, w - x - cw - 60 * S)), x, cy);
    }

    /** Списка участников ещё нет: «Собеседники» и «Ты». */
    private static List<DcrGateway.VoiceMember> stubs() {
        List<DcrGateway.VoiceMember> l = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            DcrGateway.VoiceMember m = new DcrGateway.VoiceMember();
            m.id = i == 0 ? "0" : "4194304";
            m.name = i == 0 ? "Собеседники" : "Ты";
            m.me = i == 1;
            l.add(m);
        }
        return l;
    }

    /* ================================ окно войса ================================ */

    /** Маленькое окно поверх приложений: канал, участники, кто говорит (S = ширина/360). */
    void drawWindow(Canvas canvas, float w, float h) {
        c = canvas;
        S = w / 360f;
        DcrGateway.VoiceRoom room = DcrGateway.voiceRoom();
        List<DcrGateway.VoiceMember> members = room != null ? room.members : new ArrayList<>();
        Set<String> talking = DcrSpeaking.talking(members, true, null);
        float barH = 46 * S, pad = 14 * S, cy = barH / 2, x = pad;
        icon(room != null && room.guildName != null ? SPEAKER : PHONE, Color.WHITE, x, cy - 9 * S, 18 * S);
        x += 26 * S;
        font(semi, 14 * S, MUTED);
        String count = String.valueOf(members.size());
        float right = w - pad - 34 * S - t.measureText(count) - 21 * S;      // справа — крестик окна
        icon(PEOPLE, MUTED, right, cy - 8 * S, 16 * S);
        textMid(count, right + 21 * S, cy);
        font(heavy, 18 * S, Color.WHITE);
        String title = fit(room != null ? room.channelName : "Звонок Discord", Math.max(40 * S, right - x - 10 * S));
        textMid(title, x, cy);
        float tw = t.measureText(title) + 10 * S;
        if (room != null && room.guildName != null && right - x - tw > 50 * S) {
            font(semi, 14 * S, MUTED);
            textMid(fit(room.guildName, right - x - tw - 8 * S), x + tw, cy);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x1AFFFFFF);
        c.drawRect(0, barH, w, barH + Math.max(1, S), p);

        RectF area = new RectF(pad, barH + 10 * S, w - pad, h - 10 * S);
        if (members.isEmpty()) members = stubs();
        List<DcrGateway.VoiceMember> order = new ArrayList<>();
        for (DcrGateway.VoiceMember m : members) if (talking.contains(m.id)) order.add(m);
        for (DcrGateway.VoiceMember m : members) if (!talking.contains(m.id)) order.add(m);
        int extra = order.size() > 12 ? order.size() - 11 : 0, n = extra > 0 ? 12 : order.size();
        List<RectF> rects = grid(n, area, 1.15f, 8 * S);
        for (int i = 0; i < n; i++) {
            RectF tile = rects.get(i);
            if (extra > 0 && i == n - 1) {
                more(tile, extra);
                break;
            }
            small(tile, order.get(i), talking.contains(order.get(i).id));
        }
        c = null;
    }

    private void small(RectF tile, DcrGateway.VoiceMember m, boolean talk) {
        float rad = Math.min(14 * S, tile.width() * 0.12f);
        fillRound(tile, rad, 0xFF161618);
        float nameH = Math.max(12 * S, Math.min(18 * S, tile.height() * 0.16f));
        float d = Math.min(tile.width() * 0.56f, tile.height() - nameH * 2.6f);
        float cx = tile.centerX(), cy = tile.top + (tile.height() - d - nameH * 1.6f) / 2 + d / 2;
        if (talk) ring(cx, cy, d / 2 + 3.5f * S, 3 * S, TALK);
        avatar(m, cx, cy, d);
        boolean deaf = m.selfDeaf || m.serverDeaf, mute = m.selfMute || m.serverMute || deaf;
        if (mute) {
            float bd = d * 0.38f, bx = cx + d / 2 - bd * 0.35f, by = cy + d / 2 - bd * 0.35f;
            p.setColor(Color.BLACK);
            c.drawCircle(bx, by, bd / 2 + 2 * S, p);
            p.setColor(m.serverMute || m.serverDeaf ? LIVE_RED : 0xFF2A2A2E);
            c.drawCircle(bx, by, bd / 2, p);
            icon(deaf ? DEAF : MIC_OFF, Color.WHITE, bx - bd * 0.29f, by - bd * 0.29f, bd * 0.58f);
        }
        if (m.streaming) {
            float fs = Math.max(8 * S, d * 0.13f);
            font(heavy, fs, Color.WHITE);
            float lw = t.measureText("LIVE");
            r.set(cx - lw / 2 - 4 * S, cy - d / 2 - fs * 0.45f, cx + lw / 2 + 4 * S, cy - d / 2 + fs * 0.75f + 2 * S);
            float ly = r.centerY();
            fillRound(r, 4 * S, LIVE_RED);
            textMid("LIVE", cx - lw / 2, ly);
        }
        int pi = platformIcon(m.platform);
        float iw = pi != 0 ? nameH * 0.8f + 4 * S : 0;
        font(bold, nameH * 0.86f, talk ? TALK : Color.WHITE);
        String s = fit(m.name, tile.width() - 10 * S - iw);
        float nw = t.measureText(s), nx = cx - (nw + iw) / 2, ny = cy + d / 2 + nameH * 0.95f;
        if (pi != 0) icon(pi, MUTED, nx, ny - nameH * 0.4f, nameH * 0.8f);
        textMid(s, nx + iw, ny);
        if (talk) border(tile, rad, 2 * S);
    }
}

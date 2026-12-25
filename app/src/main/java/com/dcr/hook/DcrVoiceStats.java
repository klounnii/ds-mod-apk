package com.dcr.hook;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.dcr.hook.DcrTabs.*;
import static com.dcr.hook.DcrUi.*;

/** «Статистика войса»: сколько времени в войсе, с кем и где (порт DCRVoiceStats.m). Хранится только на телефоне. */
final class DcrVoiceStats {
    private DcrVoiceStats() {}

    private static final int KEEP_DAYS = 120;
    private static JSONObject data;
    private static long lastTick, lastSave;
    private static boolean dirty;

    private static File file() { return new File(DcrPrefs.app().getFilesDir(), "dcr_voice_stats.json"); }

    private static JSONObject data() {
        if (data == null) {
            try (FileInputStream in = new FileInputStream(file())) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] b = new byte[16384];
                for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
                data = new JSONObject(o.toString("UTF-8"));
            } catch (Throwable t) {
                data = new JSONObject();
            }
        }
        return data;
    }

    private static JSONObject sub(JSONObject o, String k) throws Exception {
        JSONObject s = o.optJSONObject(k);
        if (s == null) o.put(k, s = new JSONObject());
        return s;
    }

    private static String day(int back) {
        Calendar c = Calendar.getInstance();
        c.add(Calendar.DAY_OF_YEAR, -back);
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.getTime());
    }

    /** Раз в 4 с из главного потока. */
    static void tick(long now) {
        DcrGateway.VoiceRoom r = DcrAudioHook.isCallActive() ? DcrGateway.voiceRoom() : null;
        if (r == null) {
            lastTick = 0;
            if (dirty) save(now);
            return;
        }
        long prev = lastTick;
        lastTick = now;
        if (prev == 0) return;
        double dt = (now - prev) / 1000.0;
        if (dt > 12) dt = 5;                       // Discord засыпал — не приписываем лишнего
        add(r, dt, day(0));
        dirty = true;
        if (now - lastSave > 60_000) save(now);
    }

    static void add(DcrGateway.VoiceRoom r, double dt, String day) {
        try {
            JSONObject d = sub(sub(data(), "days"), day), p = sub(d, "p"), c = sub(d, "c");
            d.put("t", d.optDouble("t", 0) + dt);
            JSONObject names = sub(data(), "names"), pics = sub(data(), "pics");
            for (DcrGateway.VoiceMember m : r.members) {
                if (m.me) continue;
                p.put(m.id, p.optDouble(m.id, 0) + dt);
                names.put(m.id, m.name);
                pics.put(m.id, m.avatarUrl);
            }
            c.put(r.channelId, c.optDouble(r.channelId, 0) + dt);
            sub(data(), "chans").put(r.channelId, r.guildName != null ? r.channelName + " · " + r.guildName : r.channelName);
        } catch (Throwable t) {
            DcrLog.e("stats", t);
        }
    }

    private static void save(long now) {
        lastSave = now;
        dirty = false;
        try {
            JSONObject days = data().optJSONObject("days");
            if (days != null && days.length() > KEEP_DAYS) {
                String edge = day(KEEP_DAYS);
                for (Iterator<String> it = days.keys(); it.hasNext(); ) if (it.next().compareTo(edge) < 0) it.remove();
            }
            File tmp = new File(file().getPath() + ".tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(data().toString().getBytes("UTF-8"));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(file());
        } catch (Throwable t) {
            DcrLog.e("stats save", t);
        }
    }

    static long today() {
        JSONObject days = data().optJSONObject("days"), d = days != null ? days.optJSONObject(day(0)) : null;
        return d == null ? 0 : Math.round(d.optDouble("t", 0));
    }

    private static String span(double s) {
        long m = Math.round(s / 60);
        if (m < 1) return Math.round(s) + " с";
        return m < 60 ? m + " мин" : m / 60 + " ч " + (m % 60 > 0 ? m % 60 + " мин" : "");
    }

    private static List<Map.Entry<String, Double>> top(Map<String, Double> m, int n) {
        List<Map.Entry<String, Double>> l = new ArrayList<>(m.entrySet());
        Collections.sort(l, (a, b) -> Double.compare(b.getValue(), a.getValue()));
        return l.size() > n ? l.subList(0, n) : l;
    }

    private static void merge(Map<String, Double> into, JSONObject o) {
        if (o != null) for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next();
            Double v = into.get(k);
            into.put(k, (v == null ? 0 : v) + o.optDouble(k, 0));
        }
    }

    /** Столбики по дням; подпись — у первого и последнего. */
    static final class Bars extends View {
        private final double[] v;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Bars(Context c, double[] v) {
            super(c);
            this.v = v;
        }

        @Override
        protected void onMeasure(int w, int h) { setMeasuredDimension(MeasureSpec.getSize(w), dp(getContext(), 84)); }

        @Override
        protected void onDraw(Canvas c) {
            double max = 1;
            for (double x : v) max = Math.max(max, x);
            float gap = dp(getContext(), v.length > 40 ? 1 : 3), bw = Math.min((getWidth() - gap * (v.length - 1)) / v.length, dp(getContext(), 34));
            float step = v.length > 1 ? (getWidth() - bw) / (v.length - 1) : 0, x = v.length > 1 ? 0 : getWidth() - bw;
            for (double y : v) {
                float h = (float) Math.max(dp(getContext(), 3), y / max * getHeight()), r = Math.min(bw / 2, dp(getContext(), 5));
                p.setColor(y > 0 ? PURPLE : 0x14FFFFFF);
                c.drawRoundRect(x, getHeight() - h, x + bw, getHeight(), r, r, p);
                x += step;
            }
        }
    }

    static void showScreen(Activity a) {
        DcrSheet.Frame f = new DcrSheet.Frame(a, DcrScreens.iconTile(a, IconView.CHART, PURPLE), "Статистика войса", "считается только на этом телефоне");
        LinearLayout box = vbox(a);
        int[] periods = {1, 7, 30, KEEP_DAYS}, cur = {1};
        Runnable fill = () -> {
            box.removeAllViews();
            JSONObject days = data().optJSONObject("days"), names = data().optJSONObject("names"),
                    pics = data().optJSONObject("pics"), chans = data().optJSONObject("chans");
            int n = periods[cur[0]];
            double total = 0;
            int used = 0;
            Map<String, Double> people = new HashMap<>(), rooms = new HashMap<>();
            double[] bars = new double[Math.max(7, n)];
            for (int i = 0; i < bars.length; i++) {
                JSONObject d = days != null ? days.optJSONObject(day(i)) : null;
                if (d == null) continue;
                double t = d.optDouble("t", 0);
                bars[bars.length - 1 - i] = t;
                if (i >= n) continue;
                total += t;
                if (t > 0) used++;
                merge(people, d.optJSONObject("p"));
                merge(rooms, d.optJSONObject("c"));
            }
            LinearLayout card = vbox(a);
            card.setBackground(roundStroke(SURFACE, dp(a, 18), dp(a, 1), CARD_STROKE));
            card.setPadding(dp(a, 16), dp(a, 14), dp(a, 16), dp(a, 14));
            TextView big = DcrUi.mono(text(a, span(total), 34, TEXT, true));
            big.setTypeface(heavy());
            card.addView(big);
            card.addView(text(a, used > 1 ? "в среднем " + span(total / used) + " в день" : "в войсе", 13, FAINT, false));
            card.addView(new Bars(a, bars), lpMargins(-1, -2, 0, dp(a, 14), 0, 0));
            LinearLayout ax = hbox(a);
            ax.addView(text(a, label(bars.length - 1), 11, FAINT, false), weight(1));
            ax.addView(text(a, "сегодня", 11, FAINT, false));
            card.addView(ax, lpMargins(-1, -2, 0, dp(a, 6), 0, 0));
            box.addView(card);
            if (total < 1) {
                box.addView(hint(a, "Пока пусто. Зайди в войс — время, люди и каналы начнут считаться сами."));
                return;
            }
            list(a, box, "С кем ты чаще всего", top(people, 20), names, pics);
            list(a, box, "Каналы", top(rooms, 8), chans, null);
        };
        f.body.addView(DcrScreens.segmented(a, new String[]{"Сегодня", "7 дней", "30 дней", "Всё"}, cur[0], i -> {
            cur[0] = i;
            f.swapBody(fill);
        }), gap(a, 12));
        f.body.addView(box);
        TextView clear = text(a, "Сбросить статистику", 14, RED, true);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(0, dp(a, 18), 0, dp(a, 6));
        onTap(clear, v -> DcrSheet.confirm(a, "Сбросить статистику?", "Всё посчитанное время пропадёт", "Сбросить", () -> {
            data = new JSONObject();
            save(lastSave);
            fill.run();
        }));
        f.body.addView(clear, new LinearLayout.LayoutParams(-1, -2));
        fill.run();
        f.show();
    }

    private static String label(int back) {
        Calendar c = Calendar.getInstance();
        c.add(Calendar.DAY_OF_YEAR, -back);
        return new SimpleDateFormat("d MMM", new Locale("ru")).format(new Date(c.getTimeInMillis()));
    }

    private static void list(Activity a, LinearLayout box, String title, List<Map.Entry<String, Double>> items, JSONObject names, JSONObject pics) {
        if (items.isEmpty()) return;
        box.addView(section(a, title, false));
        double max = Math.max(1, items.get(0).getValue());
        List<View> rows = new ArrayList<>();
        for (Map.Entry<String, Double> e : items) {
            LinearLayout row = hbox(a);
            row.setPadding(dp(a, 12), dp(a, 8), dp(a, 14), dp(a, 8));
            String name = names != null ? names.optString(e.getKey(), "Участник") : "Участник";
            if (pics != null) row.addView(new DcrAvatars.AvatarView(a, pics.optString(e.getKey(), null), e.getKey(), name, 32));
            LinearLayout mid = vbox(a);
            mid.setPadding(dp(a, pics != null ? 10 : 2), 0, dp(a, 10), 0);
            TextView t = text(a, name, 15, TEXT, true);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            mid.addView(t);
            LinearLayout bar = hbox(a);
            float k = (float) (e.getValue() / max);
            View on = new View(a), off = new View(a);
            on.setBackground(round(alpha(PURPLE, 0.8f), dp(a, 2)));
            bar.addView(on, new LinearLayout.LayoutParams(0, dp(a, 4), Math.max(0.02f, k)));
            bar.addView(off, new LinearLayout.LayoutParams(0, dp(a, 4), Math.max(0.0001f, 1 - k)));
            mid.addView(bar, lpMargins(-1, -2, 0, dp(a, 5), 0, 0));
            row.addView(mid, weight(1));
            row.addView(DcrUi.mono(text(a, span(e.getValue()), 13, TEXT2, false)));
            rows.add(row);
        }
        box.addView(group(a, rows.toArray(new View[0])));
    }
}

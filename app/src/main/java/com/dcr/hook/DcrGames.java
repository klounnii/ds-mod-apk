package com.dcr.hook;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.JsonReader;
import android.util.JsonToken;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Открытый каталог игр Discord: по названию — номер приложения и иконка. Хранится неделю. */
final class DcrGames {
    private DcrGames() {}

    private static final String URL_LIST = "https://discord.com/api/v9/applications/detectable";
    private static final ExecutorService io = Executors.newSingleThreadExecutor(r -> new Thread(r, "dcr-games"));
    private static final ExecutorService pics = Executors.newSingleThreadExecutor(r -> new Thread(r, "dcr-pics"));
    private static Map<String, String[]> catalog;       // название или псевдоним -> {id, хеш иконки}
    private static String anyId;
    private static long failedAt;

    /** cb(номер приложения или null, ссылка на иконку или null) — в главном потоке. */
    static void find(String name, BiConsumer<String, String> cb) {
        String key = name.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) { cb.accept(null, null); return; }
        io.execute(() -> {
            load();
            String[] hit = catalog != null ? catalog.get(key) : null;
            String app = hit != null ? hit[0] : null;
            String icon = hit != null && !hit[1].isEmpty()
                    ? "https://cdn.discordapp.com/app-icons/" + hit[0] + "/" + hit[1] + ".png?size=512" : null;
            DcrSheet.main.post(() -> cb.accept(app, icon));
        });
    }

    /** Любое приложение каталога: через него Discord принимает ссылку на картинку. */
    static void any(Consumer<String> cb) {
        io.execute(() -> {
            load();
            String id = anyId;
            DcrSheet.main.post(() -> cb.accept(id));
        });
    }

    private static void load() {
        if (catalog != null) return;
        Context ctx = DcrPrefs.app();
        File cache = ctx != null ? new File(ctx.getCacheDir(), "dcr_games.txt") : null;
        boolean fresh = cache != null && cache.length() > 0 && System.currentTimeMillis() - cache.lastModified() < 7 * 86_400_000L;
        if (fresh && read(cache)) return;
        if (System.currentTimeMillis() - failedAt > 20_000) {
            try {
                HttpURLConnection c = open(URL_LIST);
                try (InputStream in = c.getInputStream()) {
                    parse(new InputStreamReader(in, StandardCharsets.UTF_8));
                } finally {
                    c.disconnect();
                }
                if (cache != null) write(cache);
                return;
            } catch (Throwable t) {
                failedAt = System.currentTimeMillis();
                catalog = null;
                DcrLog.i("каталог игр: " + t.getClass().getSimpleName());
            }
        }
        if (cache != null && cache.length() > 0) read(cache);      // старая копия лучше, чем ничего
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(12_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36");
        return c;
    }

    private static void parse(Reader in) throws Exception {
        Map<String, String[]> m = new HashMap<>(16384);
        try (JsonReader r = new JsonReader(in)) {
            r.beginArray();
            while (r.hasNext()) {
                String id = null, icon = "";
                java.util.List<String> names = new java.util.ArrayList<>();
                r.beginObject();
                while (r.hasNext()) {
                    String k = r.nextName();
                    if (r.peek() == JsonToken.NULL) r.skipValue();
                    else if (k.equals("id")) id = r.nextString();
                    else if (k.equals("icon") || k.equals("icon_hash")) icon = r.nextString();
                    else if (k.equals("name")) names.add(0, r.nextString());
                    else if (k.equals("aliases")) {
                        r.beginArray();
                        while (r.hasNext()) names.add(r.nextString());
                        r.endArray();
                    } else r.skipValue();
                }
                r.endObject();
                if (id == null) continue;
                for (String n : names) {
                    String key = n.trim().toLowerCase(Locale.ROOT).replace('\n', ' ').replace('\t', ' ');
                    String[] old = m.get(key);
                    if (old == null || old[1].isEmpty() && !icon.isEmpty()) m.put(key, new String[]{id, icon});
                }
            }
            r.endArray();
        }
        if (m.isEmpty()) throw new IllegalStateException("пусто");
        set(m);
    }

    private static void set(Map<String, String[]> m) {
        String best = null;
        for (String[] v : m.values()) {
            if (best == null || v[0].length() < best.length() || v[0].length() == best.length() && v[0].compareTo(best) < 0) best = v[0];
        }
        anyId = best;
        catalog = m;
    }

    private static void write(File f) {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            StringBuilder b = new StringBuilder();
            for (Map.Entry<String, String[]> e : catalog.entrySet()) {
                b.append(e.getValue()[0]).append('\t').append(e.getValue()[1]).append('\t').append(e.getKey()).append('\n');
            }
            w.write(b.toString());
        } catch (Throwable t) {
            DcrLog.e("каталог игр", t);
        }
    }

    private static boolean read(File f) {
        Map<String, String[]> m = new HashMap<>(16384);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) {
                String[] p = l.split("\t", 3);
                if (p.length == 3) m.put(p[2], new String[]{p[0], p[1]});
            }
        } catch (Throwable t) {
            return false;
        }
        if (m.isEmpty()) return false;
        set(m);
        return true;
    }

    private static final Map<String, String> store = new HashMap<>();

    /** Иконка приложения 512×512 из App Store (открытый поиск Apple); только для готовых заготовок. */
    static void storeIcon(String term, String country, Consumer<String> cb) {
        io.execute(() -> {
            String url = store.get(term);
            if (url == null) {
                try {
                    HttpURLConnection c = open("https://itunes.apple.com/search?entity=software&limit=3&country=" + country
                            + "&term=" + java.net.URLEncoder.encode(term, "UTF-8"));
                    try (InputStream in = c.getInputStream()) {
                        org.json.JSONArray a = new org.json.JSONObject(text(in)).getJSONArray("results");
                        for (int i = 0; i < a.length() && url == null; i++) {
                            String title = a.getJSONObject(i).optString("trackName").toLowerCase(Locale.ROOT).replace("ё", "е");
                            String art = a.getJSONObject(i).optString("artworkUrl512");
                            if (title.contains(term.toLowerCase(Locale.ROOT)) && art.startsWith("https://") && art.length() <= 256) url = art;
                        }
                    } finally {
                        c.disconnect();
                    }
                    if (url != null) store.put(term, url);
                } catch (Throwable t) {
                    DcrLog.i("иконка " + term + ": " + t.getClass().getSimpleName());
                }
            }
            String res = url;
            DcrSheet.main.post(() -> cb.accept(res));
        });
    }

    private static String text(InputStream in) throws java.io.IOException {
        return new String(bytes(in), StandardCharsets.UTF_8);
    }

    private static byte[] bytes(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0 && o.size() < 8 << 20; ) o.write(buf, 0, n);
        return o.toByteArray();
    }

    /** Что оказалось по ссылке. */
    static final class Pic {
        final String url;           // ссылка на саму картинку: у страницы сайта берём её обложку
        final Bitmap bitmap;        // null — телефон не смог её открыть
        final String problem;       // null — ссылку можно отдавать Discord

        Pic(String url, Bitmap bitmap, String problem) {
            this.url = url;
            this.bitmap = bitmap;
            this.problem = problem;
        }
    }

    private static final Map<String, Pic> checked = new java.util.LinkedHashMap<String, Pic>(8, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Pic> e) { return size() > 6; }
    };

    /** Открывает ссылку и находит в ней картинку; cb — в главном потоке. */
    static void check(String link, Consumer<Pic> cb) {
        pics.execute(() -> {
            Pic p;
            synchronized (checked) { p = checked.get(link); }
            if (p == null) {
                p = fetch(DcrPicLink.clean(link), true);
                if (p.bitmap != null) synchronized (checked) { checked.put(link, p); }
            }
            Pic res = p;
            DcrSheet.main.post(() -> cb.accept(res));
        });
    }

    private static Pic fetch(String url, boolean page) {
        if (!url.startsWith("https://")) return new Pic(url, null, "нужна ссылка, начинающаяся с https://");
        try {
            HttpURLConnection c = open(url);
            c.setRequestProperty("Accept", "image/png,image/jpeg,image/webp,image/*;q=0.9,text/html;q=0.8,*/*;q=0.5");
            try {
                int code = c.getResponseCode();
                if (code == 404 || code == 410) return new Pic(url, null, "по этой ссылке ничего нет");
                if (code >= 400) return new Pic(url, null, page ? null : "сайт не отдаёт картинку");   // телефон не пустили — вдруг пустят Discord
                String type = String.valueOf(c.getContentType()).toLowerCase(Locale.ROOT);
                byte[] d;
                try (InputStream in = c.getInputStream()) { d = bytes(in); }
                Bitmap b = decode(d);
                if (b != null) return new Pic(url, b, null);
                if (page && (type.contains("html") || type.contains("null"))) {
                    String cover = DcrPicLink.cover(new String(d, 0, Math.min(d.length, 1 << 20), StandardCharsets.UTF_8), c.getURL().toString());
                    if (cover != null) {
                        Pic p = fetch(cover, false);
                        if (p.problem == null) return p;
                    }
                }
                return new Pic(url, null, "это ссылка на страницу, а не на картинку");
            } finally {
                c.disconnect();
            }
        } catch (java.net.MalformedURLException | IllegalArgumentException | java.net.UnknownHostException e) {
            return new Pic(url, null, e instanceof java.net.UnknownHostException && !online() ? "нет интернета" : "такого сайта нет");
        } catch (OutOfMemoryError e) {
            return new Pic(url, null, "картинка слишком большая");
        } catch (Throwable t) {
            DcrLog.i("картинка: " + t.getClass().getSimpleName());
            return new Pic(url, null, null);        // сайт закрыт для телефона (провайдер, блокировка): у Discord может открыться
        }
    }

    private static boolean online() {
        try {
            return java.net.InetAddress.getByName("discord.com") != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Bitmap decode(byte[] d) {
        BitmapFactory.Options op = new BitmapFactory.Options();
        op.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(d, 0, d.length, op);
        if (op.outWidth <= 0 || op.outHeight <= 0) return null;
        op.inSampleSize = 1;
        while (Math.max(op.outWidth, op.outHeight) / op.inSampleSize > 640) op.inSampleSize *= 2;
        op.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(d, 0, d.length, op);
    }

    /** Картинка для предпросмотра, cb(null) — не картинка. */
    static void picture(String url, Consumer<Bitmap> cb) {
        check(url, p -> cb.accept(p.bitmap));
    }
}

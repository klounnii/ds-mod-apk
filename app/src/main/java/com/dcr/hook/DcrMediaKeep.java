package com.dcr.hook;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * «Сохранять фото и голосовые»: вложения до 8 МБ скачиваются сразу (ЛС — всегда, серверы — по Wi‑Fi),
 * поэтому остаются, даже если сообщение удалили. Файлы лежат только на этом телефоне.
 */
final class DcrMediaKeep {
    private DcrMediaKeep() {}

    private static final long MAX_FILE = 8L << 20, CACHE_CAP = 400L << 20;
    private static final AtomicInteger counter = new AtomicInteger();
    private static final ThreadPoolExecutor io = new ThreadPoolExecutor(3, 3, 20, TimeUnit.SECONDS, new LinkedBlockingQueue<>(600), r -> {
        Thread t = new Thread(r, "dcr-media");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    }, new ThreadPoolExecutor.DiscardPolicy());

    static {
        io.allowCoreThreadTimeOut(true);
    }

    static boolean enabled() { return DcrPrefs.bool("media_keep", true); }
    static void setEnabled(boolean on) { DcrPrefs.putBool("media_keep", on); }

    private static File dir(boolean kept) {
        Context c = DcrPrefs.app();
        File d = kept ? new File(c.getFilesDir(), "dcr_deleted") : new File(c.getCacheDir(), "dcr_att");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    static String ext(String url) {
        String p = url;
        int q = p.indexOf('?');
        if (q >= 0) p = p.substring(0, q);
        int slash = p.lastIndexOf('/'), dot = p.lastIndexOf('.');
        String e = dot > slash ? p.substring(dot + 1).toLowerCase(Locale.US) : "";
        return e.matches("[a-z0-9]{1,5}") ? e : "bin";
    }

    static String name(String mid, int i, String url) { return mid.replaceAll("[^0-9]", "") + "_" + i + "." + ext(url); }

    static boolean isImage(String s) { return Arrays.asList("png", "jpg", "jpeg", "webp", "gif", "heic").contains(ext(s)); }

    static boolean isPlayable(String s) { return Arrays.asList("mp4", "mov", "webm", "ogg", "mp3", "m4a", "wav").contains(ext(s)); }

    private static boolean wifi() {
        ConnectivityManager cm = (ConnectivityManager) DcrPrefs.app().getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkCapabilities n = cm != null ? cm.getNetworkCapabilities(cm.getActiveNetwork()) : null;
        return n != null && n.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
    }

    /** Только с серверов вложений Discord: ссылка приходит из чужого сообщения. */
    static boolean allowed(String url) {
        return url.startsWith("https://cdn.discordapp.com/") || url.startsWith("https://media.discordapp.net/");
    }

    private static boolean fetch(String url, File to, boolean wifiOnly) {
        if (to.exists()) return true;
        if (!allowed(url)) return false;
        File tmp = new File(to.getPath() + ".part");
        try {
            if (wifiOnly && !wifi()) return false;
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15_000);
            c.setReadTimeout(30_000);
            try {
                if (c.getResponseCode() != 200) return false;
                long got = 0;
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] b = new byte[32768];
                    for (int n; (n = in.read(b)) > 0; ) {
                        got += n;
                        if (got > MAX_FILE) return false;
                        out.write(b, 0, n);
                    }
                }
            } finally {
                c.disconnect();
            }
            return tmp.renameTo(to);
        } catch (Throwable t) {
            return false;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    /** Новое сообщение: вложения качаются заранее. */
    static void prefetch(String mid, List<String> urls, List<Long> sizes, boolean server) {
        if (urls == null || !enabled() || DcrPrefs.app() == null) return;
        for (int i = 0; i < urls.size(); i++) {
            String u = urls.get(i);
            long size = i < sizes.size() ? sizes.get(i) : 0;
            if (size <= 0 || size > MAX_FILE) continue;
            File to = new File(dir(false), name(mid, i, u));
            io.execute(() -> {
                if (fetch(u, to, server) && counter.incrementAndGet() % 40 == 0) prune();
            });
        }
    }

    /** Сообщение удалили: файлы переезжают туда, где их не чистит система; done — новые адреса. */
    static void keep(String mid, List<String> urls, java.util.function.Consumer<List<String>> done) {
        if (urls == null || urls.isEmpty() || !enabled() || DcrPrefs.app() == null) return;
        List<String> src = new ArrayList<>(urls);
        io.execute(() -> {
            List<String> out = new ArrayList<>(src);
            boolean any = false;
            for (int i = 0; i < src.size(); i++) {
                String u = src.get(i);
                if (u.startsWith("/")) continue;
                File dst = new File(dir(true), name(mid, i, u)), cached = new File(dir(false), name(mid, i, u));
                if (dst.exists() || cached.renameTo(dst) || fetch(u, dst, false)) {
                    out.set(i, dst.getPath());
                    any = true;
                }
            }
            if (any) done.accept(out);
        });
    }

    private static void prune() {
        File[] files = dir(false).listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total <= CACHE_CAP) return;
        long[] at = new long[files.length];
        for (int i = 0; i < files.length; i++) at[i] = files[i].lastModified();
        Integer[] order = new Integer[files.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> Long.compare(at[a], at[b]));
        for (int i : order) {
            if (total <= CACHE_CAP * 3 / 4) break;
            long n = files[i].length();
            if (files[i].delete()) total -= n;
        }
    }
}

package com.dcr.hook;

import android.Manifest;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.StrictMode;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Хранилище записей. Пишем во временный файл внутри приложения, после остановки экспортируем
 * в «Загрузки/DiscordRecordings» (MediaStore на Android 10+), откуда запись видна в «Файлах»
 * и может быть отправлена куда угодно (аналог Documents/DiscordRecordings + Share Sheet на iOS).
 */
final class DcrRecordingStore {
    static final String FOLDER = "DiscordRecordings";

    private DcrRecordingStore() {}

    static final class Item {
        String name;
        String mime;
        long size;
        long dateMs;
        Uri uri;   // MediaStore (Android 10+)
        File file; // файл (Android 9- или запись, которую не удалось экспортировать)

        String locationLabel() {
            if (uri != null) return "Загрузки/" + FOLDER;
            return file != null ? file.getParent() : "";
        }
    }

    static String mimeFor(String name) {
        return name.toLowerCase().endsWith(".mp4") ? "video/mp4" : "audio/wav";
    }

    /** Папка для временных файлов записи (внутри приложения). */
    static File privateDir(Context ctx) {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        File dir = new File(base, FOLDER);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    @SuppressWarnings("deprecation")
    private static File legacyPublicDir(Context ctx) {
        if (Build.VERSION.SDK_INT >= 29) return null;
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER);
        return (dir.isDirectory() || dir.mkdirs()) ? dir : null;
    }

    /** Переносит готовую запись в общедоступную папку. При неудаче запись остаётся в privateDir. */
    static Item export(Context ctx, File tmp) {
        String mime = mimeFor(tmp.getName());
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = ctx.getContentResolver();
            Uri uri = null;
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, tmp.getName());
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER);
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) throw new IllegalStateException("MediaStore insert failed");
                try (InputStream in = new FileInputStream(tmp); OutputStream out = cr.openOutputStream(uri)) {
                    if (out == null) throw new IllegalStateException("openOutputStream failed");
                    copy(in, out);
                }
                v.clear();
                v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(uri, v, null, null);
                Item item = new Item();
                item.name = tmp.getName();
                item.mime = mime;
                item.size = tmp.length();
                item.dateMs = System.currentTimeMillis();
                item.uri = uri;
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return item;
            } catch (Throwable t) {
                DcrLog.e("export to MediaStore", t);
                if (uri != null) {
                    try { cr.delete(uri, null, null); } catch (Throwable ignored) { }
                }
            }
        } else {
            File pub = legacyPublicDir(ctx);
            if (pub != null) {
                File dst = new File(pub, tmp.getName());
                try {
                    if (!tmp.renameTo(dst)) {
                        try (InputStream in = new FileInputStream(tmp); OutputStream out = new FileOutputStream(dst)) {
                            copy(in, out);
                        }
                        //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                    }
                    return fromFile(dst);
                } catch (Throwable t) {
                    DcrLog.e("export to Downloads", t);
                }
            }
        }
        return fromFile(tmp);
    }

    private static Item fromFile(File f) {
        Item item = new Item();
        item.name = f.getName();
        item.mime = mimeFor(f.getName());
        item.size = f.length();
        item.dateMs = f.lastModified();
        item.file = f;
        return item;
    }

    private static void copy(InputStream in, OutputStream out) throws java.io.IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    private static boolean isRecordingName(String name) {
        String n = name.toLowerCase();
        return n.endsWith(".wav") || n.endsWith(".mp4");
    }

    static List<Item> list(Context ctx, String activeFileName) {
        List<Item> items = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 29) {
            String[] proj = {
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_ADDED,
                    MediaStore.MediaColumns.MIME_TYPE,
            };
            String sel = MediaStore.MediaColumns.RELATIVE_PATH + "=?";
            String[] args = {Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + "/"};
            try (Cursor c = ctx.getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, args, null)) {
                while (c != null && c.moveToNext()) {
                    Item it = new Item();
                    it.name = c.getString(1);
                    if (it.name == null || !isRecordingName(it.name)) continue;
                    it.size = c.getLong(2);
                    it.dateMs = c.getLong(3) * 1000L;
                    it.mime = c.getString(4) != null ? c.getString(4) : mimeFor(it.name);
                    it.uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0));
                    items.add(it);
                }
            } catch (Throwable t) {
                DcrLog.e("list MediaStore", t);
            }
        } else {
            File pub = legacyPublicDir(ctx);
            if (pub != null) addFiles(items, pub, null);
        }
        addFiles(items, privateDir(ctx), activeFileName);
        Collections.sort(items, (a, b) -> Long.compare(b.dateMs, a.dateMs));
        return items;
    }

    private static void addFiles(List<Item> items, File dir, String skipName) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (!f.isFile() || !isRecordingName(f.getName())) continue;
            if (skipName != null && skipName.equals(f.getName())) continue;
            items.add(fromFile(f));
        }
    }

    static boolean delete(Context ctx, Item item) {
        try {
            if (item.uri != null) return ctx.getContentResolver().delete(item.uri, null, null) > 0;
            return item.file != null && item.file.delete();
        } catch (Throwable t) {
            DcrLog.e("delete", t);
            return false;
        }
    }

    private static Uri shareUri(Item item) {
        if (item.uri != null) return item.uri;
        // file:// без FileProvider: отключаем FileUriExposedException-проверку StrictMode.
        StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().build());
        return Uri.fromFile(item.file);
    }

    static Intent shareIntent(Item item) {
        Uri uri = shareUri(item);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(item.mime);
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(ClipData.newRawUri(item.name, uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent chooser = Intent.createChooser(send, "Поделиться записью");
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return chooser;
    }

    static Intent openIntent(Item item) {
        Uri uri = shareUri(item);
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(uri, item.mime);
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return Intent.createChooser(view, "Открыть запись");
    }
}

package com.dcr.hook;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Библиотека саундпада, как в iOS: папки (звук может лежать в нескольких, удаление папки звуки не трогает),
 * свои громкость / повтор / выравнивание / избранное у каждого звука, недавние, общая громкость.
 * Все методы — из главного потока.
 */
final class DcrSounds {
    private DcrSounds() {}

    static final String PANEL_FOLDER = "sp_folder", DOT_FOLDER = "sp_dot_folder";
    private static final int MAX_NAME = 40;

    static final class Folder {
        String id, name;
        final List<String> sounds = new ArrayList<>();
    }

    private static List<Folder> folders;
    private static JSONObject settings;

    private static Context app() { return DcrPrefs.app(); }

    /* ================================ настройки звука ================================ */

    private static JSONObject all() {
        if (settings == null) {
            try {
                settings = new JSONObject(DcrPrefs.string("sp_settings", "{}"));
            } catch (Throwable t) {
                settings = new JSONObject();
            }
            // избранное из прошлых версий
            String old = DcrPrefs.string("sp_favs", "");
            if (!old.isEmpty()) {
                for (String n : old.split("\n")) if (!n.isEmpty()) put(n, "fav", true);
                DcrPrefs.putString("sp_favs", "");
                save();
            }
        }
        return settings;
    }

    private static void put(String name, String key, Object v) {
        try {
            JSONObject o = settings.optJSONObject(name);
            if (o == null) settings.put(name, o = new JSONObject());
            o.put(key, v);
        } catch (Throwable t) {
            DcrLog.e("sound set", t);
        }
    }

    private static void save() {
        DcrPrefs.putString("sp_settings", settings.toString());
    }

    private static JSONObject of(String name) {
        JSONObject o = all().optJSONObject(name);
        return o != null ? o : new JSONObject();
    }

    static float gain(String name) { return (float) Math.max(0, Math.min(4, of(name).optDouble("gain", 1))); }
    static boolean loop(String name) { return of(name).optBoolean("loop", false); }
    static boolean fav(String name) { return of(name).optBoolean("fav", false); }
    static boolean norm(String name) { return of(name).optBoolean("norm", true); }

    static void set(String name, String key, Object v) {
        all();
        put(name, key, v);
        save();
        changed();
    }

    static int master() { return Math.round(DcrAudioHook.getSoundpadVolume() * 100); }

    static void setMaster(int percent, boolean done) {
        DcrAudioHook.setSoundpadVolume(percent / 100f);
        if (done) DcrPrefs.saveSoundpadVolume(percent);
    }

    /* ================================ папки ================================ */

    static List<Folder> folders() {
        if (folders == null) {
            folders = new ArrayList<>();
            try {
                JSONArray a = new JSONArray(DcrPrefs.string("sp_folders", "[]"));
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    Folder f = new Folder();
                    f.id = o.getString("id");
                    f.name = o.getString("name");
                    JSONArray s = o.optJSONArray("sounds");
                    if (s != null) for (int k = 0; k < s.length(); k++) f.sounds.add(s.getString(k));
                    folders.add(f);
                }
            } catch (Throwable t) {
                DcrLog.e("sound folders", t);
            }
        }
        return folders;
    }

    private static void saveFolders() {
        JSONArray a = new JSONArray();
        try {
            for (Folder f : folders()) {
                a.put(new JSONObject().put("id", f.id).put("name", f.name).put("sounds", new JSONArray(f.sounds)));
            }
        } catch (Throwable t) {
            DcrLog.e("sound folders", t);
        }
        DcrPrefs.putString("sp_folders", a.toString());
        changed();
    }

    static Folder folder(String id) {
        if (id == null || id.isEmpty()) return null;
        for (Folder f : folders()) if (f.id.equals(id)) return f;
        return null;
    }

    static String clean(String raw) {
        String t = raw == null ? "" : raw.trim();
        return t.length() > MAX_NAME ? t.substring(0, MAX_NAME) : t;
    }

    static String createFolder(String raw) {
        String n = clean(raw);
        if (n.isEmpty()) return null;
        Folder f = new Folder();
        f.id = UUID.randomUUID().toString();
        f.name = n;
        folders().add(f);
        saveFolders();
        return f.id;
    }

    static void renameFolder(String id, String raw) {
        Folder f = folder(id);
        String n = clean(raw);
        if (f == null || n.isEmpty()) return;
        f.name = n;
        saveFolders();
    }

    static void deleteFolder(String id) {
        Folder f = folder(id);
        if (f == null) return;
        folders().remove(f);
        for (String k : new String[]{PANEL_FOLDER, DOT_FOLDER}) if (id.equals(DcrPrefs.string(k, ""))) DcrPrefs.putString(k, "");
        saveFolders();
    }

    static void setInFolder(String id, String sound, boolean inside) {
        Folder f = folder(id);
        if (f == null) return;
        f.sounds.remove(sound);
        if (inside) f.sounds.add(sound);
        saveFolders();
    }

    /** Выбранная папка (null — «Все»). */
    static String selected(String key) {
        String id = DcrPrefs.string(key, "");
        return folder(id) != null ? id : null;
    }

    static void select(String key, String id) {
        DcrPrefs.putString(key, id == null ? "" : id);
        changed();
    }

    static int count(Folder f) {
        int n = 0;
        File dir = DcrOverlay.soundpadDir(app());
        for (String s : f.sounds) if (new File(dir, s).isFile()) n++;
        return n;
    }

    /* ================================ звуки ================================ */

    static String title(File f) {
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    /** Звуки папки (null — все): сначала ★, потом по алфавиту. */
    static List<File> list(String folderId) {
        List<File> out = DcrOverlay.listClips(app());
        Folder f = folder(folderId);
        if (f != null) {
            Set<String> in = new HashSet<>(f.sounds);
            out.removeIf(x -> !in.contains(x.getName()));
        }
        out.sort((a, b) -> {
            boolean fa = fav(a.getName()), fb = fav(b.getName());
            return fa != fb ? (fa ? -1 : 1) : title(a).compareToIgnoreCase(title(b));
        });
        return out;
    }

    /** Для «точки»: все ★, потом недавние, до 14. */
    static List<File> quick() {
        List<File> out = new ArrayList<>();
        for (File f : list(null)) if (fav(f.getName())) out.add(f);
        File dir = DcrOverlay.soundpadDir(app());
        for (String n : recent()) {
            if (out.size() >= 14) break;
            File f = new File(dir, n);
            if (f.isFile() && !out.contains(f)) out.add(f);
        }
        return out;
    }

    private static List<String> recent() {
        List<String> r = new ArrayList<>();
        for (String s : DcrPrefs.string("sp_recent", "").split("\n")) if (!s.isEmpty()) r.add(s);
        return r;
    }

    static void play(File f, java.util.function.Consumer<String> onError) {
        String name = f.getName();
        List<String> r = recent();
        r.remove(name);
        r.add(0, name);
        while (r.size() > 8) r.remove(r.size() - 1);
        DcrPrefs.putString("sp_recent", String.join("\n", r));
        float gain = gain(name);
        boolean norm = norm(name), loop = loop(name);
        new Thread(() -> {
            String err = null;
            try {
                DcrAudioHook.playSoundpadFile(f, gain, norm, loop);
            } catch (Throwable t) {
                DcrLog.e("soundpad", t);
                err = t.getMessage() != null ? t.getMessage() : "Неподдерживаемый формат";
            }
            String e = err;
            DcrSheet.main.post(() -> {
                changed();
                if (e != null && onError != null) onError.accept(e);
            });
        }, "dcr-soundpad").start();
    }

    /** Тап по звуку: играет — остановить, молчит — включить. */
    static void toggle(File f, java.util.function.Consumer<String> onError) {
        if (f.getName().equals(DcrAudioHook.soundpadName())) stop();
        else play(f, onError);
    }

    static void stop() {
        DcrAudioHook.stopSoundpad();
        changed();
    }

    /** Переименовывает файл и переносит за ним настройки, папки и недавние. */
    static File rename(File f, String raw) {
        String t = raw == null ? "" : raw.trim().replaceAll("[\\\\/:*?\"<>|\\n]", "-");
        if (t.isEmpty()) return f;
        String old = f.getName();
        int dot = old.lastIndexOf('.');
        String ext = dot > 0 ? old.substring(dot) : "";
        File dst = new File(f.getParentFile(), t + ext);
        if (dst.getName().equals(old)) return f;
        for (int i = 2; dst.exists() && i < 1000; i++) dst = new File(f.getParentFile(), t + " " + i + ext);
        if (!f.renameTo(dst)) return f;
        String n = dst.getName();
        JSONObject o = all().optJSONObject(old);
        if (o != null) {
            try {
                settings.put(n, o);
            } catch (Throwable ignored) {
                // останутся настройки по умолчанию
            }
            settings.remove(old);
            save();
        }
        List<String> r = recent();
        if (r.contains(old)) {
            r.set(r.indexOf(old), n);
            DcrPrefs.putString("sp_recent", String.join("\n", r));
        }
        for (Folder x : folders()) {
            int i = x.sounds.indexOf(old);
            if (i >= 0) x.sounds.set(i, n);
        }
        saveFolders();
        return dst;
    }

    static void delete(File f) {
        if (f.getName().equals(DcrAudioHook.soundpadName())) DcrAudioHook.stopSoundpad();
        //noinspection ResultOfMethodCallIgnored
        f.delete();
        all().remove(f.getName());
        save();
        List<String> r = recent();
        if (r.remove(f.getName())) DcrPrefs.putString("sp_recent", String.join("\n", r));
        for (Folder x : folders()) x.sounds.remove(f.getName());
        saveFolders();
    }

    static String summary(File f) {
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        StringBuilder s = new StringBuilder(dot > 0 ? n.substring(dot + 1).toUpperCase(Locale.ROOT) : "ЗВУК");
        s.append(" · ").append(Math.round(gain(n) * 100)).append('%');
        if (loop(n)) s.append(" · по кругу");
        if (fav(n)) s.append(" · ★ на панели");
        return s.toString();
    }

    static void changed() {
        DcrSheet.onSoundsChanged();
        DcrSoundDot.refresh();
    }
}

package com.dcr.hook;

import org.json.JSONObject;

/**
 * Своя активность в профиле: «Играет в …», «Слушает …», «Смотрит …», «Стримит …», «Соревнуется в …»
 * (порт DCRActivity iOS-версии). Добавляется к каждому обновлению статуса, которое шлёт Discord,
 * поэтому не слетает и не стирает обычный статус.
 */
final class DcrActivity {
    private DcrActivity() {}

    static final int PLAYING = 0, STREAMING = 1, LISTENING = 2, WATCHING = 3, COMPETING = 5;
    static final int[] TYPES = {PLAYING, LISTENING, WATCHING, STREAMING, COMPETING};
    static final String[] TYPE_NAMES = {"Играет", "Слушает", "Смотрит", "Стримит", "Турнир"};

    static boolean enabled() { return DcrPrefs.bool("act_on", false); }
    static int type() { return (int) DcrPrefs.longVal("act_type", PLAYING); }
    static String name() { return DcrPrefs.string("act_name", ""); }
    static String details() { return DcrPrefs.string("act_details", ""); }
    static String state() { return DcrPrefs.string("act_state", ""); }
    static String url() { return DcrPrefs.string("act_url", ""); }
    static boolean timer() { return DcrPrefs.bool("act_timer", true); }
    static long startedAt() { return DcrPrefs.longVal("act_started", 0); }

    static String verb(int type) {
        switch (type) {
            case STREAMING: return "Стримит";
            case LISTENING: return "Слушает";
            case WATCHING: return "Смотрит";
            case COMPETING: return "Соревнуется в";
            default: return "Играет в";
        }
    }

    static String summary() {
        if (!enabled()) return null;
        return verb(type()) + " " + name();
    }

    private static String trim(String s, int max) {
        s = s == null ? "" : s.trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** Сохраняет и сразу отправляет. Возвращает короткий итог для пользователя. */
    static String apply(int type, String name, String details, String state, String url, boolean timer) {
        String n = trim(name, 128);
        if (n.length() < 2) return "Название — минимум 2 символа.";
        String u = trim(url, 512);
        if (type == STREAMING && !(u.contains("twitch.tv/") || u.contains("youtube.com/") || u.contains("youtu.be/"))) {
            return "Для «Стримит» нужна ссылка на Twitch или YouTube.";
        }
        boolean same = enabled() && type == type() && n.equals(name());
        DcrPrefs.putBool("act_on", true);
        DcrPrefs.putLong("act_type", type);
        DcrPrefs.putString("act_name", n);
        DcrPrefs.putString("act_details", trim(details, 128));
        DcrPrefs.putString("act_state", trim(state, 128));
        DcrPrefs.putString("act_url", u);
        DcrPrefs.putBool("act_timer", timer);
        if (!same || startedAt() <= 0) DcrPrefs.putLong("act_started", System.currentTimeMillis());
        return send();
    }

    static String turnOff() {
        DcrPrefs.putBool("act_on", false);
        return send();
    }

    private static String send() {
        if (DcrGateway.resendPresence()) {
            return enabled() ? "Готово — другие увидят через пару секунд." : "Активность убрана.";
        }
        return "Discord ещё не подключился. Активность появится сама после входа.";
    }

    /** То, что уходит в gateway, или null. */
    static JSONObject wire() {
        if (!enabled()) return null;
        try {
            JSONObject a = new JSONObject();
            a.put("name", name());
            a.put("type", type());
            if (!details().isEmpty()) a.put("details", details());
            if (!state().isEmpty()) a.put("state", state());
            if (type() == STREAMING && !url().isEmpty()) a.put("url", url());
            if (timer() && startedAt() > 0) a.put("timestamps", new JSONObject().put("start", startedAt()));
            a.put("created_at", System.currentTimeMillis());
            return a;
        } catch (Throwable e) {
            return null;
        }
    }

    /** Заготовки: {раздел, {тип, название, строка 2, строка 3, ссылка}}. */
    static final Object[][] PRESETS = {
            {"Игры", new String[][]{
                    g("Minecraft"), g("Roblox"), g("Counter-Strike 2"), g("Dota 2"), g("Grand Theft Auto V"),
                    g("BLACK RUSSIA"), g("VALORANT"), g("Fortnite"), g("Brawl Stars"), g("Standoff 2"),
                    g("PUBG MOBILE"), g("Genshin Impact"), g("Rust"), g("Apex Legends"), g("League of Legends"),
                    g("Among Us"), g("Terraria"), g("Clash Royale")}},
            {"Музыка", new String[][]{
                    m("Spotify"), m("Яндекс Музыка"), m("VK Музыка"), m("SoundCloud"), m("Apple Music"), m("YouTube Music")}},
            {"Видео", new String[][]{
                    w("YouTube", "Название видео"), w("Twitch", "Название стрима"), w("Netflix", "Сериал"),
                    w("Кинопоиск", "Фильм"), w("TikTok", ""), w("Rutube", "Название видео"), w("Аниме", "Название · серия 1")}},
            {"Сайты и приложения", new String[][]{
                    g("ChatGPT"), g("Telegram"), w("Pinterest", ""), w("Reddit", ""), g("Visual Studio Code"),
                    g("Photoshop"), w("Википедия", "")}},
            {"Стрим и турнир", new String[][]{
                    {String.valueOf(STREAMING), "Twitch", "Название стрима", "", "https://twitch.tv/"},
                    {String.valueOf(STREAMING), "YouTube", "Название стрима", "", "https://youtube.com/watch?v="},
                    {String.valueOf(COMPETING), "турнире", "", "", ""}}},
    };

    private static String[] g(String name) {
        return new String[]{String.valueOf(PLAYING), name, "", "", ""};
    }

    private static String[] m(String name) {
        return new String[]{String.valueOf(LISTENING), name, "Название трека", "Исполнитель", ""};
    }

    private static String[] w(String name, String details) {
        return new String[]{String.valueOf(WATCHING), name, details, "", ""};
    }
}

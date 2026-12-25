package com.dcr.hook;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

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

    static String image() { return DcrPrefs.string("act_image", ""); }
    static String appId() { return DcrPrefs.string("act_app", ""); }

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
    static String apply(int type, String name, String details, String state, String url, boolean timer,
                        String image, String appId) {
        String n = trim(name, 128);
        if (n.length() < 2) return "Название — минимум 2 символа.";
        String u = trim(url, 512);
        if (!u.isEmpty() && !u.startsWith("http")) u = "https://" + u;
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
        String link = trim(image, 4096);
        if (!link.isEmpty() && !link.startsWith("mp:")) link = DcrPicLink.clean(link);
        DcrPrefs.putString("act_image", link);
        tries = 0;
        DcrPrefs.putString("act_app", trim(appId, 24).replaceAll("[^0-9]", ""));
        if (!same || startedAt() <= 0) DcrPrefs.putLong("act_started", System.currentTimeMillis());
        String msg = send();
        if (!resolved()) resolveImage();
        return msg;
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
            if (!details().isEmpty()) a.put("details", atLeast2(details()));
            if (!state().isEmpty()) a.put("state", atLeast2(state()));
            if (type() == STREAMING && !url().isEmpty()) a.put("url", url());
            if (timer() && startedAt() > 0) a.put("timestamps", new JSONObject().put("start", startedAt()));
            if (resolved()) {
                if (!DcrPrefs.string("act_res_app", "").isEmpty()) a.put("application_id", DcrPrefs.string("act_res_app", ""));
                String large = DcrPrefs.string("act_res_large", "");
                if (!large.isEmpty()) a.put("assets", new JSONObject().put("large_image", large).put("large_text", name()));
            }
            a.put("created_at", System.currentTimeMillis());
            return a;
        } catch (Throwable e) {
            return null;
        }
    }

    /** Строку из одного символа Discord не показывает. */
    private static String atLeast2(String s) { return s.length() < 2 ? s + "\u2800" : s; }

    /* ------------------------------ картинка ------------------------------ */

    private static int tries;

    /** Кому сообщить итог по картинке (открытый экран «Активность»). */
    static volatile java.util.function.Consumer<String> onImage;

    /** Всё, от чего зависит картинка: готовая годится, пока это не изменилось. */
    private static String imageKey() {
        return "1|" + type() + "|" + name().toLowerCase(Locale.ROOT) + "|" + image() + "|" + appId();
    }

    private static boolean resolved() { return imageKey().equals(DcrPrefs.string("act_res_key", "")); }

    /** После входа: у сохранённой активности картинка могла не успеть подготовиться. */
    static void onReady() {
        if (enabled() && !resolved()) DcrSheet.main.postDelayed(() -> { if (enabled() && !resolved()) resolveImage(); }, 12_000);
    }

    private static boolean isGame(int type) { return type == PLAYING || type == COMPETING; }

    /** Картинка для названия: иконка игры из каталога Discord, иначе логотип сайта из заготовки, иначе null. */
    static void defaultPicture(int type, String name, java.util.function.BiConsumer<String, String> cb) {
        DcrGames.find(isGame(type) ? name : "", (app, icon) -> {
            String[] l = icon == null ? logo(name) : null;
            if (l == null) cb.accept(app, icon);
            else if (l[2].isEmpty()) cb.accept(app, siteIcon(l[1]));
            else DcrGames.storeIcon(l[2], l[3], url -> cb.accept(app, url != null ? url : siteIcon(l[1])));
        });
    }

    /** Находит приложение и превращает ссылку в картинку, которую Discord показывает всем. */
    private static void resolveImage() {
        String key = imageKey(), own = image(), userApp = appId();
        if (!own.isEmpty() && !own.startsWith("mp:")) {
            // сначала убеждаемся, что по ссылке картинка: иначе в профиле висел бы пустой квадрат
            DcrGames.check(own, p -> {
                if (!key.equals(imageKey())) return;
                String bad = p.problem != null ? p.problem
                        : p.url.length() > 256 ? "ссылка длиннее 256 символов, Discord такую не берёт" : null;
                if (bad != null) {
                    DcrPrefs.putString("act_image", "");        // плохая ссылка не остаётся до следующего запуска
                    say("Картинка не подошла: " + bad + ". Пока стоит обычная.");
                    if (!resolved()) resolveImage();
                } else {
                    DcrGames.any(any -> upload(key, userApp, userApp.isEmpty() ? any : userApp, p.url, true));
                }
            });
            return;
        }
        defaultPicture(type(), name(), (gameApp, gamePic) -> {
            String app = !userApp.isEmpty() ? userApp : gameApp;
            String pic = own.startsWith("mp:") ? own : gamePic;
            if (pic == null) {
                finish(key, app, null, app != null ? null
                        : "Своей картинки у «" + name() + "» в Discord нет — вставь ссылку на любую.");
            } else if (pic.startsWith("mp:")) {
                finish(key, app, pic, "Картинка добавлена.");
            } else {
                DcrGames.any(any -> upload(key, app, app != null ? app : any, pic, false));
            }
        });
    }

    private static void upload(String key, String app, String via, String pic, boolean own) {
        if (via == null) {
            again(key, app, "Не загрузился список игр Discord, пробую ещё раз сам.", "Не загрузился список игр Discord — проверь интернет.");
            return;
        }
        if (!DcrRest.ready()) {
            DcrRest.whenReady(() -> { if (enabled() && key.equals(imageKey())) resolveImage(); });
            partial(key, app, "Картинка появится сама, как только Discord догрузится.");
            return;
        }
        String body = "{\"urls\":[" + JSONObject.quote(pic) + "]}";
        DcrRest.post("v9/applications/" + via + "/external-assets", body, (status, text) -> {
            String path = null;
            try {
                if (status >= 200 && status < 300) path = new JSONArray(text).getJSONObject(0).optString("external_asset_path", null);
            } catch (Throwable ignored) {
                // не JSON — ниже скажем, что не вышло
            }
            if (!key.equals(imageKey())) return;
            if (path != null && !path.isEmpty()) {
                finish(key, app, "mp:" + path, own ? "Картинка добавлена." : "Картинка подставлена сама.");
            } else if (status <= 0 || status == 429 || status >= 500) {
                again(key, app, "Discord пока не ответил про картинку, пробую ещё раз сам.", "Discord не отвечает — картинка не поставилась.");
            } else {
                partial(key, app, "Discord не принял картинку (код " + status + "). Возьми другую ссылку.");
            }
        });
    }

    /** Временная неудача: ещё две попытки, потом честный отказ. */
    private static void again(String key, String app, String note, String last) {
        boolean more = ++tries < 3;
        partial(key, app, more ? note : last);
        if (more) DcrSheet.main.postDelayed(() -> { if (enabled() && key.equals(imageKey())) resolveImage(); }, 8_000L * tries);
    }

    private static void say(String note) {
        java.util.function.Consumer<String> l = onImage;
        if (l != null) l.accept(note);
    }

    /** Картинки нет, но игра известна: Discord сам покажет её иконку по номеру приложения; потом попробуем ещё. */
    private static void partial(String key, String app, String note) {
        finish(app != null && image().isEmpty() ? key : null, app, null, app != null && image().isEmpty() ? null : note);
    }

    private static void finish(String key, String app, String large, String note) {
        if (key != null && key.equals(imageKey())) {
            DcrPrefs.putString("act_res_app", app == null ? "" : app);
            DcrPrefs.putString("act_res_large", large == null ? "" : large);
            DcrPrefs.putString("act_res_key", key);
            if (enabled()) DcrGateway.resendPresence();
        }
        DcrLog.i("активность: картинка " + (large != null ? "готова" : app != null ? "по номеру игры" : "не готова"));
        if (note != null) say(note);
    }

    /* ------------------------- защита от обрывов ------------------------- */

    private static long sentAt;
    private static int drops;

    static void sent() { sentAt = android.os.SystemClock.elapsedRealtime(); }

    /** Discord закрыл соединение. Трижды подряд сразу после нашей активности — значит, она ему не нравится. */
    static void socketClosed(int code) {
        if (!enabled() || sentAt == 0 || code != 4001 && code != 4002) return;
        if (android.os.SystemClock.elapsedRealtime() - sentAt > 4000) { drops = 0; return; }
        sentAt = 0;
        if (++drops < 3) return;
        drops = 0;
        DcrPrefs.putBool("act_on", false);
        DcrLog.i("активность: выключена, Discord рвёт соединение");
        DcrBanner.show(DcrUi.IconView.GAMEPAD, DcrUi.YELLOW, "Активность выключена", "Discord её не принял и обрывал связь");
    }

    /** Заготовки без своей иконки в каталоге Discord: {название, сайт, запрос в App Store, страна}. */
    private static final String[][] LOGOS = {
            {"minecraft", "minecraft.net", "Minecraft", "us"}, {"roblox", "roblox.com", "Roblox", "us"},
            {"fortnite", "fortnite.com", "Fortnite", "us"}, {"brawl stars", "brawlstars.com", "Brawl Stars", "us"},
            {"clash royale", "clashroyale.com", "Clash Royale", "us"}, {"standoff 2", "standoff2.com", "Standoff 2", "us"},
            {"black russia", "blackrussia.online", "Black Russia", "ru"}, {"pubg mobile", "pubgmobile.com", "PUBG MOBILE", "us"},
            {"genshin impact", "genshin.hoyoverse.com", "Genshin Impact", "us"},
            {"spotify", "spotify.com", "Spotify", "us"}, {"яндекс музыка", "music.yandex.ru", "Яндекс Музыка", "ru"},
            {"vk музыка", "vk.com", "VK Музыка", "ru"}, {"soundcloud", "soundcloud.com", "SoundCloud", "us"},
            {"apple music", "music.apple.com", "Apple Music", "us"}, {"youtube music", "music.youtube.com", "YouTube Music", "us"},
            {"youtube", "youtube.com", "YouTube", "us"}, {"twitch", "twitch.tv", "Twitch", "us"},
            {"netflix", "netflix.com", "Netflix", "us"}, {"кинопоиск", "kinopoisk.ru", "Кинопоиск", "ru"},
            {"tiktok", "tiktok.com", "TikTok", "us"}, {"rutube", "rutube.ru", "RUTUBE", "ru"},
            {"аниме", "crunchyroll.com", "Crunchyroll", "us"}, {"chatgpt", "chatgpt.com", "ChatGPT", "us"},
            {"telegram", "telegram.org", "Telegram", "us"}, {"pinterest", "pinterest.com", "Pinterest", "us"},
            {"reddit", "reddit.com", "Reddit", "us"}, {"visual studio code", "code.visualstudio.com", "", ""},
            {"photoshop", "adobe.com", "Adobe Photoshop", "us"}, {"википедия", "wikipedia.org", "Wikipedia", "us"}};

    private static String[] logo(String name) {
        String n = name.trim().toLowerCase(Locale.ROOT);
        for (String[] s : LOGOS) if (s[0].equals(n)) return s;
        return null;
    }

    private static String siteIcon(String domain) {
        return "https://t2.gstatic.com/faviconV2?client=SOCIAL&type=FAVICON&fallback_opts=TYPE,SIZE,URL&url=https://"
                + domain + "&size=256";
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

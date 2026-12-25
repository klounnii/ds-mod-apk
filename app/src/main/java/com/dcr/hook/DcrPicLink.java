package com.dcr.hook;

import java.net.URL;
import java.net.URLDecoder;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Разбор вставленной ссылки: убрать лишнее, достать адрес картинки из поиска или со страницы сайта. */
final class DcrPicLink {
    private DcrPicLink() {}

    private static final Pattern URL_IN_TEXT = Pattern.compile("https?://[^\\s<>\"'\u00ab\u00bb]+");
    private static final Pattern META = Pattern.compile("<(?:meta|link)\\b[^>]{0,2000}>", Pattern.CASE_INSENSITIVE);
    private static final Pattern VALUE = Pattern.compile("\\b(?:content|href)\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)')", Pattern.CASE_INSENSITIVE);
    private static final String[] KINDS = {"og:image:secure_url", "og:image", "twitter:image", "image_src"};

    /** Первая ссылка в скопированном тексте или null. */
    static String find(String text) {
        if (text == null) return null;
        Matcher m = URL_IN_TEXT.matcher(text.length() > 8192 ? text.substring(0, 8192) : text);
        return m.find() ? m.group() : null;
    }

    static String clean(String link) {
        String u = link == null ? "" : link.trim();
        if (u.startsWith("//")) u = "https:" + u;
        else if (u.startsWith("http://")) u = "https://" + u.substring(7);
        else if (!u.contains("://") && u.indexOf('.') > 0 && u.indexOf(' ') < 0) u = "https://" + u;
        String low = u.toLowerCase(Locale.ROOT);
        // «Скопировать ссылку» в поиске картинок даёт страницу поиска, адрес картинки — внутри
        if (low.contains("google.") && low.contains("/imgres")) u = param(u, "imgurl", u);
        else if (low.contains("yandex.") && low.contains("/images")) u = param(u, "img_url", u);
        else if (low.contains("bing.com/images")) u = param(u, "mediaurl", u);
        if (u.startsWith("http://")) u = "https://" + u.substring(7);
        // вложения Discord: подпись нужна, размеры и формат — нет (ссылка длиннее 256 символов не принимается)
        if (u.startsWith("https://media.discordapp.net/attachments/") || u.startsWith("https://cdn.discordapp.com/attachments/")) {
            int q = u.indexOf('?');
            String base = (q < 0 ? u : u.substring(0, q)).replace("https://media.discordapp.net/", "https://cdn.discordapp.com/");
            StringBuilder b = new StringBuilder();
            for (String k : new String[]{"ex", "is", "hm"}) {
                String v = param(u, k, null);
                if (v != null) b.append(b.length() == 0 ? '?' : '&').append(k).append('=').append(v);
            }
            u = base + b;
        }
        int hash = u.indexOf('#');
        return hash > 0 ? u.substring(0, hash) : u;
    }

    private static String param(String url, String key, String def) {
        int q = url.indexOf('?');
        if (q < 0) return def;
        for (String p : url.substring(q + 1).split("[&#]")) {
            if (!p.startsWith(key + "=")) continue;
            try {
                String v = URLDecoder.decode(p.substring(key.length() + 1), "UTF-8");
                return v.isEmpty() ? def : v;
            } catch (Exception e) {
                return def;
            }
        }
        return def;
    }

    /** Обложка страницы (то, что видно в превью ссылки) или null. */
    static String cover(String html, String pageUrl) {
        for (String kind : KINDS) {
            Matcher m = META.matcher(html);
            while (m.find()) {
                String tag = m.group(), low = tag.toLowerCase(Locale.ROOT);
                if (!low.contains("\"" + kind + "\"") && !low.contains("'" + kind + "'")) continue;
                Matcher v = VALUE.matcher(tag);
                if (!v.find()) continue;
                String u = (v.group(1) != null ? v.group(1) : v.group(2)).replace("&amp;", "&").trim();
                try {
                    return clean(new URL(new URL(pageUrl), u).toString());
                } catch (Exception ignored) {
                    // битый адрес — смотрим дальше
                }
            }
        }
        return null;
    }
}

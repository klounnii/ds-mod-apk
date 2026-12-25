package com.dcr.hook;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Копия того, что Discord и так получает по gateway (порт DCRGatewayTap / DCRChatKeeper iOS-версии).
 *
 * <p>На Android Discord распаковывает поток (zstd-stream) у себя в Java и отдаёт JSON в React Native
 * через {@code WebSocketModule.sendEvent("websocketMessage", {data})}. Этот метод не обфусцирован,
 * поэтому здесь читаем события и можем подменить их до того, как их увидит Discord — пересжимать
 * ничего не нужно. Исходящие (вход, статус) идут через {@code WebSocketModule.send} и
 * {@code FastConnectModule.prepareIdentify}.</p>
 *
 * <ul>
 *   <li>удалённые и изменённые сообщения (лог + пометки прямо в чате);</li>
 *   <li>скрытые каналы и кто сидит в закрытых войсах;</li>
 *   <li>кто в твоём войсе и с чего сидит (ПК / телефон / браузер);</li>
 *   <li>своя активность в профиле.</li>
 * </ul>
 */
final class DcrGateway {
    private DcrGateway() {}

    static final int PLATFORM_UNKNOWN = 0, PLATFORM_DESKTOP = 1, PLATFORM_MOBILE = 2, PLATFORM_WEB = 3;
    static final int KIND_DELETED = 0, KIND_EDITED = 1;

    private static final long PERM_ADMIN = 1L << 3;
    private static final long PERM_VIEW = 1L << 10;
    private static final long PERM_SEND = 1L << 11;
    private static final long PERM_HISTORY = 1L << 16;
    private static final long PERM_CONNECT = 1L << 20;
    static final String LOCK = "🔒 ";
    private static final int MAX_CACHED = 30000;
    private static final int MAX_SAVED = 20000;
    private static final int MAX_LOG = 1500;

    private static final Object lock = new Object();
    private static Handler worker;
    private static Context app;
    private static volatile boolean installed;
    private static volatile String hookError;
    private static volatile int hookedMethods;

    // ---- состояние (под lock) ----
    private static String selfId;
    private static final Map<String, String> userNames = new HashMap<>();
    private static final Map<String, String> nicks = new HashMap<>();
    private static final Map<String, String> avatars = new HashMap<>();   // uid или gid|uid -> хэш картинки
    private static final Map<String, JSONObject> presence = new HashMap<>();
    private static final Map<String, Guild> guilds = new HashMap<>();
    private static final Map<String, JSONObject> channels = new HashMap<>();
    private static final Map<String, JSONObject> voiceStates = new HashMap<>();
    private static final LinkedHashMap<String, Msg> messages = new LinkedHashMap<>(1024, 0.75f, false);
    private static final List<LogEntry> log = new ArrayList<>();
    private static final LinkedHashMap<String, List<String>> editHistory = new LinkedHashMap<>();
    private static boolean cacheDirty, logDirty;

    // ---- статистика ----
    private static volatile long events, frames, rewrittenDeletes, rewrittenEdits, outgoingPatched, revealed, restPages, restRestored;
    private static volatile boolean sawReady, identifyPatched;
    private static volatile String lastEvent = "";
    private static final Map<String, Integer> eventCounts = new HashMap<>();

    // ---- сокет для своих отправок ----
    private static volatile Object wsModule;
    private static volatile double gwSocketId = -1;
    private static Method wsSend;
    private static JSONObject lastPresence;

    private static final List<Runnable> listeners = new ArrayList<>();
    private static final Handler mainH = new Handler(android.os.Looper.getMainLooper());
    private static boolean notifyPending;

    static final class Guild {
        String name, owner;
        Map<String, Long> roles = new HashMap<>();
        Set<String> myRoles;
    }

    static final class Msg {
        String channel, guild, author, authorId, content, authorJson;
        List<String> attachments;
        long flags;
    }

    static final class LogEntry {
        String id, author, place;
        int kind;
        long updated;
        final List<String> versions = new ArrayList<>();
        final List<Long> versionTimes = new ArrayList<>();
        List<String> attachments;
    }

    static final class HiddenChannel {
        String id, name, topic, category;
        boolean voice;
        List<String> voiceUsers = new ArrayList<>();
    }

    static final class HiddenGuild {
        String name;
        boolean approximate;
        List<HiddenChannel> channels = new ArrayList<>();
    }

    static final class VoiceMember {
        String id, name, avatarUrl;
        boolean me, selfMute, selfDeaf, serverMute, serverDeaf, video, streaming;
        int platform;
    }

    static final class VoiceRoom {
        String channelName, guildName, channelId, guildId;
        List<VoiceMember> members = new ArrayList<>();
    }

    /* ================================ установка ================================ */

    static void install(ClassLoader cl) {
        if (installed) return;
        installed = true;
        HandlerThread t = new HandlerThread("dcr-gateway");
        t.start();
        worker = new Handler(t.getLooper());
        try {
            Class<?> wsm = Class.forName("com.facebook.react.modules.websocket.WebSocketModule", false, cl);
            Class<?> readable = Class.forName("com.facebook.react.bridge.ReadableMap", false, cl);
            Class<?> writable = Class.forName("com.facebook.react.bridge.WritableMap", false, cl);
            final Method getString = readable.getMethod("getString", String.class);
            final Method hasKey = readable.getMethod("hasKey", String.class);
            final Method getDouble = readable.getMethod("getDouble", String.class);
            final Method putString = writable.getMethod("putString", String.class, String.class);
            hookedMethods += XposedBridge.hookAllMethods(wsm, "sendEvent", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args.length < 2 || p.args[1] == null) return;
                        Object params = p.args[1];
                        if ("websocketClosed".equals(p.args[0])) {
                            if ((Boolean) hasKey.invoke(params, "id") && (Boolean) hasKey.invoke(params, "code")
                                    && (Double) getDouble.invoke(params, "id") == gwSocketId) {
                                DcrActivity.socketClosed(((Double) getDouble.invoke(params, "code")).intValue());
                            }
                            return;
                        }
                        if (!"websocketMessage".equals(p.args[0])) return;
                        if (!ctxHooked) hookModuleContext(p.thisObject);
                        if (!(Boolean) hasKey.invoke(params, "data")) return;
                        Object data = getString.invoke(params, "data");
                        if (!(data instanceof String)) return;
                        String s = (String) data;
                        if (s.length() < 10 || s.charAt(0) != '{') return;
                        double id = (Boolean) hasKey.invoke(params, "id") ? (Double) getDouble.invoke(params, "id") : -1;
                        String out = onIncoming(p.thisObject, id, s);
                        if (out != null) putString.invoke(params, "data", out);
                    } catch (Throwable e) {
                        DcrLog.e("gw in", e);
                    }
                }
            }).size();
            hookedMethods += XposedBridge.hookAllMethods(wsm, "send", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        if (p.args.length < 2 || !(p.args[0] instanceof String)) return;
                        if (wsModule == null) wsModule = p.thisObject;
                        String out = onOutgoing((String) p.args[0]);
                        if (out != null) p.args[0] = out;
                        if (p.args[1] instanceof Double && ((String) p.args[0]).contains("\"op\":")) {
                            // главный gateway — тот, по которому уходят heartbeat/identify
                            String s = (String) p.args[0];
                            if (s.startsWith("{\"op\":1,") || s.contains("\"op\":2") || s.contains("\"op\":3")) {
                                gwSocketId = (Double) p.args[1];
                                wsModule = p.thisObject;
                            }
                        }
                    } catch (Throwable e) {
                        DcrLog.e("gw out", e);
                    }
                }
            }).size();
            for (Method m : wsm.getDeclaredMethods()) {
                if (m.getName().equals("send") && m.getParameterTypes().length == 2
                        && m.getParameterTypes()[0] == String.class && m.getParameterTypes()[1] == double.class) {
                    m.setAccessible(true);
                    wsSend = m;
                }
            }
        } catch (Throwable e) {
            hookError = "WebSocketModule: " + e;
            DcrLog.e("gw hook", e);
        }
        // История каналов приходит в JS событием didReceiveNetworkData.
        try {
            hookContextClass(Class.forName("com.facebook.react.bridge.ReactContext", false, cl));
        } catch (Throwable e) {
            DcrLog.e("gw react ctx", e);
        }
        // Вход (identify) Discord шлёт сам из нативного FastConnect — правим его до отправки.
        try {
            Class<?> fc = Class.forName("com.discord.fast_connect.FastConnectModule", false, cl);
            hookedMethods += XposedBridge.hookAllMethods(fc, "prepareIdentify", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    for (int i = 0; i < p.args.length; i++) {
                        if (!(p.args[i] instanceof String)) continue;
                        String s = (String) p.args[i];
                        if (!s.startsWith("{") || !s.contains("properties")) continue;
                        try {
                            String out = onOutgoing(s);
                            if (out != null) p.args[i] = out;
                        } catch (Throwable e) {
                            DcrLog.e("gw identify", e);
                        }
                    }
                }
            }).size();
            // guild_versions FastConnect подмешивает уже при отправке: ловим сам сокет OkHttp.
            hookedMethods += XposedBridge.hookAllMethods(fc, "sendIdentify", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (p.args.length > 0 && p.args[0] != null) hookSocketClass(p.args[0].getClass());
                }
            }).size();
        } catch (Throwable e) {
            DcrLog.i("FastConnect нет: " + e.getClass().getSimpleName());
        }
        DcrLog.i("gateway: перехват " + hookedMethods + " методов" + (hookError != null ? " · " + hookError : ""));
    }

    private static volatile boolean ctxHooked;

    private static void hookModuleContext(Object module) {
        ctxHooked = true;
        try {
            for (Class<?> k = module.getClass(); k != null; k = k.getSuperclass()) {
                for (Method m : k.getDeclaredMethods()) {
                    if (m.getParameterTypes().length == 0 && m.getName().equals("getReactApplicationContext")) {
                        m.setAccessible(true);
                        Object ctx = m.invoke(module);
                        if (ctx != null) hookContextClass(ctx.getClass());
                        return;
                    }
                }
            }
        } catch (Throwable e) {
            DcrLog.e("gw ctx", e);
        }
    }

    private static final Set<Class<?>> hookedSockets = new HashSet<>();

    /** OkHttp обфусцирован: находим send(String) у реального класса сокета по сигнатуре. */
    private static void hookSocketClass(Class<?> c) {
        synchronized (hookedSockets) {
            if (!hookedSockets.add(c)) return;
        }
        try {
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 1 && pt[0] == String.class && m.getReturnType() == boolean.class
                        && !java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            try {
                                String s = (String) p.args[0];
                                if (s == null || !s.startsWith("{") || !s.contains("\"op\":2")) return;
                                String out = onOutgoing(s);
                                if (out != null) p.args[0] = out;
                            } catch (Throwable e) {
                                DcrLog.e("gw sock", e);
                            }
                        }
                    });
                    hookedMethods++;
                }
            }
        } catch (Throwable e) {
            DcrLog.e("gw sock hook", e);
        }
    }

    static void init(Context ctx) {
        if (app != null) return;
        app = ctx.getApplicationContext();
        if (worker == null) {
            HandlerThread t = new HandlerThread("dcr-gateway");
            t.start();
            worker = new Handler(t.getLooper());
        }
        worker.post(() -> {
            loadLog();
            loadCache();
        });
        worker.postDelayed(DcrGateway::saveTick, 30_000);
    }

    /* ================================ настройки ================================ */

    static boolean loggingEnabled() { return DcrPrefs.bool("msg_log", true); }
    static void setLoggingEnabled(boolean v) { DcrPrefs.putBool("msg_log", v); }
    static boolean keeperEnabled() { return DcrPrefs.bool("chat_keeper", true); }
    static void setKeeperEnabled(boolean v) { DcrPrefs.putBool("chat_keeper", v); }
    static boolean hiddenInList() { return DcrPrefs.bool("hidden_in_list", true); }
    static void setHiddenInList(boolean v) { DcrPrefs.putBool("hidden_in_list", v); }
    static boolean badgesEnabled() { return DcrPrefs.bool("badges", true); }
    static void setBadgesEnabled(boolean v) { DcrPrefs.putBool("badges", v); }

    /* ================================ входящие ================================ */

    private static String fastT(String s) {
        int i = s.indexOf("\"t\":\"");
        if (i < 0 || i > 64) {
            // порядок полей бывает разным: ищем в начале и в конце
            i = s.lastIndexOf("\"t\":\"");
            if (i < 0) return null;
        }
        int st = i + 5;
        int e = s.indexOf('"', st);
        return e > st && e - st < 48 ? s.substring(st, e) : null;
    }

    /** Возвращает новый JSON, если событие нужно подменить, иначе null. Поток OkHttp. */
    static String onIncoming(Object module, double socketId, String s) {
        frames++;
        String t = fastT(s);
        if (t == null) {
            if (s.contains("\"op\":10") && s.contains("heartbeat_interval")) {
                wsModule = module;
                gwSocketId = socketId;
            }
            return null;
        }
        events++;
        lastEvent = t;
        synchronized (eventCounts) {
            Integer n = eventCounts.get(t);
            eventCounts.put(t, n == null ? 1 : n + 1);
        }
        if (t.equals("READY") || t.equals("RESUMED")) {
            wsModule = module;
            gwSocketId = socketId;
        }
        if (t.startsWith("MESSAGE_")) {
            if (!t.equals("MESSAGE_CREATE") && !t.equals("MESSAGE_UPDATE")
                    && !t.equals("MESSAGE_DELETE") && !t.equals("MESSAGE_DELETE_BULK")) return null;
            if (!loggingEnabled() && !keeperEnabled()) return null;
            try {
                JSONObject root = new JSONObject(s);
                JSONObject d = root.optJSONObject("d");
                if (d == null) return null;
                return handleMessageEvent(root, t, d);
            } catch (Throwable e) {
                DcrLog.e("gw msg", e);
                return null;
            }
        }
        if (!isInteresting(t)) return null;
        if (hiddenInList() && (t.equals("READY") || t.equals("GUILD_CREATE") || t.equals("CHANNEL_CREATE")
                || t.equals("CHANNEL_UPDATE"))) {
            try {
                JSONObject root = new JSONObject(s);
                JSONObject d = root.optJSONObject("d");
                if (d == null) return null;
                handleEvent(t, d);
                int n = revealHidden(t, d);
                if (n > 0) {
                    revealed += n;
                    return root.toString();
                }
            } catch (Throwable e) {
                DcrLog.e("gw reveal " + t, e);
            }
            return null;
        }
        final String payload = s;
        worker.post(() -> {
            try {
                JSONObject root = new JSONObject(payload);
                JSONObject d = root.optJSONObject("d");
                if (d != null) handleEvent(t, d);
            } catch (Throwable e) {
                DcrLog.e("gw " + t, e);
            }
        });
        return null;
    }

    private static boolean isInteresting(String t) {
        switch (t) {
            case "READY": case "READY_SUPPLEMENTAL": case "PRESENCE_UPDATE": case "GUILD_CREATE": case "GUILD_UPDATE":
            case "GUILD_ROLE_CREATE": case "GUILD_ROLE_UPDATE": case "GUILD_ROLE_DELETE": case "GUILD_MEMBER_UPDATE":
            case "GUILD_MEMBERS_CHUNK": case "GUILD_MEMBER_LIST_UPDATE": case "CHANNEL_CREATE": case "CHANNEL_UPDATE":
            case "CHANNEL_DELETE": case "VOICE_STATE_UPDATE": case "CALL_CREATE": case "CALL_UPDATE":
                return true;
            default:
                return false;
        }
    }

    private static String str(Object o) {
        if (o == null || o == JSONObject.NULL) return null;
        String s = String.valueOf(o);
        return s.isEmpty() ? null : s;
    }

    private static long u64(Object o) {
        String s = str(o);
        if (s == null) return 0;
        try {
            return Long.parseUnsignedLong(s);
        } catch (Throwable e) {
            try {
                return (long) Double.parseDouble(s);
            } catch (Throwable e2) {
                return 0;
            }
        }
    }

    private static String userName(JSONObject u) {
        if (u == null) return null;
        String g = str(u.opt("global_name"));
        if (g != null) return g;
        return str(u.opt("username"));
    }

    private static void rememberUser(JSONObject u) {
        if (u == null) return;
        String id = str(u.opt("id"));
        String n = userName(u);
        if (id != null && n != null) userNames.put(id, n);
        if (id != null && u.has("avatar")) avatars.put(id, str(u.opt("avatar")));
    }

    private static void rememberPresence(JSONObject p) {
        JSONObject u = p.optJSONObject("user");
        String uid = u != null ? str(u.opt("id")) : str(p.opt("user_id"));
        if (uid == null) return;
        JSONObject cs = p.optJSONObject("client_status");
        if (cs != null) presence.put(uid, cs);
        else if ("offline".equals(str(p.opt("status")))) presence.put(uid, new JSONObject());
    }

    private static Guild guildFor(String gid) {
        Guild g = guilds.get(gid);
        if (g == null) {
            g = new Guild();
            guilds.put(gid, g);
        }
        return g;
    }

    private static void ingestChannel(JSONObject c, String gid) {
        String cid = str(c.opt("id"));
        if (cid == null) return;
        try {
            if (gid != null) c.put("guild_id", gid);
        } catch (Throwable ignored) {
            // не важно
        }
        channels.put(cid, c);
    }

    private static void ingestMember(JSONObject m, String gid) {
        JSONObject u = m.optJSONObject("user");
        if (u != null) rememberUser(u);
        String uid = u != null ? str(u.opt("id")) : str(m.opt("user_id"));
        if (uid != null && gid != null) {
            String nick = str(m.opt("nick"));
            if (nick != null) nicks.put(gid + "|" + uid, nick);
            else if (m.has("nick")) nicks.remove(gid + "|" + uid);
            if (m.has("avatar")) {
                String a = str(m.opt("avatar"));
                if (a != null) avatars.put(gid + "|" + uid, a);
                else avatars.remove(gid + "|" + uid);
            }
        }
        JSONObject pres = m.optJSONObject("presence");
        if (pres != null && uid != null) {
            try {
                pres.put("user_id", uid);
            } catch (Throwable ignored) {
                // ок
            }
            rememberPresence(pres);
        }
        if (uid != null && uid.equals(selfId) && gid != null) {
            Set<String> roles = new HashSet<>();
            JSONArray ra = m.optJSONArray("roles");
            if (ra != null) for (int i = 0; i < ra.length(); i++) roles.add(ra.optString(i));
            guildFor(gid).myRoles = roles;
        }
    }

    private static void ingestVoiceState(JSONObject vs, String gid) {
        String uid = str(vs.opt("user_id"));
        String g = str(vs.opt("guild_id"));
        if (g == null) g = gid;
        if (uid != null) {
            String cid = str(vs.opt("channel_id"));
            if (cid != null) {
                try {
                    if (g != null) vs.put("guild_id", g);
                } catch (Throwable ignored) {
                    // ок
                }
                voiceStates.put(uid, vs);
            } else {
                voiceStates.remove(uid);
            }
        }
        JSONObject member = vs.optJSONObject("member");
        if (member != null && g != null) ingestMember(member, g);
    }

    private static void ingestRoles(Guild g, JSONArray roles, boolean replace) {
        if (roles == null) return;
        if (replace) g.roles = new HashMap<>();
        for (int i = 0; i < roles.length(); i++) {
            JSONObject r = roles.optJSONObject(i);
            if (r == null) continue;
            String rid = str(r.opt("id"));
            if (rid != null) g.roles.put(rid, u64(r.opt("permissions")));
        }
    }

    private static void ingestGuild(JSONObject gd) {
        String gid = str(gd.opt("id"));
        if (gid == null) return;
        JSONObject props = gd.optJSONObject("properties");
        Guild g = guildFor(gid);
        String name = str(gd.opt("name"));
        if (name == null && props != null) name = str(props.opt("name"));
        if (name != null) g.name = name;
        String owner = str(gd.opt("owner_id"));
        if (owner == null && props != null) owner = str(props.opt("owner_id"));
        if (owner != null) g.owner = owner;
        ingestRoles(g, gd.optJSONArray("roles"), true);
        JSONArray chs = gd.optJSONArray("channels");
        if (chs != null) for (int i = 0; i < chs.length(); i++) {
            JSONObject c = chs.optJSONObject(i);
            if (c != null) ingestChannel(c, gid);
        }
        JSONObject pu = gd.optJSONObject("partial_updates");
        if (pu != null) {
            JSONArray pc = pu.optJSONArray("channels");
            if (pc != null) for (int i = 0; i < pc.length(); i++) {
                JSONObject c = pc.optJSONObject(i);
                if (c != null) ingestChannel(c, gid);
            }
            JSONArray del = pu.optJSONArray("deleted_channel_ids");
            if (del != null) for (int i = 0; i < del.length(); i++) channels.remove(del.optString(i));
            ingestRoles(g, pu.optJSONArray("roles"), false);
            JSONArray dr = pu.optJSONArray("deleted_role_ids");
            if (dr != null) for (int i = 0; i < dr.length(); i++) g.roles.remove(dr.optString(i));
        }
        JSONArray pres = gd.optJSONArray("presences");
        if (pres != null) for (int i = 0; i < pres.length(); i++) {
            JSONObject p = pres.optJSONObject(i);
            if (p != null) rememberPresence(p);
        }
        JSONArray mem = gd.optJSONArray("members");
        if (mem != null) for (int i = 0; i < mem.length(); i++) {
            JSONObject m = mem.optJSONObject(i);
            if (m != null) ingestMember(m, gid);
        }
        ingestVoiceStates(gd.optJSONArray("voice_states"), gid);
    }

    private static void ingestVoiceStates(JSONArray states, String gid) {
        if (states == null) return;
        // все, кто был в войсах этого сервера, заменяются свежим списком
        Iterator<Map.Entry<String, JSONObject>> it = voiceStates.entrySet().iterator();
        while (it.hasNext()) {
            if (gid.equals(str(it.next().getValue().opt("guild_id")))) it.remove();
        }
        for (int i = 0; i < states.length(); i++) {
            JSONObject vs = states.optJSONObject(i);
            if (vs != null) ingestVoiceState(vs, gid);
        }
    }

    /** Поток dcr-gateway. */
    private static void handleEvent(String t, JSONObject d) {
        synchronized (lock) {
            switch (t) {
                case "READY": {
                    sawReady = true;
                    JSONObject user = d.optJSONObject("user");
                    if (user != null) {
                        selfId = str(user.opt("id"));
                        rememberUser(user);
                    }
                    JSONArray users = d.optJSONArray("users");
                    if (users != null) for (int i = 0; i < users.length(); i++) rememberUser(users.optJSONObject(i));
                    JSONArray rel = d.optJSONArray("relationships");
                    if (rel != null) for (int i = 0; i < rel.length(); i++) {
                        JSONObject r = rel.optJSONObject(i);
                        if (r != null) rememberUser(r.optJSONObject("user"));
                    }
                    JSONArray pres = d.optJSONArray("presences");
                    if (pres != null) for (int i = 0; i < pres.length(); i++) {
                        JSONObject p = pres.optJSONObject(i);
                        if (p != null) rememberPresence(p);
                    }
                    JSONArray gs = d.optJSONArray("guilds");
                    JSONArray merged = d.optJSONArray("merged_members");
                    if (gs != null) for (int i = 0; i < gs.length(); i++) {
                        JSONObject gd = gs.optJSONObject(i);
                        if (gd == null) continue;
                        ingestGuild(gd);
                        String gid = str(gd.opt("id"));
                        JSONArray mm = merged != null ? merged.optJSONArray(i) : null;
                        if (mm != null && gid != null) for (int k = 0; k < mm.length(); k++) {
                            JSONObject m = mm.optJSONObject(k);
                            if (m != null) ingestMember(m, gid);
                        }
                    }
                    JSONArray pcs = d.optJSONArray("private_channels");
                    if (pcs != null) for (int i = 0; i < pcs.length(); i++) {
                        JSONObject c = pcs.optJSONObject(i);
                        if (c == null) continue;
                        List<String> names = new ArrayList<>();
                        JSONArray rec = c.optJSONArray("recipients");
                        if (rec != null) for (int k = 0; k < rec.length(); k++) {
                            JSONObject u = rec.optJSONObject(k);
                            rememberUser(u);
                            String n = userName(u);
                            if (n != null) names.add(n);
                        }
                        JSONArray rids = c.optJSONArray("recipient_ids");
                        if (rids != null) for (int k = 0; k < rids.length(); k++) {
                            String n = userNames.get(rids.optString(k));
                            if (n != null) names.add(n);
                        }
                        try {
                            if (str(c.opt("name")) == null && !names.isEmpty()) c.put("name", android.text.TextUtils.join(", ", names));
                            c.put("dm", true);
                        } catch (Throwable ignored) {
                            // ок
                        }
                        String cid = str(c.opt("id"));
                        if (cid != null) channels.put(cid, c);
                    }
                    if (DcrActivity.enabled()) worker.postDelayed(DcrGateway::resendPresence, 2000);
                    DcrActivity.onReady();
                    break;
                }
                case "READY_SUPPLEMENTAL": {
                    JSONArray gs = d.optJSONArray("guilds");
                    JSONObject mp = d.optJSONObject("merged_presences");
                    JSONArray pg = mp != null ? mp.optJSONArray("guilds") : null;
                    JSONArray merged = d.optJSONArray("merged_members");
                    JSONArray fr = mp != null ? mp.optJSONArray("friends") : null;
                    if (fr != null) for (int i = 0; i < fr.length(); i++) {
                        JSONObject p = fr.optJSONObject(i);
                        if (p != null) rememberPresence(p);
                    }
                    if (gs != null) for (int i = 0; i < gs.length(); i++) {
                        JSONObject gd = gs.optJSONObject(i);
                        String gid = gd != null ? str(gd.opt("id")) : null;
                        if (gid == null) continue;
                        ingestVoiceStates(gd.optJSONArray("voice_states"), gid);
                        JSONArray pp = pg != null ? pg.optJSONArray(i) : null;
                        if (pp != null) for (int k = 0; k < pp.length(); k++) {
                            JSONObject p = pp.optJSONObject(k);
                            if (p != null) rememberPresence(p);
                        }
                        JSONArray mm = merged != null ? merged.optJSONArray(i) : null;
                        if (mm != null) for (int k = 0; k < mm.length(); k++) {
                            JSONObject m = mm.optJSONObject(k);
                            if (m != null) ingestMember(m, gid);
                        }
                    }
                    break;
                }
                case "PRESENCE_UPDATE": {
                    rememberPresence(d);
                    JSONObject u = d.optJSONObject("user");
                    if (u != null && userName(u) != null) rememberUser(u);
                    break;
                }
                case "GUILD_MEMBER_LIST_UPDATE": {
                    String gid = str(d.opt("guild_id"));
                    JSONArray ops = d.optJSONArray("ops");
                    if (ops != null && gid != null) for (int i = 0; i < ops.length(); i++) {
                        JSONObject op = ops.optJSONObject(i);
                        if (op == null) continue;
                        JSONArray items = op.optJSONArray("items");
                        List<JSONObject> all = new ArrayList<>();
                        if (items != null) for (int k = 0; k < items.length(); k++) {
                            JSONObject it = items.optJSONObject(k);
                            if (it != null) all.add(it);
                        }
                        JSONObject one = op.optJSONObject("item");
                        if (one != null) all.add(one);
                        for (JSONObject it : all) {
                            JSONObject m = it.optJSONObject("member");
                            if (m != null) ingestMember(m, gid);
                        }
                    }
                    break;
                }
                case "GUILD_MEMBERS_CHUNK": {
                    String gid = str(d.opt("guild_id"));
                    JSONArray mem = d.optJSONArray("members");
                    if (mem != null && gid != null) for (int i = 0; i < mem.length(); i++) {
                        JSONObject m = mem.optJSONObject(i);
                        if (m != null) ingestMember(m, gid);
                    }
                    JSONArray pres = d.optJSONArray("presences");
                    if (pres != null) for (int i = 0; i < pres.length(); i++) {
                        JSONObject p = pres.optJSONObject(i);
                        if (p != null) rememberPresence(p);
                    }
                    break;
                }
                case "CALL_CREATE":
                case "CALL_UPDATE": {
                    JSONArray vs = d.optJSONArray("voice_states");
                    if (vs != null) for (int i = 0; i < vs.length(); i++) {
                        JSONObject v = vs.optJSONObject(i);
                        if (v != null) ingestVoiceState(v, null);
                    }
                    break;
                }
                case "GUILD_CREATE":
                case "GUILD_UPDATE":
                    ingestGuild(d);
                    break;
                case "GUILD_ROLE_CREATE":
                case "GUILD_ROLE_UPDATE":
                case "GUILD_ROLE_DELETE": {
                    String gid = str(d.opt("guild_id"));
                    if (gid == null) break;
                    Guild g = guildFor(gid);
                    if (t.equals("GUILD_ROLE_DELETE")) {
                        String rid = str(d.opt("role_id"));
                        if (rid != null) g.roles.remove(rid);
                    } else {
                        JSONObject r = d.optJSONObject("role");
                        if (r != null && str(r.opt("id")) != null) g.roles.put(str(r.opt("id")), u64(r.opt("permissions")));
                    }
                    break;
                }
                case "GUILD_MEMBER_UPDATE": {
                    String gid = str(d.opt("guild_id"));
                    if (gid != null) ingestMember(d, gid);
                    break;
                }
                case "CHANNEL_CREATE":
                case "CHANNEL_UPDATE":
                    ingestChannel(d, str(d.opt("guild_id")));
                    break;
                case "CHANNEL_DELETE": {
                    String cid = str(d.opt("id"));
                    if (cid != null) channels.remove(cid);
                    break;
                }
                case "VOICE_STATE_UPDATE":
                    ingestVoiceState(d, null);
                    break;
                default:
                    break;
            }
        }
        scheduleNotify();
    }

    /* ================================ сообщения ================================ */

    private static List<String> attachments(JSONObject msg) {
        JSONArray a = msg.optJSONArray("attachments");
        if (a == null || a.length() == 0) return null;
        List<String> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            String u = o != null ? str(o.opt("url")) : null;
            if (u != null) out.add(u);
        }
        return out.isEmpty() ? null : out;
    }

    private static boolean selfAuthor(Msg m) { return m.authorId != null && m.authorId.equals(selfId); }

    private static void cacheMessage(JSONObject msg) { cacheMessage(msg, false); }

    /** live — сообщение пришло только что (а не история канала): его вложения качаем сразу. */
    private static void cacheMessage(JSONObject msg, boolean live) {
        String mid = str(msg.opt("id"));
        if (mid == null) return;
        JSONObject author = msg.optJSONObject("author");
        if (author != null) rememberUser(author);
        Msg m = new Msg();
        m.channel = str(msg.opt("channel_id"));
        m.guild = str(msg.opt("guild_id"));
        String n = userName(author);
        m.author = n != null ? n : "?";
        m.authorId = author != null ? str(author.opt("id")) : null;
        m.content = msg.optString("content", "");
        if (author != null) {
            try {
                JSONObject a = new JSONObject();
                for (String k : new String[]{"id", "username", "global_name", "avatar", "discriminator", "bot"}) {
                    if (author.has(k)) a.put(k, author.get(k));
                }
                m.authorJson = a.toString();
            } catch (Throwable ignored) {
                // без аватарки
            }
        }
        m.attachments = attachments(msg);
        m.flags = msg.optLong("flags", 0);
        if (m.attachments != null && live && !selfAuthor(m)) {
            List<Long> sizes = new ArrayList<>();
            JSONArray at = msg.optJSONArray("attachments");
            for (int i = 0; at != null && i < at.length(); i++) {
                JSONObject o = at.optJSONObject(i);
                if (o != null && str(o.opt("url")) != null) sizes.add(o.optLong("size", 0));
            }
            DcrMediaKeep.prefetch(mid, m.attachments, sizes, m.guild != null);
        }
        messages.remove(mid);
        messages.put(mid, m);
        if (messages.size() > MAX_CACHED) {
            Iterator<String> it = messages.keySet().iterator();
            for (int i = 0; i < 3000 && it.hasNext(); i++) {
                it.next();
                it.remove();
            }
        }
        cacheDirty = true;
    }

    private static String placeFor(String cid, String gid) {
        JSONObject c = cid != null ? channels.get(cid) : null;
        if (c != null && c.optBoolean("dm")) {
            String n = str(c.opt("name"));
            return n != null ? "ЛС · " + n : "Личные сообщения";
        }
        String g = gid != null ? gid : (c != null ? str(c.opt("guild_id")) : null);
        Guild gg = g != null ? guilds.get(g) : null;
        String gname = gg != null ? gg.name : null;
        String cname = c != null ? str(c.opt("name")) : null;
        if (gname != null && cname != null) return gname + " · #" + cname;
        if (cname != null) return "#" + cname;
        if (gname != null) return gname;
        return g != null ? "Сервер" : "Личные сообщения";
    }

    private static LogEntry entryFor(String mid) {
        for (LogEntry e : log) if (e.id.equals(mid)) return e;
        return null;
    }

    private static void toTop(LogEntry e) {
        log.remove(e);
        log.add(0, e);
        while (log.size() > MAX_LOG) log.remove(log.size() - 1);
        logDirty = true;
    }

    private static LogEntry newEntry(String mid, Msg cached) {
        LogEntry e = new LogEntry();
        e.id = mid;
        e.author = cached != null ? cached.author : "?";
        e.place = cached != null ? placeFor(cached.channel, cached.guild) : "?";
        e.versions.add(cached != null ? cached.content : "");
        e.versionTimes.add(System.currentTimeMillis());
        e.attachments = cached != null ? cached.attachments : null;
        e.kind = KIND_EDITED;
        return e;
    }

    /** Вложения удалённого сообщения остаются на телефоне, лог показывает их файлы. */
    private static void keepMedia(String mid, LogEntry e) {
        DcrMediaKeep.keep(mid, e.attachments, files -> {
            synchronized (lock) {
                e.attachments = files;
                logDirty = true;
            }
            scheduleNotify();
        });
    }

    static boolean deleteBanners() { return DcrPrefs.bool("delete_banner", true); }
    static void setDeleteBanners(boolean v) { DcrPrefs.putBool("delete_banner", v); }

    private static long lastDeleteBanner;
    private static int deleteBurst;

    /** Плашка «X удалил сообщение»; пачка удалений подряд — одной плашкой со счётчиком. */
    private static void deleted(Msg m) {
        if (!deleteBanners() || DcrOverlay.resumedActivity() == null || DcrSheet.isOpen()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        boolean burst = now - lastDeleteBanner < 3000;
        lastDeleteBanner = now;
        if (burst) {
            DcrBanner.show(DcrUi.IconView.TRASH, DcrUi.RED, "Удалено ещё " + ++deleteBurst, "Всё лежит в «Удалённые и изменённые»");
            return;
        }
        deleteBurst = 0;
        String t = m.content == null || m.content.isEmpty() ? m.attachments != null ? "📎 вложение" : "(без текста)" : m.content;
        if (t.length() > 140) t = t.substring(0, 140) + "…";
        DcrBanner.show(DcrUi.IconView.TRASH, DcrUi.RED, m.author + " удалил сообщение", t.replace('\n', ' ') + "\n" + placeFor(m.channel, m.guild));
    }

    private static String flat(String s, int max) {
        String t = s.replace("\r", "").replace("\n", " / ").trim();
        if (t.length() > max) t = t.substring(0, max) + "…";
        return t.isEmpty() ? "(пусто)" : t;
    }

    /** Поток OkHttp, синхронно: чтобы успеть подменить событие. */
    private static String handleMessageEvent(JSONObject root, String t, JSONObject d) throws Exception {
        boolean logOn = loggingEnabled();
        String out = null;
        synchronized (lock) {
            switch (t) {
                case "MESSAGE_CREATE":
                    cacheMessage(d, true);
                    break;
                case "MESSAGE_UPDATE": {
                    String mid = str(d.opt("id"));
                    String content = d.has("content") ? d.optString("content", null) : null;
                    Object edited = d.opt("edited_timestamp");
                    if (mid == null || content == null || edited == null || edited == JSONObject.NULL) break;
                    Msg cached = messages.get(mid);
                    if (cached == null) {
                        cacheMessage(d);
                        break;
                    }
                    if (cached.content.equals(content)) break;
                    boolean mine = cached.authorId != null && cached.authorId.equals(selfId);
                    if (logOn) {
                        LogEntry e = entryFor(mid);
                        if (e == null) e = newEntry(mid, cached);
                        e.versions.add(content);
                        e.versionTimes.add(System.currentTimeMillis());
                        e.updated = System.currentTimeMillis();
                        toTop(e);
                    }
                    if (keeperEnabled() && !mine) {
                        List<String> h = editHistory.get(mid);
                        if (h == null) {
                            h = new ArrayList<>();
                            editHistory.put(mid, h);
                            if (editHistory.size() > 3000) {
                                Iterator<String> it = editHistory.keySet().iterator();
                                for (int i = 0; i < 500 && it.hasNext(); i++) {
                                    it.next();
                                    it.remove();
                                }
                            }
                        }
                        if (h.isEmpty() || !h.get(h.size() - 1).equals(cached.content)) h.add(cached.content);
                        while (h.size() > 8) h.remove(0);
                        StringBuilder c = new StringBuilder(content);
                        for (String old : h) c.append("\n-# ✏️ было: ").append(flat(old, 300));
                        d.put("content", c.toString());
                        rewrittenEdits++;
                        out = root.toString();
                    }
                    cached.content = content;
                    cacheDirty = true;
                    break;
                }
                case "MESSAGE_DELETE": {
                    String mid = str(d.opt("id"));
                    if (mid == null) break;
                    Msg cached = messages.get(mid);
                    boolean mine = cached != null && cached.authorId != null && cached.authorId.equals(selfId);
                    if (logOn && cached != null) {
                        LogEntry e = entryFor(mid);
                        if (e == null) e = newEntry(mid, cached);
                        e.kind = KIND_DELETED;
                        e.updated = System.currentTimeMillis();
                        toTop(e);
                        keepMedia(mid, e);
                    }
                    if (cached != null && !mine) deleted(cached);
                    if (keeperEnabled() && cached != null && !mine) {
                        String text = cached.content;
                        String marked = text.isEmpty() ? "-# 🗑️ удалено (было вложение)" : "-# 🗑️ удалено\n" + text;
                        JSONObject nd = new JSONObject();
                        nd.put("id", mid);
                        if (d.has("channel_id")) nd.put("channel_id", d.get("channel_id"));
                        if (d.has("guild_id")) nd.put("guild_id", d.get("guild_id"));
                        nd.put("content", marked);
                        root.put("t", "MESSAGE_UPDATE");
                        root.put("d", nd);
                        rewrittenDeletes++;
                        out = root.toString();
                    } else {
                        messages.remove(mid);
                    }
                    cacheDirty = true;
                    break;
                }
                case "MESSAGE_DELETE_BULK": {
                    JSONArray ids = d.optJSONArray("ids");
                    if (ids != null && logOn) for (int i = 0; i < ids.length(); i++) {
                        String mid = ids.optString(i);
                        Msg cached = messages.get(mid);
                        if (cached == null) continue;
                        LogEntry e = entryFor(mid);
                        if (e == null) e = newEntry(mid, cached);
                        e.kind = KIND_DELETED;
                        e.updated = System.currentTimeMillis();
                        toTop(e);
                        keepMedia(mid, e);
                        if (!selfAuthor(cached)) deleted(cached);
                    }
                    break;
                }
                default:
                    break;
            }
        }
        if (logDirty) scheduleNotify();
        return out;
    }

    /* ================================ исходящие ================================ */

    /** Полные данные серверов, своя активность. null — не менять. */
    static String onOutgoing(String s) throws Exception {
        if (s == null || s.length() < 8 || s.charAt(0) != '{') return null;
        boolean maybeIdentify = s.contains("\"properties\"");
        boolean maybePresence = s.contains("\"op\":3") || s.contains("\"op\": 3");
        if (!maybeIdentify && !maybePresence) return null;
        JSONObject root = new JSONObject(s);
        int op = root.optInt("op", -1);
        if (op == 3 && root.optJSONObject("d") != null) {
            JSONObject d = root.getJSONObject("d");
            boolean changed = rewritePresence(d);
            if (!changed) return null;
            outgoingPatched++;
            return root.toString();
        }
        if (op != 2) return null;
        JSONObject d = root.optJSONObject("d");
        if (d == null) return null;
        JSONObject cs = d.optJSONObject("client_state");
        if (cs != null) {
            if (cs.has("guild_versions")) cs.put("guild_versions", new JSONObject());
            if (cs.has("guild_hashes")) cs.put("guild_hashes", new JSONObject());
        }
        JSONObject pr = d.optJSONObject("presence");
        if (pr != null) rewritePresence(pr);
        identifyPatched = true;
        outgoingPatched++;
        return root.toString();
    }

    /** Запоминает статус Discord и добавляет нашу активность. */
    private static boolean rewritePresence(JSONObject p) throws Exception {
        JSONArray client = p.optJSONArray("activities");
        if (client == null) client = new JSONArray();
        Object since = p.opt("since");
        if (since instanceof String) {
            try {
                p.put("since", Long.parseLong((String) since));
            } catch (Throwable ignored) {
                p.put("since", 0);
            }
        }
        synchronized (lock) {
            JSONObject keep = new JSONObject(p.toString());
            keep.put("activities", client);
            lastPresence = keep;
        }
        JSONObject mine = DcrActivity.wire();
        if (mine == null) return false;
        JSONArray out = new JSONArray();
        for (int i = 0; i < client.length(); i++) {
            JSONObject a = client.optJSONObject(i);
            if (a != null && a.optString("name").equals(mine.optString("name")) && a.optInt("type", -1) == mine.optInt("type")) continue;
            if (a != null && a.optBoolean("dcr")) continue;
            out.put(client.get(i));
        }
        out.put(mine);
        p.put("activities", out);
        DcrActivity.sent();
        return true;
    }

    static boolean connected() {
        return wsModule != null && gwSocketId >= 0 && wsSend != null;
    }

    /** Отправить статус ещё раз (с нашей активностью или без неё). */
    static boolean resendPresence() {
        if (!connected()) return false;
        try {
            JSONObject d;
            synchronized (lock) {
                d = lastPresence != null ? new JSONObject(lastPresence.toString()) : new JSONObject();
            }
            if (str(d.opt("status")) == null) d.put("status", "online");
            if (!d.has("since") || d.isNull("since")) d.put("since", 0);
            if (!d.has("afk")) d.put("afk", false);
            if (d.optJSONArray("activities") == null) d.put("activities", new JSONArray());
            JSONObject root = new JSONObject();
            root.put("op", 3);
            root.put("d", d);
            // уходит через перехваченный send — туда же, где правится статус самого Discord
            wsSend.invoke(wsModule, root.toString(), gwSocketId);
            return true;
        } catch (Throwable e) {
            DcrLog.e("presence", e);
            return false;
        }
    }

    /* ================================ снимки для UI ================================ */

    static int platformOf(JSONObject cs) {
        if (cs == null) return PLATFORM_UNKNOWN;
        if (cs.has("desktop")) return PLATFORM_DESKTOP;
        if (cs.has("mobile")) return PLATFORM_MOBILE;
        if (cs.has("web")) return PLATFORM_WEB;
        return PLATFORM_UNKNOWN;
    }

    static String platformMark(int p) {
        switch (p) {
            case PLATFORM_DESKTOP: return " 🖥";
            case PLATFORM_MOBILE: return " 📱";
            case PLATFORM_WEB: return " 🌐";
            default: return "";
        }
    }

    static String platformName(int p) {
        switch (p) {
            case PLATFORM_DESKTOP: return "ПК";
            case PLATFORM_MOBILE: return "телефон";
            case PLATFORM_WEB: return "браузер";
            default: return "";
        }
    }

    private static int canView(JSONObject c, String gid, Guild g) {
        if (selfId == null) return -1;
        if (selfId.equals(g.owner)) return 1;
        Set<String> mine = g.myRoles != null ? g.myRoles : Collections.<String>emptySet();
        Long ev = g.roles.get(gid);
        long base = ev != null ? ev : 0;
        for (String r : mine) {
            Long v = g.roles.get(r);
            if (v != null) base |= v;
        }
        if ((base & PERM_ADMIN) != 0) return 1;
        long perms = base;
        JSONArray ows = c.optJSONArray("permission_overwrites");
        JSONObject everyone = null, member = null;
        long allow = 0, deny = 0;
        if (ows != null) for (int i = 0; i < ows.length(); i++) {
            JSONObject ow = ows.optJSONObject(i);
            if (ow == null || ow.optBoolean("dcr")) continue;
            String oid = str(ow.opt("id"));
            if (oid == null) continue;
            Object ty = ow.opt("type");
            int type = ty instanceof String ? ("member".equals(ty) ? 1 : 0) : ow.optInt("type", 0);
            if (oid.equals(gid)) everyone = ow;
            else if (type == 1 && oid.equals(selfId)) member = ow;
            else if (type == 0 && mine.contains(oid)) {
                allow |= u64(ow.opt("allow"));
                deny |= u64(ow.opt("deny"));
            }
        }
        if (everyone != null) {
            perms &= ~u64(everyone.opt("deny"));
            perms |= u64(everyone.opt("allow"));
        }
        perms &= ~deny;
        perms |= allow;
        if (member != null) {
            perms &= ~u64(member.opt("deny"));
            perms |= u64(member.opt("allow"));
        }
        return (perms & PERM_VIEW) != 0 ? 1 : 0;
    }

    /* ======================= скрытые каналы прямо в списке ======================= */

    /** Даёт клиенту «видеть» скрытый канал: замок в названии, история/отправка/вход запрещены. */
    private static boolean revealChannel(JSONObject c, String gid) {
        if (c == null || gid == null || selfId == null) return false;
        int type = c.optInt("type", 0);
        if (type == 10 || type == 11 || type == 12) return false;
        Guild g = guilds.get(gid);
        if (g == null || (g.myRoles == null && !selfId.equals(g.owner))) return false;
        if (canView(c, gid, g) != 0) return false;
        try {
            JSONArray ows = c.optJSONArray("permission_overwrites");
            if (ows == null) {
                ows = new JSONArray();
                c.put("permission_overwrites", ows);
            }
            for (int i = 0; i < ows.length(); i++) {
                JSONObject o = ows.optJSONObject(i);
                if (o != null && o.optBoolean("dcr")) return false;
            }
            Object sample = ows.length() > 0 && ows.optJSONObject(0) != null ? ows.optJSONObject(0).opt("type") : null;
            JSONObject ow = new JSONObject();
            ow.put("id", selfId);
            ow.put("type", sample instanceof String ? "member" : (Object) 1);
            ow.put("allow", String.valueOf(PERM_VIEW));
            ow.put("deny", String.valueOf(PERM_SEND | PERM_HISTORY | PERM_CONNECT));
            ow.put("dcr", true);
            ows.put(ow);
            String name = str(c.opt("name"));
            if (name != null && !name.startsWith(LOCK)) c.put("name", LOCK + name);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private static int revealArray(JSONArray chs, String gid) {
        int n = 0;
        if (chs != null) for (int i = 0; i < chs.length(); i++) if (revealChannel(chs.optJSONObject(i), gid)) n++;
        return n;
    }

    private static int revealGuild(JSONObject gd) {
        String gid = str(gd.opt("id"));
        if (gid == null) return 0;
        int n = revealArray(gd.optJSONArray("channels"), gid);
        JSONObject pu = gd.optJSONObject("partial_updates");
        if (pu != null) n += revealArray(pu.optJSONArray("channels"), gid);
        return n;
    }

    /** Поток сокета, сразу после handleEvent: сколько каналов открыто. */
    private static int revealHidden(String t, JSONObject d) {
        synchronized (lock) {
            switch (t) {
                case "READY": {
                    int n = 0;
                    JSONArray gs = d.optJSONArray("guilds");
                    if (gs != null) for (int i = 0; i < gs.length(); i++) {
                        JSONObject gd = gs.optJSONObject(i);
                        if (gd != null) n += revealGuild(gd);
                    }
                    return n;
                }
                case "GUILD_CREATE":
                    return revealGuild(d);
                default:
                    return revealChannel(d, str(d.opt("guild_id"))) ? 1 : 0;
            }
        }
    }

    /* ======================= история канала (REST) ======================= */

    private static final Map<Integer, String> restUrls = Collections.synchronizedMap(new LinkedHashMap<Integer, String>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, String> e) {
            return size() > 200;
        }
    });

    static boolean isMessagesUrl(String url) {
        if (url == null || !url.contains("discord")) return false;
        int q = url.indexOf('?');
        String path = q >= 0 ? url.substring(0, q) : url;
        return path.endsWith("/messages") && path.contains("/channels/");
    }

    private static String channelOfUrl(String url) {
        int q = url.indexOf('?');
        String path = q >= 0 ? url.substring(0, q) : url;
        String[] parts = path.split("/");
        return parts.length >= 2 ? parts[parts.length - 2] : null;
    }

    private static int cmpId(String a, String b) {
        if (a.length() != b.length()) return a.length() < b.length() ? -1 : 1;
        return a.compareTo(b);
    }

    private static String isoFromSnowflake(String id) {
        try {
            long ms = (Long.parseLong(id) >>> 22) + 1420070400000L;
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'+00:00'", Locale.US);
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return f.format(new java.util.Date(ms));
        } catch (Throwable e) {
            return "2015-01-01T00:00:00.000+00:00";
        }
    }

    private static JSONObject ghostMessage(String mid, String cid, Msg m) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", mid);
        o.put("channel_id", cid);
        o.put("type", 0);
        String text = m.content != null ? m.content : "";
        StringBuilder c = new StringBuilder(text.isEmpty() ? "-# 🗑️ удалено (было вложение)" : "-# 🗑️ удалено\n" + text);
        if (m.attachments != null) for (String u : m.attachments) c.append('\n').append(u);
        o.put("content", c.toString());
        JSONObject a = null;
        if (m.authorJson != null && !m.authorJson.isEmpty()) {
            try {
                a = new JSONObject(m.authorJson);
            } catch (Throwable ignored) {
                a = null;
            }
        }
        if (a == null) {
            a = new JSONObject();
            a.put("id", m.authorId != null ? m.authorId : "0");
            a.put("username", m.author != null ? m.author : "?");
            a.put("global_name", m.author != null ? m.author : "?");
            a.put("avatar", JSONObject.NULL);
            a.put("discriminator", "0");
        }
        o.put("author", a);
        o.put("timestamp", isoFromSnowflake(mid));
        o.put("edited_timestamp", JSONObject.NULL);
        o.put("tts", false);
        o.put("mention_everyone", false);
        o.put("mentions", new JSONArray());
        o.put("mention_roles", new JSONArray());
        o.put("attachments", new JSONArray());
        o.put("embeds", new JSONArray());
        o.put("components", new JSONArray());
        o.put("pinned", false);
        o.put("flags", 0);
        return o;
    }

    /**
     * Страница истории канала: запоминаем сообщения (чтобы потом знать текст удалённых),
     * правки «пока тебя не было», и возвращаем в ленту удалённые — с пометкой 🗑️.
     */
    static String onMessagesPage(String url, String data) {
        if (data == null || data.length() < 2 || data.charAt(0) != '[') return null;
        boolean logOn = loggingEnabled(), keep = keeperEnabled();
        if (!logOn && !keep) return null;
        try {
            JSONArray arr = new JSONArray(data);
            String cid = channelOfUrl(url);
            boolean latest = !url.contains("before=") && !url.contains("around=") && !url.contains("after=");
            boolean changed = false;
            restPages++;
            synchronized (lock) {
                String min = null, max = null;
                Set<String> ids = new HashSet<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject msg = arr.optJSONObject(i);
                    String mid = msg != null ? str(msg.opt("id")) : null;
                    if (mid == null) continue;
                    if (cid == null) cid = str(msg.opt("channel_id"));
                    ids.add(mid);
                    if (min == null || cmpId(mid, min) < 0) min = mid;
                    if (max == null || cmpId(mid, max) > 0) max = mid;
                    Msg cached = messages.get(mid);
                    String content = msg.optString("content", "");
                    Object edited = msg.opt("edited_timestamp");
                    boolean wasEdited = edited != null && edited != JSONObject.NULL;
                    if (cached != null && wasEdited && !cached.content.equals(content)
                            && !content.contains("\n-# ✏️ было: ")) {
                        boolean mine = cached.authorId != null && cached.authorId.equals(selfId);
                        if (logOn) {
                            LogEntry e = entryFor(mid);
                            if (e == null) e = newEntry(mid, cached);
                            e.versions.add(content);
                            e.versionTimes.add(System.currentTimeMillis());
                            e.updated = System.currentTimeMillis();
                            toTop(e);
                        }
                        if (!mine) {
                            List<String> h = editHistory.get(mid);
                            if (h == null) {
                                h = new ArrayList<>();
                                editHistory.put(mid, h);
                            }
                            if (h.isEmpty() || !h.get(h.size() - 1).equals(cached.content)) h.add(cached.content);
                        }
                    }
                    cacheMessage(msg);
                    List<String> h = editHistory.get(mid);
                    if (keep && h != null && !h.isEmpty()) {
                        StringBuilder c = new StringBuilder(content);
                        for (String old : h) c.append("\n-# ✏️ было: ").append(flat(old, 300));
                        msg.put("content", c.toString());
                        changed = true;
                    }
                }
                if (keep && cid != null && max != null) {
                    List<JSONObject> ghosts = new ArrayList<>();
                    for (Map.Entry<String, Msg> en : messages.entrySet()) {
                        Msg m = en.getValue();
                        String mid = en.getKey();
                        if (!cid.equals(m.channel) || ids.contains(mid)) continue;
                        if (m.authorId != null && m.authorId.equals(selfId)) continue;
                        boolean inside = cmpId(mid, min) > 0 && cmpId(mid, max) < 0;
                        boolean newer = latest && cmpId(mid, max) > 0;
                        if (!inside && !newer) continue;
                        LogEntry e = entryFor(mid);
                        if (e == null || e.kind != KIND_DELETED) {
                            if (logOn) {
                                if (e == null) e = newEntry(mid, m);
                                e.kind = KIND_DELETED;
                                e.updated = System.currentTimeMillis();
                                toTop(e);
                            }
                        }
                        ghosts.add(ghostMessage(mid, cid, m));
                    }
                    if (!ghosts.isEmpty()) {
                        List<JSONObject> all = new ArrayList<>();
                        for (int i = 0; i < arr.length(); i++) if (arr.optJSONObject(i) != null) all.add(arr.optJSONObject(i));
                        all.addAll(ghosts);
                        Collections.sort(all, (x, y) -> cmpId(x.optString("id"), y.optString("id")) * -1);
                        arr = new JSONArray();
                        for (JSONObject o : all) arr.put(o);
                        restRestored += ghosts.size();
                        changed = true;
                    }
                }
            }
            scheduleNotify();
            return changed ? arr.toString() : null;
        } catch (Throwable e) {
            DcrLog.e("gw rest", e);
            return null;
        }
    }

    private static final ThreadLocal<int[]> emitDepth = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[1];
        }
    };
    private static final Set<Class<?>> hookedContexts = new HashSet<>();
    private static Method raSize, raGetInt, raGetString, raGetType, argsCreateArray;

    /** emitDeviceEvent может быть переопределён в конкретном классе контекста — цепляем и его. */
    static void hookContextClass(Class<?> c) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            synchronized (hookedContexts) {
                if (!hookedContexts.add(k)) continue;
            }
            for (Method m : k.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (!m.getName().equals("emitDeviceEvent") || pt.length != 2 || pt[0] != String.class) continue;
                try {
                    XposedBridge.hookMethod(m, emitHook);
                    hookedMethods++;
                } catch (Throwable e) {
                    DcrLog.e("gw emit hook", e);
                }
            }
        }
    }

    private static final XC_MethodHook emitHook = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam p) {
            int[] depth = emitDepth.get();
            depth[0]++;
            if (depth[0] != 1) return;
            try {
                Object name = p.args[0];
                Object arr = p.args[1];
                if (arr == null || !(name instanceof String)) return;
                String n = (String) name;
                boolean response = n.equals("didReceiveNetworkResponse"), body = n.equals("didReceiveNetworkData");
                if (!response && !body && !n.equals("didCompleteNetworkResponse")) return;
                if (raSize == null) {
                    Class<?> ra = Class.forName("com.facebook.react.bridge.ReadableArray", false, arr.getClass().getClassLoader());
                    raSize = ra.getMethod("size");
                    raGetInt = ra.getMethod("getInt", int.class);
                    raGetString = ra.getMethod("getString", int.class);
                    Class<?> args = Class.forName("com.facebook.react.bridge.Arguments", false, arr.getClass().getClassLoader());
                    argsCreateArray = args.getMethod("createArray");
                }
                if (!raSize.getDeclaringClass().isInstance(arr)) return;
                int size = (Integer) raSize.invoke(arr);
                if (size > 0 && DcrRest.isOurs((Integer) raGetInt.invoke(arr, 0))) {
                    int own = (Integer) raGetInt.invoke(arr, 0);
                    p.setResult(null);
                    DcrRest.onEvent(n, own, response ? raGetInt.invoke(arr, 1) : body ? raGetString.invoke(arr, 1) : null);
                    return;
                }
                if (!response && !body) return;
                if (response) {
                    if (size < 4) return;
                    Object url = raGetString.invoke(arr, 3);
                    if (url instanceof String && isMessagesUrl((String) url)) {
                        restUrls.put((Integer) raGetInt.invoke(arr, 0), (String) url);
                    }
                    return;
                }
                if (size < 2 || restUrls.isEmpty()) return;
                int id = (Integer) raGetInt.invoke(arr, 0);
                String url = restUrls.remove(id);
                if (url == null) return;
                Object data = raGetString.invoke(arr, 1);
                if (!(data instanceof String)) return;
                String out = onMessagesPage(url, (String) data);
                if (out == null) return;
                Object na = argsCreateArray.invoke(null);
                na.getClass().getMethod("pushInt", int.class).invoke(na, id);
                na.getClass().getMethod("pushString", String.class).invoke(na, out);
                p.args[1] = na;
            } catch (Throwable e) {
                DcrLog.e("gw emit", e);
            }
        }

        @Override
        protected void afterHookedMethod(MethodHookParam p) {
            emitDepth.get()[0]--;
        }
    };

    private static String nameOf(String uid, String gid) {
        String n = gid != null ? nicks.get(gid + "|" + uid) : null;
        if (n == null) n = userNames.get(uid);
        return n;
    }

    /** Адрес аватарки (серверная, если есть). Вызывать под lock. */
    private static String avatarOf(String uid, String gid) {
        return DcrAvatars.url(uid, avatars.get(uid), gid, gid != null ? avatars.get(gid + "|" + uid) : null);
    }

    static String avatarUrl(String uid) {
        synchronized (lock) {
            return avatarOf(uid, null);
        }
    }

    static List<HiddenGuild> hiddenGuilds() {
        List<HiddenGuild> out = new ArrayList<>();
        synchronized (lock) {
            Map<String, List<HiddenChannel>> byGuild = new HashMap<>();
            for (Map.Entry<String, JSONObject> en : channels.entrySet()) {
                JSONObject c = en.getValue();
                String gid = str(c.opt("guild_id"));
                if (gid == null) continue;
                int type = c.optInt("type", 0);
                if (type == 4 || type == 10 || type == 11 || type == 12) continue;
                Guild g = guilds.get(gid);
                if (g == null || canView(c, gid, g) != 0) continue;
                HiddenChannel h = new HiddenChannel();
                h.id = en.getKey();
                h.name = str(c.opt("name")) != null ? str(c.opt("name")) : h.id;
                if (h.name.startsWith(LOCK)) h.name = h.name.substring(LOCK.length());
                h.topic = str(c.opt("topic"));
                h.voice = type == 2 || type == 13;
                String parent = str(c.opt("parent_id"));
                JSONObject pc = parent != null ? channels.get(parent) : null;
                h.category = pc != null ? str(pc.opt("name")) : null;
                for (Map.Entry<String, JSONObject> vs : voiceStates.entrySet()) {
                    if (!h.id.equals(str(vs.getValue().opt("channel_id")))) continue;
                    String n = nameOf(vs.getKey(), gid);
                    h.voiceUsers.add((n != null ? n : "id " + vs.getKey()) + platformMark(platformOf(presence.get(vs.getKey()))));
                }
                Collections.sort(h.voiceUsers, String.CASE_INSENSITIVE_ORDER);
                List<HiddenChannel> arr = byGuild.get(gid);
                if (arr == null) {
                    arr = new ArrayList<>();
                    byGuild.put(gid, arr);
                }
                arr.add(h);
            }
            for (Map.Entry<String, List<HiddenChannel>> en : byGuild.entrySet()) {
                HiddenGuild hg = new HiddenGuild();
                Guild g = guilds.get(en.getKey());
                hg.name = g != null && g.name != null ? g.name : "Сервер";
                hg.approximate = g == null || g.myRoles == null;
                hg.channels = en.getValue();
                Collections.sort(hg.channels, (a, b) -> {
                    if (a.voiceUsers.isEmpty() != b.voiceUsers.isEmpty()) return a.voiceUsers.isEmpty() ? 1 : -1;
                    if (a.voice != b.voice) return a.voice ? -1 : 1;
                    return a.name.compareToIgnoreCase(b.name);
                });
                out.add(hg);
            }
        }
        Collections.sort(out, (a, b) -> {
            int va = 0, vb = 0;
            for (HiddenChannel c : a.channels) va += c.voiceUsers.size();
            for (HiddenChannel c : b.channels) vb += c.voiceUsers.size();
            if (va != vb) return vb - va;
            return a.name.compareToIgnoreCase(b.name);
        });
        return out;
    }

    static int hiddenCount() {
        int n = 0;
        for (HiddenGuild g : hiddenGuilds()) n += g.channels.size();
        return n;
    }

    /** Кто в твоём войсе (или null, если ты не в войсе). */
    static VoiceRoom voiceRoom() {
        synchronized (lock) {
            if (selfId == null) return null;
            JSONObject mine = voiceStates.get(selfId);
            String cid = mine != null ? str(mine.opt("channel_id")) : null;
            if (cid == null) return null;
            String gid = str(mine.opt("guild_id"));
            VoiceRoom room = new VoiceRoom();
            room.channelId = cid;
            room.guildId = gid;
            JSONObject c = channels.get(cid);
            String cname = c != null ? str(c.opt("name")) : null;
            room.channelName = cname != null ? cname : (gid != null ? "Голосовой канал" : "Звонок");
            Guild g = gid != null ? guilds.get(gid) : null;
            room.guildName = g != null ? g.name : null;
            for (Map.Entry<String, JSONObject> en : voiceStates.entrySet()) {
                JSONObject vs = en.getValue();
                if (!cid.equals(str(vs.opt("channel_id")))) continue;
                VoiceMember m = new VoiceMember();
                m.id = en.getKey();
                m.me = m.id.equals(selfId);
                String n = nameOf(m.id, gid);
                m.name = n != null ? n : "Участник";
                m.avatarUrl = avatarOf(m.id, gid);
                m.selfMute = vs.optBoolean("self_mute");
                m.selfDeaf = vs.optBoolean("self_deaf");
                m.serverMute = vs.optBoolean("mute");
                m.serverDeaf = vs.optBoolean("deaf");
                m.video = vs.optBoolean("self_video");
                m.streaming = vs.optBoolean("self_stream");
                m.platform = m.me ? PLATFORM_MOBILE
                        : platformOf(presence.get(m.id));
                room.members.add(m);
            }
            Collections.sort(room.members, (a, b) -> {
                if (a.me != b.me) return a.me ? 1 : -1;
                return a.name.compareToIgnoreCase(b.name);
            });
            return room;
        }
    }

    static List<LogEntry> logEntries(int kind) {
        List<LogEntry> out = new ArrayList<>();
        synchronized (lock) {
            for (LogEntry e : log) if (e.kind == kind) out.add(e);
        }
        return out;
    }

    static int logCount(int kind) {
        int n = 0;
        synchronized (lock) {
            for (LogEntry e : log) if (e.kind == kind) n++;
        }
        return n;
    }

    static void clearLog() {
        synchronized (lock) {
            log.clear();
            logDirty = true;
        }
        if (worker != null) worker.post(DcrGateway::saveNow);
        scheduleNotify();
    }

    static boolean working() {
        return events > 0;
    }

    static long eventCount() {
        return events;
    }

    static String statusText() {
        if (hookError != null && hookedMethods == 0) return "Перехват не встал: " + hookError;
        if (events == 0) return "Перехват ждёт подключения Discord";
        return "Перехват работает · событий: " + events;
    }

    static String diagnostics() {
        StringBuilder sb = new StringBuilder();
        sb.append("Gateway: ").append(statusText()).append('\n');
        sb.append("Методов перехвачено: ").append(hookedMethods).append('\n');
        sb.append("Кадров: ").append(frames).append(" · последнее: ").append(lastEvent).append('\n');
        sb.append("READY: ").append(sawReady ? "да" : "нет").append(" · вход изменён: ").append(identifyPatched ? "да" : "нет")
                .append(" · исходящих правок: ").append(outgoingPatched).append('\n');
        sb.append("Свой сокет: ").append(connected() ? "есть (id " + (long) gwSocketId + ")" : "нет").append('\n');
        synchronized (lock) {
            sb.append("Серверов: ").append(guilds.size()).append(" · каналов: ").append(channels.size())
                    .append(" · в войсах: ").append(voiceStates.size()).append('\n');
            sb.append("Сообщений в памяти: ").append(messages.size()).append(" · в логе: ").append(log.size()).append('\n');
        }
        sb.append("В чате: удалено ").append(rewrittenDeletes).append(" · правок ").append(rewrittenEdits).append('\n');
        sb.append("История каналов: страниц ").append(restPages).append(" · возвращено удалённых ").append(restRestored).append('\n');
        sb.append("Скрытых каналов открыто в списке: ").append(revealed).append('\n');
        if (hookError != null) sb.append("Ошибка: ").append(hookError).append('\n');
        List<Map.Entry<String, Integer>> top;
        synchronized (eventCounts) {
            top = new ArrayList<>(eventCounts.entrySet());
        }
        Collections.sort(top, (a, b) -> b.getValue() - a.getValue());
        sb.append("События: ");
        for (int i = 0; i < Math.min(10, top.size()); i++) {
            if (i > 0) sb.append(", ");
            sb.append(top.get(i).getKey()).append(' ').append(top.get(i).getValue());
        }
        return sb.toString();
    }

    /* ================================ уведомления UI ================================ */

    static void addListener(Runnable r) {
        synchronized (listeners) {
            listeners.add(r);
        }
    }

    static void removeListener(Runnable r) {
        synchronized (listeners) {
            listeners.remove(r);
        }
    }

    private static void scheduleNotify() {
        synchronized (listeners) {
            if (notifyPending || listeners.isEmpty()) return;
            notifyPending = true;
        }
        mainH.postDelayed(() -> {
            List<Runnable> copy;
            synchronized (listeners) {
                notifyPending = false;
                copy = new ArrayList<>(listeners);
            }
            for (Runnable r : copy) {
                try {
                    r.run();
                } catch (Throwable e) {
                    DcrLog.e("gw notify", e);
                }
            }
        }, 400);
    }

    /* ================================ диск ================================ */

    private static File dir() {
        File d = new File(app.getFilesDir(), "klounnii");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private static String readFile(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void writeFile(File f, String s) throws Exception {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(s.getBytes(StandardCharsets.UTF_8));
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.renameTo(f);
    }

    private static void loadLog() {
        try {
            File f = new File(dir(), "message-log.json");
            if (!f.exists()) return;
            JSONArray a = new JSONArray(readFile(f));
            synchronized (lock) {
                log.clear();
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o == null) continue;
                    LogEntry e = new LogEntry();
                    e.id = o.optString("id");
                    e.author = o.optString("author", "?");
                    e.place = o.optString("place", "");
                    e.kind = o.optInt("kind");
                    e.updated = o.optLong("updated");
                    JSONArray v = o.optJSONArray("versions");
                    JSONArray vt = o.optJSONArray("times");
                    if (v != null) for (int k = 0; k < v.length(); k++) {
                        e.versions.add(v.optString(k));
                        e.versionTimes.add(vt != null ? vt.optLong(k) : e.updated);
                    }
                    JSONArray at = o.optJSONArray("attachments");
                    if (at != null) {
                        e.attachments = new ArrayList<>();
                        for (int k = 0; k < at.length(); k++) e.attachments.add(at.optString(k));
                    }
                    log.add(e);
                }
            }
        } catch (Throwable e) {
            DcrLog.e("load log", e);
        }
    }

    private static void loadCache() {
        try {
            File f = new File(dir(), "message-cache.json");
            if (!f.exists()) return;
            JSONArray a = new JSONArray(readFile(f));
            synchronized (lock) {
                for (int i = 0; i < a.length(); i++) {
                    JSONArray o = a.optJSONArray(i);
                    if (o == null || o.length() < 6) continue;
                    String mid = o.optString(0);
                    if (messages.containsKey(mid)) continue;
                    Msg m = new Msg();
                    m.channel = str(o.opt(1));
                    m.guild = str(o.opt(2));
                    m.author = o.optString(3, "?");
                    m.authorId = str(o.opt(4));
                    m.content = o.optString(5, "");
                    m.authorJson = o.length() > 6 ? str(o.opt(6)) : null;
                    messages.put(mid, m);
                }
            }
        } catch (Throwable e) {
            DcrLog.e("load cache", e);
        }
    }

    private static void saveTick() {
        saveNow();
        worker.postDelayed(DcrGateway::saveTick, 30_000);
    }

    private static void saveNow() {
        if (app == null) return;
        String logJson = null, cacheJson = null;
        try {
            synchronized (lock) {
                if (logDirty) {
                    JSONArray a = new JSONArray();
                    for (LogEntry e : log) {
                        JSONObject o = new JSONObject();
                        o.put("id", e.id);
                        o.put("author", e.author);
                        o.put("place", e.place);
                        o.put("kind", e.kind);
                        o.put("updated", e.updated);
                        o.put("versions", new JSONArray(e.versions));
                        o.put("times", new JSONArray(e.versionTimes));
                        if (e.attachments != null) o.put("attachments", new JSONArray(e.attachments));
                        a.put(o);
                    }
                    logJson = a.toString();
                    logDirty = false;
                }
                if (cacheDirty) {
                    JSONArray a = new JSONArray();
                    int skip = Math.max(0, messages.size() - MAX_SAVED), i = 0;
                    for (Map.Entry<String, Msg> en : messages.entrySet()) {
                        if (i++ < skip) continue;
                        Msg m = en.getValue();
                        JSONArray o = new JSONArray();
                        o.put(en.getKey());
                        o.put(m.channel != null ? m.channel : "");
                        o.put(m.guild != null ? m.guild : "");
                        o.put(m.author);
                        o.put(m.authorId != null ? m.authorId : "");
                        o.put(m.content);
                        o.put(m.authorJson != null ? m.authorJson : "");
                        a.put(o);
                    }
                    cacheJson = a.toString();
                    cacheDirty = false;
                }
            }
            if (logJson != null) writeFile(new File(dir(), "message-log.json"), logJson);
            if (cacheJson != null) writeFile(new File(dir(), "message-cache.json"), cacheJson);
        } catch (Throwable e) {
            DcrLog.e("gw save", e);
        }
    }

    static String timeLabel(long ms) {
        if (ms <= 0) return "";
        java.util.Calendar now = java.util.Calendar.getInstance();
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ms);
        boolean today = now.get(java.util.Calendar.YEAR) == c.get(java.util.Calendar.YEAR)
                && now.get(java.util.Calendar.DAY_OF_YEAR) == c.get(java.util.Calendar.DAY_OF_YEAR);
        return new java.text.SimpleDateFormat(today ? "HH:mm" : "d MMM, HH:mm", new Locale("ru")).format(c.getTime());
    }
}

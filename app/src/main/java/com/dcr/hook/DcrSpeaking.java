package com.dcr.hook;

import android.os.SystemClock;
import android.view.View;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Кто именно говорит: берём у самого голосового движка Discord (он сообщает id говорящего),
 * плюс чьё это видео — чтобы подписать демку в записи.
 */
final class DcrSpeaking {
    private DcrSpeaking() {}

    private static final class Sig {
        volatile boolean on;
        volatile long atMs;
    }

    private static final Map<String, Sig> sigs = new ConcurrentHashMap<>();
    private static final Map<String, String> streamUser = new ConcurrentHashMap<>();
    private static final Map<View, String> viewStream = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<Class<?>> hooked = Collections.synchronizedSet(new HashSet<>());
    private static volatile long events;
    static volatile boolean videoHooked;

    static void install(ClassLoader cl) {
        try {
            Class<?> c = Class.forName("com.discord.native.engine.NativeConnection", false, cl);
            for (Method m : c.getDeclaredMethods()) {
                boolean speak = m.getName().equals("setOnSpeakingCallback"), video = m.getName().equals("setOnVideoCallback");
                if (!speak && !video) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        for (Object a : p.args) if (a != null) hookCallback(a.getClass());
                    }
                });
            }
        } catch (Throwable t) {
            DcrLog.e("говорящие", t);
        }
        try {
            Class<?> c = Class.forName("com.discord.media.engine.video.VideoStreamViewManager", false, cl);
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (!m.getName().equals("setStreamId") || pt.length != 2 || pt[1] != String.class || m.isBridge()) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (!(p.args[0] instanceof View)) return;
                        View v = (View) p.args[0];
                        if (p.args[1] == null) viewStream.remove(v);
                        else viewStream.put(v, (String) p.args[1]);
                    }
                });
                videoHooked = true;
            }
        } catch (Throwable t) {
            DcrLog.e("видео в звонке", t);
        }
    }

    private static void hookCallback(Class<?> c) {
        if (!hooked.add(c)) return;
        for (Method m : c.getDeclaredMethods()) {
            Class<?>[] pt = m.getParameterTypes();
            try {
                if (m.getName().equals("onSpeaking") && pt.length >= 2 && pt[0] == String.class && pt[1] == int.class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            onSpeaking((String) p.args[0], (Integer) p.args[1] != 0);
                        }
                    });
                } else if (m.getName().equals("onVideo") && pt.length >= 3 && pt[0] == String.class && pt[2] == String.class) {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam p) {
                            String uid = (String) p.args[0], sid = (String) p.args[2];
                            if (uid == null || sid == null || sid.isEmpty()) return;
                            if (streamUser.size() > 400) streamUser.clear();
                            streamUser.put(sid, uid);
                        }
                    });
                }
            } catch (Throwable t) {
                DcrLog.e("говорящие: " + m.getName(), t);
            }
        }
    }

    static void onSpeaking(String uid, boolean on) {
        if (uid == null) return;
        Sig s = sigs.computeIfAbsent(uid, k -> new Sig());
        if (!s.on || !on) s.atMs = SystemClock.elapsedRealtime();
        s.on = on;
        events++;
    }

    static List<View> videoViews() {
        synchronized (viewStream) {
            return new ArrayList<>(viewStream.keySet());
        }
    }

    /** Чьё видео показывает эта вьюшка (null — неизвестно). */
    static String ownerOf(View v) {
        String sid = viewStream.get(v);
        return sid == null ? null : streamUser.get(sid);
    }

    /**
     * Кто говорит прямо сейчас. Точный сигнал движка действует до «замолчал» (или 8 с, если звонок стих);
     * если сигнала нет, а собеседник один — по громкости. unattributed[0] — слышно, но непонятно кого.
     */
    static Set<String> talking(List<DcrGateway.VoiceMember> members, boolean includeMic, boolean[] unattributed) {
        boolean remoteLoud = DcrAudioHook.isRemoteSpeaking(), micLoud = includeMic && DcrAudioHook.isMicSpeaking();
        long now = SystemClock.elapsedRealtime();
        Set<String> out = new HashSet<>();
        int others = 0;
        String only = null;
        boolean otherTalks = false;
        for (DcrGateway.VoiceMember m : members) {
            boolean muted = m.selfMute || m.serverMute;
            if (muted || m.id == null) continue;
            Sig s = sigs.get(m.id);
            if (m.me) {
                if (!includeMic) continue;
                if (s != null ? s.on && (now - s.atMs < 8000 || micLoud) || !s.on && micLoud && events == 0 : micLoud) out.add(m.id);
                continue;
            }
            others++;
            only = m.id;
            if (s != null && s.on && (now - s.atMs < 8000 || remoteLoud)) {
                out.add(m.id);
                otherTalks = true;
            }
        }
        boolean un = false;
        if (remoteLoud && !otherTalks && others > 0) {
            if (others == 1) out.add(only);
            else un = true;
        }
        if (unattributed != null) unattributed[0] = un;
        return out;
    }

    static String diagnostics() {
        return "Говорящие: сигналов " + events + ", обработчиков " + hooked.size()
                + " · видео в звонке: " + (videoHooked ? "перехват есть" : "нет") + ", сейчас " + videoViews().size();
    }
}

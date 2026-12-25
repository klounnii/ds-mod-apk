package com.dcr.hook;

import android.content.Context;
import android.content.SharedPreferences;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Приводит Discord к виду, в котором работают наши хуки.
 *
 * 1. Звук. На телефонах с «быстрым звуком» голосовой движок открывает микрофон и динамик через OpenSL ES,
 *    то есть мимо AudioRecord / AudioTrack: откат, войсмод и саундпад не видят ни одного сэмпла.
 *    Движок решает это по ответам WebRtcAudioManager.isLowLatency*Supported — отвечаем «нет»,
 *    и он работает через обычные AudioRecord / AudioTrack.
 * 2. Клиент. В новых версиях внутри Discord лежит второй, полностью нативный клиент (Phoenix), сервер может
 *    переключить на него аккаунт. Kettu, сообщения и звук там не перехватить, поэтому остаёмся на обычном.
 */
final class DcrEngine {
    private DcrEngine() {}

    private static final String LEGACY = "legacy", PHOENIX = "phoenix";

    private static volatile String audioLayer = "движок ещё не запускался";
    private static volatile String serverClient = "?";
    private static volatile int audioHooks, clientHooks;
    static volatile Object engine;

    static void install(ClassLoader cl) {
        if (!DcrSelfTest.flag("nojava")) installAudio(cl);
        installEngineWatch(cl);
        installClient(cl);
        DcrLog.i("движок: звук " + audioHooks + ", клиент " + clientHooks);
    }

    /* ------------------------------ звук ------------------------------ */

    private static void installAudio(ClassLoader cl) {
        try {
            Class<?> c = Class.forName("org.webrtc.audio.WebRtcAudioManager", false, cl);
            for (Method m : c.getDeclaredMethods()) {
                if (m.getReturnType() != boolean.class || !m.getName().startsWith("isLowLatency")) continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        p.setResult(false);
                    }
                });
                audioHooks++;
            }
        } catch (Throwable t) {
            DcrLog.e("движок: звук", t);
        }
    }

    /** Спрашиваем у движка, каким путём он в итоге открыл звук, — для диагностики. */
    private static void installEngineWatch(ClassLoader cl) {
        try {
            Class<?> c = Class.forName("com.discord.native.engine.NativeEngine", false, cl);
            XposedBridge.hookAllConstructors(c, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable()) return;
                    engine = p.thisObject;
                    queryLayer(p.thisObject);
                }
            });
        } catch (Throwable t) {
            DcrLog.e("движок: наблюдение", t);
        }
    }

    private static void queryLayer(Object eng) {
        try {
            for (Method m : eng.getClass().getDeclaredMethods()) {
                if (!m.getName().equals("getAudioSubsystem") || m.getParameterTypes().length != 1) continue;
                Class<?> cb = m.getParameterTypes()[0];
                Object proxy = Proxy.newProxyInstance(cb.getClassLoader(), new Class<?>[]{cb}, (self, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        switch (method.getName()) {
                            case "hashCode": return System.identityHashCode(self);
                            case "equals": return self == args[0];
                            default: return "dcr";
                        }
                    }
                    audioLayer = args[0] + " / " + args[1];
                    DcrLog.i("звук Discord: " + audioLayer);
                    return null;
                });
                m.invoke(eng, proxy);
                return;
            }
        } catch (Throwable t) {
            DcrLog.e("движок: слой звука", t);
        }
    }

    /* ------------------------------ клиент ------------------------------ */

    private static void installClient(ClassLoader cl) {
        final Class<?> launch;
        try {
            launch = Class.forName("com.discord.phoenix_launch.PhoenixLaunch", false, cl);
        } catch (Throwable t) {
            serverClient = "только обычный";
            return;                                 // в этой версии второго клиента нет
        }
        try {
            // Имена методов обфусцированы, поэтому ищем по сигнатуре: static X(Context).
            Method prefs = null;
            for (Method m : launch.getDeclaredMethods()) {
                if (isContextStatic(m) && m.getReturnType() == SharedPreferences.class) prefs = m;
            }
            final Method fPrefs = prefs;
            for (Method m : launch.getDeclaredMethods()) {
                if (!isContextStatic(m)) continue;
                final Object answer;
                if (m.getReturnType() == boolean.class) answer = false;           // «запускать Phoenix?»
                else if (m.getReturnType() == String.class) answer = LEGACY;      // «какой клиент?»
                else continue;
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        keepLegacy(fPrefs, (Context) p.args[0]);
                        p.setResult(answer);
                    }
                });
                clientHooks++;
            }
        } catch (Throwable t) {
            DcrLog.e("движок: клиент", t);
        }
        try {
            // Сервер присылает выбор клиента через JS. Сам факт запоминаем, запуск оставляем обычным.
            Class<?> mod = Class.forName("com.discord.phoenix_launch.PhoenixLaunchModule", false, cl);
            XC_MethodHook h = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    int launchArg = p.method.getName().equals("setRollout") ? 2 : 0;
                    if (p.args.length > launchArg && PHOENIX.equals(p.args[launchArg])) {
                        serverClient = PHOENIX;
                        p.args[launchArg] = LEGACY;
                    }
                }
            };
            clientHooks += XposedBridge.hookAllMethods(mod, "setRollout", h).size();
            clientHooks += XposedBridge.hookAllMethods(mod, "setClient", h).size();
        } catch (Throwable t) {
            DcrLog.e("движок: rollout", t);
        }
    }

    private static boolean isContextStatic(Method m) {
        Class<?>[] pt = m.getParameterTypes();
        return Modifier.isStatic(m.getModifiers()) && pt.length == 1 && pt[0] == Context.class;
    }

    private static volatile boolean prefsChecked;

    /** Если аккаунт уже успели переключить на Phoenix, возвращаем сохранённый выбор на обычный клиент. */
    private static void keepLegacy(Method prefs, Context ctx) {
        if (prefsChecked || prefs == null || ctx == null) return;
        prefsChecked = true;
        try {
            prefs.setAccessible(true);
            SharedPreferences sp = (SharedPreferences) prefs.invoke(null, ctx);
            if (sp == null) return;
            String now = sp.getString("launch_client", null);
            String rollout = sp.getString("rollout_client", null);
            serverClient = PHOENIX.equals(now) || PHOENIX.equals(rollout) ? PHOENIX : LEGACY;
            if (PHOENIX.equals(now)) sp.edit().putString("launch_client", LEGACY).commit();
            DcrLog.i("клиент Discord: сервер выбрал " + serverClient + ", запускаем обычный");
        } catch (Throwable t) {
            DcrLog.e("движок: выбор клиента", t);
        }
    }

    static String audioLayer() { return audioLayer; }

    static String diagnostics() {
        return "Звук Discord: " + audioLayer + (audioHooks > 0 ? "" : " · НЕ ПЕРЕКЛЮЧЁН")
                + "\nКлиент:       обычный" + (PHOENIX.equals(serverClient) ? " (сервер предлагал новый)" : "");
    }
}

package com.dcr.hook;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Запрос к API Discord руками самого приложения: через его же сетевой модуль и с тем же набором заголовков,
 * с которым он только что отправлял свой JSON. Набор передаётся обратно как есть: мод его не читает,
 * не хранит на диске и не пишет в логи; адрес жёстко ограничен https://discord.com/api/.
 */
final class DcrRest {
    private DcrRest() {}

    interface Callback { void done(int status, String body); }

    private static final String API = "https://discord.com/api/";
    private static final int FIRST_ID = 1_900_000_000;

    private static final class Call {
        final Callback cb;
        volatile int status;
        volatile String body;

        Call(Callback cb) { this.cb = cb; }
    }

    private static final Map<Integer, Call> calls = new ConcurrentHashMap<>();
    private static volatile Object module, headers;
    private static volatile Method send;
    private static int nextId = FIRST_ID;

    static void install(ClassLoader cl) {
        try {
            Class<?> c = Class.forName("com.facebook.react.modules.network.NetworkingModule", false, cl);
            for (Method m : c.getDeclaredMethods()) {
                Class<?>[] t = m.getParameterTypes();
                if (m.getName().equals("sendRequest") && t.length == 9 && t[2] == double.class && t[7] == double.class) send = m;
            }
            if (send == null) return;
            send.setAccessible(true);
            Class<?> readable = Class.forName("com.facebook.react.bridge.ReadableMap", false, cl);
            Method hasKey = readable.getMethod("hasKey", String.class);
            XposedBridge.hookMethod(send, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    try {
                        Object[] a = p.args;
                        if (!(a[1] instanceof String) || !((String) a[1]).startsWith(API) || a[3] == null || a[4] == null) return;
                        if ((Double) a[2] >= FIRST_ID) return;
                        // подходит только запрос с JSON-телом: у него полный набор заголовков
                        if (!(Boolean) hasKey.invoke(a[4], "string") || ((String) a[1]).contains("/auth/")) return;
                        boolean first = module == null;
                        headers = a[3];
                        module = p.thisObject;
                        if (first) DcrSheet.main.postDelayed(DcrRest::wake, 1500);
                    } catch (Throwable t) {
                        DcrLog.i("rest: " + t.getClass().getSimpleName());
                    }
                }
            });
        } catch (Throwable t) {
            DcrLog.e("rest", t);
        }
    }

    static boolean ready() { return module != null; }

    private static Runnable waiting;

    /** Выполнить в главном потоке, как только Discord сделает первый подходящий запрос. */
    static synchronized void whenReady(Runnable r) {
        waiting = r;
        if (ready()) DcrSheet.main.post(DcrRest::wake);
    }

    private static void wake() {
        Runnable r;
        synchronized (DcrRest.class) {
            r = waiting;
            waiting = null;
        }
        if (r != null) r.run();
    }

    /** cb вызывается в главном потоке; status 0 — запрос не ушёл. */
    static void post(String path, String json, Callback cb) {
        Object m = module, h = headers;
        int id;
        synchronized (DcrRest.class) { id = nextId++; }
        Call c = new Call(cb);
        if (m == null || !path.startsWith("v9/")) {
            finish(c, 0);
            return;
        }
        calls.put(id, c);
        try {
            Class<?> map = Class.forName("com.facebook.react.bridge.JavaOnlyMap", false, m.getClass().getClassLoader());
            Object data = map.getConstructor().newInstance();
            map.getMethod("putString", String.class, String.class).invoke(data, "string", json);
            send.invoke(m, "POST", API + path, (double) id, h, data, "text", false, 15000.0, false);
            DcrSheet.main.postDelayed(() -> { if (calls.remove(id) != null) finish(c, -1); }, 20_000);
        } catch (Throwable t) {
            DcrLog.e("rest", t.getCause() != null ? t.getCause() : t);
            if (calls.remove(id) != null) finish(c, 0);
        }
    }

    static boolean isOurs(int id) { return id >= FIRST_ID; }

    /** Ответ сетевого модуля на наш запрос (зовёт DcrGateway); в JS он не уходит. */
    static void onEvent(String name, int id, Object value) {
        Call c = calls.get(id);
        if (c == null) return;
        if (name.equals("didReceiveNetworkResponse")) c.status = (Integer) value;
        else if (name.equals("didReceiveNetworkData")) c.body = (String) value;
        else if (calls.remove(id) != null) finish(c, c.status == 0 ? -1 : c.status);
    }

    private static void finish(Call c, int status) {
        DcrSheet.main.post(() -> c.cb.done(status, c.body));
    }
}

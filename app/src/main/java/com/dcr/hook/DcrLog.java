package com.dcr.hook;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import de.robv.android.xposed.XposedBridge;

/** Лог в logcat (тег DCR), в журнал LSPosed/LSPatch и в память (вкладка «Ещё → Логи»). */
final class DcrLog {
    private static final String TAG = "DCR";
    private static final int MAX_LINES = 150;
    private static final ArrayDeque<String> lines = new ArrayDeque<>();

    private DcrLog() {}

    private static void remember(String line) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (lines) {
            lines.addLast(ts + "  " + line);
            while (lines.size() > MAX_LINES) lines.removeFirst();
        }
    }

    static List<String> snapshot() {
        synchronized (lines) {
            return new ArrayList<>(lines);
        }
    }

    static int count() {
        synchronized (lines) {
            return lines.size();
        }
    }

    static void i(String msg) {
        Log.i(TAG, msg);
        remember(msg);
        try {
            XposedBridge.log("[DCR] " + msg);
        } catch (Throwable ignored) {
            // вне Xposed-окружения
        }
    }

    static void e(String where, Throwable t) {
        Log.e(TAG, where, t);
        remember("⚠ " + where + ": " + t);
        try {
            XposedBridge.log("[DCR] " + where + ": " + t);
        } catch (Throwable ignored) {
            // вне Xposed-окружения
        }
    }
}

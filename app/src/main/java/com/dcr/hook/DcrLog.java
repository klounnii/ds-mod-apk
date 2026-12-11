package com.dcr.hook;

import android.util.Log;

import de.robv.android.xposed.XposedBridge;

/** Лог в logcat (тег DCR) и в журнал LSPosed/LSPatch. */
final class DcrLog {
    private static final String TAG = "DCR";

    private DcrLog() {}

    static void i(String msg) {
        Log.i(TAG, msg);
        try {
            XposedBridge.log("[DCR] " + msg);
        } catch (Throwable ignored) {
            // вне Xposed-окружения
        }
    }

    static void e(String where, Throwable t) {
        Log.e(TAG, where, t);
        try {
            XposedBridge.log("[DCR] " + where + ": " + t);
        } catch (Throwable ignored) {
            // вне Xposed-окружения
        }
    }
}

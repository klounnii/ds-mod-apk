package com.dcr.hook;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Build;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Точка входа модуля (аналог __attribute__((constructor)) в DCRTweak.m).
 * Работает в LSPosed (root) и в LSPatch (без root — модуль встраивается прямо в Discord APK).
 */
public class DcrEntry implements IXposedHookLoadPackage, IXposedHookZygoteInit {

    /**
     * LSPatch открывает Discord из своей папки, и Android 11-12 проверяет весь его код в фоне.
     * Там эта проверка гоняется со сборщиком мусора и роняет процесс (Runtime aborting,
     * BackgroundVerificationTask -> ClassHierarchyAnalysis -> PushOntoMarkStack). Без неё классы
     * проверяются по мере загрузки. Метод вызывается до создания загрузчика классов Discord.
     */
    @Override
    public void initZygote(StartupParam startupParam) {
        if (startupParam != null) DcrAiVoice.setModulePath(startupParam.modulePath);
        if (Build.VERSION.SDK_INT < 30 || Build.VERSION.SDK_INT > 32) return;
        if (startupParam != null && startupParam.startsSystemServer) return;
        try {
            int n = XposedBridge.hookAllMethods(dalvik.system.DexFile.class, "verifyInBackgroundNative", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(null);
                }
            }).size();
            DcrLog.i("фоновая проверка кода отключена: " + n);
        } catch (Throwable t) {
            DcrLog.e("verifyInBackground", t);
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!lpparam.isFirstApplication) return;
        // Голосовой движок и UI живут в основном процессе приложения.
        if (lpparam.processName != null && !lpparam.processName.equals(lpparam.packageName)) return;

        DcrLog.i("loading into " + lpparam.packageName);
        DcrNet.install();
        DcrEngine.install(lpparam.classLoader);
        DcrAudioHook.install();
        DcrSpeaking.install(lpparam.classLoader);
        DcrGateway.install(lpparam.classLoader);
        DcrRest.install(lpparam.classLoader);
        installActivityResultHook();
        installApplicationHook();
    }

    private static void installApplicationHook() {
        try {
            XposedBridge.hookAllMethods(Instrumentation.class, "callApplicationOnCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0 && param.args[0] instanceof Application) {
                        DcrOverlay.init((Application) param.args[0]);
                    }
                }
            });
        } catch (Throwable t) {
            DcrLog.e("hook callApplicationOnCreate", t);
        }
        // Если Application уже создан (поздняя загрузка модуля) — инициализируемся сразу.
        try {
            Object app = Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication").invoke(null);
            if (app instanceof Application) DcrOverlay.init((Application) app);
        } catch (Throwable ignored) {
            // ещё не создан — сработает хук выше
        }
    }

    /** Перехватываем результат выбора аудиофайлов для саундпада, не трогая логику Discord. */
    private static void installActivityResultHook() {
        try {
            XposedBridge.hookAllMethods(Activity.class, "dispatchActivityResult", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object[] args = param.args;
                    // (String who, int requestCode, int resultCode, Intent data[, String reason])
                    int intIdx = -1;
                    for (int i = 0; i < args.length; i++) {
                        if (args[i] instanceof Integer) {
                            intIdx = i;
                            break;
                        }
                    }
                    if (intIdx < 0 || intIdx + 2 >= args.length) return;
                    if ((Integer) args[intIdx] != DcrOverlay.REQ_PICK_AUDIO) return;
                    int resultCode = args[intIdx + 1] instanceof Integer ? (Integer) args[intIdx + 1] : 0;
                    Intent data = args[intIdx + 2] instanceof Intent ? (Intent) args[intIdx + 2] : null;
                    try {
                        DcrOverlay.handlePickResult((Activity) param.thisObject, resultCode, data);
                    } catch (Throwable t) {
                        DcrLog.e("pick result", t);
                    }
                    param.setResult(null);
                }
            });
        } catch (Throwable t) {
            DcrLog.e("hook dispatchActivityResult", t);
        }
    }
}

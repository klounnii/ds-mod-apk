package com.dcr.hook;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Запоминает, почему Discord закрылся в прошлый раз, и показывает это в «Диагностике». */
final class DcrCrash {
    private DcrCrash() {}

    private static volatile String report = "";

    static void init(final Context ctx) {
        final File file = new File(ctx.getFilesDir(), "dcr_crash.txt");
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try (FileOutputStream o = new FileOutputStream(file)) {
                StringWriter w = new StringWriter();
                w.append(time(System.currentTimeMillis())).append(" поток ").append(t.getName()).append('\n');
                e.printStackTrace(new PrintWriter(w, true));
                o.write(w.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
                // не мешаем обычной обработке падения
            }
            if (prev != null) prev.uncaughtException(t, e);
        });
        Thread th = new Thread(() -> {
            try {
                StringBuilder sb = new StringBuilder();
                exits(ctx, sb);
                if (file.exists()) {
                    sb.append("Последняя ошибка: ");
                    read(new FileInputStream(file), sb, 40);
                }
                report = sb.toString().trim();
            } catch (Throwable e) {
                Log.w("DCR", "crash report", e);
            }
        }, "dcr-crash");
        th.setDaemon(true);
        th.start();
    }

    static String text() {
        return report.isEmpty() ? "вылетов не записано" : report;
    }

    private static void exits(Context ctx, StringBuilder sb) throws Exception {
        if (Build.VERSION.SDK_INT < 30) return;
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        List<ApplicationExitInfo> all = am.getHistoricalProcessExitReasons(ctx.getPackageName(), 0, 10);
        int shown = 0;
        for (ApplicationExitInfo i : all) {
            String why;
            switch (i.getReason()) {
                case ApplicationExitInfo.REASON_CRASH: why = "ошибка Java"; break;
                case ApplicationExitInfo.REASON_CRASH_NATIVE: why = "нативная ошибка"; break;
                case ApplicationExitInfo.REASON_ANR: why = "завис"; break;
                case ApplicationExitInfo.REASON_LOW_MEMORY: why = "не хватило памяти"; break;
                case ApplicationExitInfo.REASON_SIGNALED: why = "убит сигналом"; break;
                case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: why = "слишком много ресурсов"; break;
                case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: why = "не запустился"; break;
                default: continue;
            }
            sb.append(time(i.getTimestamp())).append(" · ").append(why).append(" (").append(i.getStatus()).append(") ");
            if (i.getDescription() != null) sb.append(i.getDescription());
            sb.append('\n');
            if (++shown == 5) break;
        }
    }

    private static void read(FileInputStream in, StringBuilder sb, int max) throws Exception {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String s;
            while (max-- > 0 && (s = r.readLine()) != null) sb.append(s).append('\n');
        }
    }

    private static String time(long ms) {
        return new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(new Date(ms));
    }
}

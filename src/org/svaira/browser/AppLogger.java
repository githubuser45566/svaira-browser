package org.svaira.browser;

import android.content.Context;
import android.os.Environment;

import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Bounded in-memory + persistent diagnostic logger (mirrors to Download/Svaira/svaira_debug.log).
 */
final class AppLogger {

    private static final int MAX_LINES = 1500;
    private static final Deque<String> BUFFER = new ArrayDeque<>(MAX_LINES);
    private static final SimpleDateFormat TIME_FMT =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
    private static final Pattern SECRET_REDACT =
            Pattern.compile("(sk-[A-Za-z0-9_\\-]{8,}|AIza[0-9A-Za-z_\\-]{12,}|gsk_[A-Za-z0-9]{10,}|ghp_[A-Za-z0-9]{10,}|github_pat_[A-Za-z0-9_]{10,}|Bearer\\s+[A-Za-z0-9._\\-]{12,})");

    private static volatile File logFile;
    private static volatile boolean initialized = false;
    private static String lastDedupeKey = "";
    private static long lastDedupeAtMs = 0L;

    private AppLogger() {}

    static synchronized void init(Context ctx) {
        if (initialized || ctx == null) return;
        File dir = resolveLogDir(ctx);
        if (dir != null) {
            logFile = new File(dir, "svaira_debug.log");
        }
        initialized = true;
        log("Logger", "=== Svaira Diagnostic Log Initialized (PID: " + android.os.Process.myPid() + ") ===");
    }

    private static File resolveLogDir(Context ctx) {
        try {
            File pub = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "Svaira");
            if ((pub.exists() || pub.mkdirs()) && pub.canWrite()) {
                return pub;
            }
        } catch (Throwable ignored) {}
        try {
            File ext = ctx.getExternalFilesDir(null);
            if (ext != null && (ext.exists() || ext.mkdirs())) {
                return ext;
            }
        } catch (Throwable ignored) {}
        return ctx.getFilesDir();
    }

    static synchronized void log(String tag, String message) {
        if (message == null) message = "";
        String safeTag = (tag == null || tag.isEmpty()) ? "App" : tag;
        String safeMsg = SECRET_REDACT.matcher(message).replaceAll("[REDACTED]");
        if ("WebView-JS".equals(safeTag)) {
            String key = safeTag + "|" + safeMsg;
            long now = System.currentTimeMillis();
            if (key.equals(lastDedupeKey) && (now - lastDedupeAtMs) < 15000L) {
                return;
            }
            lastDedupeKey = key;
            lastDedupeAtMs = now;
        }
        String stamp;
        synchronized (TIME_FMT) {
            stamp = TIME_FMT.format(new Date());
        }
        String line = "[" + stamp + "] [" + safeTag + "] " + safeMsg;
        while (BUFFER.size() >= MAX_LINES) {
            BUFFER.pollFirst();
        }
        BUFFER.addLast(line);

        if (logFile != null) {
            try {
                // Keep log file compact (~512KB max)
                if (logFile.exists() && logFile.length() > 512 * 1024) {
                    try (FileOutputStream reset = new FileOutputStream(logFile, false)) {
                        reset.write(("[" + stamp + "] [Logger] Rotated debug log\n").getBytes(StandardCharsets.UTF_8));
                    }
                }
                try (FileOutputStream fos = new FileOutputStream(logFile, true)) {
                    fos.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {}
        }
    }

    static synchronized String getLogsText() {
        StringBuilder sb = new StringBuilder();
        for (String line : BUFFER) {
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    static synchronized JSONArray getLogsJsonArray() {
        JSONArray arr = new JSONArray();
        for (String line : BUFFER) {
            arr.put(line);
        }
        return arr;
    }

    static synchronized void clear() {
        BUFFER.clear();
        if (logFile != null) {
            try (FileOutputStream fos = new FileOutputStream(logFile, false)) {
                fos.write(new byte[0]);
            } catch (Throwable ignored) {}
        }
        log("Logger", "=== Logs cleared by user ===");
    }

    static String getLogFilePath() {
        return logFile != null ? logFile.getAbsolutePath() : "";
    }
}

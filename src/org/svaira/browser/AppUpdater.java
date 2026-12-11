package org.svaira.browser;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Checks GitHub Releases for newer Svaira APK builds and installs updates via Android PackageInstaller.
 */
final class AppUpdater {

    static final String REPO_LATEST_API = "https://api.github.com/repos/githubuser45566/svaira-browser/releases/latest";
    static final String ACTION_INSTALL_STATUS = "org.svaira.browser.INSTALL_UPDATE_STATUS";

    interface CheckCallback {
        void onResult(JSONObject result);
    }

    interface InstallCallback {
        void onProgress(int percent, String statusMessage);
        void onComplete(boolean launchedInstaller, String message);
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    static String getInstalledVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi != null && pi.versionName != null ? pi.versionName : "1.0.0";
        } catch (Exception e) {
            return "1.0.0";
        }
    }

    static boolean isNewerVersion(String latestRaw, String currentRaw) {
        int[] latest = parseSemver(latestRaw);
        int[] current = parseSemver(currentRaw);
        int max = Math.max(latest.length, current.length);
        for (int i = 0; i < max; i++) {
            int l = i < latest.length ? latest[i] : 0;
            int c = i < current.length ? current[i] : 0;
            if (l != c) return l > c;
        }
        return false;
    }

    private static int[] parseSemver(String raw) {
        if (raw == null) return new int[]{0};
        String clean = raw.trim().replaceFirst("^[vV]", "").split("-")[0];
        String[] parts = clean.split("\\.");
        int[] nums = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String digits = parts[i].replaceAll("[^0-9]", "");
            nums[i] = digits.isEmpty() ? 0 : Integer.parseInt(digits);
        }
        return nums;
    }

    void checkLatestRelease(final Context ctx, final CheckCallback cb) {
        final String currentVer = getInstalledVersion(ctx);
        executor.execute(() -> {
            JSONObject out = new JSONObject();
            HttpURLConnection conn = null;
            try {
                out.put("currentVersion", currentVer);
                conn = openGetWithRedirects(REPO_LATEST_API, 12000, true);
                int code = conn.getResponseCode();
                if (code == 404) {
                    out.put("ok", true);
                    out.put("updateAvailable", false);
                    out.put("latestVersion", currentVer);
                    out.put("statusNote", "No published GitHub releases yet.");
                    AppLogger.log("Updater", "No published releases (404). Installed v" + currentVer);
                    cb.onResult(out);
                    return;
                }
                if (code < 200 || code >= 300) {
                    out.put("ok", false);
                    out.put("error", "GitHub API HTTP " + code);
                    AppLogger.log("Updater", "Update check HTTP " + code);
                    cb.onResult(out);
                    return;
                }
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
                JSONObject rel = new JSONObject(sb.toString());
                String tag = rel.optString("tag_name", currentVer);
                String latestClean = tag.trim().replaceFirst("^[vV]", "");
                boolean available = isNewerVersion(latestClean, currentVer);

                String apkUrl = "";
                long apkSize = 0L;
                JSONArray assets = rel.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a == null) continue;
                        String name = a.optString("name", "");
                        if (name.toLowerCase().endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url", "");
                            apkSize = a.optLong("size", 0L);
                            if (name.toLowerCase().contains("svaira")) break;
                        }
                    }
                }

                out.put("ok", true);
                out.put("latestVersion", latestClean);
                out.put("tagName", tag);
                out.put("updateAvailable", available);
                out.put("apkUrl", apkUrl);
                out.put("apkSize", apkSize);
                out.put("releaseUrl", rel.optString("html_url", ""));
                out.put("releaseNotes", rel.optString("body", ""));
                AppLogger.log("Updater", "Checked release: current=v" + currentVer + " latest=v" + latestClean + " available=" + available);
                cb.onResult(out);
            } catch (Exception e) {
                try {
                    out.put("ok", false);
                    out.put("currentVersion", currentVer);
                    out.put("error", e.getMessage() != null ? e.getMessage() : "Network error");
                } catch (Exception ignored) {}
                AppLogger.log("Updater", "Check failed: " + e.getMessage());
                cb.onResult(out);
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    void downloadAndInstallApk(final Context ctx, final String apkUrl, final InstallCallback cb) {
        if (apkUrl == null || (!apkUrl.startsWith("https://") && !apkUrl.startsWith("http://"))) {
            cb.onComplete(false, "No valid APK download URL found in release.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !ctx.getPackageManager().canRequestPackageInstalls()) {
            try {
                Intent permIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + ctx.getPackageName()));
                permIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(permIntent);
            } catch (Exception ignored) {}
            cb.onComplete(false, "Allow 'Install unknown apps' for Svaira, then tap Install Update again.");
            return;
        }

        executor.execute(() -> {
            HttpURLConnection conn = null;
            PackageInstaller.Session session = null;
            try {
                cb.onProgress(5, "Connecting to release download...");
                AppLogger.log("Updater", "Downloading APK update: " + apkUrl);
                conn = openGetWithRedirects(apkUrl, 25000, false);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    cb.onComplete(false, "Download failed (HTTP " + code + ")");
                    return;
                }
                long totalLen = conn.getContentLengthLong();
                PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(ctx.getPackageName());
                int sessionId = pi.createSession(params);
                session = pi.openSession(sessionId);

                try (InputStream in = conn.getInputStream();
                     OutputStream out = session.openWrite("svaira_update.apk", 0, totalLen > 0 ? totalLen : -1)) {
                    byte[] buf = new byte[16384];
                    long readTotal = 0;
                    int lastPct = 5;
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                        readTotal += n;
                        if (totalLen > 0) {
                            int pct = (int) Math.min(98, (readTotal * 95L) / totalLen);
                            if (pct >= lastPct + 5) {
                                lastPct = pct;
                                cb.onProgress(pct, "Downloading update (" + pct + "%)...");
                            }
                        }
                    }
                    session.fsync(out);
                }

                Intent statusIntent = new Intent(ACTION_INSTALL_STATUS).setPackage(ctx.getPackageName());
                int pFlags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 31) {
                    // 0x02000000 = PendingIntent.FLAG_MUTABLE (API 31+ constant absent from API 30 compile jar); required by PackageInstaller
                    pFlags |= 0x02000000;
                }
                PendingIntent callbackPi = PendingIntent.getBroadcast(ctx, sessionId, statusIntent, pFlags);
                cb.onProgress(100, "Launching Android package installer...");
                session.commit(callbackPi.getIntentSender());
                session = null;
                AppLogger.log("Updater", "PackageInstaller session committed cleanly");
                cb.onComplete(true, "Installer prompt launched.");
            } catch (Exception e) {
                if (session != null) {
                    try { session.abandon(); } catch (Exception ignored) {}
                }
                AppLogger.log("Updater", "Update install failed: " + e.getMessage());
                cb.onComplete(false, "Update failed: " + (e.getMessage() != null ? e.getMessage() : "Error"));
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private static HttpURLConnection openGetWithRedirects(String startUrl, int timeoutMs, boolean isApi) throws Exception {
        String current = startUrl;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("User-Agent", "Svaira-Android");
            if (isApi) conn.setRequestProperty("Accept", "application/vnd.github+json");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String next = conn.getHeaderField("Location");
                conn.disconnect();
                if (next == null || next.isEmpty()) break;
                current = new URL(new URL(current), next).toString();
                isApi = false;
                continue;
            }
            return conn;
        }
        throw new IllegalStateException("Too many redirects");
    }

    void destroy() {
        executor.shutdownNow();
    }
}

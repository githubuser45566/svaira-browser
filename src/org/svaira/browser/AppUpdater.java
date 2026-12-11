package org.svaira.browser;

import android.app.DownloadManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Checks GitHub Releases for newer Svaira APK builds and queues downloads via system DownloadManager.
 */
final class AppUpdater {

    static final String REPO_LATEST_API = "https://api.github.com/repos/githubuser45566/svaira-browser/releases/latest";

    interface CheckCallback {
        void onResult(JSONObject result);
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

    String enqueueApkDownload(Context ctx, String apkUrl, String versionLabel) {
        if (ctx == null || apkUrl == null || (!apkUrl.startsWith("https://") && !apkUrl.startsWith("http://"))) {
            return "";
        }
        try {
            String safeVer = (versionLabel == null || versionLabel.trim().isEmpty())
                    ? "latest" : versionLabel.trim().replaceAll("[^0-9A-Za-z._-]", "");
            String fileName = "Svaira-" + safeVer + ".apk";
            DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return "";
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(apkUrl));
            req.setMimeType("application/vnd.android.package-archive");
            req.setTitle(fileName);
            req.setDescription("Svaira release update download");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            dm.enqueue(req);
            AppLogger.log("Updater", "Queued update APK via DownloadManager: " + fileName);
            return fileName;
        } catch (Exception e) {
            AppLogger.log("Updater", "DownloadManager enqueue failed: " + e.getMessage());
            return "";
        }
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

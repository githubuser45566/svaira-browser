package org.svaira.browser;

import android.content.Context;
import android.net.Uri;
import android.webkit.WebResourceResponse;

import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Fast O(label) domain + URL path/query Ad & Tracker blocker running inside shouldInterceptRequest().
 */
final class AdBlocker {

    private static final int MAX_RECENT_BLOCKS = 80;
    private static final Pattern FIRST_PARTY_AD_PATH = Pattern.compile(
            "(/pagead/|/ptracking\\b|/api/stats/ads\\b|/get_midroll_info\\b|/youtubei/v1/player/ad_break\\b|/ytcs/adinteraction\\b|/ytcs/adview\\b|/adserver/|/adunit/|/ads/adsby|/prebid[^/]*\\.js|/popunder[^/]*\\.js|/popads[^/]*\\.js)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern THIRD_PARTY_AD_PATH = Pattern.compile(
            "(/pagead/|/adserver/|/adservice/|/doubleclick/|/googlesyndication/|/vast(\\b|\\?)|/vmap(\\b|\\?)|/prebid|adsbygoogle|popunder|onclickads|taboola|outbrain|mgid|/ads/[a-z0-9_\\-]*\\.(js|json|xml|html)|/gtag/js|/gtm\\.js|fbevents\\.js|analytics\\.js)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern VIDEO_AD_QUERY = Pattern.compile(
            "(&oad=|&adformat=|&ad_type=|ad_break|instream_ad)",
            Pattern.CASE_INSENSITIVE
    );

    private final Set<String> blockedHosts = new HashSet<>();
    private final Set<String> allowlistedSites = ConcurrentHashMap.newKeySet();
    private final AtomicLong totalBlockedAllTime = new AtomicLong(0);
    private final Deque<String> recentBlocks = new ArrayDeque<>(MAX_RECENT_BLOCKS);

    AdBlocker(Context ctx) {
        loadBuiltInHosts(ctx);
    }

    private void loadBuiltInHosts(Context ctx) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                ctx.getAssets().open("filters/ad_hosts.txt"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String clean = line.trim().toLowerCase(Locale.US);
                if (clean.isEmpty() || clean.startsWith("#")) continue;
                blockedHosts.add(clean);
            }
        } catch (Exception ignored) {}
    }

    int getFilterHostCount() {
        return blockedHosts.size();
    }

    void setSiteAllowlisted(String pageOriginOrHost, boolean allowlisted) {
        if (pageOriginOrHost == null || pageOriginOrHost.trim().isEmpty()) return;
        String host = normalizeHost(pageOriginOrHost);
        if (allowlisted) allowlistedSites.add(host);
        else allowlistedSites.remove(host);
    }

    boolean isSiteAllowlisted(String pageUrl) {
        String host = extractHost(pageUrl);
        return !host.isEmpty() && allowlistedSites.contains(host);
    }

    long getTotalBlockedCount() {
        return totalBlockedAllTime.get();
    }

    boolean shouldBlockRequest(Uri requestUri, String pageUrl) {
        if (requestUri == null) return false;
        String reqHost = requestUri.getHost();
        if (reqHost == null || reqHost.isEmpty()) return false;
        String lowerHost = normalizeHost(reqHost);
        if ("app.local".equals(lowerHost)) return false;

        String pageHost = extractHost(pageUrl);
        if (!pageHost.isEmpty() && allowlistedSites.contains(pageHost)) return false;

        String rawUrl = requestUri.toString();
        boolean isFirstParty = isSameSite(lowerHost, pageHost);

        String reason = null;
        if (!lowerHost.equals(pageHost) && matchesBlockedHost(lowerHost)) {
            reason = "host:" + lowerHost;
        } else if (matchesAdUrlPattern(requestUri, rawUrl, isFirstParty)) {
            reason = "pattern:" + lowerHost + (requestUri.getPath() == null ? "" : requestUri.getPath());
        }

        if (reason != null) {
            totalBlockedAllTime.incrementAndGet();
            recordBlock(reason);
            return true;
        }
        return false;
    }

    boolean matchesAdUrlPattern(Uri uri, String rawUrl, boolean isFirstParty) {
        if (uri == null || rawUrl == null) return false;
        String path = uri.getPath();
        String query = uri.getEncodedQuery();
        String pathAndQuery = (path == null ? "" : path) + (query == null ? "" : ("?" + query));
        if (FIRST_PARTY_AD_PATH.matcher(pathAndQuery).find()) {
            return true;
        }
        if (VIDEO_AD_QUERY.matcher(pathAndQuery).find()) {
            return true;
        }
        if (!isFirstParty && THIRD_PARTY_AD_PATH.matcher(pathAndQuery).find()) {
            return true;
        }
        return false;
    }

    boolean isPopupAdUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            Uri uri = Uri.parse(url);
            String host = normalizeHost(uri.getHost());
            if (host.isEmpty() || "app.local".equals(host)) return false;
            return matchesBlockedHost(host) || FIRST_PARTY_AD_PATH.matcher(url).find();
        } catch (Exception e) {
            return false;
        }
    }

    private void recordBlock(String reason) {
        synchronized (recentBlocks) {
            while (recentBlocks.size() >= MAX_RECENT_BLOCKS) {
                recentBlocks.pollFirst();
            }
            recentBlocks.addLast(reason);
        }
        AppLogger.log("AdBlock", "Blocked " + reason);
    }

    JSONArray getRecentBlockedJson() {
        JSONArray arr = new JSONArray();
        synchronized (recentBlocks) {
            for (String item : recentBlocks) {
                arr.put(item);
            }
        }
        return arr;
    }

    boolean matchesBlockedHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String candidate = normalizeHost(host);
        while (!candidate.isEmpty()) {
            if (blockedHosts.contains(candidate)) return true;
            int dot = candidate.indexOf('.');
            if (dot < 0 || dot + 1 >= candidate.length()) break;
            candidate = candidate.substring(dot + 1);
        }
        return false;
    }

    private static final String DEFAULT_ALLOW_HEADERS =
            "x-goog-visitor-id, x-youtube-client-name, x-youtube-client-version, x-goog-authuser, x-origin, authorization, content-type, x-requested-with";

    private static Map<String, String> blockedHeaders(String requestOrigin, String allowHeaders) {
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Svaira-Blocked", "1");
        String safeOrigin = sanitizeOrigin(requestOrigin);
        String safeAllowHeaders = sanitizeAllowHeaders(allowHeaders);
        if (!safeOrigin.isEmpty()) {
            headers.put("Access-Control-Allow-Origin", safeOrigin);
            headers.put("Access-Control-Allow-Credentials", "true");
            headers.put("Vary", "Origin, Access-Control-Request-Headers");
            headers.put("Access-Control-Allow-Headers", safeAllowHeaders.isEmpty() ? DEFAULT_ALLOW_HEADERS : safeAllowHeaders);
        } else {
            headers.put("Access-Control-Allow-Origin", "*");
            headers.put("Access-Control-Allow-Headers", safeAllowHeaders.isEmpty() ? "*" : safeAllowHeaders);
        }
        headers.put("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
        headers.put("Access-Control-Max-Age", "86400");
        return Collections.unmodifiableMap(headers);
    }

    private static String sanitizeAllowHeaders(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replace('\r', ' ').replace('\n', ' ').trim();
        return cleaned.isEmpty() ? "" : cleaned + ", " + DEFAULT_ALLOW_HEADERS;
    }

    private static String sanitizeOrigin(String origin) {
        if (origin == null) return "";
        String trimmed = origin.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed) || "*".equals(trimmed)) return "";
        if (trimmed.contains("\r") || trimmed.contains("\n")) return "";
        return (trimmed.startsWith("https://") || trimmed.startsWith("http://")) ? trimmed : "";
    }

    WebResourceResponse blockedResponseFor(Uri uri) {
        return blockedResponseFor(uri, null, null, "GET");
    }

    WebResourceResponse blockedResponseFor(Uri uri, String requestOrigin) {
        return blockedResponseFor(uri, requestOrigin, null, "GET");
    }

    WebResourceResponse blockedResponseFor(Uri uri, String requestOrigin, String allowHeaders, String method) {
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return emptyBlockedResponse(requestOrigin, allowHeaders);
        }
        String path = uri != null && uri.getPath() != null ? uri.getPath().toLowerCase(Locale.US) : "";
        if (path.contains("/youtubei/v1/") || path.contains("/get_midroll_info") || path.endsWith(".json")) {
            byte[] json = "{}".getBytes(StandardCharsets.UTF_8);
            return new WebResourceResponse(
                    "application/json",
                    "UTF-8",
                    200,
                    "OK",
                    blockedHeaders(requestOrigin, allowHeaders),
                    new ByteArrayInputStream(json)
            );
        }
        if (path.endsWith(".js") || path.contains(".js?")) {
            byte[] js = "/* blocked by Svaira */\n".getBytes(StandardCharsets.UTF_8);
            return new WebResourceResponse(
                    "application/javascript",
                    "UTF-8",
                    200,
                    "OK",
                    blockedHeaders(requestOrigin, allowHeaders),
                    new ByteArrayInputStream(js)
            );
        }
        if (path.endsWith(".css")) {
            return new WebResourceResponse(
                    "text/css",
                    "UTF-8",
                    200,
                    "OK",
                    blockedHeaders(requestOrigin, allowHeaders),
                    new ByteArrayInputStream(new byte[0])
            );
        }
        return emptyBlockedResponse(requestOrigin, allowHeaders);
    }

    WebResourceResponse emptyBlockedResponse() {
        return emptyBlockedResponse(null, null);
    }

    WebResourceResponse emptyBlockedResponse(String requestOrigin, String allowHeaders) {
        return new WebResourceResponse(
                "text/plain",
                "UTF-8",
                204,
                "No Content",
                blockedHeaders(requestOrigin, allowHeaders),
                new ByteArrayInputStream(new byte[0])
        );
    }

    static String extractHost(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            Uri uri = Uri.parse(url);
            String h = uri.getHost();
            return h == null ? "" : normalizeHost(h);
        } catch (Exception e) {
            return "";
        }
    }

    static String normalizeHost(String raw) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.US);
        if (s.startsWith("www.")) s = s.substring(4);
        return s;
    }

    private static boolean isSameSite(String reqHost, String pageHost) {
        if (reqHost == null || reqHost.isEmpty() || pageHost == null || pageHost.isEmpty()) return false;
        if (reqHost.equals(pageHost) || reqHost.endsWith("." + pageHost) || pageHost.endsWith("." + reqHost)) {
            return true;
        }
        String reqBase = baseDomainHint(reqHost);
        String pageBase = baseDomainHint(pageHost);
        return !reqBase.isEmpty() && reqBase.equals(pageBase);
    }

    private static String baseDomainHint(String host) {
        String[] parts = host.split("\\.");
        if (parts.length <= 2) return host;
        String last = parts[parts.length - 1];
        String secondLast = parts[parts.length - 2];
        // Handle common 2-label ccSLDs like .co.uk, .co.in, .com.au
        if (parts.length >= 3 && last.length() == 2 && secondLast.length() <= 3) {
            return parts[parts.length - 3] + "." + secondLast + "." + last;
        }
        return secondLast + "." + last;
    }
}

package org.svaira.browser;

import android.app.DownloadManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Owns native multi-tab WebViews, Incognito lifecycle, AdBlocker interception,
 * Desktop/DarkWeb/Permission settings, and safe local asset serving.
 */
final class BrowserTabManager {

    static final String START_PAGE_URL = "https://app.local/ui/newtab.html";
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    static final class BgAwareWebView extends WebView {
        volatile boolean keepAliveInBackground = false;

        BgAwareWebView(Context ctx) {
            super(ctx);
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            if (keepAliveInBackground && visibility != View.VISIBLE) {
                super.onWindowVisibilityChanged(View.VISIBLE);
                return;
            }
            super.onWindowVisibilityChanged(visibility);
        }
    }

    static final class BrowserTab {
        final String id;
        final boolean isIncognito;
        final BgAwareWebView webView;
        volatile String url;
        volatile String title;
        boolean isLoading = false;
        int progress = 0;
        boolean desktopMode = false;
        boolean darkWeb = false;
        boolean adBlockEnabled = true;
        boolean jsEnabled = true;
        boolean backgroundPlay = false;
        volatile boolean hasMediaElement = false;
        volatile boolean hasPlayingVideo = false;
        volatile boolean hasPlayingMedia = false;
        volatile int videoWidth = 0;
        volatile int videoHeight = 0;
        final AtomicInteger blockedCounter = new AtomicInteger(0);
        volatile int blockedCount = 0;
        String groupName = "";
        final String mobileUa;

        BrowserTab(String id, boolean incognito, BgAwareWebView wv, String url, String mobileUa) {
            this.id = id;
            this.isIncognito = incognito;
            this.webView = wv;
            this.url = url;
            this.title = incognito ? "Private Tab" : "New Tab";
            this.mobileUa = mobileUa;
        }
    }

    interface HostCallbacks {
        void onActiveTabUpdated(BrowserTab tab);
        void onTabsChanged();
        void onProgressChanged(BrowserTab tab, int progress);
        void onActionScheme(String actionUrl, BrowserTab sourceTab);
        void onDownloadStarted(long dmId, String filename, String url, String mime);
        void onShowCustomView(View view, WebChromeClient.CustomViewCallback cb);
        void onHideCustomView();
        boolean onShowFileChooser(ValueCallback<Uri[]> filePathCallback, WebChromeClient.FileChooserParams params);
        void onSitePermissionPrompt(BrowserTab tab, String permissionType, String origin, Runnable onAllow, Runnable onDeny);
        void onFindMatchesUpdated(int activeOrdinal, int totalMatches);
    }

    private final Context context;
    private final FrameLayout stageContainer;
    private final BrowserDatabase db;
    private final AdBlocker adBlocker;
    private final HostCallbacks callbacks;

    private final List<BrowserTab> tabs = new ArrayList<>();
    private String activeTabId = null;

    private String cachedAdCosmeticsJs = null;
    private String cachedDarkWebJs = null;
    private String cachedMediaHelperJs = null;
    private boolean globalBackgroundPlay = false;

    BrowserTabManager(Context ctx, FrameLayout stage, BrowserDatabase db, AdBlocker adBlocker, HostCallbacks callbacks) {
        this.context = ctx;
        this.stageContainer = stage;
        this.db = db;
        this.adBlocker = adBlocker;
        this.callbacks = callbacks;
    }

    BrowserTab createTab(String rawUrl, boolean incognito, boolean switchTo) {
        String id = "tab_" + UUID.randomUUID().toString().substring(0, 8);
        String targetUrl = (rawUrl == null || rawUrl.trim().isEmpty()) ? START_PAGE_URL : rawUrl.trim();
        BgAwareWebView wv = new BgAwareWebView(context);
        wv.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));
        wv.setVisibility(View.GONE);
        stageContainer.addView(wv);

        String defaultUa = wv.getSettings().getUserAgentString();
        BrowserTab tab = new BrowserTab(id, incognito, wv, targetUrl, defaultUa);
        tab.backgroundPlay = globalBackgroundPlay;
        wv.keepAliveInBackground = globalBackgroundPlay;
        configureTabWebView(tab);
        tabs.add(tab);
        AppLogger.log("Tab", "Created tab " + id + (incognito ? " (incognito)" : "") + " -> " + targetUrl);

        if (switchTo || activeTabId == null) {
            switchToTab(id);
        } else {
            callbacks.onTabsChanged();
        }
        wv.loadUrl(targetUrl);
        return tab;
    }

    private void configureTabWebView(final BrowserTab tab) {
        WebSettings ws = tab.webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(!tab.isIncognito);
        ws.setDatabaseEnabled(!tab.isIncognito);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        ws.setSupportMultipleWindows(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(false);
        ws.setMediaPlaybackRequiresUserGesture(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ws.setSafeBrowsingEnabled(true);
        }
        if (tab.isIncognito) {
            ws.setSaveFormData(false);
            ws.setCacheMode(WebSettings.LOAD_NO_CACHE);
            CookieManager.getInstance().setAcceptThirdPartyCookies(tab.webView, false);
        }

        tab.webView.setFindListener((activeMatchOrdinal, numberOfMatches, isDoneCounting) -> {
            if (tab.id.equals(activeTabId)) {
                callbacks.onFindMatchesUpdated(activeMatchOrdinal, numberOfMatches);
            }
        });

        tab.webView.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) -> {
            if (url == null || (!url.startsWith("http://") && !url.startsWith("https://"))) return;
            try {
                String fileName = URLUtil.guessFileName(url, contentDisposition, mimetype);
                DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
                DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                req.setMimeType(mimetype);
                String cookies = CookieManager.getInstance().getCookie(url);
                if (cookies != null) req.addRequestHeader("Cookie", cookies);
                req.addRequestHeader("User-Agent", userAgent);
                req.setTitle(fileName);
                req.setDescription("Downloading via Svaira");
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                if (dm != null) {
                    long dmId = dm.enqueue(req);
                    db.recordDownload(dmId, fileName, url, mimetype, "Downloading");
                    callbacks.onDownloadStarted(dmId, fileName, url, mimetype);
                }
            } catch (Exception ignored) {}
        });

        tab.webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) return false;
                Uri u = request.getUrl();
                String scheme = u.getScheme() != null ? u.getScheme().toLowerCase(Locale.US) : "";
                if ("svaira-action".equals(scheme)) {
                    callbacks.onActionScheme(u.toString(), tab);
                    return true;
                }
                if ("http".equals(scheme) || "https".equals(scheme)) {
                    if (tab.adBlockEnabled && adBlocker.isPopupAdUrl(u.toString())
                            && (request.isRedirect() || !request.isForMainFrame())) {
                        tab.blockedCount = tab.blockedCounter.incrementAndGet();
                        AppLogger.log("AdBlock", "Blocked redirect/frame: " + u);
                        return true;
                    }
                    return false;
                }
                // Block unexpected external/intent schemes unless explicit; keeps browsing safe
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) return null;
                Uri uri = request.getUrl();
                if ("app.local".equalsIgnoreCase(uri.getHost())) {
                    return serveLocalAsset(uri.getPath());
                }
                String pageUrl = tab.url;
                Map<String, String> reqHeaders = request.getRequestHeaders();
                if ((pageUrl == null || START_PAGE_URL.equals(pageUrl)) && reqHeaders != null) {
                    String ref = findHeaderIgnoreCase(reqHeaders, "Referer");
                    if (ref != null && !ref.isEmpty()) pageUrl = ref;
                }
                if (tab.adBlockEnabled && !request.isForMainFrame() && adBlocker.shouldBlockRequest(uri, pageUrl)) {
                    tab.blockedCount = tab.blockedCounter.incrementAndGet();
                    String reqOrigin = findHeaderIgnoreCase(reqHeaders, "Origin");
                    if ((reqOrigin == null || reqOrigin.isEmpty()) && pageUrl != null && !pageUrl.isEmpty() && !START_PAGE_URL.equals(pageUrl)) {
                        try {
                            Uri pUri = Uri.parse(pageUrl);
                            if (pUri.getScheme() != null && pUri.getHost() != null) {
                                reqOrigin = pUri.getScheme() + "://" + pUri.getHost()
                                        + (pUri.getPort() > 0 ? ":" + pUri.getPort() : "");
                            }
                        } catch (Exception ignored) {}
                    }
                    String reqAllowHeaders = findHeaderIgnoreCase(reqHeaders, "Access-Control-Request-Headers");
                    return adBlocker.blockedResponseFor(uri, reqOrigin, reqAllowHeaders, request.getMethod());
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                tab.url = url;
                tab.isLoading = true;
                tab.blockedCounter.set(0);
                tab.blockedCount = 0;
                tab.hasMediaElement = false;
                tab.hasPlayingVideo = false;
                tab.hasPlayingMedia = false;
                tab.videoWidth = 0;
                tab.videoHeight = 0;
                applySiteSettingsForTab(tab, url);
                if (url != null && !url.startsWith("https://app.local/")) {
                    if (tab.adBlockEnabled) injectAssetScript(tab.webView, getAdCosmeticsJs());
                    injectAssetScript(tab.webView, getMediaHelperJs());
                    applyBgPlayJs(tab);
                }
                if (tab.id.equals(activeTabId)) callbacks.onActiveTabUpdated(tab);
                callbacks.onTabsChanged();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                tab.url = url;
                tab.isLoading = false;
                String rawTitle = view.getTitle();
                if (rawTitle != null && !rawTitle.trim().isEmpty()) {
                    tab.title = rawTitle.trim();
                }
                if (!tab.isIncognito && url != null && !url.startsWith("https://app.local/")) {
                    db.recordHistory(tab.title, url);
                }
                if (url != null && !url.startsWith("https://app.local/")) {
                    if (tab.adBlockEnabled) injectAssetScript(tab.webView, getAdCosmeticsJs());
                    if (tab.darkWeb) injectAssetScript(tab.webView, getDarkWebJs());
                    injectAssetScript(tab.webView, getMediaHelperJs());
                    applyBgPlayJs(tab);
                }
                if (tab.id.equals(activeTabId)) callbacks.onActiveTabUpdated(tab);
                callbacks.onTabsChanged();
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                if (url != null && !url.isEmpty()) {
                    tab.url = url;
                    if (!url.startsWith("https://app.local/")) {
                        if (tab.adBlockEnabled) injectAssetScript(tab.webView, getAdCosmeticsJs());
                        injectAssetScript(tab.webView, getMediaHelperJs());
                        applyBgPlayJs(tab);
                    }
                    if (tab.id.equals(activeTabId)) callbacks.onActiveTabUpdated(tab);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame() && error != null) {
                    AppLogger.log("WebView-Err", "Load error (" + error.getErrorCode() + "): "
                            + error.getDescription() + " @ " + request.getUrl());
                }
            }
        });

        tab.webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                tab.progress = newProgress;
                if (newProgress >= 10 && newProgress < 95 && tab.url != null && !tab.url.startsWith("https://app.local/")) {
                    if (tab.adBlockEnabled) injectAssetScript(tab.webView, getAdCosmeticsJs());
                    injectAssetScript(tab.webView, getMediaHelperJs());
                }
                if (tab.id.equals(activeTabId)) callbacks.onProgressChanged(tab, newProgress);
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                if (cm != null && (cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR
                        || cm.messageLevel() == ConsoleMessage.MessageLevel.WARNING)) {
                    String src = cm.sourceId() == null ? "" : cm.sourceId();
                    String msg = cm.message() == null ? "" : cm.message();
                    if (!src.startsWith("https://app.local/")
                            && !msg.contains("Permissions-Policy header: Unrecognized feature")
                            && !msg.contains("was preloaded using link preload")
                            && !msg.contains("Multiple readback operations using getImageData")) {
                        AppLogger.log("WebView-JS", "[" + cm.messageLevel() + "] " + msg
                                + " (" + src + ":" + cm.lineNumber() + ")");
                    }
                }
                return super.onConsoleMessage(cm);
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                if (title != null && !title.trim().isEmpty()) {
                    tab.title = title.trim();
                    if (tab.id.equals(activeTabId)) callbacks.onActiveTabUpdated(tab);
                    callbacks.onTabsChanged();
                }
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, android.os.Message resultMsg) {
                if (!isUserGesture) {
                    AppLogger.log("AdBlock", "Blocked non-gesture popup on " + tab.url);
                    return false;
                }
                JSONObject perms = db.getSitePermissions(tab.url);
                boolean allowPopup = perms.optBoolean("popups", false);
                if (isDialog && !allowPopup) {
                    AppLogger.log("AdBlock", "Blocked popup dialog on " + tab.url);
                    return false;
                }
                BrowserTab child = createTab(START_PAGE_URL, tab.isIncognito, true);
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(child.webView);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                JSONObject perms = db.getSitePermissions(origin);
                if (perms.optBoolean("location", false)) {
                    cb.invoke(origin, true, true);
                    return;
                }
                callbacks.onSitePermissionPrompt(tab, "location", origin,
                        () -> {
                            db.saveSitePermissionFlag(origin, "location", true);
                            cb.invoke(origin, true, true);
                        },
                        () -> cb.invoke(origin, false, false));
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                if (request == null || request.getResources() == null) return;
                Uri originUri = request.getOrigin();
                String origin = originUri != null ? originUri.toString() : tab.url;
                JSONObject perms = db.getSitePermissions(origin);
                boolean needsCam = false;
                boolean needsMic = false;
                for (String res : request.getResources()) {
                    if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)) needsCam = true;
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) needsMic = true;
                }
                if ((!needsCam || perms.optBoolean("camera", false)) && (!needsMic || perms.optBoolean("mic", false))) {
                    request.grant(request.getResources());
                    return;
                }
                final boolean reqCam = needsCam;
                final boolean reqMic = needsMic;
                String label = (reqCam && reqMic) ? "camera & microphone" : (reqCam ? "camera" : "microphone");
                callbacks.onSitePermissionPrompt(tab, label, origin,
                        () -> {
                            if (reqCam) db.saveSitePermissionFlag(origin, "camera", true);
                            if (reqMic) db.saveSitePermissionFlag(origin, "mic", true);
                            request.grant(request.getResources());
                        },
                        request::deny);
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                result.confirm();
                return true;
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                callbacks.onShowCustomView(view, callback);
            }

            @Override
            public void onHideCustomView() {
                callbacks.onHideCustomView();
            }

            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                return callbacks.onShowFileChooser(filePathCallback, fileChooserParams);
            }
        });
    }

    void applySiteSettingsForTab(BrowserTab tab, String url) {
        if (tab == null || url == null || url.startsWith("https://app.local/")) return;
        JSONObject perms = db.getSitePermissions(url);
        boolean siteAdBlock = perms.optBoolean("adblock", true);
        boolean siteDesktop = perms.optBoolean("desktopMode", false);
        boolean siteDark = perms.optBoolean("darkWeb", false);
        boolean siteJs = perms.optBoolean("jsEnabled", true);

        tab.adBlockEnabled = siteAdBlock;
        adBlocker.setSiteAllowlisted(url, !siteAdBlock);
        tab.desktopMode = siteDesktop;
        tab.darkWeb = siteDark;
        tab.jsEnabled = siteJs;

        WebSettings ws = tab.webView.getSettings();
        ws.setJavaScriptEnabled(siteJs);
        ws.setUserAgentString(siteDesktop ? DESKTOP_UA : tab.mobileUa);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ws.setForceDark(siteDark ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
        }
    }

    void setTabDesktopMode(String tabId, boolean enabled) {
        BrowserTab t = getTabById(tabId);
        if (t == null) return;
        t.desktopMode = enabled;
        db.saveSitePermissionFlag(t.url, "desktopMode", enabled);
        t.webView.getSettings().setUserAgentString(enabled ? DESKTOP_UA : t.mobileUa);
        t.webView.reload();
        if (t.id.equals(activeTabId)) callbacks.onActiveTabUpdated(t);
    }

    void setTabDarkWeb(String tabId, boolean enabled) {
        BrowserTab t = getTabById(tabId);
        if (t == null) return;
        t.darkWeb = enabled;
        db.saveSitePermissionFlag(t.url, "darkWeb", enabled);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            t.webView.getSettings().setForceDark(enabled ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
        }
        if (enabled) injectAssetScript(t.webView, getDarkWebJs());
        else t.webView.reload();
        if (t.id.equals(activeTabId)) callbacks.onActiveTabUpdated(t);
    }

    void setTabAdBlock(String tabId, boolean enabled) {
        BrowserTab t = getTabById(tabId);
        if (t == null) return;
        t.adBlockEnabled = enabled;
        adBlocker.setSiteAllowlisted(t.url, !enabled);
        db.saveSitePermissionFlag(t.url, "adblock", enabled);
        t.webView.reload();
        if (t.id.equals(activeTabId)) callbacks.onActiveTabUpdated(t);
    }

    void setGlobalBackgroundPlay(boolean enabled) {
        globalBackgroundPlay = enabled;
        for (BrowserTab t : tabs) {
            boolean effective = enabled || t.backgroundPlay;
            t.webView.keepAliveInBackground = effective;
            if (effective) t.webView.onResume();
            applyBgPlayJs(t);
        }
        AppLogger.log("BGPlay", "Global background play = " + enabled);
    }

    boolean isGlobalBackgroundPlay() {
        return globalBackgroundPlay;
    }

    void setTabBackgroundPlay(String tabId, boolean enabled) {
        BrowserTab t = getTabById(tabId);
        if (t == null) return;
        t.backgroundPlay = enabled;
        boolean effective = enabled || globalBackgroundPlay;
        t.webView.keepAliveInBackground = effective;
        if (effective) t.webView.onResume();
        applyBgPlayJs(t);
        AppLogger.log("BGPlay", "Tab " + tabId + " background play = " + enabled);
        if (t.id.equals(activeTabId)) callbacks.onActiveTabUpdated(t);
    }

    void applyBgPlayJs(BrowserTab tab) {
        if (tab == null || tab.url == null || tab.url.startsWith("https://app.local/")) return;
        boolean effective = tab.backgroundPlay || globalBackgroundPlay;
        tab.webView.keepAliveInBackground = effective;
        tab.webView.evaluateJavascript("window.__svairaSetBgPlay && window.__svairaSetBgPlay(" + effective + ");", null);
    }

    void refreshActiveTabMediaState(final Runnable onDone) {
        final BrowserTab active = getActiveTab();
        if (active == null || active.url == null || active.url.startsWith("https://app.local/")) {
            if (active != null) {
                active.hasMediaElement = false;
                active.hasPlayingVideo = false;
                active.hasPlayingMedia = false;
            }
            if (onDone != null) onDone.run();
            return;
        }
        active.webView.evaluateJavascript(
                "window.__svairaGetMediaState ? JSON.stringify(window.__svairaGetMediaState()) : ''",
                raw -> {
                    try {
                        if (raw != null && raw.length() > 2 && !"null".equals(raw)) {
                            String unquoted = new JSONArray("[" + raw + "]").getString(0);
                            if (!unquoted.isEmpty()) {
                                JSONObject st = new JSONObject(unquoted);
                                active.hasMediaElement = st.optBoolean("hasVideo", false) || st.optBoolean("playing", false);
                                active.hasPlayingVideo = st.optBoolean("playingVideo", false);
                                active.hasPlayingMedia = st.optBoolean("playing", false);
                                active.videoWidth = st.optInt("videoWidth", 0);
                                active.videoHeight = st.optInt("videoHeight", 0);
                            }
                        }
                    } catch (Exception ignored) {}
                    if (onDone != null) onDone.run();
                }
        );
    }

    void controlActiveMedia(String action) {
        BrowserTab active = getActiveTab();
        if (active != null) {
            active.webView.evaluateJavascript(
                    "window.__svairaControlMedia && window.__svairaControlMedia('" + action + "');",
                    null
            );
        }
    }

    void seekActiveMedia(int deltaSeconds) {
        BrowserTab active = getActiveTab();
        if (active != null) {
            active.webView.evaluateJavascript(
                    "window.__svairaSeekMedia && window.__svairaSeekMedia(" + deltaSeconds + ");",
                    null
            );
        }
    }

    void setPipVisualMode(BrowserTab tab, boolean enabled) {
        if (tab == null || tab.url == null || tab.url.startsWith("https://app.local/")) return;
        tab.webView.evaluateJavascript(
                "window.__svairaSetPipMode && window.__svairaSetPipMode(" + enabled + ");",
                null
        );
    }

    void restoreAfterPip(BrowserTab tab) {
        if (tab == null || tab.url == null || tab.url.startsWith("https://app.local/")) return;
        tab.webView.evaluateJavascript(
                "window.__svairaRestoreAfterPip && window.__svairaRestoreAfterPip();",
                null
        );
    }

    private static String findHeaderIgnoreCase(Map<String, String> headers, String target) {
        if (headers == null || target == null) return null;
        String exact = headers.get(target);
        if (exact != null && !exact.isEmpty()) return exact;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && target.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    boolean hasAnyBgPlayTab() {
        if (globalBackgroundPlay) return true;
        for (BrowserTab t : tabs) if (t.backgroundPlay) return true;
        return false;
    }

    boolean hasActiveMediaInBgTabs() {
        for (BrowserTab t : tabs) {
            if ((globalBackgroundPlay || t.backgroundPlay) && (t.hasPlayingMedia || t.hasMediaElement)) {
                return true;
            }
        }
        return false;
    }

    void setTabJsEnabled(String tabId, boolean enabled) {
        BrowserTab t = getTabById(tabId);
        if (t == null) return;
        t.jsEnabled = enabled;
        db.saveSitePermissionFlag(t.url, "jsEnabled", enabled);
        t.webView.getSettings().setJavaScriptEnabled(enabled);
        t.webView.reload();
    }

    void switchToTab(String tabId) {
        BrowserTab target = getTabById(tabId);
        if (target == null) return;
        activeTabId = target.id;
        for (BrowserTab t : tabs) {
            t.webView.setVisibility(t.id.equals(activeTabId) ? View.VISIBLE : View.GONE);
            if (t.id.equals(activeTabId) || t.backgroundPlay || globalBackgroundPlay) {
                t.webView.onResume();
            } else {
                t.webView.onPause();
            }
        }
        callbacks.onActiveTabUpdated(target);
        callbacks.onTabsChanged();
    }

    void closeTab(String tabId) {
        int idx = -1;
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i).id.equals(tabId)) {
                idx = i;
                break;
            }
        }
        if (idx < 0) return;
        BrowserTab removed = tabs.remove(idx);
        stageContainer.removeView(removed.webView);
        cleanupWebView(removed);

        if (removed.isIncognito && !hasIncognitoTabs()) {
            CookieManager.getInstance().removeSessionCookies(null);
            CookieManager.getInstance().flush();
        }

        if (tabs.isEmpty()) {
            createTab(START_PAGE_URL, false, true);
            return;
        }
        if (removed.id.equals(activeTabId)) {
            int nextIdx = Math.min(idx, tabs.size() - 1);
            switchToTab(tabs.get(nextIdx).id);
        } else {
            callbacks.onTabsChanged();
        }
    }

    void closeAllIncognitoTabs() {
        List<String> toClose = new ArrayList<>();
        for (BrowserTab t : tabs) {
            if (t.isIncognito) toClose.add(t.id);
        }
        for (String id : toClose) closeTab(id);
    }

    boolean hasIncognitoTabs() {
        for (BrowserTab t : tabs) if (t.isIncognito) return true;
        return false;
    }

    private void cleanupWebView(BrowserTab tab) {
        try {
            if (tab.isIncognito) {
                tab.webView.clearHistory();
                tab.webView.clearFormData();
                tab.webView.clearCache(true);
            }
            tab.webView.stopLoading();
            tab.webView.loadUrl("about:blank");
            tab.webView.destroy();
        } catch (Exception ignored) {}
    }

    BrowserTab getActiveTab() {
        return getTabById(activeTabId);
    }

    BrowserTab getTabById(String id) {
        if (id == null) return null;
        for (BrowserTab t : tabs) if (t.id.equals(id)) return t;
        return null;
    }

    List<BrowserTab> getAllTabs() {
        return tabs;
    }

    void assignTabGroup(String tabId, String groupName) {
        BrowserTab t = getTabById(tabId);
        if (t != null) t.groupName = groupName == null ? "" : groupName.trim();
    }

    JSONArray getTabsJson() {
        JSONArray arr = new JSONArray();
        for (BrowserTab t : tabs) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", t.id);
                o.put("title", t.title);
                o.put("url", t.url);
                o.put("isIncognito", t.isIncognito);
                o.put("isActive", t.id.equals(activeTabId));
                o.put("desktopMode", t.desktopMode);
                o.put("darkWeb", t.darkWeb);
                o.put("adBlockEnabled", t.adBlockEnabled);
                o.put("backgroundPlay", t.backgroundPlay || globalBackgroundPlay);
                o.put("blockedCount", t.blockedCount);
                o.put("groupName", t.groupName);
                arr.put(o);
            } catch (Exception ignored) {}
        }
        return arr;
    }

    void destroyAll() {
        for (BrowserTab t : new ArrayList<>(tabs)) {
            stageContainer.removeView(t.webView);
            cleanupWebView(t);
        }
        tabs.clear();
    }

    private void injectAssetScript(WebView wv, String js) {
        if (wv != null && js != null && !js.isEmpty()) {
            wv.evaluateJavascript(js, null);
        }
    }

    String readAssetText(String assetPath) {
        try (InputStream is = context.getAssets().open(assetPath)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
            return baos.toString(StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return "";
        }
    }

    private String getAdCosmeticsJs() {
        if (cachedAdCosmeticsJs == null) cachedAdCosmeticsJs = readAssetText("inject/ad_cosmetics.js");
        return cachedAdCosmeticsJs;
    }

    private String getDarkWebJs() {
        if (cachedDarkWebJs == null) cachedDarkWebJs = readAssetText("inject/dark_web.js");
        return cachedDarkWebJs;
    }

    private String getMediaHelperJs() {
        if (cachedMediaHelperJs == null) cachedMediaHelperJs = readAssetText("inject/media_helper.js");
        return cachedMediaHelperJs;
    }

    WebResourceResponse serveLocalAsset(String rawPath) {
        String path = rawPath == null ? "ui/newtab.html" : rawPath.replaceFirst("^/+", "");
        if (path.isEmpty()) path = "ui/newtab.html";
        if (path.contains("..") || !path.startsWith("ui/")) return null;
        try {
            InputStream is = context.getAssets().open(path);
            String mime = "text/html";
            if (path.endsWith(".js")) mime = "application/javascript";
            else if (path.endsWith(".css")) mime = "text/css";
            else if (path.endsWith(".json")) mime = "application/json";
            else if (path.endsWith(".txt")) mime = "text/plain";
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "no-store");
            return new WebResourceResponse(mime, "UTF-8", 200, "OK", headers, is);
        } catch (Exception e) {
            return null;
        }
    }
}

package org.svaira.browser;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.speech.RecognizerIntent;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Main single-Activity Android AI Browser host.
 * Native WebView tabs live inside mTabStage; only mUiOverlayWebView (app.local/ui/panel.html) receives UiBridge.
 */
public class MainActivity extends Activity {

    private static final int REQ_FILE_CHOOSER = 1001;
    private static final int REQ_VOICE_SEARCH = 1002;
    private static final int REQ_RUNTIME_PERM = 1003;

    private static final String PREF_SETTINGS = "svaira_settings";
    private static final String ACTION_PIP_REWIND = "org.svaira.browser.PIP_REWIND";
    private static final String ACTION_PIP_TOGGLE = "org.svaira.browser.PIP_TOGGLE";
    private static final String ACTION_PIP_FORWARD = "org.svaira.browser.PIP_FORWARD";

    private BrowserDatabase db;
    private AdBlocker adBlocker;
    private SecretKeyStore keyStore;
    private AiClient aiClient;
    private ReadAloudController readAloud;
    private AppUpdater appUpdater;
    private BrowserTabManager tabManager;

    private ProgressBar progressBar;
    private LinearLayout findBar;
    private LinearLayout bottomBar;
    private EditText findInput;
    private TextView findCountText;
    private FrameLayout tabStage;
    private FrameLayout customViewContainer;
    private WebView uiOverlayWebView;
    private ListView omniboxSuggestList;
    private EditText omniboxInput;
    private TextView shieldBadgeBtn;
    private TextView tabsBadgeBtn;
    private TextView bookmarkStarBtn;
    private TextView voiceClearBtn;

    private View customVideoView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private ValueCallback<Uri[]> pendingFileChooserCb;
    private Runnable pendingPermAllow;
    private Runnable pendingPermDeny;
    private long lastBackPressMs = 0;
    private long justLeftPipAtMs = 0;
    private boolean autoPipEnabled = true;
    private boolean panelVisible = false;
    private boolean inPipMode = false;
    private boolean pendingPipRestore = false;
    private boolean lastAutoPipFlag = false;
    private boolean lastPipPlayingState = false;
    private String lastPipAspectKey = "";
    private boolean suppressSuggestWatch = false;
    private final List<SuggestionItem> currentSuggestions = new ArrayList<>();
    private final Handler mediaPollHandler = new Handler(Looper.getMainLooper());
    private final Runnable mediaPollRunnable = new Runnable() {
        @Override
        public void run() {
            long delayMs = 6000L;
            if (tabManager != null) {
                BrowserTabManager.BrowserTab active = tabManager.getActiveTab();
                tabManager.refreshActiveTabMediaState(() -> runOnUiThread(MainActivity.this::updateAutoPipParams));
                if (customVideoView != null || (active != null && (active.hasMediaElement || active.hasPlayingVideo))) {
                    delayMs = 1000L;
                } else if (active != null && active.isLoading) {
                    delayMs = 2500L;
                }
            }
            mediaPollHandler.postDelayed(this, delayMs);
        }
    };

    private final BroadcastReceiver bgMediaReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || tabManager == null) return;
            String act = intent.getAction();
            if (BackgroundMediaService.BROADCAST_TOGGLE.equals(act)) {
                tabManager.controlActiveMedia("toggle");
                AppLogger.log("BGPlay", "Notification toggled playback");
            } else if (BackgroundMediaService.BROADCAST_STOP.equals(act)) {
                tabManager.setGlobalBackgroundPlay(false);
                getSharedPreferences(PREF_SETTINGS, MODE_PRIVATE).edit().putBoolean("background_play", false).apply();
                tabManager.controlActiveMedia("pause");
                BackgroundMediaService.stopService(MainActivity.this);
                AppLogger.log("BGPlay", "Stopped background play from notification");
            }
        }
    };

    private final BroadcastReceiver pipActionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || tabManager == null) return;
            String act = intent.getAction();
            if (ACTION_PIP_REWIND.equals(act)) {
                tabManager.seekActiveMedia(-10);
            } else if (ACTION_PIP_TOGGLE.equals(act)) {
                tabManager.controlActiveMedia("toggle");
                BrowserTabManager.BrowserTab t = tabManager.getActiveTab();
                if (t != null) t.hasPlayingVideo = !t.hasPlayingVideo;
                lastPipPlayingState = !lastPipPlayingState;
                if (inPipMode && isPipSupportedDevice()) {
                    try { setPictureInPictureParams(buildPipParams(false)); } catch (Throwable ignored) {}
                }
            } else if (ACTION_PIP_FORWARD.equals(act)) {
                tabManager.seekActiveMedia(10);
            }
        }
    };

    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (tabManager == null || intent == null || !Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) return;
            BrowserTabManager.BrowserTab active = tabManager.getActiveTab();
            boolean keepBg = tabManager.hasAnyBgPlayTab();
            boolean hasActiveMedia = customVideoView != null || tabManager.hasActiveMediaInBgTabs();
            if (keepBg && hasActiveMedia && active != null) {
                active.webView.keepAliveInBackground = true;
                active.webView.onResume();
                BackgroundMediaService.startOrUpdate(MainActivity.this, active.title, true);
                AppLogger.log("BGPlay", "Screen OFF — keeping media active in background");
            }
        }
    };

    private static final class SuggestionItem {
        final String label;
        final String actionType; // "ai", "search", "url"
        final String value;

        SuggestionItem(String label, String actionType, String value) {
            this.label = label;
            this.actionType = actionType;
            this.value = value;
        }
    }

    private final BroadcastReceiver downloadReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L);
            if (id < 0 || db == null) return;
            DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) {
                DownloadManager.Query q = new DownloadManager.Query().setFilterById(id);
                try (Cursor c = dm.query(q)) {
                    if (c != null && c.moveToFirst()) {
                        int stIdx = c.getColumnIndex(DownloadManager.COLUMN_STATUS);
                        int status = stIdx >= 0 ? c.getInt(stIdx) : DownloadManager.STATUS_SUCCESSFUL;
                        db.updateDownloadStatus(id, status == DownloadManager.STATUS_SUCCESSFUL ? "Completed" : "Failed");
                        emitUiEvent("window.onDownloadsUpdated && window.onDownloadsUpdated()");
                        return;
                    }
                } catch (Exception ignored) {}
            }
            db.updateDownloadStatus(id, "Completed");
            emitUiEvent("window.onDownloadsUpdated && window.onDownloadsUpdated()");
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        AppLogger.init(this);
        AppLogger.log("Lifecycle", "onCreate");

        db = new BrowserDatabase(this);
        adBlocker = new AdBlocker(this);
        AppLogger.log("AdBlock", "Loaded " + adBlocker.getFilterHostCount() + " host rules");
        keyStore = new SecretKeyStore(this);
        aiClient = new AiClient();
        appUpdater = new AppUpdater();
        readAloud = new ReadAloudController(this, (playing, index, total, rate) -> runOnUiThread(() ->
                emitUiEvent("window.onTtsState && window.onTtsState(" + playing + "," + index + "," + total + "," + rate + ")")));

        buildLayout();
        initOverlayPanelWebView();

        tabManager = new BrowserTabManager(this, tabStage, db, adBlocker, new BrowserTabManager.HostCallbacks() {
            @Override
            public void onActiveTabUpdated(BrowserTabManager.BrowserTab tab) {
                runOnUiThread(() -> {
                    syncChromeForTab(tab);
                    mediaPollHandler.removeCallbacks(mediaPollRunnable);
                    mediaPollHandler.postDelayed(mediaPollRunnable, 400);
                });
            }

            @Override
            public void onTabsChanged() {
                runOnUiThread(() -> {
                    syncTabBadge();
                    emitUiEvent("window.onTabsUpdated && window.onTabsUpdated()");
                });
            }

            @Override
            public void onProgressChanged(BrowserTabManager.BrowserTab tab, int progress) {
                runOnUiThread(() -> {
                    if (progress > 0 && progress < 100) {
                        progressBar.setVisibility(View.VISIBLE);
                        progressBar.setProgress(progress);
                    } else {
                        progressBar.setVisibility(View.GONE);
                    }
                });
            }

            @Override
            public void onActionScheme(String actionUrl, BrowserTabManager.BrowserTab sourceTab) {
                runOnUiThread(() -> handleStartPageAction(actionUrl));
            }

            @Override
            public void onDownloadStarted(long dmId, String filename, String url, String mime) {
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this, "Downloading " + filename, Toast.LENGTH_SHORT).show();
                    emitUiEvent("window.onDownloadsUpdated && window.onDownloadsUpdated()");
                });
            }

            @Override
            public void onShowCustomView(View view, WebChromeClient.CustomViewCallback cb) {
                runOnUiThread(() -> enterVideoFullscreen(view, cb));
            }

            @Override
            public void onHideCustomView() {
                runOnUiThread(() -> exitVideoFullscreen(true));
            }

            @Override
            public boolean onShowFileChooser(ValueCallback<Uri[]> filePathCallback, WebChromeClient.FileChooserParams params) {
                if (pendingFileChooserCb != null) pendingFileChooserCb.onReceiveValue(null);
                pendingFileChooserCb = filePathCallback;
                try {
                    Intent intent = params.createIntent();
                    startActivityForResult(intent, REQ_FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    pendingFileChooserCb = null;
                    return false;
                }
            }

            @Override
            public void onSitePermissionPrompt(BrowserTabManager.BrowserTab tab, String permissionType, String origin, Runnable onAllow, Runnable onDeny) {
                runOnUiThread(() -> showSitePermissionDialog(permissionType, origin, onAllow, onDeny));
            }

            @Override
            public void onFindMatchesUpdated(int activeOrdinal, int totalMatches) {
                runOnUiThread(() -> {
                    String display = totalMatches > 0 ? ((activeOrdinal + 1) + "/" + totalMatches) : "0/0";
                    findCountText.setText(display);
                });
            }
        });

        IntentFilter dlFilter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        IntentFilter bgFilter = new IntentFilter();
        bgFilter.addAction(BackgroundMediaService.BROADCAST_TOGGLE);
        bgFilter.addAction(BackgroundMediaService.BROADCAST_STOP);
        IntentFilter pipFilter = new IntentFilter();
        pipFilter.addAction(ACTION_PIP_REWIND);
        pipFilter.addAction(ACTION_PIP_TOGGLE);
        pipFilter.addAction(ACTION_PIP_FORWARD);
        IntentFilter screenFilter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) {
            // 0x2 = Context.RECEIVER_EXPORTED, 0x4 = Context.RECEIVER_NOT_EXPORTED (absent from API 30 compile jar)
            registerReceiver(downloadReceiver, dlFilter, 2);
            registerReceiver(bgMediaReceiver, bgFilter, 4);
            registerReceiver(pipActionReceiver, pipFilter, 4);
            registerReceiver(screenOffReceiver, screenFilter, 2);
        } else {
            registerReceiver(downloadReceiver, dlFilter);
            registerReceiver(bgMediaReceiver, bgFilter);
            registerReceiver(pipActionReceiver, pipFilter);
            registerReceiver(screenOffReceiver, screenFilter);
        }

        SharedPreferences initPrefs = getSharedPreferences(PREF_SETTINGS, MODE_PRIVATE);
        boolean defaultBgPlay = initPrefs.getBoolean("background_play", true);
        autoPipEnabled = initPrefs.getBoolean("auto_pip", true);
        tabManager.setGlobalBackgroundPlay(defaultBgPlay);

        String launchUrl = extractIntentUrl(getIntent());
        tabManager.createTab(launchUrl, false, true);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String url = extractIntentUrl(intent);
        if (url != null && !url.isEmpty() && tabManager != null) {
            tabManager.createTab(url, false, true);
        }
    }

    private String extractIntentUrl(Intent intent) {
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getDataString() != null) {
            return intent.getDataString();
        }
        return BrowserTabManager.START_PAGE_URL;
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    private void buildLayout() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#090b10"));

        // 1. Progress bar
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar);

        // 2. Native Find-in-Page Bar
        findBar = new LinearLayout(this);
        findBar.setOrientation(LinearLayout.HORIZONTAL);
        findBar.setGravity(Gravity.CENTER_VERTICAL);
        findBar.setBackgroundColor(Color.parseColor("#111726"));
        findBar.setPadding(dp(10), dp(6), dp(10), dp(6));
        findBar.setVisibility(View.GONE);

        findInput = new EditText(this);
        findInput.setHint("Find in page...");
        findInput.setHintTextColor(Color.parseColor("#7a869a"));
        findInput.setTextColor(Color.WHITE);
        findInput.setTextSize(14);
        findInput.setSingleLine(true);
        findInput.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        findInput.setBackgroundColor(Color.TRANSPARENT);
        findInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_NEXT
                    || actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                BrowserTabManager.BrowserTab t = tabManager != null ? tabManager.getActiveTab() : null;
                if (t != null) t.webView.findNext(true);
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams findIpLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        findBar.addView(findInput, findIpLp);

        findCountText = new TextView(this);
        findCountText.setText("0/0");
        findCountText.setTextColor(Color.parseColor("#94a3b8"));
        findCountText.setTextSize(12);
        findCountText.setPadding(dp(8), 0, dp(8), 0);
        findBar.addView(findCountText);

        findBar.addView(makeBarButton("▲", v -> {
            BrowserTabManager.BrowserTab t = tabManager.getActiveTab();
            if (t != null) t.webView.findNext(false);
        }));
        findBar.addView(makeBarButton("▼", v -> {
            BrowserTabManager.BrowserTab t = tabManager.getActiveTab();
            if (t != null) t.webView.findNext(true);
        }));
        findBar.addView(makeBarButton("✕", v -> closeFindBar()));

        findInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                BrowserTabManager.BrowserTab t = tabManager.getActiveTab();
                if (t != null) t.webView.findAllAsync(s != null ? s.toString() : "");
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        root.addView(findBar);

        // 3. Center Frame (Tab Stage + Overlay Panel + Autocomplete List + Custom Video Fullscreen)
        FrameLayout centerFrame = new FrameLayout(this);
        centerFrame.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        tabStage = new FrameLayout(this);
        tabStage.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        centerFrame.addView(tabStage);

        uiOverlayWebView = new WebView(this);
        uiOverlayWebView.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        uiOverlayWebView.setBackgroundColor(Color.TRANSPARENT);
        uiOverlayWebView.setVisibility(View.GONE);
        centerFrame.addView(uiOverlayWebView);

        omniboxSuggestList = new ListView(this);
        omniboxSuggestList.setBackgroundColor(Color.parseColor("#111726"));
        omniboxSuggestList.setDividerHeight(1);
        omniboxSuggestList.setVisibility(View.GONE);
        FrameLayout.LayoutParams sugLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        omniboxSuggestList.setLayoutParams(sugLp);
        omniboxSuggestList.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= currentSuggestions.size()) return;
            SuggestionItem item = currentSuggestions.get(position);
            omniboxSuggestList.setVisibility(View.GONE);
            omniboxInput.clearFocus();
            hideKeyboard();
            if ("ai".equals(item.actionType)) {
                launchAiQueryInPanel(item.value, false);
            } else if ("search".equals(item.actionType)) {
                navigateActiveTab(buildSearchUrl(item.value));
            } else {
                navigateActiveTab(item.value);
            }
        });
        centerFrame.addView(omniboxSuggestList);

        customViewContainer = new FrameLayout(this);
        customViewContainer.setBackgroundColor(Color.BLACK);
        customViewContainer.setVisibility(View.GONE);
        centerFrame.addView(customViewContainer);

        root.addView(centerFrame);

        // 4. Bottom Thumb-Friendly Chrome Bar
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setBackgroundColor(Color.parseColor("#0f131c"));
        bottomBar.setPadding(dp(6), dp(6), dp(6), dp(6));

        shieldBadgeBtn = makeBarButton("🛡", v -> openPanelView("site"));
        shieldBadgeBtn.setTextSize(13);
        bottomBar.addView(shieldBadgeBtn);

        // Omnibox pill container
        LinearLayout omniBoxWrap = new LinearLayout(this);
        omniBoxWrap.setOrientation(LinearLayout.HORIZONTAL);
        omniBoxWrap.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(Color.parseColor("#1b2232"));
        pillBg.setCornerRadius(dp(20));
        pillBg.setStroke(dp(1), Color.parseColor("#2a344b"));
        omniBoxWrap.setBackground(pillBg);
        omniBoxWrap.setPadding(dp(10), dp(2), dp(6), dp(2));
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        boxLp.setMargins(dp(4), 0, dp(4), 0);

        omniboxInput = new EditText(this);
        omniboxInput.setHint("Search, URL, or @ai...");
        omniboxInput.setHintTextColor(Color.parseColor("#7b8aa5"));
        omniboxInput.setTextColor(Color.WHITE);
        omniboxInput.setTextSize(13.5f);
        omniboxInput.setSingleLine(true);
        omniboxInput.setEllipsize(TextUtils.TruncateAt.END);
        omniboxInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        omniboxInput.setSelectAllOnFocus(true);
        omniboxInput.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout.LayoutParams omniLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        omniBoxWrap.addView(omniboxInput, omniLp);

        voiceClearBtn = makeBarButton("🎙", v -> {
            if (omniboxInput.hasFocus() && omniboxInput.getText() != null && omniboxInput.getText().length() > 0) {
                omniboxInput.setText("");
            } else {
                startVoiceInput();
            }
        });
        voiceClearBtn.setPadding(dp(4), dp(4), dp(4), dp(4));
        omniBoxWrap.addView(voiceClearBtn);

        bookmarkStarBtn = makeBarButton("☆", v -> toggleActiveBookmark());
        bookmarkStarBtn.setPadding(dp(4), dp(4), dp(4), dp(4));
        omniBoxWrap.addView(bookmarkStarBtn);

        bottomBar.addView(omniBoxWrap, boxLp);

        bottomBar.addView(makeBarButton("✦", v -> openPanelView("copilot")));

        tabsBadgeBtn = makeBarButton("1", v -> openPanelView("tabs"));
        tabsBadgeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable tabPillBg = new GradientDrawable();
        tabPillBg.setCornerRadius(dp(8));
        tabPillBg.setStroke(dp(2), Color.parseColor("#64748b"));
        tabsBadgeBtn.setBackground(tabPillBg);
        tabsBadgeBtn.setMinWidth(dp(28));
        bottomBar.addView(tabsBadgeBtn);

        bottomBar.addView(makeBarButton("⋮", this::showOverflowMenu));

        root.addView(bottomBar);
        setContentView(root);

        wireOmniboxBehavior();
    }

    private TextView makeBarButton(String label, View.OnClickListener onClick) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(Color.parseColor("#e2e8f0"));
        btn.setTextSize(15);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(7), dp(6), dp(7), dp(6));
        btn.setOnClickListener(onClick);
        return btn;
    }

    private void wireOmniboxBehavior() {
        omniboxInput.setOnFocusChangeListener((v, hasFocus) -> {
            BrowserTabManager.BrowserTab tab = tabManager != null ? tabManager.getActiveTab() : null;
            if (hasFocus) {
                suppressSuggestWatch = true;
                if (tab != null && tab.url != null && !tab.url.startsWith("https://app.local/")) {
                    omniboxInput.setText(tab.url);
                    omniboxInput.selectAll();
                } else {
                    omniboxInput.setText("");
                }
                suppressSuggestWatch = false;
                voiceClearBtn.setText(omniboxInput.getText().length() > 0 ? "✕" : "🎙");
            } else {
                omniboxSuggestList.setVisibility(View.GONE);
                voiceClearBtn.setText("🎙");
                if (tab != null) updateOmniboxDisplayUrl(tab);
            }
        });

        omniboxInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (suppressSuggestWatch || !omniboxInput.hasFocus()) return;
                String q = s != null ? s.toString().trim() : "";
                voiceClearBtn.setText(q.isEmpty() ? "🎙" : "✕");
                refreshOmniboxSuggestions(q);
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        omniboxInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_SEARCH
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                String raw = omniboxInput.getText() != null ? omniboxInput.getText().toString().trim() : "";
                omniboxSuggestList.setVisibility(View.GONE);
                omniboxInput.clearFocus();
                hideKeyboard();
                handleOmniboxSubmit(raw);
                return true;
            }
            return false;
        });
    }

    private void refreshOmniboxSuggestions(String q) {
        currentSuggestions.clear();
        if (q.isEmpty()) {
            omniboxSuggestList.setVisibility(View.GONE);
            return;
        }
        String strippedAi = q.replaceFirst("^(?:@ai\\s+|\\?\\s*)", "").trim();
        if (!strippedAi.isEmpty()) {
            currentSuggestions.add(new SuggestionItem("✦ Ask AI: " + strippedAi, "ai", strippedAi));
        }
        currentSuggestions.add(new SuggestionItem("🔍 Search (" + getSearchEngineLabel() + "): " + q, "search", q));

        JSONArray bms = db.getBookmarksJson(q);
        for (int i = 0; i < Math.min(3, bms.length()); i++) {
            JSONObject o = bms.optJSONObject(i);
            if (o != null) currentSuggestions.add(new SuggestionItem("★ " + o.optString("title"), "url", o.optString("url")));
        }
        JSONArray hist = db.getHistoryJson(q, 4);
        for (int i = 0; i < hist.length(); i++) {
            JSONObject o = hist.optJSONObject(i);
            if (o != null) currentSuggestions.add(new SuggestionItem("🕒 " + o.optString("title") + " — " + o.optString("domain"), "url", o.optString("url")));
        }

        List<String> labels = new ArrayList<>();
        for (SuggestionItem item : currentSuggestions) labels.add(item.label);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(Color.parseColor("#e2e8f0"));
                tv.setTextSize(13.5f);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                return tv;
            }
        };
        omniboxSuggestList.setAdapter(adapter);
        omniboxSuggestList.setVisibility(View.VISIBLE);
    }

    private void handleOmniboxSubmit(String raw) {
        if (raw == null || raw.trim().isEmpty()) return;
        String q = raw.trim();
        if ("@ai".equalsIgnoreCase(q)) {
            openPanelView("copilot");
            return;
        }
        if (q.length() >= 4 && "@ai ".equalsIgnoreCase(q.substring(0, 4))) {
            launchAiQueryInPanel(q.substring(4).trim(), false);
            return;
        }
        if (q.startsWith("?")) {
            String prompt = q.substring(1).trim();
            if (!prompt.isEmpty()) launchAiQueryInPanel(prompt, true);
            return;
        }
        if (looksLikeUrl(q)) {
            navigateActiveTab(normalizeUrl(q));
            return;
        }
        // Standard web search + optional AI Answer card alongside search results
        navigateActiveTab(buildSearchUrl(q));
        if (shouldShowAiAnswerWithSearch(q)) {
            launchAiQueryInPanel(q, true);
        }
    }

    private boolean shouldShowAiAnswerWithSearch(String q) {
        SharedPreferences prefs = getSharedPreferences(PREF_SETTINGS, MODE_PRIVATE);
        if (!prefs.getBoolean("auto_ai_on_search", true)) return false;
        String provider = prefs.getString("ai_provider", "gemini");
        if (!keyStore.hasKey(provider)) return false;
        String lower = q.toLowerCase(Locale.US);
        return lower.endsWith("?")
                || lower.matches("^(what|why|how|when|where|who|which|compare|explain|summarize|define|difference|best|vs)\\b.*")
                || q.split("\\s+").length >= 4;
    }

    static boolean looksLikeUrl(String raw) {
        String s = raw.trim();
        if (s.contains(" ")) return false;
        String lower = s.toLowerCase(Locale.US);
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("app://")) return true;
        return s.matches("^[a-zA-Z0-9-]+(\\.[a-zA-Z0-9-]+)+(:\\d+)?(/.*)?$");
    }

    static String normalizeUrl(String raw) {
        String s = raw.trim();
        if (s.startsWith("app://")) return "https://app.local/" + s.substring(6);
        if (s.startsWith("http://") || s.startsWith("https://")) return s;
        return "https://" + s;
    }

    private String getSearchEngineId() {
        return getSharedPreferences(PREF_SETTINGS, MODE_PRIVATE).getString("search_engine", "duckduckgo");
    }

    private String getSearchEngineLabel() {
        switch (getSearchEngineId()) {
            case "google": return "Google";
            case "brave": return "Brave";
            case "startpage": return "Startpage";
            default: return "DuckDuckGo";
        }
    }

    private String buildSearchUrl(String query) {
        try {
            String enc = URLEncoder.encode(query, StandardCharsets.UTF_8.name());
            switch (getSearchEngineId()) {
                case "google": return "https://www.google.com/search?q=" + enc;
                case "brave": return "https://search.brave.com/search?q=" + enc;
                case "startpage": return "https://www.startpage.com/do/search?query=" + enc;
                default: return "https://duckduckgo.com/?q=" + enc;
            }
        } catch (Exception e) {
            return "https://duckduckgo.com/";
        }
    }

    private void navigateActiveTab(String url) {
        closePanelView();
        BrowserTabManager.BrowserTab tab = tabManager.getActiveTab();
        if (tab == null) tab = tabManager.createTab(url, false, true);
        else tab.webView.loadUrl(url);
    }

    private void launchAiQueryInPanel(String prompt, boolean compactAnswerCard) {
        openPanelView("copilot");
        String js = "window.onExternalAiQuery && window.onExternalAiQuery("
                + JSONObject.quote(prompt) + "," + compactAnswerCard + ");";
        emitUiEvent(js);
    }

    private void handleStartPageAction(String actionUrl) {
        try {
            Uri uri = Uri.parse(actionUrl);
            String action = uri.getHost();
            if ("navigate".equals(action)) {
                String u = uri.getQueryParameter("url");
                if (u != null && !u.isEmpty()) navigateActiveTab(normalizeUrl(u));
            } else if ("omnibox".equals(action)) {
                String q = uri.getQueryParameter("q");
                if (q != null && !q.isEmpty()) handleOmniboxSubmit(q);
            } else if ("ai".equals(action)) {
                String q = uri.getQueryParameter("q");
                if (q != null && !q.isEmpty()) launchAiQueryInPanel(q, false);
                else openPanelView("copilot");
            } else if ("panel".equals(action)) {
                String view = uri.getQueryParameter("view");
                openPanelView(view != null ? view : "copilot");
            }
        } catch (Exception ignored) {}
    }

    private void initOverlayPanelWebView() {
        WebSettings ws = uiOverlayWebView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        uiOverlayWebView.addJavascriptInterface(new UiBridge(), "SvairaBridge");
        uiOverlayWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                result.confirm();
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String defaultValue, JsPromptResult result) {
                final EditText input = new EditText(MainActivity.this);
                input.setText(defaultValue != null ? defaultValue : "");
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setView(input)
                        .setPositiveButton("OK", (d, w) -> result.confirm(input.getText().toString()))
                        .setNegativeButton("Cancel", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                if (cm != null && cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    AppLogger.log("Panel-JS", cm.message() + " (" + cm.sourceId() + ":" + cm.lineNumber() + ")");
                }
                return super.onConsoleMessage(cm);
            }
        });
        uiOverlayWebView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request != null && request.getUrl() != null && "app.local".equalsIgnoreCase(request.getUrl().getHost())) {
                    return tabManager != null ? tabManager.serveLocalAsset(request.getUrl().getPath()) : null;
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true; // Panel never navigates off app.local
            }
        });
        uiOverlayWebView.loadUrl("https://app.local/ui/panel.html");
    }

    private void openPanelView(String viewName) {
        panelVisible = true;
        uiOverlayWebView.setVisibility(View.VISIBLE);
        uiOverlayWebView.bringToFront();
        emitUiEvent("window.openPanelView && window.openPanelView(" + JSONObject.quote(viewName) + ");");
    }

    private void closePanelView() {
        panelVisible = false;
        uiOverlayWebView.setVisibility(View.GONE);
    }

    private void syncChromeForTab(BrowserTabManager.BrowserTab tab) {
        if (tab == null) return;
        updateOmniboxDisplayUrl(tab);
        boolean isHttps = tab.url != null && tab.url.startsWith("https://");
        String shieldText = tab.isIncognito ? "🕶" : (isHttps ? "🔒" : "🛡");
        if (tab.blockedCount > 0) shieldText = "🛡" + tab.blockedCount;
        shieldBadgeBtn.setText(shieldText);
        boolean bm = tab.url != null && !tab.url.startsWith("https://app.local/") && db.isBookmarked(tab.url);
        bookmarkStarBtn.setText(bm ? "★" : "☆");
        bookmarkStarBtn.setTextColor(bm ? Color.parseColor("#facc15") : Color.parseColor("#94a3b8"));
    }

    private void updateOmniboxDisplayUrl(BrowserTabManager.BrowserTab tab) {
        if (omniboxInput.hasFocus()) return;
        suppressSuggestWatch = true;
        if (tab.url == null || tab.url.startsWith("https://app.local/")) {
            omniboxInput.setText("");
            omniboxInput.setHint(tab.isIncognito ? "Private Tab — Search or @ai..." : "Search, URL, or @ai...");
        } else {
            String host = AdBlocker.extractHost(tab.url);
            omniboxInput.setText(host.isEmpty() ? tab.url : host);
        }
        suppressSuggestWatch = false;
    }

    private void syncTabBadge() {
        if (tabManager == null) return;
        int n = tabManager.getAllTabs().size();
        BrowserTabManager.BrowserTab active = tabManager.getActiveTab();
        tabsBadgeBtn.setText(String.valueOf(Math.max(1, n)));
        tabsBadgeBtn.setTextColor(active != null && active.isIncognito
                ? Color.parseColor("#c084fc")
                : Color.parseColor("#e2e8f0"));
    }

    private void toggleActiveBookmark() {
        BrowserTabManager.BrowserTab tab = tabManager.getActiveTab();
        if (tab == null || tab.url == null || tab.url.startsWith("https://app.local/")) return;
        if (db.isBookmarked(tab.url)) {
            db.removeBookmark(tab.url);
            Toast.makeText(this, "Removed bookmark", Toast.LENGTH_SHORT).show();
        } else {
            db.upsertBookmark(tab.title, tab.url, "General");
            Toast.makeText(this, "Bookmarked!", Toast.LENGTH_SHORT).show();
        }
        syncChromeForTab(tab);
        emitUiEvent("window.onLibraryUpdated && window.onLibraryUpdated()");
    }

    private void showOverflowMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        BrowserTabManager.BrowserTab active = tabManager.getActiveTab();
        menu.getMenu().add(0, 1, 0, "← Back Page").setEnabled(active != null && active.webView.canGoBack());
        menu.getMenu().add(0, 10, 1, "→ Forward Page").setEnabled(active != null && active.webView.canGoForward());
        menu.getMenu().add(0, 2, 2, "↻ Reload Page");
        menu.getMenu().add(0, 3, 3, "📖 Reader Mode & Read Aloud");
        menu.getMenu().add(0, 4, 4, "✦ Ask This Page / Summarize");
        menu.getMenu().add(0, 5, 5, "+ New Tab");
        menu.getMenu().add(0, 6, 6, "🕶 New Private Tab");
        menu.getMenu().add(0, 7, 7, "🔍 Find in Page");
        menu.getMenu().add(0, 8, 8, (active != null && active.desktopMode ? "✔ " : "") + "🖥 Desktop Site");
        menu.getMenu().add(0, 9, 9, (active != null && active.darkWeb ? "✔ " : "") + "🌙 Dark Web Mode");
        boolean bgOn = active != null && (active.backgroundPlay || tabManager.isGlobalBackgroundPlay());
        menu.getMenu().add(0, 13, 10, "📺 Picture-in-Picture (PiP)");
        menu.getMenu().add(0, 14, 11, (bgOn ? "✔ " : "") + "🎧 Background Play");
        menu.getMenu().add(0, 11, 12, "★ Bookmarks / History / Downloads");
        menu.getMenu().add(0, 15, 13, "📋 Diagnostic Logs");
        menu.getMenu().add(0, 16, 14, "⬆ Check for Updates");
        menu.getMenu().add(0, 12, 15, "⚙ AI & Browser Settings");
        menu.setOnMenuItemClickListener(item -> {
            BrowserTabManager.BrowserTab t = tabManager.getActiveTab();
            switch (item.getItemId()) {
                case 1: if (t != null && t.webView.canGoBack()) t.webView.goBack(); break;
                case 10: if (t != null && t.webView.canGoForward()) t.webView.goForward(); break;
                case 2: if (t != null) t.webView.reload(); break;
                case 3: openPanelView("reader"); break;
                case 4: openPanelView("copilot"); break;
                case 5: tabManager.createTab(BrowserTabManager.START_PAGE_URL, false, true); break;
                case 6: tabManager.createTab(BrowserTabManager.START_PAGE_URL, true, true); break;
                case 7: openFindBar(); break;
                case 8: if (t != null) tabManager.setTabDesktopMode(t.id, !t.desktopMode); break;
                case 9: if (t != null) tabManager.setTabDarkWeb(t.id, !t.darkWeb); break;
                case 13: enterPipMode(); break;
                case 14:
                    boolean nextBg = !(t != null && (t.backgroundPlay || tabManager.isGlobalBackgroundPlay()));
                    toggleBackgroundPlayState(nextBg);
                    break;
                case 11: openPanelView("library"); break;
                case 15: openPanelView("logs"); break;
                case 16:
                    openPanelView("settings");
                    emitUiEvent("window.triggerUpdateCheck && window.triggerUpdateCheck();");
                    break;
                case 12: openPanelView("settings"); break;
            }
            return true;
        });
        menu.show();
    }

    private void openFindBar() {
        findBar.setVisibility(View.VISIBLE);
        findInput.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT);
    }

    private void closeFindBar() {
        findBar.setVisibility(View.GONE);
        findInput.setText("");
        findCountText.setText("0/0");
        BrowserTabManager.BrowserTab t = tabManager.getActiveTab();
        if (t != null) t.webView.clearMatches();
        hideKeyboard();
    }

    private void startVoiceInput() {
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak search query or AI question");
            startActivityForResult(intent, REQ_VOICE_SEARCH);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Voice recognition service unavailable on device", Toast.LENGTH_SHORT).show();
        }
    }

    private void showSitePermissionDialog(String permLabel, String origin, Runnable onAllow, Runnable onDeny) {
        new AlertDialog.Builder(this)
                .setTitle("Site Permission Request")
                .setMessage(origin + " requests access to " + permLabel + ".")
                .setPositiveButton("Allow", (d, w) -> {
                    if (Build.VERSION.SDK_INT >= 23) {
                        List<String> needed = new ArrayList<>();
                        if (permLabel.contains("location")
                                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                            needed.add(Manifest.permission.ACCESS_FINE_LOCATION);
                        }
                        if (permLabel.contains("camera")
                                && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                            needed.add(Manifest.permission.CAMERA);
                        }
                        if (permLabel.contains("microphone")
                                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            needed.add(Manifest.permission.RECORD_AUDIO);
                        }
                        if (!needed.isEmpty()) {
                            if (pendingPermDeny != null) pendingPermDeny.run();
                            pendingPermAllow = onAllow;
                            pendingPermDeny = onDeny;
                            requestPermissions(needed.toArray(new String[0]), REQ_RUNTIME_PERM);
                            return;
                        }
                    }
                    onAllow.run();
                })
                .setNegativeButton("Block", (d, w) -> onDeny.run())
                .setOnCancelListener(d -> onDeny.run())
                .show();
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus != null) {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
    }

    private void emitUiEvent(String js) {
        if (uiOverlayWebView != null) {
            uiOverlayWebView.post(() -> uiOverlayWebView.evaluateJavascript(js, null));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER) {
            Uri[] res = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                    int count = data.getClipData().getItemCount();
                    res = new Uri[count];
                    for (int i = 0; i < count; i++) {
                        res[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    res = new Uri[]{data.getData()};
                } else {
                    res = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
                }
            } else {
                res = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            }
            if (pendingFileChooserCb != null) {
                pendingFileChooserCb.onReceiveValue(res);
                pendingFileChooserCb = null;
            }
        } else if (requestCode == REQ_VOICE_SEARCH && resultCode == RESULT_OK && data != null) {
            ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (matches != null && !matches.isEmpty()) {
                handleOmniboxSubmit(matches.get(0));
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RUNTIME_PERM) {
            boolean allGranted = grantResults.length > 0;
            for (int r : grantResults) {
                if (r != PackageManager.PERMISSION_GRANTED) {
                    allGranted = false;
                    break;
                }
            }
            if (allGranted && pendingPermAllow != null) {
                pendingPermAllow.run();
            } else if (!allGranted && pendingPermDeny != null) {
                pendingPermDeny.run();
            }
            pendingPermAllow = null;
            pendingPermDeny = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (customVideoView != null) {
            exitVideoFullscreen(true);
            return;
        }
        if (omniboxSuggestList.getVisibility() == View.VISIBLE) {
            omniboxSuggestList.setVisibility(View.GONE);
            omniboxInput.clearFocus();
            return;
        }
        if (findBar.getVisibility() == View.VISIBLE) {
            closeFindBar();
            return;
        }
        if (panelVisible) {
            closePanelView();
            return;
        }
        BrowserTabManager.BrowserTab tab = tabManager.getActiveTab();
        if (tab != null && tab.webView.canGoBack()) {
            tab.webView.goBack();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackPressMs < 1800) {
            super.onBackPressed();
        } else {
            lastBackPressMs = now;
            Toast.makeText(this, "Press back again to exit", Toast.LENGTH_SHORT).show();
        }
    }

    @SuppressWarnings("deprecation")
    private void applyImmersiveSystemUi(boolean immersive) {
        try {
            View decor = getWindow() != null ? getWindow().getDecorView() : null;
            if (decor == null) return;
            if (immersive) {
                decor.setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                );
            } else {
                decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            }
        } catch (Throwable ignored) {}
    }

    private void enterVideoFullscreen(View view, WebChromeClient.CustomViewCallback cb) {
        if (customVideoView != null) {
            if (cb != null) cb.onCustomViewHidden();
            return;
        }
        closePanelView();
        if (findBar != null) findBar.setVisibility(View.GONE);
        if (omniboxSuggestList != null) omniboxSuggestList.setVisibility(View.GONE);
        if (progressBar != null) progressBar.setVisibility(View.GONE);
        if (bottomBar != null) bottomBar.setVisibility(View.GONE);
        hideKeyboard();

        customVideoView = view;
        customViewCallback = cb;
        customViewContainer.addView(
                view,
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        );
        customViewContainer.setVisibility(View.VISIBLE);
        if (!inPipMode) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            applyImmersiveSystemUi(true);
        }
        AppLogger.log("Fullscreen", "Entered landscape video fullscreen");
        updateAutoPipParams();
    }

    private void exitVideoFullscreen(boolean invokeCallback) {
        if (customVideoView != null) {
            customViewContainer.removeView(customVideoView);
            customVideoView = null;
        }
        customViewContainer.setVisibility(View.GONE);
        if (invokeCallback && customViewCallback != null) {
            try { customViewCallback.onCustomViewHidden(); } catch (Throwable ignored) {}
        }
        customViewCallback = null;
        if (!inPipMode) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            applyImmersiveSystemUi(false);
        }
        if (bottomBar != null) {
            bottomBar.setVisibility(inPipMode ? View.GONE : View.VISIBLE);
        }
        AppLogger.log("Fullscreen", "Exited video fullscreen");
        updateAutoPipParams();
    }

    private boolean isPipSupportedDevice() {
        return Build.VERSION.SDK_INT >= 26
                && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    private Rational computePipAspectRatio(BrowserTabManager.BrowserTab active) {
        if (active != null && active.videoWidth > 0 && active.videoHeight > 0) {
            double ratio = (double) active.videoWidth / (double) active.videoHeight;
            if (ratio < 0.45) ratio = 0.45;
            if (ratio > 2.35) ratio = 2.35;
            return new Rational((int) Math.round(ratio * 100.0), 100);
        }
        return new Rational(16, 9);
    }

    private PictureInPictureParams buildPipParams(boolean autoEnter) {
        BrowserTabManager.BrowserTab active = tabManager != null ? tabManager.getActiveTab() : null;
        boolean isPlaying = customVideoView != null || (active != null && active.hasPlayingVideo);
        PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                .setAspectRatio(computePipAspectRatio(active));
        if (Build.VERSION.SDK_INT >= 26) {
            List<RemoteAction> actions = new ArrayList<>();
            int piFlags = Build.VERSION.SDK_INT >= 23
                    ? (PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent rewPi = PendingIntent.getBroadcast(this, 11, new Intent(ACTION_PIP_REWIND).setPackage(getPackageName()), piFlags);
            PendingIntent togPi = PendingIntent.getBroadcast(this, 12, new Intent(ACTION_PIP_TOGGLE).setPackage(getPackageName()), piFlags);
            PendingIntent fwdPi = PendingIntent.getBroadcast(this, 13, new Intent(ACTION_PIP_FORWARD).setPackage(getPackageName()), piFlags);
            actions.add(new RemoteAction(Icon.createWithResource(this, android.R.drawable.ic_media_rew), "Rewind 10s", "Rewind 10 seconds", rewPi));
            actions.add(new RemoteAction(
                    Icon.createWithResource(this, isPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play),
                    isPlaying ? "Pause" : "Play",
                    isPlaying ? "Pause playback" : "Resume playback",
                    togPi));
            actions.add(new RemoteAction(Icon.createWithResource(this, android.R.drawable.ic_media_ff), "Forward 10s", "Forward 10 seconds", fwdPi));
            builder.setActions(actions);
        }
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                builder.getClass().getMethod("setAutoEnterEnabled", boolean.class).invoke(builder, autoEnter);
            } catch (Throwable ignored) {}
        }
        return builder.build();
    }

    private boolean isScreenInteractive() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void updateAutoPipParams() {
        if (!isPipSupportedDevice()) return;
        BrowserTabManager.BrowserTab active = tabManager != null ? tabManager.getActiveTab() : null;
        boolean isPlaying = customVideoView != null || (active != null && active.hasPlayingVideo);
        boolean autoEnter = autoPipEnabled && isPlaying;
        Rational r = computePipAspectRatio(active);
        String aspectKey = r.getNumerator() + ":" + r.getDenominator();
        if (autoEnter == lastAutoPipFlag && isPlaying == lastPipPlayingState && aspectKey.equals(lastPipAspectKey)) {
            return;
        }
        boolean armedChanged = (autoEnter != lastAutoPipFlag);
        lastAutoPipFlag = autoEnter;
        lastPipPlayingState = isPlaying;
        lastPipAspectKey = aspectKey;
        try {
            setPictureInPictureParams(buildPipParams(autoEnter));
            if (armedChanged) AppLogger.log("PiP", "Auto-PiP armed=" + autoEnter);
        } catch (Throwable ignored) {}
    }

    private void enterPipMode() {
        if (!isPipSupportedDevice()) {
            Toast.makeText(this, "Picture-in-Picture is unavailable on this Android version", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            closePanelView();
            if (findBar != null) findBar.setVisibility(View.GONE);
            if (omniboxSuggestList != null) omniboxSuggestList.setVisibility(View.GONE);
            if (progressBar != null) progressBar.setVisibility(View.GONE);
            if (bottomBar != null) bottomBar.setVisibility(View.GONE);
            hideKeyboard();
            inPipMode = true;
            BrowserTabManager.BrowserTab active = tabManager != null ? tabManager.getActiveTab() : null;
            if (active != null) {
                active.webView.keepAliveInBackground = true;
                active.webView.onResume();
                if (customVideoView == null) {
                    tabManager.setPipVisualMode(active, true);
                }
            }
            AppLogger.log("PiP", "enterPictureInPictureMode requested");
            enterPictureInPictureMode(buildPipParams(false));
        } catch (Exception e) {
            inPipMode = false;
            BrowserTabManager.BrowserTab active = tabManager != null ? tabManager.getActiveTab() : null;
            if (active != null && tabManager != null) {
                active.webView.keepAliveInBackground = active.backgroundPlay || tabManager.isGlobalBackgroundPlay();
                tabManager.setPipVisualMode(active, false);
            }
            if (bottomBar != null && customVideoView == null) bottomBar.setVisibility(View.VISIBLE);
            AppLogger.log("PiP", "Failed to enter PiP: " + e.getMessage());
            Toast.makeText(this, "Could not enter PiP mode", Toast.LENGTH_SHORT).show();
        }
    }

    private void toggleBackgroundPlayState(boolean enabled) {
        if (tabManager == null) return;
        tabManager.setGlobalBackgroundPlay(enabled);
        getSharedPreferences(PREF_SETTINGS, MODE_PRIVATE).edit().putBoolean("background_play", enabled).apply();
        BrowserTabManager.BrowserTab active = tabManager.getActiveTab();
        if (active != null) tabManager.setTabBackgroundPlay(active.id, enabled);
        if (!enabled) BackgroundMediaService.stopService(this);
        updateAutoPipParams();
        Toast.makeText(this, enabled ? "Background Play ON" : "Background Play OFF", Toast.LENGTH_SHORT).show();
        emitUiEvent("window.onTabsUpdated && window.onTabsUpdated()");
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (tabManager == null || !autoPipEnabled) return;
        if (Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode()) return;
        if (!isScreenInteractive()) return;
        BrowserTabManager.BrowserTab active = tabManager.getActiveTab();
        boolean hasVideo = customVideoView != null || (active != null && active.hasPlayingVideo);
        if (hasVideo && isPipSupportedDevice()) {
            AppLogger.log("PiP", "Auto-entering PiP on user leave (video active)");
            enterPipMode();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        inPipMode = isInPictureInPictureMode;
        if (isInPictureInPictureMode) {
            justLeftPipAtMs = 0;
            pendingPipRestore = false;
        } else {
            justLeftPipAtMs = System.currentTimeMillis();
            pendingPipRestore = true;
        }
        if (bottomBar != null) {
            bottomBar.setVisibility((isInPictureInPictureMode || customVideoView != null) ? View.GONE : View.VISIBLE);
        }
        BrowserTabManager.BrowserTab active = tabManager != null ? tabManager.getActiveTab() : null;
        if (isInPictureInPictureMode) {
            closePanelView();
            if (findBar != null) findBar.setVisibility(View.GONE);
            if (omniboxSuggestList != null) omniboxSuggestList.setVisibility(View.GONE);
            if (progressBar != null) progressBar.setVisibility(View.GONE);
            hideKeyboard();
            if (active != null && tabManager != null) {
                active.webView.keepAliveInBackground = true;
                active.webView.onResume();
                if (customVideoView == null) {
                    tabManager.setPipVisualMode(active, true);
                }
            }
        } else {
            if (active != null && tabManager != null) {
                active.webView.keepAliveInBackground = active.backgroundPlay || tabManager.isGlobalBackgroundPlay();
                tabManager.setPipVisualMode(active, false);
            }
            if (customVideoView != null) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                applyImmersiveSystemUi(true);
            }
        }
        AppLogger.log("PiP", "onPictureInPictureModeChanged: " + isInPictureInPictureMode);
    }

    @Override
    protected void onResume() {
        super.onResume();
        inPipMode = Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode();
        if (!inPipMode) justLeftPipAtMs = 0;
        if (bottomBar != null) {
            bottomBar.setVisibility((inPipMode || customVideoView != null) ? View.GONE : View.VISIBLE);
        }
        if (customVideoView != null && !inPipMode) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            applyImmersiveSystemUi(true);
        }
        if (tabManager != null) {
            BrowserTabManager.BrowserTab active = tabManager.getActiveTab();
            if (active != null) {
                active.webView.keepAliveInBackground = inPipMode || active.backgroundPlay || tabManager.isGlobalBackgroundPlay();
                active.webView.onResume();
                if (!inPipMode && pendingPipRestore) {
                    pendingPipRestore = false;
                    tabManager.restoreAfterPip(active);
                }
            }
        }
        BackgroundMediaService.stopService(this);
        mediaPollHandler.removeCallbacks(mediaPollRunnable);
        mediaPollHandler.postDelayed(mediaPollRunnable, 1200);
        AppLogger.log("Lifecycle", "onResume");
    }

    @Override
    protected void onPause() {
        mediaPollHandler.removeCallbacks(mediaPollRunnable);
        boolean isPip = (Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode()) || inPipMode;
        boolean keepBg = tabManager != null && tabManager.hasAnyBgPlayTab();
        boolean hasActiveMedia = customVideoView != null || (tabManager != null && tabManager.hasActiveMediaInBgTabs());
        BrowserTabManager.BrowserTab active = tabManager != null ? tabManager.getActiveTab() : null;
        if (!isPip) {
            if (keepBg && hasActiveMedia && active != null) {
                active.webView.keepAliveInBackground = true;
                active.webView.onResume();
                BackgroundMediaService.startOrUpdate(this, active.title, true);
            } else if (active != null) {
                active.webView.onPause();
            }
        }
        AppLogger.log("Lifecycle", "onPause (pip=" + isPip + ", bgPlay=" + keepBg + ", activeMedia=" + hasActiveMedia + ")");
        super.onPause();
    }

    @Override
    protected void onStop() {
        inPipMode = Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode();
        boolean keepBg = tabManager != null && tabManager.hasAnyBgPlayTab();
        boolean hasActiveMedia = customVideoView != null || (tabManager != null && tabManager.hasActiveMediaInBgTabs());
        BrowserTabManager.BrowserTab active = tabManager != null ? tabManager.getActiveTab() : null;
        boolean screenOn = isScreenInteractive();
        boolean dismissedPip = screenOn && justLeftPipAtMs > 0 && (System.currentTimeMillis() - justLeftPipAtMs) < 2000L;
        if (!inPipMode && active != null && tabManager != null) {
            tabManager.setPipVisualMode(active, false);
            if (dismissedPip || !keepBg || !hasActiveMedia) {
                active.webView.keepAliveInBackground = false;
                if (dismissedPip) tabManager.controlActiveMedia("pause");
                active.webView.onPause();
                if (dismissedPip || !hasActiveMedia) BackgroundMediaService.stopService(this);
            } else {
                active.webView.keepAliveInBackground = true;
                active.webView.onResume();
                BackgroundMediaService.startOrUpdate(this, active.title, true);
            }
        }
        AppLogger.log("Lifecycle", "onStop (pip=" + inPipMode + ", bgPlay=" + keepBg + ", activeMedia=" + hasActiveMedia + ", dismissedPip=" + dismissedPip + ")");
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        mediaPollHandler.removeCallbacks(mediaPollRunnable);
        try { unregisterReceiver(downloadReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(bgMediaReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(pipActionReceiver); } catch (Exception ignored) {}
        try { unregisterReceiver(screenOffReceiver); } catch (Exception ignored) {}
        BackgroundMediaService.stopService(this);
        if (appUpdater != null) appUpdater.destroy();
        if (aiClient != null) aiClient.cancelAll();
        if (readAloud != null) readAloud.destroy();
        if (tabManager != null) tabManager.destroyAll();
        if (uiOverlayWebView != null) uiOverlayWebView.destroy();
        AppLogger.log("Lifecycle", "onDestroy");
        super.onDestroy();
    }

    /**
     * Trusted JavaScript bridge mounted EXCLUSIVELY on https://app.local/ui/panel.html.
     */
    final class UiBridge {

        @JavascriptInterface
        public void closePanel() {
            runOnUiThread(MainActivity.this::closePanelView);
        }

        @JavascriptInterface
        public String getActiveTabInfoJson() {
            BrowserTabManager.BrowserTab t = tabManager.getActiveTab();
            if (t == null) return "{}";
            try {
                JSONObject o = new JSONObject();
                o.put("id", t.id);
                o.put("title", t.title);
                o.put("url", t.url);
                o.put("isIncognito", t.isIncognito);
                o.put("desktopMode", t.desktopMode);
                o.put("darkWeb", t.darkWeb);
                o.put("adBlockEnabled", t.adBlockEnabled);
                o.put("jsEnabled", t.jsEnabled);
                o.put("backgroundPlay", t.backgroundPlay || tabManager.isGlobalBackgroundPlay());
                o.put("hasPlayingVideo", t.hasPlayingVideo);
                o.put("pipSupported", isPipSupportedDevice());
                o.put("filterHostCount", adBlocker.getFilterHostCount());
                o.put("blockedCount", t.blockedCount);
                o.put("totalBlockedAllTime", adBlocker.getTotalBlockedCount());
                o.put("sitePermissions", db.getSitePermissions(t.url));
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void extractActivePage(final String mode) {
            runOnUiThread(() -> {
                BrowserTabManager.BrowserTab t = tabManager.getActiveTab();
                if (t == null || t.url == null || t.url.startsWith("https://app.local/")) {
                    emitUiEvent("window.onPageExtracted && window.onPageExtracted(" + JSONObject.quote(mode) + ", null);");
                    return;
                }
                String scriptPath = "reader".equals(mode) ? "inject/reader_extractor.js" : "inject/page_extractor.js";
                String script = tabManager.readAssetText(scriptPath);
                t.webView.evaluateJavascript(script, resultJson -> {
                    String safePayload = (resultJson == null || "null".equals(resultJson)) ? "null" : resultJson;
                    emitUiEvent("window.onPageExtracted && window.onPageExtracted(" + JSONObject.quote(mode) + ", " + safePayload + ");");
                });
            });
        }

        @JavascriptInterface
        public void runPageAction(final String actionName, final String argJson) {
            runOnUiThread(() -> {
                BrowserTabManager.BrowserTab t = tabManager.getActiveTab();
                if (t == null) return;
                String base = tabManager.readAssetText("inject/page_actions.js");
                String call = base + "\nwindow.__svairaPageAction && window.__svairaPageAction("
                        + JSONObject.quote(actionName) + "," + JSONObject.quote(argJson) + ");";
                t.webView.evaluateJavascript(call, null);
            });
        }

        @JavascriptInterface
        public void streamAiChat(final String requestId, final String systemPrompt, final String messagesJson) {
            SharedPreferences prefs = getSharedPreferences(PREF_SETTINGS, MODE_PRIVATE);
            String provider = prefs.getString("ai_provider", "gemini");
            String model = prefs.getString("ai_model_" + provider, "");
            String customUrl = prefs.getString("ai_custom_url", "");
            String apiKey = keyStore.getApiKey(provider);
            JSONArray msgs;
            try {
                msgs = new JSONArray(messagesJson);
            } catch (Exception e) {
                msgs = new JSONArray();
            }
            aiClient.streamChat(requestId, provider, model, apiKey, customUrl, systemPrompt, msgs, new AiClient.StreamListener() {
                @Override
                public void onChunk(String reqId, String textDelta) {
                    emitUiEvent("window.onAiStreamChunk && window.onAiStreamChunk("
                            + JSONObject.quote(reqId) + "," + JSONObject.quote(textDelta) + ");");
                }

                @Override
                public void onDone(String reqId, String fullText) {
                    emitUiEvent("window.onAiStreamDone && window.onAiStreamDone("
                            + JSONObject.quote(reqId) + "," + JSONObject.quote(fullText) + ");");
                }

                @Override
                public void onError(String reqId, String errorMessage) {
                    AppLogger.log("AI", "Stream error (" + reqId + "): " + errorMessage);
                    emitUiEvent("window.onAiStreamError && window.onAiStreamError("
                            + JSONObject.quote(reqId) + "," + JSONObject.quote(errorMessage) + ");");
                }
            });
        }

        @JavascriptInterface
        public void cancelAiStream() {
            aiClient.cancelAll();
        }

        @JavascriptInterface
        public String getTabsJson() {
            return tabManager.getTabsJson().toString();
        }

        @JavascriptInterface
        public void switchTab(String tabId) {
            runOnUiThread(() -> {
                tabManager.switchToTab(tabId);
                closePanelView();
            });
        }

        @JavascriptInterface
        public void createTab(String url, boolean incognito) {
            runOnUiThread(() -> {
                tabManager.createTab(url, incognito, true);
                closePanelView();
            });
        }

        @JavascriptInterface
        public void closeTab(String tabId) {
            runOnUiThread(() -> tabManager.closeTab(tabId));
        }

        @JavascriptInterface
        public void closeAllIncognito() {
            runOnUiThread(() -> tabManager.closeAllIncognitoTabs());
        }

        @JavascriptInterface
        public void applyTabGroups(String mappingJson) {
            runOnUiThread(() -> {
                try {
                    JSONObject obj = new JSONObject(mappingJson);
                    java.util.Iterator<String> keys = obj.keys();
                    while (keys.hasNext()) {
                        String tid = keys.next();
                        tabManager.assignTabGroup(tid, obj.optString(tid, ""));
                    }
                    emitUiEvent("window.onTabsUpdated && window.onTabsUpdated();");
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void toggleSiteFlag(String flagName, boolean value) {
            runOnUiThread(() -> {
                BrowserTabManager.BrowserTab t = tabManager.getActiveTab();
                if (t == null) return;
                if ("adblock".equals(flagName)) tabManager.setTabAdBlock(t.id, value);
                else if ("desktopMode".equals(flagName)) tabManager.setTabDesktopMode(t.id, value);
                else if ("darkWeb".equals(flagName)) tabManager.setTabDarkWeb(t.id, value);
                else if ("jsEnabled".equals(flagName)) tabManager.setTabJsEnabled(t.id, value);
                else if ("backgroundPlay".equals(flagName)) {
                    toggleBackgroundPlayState(value);
                }
                else db.saveSitePermissionFlag(t.url, flagName, value);
            });
        }

        @JavascriptInterface
        public void enterPiP() {
            runOnUiThread(MainActivity.this::enterPipMode);
        }

        @JavascriptInterface
        public void toggleBackgroundPlay(boolean enabled) {
            runOnUiThread(() -> toggleBackgroundPlayState(enabled));
        }

        @JavascriptInterface
        public String getRecentBlockedAdsJson() {
            return adBlocker.getRecentBlockedJson().toString();
        }

        @JavascriptInterface
        public String getAppVersionName() {
            return AppUpdater.getInstalledVersion(MainActivity.this);
        }

        @JavascriptInterface
        public void checkForAppUpdate() {
            appUpdater.checkLatestRelease(MainActivity.this, result ->
                    emitUiEvent("window.onAppUpdateChecked && window.onAppUpdateChecked(" + result.toString() + ");"));
        }

        @JavascriptInterface
        public void downloadAppUpdate(final String apkUrl, final String releaseUrl, final String versionLabel) {
            runOnUiThread(() -> {
                String queuedFile = appUpdater.enqueueApkDownload(MainActivity.this, apkUrl, versionLabel);
                if (!queuedFile.isEmpty()) {
                    Toast.makeText(MainActivity.this, "Downloading " + queuedFile + " to Downloads", Toast.LENGTH_LONG).show();
                    emitUiEvent("window.onAppUpdateProgress && window.onAppUpdateProgress(100,"
                            + JSONObject.quote("Downloading " + queuedFile + " — tap notification when complete.") + ");");
                } else if (releaseUrl != null && !releaseUrl.isEmpty()) {
                    navigateActiveTab(releaseUrl);
                    closePanelView();
                } else {
                    emitUiEvent("window.onAppUpdateProgress && window.onAppUpdateProgress(0,"
                            + JSONObject.quote("Could not start update download.") + ");");
                }
            });
        }

        @JavascriptInterface
        public String getLogsJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("path", AppLogger.getLogFilePath());
                o.put("lines", AppLogger.getLogsJsonArray());
                return o.toString();
            } catch (Exception e) {
                return "{\"path\":\"\",\"lines\":[]}";
            }
        }

        @JavascriptInterface
        public void clearLogs() {
            AppLogger.clear();
            emitUiEvent("window.onLogsUpdated && window.onLogsUpdated()");
        }

        @JavascriptInterface
        public void copyLogs() {
            runOnUiThread(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("Svaira Logs", AppLogger.getLogsText()));
                        Toast.makeText(MainActivity.this, "Copied logs to clipboard", Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "Failed copying logs", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public String getBookmarksJson(String query) {
            return db.getBookmarksJson(query).toString();
        }

        @JavascriptInterface
        public void removeBookmark(String url) {
            db.removeBookmark(url);
            runOnUiThread(() -> syncChromeForTab(tabManager.getActiveTab()));
        }

        @JavascriptInterface
        public String getHistoryJson(String query) {
            return db.getHistoryJson(query, 150).toString();
        }

        @JavascriptInterface
        public void clearHistory() {
            db.clearHistory();
        }

        @JavascriptInterface
        public void deleteHistoryEntry(String url) {
            db.deleteHistoryEntry(url);
        }

        @JavascriptInterface
        public String getDownloadsJson() {
            return db.getDownloadsJson().toString();
        }

        @JavascriptInterface
        public void deleteDownloadRecord(long id) {
            db.deleteDownloadRecord(id);
        }

        @JavascriptInterface
        public void copyText(String label, String text) {
            runOnUiThread(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText(label != null ? label : "Svaira", text != null ? text : ""));
                        Toast.makeText(MainActivity.this, "Copied to clipboard", Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void shareUrl(String title, String url) {
            runOnUiThread(() -> {
                if (url == null || url.trim().isEmpty()) return;
                try {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    if (title != null && !title.trim().isEmpty()) {
                        send.putExtra(Intent.EXTRA_SUBJECT, title.trim());
                    }
                    send.putExtra(Intent.EXTRA_TEXT, url.trim());
                    startActivity(Intent.createChooser(send, "Share page"));
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void openUrl(String url) {
            runOnUiThread(() -> navigateActiveTab(normalizeUrl(url)));
        }

        @JavascriptInterface
        public void startReadAloud(String chunksJson, int startIdx) {
            List<String> list = new ArrayList<>();
            try {
                JSONArray arr = new JSONArray(chunksJson);
                for (int i = 0; i < arr.length(); i++) list.add(arr.optString(i, ""));
            } catch (Exception ignored) {}
            readAloud.start(list, startIdx);
        }

        @JavascriptInterface public void toggleReadAloud() { readAloud.pauseOrResume(); }
        @JavascriptInterface public void stepReadAloud(int delta) { readAloud.step(delta); }
        @JavascriptInterface public void setReadAloudRate(float rate) { readAloud.setRate(rate); }
        @JavascriptInterface public void stopReadAloud() { readAloud.stop(); }

        @JavascriptInterface
        public String getSettingsJson() {
            SharedPreferences prefs = getSharedPreferences(PREF_SETTINGS, MODE_PRIVATE);
            try {
                JSONObject o = new JSONObject();
                o.put("provider", prefs.getString("ai_provider", "gemini"));
                o.put("geminiModel", prefs.getString("ai_model_gemini", "gemini-2.5-flash"));
                o.put("openaiModel", prefs.getString("ai_model_openai", "gpt-4o-mini"));
                o.put("anthropicModel", prefs.getString("ai_model_anthropic", "claude-sonnet-4-20250514"));
                o.put("openrouterModel", prefs.getString("ai_model_openrouter", "google/gemini-2.5-flash"));
                o.put("customModel", prefs.getString("ai_model_custom", ""));
                o.put("customUrl", prefs.getString("ai_custom_url", ""));
                o.put("searchEngine", prefs.getString("search_engine", "duckduckgo"));
                o.put("autoAiOnSearch", prefs.getBoolean("auto_ai_on_search", true));
                o.put("autoPip", prefs.getBoolean("auto_pip", true));
                o.put("backgroundPlay", prefs.getBoolean("background_play", true));
                JSONObject keys = new JSONObject();
                for (String p : new String[]{"gemini", "openai", "anthropic", "openrouter", "custom"}) {
                    keys.put(p, keyStore.getMaskedKey(p));
                }
                o.put("maskedKeys", keys);
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void saveSettings(String settingsJson) {
            try {
                JSONObject o = new JSONObject(settingsJson);
                SharedPreferences.Editor ed = getSharedPreferences(PREF_SETTINGS, MODE_PRIVATE).edit();
                if (o.has("provider")) ed.putString("ai_provider", o.optString("provider", "gemini"));
                if (o.has("geminiModel")) ed.putString("ai_model_gemini", o.optString("geminiModel"));
                if (o.has("openaiModel")) ed.putString("ai_model_openai", o.optString("openaiModel"));
                if (o.has("anthropicModel")) ed.putString("ai_model_anthropic", o.optString("anthropicModel"));
                if (o.has("openrouterModel")) ed.putString("ai_model_openrouter", o.optString("openrouterModel"));
                if (o.has("customModel")) ed.putString("ai_model_custom", o.optString("customModel"));
                if (o.has("customUrl")) ed.putString("ai_custom_url", o.optString("customUrl"));
                if (o.has("searchEngine")) ed.putString("search_engine", o.optString("searchEngine", "duckduckgo"));
                if (o.has("autoAiOnSearch")) ed.putBoolean("auto_ai_on_search", o.optBoolean("autoAiOnSearch", true));
                if (o.has("autoPip")) {
                    boolean ap = o.optBoolean("autoPip", true);
                    ed.putBoolean("auto_pip", ap);
                    runOnUiThread(() -> {
                        autoPipEnabled = ap;
                        updateAutoPipParams();
                    });
                }
                if (o.has("backgroundPlay")) {
                    boolean bg = o.optBoolean("backgroundPlay", true);
                    ed.putBoolean("background_play", bg);
                    runOnUiThread(() -> {
                        tabManager.setGlobalBackgroundPlay(bg);
                        updateAutoPipParams();
                    });
                }
                ed.apply();
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void saveApiKey(String provider, String plainKey) {
            keyStore.saveApiKey(provider, plainKey);
        }
    }
}

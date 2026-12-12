const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const ROOT = path.resolve(__dirname, '..');
const OmniboxRouter = require(path.join(ROOT, 'assets/ui/omnibox_router.js'));
const AiPrompts = require(path.join(ROOT, 'assets/ui/ai_prompts.js'));
const PageExtractor = require(path.join(ROOT, 'assets/inject/page_extractor.js'));
const ReaderExtractor = require(path.join(ROOT, 'assets/inject/reader_extractor.js'));

test('1. OmniboxRouter routes URLs, @ai, ?, search-only, and search+AI answers accurately', () => {
    assert.strictEqual(OmniboxRouter.looksLikeUrl('github.com/trending'), true);
    assert.strictEqual(OmniboxRouter.looksLikeUrl('what is quic protocol'), false);
    assert.strictEqual(OmniboxRouter.normalizeUrl('example.org'), 'https://example.org');

    const aiCmd = OmniboxRouter.classifyOmniboxInput('@ai summarize quantum tunneling', { hasApiKey: true });
    assert.strictEqual(aiCmd.kind, 'ai_only');
    assert.strictEqual(aiCmd.aiPrompt, 'summarize quantum tunneling');

    const questionCmd = OmniboxRouter.classifyOmniboxInput('how does http3 reduce latency?', {
        searchEngine: 'brave',
        autoAiOnSearch: true,
        hasApiKey: true
    });
    assert.strictEqual(questionCmd.kind, 'search_plus_ai');
    assert.ok(questionCmd.url.startsWith('https://search.brave.com/search?q='));
    assert.strictEqual(questionCmd.aiPrompt, 'how does http3 reduce latency?');

    const noKeySearch = OmniboxRouter.classifyOmniboxInput('how does http3 reduce latency?', {
        searchEngine: 'google',
        autoAiOnSearch: true,
        hasApiKey: false
    });
    assert.strictEqual(noKeySearch.kind, 'search');
    assert.ok(noKeySearch.url.startsWith('https://www.google.com/search?q='));
});

test('2. AiPrompts builds prompts, exports safe CSV tables, groups tabs with fallback, and escapes XSS in Markdown', () => {
    const csv = AiPrompts.tablesToCsv([[['Name', 'Score, Value'], ['Alice "A"', '95']]]);
    assert.ok(csv.includes('"Score, Value"'));
    assert.ok(csv.includes('"Alice ""A"""'));

    const html = AiPrompts.renderSafeMarkdown('**Summary** <script>alert(1)</script>\n- Item 1');
    assert.ok(html.includes('<strong>Summary</strong>'));
    assert.ok(!html.includes('<script>alert(1)</script>'));
    assert.ok(html.includes('&lt;script&gt;'));

    const tabs = [
        { id: 't1', title: 'Android WebView Docs', url: 'https://developer.android.com/webview' },
        { id: 't2', title: 'Wireless Headphones Deal', url: 'https://amazon.in/dp/123' }
    ];
    const parsed = AiPrompts.parseTabGroupResponse('```json\n{"t1":"Android Dev"}\n```', OmniboxRouter.heuristicTabGroup, tabs);
    assert.strictEqual(parsed.t1, 'Android Dev');
    assert.strictEqual(parsed.t2, 'Shopping');
});

test('3. PageExtractor & ReaderExtractor extract article blocks and ignore nav/footer clutter', () => {
    const mkNode = (tag, text, opts = {}) => ({
        tagName: tag.toUpperCase(),
        textContent: text,
        getAttribute: () => opts.attr || null,
        closest: (sel) => (opts.inNav && sel.includes('nav')) ? {} : null,
        querySelectorAll: (q) => opts.children || []
    });

    const p1 = mkNode('p', 'Svaira combines native Android WebView performance with encrypted Cloud AI keys.');
    const p2 = mkNode('p', 'Navigation link clutter to ignore cleanly.', { inNav: true });
    const h1 = mkNode('h1', 'Introducing Svaira AI');
    const row1 = mkNode('tr', '', { children: [mkNode('th', 'Engine'), mkNode('th', 'Model')] });
    const row2 = mkNode('tr', '', { children: [mkNode('td', 'Gemini'), mkNode('td', '2.5 Flash')] });
    const tbl = mkNode('table', '', { children: [row1, row2] });

    const mockDoc = {
        title: 'Introducing Svaira AI — Blog',
        activeElement: null,
        querySelector: (sel) => {
            if (sel === 'h1') return h1;
            if (sel.includes('article')) return {
                querySelectorAll: () => [h1, p1, p2],
                innerText: p1.textContent
            };
            return null;
        },
        querySelectorAll: (sel) => {
            if (sel === 'table') return [tbl];
            if (sel === 'h1, h2, h3') return [h1];
            return [];
        }
    };
    const ctx = PageExtractor.extractPageContext(mockDoc, { location: { href: 'https://example.org/post' } });
    assert.ok(ctx.text.includes('encrypted Cloud AI keys'));
    assert.ok(!ctx.text.includes('Navigation link clutter'));
    assert.strictEqual(ctx.tables.length, 1);
    assert.deepStrictEqual(ctx.tables[0][1], ['Gemini', '2.5 Flash']);

    const reader = ReaderExtractor.extractReaderArticle(mockDoc, { location: { href: 'https://example.org/post' } });
    assert.strictEqual(reader.title, 'Introducing Svaira AI');
    assert.ok(reader.blocks.some(b => b.tag === 'p' && b.text.includes('encrypted Cloud AI')));
});

test('4. Security, Privacy, AdBlocker, KeyStore, Cloud AI Providers & APK Scaffold Invariants', () => {
    const mainJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/MainActivity.java'), 'utf8');
    const tabMgrJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/BrowserTabManager.java'), 'utf8');
    const adBlockJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/AdBlocker.java'), 'utf8');
    const keyStoreJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/SecretKeyStore.java'), 'utf8');
    const aiJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/AiClient.java'), 'utf8');
    const adHosts = fs.readFileSync(path.join(ROOT, 'assets/filters/ad_hosts.txt'), 'utf8');

    // UiBridge strictly mounted ONLY on trusted panel WebView, never on tab WebViews
    assert.ok(mainJava.includes('uiOverlayWebView.addJavascriptInterface(new UiBridge(), "SvairaBridge")'));
    assert.ok(!tabMgrJava.includes('addJavascriptInterface'), 'Tab WebViews must never expose addJavascriptInterface');

    // Incognito isolation
    assert.ok(tabMgrJava.includes('if (!tab.isIncognito') && tabMgrJava.includes('db.recordHistory'));
    assert.ok(tabMgrJava.includes('tab.webView.clearHistory()'));
    assert.ok(tabMgrJava.includes('removeSessionCookies'));

    // Encrypted KeyStore + All 4 Cloud AI providers
    assert.ok(keyStoreJava.includes('AES/GCM/NoPadding') && keyStoreJava.includes('AndroidKeyStore'));
    assert.ok(aiJava.includes('generativelanguage.googleapis.com'));
    assert.ok(aiJava.includes('api.openai.com/v1/chat/completions'));
    assert.ok(aiJava.includes('api.anthropic.com/v1/messages'));
    assert.ok(aiJava.includes('openrouter.ai/api/v1/chat/completions'));

    // AdBlocker host coverage
    assert.ok(adBlockJava.includes('shouldInterceptRequest') || mainJava.includes('shouldInterceptRequest'));
    assert.ok(adHosts.includes('doubleclick.net') && adHosts.includes('googlesyndication.com'));
});

test('5. Upgraded AdBlocker Rules, Cosmetics, MediaHelper PiP & Background Play Invariants', () => {
    const manifest = fs.readFileSync(path.join(ROOT, 'AndroidManifest.xml'), 'utf8');
    const stringsXml = fs.readFileSync(path.join(ROOT, 'res/values/strings.xml'), 'utf8');
    const newtabHtml = fs.readFileSync(path.join(ROOT, 'assets/ui/newtab.html'), 'utf8');
    const mainJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/MainActivity.java'), 'utf8');
    const tabMgrJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/BrowserTabManager.java'), 'utf8');
    const adBlockJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/AdBlocker.java'), 'utf8');
    const bgServiceJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/BackgroundMediaService.java'), 'utf8');
    const adHosts = fs.readFileSync(path.join(ROOT, 'assets/filters/ad_hosts.txt'), 'utf8')
        .split('\n').map(s => s.trim()).filter(s => s && !s.startsWith('#'));
    const cosmeticsJs = fs.readFileSync(path.join(ROOT, 'assets/inject/ad_cosmetics.js'), 'utf8');
    const mediaHelperJs = fs.readFileSync(path.join(ROOT, 'assets/inject/media_helper.js'), 'utf8');

    assert.ok(manifest.includes('package="org.svaira.browser"'));
    assert.ok(stringsXml.includes('<string name="app_name">Svaira</string>'));
    assert.ok(newtabHtml.includes('Your Web. Your Rules.'));
    assert.ok(adHosts.length >= 800, 'Expected >= 800 cleaned ad hosts');
    assert.ok(!adHosts.includes('bing.com') && !adHosts.includes('t.co'), 'Must not block search/shorteners');
    assert.ok(adBlockJava.includes('matchesAdUrlPattern') && adBlockJava.includes('blockedResponseFor'));
    assert.ok(adBlockJava.includes('getRecentBlockedJson') && adBlockJava.includes('AppLogger.log("AdBlock"'));
    assert.ok(cosmeticsJs.includes('MutationObserver') && cosmeticsJs.includes('.ytp-skip-ad-button'));

    assert.ok(manifest.includes('android:supportsPictureInPicture="true"'));
    assert.ok(manifest.includes('BackgroundMediaService') && manifest.includes('mediaPlayback'));
    assert.ok(mainJava.includes('enterPictureInPictureMode') && mainJava.includes('onUserLeaveHint'));
    assert.ok(mainJava.includes('onPictureInPictureModeChanged'));
    assert.ok(tabMgrJava.includes('class BgAwareWebView') && tabMgrJava.includes('onWindowVisibilityChanged'));
    assert.ok(bgServiceJava.includes('FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK'));
    assert.ok(mediaHelperJs.includes('__svairaSetBgPlay') && mediaHelperJs.includes('__svairaGetMediaState'));
});

test('6. Diagnostic AppLogger & Panel UI Controls for PiP, Background Play & Logs', () => {
    const loggerJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/AppLogger.java'), 'utf8');
    const mainJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/MainActivity.java'), 'utf8');
    const panelHtml = fs.readFileSync(path.join(ROOT, 'assets/ui/panel.html'), 'utf8');
    const panelJs = fs.readFileSync(path.join(ROOT, 'assets/ui/panel.js'), 'utf8');

    assert.ok(loggerJava.includes('svaira_debug.log') && loggerJava.includes('[REDACTED]'));
    assert.ok(mainJava.includes('public String getLogsJson()') && mainJava.includes('public void copyLogs()'));
    assert.ok(mainJava.includes('public void clearLogs()') && mainJava.includes('public void enterPiP()'));
    assert.ok(mainJava.includes('public void toggleBackgroundPlay('));

    assert.ok(panelHtml.includes('data-view="logs"') && panelHtml.includes('id="view-logs"'));
    assert.ok(panelHtml.includes('id="btnSiteEnterPiP"') && panelHtml.includes('id="flagBgPlay"'));
    assert.ok(panelHtml.includes('id="recentBlockedList"') && panelHtml.includes('id="setBgPlayDefault"'));
    assert.ok(panelJs.includes('renderLogsView') && panelJs.includes('applyLogFilter'));
});

test('7. CORS AdBlock Stubs, Auto-PiP Gesture Reflection, Log Dedupe & In-App GitHub Updater', () => {
    const manifest = fs.readFileSync(path.join(ROOT, 'AndroidManifest.xml'), 'utf8');
    const adBlockJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/AdBlocker.java'), 'utf8');
    const loggerJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/AppLogger.java'), 'utf8');
    const tabMgrJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/BrowserTabManager.java'), 'utf8');
    const updaterJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/AppUpdater.java'), 'utf8');
    const mainJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/MainActivity.java'), 'utf8');
    const panelHtml = fs.readFileSync(path.join(ROOT, 'assets/ui/panel.html'), 'utf8');
    const panelJs = fs.readFileSync(path.join(ROOT, 'assets/ui/panel.js'), 'utf8');

    const cosmeticsJs = fs.readFileSync(path.join(ROOT, 'assets/inject/ad_cosmetics.js'), 'utf8');
    const mediaJs = fs.readFileSync(path.join(ROOT, 'assets/inject/media_helper.js'), 'utf8');
    assert.ok(adBlockJava.includes('Access-Control-Allow-Origin'));
    assert.ok(adBlockJava.includes('Access-Control-Allow-Credentials'), 'Echo Origin with credentials allowed');
    assert.ok(adBlockJava.includes('x-goog-visitor-id'), 'Allow YouTube visitor header in CORS preflight');
    assert.ok(adBlockJava.includes('/ytcs/adview'), 'Block YouTube adview telemetry');
    assert.ok(!adBlockJava.includes('&ctier=l&'), 'Do not block normal YouTube SABR ctier=L chunks');
    assert.ok(adBlockJava.includes('/ytcs/adinteraction'), 'Block YouTube adinteraction telemetry');
    assert.ok(tabMgrJava.includes('findHeaderIgnoreCase(reqHeaders, "Origin")'), 'Pass request Origin header cleanly to AdBlocker');
    assert.ok(tabMgrJava.includes('Access-Control-Request-Headers') && tabMgrJava.includes('setPipVisualMode'));
    assert.ok(mediaJs.includes('__svairaSetPipMode') && mediaJs.includes('__svairaSeekMedia') && mediaJs.includes('__svairaRestoreAfterPip'));
    assert.ok(cosmeticsJs.includes('XMLHttpRequest') && cosmeticsJs.includes('hasAdKeyString') && !cosmeticsJs.includes('.ytp-ad-module,'), 'Hook XHR/JSON deeply and keep Skip Ad button clickable');
    assert.ok(mainJava.includes('restoreAfterPip'), 'Resume playing video cleanly after expanding from PiP');
    assert.ok(loggerJava.includes('lastDedupeKey'));
    assert.ok(tabMgrJava.includes('doUpdateVisitedHistory') && tabMgrJava.includes('hasMediaElement'));
    assert.ok(mainJava.includes('setAutoEnterEnabled') && mainJava.includes('updateAutoPipParams'));
    assert.ok(mainJava.includes('SCREEN_ORIENTATION_SENSOR_LANDSCAPE') && mainJava.includes('enterVideoFullscreen'));
    assert.ok(mainJava.includes('RemoteAction') && mainJava.includes('ACTION_PIP_TOGGLE') && mainJava.includes('onStop()'));
    assert.ok(mainJava.includes('autoPipEnabled && isPlaying'), 'Auto-PiP active by default for playing video');
    assert.ok(mainJava.includes('getBoolean("background_play", true)') && mainJava.includes('getBoolean("auto_pip", true)'), 'Both PiP and Background Play enabled by default');
    assert.ok(mainJava.includes('ACTION_SCREEN_OFF') && mainJava.includes('isScreenInteractive'), 'Screen off preserves background playback');
    assert.ok(panelHtml.includes('id="setAutoPipDefault"') && panelJs.includes('setAutoPipDefault'));
    assert.ok(cosmeticsJs.includes('ytInitialPlayerResponse') && cosmeticsJs.includes('adPlacements'), 'Strip YouTube player JSON ad placements');
    assert.ok(adBlockJava.includes('/youtubei/v1/player/ad_break') && adBlockJava.includes('application/json'), 'Return empty JSON for YouTube ad_break');
    assert.ok(mainJava.includes('6000L'));
    assert.ok(cosmeticsJs.includes('__svairaSweepAds') && cosmeticsJs.includes('#movie_player'));

    assert.ok(!manifest.includes('REQUEST_INSTALL_PACKAGES'), 'Avoid Play Protect high-risk self-install permission');
    assert.ok(!updaterJava.includes('PackageInstaller'), 'Use DownloadManager instead of PackageInstaller');
    assert.ok(updaterJava.includes('DownloadManager') && updaterJava.includes('releases/latest'));
    assert.ok(updaterJava.includes('isNewerVersion'));
    assert.ok(mainJava.includes('checkForAppUpdate') && mainJava.includes('downloadAppUpdate'));
    assert.ok(panelHtml.includes('id="btnCheckUpdate"') && panelHtml.includes('id="btnInstallUpdate"'));
    assert.ok(panelHtml.includes('id="providerApiLink"') && panelJs.includes('PROVIDER_API_PAGES'));
    assert.ok(panelJs.includes('https://aistudio.google.com/app/apikey') && panelJs.includes('https://platform.openai.com/api-keys'));
    assert.ok(panelJs.includes('triggerUpdateCheck') && panelJs.includes('onAppUpdateChecked'));
});

test('8. Stability, Privacy, Markdown Code Preservation, Inline Copilot Prompt & Runtime Perm Fixes', () => {
    const adBlockJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/AdBlocker.java'), 'utf8');
    const aiJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/AiClient.java'), 'utf8');
    const loggerJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/AppLogger.java'), 'utf8');
    const tabMgrJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/BrowserTabManager.java'), 'utf8');
    const mainJava = fs.readFileSync(path.join(ROOT, 'src/org/svaira/browser/MainActivity.java'), 'utf8');
    const cosmeticsJs = fs.readFileSync(path.join(ROOT, 'assets/inject/ad_cosmetics.js'), 'utf8');
    const mediaJs = fs.readFileSync(path.join(ROOT, 'assets/inject/media_helper.js'), 'utf8');
    const panelHtml = fs.readFileSync(path.join(ROOT, 'assets/ui/panel.html'), 'utf8');
    const panelJs = fs.readFileSync(path.join(ROOT, 'assets/ui/panel.js'), 'utf8');

    // RenderSafeMarkdown must preserve fenced & inline code blocks without <br> or <strong> injection
    const mdHtml = AiPrompts.renderSafeMarkdown('Intro\n```\nconst a = "**raw**";\n- item\n```\nEnd');
    assert.ok(mdHtml.includes('<pre class="ai-code">const a = &quot;**raw**&quot;;\n- item</pre>'));
    assert.ok(!mdHtml.includes('<pre class="ai-code">const a = &quot;<strong>'));

    // AdBlocker blocks first-party ad subdomains (e.g. ads.youtube.com) & returns {} for .json
    assert.ok(adBlockJava.includes('!lowerHost.equals(pageHost) && matchesBlockedHost(lowerHost)'));
    assert.ok(adBlockJava.includes('path.endsWith(".json")'));

    // AiClient guards against JSONObject.NULL -> "null" string & handles non-SSE fallback
    assert.ok(aiJava.includes('!delta.isNull("content")') && aiJava.includes('extractNonSseText'));

    // AppLogger redacts GitHub PATs & Bearer tokens too
    assert.ok(loggerJava.includes('github_pat_') && loggerJava.includes('Bearer'));

    // BrowserTabManager restricts app.local to ui/, disables 3P cookies in incognito, & tracks active media
    assert.ok(tabMgrJava.includes('!path.startsWith("ui/")'));
    assert.ok(tabMgrJava.includes('setAcceptThirdPartyCookies(tab.webView, false)'));
    assert.ok(tabMgrJava.includes('hasActiveMediaInBgTabs'));

    // MainActivity runtime camera/mic perms, multi-file chooser, WebChromeClient on panel, and media-gated BG service
    assert.ok(mainJava.includes('Manifest.permission.CAMERA') && mainJava.includes('Manifest.permission.RECORD_AUDIO'));
    assert.ok(mainJava.includes('pendingPermDeny') && mainJava.includes('getClipData()'));
    assert.ok(mainJava.includes('uiOverlayWebView.setWebChromeClient'));
    assert.ok(mainJava.includes('hasActiveMediaInBgTabs()') && mainJava.includes('pendingPipRestore'));
    assert.ok(mainJava.includes('public void copyText(') && mainJava.includes('public void shareUrl('));

    // Cosmetics & MediaHelper improvements
    assert.ok(cosmeticsJs.includes("this.__svairaCleanText = null") && cosmeticsJs.includes("'response'"));
    assert.ok(mediaJs.includes('webkitVisibilityState') && mediaJs.includes('fallbackPlaying'));

    // Panel UI inline translate/draft prompt, stop button, copy & share actions
    assert.ok(panelHtml.includes('id="inlinePromptCard"') && panelHtml.includes('id="btnStopPrompt"'));
    assert.ok(panelHtml.includes('id="btnSiteShare"') && panelHtml.includes('id="btnSiteCopyUrl"'));
    assert.ok(!panelJs.includes("prompt('Translate") && panelJs.includes('openInlinePrompt'));
});

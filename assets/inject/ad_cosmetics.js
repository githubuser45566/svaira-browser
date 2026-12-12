(function () {
    'use strict';

    var STYLE_ID = 'svaira-ad-cosmetics';
    if (!document.getElementById(STYLE_ID)) {
        var style = document.createElement('style');
        style.id = STYLE_ID;
        style.textContent = [
            'ins.adsbygoogle, [id^="div-gpt-ad"], [id^="google_ads_iframe"],',
            '[data-ad-slot], [data-ad-client], [data-ad-unit], [data-google-query-id],',
            '.ad-banner, .ad-container, .ad-wrapper, .ad-slot, .ad-box, .ad-leaderboard,',
            '.ad-sticky, .sticky-ad, .sponsored-card, [aria-label="Advertisement"],',
            '[id^="taboola-"], .trc_rbox_outer, .trc_related_container,',
            '.OUTBRAIN, [data-widget-id*="outbrain"], .ob-widget,',
            '.mgbox, [id^="ScriptRoot"], [id*="mgid"],',
            'iframe[src*="doubleclick.net"], iframe[src*="googlesyndication.com"],',
            'iframe[src*="adnxs.com"], iframe[src*="taboola.com"], iframe[src*="outbrain.com"],',
            'ytd-ad-slot-renderer, ytd-promoted-sparkles-web-renderer, ytd-display-ad-renderer,',
            'ytd-companion-slot-renderer, ytd-in-feed-ad-layout-renderer, ytm-promoted-sparkles-web-renderer,',
            'ytm-companion-ad-renderer, ytm-promoted-video-renderer, #masthead-ad, #player-ads,',
            'ytm-promoted-sparkles-text-search-renderer, ytm-statement-banner-renderer,',
            'ytm-brand-video-singleton-renderer, ytm-in-feed-ad-layout-renderer, ytm-ad-slot-renderer,',
            'ytm-companion-slot-renderer, ad-slot-renderer, [layout="VIDEO_DISPLAY_COMPANION_AD"],',
            'ytm-video-with-context-renderer:has(ad-badge-view-model),',
            'ytm-reel-shelf-renderer:has(ytm-ad-slot-renderer),',
            '.ytp-ad-overlay-container, .ytp-ad-text-overlay, .ytp-ad-image-overlay,',
            '.fc-ab-root, .fc-dialog-container {',
            '  display: none !important;',
            '  visibility: hidden !important;',
            '  height: 0 !important;',
            '  min-height: 0 !important;',
            '  max-height: 0 !important;',
            '  pointer-events: none !important;',
            '}'
        ].join('\n');
        (document.head || document.documentElement).appendChild(style);
    }

    var isYoutube = /(^|\.)(youtube\.com|youtube-nocookie\.com|youtu\.be)$/i.test(location.hostname || '');

    function hasAdKeyString(str) {
        return typeof str === 'string' && (
            str.indexOf('adPlacements') !== -1 ||
            str.indexOf('playerAds') !== -1 ||
            str.indexOf('adSlots') !== -1 ||
            str.indexOf('adSlotRenderer') !== -1 ||
            str.indexOf('promotedSparkles') !== -1
        );
    }

    function stripYtAds(obj, depth) {
        if (!obj || typeof obj !== 'object') return obj;
        var d = depth || 0;
        if (d > 12) return obj;
        try {
            if (Array.isArray(obj)) {
                for (var i = obj.length - 1; i >= 0; i--) {
                    var item = obj[i];
                    if (item && typeof item === 'object' && (
                        item.adSlotRenderer || item.promotedSparklesWebRenderer ||
                        item.promotedSparklesTextSearchRenderer || item.promotedVideoRenderer ||
                        item.companionAdRenderer || item.inFeedAdLayoutRenderer
                    )) {
                        obj.splice(i, 1);
                    } else {
                        stripYtAds(item, d + 1);
                    }
                }
                return obj;
            }
            if ('adPlacements' in obj) obj.adPlacements = [];
            if ('playerAds' in obj) obj.playerAds = [];
            if ('adSlots' in obj) obj.adSlots = [];
            if ('adBreakHeartbeatParams' in obj) delete obj.adBreakHeartbeatParams;
            var keys = Object.keys(obj);
            for (var k = 0; k < keys.length; k++) {
                var val = obj[keys[k]];
                if (val && typeof val === 'object') stripYtAds(val, d + 1);
            }
        } catch (_) {}
        return obj;
    }

    if (isYoutube && !window.__svairaYtHooksInstalled) {
        window.__svairaYtHooksInstalled = true;
        try {
            if (window.ytInitialPlayerResponse) stripYtAds(window.ytInitialPlayerResponse, 0);
            var cachedPlayerResp = window.ytInitialPlayerResponse;
            Object.defineProperty(window, 'ytInitialPlayerResponse', {
                configurable: true,
                get: function () { return cachedPlayerResp; },
                set: function (v) { cachedPlayerResp = stripYtAds(v, 0); }
            });
        } catch (_) {}

        try {
            if (window.ytInitialData) stripYtAds(window.ytInitialData, 0);
            var cachedInitData = window.ytInitialData;
            Object.defineProperty(window, 'ytInitialData', {
                configurable: true,
                get: function () { return cachedInitData; },
                set: function (v) { cachedInitData = stripYtAds(v, 0); }
            });
        } catch (_) {}

        try {
            var origParse = JSON.parse;
            JSON.parse = function () {
                var raw = arguments[0];
                var parsed = origParse.apply(this, arguments);
                if (hasAdKeyString(raw) && parsed && typeof parsed === 'object') {
                    stripYtAds(parsed, 0);
                }
                return parsed;
            };
        } catch (_) {}

        try {
            if (typeof window.fetch === 'function') {
                var origFetch = window.fetch;
                window.fetch = function (input) {
                    var urlStr = '';
                    try { urlStr = typeof input === 'string' ? input : (input && input.url) || ''; } catch (_) {}
                    if (urlStr.indexOf('/youtubei/v1/player/ad_break') !== -1 || urlStr.indexOf('/get_midroll_info') !== -1) {
                        return Promise.resolve(new Response('{}', {
                            status: 200,
                            headers: { 'Content-Type': 'application/json' }
                        }));
                    }
                    var p = origFetch.apply(this, arguments);
                    if (urlStr.indexOf('/youtubei/v1/') !== -1) {
                        return p.then(function (resp) {
                            try {
                                if (!resp || !resp.clone) return resp;
                                var origJson = resp.json;
                                if (typeof origJson === 'function') {
                                    resp.json = function () {
                                        return origJson.call(this).then(function (data) { return stripYtAds(data, 0); });
                                    };
                                }
                                var origText = resp.text;
                                if (typeof origText === 'function') {
                                    resp.text = function () {
                                        return origText.call(this).then(function (txt) {
                                            if (hasAdKeyString(txt)) {
                                                try { return JSON.stringify(stripYtAds(JSON.parse(txt), 0)); } catch (_) {}
                                            }
                                            return txt;
                                        });
                                    };
                                }
                            } catch (_) {}
                            return resp;
                        });
                    }
                    return p;
                };
            }
        } catch (_) {}

        try {
            if (typeof XMLHttpRequest !== 'undefined') {
                var origOpen = XMLHttpRequest.prototype.open;
                XMLHttpRequest.prototype.open = function (method, url) {
                    try {
                        this.__svairaUrl = String(url || '');
                        this.__svairaCleanText = null;
                        this.__svairaCleanResp = null;
                    } catch (_) {}
                    return origOpen.apply(this, arguments);
                };
                var respTextDesc = Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype, 'responseText');
                if (respTextDesc && respTextDesc.get) {
                    Object.defineProperty(XMLHttpRequest.prototype, 'responseText', {
                        configurable: true,
                        get: function () {
                            var raw = respTextDesc.get.call(this);
                            if (this.readyState === 4 && this.__svairaUrl && this.__svairaUrl.indexOf('/youtubei/v1/') !== -1 && hasAdKeyString(raw)) {
                                try {
                                    if (!this.__svairaCleanText) {
                                        this.__svairaCleanText = JSON.stringify(stripYtAds(JSON.parse(raw), 0));
                                    }
                                    return this.__svairaCleanText;
                                } catch (_) {}
                            }
                            return raw;
                        }
                    });
                }
                var respDesc = Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype, 'response');
                if (respDesc && respDesc.get) {
                    Object.defineProperty(XMLHttpRequest.prototype, 'response', {
                        configurable: true,
                        get: function () {
                            var raw = respDesc.get.call(this);
                            if (this.readyState === 4 && this.__svairaUrl && this.__svairaUrl.indexOf('/youtubei/v1/') !== -1) {
                                try {
                                    if (typeof raw === 'string' && hasAdKeyString(raw)) {
                                        if (!this.__svairaCleanText) {
                                            this.__svairaCleanText = JSON.stringify(stripYtAds(JSON.parse(raw), 0));
                                        }
                                        return this.__svairaCleanText;
                                    }
                                    if (raw && typeof raw === 'object' && this.responseType === 'json') {
                                        if (!this.__svairaCleanResp) {
                                            this.__svairaCleanResp = stripYtAds(raw, 0);
                                        }
                                        return this.__svairaCleanResp;
                                    }
                                } catch (_) {}
                            }
                            return raw;
                        }
                    });
                }
            }
        } catch (_) {}
    }

    if (window.__svairaCosmeticsActive) {
        if (window.__svairaSweepAds) window.__svairaSweepAds();
        return;
    }
    window.__svairaCosmeticsActive = true;

    function attachPlayerObserver() {
        if (typeof MutationObserver === 'undefined') return;
        var targets = document.querySelectorAll('#movie_player, .html5-video-player, #player-container-id, ytm-player');
        for (var i = 0; i < targets.length; i++) {
            var el = targets[i];
            if (el && !el.__svairaObserved) {
                el.__svairaObserved = true;
                new MutationObserver(scheduleSweep).observe(el, {
                    childList: true,
                    subtree: true,
                    attributes: true,
                    attributeFilter: ['class']
                });
            }
        }
    }

    function sweepAdNodes() {
        try {
            if (isYoutube) {
                attachPlayerObserver();
                if (window.ytInitialPlayerResponse) stripYtAds(window.ytInitialPlayerResponse, 0);
                var skipBtns = document.querySelectorAll(
                    '.ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern, ' +
                    '.ytp-ad-skip-button-slot button, button[id^="skip-button"], ' +
                    '.ytm-ad-skip-button, ytm-ad-skip-button button, [class*="skip-ad" i] button, ' +
                    '[aria-label*="Skip ad" i], [aria-label*="Skip ads" i], .ytp-ad-overlay-close-button'
                );
                for (var s = 0; s < skipBtns.length; s++) {
                    try { skipBtns[s].click(); } catch (_) {}
                }

                var inAd = Boolean(document.querySelector(
                    '.ad-showing, .ad-interrupting, #player-container-id ad-badge-view-model, ' +
                    'ytm-player ad-badge-view-model, ytm-ad-skip-button, .ytp-ad-preview-container, ' +
                    '#movie_player .ytp-ad-player-overlay, #movie_player .ytp-ad-player-overlay-layout'
                ));
                var vids = document.querySelectorAll('#movie_player video, .html5-video-player video, #player-container-id video, .ad-showing video, .ad-interrupting video');
                for (var i = 0; i < vids.length; i++) {
                    var v = vids[i];
                    if (inAd) {
                        if (!v.muted) {
                            v.muted = true;
                            v.__svairaMutedForAd = true;
                        }
                        if (v.playbackRate < 16) {
                            try { v.playbackRate = 16; } catch (_) {}
                            v.__svairaSpedForAd = true;
                        }
                        if (isFinite(v.duration) && v.duration > 0.2 && v.currentTime < v.duration - 0.1) {
                            v.currentTime = v.duration - 0.05;
                        }
                    } else if (v.__svairaMutedForAd || v.__svairaSpedForAd) {
                        if (v.__svairaMutedForAd) {
                            v.muted = false;
                            v.__svairaMutedForAd = false;
                        }
                        if (v.__svairaSpedForAd) {
                            try { v.playbackRate = 1; } catch (_) {}
                            v.__svairaSpedForAd = false;
                        }
                    }
                }
            }

            var fcRoot = document.querySelector('.fc-ab-root');
            if (fcRoot) fcRoot.remove();
            if (document.body && document.body.style.overflow === 'hidden') {
                var modal = document.querySelector('[class*="adblock" i], [id*="adblock" i]');
                if (modal) {
                    modal.style.display = 'none';
                    document.body.style.overflow = '';
                }
            }
        } catch (_) {}
    }

    window.__svairaSweepAds = sweepAdNodes;

    var sweepTimer = 0;
    function scheduleSweep() {
        if (sweepTimer) return;
        sweepTimer = setTimeout(function () {
            sweepTimer = 0;
            sweepAdNodes();
        }, 60);
    }

    sweepAdNodes();
    setTimeout(sweepAdNodes, 300);
    setTimeout(sweepAdNodes, 900);
    if (isYoutube) {
        document.addEventListener('playing', sweepAdNodes, true);
        document.addEventListener('loadedmetadata', sweepAdNodes, true);
        document.addEventListener('timeupdate', sweepAdNodes, true);
    }
    if (typeof MutationObserver !== 'undefined') {
        attachPlayerObserver();
        if (document.body) {
            new MutationObserver(scheduleSweep).observe(document.body, { childList: true });
        }
    }
})();

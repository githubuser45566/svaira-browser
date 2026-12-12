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
            '.ytp-ad-module, .ytp-ad-player-overlay, .ytp-ad-player-overlay-layout,',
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

    function stripYtAds(obj, depth) {
        if (!obj || typeof obj !== 'object') return obj;
        if ((depth || 0) > 6) return obj;
        try {
            if (Array.isArray(obj)) {
                for (var i = obj.length - 1; i >= 0; i--) {
                    var item = obj[i];
                    if (item && typeof item === 'object' && (
                        item.adSlotRenderer || item.promotedSparklesWebRenderer ||
                        item.promotedVideoRenderer || item.companionAdRenderer ||
                        item.inFeedAdLayoutRenderer
                    )) {
                        obj.splice(i, 1);
                    } else {
                        stripYtAds(item, (depth || 0) + 1);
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
                if (val && typeof val === 'object') stripYtAds(val, (depth || 0) + 1);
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
            var origParse = JSON.parse;
            JSON.parse = function () {
                var parsed = origParse.apply(this, arguments);
                if (parsed && typeof parsed === 'object' && (
                    parsed.adPlacements || parsed.playerAds || parsed.adSlots || parsed.adBreakHeartbeatParams
                )) {
                    stripYtAds(parsed, 0);
                }
                return parsed;
            };
        } catch (_) {}

        try {
            if (typeof window.fetch === 'function') {
                var origFetch = window.fetch;
                window.fetch = function (input, init) {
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
                                var ct = (resp.headers && resp.headers.get && resp.headers.get('content-type')) || '';
                                if (ct.indexOf('json') === -1 && urlStr.indexOf('/youtubei/v1/player') === -1) return resp;
                                var origJson = resp.json;
                                resp.json = function () {
                                    return origJson.call(this).then(function (data) { return stripYtAds(data, 0); });
                                };
                            } catch (_) {}
                            return resp;
                        });
                    }
                    return p;
                };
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
        var player = document.querySelector('#movie_player, .html5-video-player, ytd-player');
        if (player && !player.__svairaObserved) {
            player.__svairaObserved = true;
            new MutationObserver(scheduleSweep).observe(player, {
                childList: true,
                subtree: true,
                attributes: true,
                attributeFilter: ['class']
            });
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
                    '.ad-showing, .ad-interrupting, #movie_player .ytp-ad-player-overlay, ' +
                    '#movie_player .ytp-ad-player-overlay-layout, #player-container-id .ad-showing, ' +
                    'ytm-player .ad-showing, ytm-ad-skip-button'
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

            // Hide empty fixed ad/nag overlays blocking viewport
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
        }, 80);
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

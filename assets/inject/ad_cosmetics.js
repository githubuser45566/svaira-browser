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
            'ad-slot-renderer, .ytp-ad-overlay-container, .ytp-ad-text-overlay, .ytp-ad-image-overlay,',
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

    if (window.__svairaCosmeticsActive) {
        if (window.__svairaSweepAds) window.__svairaSweepAds();
        return;
    }
    window.__svairaCosmeticsActive = true;

    function sweepAdNodes() {
        try {
            // Auto-skip HTML5 / YouTube pre-roll or mid-roll ads cleanly when present
            var skipBtn = document.querySelector(
                '.ytp-skip-ad-button, .ytp-ad-skip-button, .ytp-ad-skip-button-modern, button[class*="skip-ad"]'
            );
            if (skipBtn) {
                skipBtn.click();
            }
            var adPlayer = document.querySelector('.ad-showing video, .ad-interrupting video');
            if (adPlayer && isFinite(adPlayer.duration) && adPlayer.duration > 0) {
                adPlayer.muted = true;
                if (adPlayer.currentTime < adPlayer.duration - 0.15) {
                    adPlayer.currentTime = adPlayer.duration - 0.1;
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
        }, 450);
    }

    sweepAdNodes();
    setTimeout(sweepAdNodes, 900);
    if (typeof MutationObserver !== 'undefined') {
        var player = document.querySelector('#movie_player, .html5-video-player, ytd-player');
        if (player) {
            new MutationObserver(scheduleSweep).observe(player, {
                childList: true,
                subtree: true,
                attributes: true,
                attributeFilter: ['class']
            });
        } else if (document.body) {
            // Shallow body-only observer catches injected anti-adblock modals without DOM subtree overhead
            new MutationObserver(scheduleSweep).observe(document.body, { childList: true });
        }
    }
})();

(function () {
    'use strict';
    if (window.__svairaMediaHelperInstalled) return;
    window.__svairaMediaHelperInstalled = true;
    window.__svairaBgPlayEnabled = false;
    window.__svairaPipActive = false;
    window.__svairaPipWasPlaying = false;

    var hiddenDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'hidden') ||
        Object.getOwnPropertyDescriptor(document, 'hidden');
    var visDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'visibilityState') ||
        Object.getOwnPropertyDescriptor(document, 'visibilityState');
    var wkHiddenDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'webkitHidden') ||
        Object.getOwnPropertyDescriptor(document, 'webkitHidden');
    var wkVisDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'webkitVisibilityState') ||
        Object.getOwnPropertyDescriptor(document, 'webkitVisibilityState');

    function shouldKeepVisible() {
        return window.__svairaBgPlayEnabled || window.__svairaPipActive;
    }

    function applyVisibilityOverride() {
        try {
            if (shouldKeepVisible()) {
                Object.defineProperty(document, 'hidden', {
                    configurable: true,
                    get: function () { return false; }
                });
                Object.defineProperty(document, 'visibilityState', {
                    configurable: true,
                    get: function () { return 'visible'; }
                });
                Object.defineProperty(document, 'webkitHidden', {
                    configurable: true,
                    get: function () { return false; }
                });
                Object.defineProperty(document, 'webkitVisibilityState', {
                    configurable: true,
                    get: function () { return 'visible'; }
                });
            } else {
                if (hiddenDesc) Object.defineProperty(document, 'hidden', hiddenDesc);
                else delete document.hidden;
                if (visDesc) Object.defineProperty(document, 'visibilityState', visDesc);
                else delete document.visibilityState;
                if (wkHiddenDesc) Object.defineProperty(document, 'webkitHidden', wkHiddenDesc);
                else delete document.webkitHidden;
                if (wkVisDesc) Object.defineProperty(document, 'webkitVisibilityState', wkVisDesc);
                else delete document.webkitVisibilityState;
            }
        } catch (_) {}
    }

    function stopVisibilityTrap(ev) {
        if (shouldKeepVisible() && ev && typeof ev.stopImmediatePropagation === 'function') {
            ev.stopImmediatePropagation();
        }
    }

    document.addEventListener('visibilitychange', stopVisibilityTrap, true);
    document.addEventListener('webkitvisibilitychange', stopVisibilityTrap, true);
    window.addEventListener('pagehide', stopVisibilityTrap, true);

    window.__svairaSetBgPlay = function (enabled) {
        window.__svairaBgPlayEnabled = !!enabled;
        applyVisibilityOverride();
    };

    function pickBestVideo() {
        var videos = document.querySelectorAll('video');
        var best = null;
        var bestArea = -1;
        var fallbackPlaying = null;
        for (var i = 0; i < videos.length; i++) {
            var v = videos[i];
            if (!v.paused && !v.ended && v.readyState >= 2) {
                if ((v.videoWidth || 0) > 0 || (v.videoHeight || 0) > 0) {
                    return v;
                }
                if (!fallbackPlaying) fallbackPlaying = v;
            }
            var rect = v.getBoundingClientRect ? v.getBoundingClientRect() : null;
            var area = rect ? (rect.width * rect.height) : ((v.videoWidth || 0) * (v.videoHeight || 0));
            if (area > bestArea) {
                bestArea = area;
                best = v;
            }
        }
        return fallbackPlaying || best;
    }

    function cleanupPipDom() {
        try {
            var st = document.getElementById('svaira-pip-style');
            if (st && st.parentNode) st.parentNode.removeChild(st);
            var bd = document.getElementById('svaira-pip-backdrop');
            if (bd && bd.parentNode) bd.parentNode.removeChild(bd);
            var vids = document.querySelectorAll('[data-svaira-pip-video]');
            for (var i = 0; i < vids.length; i++) vids[i].removeAttribute('data-svaira-pip-video');
            var ancs = document.querySelectorAll('[data-svaira-pip-ancestor]');
            for (var j = 0; j < ancs.length; j++) ancs[j].removeAttribute('data-svaira-pip-ancestor');
        } catch (_) {}
    }

    window.__svairaSetPipMode = function (enabled) {
        var next = !!enabled;
        if (next && !window.__svairaPipActive) {
            var vCheck = pickBestVideo();
            window.__svairaPipWasPlaying = Boolean(vCheck && !vCheck.paused && !vCheck.ended);
        }
        window.__svairaPipActive = next;
        applyVisibilityOverride();
        cleanupPipDom();
        if (!window.__svairaPipActive) return false;
        try {
            var v = pickBestVideo();
            if (!v) return false;
            var wasPlaying = window.__svairaPipWasPlaying || (!v.paused && !v.ended);
            v.setAttribute('data-svaira-pip-video', '1');
            var p = v.parentElement;
            while (p && p !== document.documentElement) {
                p.setAttribute('data-svaira-pip-ancestor', '1');
                p = p.parentElement;
            }
            var st = document.createElement('style');
            st.id = 'svaira-pip-style';
            st.textContent =
                'html,body{overflow:hidden!important;background:#000!important;margin:0!important;padding:0!important;}' +
                '[data-svaira-pip-ancestor="1"]{transform:none!important;filter:none!important;perspective:none!important;' +
                'contain:none!important;clip-path:none!important;overflow:visible!important;will-change:auto!important;z-index:auto!important;}' +
                '[data-svaira-pip-video="1"]{position:fixed!important;top:0!important;left:0!important;right:0!important;bottom:0!important;' +
                'width:100vw!important;height:100vh!important;min-width:100vw!important;min-height:100vh!important;' +
                'max-width:100vw!important;max-height:100vh!important;object-fit:contain!important;background:#000!important;' +
                'z-index:2147483647!important;opacity:1!important;visibility:visible!important;margin:0!important;padding:0!important;}';
            (document.head || document.documentElement).appendChild(st);
            if (document.body) {
                var bd = document.createElement('div');
                bd.id = 'svaira-pip-backdrop';
                bd.setAttribute('style', 'position:fixed;inset:0;width:100vw;height:100vh;background:#000;z-index:2147483646;pointer-events:none;');
                document.body.appendChild(bd);
            }
            if (wasPlaying && v.paused) {
                var pr = v.play();
                if (pr && typeof pr.catch === 'function') pr.catch(function () {});
            }
            return true;
        } catch (_) {
            return false;
        }
    };

    window.__svairaGetMediaState = function () {
        try {
            var videos = document.querySelectorAll('video');
            var audios = document.querySelectorAll('audio');
            var playingVideo = false;
            var playingAudio = false;
            var hasVideo = videos.length > 0;
            var primaryVideo = pickBestVideo();
            for (var i = 0; i < videos.length; i++) {
                var v = videos[i];
                if (!v.paused && !v.ended && v.readyState >= 2) {
                    playingVideo = true;
                    break;
                }
            }
            for (var j = 0; j < audios.length; j++) {
                var a = audios[j];
                if (!a.paused && !a.ended && a.readyState >= 2) {
                    playingAudio = true;
                    break;
                }
            }
            return {
                hasVideo: hasVideo,
                playingVideo: playingVideo,
                playingAudio: playingAudio,
                playing: playingVideo || playingAudio,
                videoWidth: primaryVideo ? (primaryVideo.videoWidth || 0) : 0,
                videoHeight: primaryVideo ? (primaryVideo.videoHeight || 0) : 0,
                title: document.title || ''
            };
        } catch (_) {
            return { hasVideo: false, playingVideo: false, playingAudio: false, playing: false, videoWidth: 0, videoHeight: 0, title: '' };
        }
    };

    window.__svairaSeekMedia = function (deltaSec) {
        try {
            var v = pickBestVideo();
            var targets = v ? [v] : document.querySelectorAll('audio');
            for (var i = 0; i < targets.length; i++) {
                var el = targets[i];
                if (typeof el.currentTime === 'number' && !isNaN(el.currentTime)) {
                    var next = Math.max(0, el.currentTime + Number(deltaSec || 0));
                    if (typeof el.duration === 'number' && isFinite(el.duration) && el.duration > 0) {
                        next = Math.min(el.duration, next);
                    }
                    el.currentTime = next;
                    return true;
                }
            }
            return false;
        } catch (_) {
            return false;
        }
    };

    window.__svairaRestoreAfterPip = function () {
        cleanupPipDom();
        window.__svairaPipActive = false;
        applyVisibilityOverride();
        if (!window.__svairaPipWasPlaying) return false;
        window.__svairaPipWasPlaying = false;
        var ensurePlay = function () {
            try {
                var v = pickBestVideo();
                if (v && v.paused && !v.ended && (v.src || v.currentSrc)) {
                    var p = v.play();
                    if (p && typeof p.catch === 'function') p.catch(function () {});
                }
            } catch (_) {}
        };
        ensurePlay();
        setTimeout(ensurePlay, 180);
        setTimeout(ensurePlay, 450);
        return true;
    };

    window.__svairaControlMedia = function (action) {
        try {
            var els = document.querySelectorAll('video, audio');
            var anyPlayed = false;
            for (var i = 0; i < els.length; i++) {
                var el = els[i];
                if (action === 'pause') {
                    if (!el.paused) el.pause();
                    window.__svairaPipWasPlaying = false;
                } else if (action === 'play') {
                    if (el.paused && (el.src || el.currentSrc)) {
                        var p = el.play();
                        if (p && typeof p.catch === 'function') p.catch(function () {});
                        anyPlayed = true;
                        if (window.__svairaPipActive) window.__svairaPipWasPlaying = true;
                    }
                } else if (action === 'toggle') {
                    if (!el.paused) {
                        el.pause();
                        if (window.__svairaPipActive) window.__svairaPipWasPlaying = false;
                    } else if (el.src || el.currentSrc) {
                        var p2 = el.play();
                        if (p2 && typeof p2.catch === 'function') p2.catch(function () {});
                        anyPlayed = true;
                        if (window.__svairaPipActive) window.__svairaPipWasPlaying = true;
                    }
                }
            }
            return anyPlayed;
        } catch (_) {
            return false;
        }
    };
})();

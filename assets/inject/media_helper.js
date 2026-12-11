(function () {
    'use strict';
    if (window.__svairaMediaHelperInstalled) return;
    window.__svairaMediaHelperInstalled = true;
    window.__svairaBgPlayEnabled = false;

    var hiddenDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'hidden') ||
        Object.getOwnPropertyDescriptor(document, 'hidden');
    var visDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'visibilityState') ||
        Object.getOwnPropertyDescriptor(document, 'visibilityState');

    function stopVisibilityTrap(ev) {
        if (window.__svairaBgPlayEnabled && ev && typeof ev.stopImmediatePropagation === 'function') {
            ev.stopImmediatePropagation();
        }
    }

    document.addEventListener('visibilitychange', stopVisibilityTrap, true);
    document.addEventListener('webkitvisibilitychange', stopVisibilityTrap, true);
    window.addEventListener('pagehide', stopVisibilityTrap, true);

    window.__svairaSetBgPlay = function (enabled) {
        window.__svairaBgPlayEnabled = !!enabled;
        try {
            if (window.__svairaBgPlayEnabled) {
                Object.defineProperty(document, 'hidden', {
                    configurable: true,
                    get: function () { return false; }
                });
                Object.defineProperty(document, 'visibilityState', {
                    configurable: true,
                    get: function () { return 'visible'; }
                });
            } else {
                if (hiddenDesc) Object.defineProperty(document, 'hidden', hiddenDesc);
                else delete document.hidden;
                if (visDesc) Object.defineProperty(document, 'visibilityState', visDesc);
                else delete document.visibilityState;
            }
        } catch (_) {}
    };

    window.__svairaGetMediaState = function () {
        try {
            var videos = document.querySelectorAll('video');
            var audios = document.querySelectorAll('audio');
            var playingVideo = false;
            var playingAudio = false;
            var hasVideo = videos.length > 0;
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
                title: document.title || ''
            };
        } catch (_) {
            return { hasVideo: false, playingVideo: false, playingAudio: false, playing: false, title: '' };
        }
    };

    window.__svairaControlMedia = function (action) {
        try {
            var els = document.querySelectorAll('video, audio');
            var anyPlayed = false;
            for (var i = 0; i < els.length; i++) {
                var el = els[i];
                if (action === 'pause') {
                    if (!el.paused) el.pause();
                } else if (action === 'play') {
                    if (el.paused && el.src || el.currentSrc) {
                        var p = el.play();
                        if (p && typeof p.catch === 'function') p.catch(function () {});
                        anyPlayed = true;
                    }
                } else if (action === 'toggle') {
                    if (!el.paused) {
                        el.pause();
                    } else if (el.src || el.currentSrc) {
                        var p2 = el.play();
                        if (p2 && typeof p2.catch === 'function') p2.catch(function () {});
                        anyPlayed = true;
                    }
                }
            }
            return anyPlayed;
        } catch (_) {
            return false;
        }
    };
})();

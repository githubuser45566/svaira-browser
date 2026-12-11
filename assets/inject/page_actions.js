(function () {
    'use strict';

    window.__svairaPageAction = function (actionName, argJson) {
        var arg = null;
        try {
            arg = argJson ? JSON.parse(argJson) : null;
        } catch (e) {
            arg = argJson;
        }

        if (actionName === 'highlight') {
            var phrases = Array.isArray(arg) ? arg : (arg && arg.phrases ? arg.phrases : []);
            var firstHit = null;
            var targets = document.querySelectorAll('p, li, h2, h3, blockquote, td');
            for (var i = 0; i < targets.length; i++) {
                var el = targets[i];
                var txt = (el.textContent || '').toLowerCase();
                for (var j = 0; j < phrases.length; j++) {
                    var needle = String(phrases[j] || '').trim().toLowerCase();
                    if (needle.length >= 8 && txt.indexOf(needle) !== -1) {
                        el.style.outline = '2px solid #22d3ee';
                        el.style.backgroundColor = 'rgba(34, 211, 238, 0.14)';
                        el.style.borderRadius = '4px';
                        if (!firstHit) firstHit = el;
                        break;
                    }
                }
            }
            if (firstHit && firstHit.scrollIntoView) {
                firstHit.scrollIntoView({ behavior: 'smooth', block: 'center' });
            }
            return true;
        }

        if (actionName === 'insertDraft') {
            var draftText = typeof arg === 'string' ? arg : (arg && arg.text ? String(arg.text) : '');
            if (!draftText) return false;
            var active = document.activeElement;
            if (!active || (active.tagName !== 'INPUT' && active.tagName !== 'TEXTAREA' && !active.isContentEditable)) {
                active = document.querySelector('textarea:not([disabled]), input[type="text"]:not([disabled]), input:not([type]):not([disabled]), [contenteditable="true"]');
            }
            if (!active) return false;
            if (active.isContentEditable) {
                active.textContent = draftText;
            } else {
                active.value = draftText;
            }
            active.dispatchEvent(new Event('input', { bubbles: true }));
            active.dispatchEvent(new Event('change', { bubbles: true }));
            active.focus();
            return true;
        }

        return false;
    };
})();

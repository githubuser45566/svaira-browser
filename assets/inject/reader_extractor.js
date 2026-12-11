(function () {
    'use strict';

    function clean(s) {
        return String(s || '').replace(/\s+/g, ' ').trim();
    }

    function extractReaderArticle(doc, win) {
        var d = doc || document;
        var w = win || window;
        var title = clean(d.title || '');
        var h1 = d.querySelector('h1');
        if (h1 && clean(h1.textContent).length >= 6) {
            title = clean(h1.textContent);
        }

        var bylineEl = d.querySelector('[rel="author"], .author, .byline, meta[name="author"]');
        var byline = bylineEl ? clean(bylineEl.getAttribute && bylineEl.getAttribute('content') ? bylineEl.getAttribute('content') : bylineEl.textContent) : '';

        var container = d.querySelector('article, [role="main"], main, .post-content, .article-body, .entry-content') || d.body;
        var blocks = [];
        var totalWords = 0;

        if (container) {
            var nodes = container.querySelectorAll('h1, h2, h3, p, blockquote, li');
            var seen = {};
            for (var i = 0; i < nodes.length; i++) {
                var el = nodes[i];
                if (el.closest && el.closest('nav, header, footer, aside, form, [class*="comment"], [class*="ad-"], [id*="ad-"]')) continue;
                var txt = clean(el.textContent);
                if (txt.length < 25 && !/^H[1-3]$/.test(el.tagName)) continue;
                if (seen[txt]) continue;
                seen[txt] = true;
                var tag = /^H[1-3]$/.test(el.tagName) ? el.tagName.toLowerCase() : (el.tagName === 'BLOCKQUOTE' ? 'blockquote' : 'p');
                blocks.push({ tag: tag, text: txt });
                totalWords += txt.split(/\s+/).length;
                if (blocks.length >= 250) break;
            }
        }

        var readMins = Math.max(1, Math.round(totalWords / 200));
        return {
            title: title,
            url: w.location ? String(w.location.href || '') : '',
            byline: byline,
            readMinutes: readMins,
            wordCount: totalWords,
            blocks: blocks
        };
    }

    if (typeof module !== 'undefined' && module.exports) {
        module.exports = { extractReaderArticle: extractReaderArticle };
    }
    return typeof window !== 'undefined' && typeof document !== 'undefined'
        ? extractReaderArticle(document, window)
        : null;
})();

(function () {
    'use strict';

    function cleanText(raw) {
        return String(raw || '').replace(/\s+/g, ' ').trim();
    }

    function extractTables(doc, maxTables) {
        var out = [];
        var tables = doc.querySelectorAll('table');
        for (var i = 0; i < tables.length && out.length < (maxTables || 5); i++) {
            var rows = [];
            var trs = tables[i].querySelectorAll('tr');
            for (var r = 0; r < trs.length && rows.length < 30; r++) {
                var cells = [];
                var tds = trs[r].querySelectorAll('th, td');
                for (var c = 0; c < tds.length && cells.length < 12; c++) {
                    cells.push(cleanText(tds[c].textContent).slice(0, 120));
                }
                if (cells.some(Boolean)) rows.push(cells);
            }
            if (rows.length >= 2) out.push(rows);
        }
        return out;
    }

    function extractPageContext(doc, win) {
        var d = doc || document;
        var w = win || window;
        var title = cleanText(d.title || '');
        var url = w.location ? String(w.location.href || '') : '';
        var metaDesc = '';
        var descEl = d.querySelector('meta[name="description"], meta[property="og:description"]');
        if (descEl) metaDesc = cleanText(descEl.getAttribute('content') || '');

        var root = d.querySelector('article, main, [role="main"]') || d.body;
        var textBlocks = [];
        if (root) {
            var walkerNodes = root.querySelectorAll('h1, h2, h3, p, li, pre, blockquote');
            for (var i = 0; i < walkerNodes.length; i++) {
                var node = walkerNodes[i];
                if (node.closest && node.closest('nav, header, footer, aside, [aria-hidden="true"]')) continue;
                var txt = cleanText(node.textContent);
                if (txt.length >= 20) textBlocks.push(txt);
            }
        }
        if (textBlocks.length === 0 && root) {
            textBlocks.push(cleanText(root.innerText || root.textContent || ''));
        }
        var combinedText = textBlocks.join('\n').slice(0, 14000);

        var headings = [];
        var hEls = d.querySelectorAll('h1, h2, h3');
        for (var h = 0; h < hEls.length && headings.length < 20; h++) {
            var ht = cleanText(hEls[h].textContent);
            if (ht) headings.push(ht);
        }

        var selection = '';
        try {
            if (w.getSelection) selection = cleanText(String(w.getSelection() || ''));
        } catch (e) {}

        var activeTag = '';
        var activeEl = d.activeElement;
        if (activeEl && (activeEl.tagName === 'INPUT' || activeEl.tagName === 'TEXTAREA' || activeEl.isContentEditable)) {
            activeTag = activeEl.getAttribute('placeholder') || activeEl.getAttribute('name') || activeEl.tagName;
        }

        return {
            title: title,
            url: url,
            description: metaDesc,
            headings: headings,
            selection: selection.slice(0, 2000),
            text: combinedText,
            tables: extractTables(d, 5),
            hasFocusedInput: Boolean(activeTag),
            focusedInputHint: activeTag
        };
    }

    if (typeof module !== 'undefined' && module.exports) {
        module.exports = { extractPageContext: extractPageContext, extractTables: extractTables };
    }
    return typeof window !== 'undefined' && typeof document !== 'undefined'
        ? extractPageContext(document, window)
        : null;
})();

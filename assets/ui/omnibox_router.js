(function (root) {
    'use strict';

    var SEARCH_ENGINES = {
        duckduckgo: { name: 'DuckDuckGo', template: 'https://duckduckgo.com/?q=' },
        google: { name: 'Google', template: 'https://www.google.com/search?q=' },
        brave: { name: 'Brave Search', template: 'https://search.brave.com/search?q=' },
        startpage: { name: 'Startpage', template: 'https://www.startpage.com/do/search?query=' }
    };

    function looksLikeUrl(raw) {
        var s = String(raw || '').trim();
        if (!s || /\s/.test(s)) return false;
        if (/^(https?|app):\/\//i.test(s)) return true;
        return /^[a-zA-Z0-9-]+(\.[a-zA-Z0-9-]+)+(:\d+)?(\/.*)?$/.test(s);
    }

    function normalizeUrl(raw) {
        var s = String(raw || '').trim();
        if (!s) return 'https://app.local/ui/newtab.html';
        if (/^app:\/\//i.test(s)) return 'https://app.local/' + s.slice(6);
        if (/^https?:\/\//i.test(s)) return s;
        return 'https://' + s;
    }

    function buildSearchUrl(query, engineId) {
        var eng = SEARCH_ENGINES[engineId] || SEARCH_ENGINES.duckduckgo;
        return eng.template + encodeURIComponent(String(query || '').trim());
    }

    function isQuestionLike(query) {
        var q = String(query || '').trim();
        if (!q) return false;
        var lower = q.toLowerCase();
        return lower.endsWith('?')
                || /^(what|why|how|when|where|who|which|compare|explain|summarize|define|difference|best|vs)\b/.test(lower)
                || q.split(/\s+/).length >= 4;
    }

    function classifyOmniboxInput(rawInput, opts) {
        var optsObj = opts || {};
        var q = String(rawInput || '').trim();
        var engineId = optsObj.searchEngine || 'duckduckgo';
        var autoAiOnSearch = optsObj.autoAiOnSearch !== false;
        var hasApiKey = Boolean(optsObj.hasApiKey);

        if (!q) return { kind: 'empty', url: '', aiPrompt: '' };

        if (/^@ai\s+/i.test(q)) {
            return { kind: 'ai_only', url: '', aiPrompt: q.replace(/^@ai\s+/i, '').trim() };
        }
        if (/^\?/.test(q)) {
            var qp = q.slice(1).trim();
            return { kind: 'ai_only', url: '', aiPrompt: qp };
        }
        if (looksLikeUrl(q)) {
            return { kind: 'url', url: normalizeUrl(q), aiPrompt: '' };
        }
        var searchUrl = buildSearchUrl(q, engineId);
        var showAiCard = autoAiOnSearch && hasApiKey && isQuestionLike(q);
        return {
            kind: showAiCard ? 'search_plus_ai' : 'search',
            url: searchUrl,
            aiPrompt: showAiCard ? q : ''
        };
    }

    function heuristicTabGroup(tab) {
        var blob = ((tab && tab.title ? tab.title : '') + ' ' + (tab && tab.url ? tab.url : '')).toLowerCase();
        if (!blob.trim() || blob.indexOf('newtab') !== -1) return 'Start';
        if (/\b(github|stackoverflow|docs|developer|api|mdn|npm|kotlin|android)\b/.test(blob)) return 'Dev & Docs';
        if (/\b(amazon|flipkart|shop|cart|price|buy|store)\b/.test(blob)) return 'Shopping';
        if (/\b(youtube|twitch|netflix|music|spotify|video)\b/.test(blob)) return 'Media';
        if (/\b(news|bbc|cnn|reuters|times|hindu|verge|techcrunch|reddit)\b/.test(blob)) return 'News & Reading';
        if (/\b(wiki|arxiv|research|scholar|learn|course)\b/.test(blob)) return 'Research';
        return 'Browsing';
    }

    var api = {
        SEARCH_ENGINES: SEARCH_ENGINES,
        looksLikeUrl: looksLikeUrl,
        normalizeUrl: normalizeUrl,
        buildSearchUrl: buildSearchUrl,
        isQuestionLike: isQuestionLike,
        classifyOmniboxInput: classifyOmniboxInput,
        heuristicTabGroup: heuristicTabGroup
    };

    if (root) root.OmniboxRouter = api;
    if (typeof module !== 'undefined' && module.exports) module.exports = api;
})(typeof window !== 'undefined' ? window : (typeof global !== 'undefined' ? global : this));

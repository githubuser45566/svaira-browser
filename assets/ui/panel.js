(function () {
    'use strict';

    var bridge = window.SvairaBridge;
    var currentView = 'copilot';
    var currentLibSub = 'bookmarks';
    var activePageContext = null;
    var activeReaderData = null;
    var readerThemeIdx = 0;
    var readerThemes = ['theme-dark', 'theme-sepia', 'theme-light'];
    var readerFontSize = 15;
    var readerSerif = false;
    var ttsPlaying = false;
    var ttsRate = 1.0;

    var chatMessages = [];
    var streamBuffers = {};
    var activeStreamEl = {};
    var pendingExtractedCallback = null;
    var activeInlineMode = null;

    function setStreamingState(streaming) {
        var stopBtn = byId('btnStopPrompt');
        var sendBtn = byId('btnSendPrompt');
        if (stopBtn) stopBtn.style.display = streaming ? 'inline-block' : 'none';
        if (sendBtn) sendBtn.style.display = streaming ? 'none' : 'inline-block';
    }

    function byId(id) { return document.getElementById(id); }
    function escapeHtml(s) {
        return String(s == null ? '' : s)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;')
            .replace(/>/g, '&gt;').replace(/"/g, '&quot;');
    }

    window.openPanelView = function (viewName) {
        currentView = viewName || 'copilot';
        document.querySelectorAll('.ptab').forEach(function (b) {
            b.classList.toggle('active', b.dataset.view === currentView);
        });
        document.querySelectorAll('.view-pane').forEach(function (p) {
            p.classList.toggle('active', p.id === 'view-' + currentView);
        });
        byId('copilotComposer').style.display = (currentView === 'copilot') ? 'flex' : 'none';

        if (currentView === 'copilot') refreshCopilotHeader();
        else if (currentView === 'tabs') renderTabsView();
        else if (currentView === 'reader') loadReaderMode();
        else if (currentView === 'library') renderLibrary();
        else if (currentView === 'site') renderSiteControls();
        else if (currentView === 'settings') loadSettingsForm();
        else if (currentView === 'logs') renderLogsView();
    };

    window.onExternalAiQuery = function (prompt, compactCard) {
        window.openPanelView('copilot');
        if (!prompt) return;
        sendUserAiMessage(prompt, compactCard ? { useActivePage: false, prefixNote: 'AI Answer alongside Search' } : { useActivePage: true });
    };

    window.onTabsUpdated = function () {
        if (currentView === 'tabs') renderTabsView();
        if (currentView === 'site') renderSiteControls();
        if (currentView === 'copilot') refreshCopilotHeader();
    };
    window.onLogsUpdated = function () { if (currentView === 'logs') renderLogsView(); };
    window.onLibraryUpdated = function () { if (currentView === 'library') renderLibrary(); };
    window.onDownloadsUpdated = function () { if (currentView === 'library' && currentLibSub === 'downloads') renderLibrary(); };

    function refreshCopilotHeader() {
        if (!bridge) return;
        try {
            var info = JSON.parse(bridge.getActiveTabInfoJson() || '{}');
            var st = JSON.parse(bridge.getSettingsJson() || '{}');
            byId('copilotPageTitle').textContent = info.title || 'Start Page';
            byId('copilotPageHost').textContent = (info.url && !String(info.url).startsWith('https://app.local/'))
                ? info.url : 'Ask general questions or open a website to inspect';
            byId('copilotProviderPill').textContent = (st.provider || 'gemini').toUpperCase();
        } catch (e) {}
    }

    function ensurePageExtracted(mode, cb) {
        if (!bridge) { cb(null); return; }
        pendingExtractedCallback = cb;
        bridge.extractActivePage(mode);
    }

    window.onPageExtracted = function (mode, data) {
        if (mode === 'reader') {
            activeReaderData = data;
            renderReaderArticle(data);
            return;
        }
        activePageContext = data;
        if (pendingExtractedCallback) {
            var fn = pendingExtractedCallback;
            pendingExtractedCallback = null;
            fn(data);
        }
    };

    function appendChatMsg(role, html, reqId, options) {
        var feed = byId('chatFeed');
        var div = document.createElement('div');
        div.className = 'msg ' + role;
        if (options && options.badge) {
            var b = document.createElement('div');
            b.innerHTML = '<span class="badge cyan" style="margin-bottom:6px;">' + escapeHtml(options.badge) + '</span>';
            div.appendChild(b);
        }
        var body = document.createElement('div');
        body.innerHTML = html;
        div.appendChild(body);

        var actions = document.createElement('div');
        actions.className = 'msg-actions';
        div.appendChild(actions);
        feed.appendChild(div);
        feed.scrollTop = feed.scrollHeight;
        if (reqId) activeStreamEl[reqId] = { body: body, actions: actions, options: options || {} };
        return div;
    }

    function sendUserAiMessage(userText, opts) {
        var o = opts || {};
        appendChatMsg('user', escapeHtml(userText));

        var runWithContext = function (ctx) {
            var promptObj = o.customPromptObj || window.AiPrompts.buildAskPagePrompt(userText, o.useActivePage === false ? null : ctx);
            if (o.useActivePage === false) {
                promptObj = {
                    system: 'You are Svaira AI Search Assistant. Provide a direct, well-structured answer with concise bullet takeaways.',
                    user: userText
                };
            }
            chatMessages.push({ role: 'user', content: promptObj.user });
            if (chatMessages.length > 10) chatMessages = chatMessages.slice(-10);

            var reqId = 'req_' + Date.now();
            streamBuffers[reqId] = '';
            appendChatMsg('ai', '<span style="color:#94a3b8;">Thinking...</span>', reqId, {
                badge: o.prefixNote || '',
                allowHighlight: Boolean(ctx && ctx.url),
                allowInsertDraft: Boolean(o.isDraft)
            });
            if (bridge) {
                setStreamingState(true);
                bridge.streamAiChat(reqId, promptObj.system, JSON.stringify(chatMessages));
            }
        };

        if (o.useActivePage === false || o.customPromptObj) {
            runWithContext(activePageContext);
        } else {
            ensurePageExtracted('copilot', runWithContext);
        }
    }

    window.onAiStreamChunk = function (reqId, delta) {
        if (!activeStreamEl[reqId]) return;
        streamBuffers[reqId] = (streamBuffers[reqId] || '') + delta;
        activeStreamEl[reqId].body.innerHTML = window.AiPrompts.renderSafeMarkdown(streamBuffers[reqId]);
        var pb = document.querySelector('.panel-body');
        if (pb) pb.scrollTop = pb.scrollHeight;
    };

    window.onAiStreamDone = function (reqId, fullText) {
        if (reqId === testReqId) {
            byId('settingsStatusText').textContent = '✔ Connected: ' + (fullText || 'OK').slice(0, 60);
            byId('settingsStatusText').style.color = '#4ade80';
            testReqId = null;
            return;
        }
        if (reqId === groupReqId) {
            var groupMap = window.AiPrompts.parseTabGroupResponse(fullText, window.OmniboxRouter.heuristicTabGroup, cachedTabsForGrouping);
            if (bridge) bridge.applyTabGroups(JSON.stringify(groupMap));
            groupReqId = null;
            return;
        }
        if (reqId === insightReqId) {
            var card = byId('tabInsightCard');
            card.style.display = 'block';
            card.innerHTML = '<div style="font-size:12px;font-weight:700;color:#22d3ee;margin-bottom:6px;">🧠 Cross-Tab Reading Insights</div>'
                + '<div class="msg ai" style="padding:8px;border:none;">' + window.AiPrompts.renderSafeMarkdown(fullText) + '</div>';
            insightReqId = null;
            return;
        }

        var slot = activeStreamEl[reqId];
        if (!slot) return;
        setStreamingState(false);
        var finalTxt = fullText || streamBuffers[reqId] || '';
        slot.body.innerHTML = window.AiPrompts.renderSafeMarkdown(finalTxt);
        chatMessages.push({ role: 'assistant', content: finalTxt });

        var actions = slot.actions;
        actions.innerHTML = '';
        if (bridge && bridge.copyText && finalTxt) {
            var cpBtn = document.createElement('button');
            cpBtn.className = 'chip-btn';
            cpBtn.textContent = '📋 Copy';
            cpBtn.onclick = function () { bridge.copyText('Svaira AI', finalTxt); };
            actions.appendChild(cpBtn);
        }
        if (slot.options.allowHighlight && bridge) {
            var hlBtn = document.createElement('button');
            hlBtn.className = 'chip-btn';
            hlBtn.textContent = '🖍 Highlight on Page';
            hlBtn.onclick = function () {
                var quotes = finalTxt.match(/"([^"]{10,80})"/g) || finalTxt.split(/[.!\n]/).map(function (s) { return s.trim(); }).filter(function (s) { return s.length >= 16 && s.length <= 80; }).slice(0, 4);
                bridge.runPageAction('highlight', JSON.stringify(quotes.map(function (q) { return q.replace(/"/g, ''); })));
                bridge.closePanel();
            };
            actions.appendChild(hlBtn);
        }
        if (slot.options.allowInsertDraft && bridge) {
            var insBtn = document.createElement('button');
            insBtn.className = 'chip-btn primary';
            insBtn.textContent = '✍ Confirm & Insert into Input';
            insBtn.onclick = function () {
                bridge.runPageAction('insertDraft', JSON.stringify({ text: finalTxt }));
                bridge.closePanel();
            };
            actions.appendChild(insBtn);
        }
    };

    window.onAiStreamError = function (reqId, errMsg) {
        if (reqId === testReqId) {
            byId('settingsStatusText').textContent = '✖ ' + errMsg;
            byId('settingsStatusText').style.color = '#f87171';
            testReqId = null;
            return;
        }
        if (reqId === groupReqId) {
            var fallback = window.AiPrompts.parseTabGroupResponse('', window.OmniboxRouter.heuristicTabGroup, cachedTabsForGrouping);
            if (bridge) bridge.applyTabGroups(JSON.stringify(fallback));
            groupReqId = null;
            return;
        }
        setStreamingState(false);
        var slot = activeStreamEl[reqId];
        if (slot) {
            slot.body.innerHTML = '<div style="color:#f87171;">⚠️ ' + escapeHtml(errMsg) + '</div>';
        }
    };

    // Copilot actions
    byId('btnSummarize').onclick = function () {
        ensurePageExtracted('copilot', function (ctx) {
            if (!ctx || !ctx.text) {
                appendChatMsg('ai', 'Open a web article or page first so I can summarize it.');
                return;
            }
            sendUserAiMessage('Summarize: ' + (ctx.title || ctx.url), {
                customPromptObj: window.AiPrompts.buildSummaryPrompt(ctx)
            });
        });
    };

    byId('btnExtractTables').onclick = function () {
        ensurePageExtracted('copilot', function (ctx) {
            if (!ctx || !Array.isArray(ctx.tables) || ctx.tables.length === 0) {
                appendChatMsg('ai', 'No HTML data tables were detected on the current page.');
                return;
            }
            var csv = window.AiPrompts.tablesToCsv(ctx.tables);
            appendChatMsg('ai', '<strong>Extracted ' + ctx.tables.length + ' table(s):</strong><pre class="ai-code">' + escapeHtml(csv.slice(0, 6000)) + '</pre>');
        });
    };

    function closeInlinePrompt() {
        activeInlineMode = null;
        var card = byId('inlinePromptCard');
        if (card) card.style.display = 'none';
    }

    function submitInlinePrompt(overrideVal) {
        var val = (overrideVal != null ? String(overrideVal) : (byId('inlinePromptInput').value || '')).trim();
        var mode = activeInlineMode;
        closeInlinePrompt();
        if (!mode) return;
        if (mode === 'translate') {
            var lang = val || 'English';
            ensurePageExtracted('copilot', function (ctx) {
                if (!ctx || (!ctx.selection && !ctx.text)) {
                    appendChatMsg('ai', 'Open a page or select text to translate.');
                    return;
                }
                sendUserAiMessage('Translate to ' + lang, { customPromptObj: window.AiPrompts.buildTranslatePrompt(ctx, lang) });
            });
        } else if (mode === 'draft') {
            var instr = val || 'Write a concise helpful response';
            ensurePageExtracted('copilot', function (ctx) {
                sendUserAiMessage('Draft: ' + instr, {
                    customPromptObj: window.AiPrompts.buildDraftReplyPrompt(instr, ctx),
                    isDraft: true
                });
            });
        }
    }

    function openInlinePrompt(mode) {
        activeInlineMode = mode;
        var card = byId('inlinePromptCard');
        var title = byId('inlinePromptTitle');
        var chips = byId('inlinePromptChips');
        var input = byId('inlinePromptInput');
        if (!card || !chips || !input) return;
        chips.innerHTML = '';
        var presets = [];
        if (mode === 'translate') {
            title.textContent = '🌐 Translate Page / Selection To';
            input.placeholder = 'Target language (e.g. Hindi, English, Spanish)';
            input.value = 'English';
            presets = ['English', 'Hindi', 'Spanish', 'French', 'German', 'Japanese'];
        } else {
            title.textContent = '✍ Draft Reply for Page Input';
            input.placeholder = 'Describe what you want to write...';
            input.value = '';
            presets = ['Polite thank you', 'Concise professional reply', 'Ask a follow-up question'];
        }
        presets.forEach(function (label) {
            var b = document.createElement('button');
            b.className = 'chip-btn';
            b.textContent = label;
            b.onclick = function () { submitInlinePrompt(label); };
            chips.appendChild(b);
        });
        card.style.display = 'flex';
        input.focus();
    }

    byId('btnInlinePromptCancel').onclick = closeInlinePrompt;
    byId('btnInlinePromptGo').onclick = function () { submitInlinePrompt(null); };
    byId('inlinePromptInput').addEventListener('keydown', function (e) {
        if (e.key === 'Enter') {
            e.preventDefault();
            submitInlinePrompt(null);
        }
    });

    byId('btnTranslatePage').onclick = function () { openInlinePrompt('translate'); };
    byId('btnDraftReply').onclick = function () { openInlinePrompt('draft'); };

    byId('btnClearChat').onclick = function () {
        if (bridge && bridge.cancelAiStream) bridge.cancelAiStream();
        setStreamingState(false);
        chatMessages = [];
        byId('chatFeed').innerHTML = '';
        closeInlinePrompt();
    };

    byId('btnStopPrompt').onclick = function () {
        if (bridge && bridge.cancelAiStream) bridge.cancelAiStream();
        setStreamingState(false);
    };

    byId('btnSendPrompt').onclick = function () {
        var inp = byId('copilotPromptInput');
        var q = (inp.value || '').trim();
        if (!q) return;
        inp.value = '';
        sendUserAiMessage(q, { useActivePage: true });
    };
    byId('copilotPromptInput').addEventListener('keydown', function (e) {
        if (e.key === 'Enter') {
            e.preventDefault();
            byId('btnSendPrompt').click();
        }
    });

    // Tabs view & AI Grouping
    var groupReqId = null;
    var insightReqId = null;
    var testReqId = null;
    var cachedTabsForGrouping = [];

    function renderTabsView() {
        if (!bridge) return;
        var tabs = JSON.parse(bridge.getTabsJson() || '[]');
        var container = byId('tabGroupsContainer');
        container.innerHTML = '';

        var grouped = {};
        tabs.forEach(function (t) {
            var g = t.groupName || (t.isIncognito ? 'Private Tabs' : 'Open Tabs');
            if (!grouped[g]) grouped[g] = [];
            grouped[g].push(t);
        });

        Object.keys(grouped).forEach(function (groupLabel) {
            var sec = document.createElement('div');
            sec.innerHTML = '<div style="font-size:11px;font-weight:700;color:#94a3b8;margin-bottom:6px;text-transform:uppercase;">' + escapeHtml(groupLabel) + ' (' + grouped[groupLabel].length + ')</div>';
            var grid = document.createElement('div');
            grid.className = 'tab-grid';

            grouped[groupLabel].forEach(function (t) {
                var card = document.createElement('div');
                card.className = 'tab-card' + (t.isActive ? ' active' : '') + (t.isIncognito ? ' incognito' : '');
                card.innerHTML =
                    '<div class="row">'
                    + '<span class="badge ' + (t.isIncognito ? 'purple' : '') + '">' + (t.isIncognito ? '🕶 Private' : 'Tab') + '</span>'
                    + '<button class="btn-close" data-close="' + escapeHtml(t.id) + '" style="width:22px;height:22px;font-size:11px;">✕</button>'
                    + '</div>'
                    + '<div class="tab-card-title">' + escapeHtml(t.title || 'New Tab') + '</div>'
                    + '<div class="tab-card-url">' + escapeHtml(t.url || '') + '</div>'
                    + (t.blockedCount > 0 ? '<span class="badge cyan">🛡 ' + t.blockedCount + ' blocked</span>' : '');
                card.onclick = function (e) {
                    if (e.target && e.target.dataset && e.target.dataset.close) {
                        e.stopPropagation();
                        bridge.closeTab(e.target.dataset.close);
                        renderTabsView();
                        return;
                    }
                    bridge.switchTab(t.id);
                };
                grid.appendChild(card);
            });
            sec.appendChild(grid);
            container.appendChild(sec);
        });
    }

    byId('btnNewTab').onclick = function () { if (bridge) bridge.createTab('', false); };
    byId('btnNewIncognito').onclick = function () { if (bridge) bridge.createTab('', true); };
    byId('btnCloseIncognito').onclick = function () { if (bridge) { bridge.closeAllIncognito(); renderTabsView(); } };

    byId('btnAiGroupTabs').onclick = function () {
        if (!bridge) return;
        cachedTabsForGrouping = JSON.parse(bridge.getTabsJson() || '[]');
        var st = JSON.parse(bridge.getSettingsJson() || '{}');
        var hasKey = st.maskedKeys && st.maskedKeys[st.provider];
        if (!hasKey) {
            var localGroups = window.AiPrompts.parseTabGroupResponse('', window.OmniboxRouter.heuristicTabGroup, cachedTabsForGrouping);
            bridge.applyTabGroups(JSON.stringify(localGroups));
            return;
        }
        var p = window.AiPrompts.buildTabGroupingPrompt(cachedTabsForGrouping);
        groupReqId = 'grp_' + Date.now();
        bridge.streamAiChat(groupReqId, p.system, JSON.stringify([{ role: 'user', content: p.user }]));
    };

    byId('btnCrossTabInsights').onclick = function () {
        if (!bridge) return;
        var tabs = JSON.parse(bridge.getTabsJson() || '[]').filter(function (t) { return !t.isIncognito; });
        var card = byId('tabInsightCard');
        card.style.display = 'block';
        card.innerHTML = '<div style="font-size:12px;color:#94a3b8;">Synthesizing ' + tabs.length + ' open tab(s)...</div>';
        var p = window.AiPrompts.buildCrossTabSynthesisPrompt(tabs);
        insightReqId = 'ins_' + Date.now();
        bridge.streamAiChat(insightReqId, p.system, JSON.stringify([{ role: 'user', content: p.user }]));
    };

    // Reader Mode & TTS
    function loadReaderMode() {
        ensurePageExtracted('reader', null);
    }

    function renderReaderArticle(data) {
        var surf = byId('readerSurface');
        if (!data || !Array.isArray(data.blocks) || data.blocks.length === 0) {
            surf.innerHTML = '<div style="color:#94a3b8;font-size:13px;">Reader View works on web articles & documentation pages.</div>';
            return;
        }
        var blocksHtml = data.blocks.map(function (b, idx) {
            var tag = /^h[1-3]$/.test(b.tag) ? b.tag : (b.tag === 'blockquote' ? 'blockquote' : 'p');
            return '<' + tag + ' class="reader-block" id="rblk-' + idx + '">' + escapeHtml(b.text) + '</' + tag + '>';
        }).join('');
        surf.innerHTML = '<h2>' + escapeHtml(data.title || 'Article') + '</h2>'
            + '<div class="reader-meta">' + escapeHtml((data.byline ? data.byline + ' • ' : '') + (data.readMinutes || 1) + ' min read • ' + (data.wordCount || 0) + ' words') + '</div>'
            + blocksHtml;
    }

    byId('btnTtsPlay').onclick = function () {
        if (!bridge || !activeReaderData || !Array.isArray(activeReaderData.blocks)) return;
        if (ttsPlaying) {
            bridge.toggleReadAloud();
        } else {
            var chunks = activeReaderData.blocks.map(function (b) { return b.text; });
            bridge.startReadAloud(JSON.stringify(chunks), 0);
        }
    };
    byId('btnTtsPrev').onclick = function () { if (bridge) bridge.stepReadAloud(-1); };
    byId('btnTtsNext').onclick = function () { if (bridge) bridge.stepReadAloud(1); };
    byId('btnTtsSpeed').onclick = function () {
        var rates = [1.0, 1.25, 1.5, 1.75, 0.85];
        var next = rates[(rates.indexOf(ttsRate) + 1) % rates.length];
        ttsRate = next;
        byId('btnTtsSpeed').textContent = next + 'x';
        if (bridge) bridge.setReadAloudRate(next);
    };
    byId('btnReaderFontUp').onclick = function () {
        readerFontSize = Math.min(24, readerFontSize + 2);
        byId('readerSurface').style.fontSize = readerFontSize + 'px';
    };
    byId('btnReaderFontDown').onclick = function () {
        readerFontSize = Math.max(12, readerFontSize - 2);
        byId('readerSurface').style.fontSize = readerFontSize + 'px';
    };
    byId('btnReaderSerif').onclick = function () {
        readerSerif = !readerSerif;
        byId('readerSurface').style.fontFamily = readerSerif ? 'Georgia, serif' : 'system-ui, -apple-system, sans-serif';
    };
    byId('btnReaderTheme').onclick = function () {
        var surf = byId('readerSurface');
        surf.classList.remove(readerThemes[readerThemeIdx]);
        readerThemeIdx = (readerThemeIdx + 1) % readerThemes.length;
        surf.classList.add(readerThemes[readerThemeIdx]);
    };

    window.onTtsState = function (playing, idx, total, rate) {
        ttsPlaying = Boolean(playing);
        byId('btnTtsPlay').textContent = ttsPlaying ? '⏸ Pause' : '▶ Read Aloud';
        byId('ttsStatusText').textContent = total > 0
            ? (ttsPlaying ? 'Speaking paragraph ' + (idx + 1) + ' / ' + total : 'Paused at ' + (idx + 1) + ' / ' + total)
            : 'Tap Read Aloud to listen hands-free.';
        document.querySelectorAll('.reader-block.speaking').forEach(function (el) { el.classList.remove('speaking'); });
        if (ttsPlaying) {
            var cur = byId('rblk-' + idx);
            if (cur) { cur.classList.add('speaking'); cur.scrollIntoView({ behavior: 'smooth', block: 'center' }); }
        }
    };

    // Library (Bookmarks / History / Downloads)
    document.querySelectorAll('[data-lib]').forEach(function (btn) {
        btn.onclick = function () {
            currentLibSub = btn.dataset.lib;
            document.querySelectorAll('[data-lib]').forEach(function (b) { b.classList.toggle('primary', b === btn); });
            byId('btnClearHistory').style.display = (currentLibSub === 'history') ? 'inline-block' : 'none';
            renderLibrary();
        };
    });
    byId('libSearchInput').oninput = function () { renderLibrary(); };
    byId('btnClearHistory').onclick = function () {
        if (bridge) { bridge.clearHistory(); renderLibrary(); }
    };

    function renderLibrary() {
        if (!bridge) return;
        var q = byId('libSearchInput').value || '';
        var listEl = byId('libList');
        listEl.innerHTML = '';

        var items = [];
        if (currentLibSub === 'bookmarks') items = JSON.parse(bridge.getBookmarksJson(q) || '[]');
        else if (currentLibSub === 'history') items = JSON.parse(bridge.getHistoryJson(q) || '[]');
        else items = JSON.parse(bridge.getDownloadsJson() || '[]');

        if (!items.length) {
            listEl.innerHTML = '<div style="color:#94a3b8;font-size:13px;padding:16px;text-align:center;">No entries found.</div>';
            return;
        }
        items.forEach(function (it) {
            var row = document.createElement('div');
            row.className = 'list-item';
            if (currentLibSub === 'downloads') {
                row.innerHTML = '<div style="min-width:0;flex:1;"><div style="font-size:13px;font-weight:700;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">' + escapeHtml(it.filename) + '</div><div style="font-size:11px;color:#94a3b8;">' + escapeHtml(it.status) + ' • ' + escapeHtml(it.mimeType || '') + '</div></div>'
                    + '<button class="btn-secondary" data-del="1">✕</button>';
                row.onclick = function (e) {
                    if (e.target && e.target.dataset && e.target.dataset.del) {
                        e.stopPropagation();
                        if (bridge.deleteDownloadRecord) bridge.deleteDownloadRecord(it.id);
                        renderLibrary();
                    }
                };
            } else {
                row.innerHTML = '<div style="min-width:0;flex:1;"><div style="font-size:13px;font-weight:700;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">' + escapeHtml(it.title || it.url) + '</div><div style="font-size:11px;color:#94a3b8;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">' + escapeHtml(it.url) + '</div></div>'
                    + '<button class="btn-secondary" data-del="1">✕</button>';
                row.onclick = function (e) {
                    if (e.target && e.target.dataset && e.target.dataset.del) {
                        e.stopPropagation();
                        if (currentLibSub === 'bookmarks') bridge.removeBookmark(it.url);
                        else if (currentLibSub === 'history' && bridge.deleteHistoryEntry) bridge.deleteHistoryEntry(it.url);
                        renderLibrary();
                        return;
                    }
                    bridge.openUrl(it.url);
                };
            }
            listEl.appendChild(row);
        });
    }

    // Site Controls
    function renderSiteControls() {
        if (!bridge) return;
        var info = JSON.parse(bridge.getActiveTabInfoJson() || '{}');
        var p = info.sitePermissions || {};
        byId('siteOriginTitle').textContent = (p.origin || info.url || 'Current Tab');
        byId('siteStatsSub').textContent = 'Ads & trackers blocked: ' + (info.blockedCount || 0)
            + ' this tab • ' + (info.totalBlockedAllTime || 0) + ' total (' + (info.filterHostCount || 0) + ' host rules)';

        var bgActive = Boolean(info.backgroundPlay);
        byId('btnSiteToggleBgPlay').textContent = '🎧 Background Play: ' + (bgActive ? 'ON' : 'OFF');
        byId('btnSiteToggleBgPlay').classList.toggle('primary', bgActive);
        byId('btnSiteEnterPiP').onclick = function () { bridge.enterPiP(); };
        byId('btnSiteToggleBgPlay').onclick = function () {
            bridge.toggleBackgroundPlay(!bgActive);
        };
        byId('btnSiteShare').onclick = function () {
            if (bridge.shareUrl && info.url) bridge.shareUrl(info.title || '', info.url);
        };
        byId('btnSiteCopyUrl').onclick = function () {
            if (bridge.copyText && info.url) bridge.copyText('Page URL', info.url);
        };

        var map = [
            ['flagAdblock', 'adblock', p.adblock !== false],
            ['flagBgPlay', 'backgroundPlay', bgActive],
            ['flagDesktop', 'desktopMode', Boolean(p.desktopMode)],
            ['flagDarkWeb', 'darkWeb', Boolean(p.darkWeb)],
            ['flagJs', 'jsEnabled', p.jsEnabled !== false],
            ['flagPopups', 'popups', Boolean(p.popups)],
            ['flagLocation', 'location', Boolean(p.location)],
            ['flagCamera', 'camera', Boolean(p.camera)],
            ['flagMic', 'mic', Boolean(p.mic)]
        ];
        map.forEach(function (entry) {
            var el = byId(entry[0]);
            el.checked = entry[2];
            el.onchange = function () { bridge.toggleSiteFlag(entry[1], el.checked); };
        });

        try {
            var blocked = JSON.parse(bridge.getRecentBlockedAdsJson() || '[]');
            byId('recentBlockedList').textContent = blocked.length
                ? blocked.slice(-40).reverse().join('\n')
                : 'No blocked requests logged yet in this session.';
        } catch (e) {
            byId('recentBlockedList').textContent = 'Unable to load blocked requests.';
        }
    }

    // Diagnostic Logs
    var cachedLogsData = { path: '', lines: [] };
    function applyLogFilter() {
        var q = (byId('logFilterInput').value || '').trim().toLowerCase();
        var lines = cachedLogsData.lines || [];
        var filtered = q ? lines.filter(function (l) { return String(l).toLowerCase().indexOf(q) !== -1; }) : lines;
        byId('logCountBadge').textContent = filtered.length + ' lines';
        byId('logOutput').textContent = filtered.length ? filtered.join('\n') : 'No matching log lines.';
    }

    function renderLogsView() {
        if (!bridge) return;
        try {
            cachedLogsData = JSON.parse(bridge.getLogsJson() || '{"path":"","lines":[]}');
        } catch (e) {
            cachedLogsData = { path: '', lines: ['Failed to parse logs JSON'] };
        }
        byId('logPathText').textContent = cachedLogsData.path ? ('File: ' + cachedLogsData.path) : '';
        applyLogFilter();
    }

    byId('logFilterInput').oninput = applyLogFilter;
    byId('btnLogsRefresh').onclick = renderLogsView;
    byId('btnLogsCopy').onclick = function () { if (bridge) bridge.copyLogs(); };
    byId('btnLogsClear').onclick = function () { if (bridge) { bridge.clearLogs(); renderLogsView(); } };

    // Settings
    var settingsCache = {};
    var PROVIDER_API_PAGES = {
        gemini: { label: '🔑 Get Gemini API Key (aistudio.google.com) ↗', url: 'https://aistudio.google.com/app/apikey' },
        openai: { label: '🔑 Get OpenAI API Key (platform.openai.com) ↗', url: 'https://platform.openai.com/api-keys' },
        anthropic: { label: '🔑 Get Claude API Key (console.anthropic.com) ↗', url: 'https://console.anthropic.com/settings/keys' },
        openrouter: { label: '🔑 Get OpenRouter API Key (openrouter.ai) ↗', url: 'https://openrouter.ai/keys' },
        custom: { label: '🔑 Get Groq / Compatible Key (console.groq.com) ↗', url: 'https://console.groq.com/keys' }
    };

    function syncProviderApiLink(prov) {
        var linkEl = byId('providerApiLink');
        if (!linkEl) return;
        var info = PROVIDER_API_PAGES[prov] || PROVIDER_API_PAGES.gemini;
        var targetUrl = info.url;
        var label = info.label;
        if (prov === 'custom') {
            var customRaw = (byId('setCustomUrlInput').value || '').trim();
            if (/^https?:\/\/[^/]+/i.test(customRaw)) {
                try {
                    var parsed = new URL(customRaw);
                    targetUrl = parsed.origin;
                    label = '🔑 Open Custom Provider (' + parsed.host + ') ↗';
                } catch (_) {}
            }
        }
        linkEl.setAttribute('href', targetUrl);
        linkEl.textContent = label;
    }

    function syncModelFieldForProvider(prov) {
        byId('customUrlWrap').style.display = (prov === 'custom') ? 'block' : 'none';
        var defaults = {
            gemini: settingsCache.geminiModel || 'gemini-2.5-flash',
            openai: settingsCache.openaiModel || 'gpt-4o-mini',
            anthropic: settingsCache.anthropicModel || 'claude-sonnet-4-20250514',
            openrouter: settingsCache.openrouterModel || 'google/gemini-2.5-flash',
            custom: settingsCache.customModel || ''
        };
        byId('setModelInput').value = defaults[prov] || '';
        var masked = (settingsCache.maskedKeys && settingsCache.maskedKeys[prov]) || '';
        byId('maskedKeyBadge').textContent = masked ? ('Saved: ' + masked) : 'Not set';
        syncProviderApiLink(prov);
    }

    function loadSettingsForm() {
        if (!bridge) return;
        settingsCache = JSON.parse(bridge.getSettingsJson() || '{}');
        var prov = settingsCache.provider || 'gemini';
        byId('setProvider').value = prov;
        byId('setCustomUrlInput').value = settingsCache.customUrl || '';
        byId('setSearchEngine').value = settingsCache.searchEngine || 'duckduckgo';
        byId('setAutoAiSearch').checked = settingsCache.autoAiOnSearch !== false;
        byId('setAutoPipDefault').checked = settingsCache.autoPip !== false;
        byId('setBgPlayDefault').checked = settingsCache.backgroundPlay !== false;
        byId('setApiKeyInput').value = '';
        if (bridge.getAppVersionName) {
            byId('appVersionBadge').textContent = 'v' + bridge.getAppVersionName();
        }
        syncModelFieldForProvider(prov);
    }

    var latestUpdateApkUrl = '';
    var latestUpdateReleaseUrl = '';
    var latestUpdateVersion = '';
    window.triggerUpdateCheck = function () {
        if (!bridge || !bridge.checkForAppUpdate) return;
        byId('updateStatusText').textContent = 'Checking GitHub Releases...';
        byId('updateStatusText').style.color = '#94a3b8';
        byId('btnInstallUpdate').style.display = 'none';
        byId('updateNotesBox').style.display = 'none';
        bridge.checkForAppUpdate();
    };

    window.onAppUpdateChecked = function (res) {
        if (!res) return;
        byId('appVersionBadge').textContent = 'v' + (res.currentVersion || '1.0.0');
        if (!res.ok) {
            byId('updateStatusText').textContent = '✖ Update check failed: ' + (res.error || 'Unknown error');
            byId('updateStatusText').style.color = '#f87171';
            return;
        }
        if (!res.updateAvailable) {
            byId('updateStatusText').textContent = res.statusNote
                ? ('✔ ' + res.statusNote)
                : ('✔ You are on the latest version (v' + (res.latestVersion || res.currentVersion) + ').');
            byId('updateStatusText').style.color = '#4ade80';
            return;
        }
        latestUpdateApkUrl = res.apkUrl || '';
        latestUpdateReleaseUrl = res.releaseUrl || '';
        latestUpdateVersion = res.latestVersion || '';
        byId('updateStatusText').textContent = '⬆ New version available: v' + res.latestVersion;
        byId('updateStatusText').style.color = '#22d3ee';
        if (res.releaseNotes) {
            byId('updateNotesBox').textContent = res.releaseNotes;
            byId('updateNotesBox').style.display = 'block';
        }
        byId('btnInstallUpdate').style.display = (latestUpdateApkUrl || latestUpdateReleaseUrl) ? 'inline-block' : 'none';
    };

    window.onAppUpdateProgress = function (pct, msg) {
        byId('updateStatusText').textContent = msg || ('Updating: ' + pct + '%');
        byId('updateStatusText').style.color = pct > 0 ? '#22d3ee' : '#f87171';
    };

    byId('btnCheckUpdate').onclick = window.triggerUpdateCheck;
    byId('btnInstallUpdate').onclick = function () {
        if (bridge && bridge.downloadAppUpdate && (latestUpdateApkUrl || latestUpdateReleaseUrl)) {
            byId('updateStatusText').textContent = 'Starting download...';
            byId('updateStatusText').style.color = '#22d3ee';
            bridge.downloadAppUpdate(latestUpdateApkUrl, latestUpdateReleaseUrl, latestUpdateVersion);
        }
    };

    byId('setProvider').onchange = function () {
        syncModelFieldForProvider(byId('setProvider').value);
    };
    byId('setCustomUrlInput').oninput = function () {
        if (byId('setProvider').value === 'custom') syncProviderApiLink('custom');
    };
    byId('providerApiLink').onclick = function (e) {
        e.preventDefault();
        var url = this.getAttribute('href') || '';
        if (!url || !bridge) return;
        if (bridge.createTab) bridge.createTab(url, false);
        else if (bridge.openUrl) bridge.openUrl(url);
    };

    function persistSettingsForm() {
        if (!bridge) return;
        var prov = byId('setProvider').value;
        var keyVal = (byId('setApiKeyInput').value || '').trim();
        if (keyVal) {
            bridge.saveApiKey(prov, keyVal);
            byId('setApiKeyInput').value = '';
        }
        var payload = {
            provider: prov,
            customUrl: byId('setCustomUrlInput').value.trim(),
            searchEngine: byId('setSearchEngine').value,
            autoAiOnSearch: byId('setAutoAiSearch').checked,
            autoPip: byId('setAutoPipDefault').checked,
            backgroundPlay: byId('setBgPlayDefault').checked
        };
        payload[prov + 'Model'] = byId('setModelInput').value.trim();
        bridge.saveSettings(JSON.stringify(payload));
        loadSettingsForm();
    }

    byId('btnSaveSettings').onclick = function () {
        persistSettingsForm();
        byId('settingsStatusText').textContent = '✔ Encrypted key & preferences saved.';
        byId('settingsStatusText').style.color = '#4ade80';
    };

    byId('btnTestAi').onclick = function () {
        persistSettingsForm();
        byId('settingsStatusText').textContent = 'Testing cloud connection...';
        byId('settingsStatusText').style.color = '#94a3b8';
        testReqId = 'test_' + Date.now();
        bridge.streamAiChat(testReqId, 'Reply with one word: Connected', JSON.stringify([{ role: 'user', content: 'ping' }]));
    };

    document.querySelectorAll('.ptab').forEach(function (btn) {
        btn.onclick = function () { window.openPanelView(btn.dataset.view); };
    });
    byId('btnClosePanel').onclick = function () {
        if (bridge) bridge.closePanel();
    };
})();

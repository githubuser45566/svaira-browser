(function (root) {
    'use strict';

    function escapeHtml(s) {
        return String(s == null ? '' : s)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;');
    }

    function formatPageHeader(page) {
        if (!page) return 'No page loaded.';
        var lines = [];
        if (page.title) lines.push('Title: ' + page.title);
        if (page.url) lines.push('URL: ' + page.url);
        if (page.description) lines.push('Description: ' + page.description);
        if (Array.isArray(page.headings) && page.headings.length) {
            lines.push('Headings: ' + page.headings.slice(0, 12).join(' | '));
        }
        if (page.selection) lines.push('Selected text: ' + page.selection);
        if (page.text) lines.push('Content:\n' + String(page.text).slice(0, 11000));
        return lines.join('\n');
    }

    function buildSummaryPrompt(page) {
        return {
            system: 'You are Svaira AI Copilot. Summarize the provided web page concisely using a 2-sentence TL;DR followed by 3-5 bullet key takeaways. Include exact short quotes (8-16 words) if helpful so the user can highlight them on page.',
            user: 'Summarize this web page:\n\n' + formatPageHeader(page)
        };
    }

    function buildAskPagePrompt(question, page) {
        return {
            system: 'You are Svaira AI Copilot. Answer accurately based on the open web page context when relevant, clearly noting if something is outside the page text.',
            user: 'Page context:\n' + formatPageHeader(page) + '\n\nUser question: ' + String(question || '')
        };
    }

    function buildTranslatePrompt(page, targetLang) {
        var content = (page && page.selection) ? page.selection : (page && page.text ? page.text.slice(0, 5000) : '');
        return {
            system: 'Translate accurately and naturally into ' + (targetLang || 'English') + '. Preserve formatting.',
            user: 'Translate the following text:\n\n' + content
        };
    }

    function buildDraftReplyPrompt(instruction, page) {
        return {
            system: 'Draft a clear, concise text ready to paste into the focused input field (' + ((page && page.focusedInputHint) || 'text box') + '). Return ONLY the draft text without meta commentary.',
            user: 'Context page: ' + ((page && page.title) || '') + '\nSelected/page snippet: ' + ((page && (page.selection || page.text || '').slice(0, 2500)) || '') + '\nInstruction: ' + (instruction || 'Write a helpful reply')
        };
    }

    function buildTabGroupingPrompt(tabs) {
        var listText = (tabs || []).map(function (t) {
            return '- id="' + t.id + '" title="' + (t.title || '') + '" url="' + (t.url || '') + '"';
        }).join('\n');
        return {
            system: 'Group these open browser tabs into 2 to 5 concise topic categories. Output ONLY valid JSON object mapping tabId to short group name (e.g. {"tab_1":"Research"}).',
            user: 'Open tabs:\n' + listText
        };
    }

    function buildCrossTabSynthesisPrompt(tabs) {
        var summary = (tabs || []).filter(function (t) {
            return t.url && !String(t.url).startsWith('https://app.local/');
        }).map(function (t, i) {
            return (i + 1) + '. ' + (t.title || 'Untitled') + ' (' + t.url + ')';
        }).join('\n');
        return {
            system: 'You are Svaira Research Analyst. Synthesize themes, overlaps, and next steps across the user\'s open tabs.',
            user: 'Analyze my active browsing session tabs:\n' + (summary || 'No external tabs open.')
        };
    }

    function parseTabGroupResponse(rawText, fallbackFn, tabs) {
        var out = {};
        try {
            var m = String(rawText || '').match(/\{[\s\S]*\}/);
            if (m) {
                var parsed = JSON.parse(m[0]);
                if (parsed && typeof parsed === 'object') {
                    Object.keys(parsed).forEach(function (k) {
                        if (typeof parsed[k] === 'string' && parsed[k].trim()) {
                            out[k] = parsed[k].trim().slice(0, 28);
                        }
                    });
                }
            }
        } catch (e) {}
        if (Array.isArray(tabs) && typeof fallbackFn === 'function') {
            tabs.forEach(function (t) {
                if (!out[t.id]) out[t.id] = fallbackFn(t);
            });
        }
        return out;
    }

    function tablesToCsv(tables) {
        if (!Array.isArray(tables) || tables.length === 0) return '';
        return tables.map(function (tbl, idx) {
            var header = '# Table ' + (idx + 1) + '\n';
            var body = tbl.map(function (row) {
                return row.map(function (cell) {
                    var s = String(cell == null ? '' : cell).replace(/"/g, '""');
                    return /[",\n]/.test(s) ? '"' + s + '"' : s;
                }).join(',');
            }).join('\n');
            return header + body;
        }).join('\n\n');
    }

    function renderSafeMarkdown(md) {
        var safe = escapeHtml(String(md || ''));
        var codeTokens = [];
        safe = safe.replace(/```([\s\S]*?)```/g, function (_, code) {
            var idx = codeTokens.length;
            codeTokens.push('<pre class="ai-code">' + code.replace(/^\n+|\n+$/g, '') + '</pre>');
            return '@@SVAIRACODE' + idx + '@@';
        });
        safe = safe.replace(/`([^`]+)`/g, function (_, code) {
            var idx = codeTokens.length;
            codeTokens.push('<code class="ai-inline-code">' + code + '</code>');
            return '@@SVAIRACODE' + idx + '@@';
        });
        safe = safe.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
        safe = safe.replace(/^### (.+)$/gm, '<h4>$1</h4>');
        safe = safe.replace(/^## (.+)$/gm, '<h3>$1</h3>');
        safe = safe.replace(/^\s*[-*] (.+)$/gm, '<li>$1</li>');
        safe = safe.replace(/(<li>[\s\S]*?<\/li>)/g, '<ul>$1</ul>').replace(/<\/ul>\s*<ul>/g, '');
        safe = safe.replace(/\n{2,}/g, '</p><p>').replace(/\n/g, '<br>');
        safe = safe.replace(/@@SVAIRACODE(\d+)@@/g, function (_, i) {
            return codeTokens[Number(i)] || '';
        });
        return '<p>' + safe + '</p>';
    }

    var api = {
        buildSummaryPrompt: buildSummaryPrompt,
        buildAskPagePrompt: buildAskPagePrompt,
        buildTranslatePrompt: buildTranslatePrompt,
        buildDraftReplyPrompt: buildDraftReplyPrompt,
        buildTabGroupingPrompt: buildTabGroupingPrompt,
        buildCrossTabSynthesisPrompt: buildCrossTabSynthesisPrompt,
        parseTabGroupResponse: parseTabGroupResponse,
        tablesToCsv: tablesToCsv,
        renderSafeMarkdown: renderSafeMarkdown
    };

    if (root) root.AiPrompts = api;
    if (typeof module !== 'undefined' && module.exports) module.exports = api;
})(typeof window !== 'undefined' ? window : (typeof global !== 'undefined' ? global : this));

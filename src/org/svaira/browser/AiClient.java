package org.svaira.browser;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * BYOK Cloud AI streaming SSE client for Gemini, OpenAI, Anthropic, and OpenRouter/Custom.
 */
final class AiClient {

    interface StreamListener {
        void onChunk(String requestId, String textDelta);
        void onDone(String requestId, String fullText);
        void onError(String requestId, String errorMessage);
    }

    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final AtomicLong activeSeq = new AtomicLong(0);

    void cancelAll() {
        activeSeq.incrementAndGet();
    }

    void streamChat(
            final String requestId,
            final String provider,
            final String model,
            final String apiKey,
            final String customBaseUrl,
            final String systemPrompt,
            final JSONArray messages,
            final StreamListener listener
    ) {
        final long mySeq = activeSeq.incrementAndGet();
        executor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                if (apiKey == null || apiKey.trim().isEmpty()) {
                    listener.onError(requestId, "No API key configured for " + provider + ". Add your Cloud API key in AI Settings.");
                    return;
                }
                String cleanKey = apiKey.trim();
                String prov = provider == null ? "gemini" : provider.trim().toLowerCase();
                String effectiveModel = normalizeModel(prov, model);

                URL url;
                JSONObject body = new JSONObject();

                if ("gemini".equals(prov)) {
                    String geminiModel = effectiveModel.replaceFirst("^models/", "");
                    String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/"
                            + geminiModel + ":streamGenerateContent?alt=sse";
                    url = new URL(endpoint);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestProperty("x-goog-api-key", cleanKey);
                    body = buildGeminiPayload(systemPrompt, messages);
                } else if ("anthropic".equals(prov)) {
                    url = new URL("https://api.anthropic.com/v1/messages");
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestProperty("x-api-key", cleanKey);
                    conn.setRequestProperty("anthropic-version", "2023-06-01");
                    body = buildAnthropicPayload(effectiveModel, systemPrompt, messages);
                } else {
                    String base;
                    if ("openrouter".equals(prov)) {
                        base = "https://openrouter.ai/api/v1/chat/completions";
                    } else if ("custom".equals(prov) && customBaseUrl != null && !customBaseUrl.trim().isEmpty()) {
                        String b = customBaseUrl.trim();
                        base = b.endsWith("/chat/completions") ? b : (b.replaceAll("/+$", "") + "/chat/completions");
                    } else {
                        base = "https://api.openai.com/v1/chat/completions";
                    }
                    url = new URL(base);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestProperty("Authorization", "Bearer " + cleanKey);
                    if ("openrouter".equals(prov)) {
                        conn.setRequestProperty("HTTP-Referer", "https://svaira.app");
                        conn.setRequestProperty("X-Title", "Svaira");
                    }
                    body = buildOpenAiPayload(effectiveModel, systemPrompt, messages);
                }

                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(60000);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                conn.setRequestProperty("Accept", "text/event-stream, application/json");

                byte[] payloadBytes = body.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payloadBytes);
                }

                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    String errBody = readAll(conn.getErrorStream());
                    listener.onError(requestId, formatHttpError(prov, code, errBody));
                    return;
                }

                StringBuilder full = new StringBuilder();
                StringBuilder nonSseBody = new StringBuilder();
                boolean sawSse = false;
                String sseError = null;
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (activeSeq.get() != mySeq) return;
                        String trimmed = line.trim();
                        if (trimmed.isEmpty() || trimmed.startsWith(":")) continue;
                        if (trimmed.startsWith("data:")) {
                            sawSse = true;
                            String jsonPart = trimmed.substring(5).trim();
                            if ("[DONE]".equals(jsonPart)) break;
                            String errMsg = extractSseError(jsonPart);
                            if (errMsg != null) {
                                sseError = errMsg;
                                break;
                            }
                            String delta = extractSseDelta(prov, jsonPart);
                            if (delta != null && !delta.isEmpty()) {
                                full.append(delta);
                                listener.onChunk(requestId, delta);
                            }
                        } else if (!sawSse && nonSseBody.length() < 65536) {
                            nonSseBody.append(trimmed);
                        }
                    }
                }
                if (activeSeq.get() != mySeq) return;
                if (sseError != null) {
                    listener.onError(requestId, sseError);
                    return;
                }
                if (!sawSse && nonSseBody.length() > 0) {
                    String single = extractNonSseText(prov, nonSseBody.toString());
                    if (single != null && !single.isEmpty()) {
                        full.append(single);
                        listener.onChunk(requestId, single);
                    } else {
                        String errMsg = extractSseError(nonSseBody.toString());
                        if (errMsg != null) {
                            listener.onError(requestId, errMsg);
                            return;
                        }
                    }
                }
                listener.onDone(requestId, full.toString());
            } catch (Exception e) {
                if (activeSeq.get() == mySeq) {
                    listener.onError(requestId, "Request failed: " + (e.getMessage() != null ? e.getMessage() : "Network error"));
                }
            } finally {
                if (conn != null) {
                    try { conn.disconnect(); } catch (Exception ignored) {}
                }
            }
        });
    }

    private static String normalizeModel(String prov, String model) {
        if (model != null && !model.trim().isEmpty()) return model.trim();
        switch (prov) {
            case "gemini": return "gemini-2.5-flash";
            case "anthropic": return "claude-sonnet-4-20250514";
            case "openrouter": return "google/gemini-2.5-flash";
            default: return "gpt-4o-mini";
        }
    }

    private static JSONObject buildGeminiPayload(String systemPrompt, JSONArray messages) throws Exception {
        JSONObject root = new JSONObject();
        if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
            JSONObject sys = new JSONObject();
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("text", systemPrompt));
            sys.put("parts", parts);
            root.put("system_instruction", sys);
        }
        JSONArray contents = new JSONArray();
        if (messages != null) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                String role = "assistant".equals(m.optString("role")) ? "model" : "user";
                String text = m.optString("content", "");
                JSONArray parts = new JSONArray().put(new JSONObject().put("text", text));
                contents.put(new JSONObject().put("role", role).put("parts", parts));
            }
        }
        root.put("contents", contents);
        return root;
    }

    private static JSONObject buildAnthropicPayload(String model, String systemPrompt, JSONArray messages) throws Exception {
        JSONObject root = new JSONObject();
        root.put("model", model);
        root.put("max_tokens", 2048);
        root.put("stream", true);
        if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
            root.put("system", systemPrompt);
        }
        JSONArray out = new JSONArray();
        if (messages != null) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m == null) continue;
                String role = "assistant".equals(m.optString("role")) ? "assistant" : "user";
                out.put(new JSONObject().put("role", role).put("content", m.optString("content", "")));
            }
        }
        root.put("messages", out);
        return root;
    }

    private static JSONObject buildOpenAiPayload(String model, String systemPrompt, JSONArray messages) throws Exception {
        JSONObject root = new JSONObject();
        root.put("model", model);
        root.put("stream", true);
        JSONArray out = new JSONArray();
        if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
            out.put(new JSONObject().put("role", "system").put("content", systemPrompt));
        }
        if (messages != null) {
            for (int i = 0; i < messages.length(); i++) {
                JSONObject m = messages.optJSONObject(i);
                if (m != null) out.put(m);
            }
        }
        root.put("messages", out);
        return root;
    }

    private static String extractSseDelta(String prov, String jsonStr) {
        try {
            JSONObject obj = new JSONObject(jsonStr);
            if ("gemini".equals(prov)) {
                JSONArray cands = obj.optJSONArray("candidates");
                if (cands != null && cands.length() > 0) {
                    JSONObject content = cands.getJSONObject(0).optJSONObject("content");
                    JSONArray parts = content != null ? content.optJSONArray("parts") : null;
                    if (parts != null && parts.length() > 0) {
                        JSONObject p0 = parts.getJSONObject(0);
                        if (!p0.isNull("text")) {
                            return p0.optString("text", "");
                        }
                    }
                }
            } else if ("anthropic".equals(prov)) {
                if ("content_block_delta".equals(obj.optString("type"))) {
                    JSONObject delta = obj.optJSONObject("delta");
                    if (delta != null && !delta.isNull("text")) {
                        return delta.optString("text", "");
                    }
                }
            } else {
                JSONArray choices = obj.optJSONArray("choices");
                if (choices != null && choices.length() > 0) {
                    JSONObject delta = choices.getJSONObject(0).optJSONObject("delta");
                    if (delta != null && delta.has("content") && !delta.isNull("content")) {
                        return delta.optString("content", "");
                    }
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    private static String extractSseError(String jsonStr) {
        try {
            JSONObject obj = new JSONObject(jsonStr);
            JSONObject err = obj.optJSONObject("error");
            if (err != null) {
                String msg = !err.isNull("message") ? err.optString("message", "") : "";
                return msg.isEmpty() ? "API returned an error stream." : msg;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static String extractNonSseText(String prov, String jsonStr) {
        try {
            JSONObject obj = new JSONObject(jsonStr);
            if ("gemini".equals(prov)) {
                return extractSseDelta(prov, jsonStr);
            }
            if ("anthropic".equals(prov)) {
                JSONArray content = obj.optJSONArray("content");
                if (content != null && content.length() > 0) {
                    JSONObject c0 = content.optJSONObject(0);
                    if (c0 != null && !c0.isNull("text")) return c0.optString("text", "");
                }
                return "";
            }
            JSONArray choices = obj.optJSONArray("choices");
            if (choices != null && choices.length() > 0) {
                JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
                if (msg != null && !msg.isNull("content")) {
                    return msg.optString("content", "");
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    private static String formatHttpError(String prov, int code, String rawBody) {
        if (code == 401 || code == 403) {
            return "Authentication failed (" + code + ") for " + prov + ". Check your API key in AI Settings.";
        }
        if (code == 429) {
            return "Rate limit or quota exceeded (429) on " + prov + ". Retry shortly or switch model.";
        }
        String snippet = rawBody == null ? "" : rawBody.replaceAll("\\s+", " ").trim();
        if (snippet.length() > 160) snippet = snippet.substring(0, 160) + "...";
        return "API error HTTP " + code + (snippet.isEmpty() ? "" : ": " + snippet);
    }

    private static String readAll(InputStream is) {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null && sb.length() < 2048) {
                sb.append(line).append(' ');
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}

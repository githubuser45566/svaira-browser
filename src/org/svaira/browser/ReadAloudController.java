package org.svaira.browser;

import android.content.Context;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Paragraph-level Android TextToSpeech engine for Reader Mode & article Read Aloud.
 */
final class ReadAloudController {

    interface Callback {
        void onStateChanged(boolean playing, int index, int total, float rate);
    }

    private TextToSpeech tts;
    private volatile boolean ttsReady = false;
    private volatile boolean isPlaying = false;
    private float speechRate = 1.0f;
    private final List<String> paragraphs = new ArrayList<>();
    private int currentIndex = 0;
    private final Callback callback;

    ReadAloudController(Context ctx, Callback cb) {
        this.callback = cb;
        this.tts = new TextToSpeech(ctx.getApplicationContext(), status -> {
            ttsReady = (status == TextToSpeech.SUCCESS);
            if (ttsReady && tts != null) {
                try {
                    tts.setLanguage(Locale.getDefault());
                    tts.setSpeechRate(speechRate);
                } catch (Exception ignored) {}
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String utteranceId) {}

                    @Override
                    public void onDone(String utteranceId) {
                        if (!isPlaying) return;
                        currentIndex++;
                        if (currentIndex < paragraphs.size()) {
                            speakCurrent();
                        } else {
                            isPlaying = false;
                            currentIndex = 0;
                            emit();
                        }
                    }

                    @Override
                    public void onError(String utteranceId) {
                        isPlaying = false;
                        emit();
                    }
                });
            }
        });
    }

    void start(List<String> chunks, int startIdx) {
        paragraphs.clear();
        if (chunks != null) {
            for (String p : chunks) {
                String t = p == null ? "" : p.trim();
                if (!t.isEmpty()) paragraphs.add(t);
            }
        }
        if (paragraphs.isEmpty() || !ttsReady) {
            isPlaying = false;
            emit();
            return;
        }
        currentIndex = Math.max(0, Math.min(startIdx, paragraphs.size() - 1));
        isPlaying = true;
        speakCurrent();
    }

    void pauseOrResume() {
        if (paragraphs.isEmpty()) return;
        if (isPlaying) {
            isPlaying = false;
            try { if (tts != null) tts.stop(); } catch (Exception ignored) {}
            emit();
        } else {
            isPlaying = true;
            speakCurrent();
        }
    }

    void step(int delta) {
        if (paragraphs.isEmpty()) return;
        currentIndex = Math.max(0, Math.min(paragraphs.size() - 1, currentIndex + delta));
        if (isPlaying) speakCurrent();
        else emit();
    }

    void setRate(float rate) {
        speechRate = Math.max(0.75f, Math.min(2.25f, rate));
        if (ttsReady && tts != null) {
            try { tts.setSpeechRate(speechRate); } catch (Exception ignored) {}
            if (isPlaying) speakCurrent();
        }
        emit();
    }

    void stop() {
        isPlaying = false;
        currentIndex = 0;
        try { if (tts != null) tts.stop(); } catch (Exception ignored) {}
        emit();
    }

    void destroy() {
        isPlaying = false;
        try {
            if (tts != null) {
                tts.stop();
                tts.shutdown();
            }
        } catch (Exception ignored) {}
    }

    private void speakCurrent() {
        if (!ttsReady || tts == null || currentIndex < 0 || currentIndex >= paragraphs.size()) return;
        emit();
        Bundle params = new Bundle();
        params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "p_" + currentIndex);
        tts.setSpeechRate(speechRate);
        tts.speak(paragraphs.get(currentIndex), TextToSpeech.QUEUE_FLUSH, params, "p_" + currentIndex);
    }

    private void emit() {
        if (callback != null) {
            callback.onStateChanged(isPlaying, currentIndex, paragraphs.size(), speechRate);
        }
    }
}

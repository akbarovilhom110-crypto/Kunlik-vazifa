package uz.duolar.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import org.json.JSONArray;
import org.json.JSONObject;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import java.util.Locale;

public class MainActivity extends Activity {
    private WebView web;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private String pendingText = null;
    private float pendingRate = 1f;
    private int utterSeq = 0;
    private ValueCallback<Uri[]> fileCallback;
    private static final int FILE_REQ = 7;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("audio/*");
                try { startActivityForResult(Intent.createChooser(i, "Ovoz fayli"), FILE_REQ); }
                catch (Exception e) { fileCallback = null; return false; }
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");

        tts = new TextToSpeech(this, status -> {
            if (status != TextToSpeech.SUCCESS) { js("window.__ttsMissing&&window.__ttsMissing()"); return; }
            int r = tts.setLanguage(new Locale("ar", "SA"));
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                r = tts.setLanguage(new Locale("ar"));
            }
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                js("window.__ttsMissing&&window.__ttsMissing()");
            }
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) {
                    if (id.equals("u" + utterSeq)) js("window.__ttsDone&&window.__ttsDone()");
                }
                @Override public void onError(String id) { onDone(id); }
                // Telefon ovozi qaysi so'zni o'qiyotgani (so'zni rangli belgilash uchun)
                @Override public void onRangeStart(String id, int start, int end, int frame) {
                    if (id.equals("u" + utterSeq)) js("window.__ttsRange&&window.__ttsRange(" + start + "," + end + ")");
                }
            });
            ttsReady = true;
            if (pendingText != null) { doSpeak(pendingText, pendingRate); pendingText = null; }
        });

        web.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }

    private void js(final String code) { runOnUiThread(() -> web.evaluateJavascript(code, null)); }

    private void doSpeak(String text, float rate) {
        utterSeq++;
        tts.setSpeechRate(rate);
        Bundle b = new Bundle();
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, b, "u" + utterSeq);
    }

    class Bridge {
        @JavascriptInterface public void speak(String text, float rate) {
            if (!ttsReady) { pendingText = text; pendingRate = rate; return; }
            doSpeak(text, rate);
        }
        /** Telefondagi arabcha ovozlar ro'yxati (JSON) */
        @JavascriptInterface public String voices() {
            JSONArray a = new JSONArray();
            try {
                if (tts != null && tts.getVoices() != null) for (Voice v : tts.getVoices()) {
                    if (!"ar".equals(v.getLocale().getLanguage())) continue;
                    a.put(new JSONObject().put("name", v.getName()).put("loc", v.getLocale().toString())
                        .put("q", v.getQuality()).put("net", v.isNetworkConnectionRequired()));
                }
            } catch (Exception ignored) {}
            return a.toString();
        }
        @JavascriptInterface public void setVoice(final String name) {
            if (tts == null || tts.getVoices() == null) return;
            for (Voice v : tts.getVoices()) if (v.getName().equals(name)) { tts.setVoice(v); break; }
        }
        @JavascriptInterface public void setPitch(float p) { if (tts != null) tts.setPitch(p); }
        @JavascriptInterface public void stop() {
            pendingText = null; utterSeq++;
            if (tts != null) tts.stop();
        }
        @JavascriptInterface public void keepAwake(final boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }
        @JavascriptInterface public void openTtsSettings() {
            runOnUiThread(() -> {
                try { startActivity(new Intent("com.android.settings.TTS_SETTINGS")); }
                catch (Exception e) {
                    try { startActivity(new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)); } catch (Exception ignored) {}
                }
            });
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == FILE_REQ && fileCallback != null) {
            Uri[] r = null;
            if (res == RESULT_OK && data != null && data.getData() != null) r = new Uri[]{data.getData()};
            fileCallback.onReceiveValue(r);
            fileCallback = null;
            return;
        }
        super.onActivityResult(req, res, data);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (tts != null) { tts.stop(); tts.shutdown(); }
        web.destroy();
        super.onDestroy();
    }
}

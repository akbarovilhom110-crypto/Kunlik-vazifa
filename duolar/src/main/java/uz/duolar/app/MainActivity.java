package uz.duolar.app;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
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

    /* ---- Qo'ng'iroq / boshqa ovoz kelganda avtomatik to'xtash ---- */
    private AudioManager am;
    private AudioFocusRequest focusReq;
    private boolean haveFocus = false;
    private final AudioManager.OnAudioFocusChangeListener focusListener = change -> {
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            // kiruvchi/chiquvchi qo'ng'iroq, budilnik, boshqa ilova ovozi
            interrupt("call");
        }
    };
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { interrupt("noisy"); } // naushnik uzildi
    };
    private boolean noisyReg = false;

    private void interrupt(String why) {
        runOnUiThread(() -> {
            if (tts != null) tts.stop();
            js("window.__interrupt&&window.__interrupt('" + why + "')");
            releaseFocus();
        });
    }
    private void requestFocus() {
        if (am == null) am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (haveFocus || am == null) return;
        int r;
        if (Build.VERSION.SDK_INT >= 26) {
            focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener(focusListener).setWillPauseWhenDucked(true).build();
            r = am.requestAudioFocus(focusReq);
        } else {
            r = am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        haveFocus = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        if (!noisyReg) { registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)); noisyReg = true; }
    }
    private void releaseFocus() {
        if (am != null && haveFocus) {
            if (Build.VERSION.SDK_INT >= 26 && focusReq != null) am.abandonAudioFocusRequest(focusReq);
            else am.abandonAudioFocus(focusListener);
        }
        haveFocus = false;
        if (noisyReg) { try { unregisterReceiver(noisy); } catch (Exception ignored) {} noisyReg = false; }
    }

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
                if (on) { getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); requestFocus(); }
                else { getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); releaseFocus(); }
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
        releaseFocus();
        if (tts != null) { tts.stop(); tts.shutdown(); }
        web.destroy();
        super.onDestroy();
    }
}

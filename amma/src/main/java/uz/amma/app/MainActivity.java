package uz.amma.app;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Amma pora: WebView (assets/index.html) + mikrofon orqali qiroatni tanish (Android SpeechRecognizer, arabcha).
 * Tanilgan matn JS'ga yuboriladi: window.__sr({type, text}).
 */
public class MainActivity extends Activity {
    private WebView web;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SpeechRecognizer sr;
    private boolean listening = false;
    private int restarts = 0;
    private static final int MIC_REQ = 31;
    private AudioManager am;
    private int savedNotifVol = -1, savedSysVol = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);
        am = (AudioManager) getSystemService(AUDIO_SERVICE);

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }
        });
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }

    private void js(final String code) {
        ui.post(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    private void send(String type, String text) {
        try {
            JSONObject o = new JSONObject().put("type", type).put("text", text == null ? "" : text);
            js("window.__sr&&window.__sr(" + o.toString() + ")");
        } catch (Exception ignored) {}
    }

    /* ---------------- Nutqni tanish ---------------- */

    /** Google tanish xizmatini afzal ko'ramiz (arabchani yaxshi taniydi) */
    private SpeechRecognizer createRecognizer() {
        try {
            List<ResolveInfo> list = getPackageManager().queryIntentServices(
                    new Intent("android.speech.RecognitionService"), 0);
            ComponentName google = null;
            for (ResolveInfo ri : list) {
                String pkg = ri.serviceInfo.packageName;
                if (pkg.contains("googlequicksearchbox")) { google = new ComponentName(pkg, ri.serviceInfo.name); break; }
                if (pkg.contains("google") && google == null) google = new ComponentName(pkg, ri.serviceInfo.name);
            }
            if (google != null) return SpeechRecognizer.createSpeechRecognizer(this, google);
        } catch (Exception ignored) {}
        return SpeechRecognizer.createSpeechRecognizer(this);
    }

    private Intent recognizerIntent() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-SA");
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-SA");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15000L);
        return i;
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle b) { restarts = 0; send("ready", ""); }
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float v) {}
        @Override public void onBufferReceived(byte[] b) {}
        @Override public void onEndOfSpeech() {}
        @Override public void onEvent(int t, Bundle b) {}
        @Override public void onPartialResults(Bundle b) {
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (r != null && !r.isEmpty() && r.get(0) != null && !r.get(0).isEmpty()) send("partial", r.get(0));
        }
        @Override public void onResults(Bundle b) {
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            send("final", r != null && !r.isEmpty() ? r.get(0) : "");
            again(60);
        }
        @Override public void onError(int e) {
            switch (e) {
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    listening = false; send("error", "perm"); restoreBeep(); return;
                case 12: case 13: // til qo'llab-quvvatlanmaydi / yuklanmagan
                    listening = false; send("error", "lang"); restoreBeep(); return;
                case SpeechRecognizer.ERROR_NETWORK: case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                    send("warn", "net"); break;
                case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                    resetRecognizer(); break;
                default: break;
            }
            if (++restarts > 25) { listening = false; send("error", "stuck"); restoreBeep(); return; }
            again(e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ? 400 : 120);
        }
    };

    private void resetRecognizer() {
        try { if (sr != null) sr.destroy(); } catch (Exception ignored) {}
        sr = null;
    }

    private void again(long delay) {
        ui.postDelayed(() -> { if (listening) startRec(); }, delay);
    }

    private void startRec() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { listening = false; send("error", "none"); return; }
        if (sr == null) { sr = createRecognizer(); sr.setRecognitionListener(listener); }
        try { sr.startListening(recognizerIntent()); }
        catch (Exception ex) { resetRecognizer(); again(300); }
    }

    /** Har qayta ishga tushishda chiqadigan «dit» tovushini o'chirib turamiz */
    private void muteBeep() {
        try {
            if (savedNotifVol < 0) {
                savedNotifVol = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION);
                savedSysVol = am.getStreamVolume(AudioManager.STREAM_SYSTEM);
            }
            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0);
            am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0);
        } catch (Exception ignored) {} // «Bezovta qilmang» rejimida ruxsat bo'lmasligi mumkin
    }

    private void restoreBeep() {
        try {
            if (savedNotifVol >= 0) {
                am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotifVol, 0);
                am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSysVol, 0);
            }
        } catch (Exception ignored) {}
        savedNotifVol = savedSysVol = -1;
    }

    private void doStart() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_REQ);
            return;
        }
        listening = true;
        restarts = 0;
        muteBeep();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        startRec();
    }

    private void doStop() {
        listening = false;
        ui.removeCallbacksAndMessages(null);
        try { if (sr != null) sr.cancel(); } catch (Exception ignored) {}
        restoreBeep();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == MIC_REQ) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) doStart();
            else send("error", "perm");
        }
    }

    class Bridge {
        @JavascriptInterface public void startListen() { ui.post(MainActivity.this::doStart); }
        @JavascriptInterface public void stopListen() { ui.post(MainActivity.this::doStop); }
        @JavascriptInterface public boolean available() { return SpeechRecognizer.isRecognitionAvailable(MainActivity.this); }
        @JavascriptInterface public void keepAwake(final boolean on) {
            ui.post(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else if (!listening) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }
        @JavascriptInterface public void openAppSettings() {
            ui.post(() -> {
                try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
                catch (Exception ignored) {}
            });
        }
        /** Google ovozli yozish sozlamalari (arabcha oflayn paketni yuklash uchun) */
        @JavascriptInterface public void openVoiceSettings() {
            ui.post(() -> {
                Intent[] tries = {
                    new Intent().setComponent(new ComponentName("com.google.android.googlequicksearchbox",
                            "com.google.android.apps.gsa.settingsui.VoiceSearchPreferences")),
                    new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
                    new Intent(Settings.ACTION_SETTINGS)
                };
                for (Intent i : tries) { try { startActivity(i); return; } catch (Exception ignored) {} }
            });
        }
    }

    @Override protected void onPause() {
        super.onPause();
        if (listening) { doStop(); send("stopped", ""); }
    }

    @Override protected void onDestroy() {
        doStop();
        resetRecognizer();
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (web != null) {
            web.evaluateJavascript("window.__back?window.__back():false", v -> {
                if (!"true".equals(v)) MainActivity.super.onBackPressed();
            });
        } else super.onBackPressed();
    }
}

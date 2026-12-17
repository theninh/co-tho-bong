package vn.theninh.cothobong;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;

/** Vỏ Android cho app web Cô Thỏ Bông: màn hình luôn sáng + giọng đọc/nghe của Android cho trang web. */
public class MainActivity extends Activity {
  static final String HOME = "https://theninh.github.io/co-tho-bong/";
  WebView web;
  TextToSpeech tts;
  volatile boolean ttsReady = false;
  SpeechRecognizer sr;
  String srId = null;
  final Handler ui = new Handler(Looper.getMainLooper());

  @Override protected void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    web = new WebView(this);
    setContentView(web);
    WebSettings s = web.getSettings();
    s.setJavaScriptEnabled(true);
    s.setDomStorageEnabled(true);
    s.setDatabaseEnabled(true);
    s.setMediaPlaybackRequiresUserGesture(false);
    s.setUserAgentString(s.getUserAgentString() + " CoThoBongApp/1.0");
    web.addJavascriptInterface(new Bridge(), "AndroidVoice");
    web.setWebViewClient(new WebViewClient() {
      @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
        String u = r.getUrl().toString();
        if (u.startsWith("https://theninh.github.io/")) return false;
        try { startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl())); } catch (Exception ignored) {}
        return true;
      }
    });
    web.setWebChromeClient(new WebChromeClient() {
      @Override public void onPermissionRequest(PermissionRequest r) { r.grant(r.getResources()); }
    });
    tts = new TextToSpeech(this, status -> {
      ttsReady = status == TextToSpeech.SUCCESS;
      if (!ttsReady) return;
      tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
        @Override public void onStart(String id) {}
        @Override public void onDone(String id) { emit("tts", "{\"id\":" + JSONObject.quote(id) + ",\"ev\":\"end\"}"); }
        @Override public void onError(String id) { emit("tts", "{\"id\":" + JSONObject.quote(id) + ",\"ev\":\"error\"}"); }
        @Override public void onStop(String id, boolean interrupted) { emit("tts", "{\"id\":" + JSONObject.quote(id) + ",\"ev\":\"end\"}"); }
      });
      emit("ready", "{}");
    });
    if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
    }
    if (state != null) web.restoreState(state); else web.loadUrl(HOME);
  }

  void emit(String kind, String json) {
    ui.post(() -> { if (web != null) web.evaluateJavascript("window.__andrEv&&window.__andrEv('" + kind + "'," + json + ")", null); });
  }

  class Bridge {
    @JavascriptInterface public boolean ready() { return ttsReady; }

    @JavascriptInterface public String voices() {
      JSONArray a = new JSONArray();
      try {
        if (ttsReady) {
          Set<Voice> vs = tts.getVoices();
          if (vs != null) for (Voice v : vs) {
            if (v.isNetworkConnectionRequired() && v.getFeatures() != null && v.getFeatures().contains("notInstalled")) continue;
            JSONObject o = new JSONObject();
            o.put("name", v.getName());
            o.put("lang", v.getLocale().toLanguageTag());
            o.put("localService", !v.isNetworkConnectionRequired());
            a.put(o);
          }
        }
      } catch (Exception ignored) {}
      return a.toString();
    }

    @JavascriptInterface public void speak(String text, String lang, float rate, float pitch, String voiceName, String id) {
      ui.post(() -> {
        if (!ttsReady) { emit("tts", "{\"id\":" + JSONObject.quote(id) + ",\"ev\":\"end\"}"); return; }
        try {
          boolean set = false;
          if (voiceName != null && !voiceName.isEmpty() && tts.getVoices() != null) {
            for (Voice v : tts.getVoices()) if (v.getName().equals(voiceName)) { tts.setVoice(v); set = true; break; }
          }
          if (!set) tts.setLanguage(Locale.forLanguageTag(lang == null || lang.isEmpty() ? "en-US" : lang));
          tts.setSpeechRate(rate <= 0 ? 1f : rate);
          tts.setPitch(pitch <= 0 ? 1f : pitch);
          Bundle p = new Bundle();
          tts.speak(text, TextToSpeech.QUEUE_ADD, p, id);
        } catch (Exception e) { emit("tts", "{\"id\":" + JSONObject.quote(id) + ",\"ev\":\"error\"}"); }
      });
    }

    @JavascriptInterface public void stopSpeak() { ui.post(() -> { if (ttsReady) tts.stop(); }); }

    @JavascriptInterface public void listen(String lang, String id) {
      ui.post(() -> {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
          requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
          emitSr(id, "error", "\"code\":\"not-allowed\""); emitSr(id, "end", null); return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(MainActivity.this)) {
          emitSr(id, "error", "\"code\":\"service-not-allowed\""); emitSr(id, "end", null); return;
        }
        if (sr != null) { try { sr.destroy(); } catch (Exception ignored) {} }
        sr = SpeechRecognizer.createSpeechRecognizer(MainActivity.this);
        srId = id;
        final boolean[] ended = {false};
        sr.setRecognitionListener(new RecognitionListener() {
          public void onReadyForSpeech(Bundle b) {}
          public void onBeginningOfSpeech() {}
          public void onRmsChanged(float v) {}
          public void onBufferReceived(byte[] b) {}
          public void onEndOfSpeech() {}
          public void onEvent(int t, Bundle b) {}
          public void onPartialResults(Bundle b) {
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (r != null && !r.isEmpty()) emitSr(id, "partial", "\"text\":" + JSONObject.quote(r.get(0)));
          }
          public void onResults(Bundle b) {
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            JSONArray a = new JSONArray();
            if (r != null) for (String x : r) a.put(x);
            if (a.length() > 0) emitSr(id, "final", "\"alts\":" + a);
            if (!ended[0]) { ended[0] = true; emitSr(id, "end", null); }
          }
          public void onError(int e) {
            String code = (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) ? "not-allowed"
                : (e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) ? "no-speech" : "error-" + e;
            emitSr(id, "error", "\"code\":" + JSONObject.quote(code));
            if (!ended[0]) { ended[0] = true; emitSr(id, "end", null); }
          }
        });
        Intent it = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        it.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        it.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang == null || lang.isEmpty() ? "en-US" : lang);
        it.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        it.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        it.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500);
        it.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500);
        it.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        try { sr.startListening(it); } catch (Exception ex) { emitSr(id, "error", "\"code\":\"error\""); emitSr(id, "end", null); }
      });
    }

    @JavascriptInterface public void stopListen() { ui.post(() -> { if (sr != null) try { sr.stopListening(); } catch (Exception ignored) {} }); }
  }

  void emitSr(String id, String ev, String extra) {
    emit("sr", "{\"id\":" + JSONObject.quote(id) + ",\"ev\":\"" + ev + "\"" + (extra == null ? "" : "," + extra) + "}");
  }

  @Override public void onBackPressed() { if (web != null && web.canGoBack()) web.goBack(); else super.onBackPressed(); }
  @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); if (web != null) web.saveState(out); }
  @Override protected void onResume() { super.onResume(); getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); }
  @Override protected void onDestroy() {
    if (sr != null) try { sr.destroy(); } catch (Exception ignored) {}
    if (tts != null) try { tts.shutdown(); } catch (Exception ignored) {}
    super.onDestroy();
  }
}

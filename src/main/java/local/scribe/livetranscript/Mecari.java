package local.scribe.livetranscript;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

// An offscreen WebView runs the bundled Mecari WASM in its renderer process.
// There is no JavaScript interface, remote page, file access or network access.
final class Mecari {
    private static final String BASE = "https://audia.invalid/";
    private static final Map<String, String> FILES = Map.of(
            "index.html", "text/html",
            "readings.js", "application/javascript",
            "mecari_wasm_wrapper.js", "application/javascript",
            "mecari_wasm_wrapper.wasm", "application/wasm",
            "mecari_readings_pitch.bin.xz", "application/octet-stream",
            "mecari_pron_aligner.bin", "application/octet-stream");

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<Request> queue = new ArrayDeque<>();
    private WebView view;
    private boolean ready, failed, busy, closed;
    private final Runnable timeout = this::fail;

    private static final class Request {
        final String sentence;
        final Consumer<List<JapaneseReadings.Reading>> callback;
        Request(String sentence, Consumer<List<JapaneseReadings.Reading>> callback) {
            this.sentence = sentence;
            this.callback = callback;
        }
    }

    Mecari(Context context) {
        this.context = context;
    }

    void lookup(String sentence, Consumer<List<JapaneseReadings.Reading>> callback) {
        if (closed) return;
        if (failed || sentence.length() > 2048) {
            callback.accept(List.of());
            return;
        }
        queue.add(new Request(sentence, callback));
        if (view == null && queue.size() == 1) main.post(this::start);
        else if (ready) next();
    }

    private void start() {
        if (closed) return;
        long start = SystemClock.elapsedRealtime();
        try {
            view = new WebView(context);
            var settings = view.getSettings();
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setBlockNetworkLoads(true);
            settings.setJavaScriptEnabled(true);
            view.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                    return true;
                }

                @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest request) {
                    String url = request.getUrl().toString();
                    String file = url.startsWith(BASE) ? url.substring(BASE.length()) : "";
                    String type = FILES.get(file);
                    if (type != null) {
                        try {
                            return new WebResourceResponse(type, null,
                                    context.getAssets().open("mecari/" + file, AssetManager.ACCESS_STREAMING));
                        } catch (IOException ignored) { }
                    }
                    return new WebResourceResponse("text/plain", "UTF-8", null);
                }

                @Override public void onPageFinished(WebView v, String url) {
                    if (v == view && !ready) poll(start);
                }

                @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
                    if (v == view) fail();
                    return true;
                }
            });
            main.postDelayed(timeout, 25000);
            view.loadUrl(BASE + "index.html");
        } catch (RuntimeException | LinkageError unavailable) {
            fail();
        }
    }

    private void poll(long start) {
        if (view == null || ready) return;
        view.evaluateJavascript("window.ready", value -> {
            if (view == null) return;
            if ("1".equals(value)) {
                main.removeCallbacks(timeout);
                ready = true;
                Log.i("Mecari", "Pitch model and aligner ready in " + (SystemClock.elapsedRealtime() - start) + " ms");
                next();
            } else if ("0".equals(value)) main.postDelayed(() -> poll(start), 100);
            else fail();
        });
    }

    private void next() {
        if (!ready || busy || queue.isEmpty()) return;
        busy = true;
        Request request = queue.getFirst();
        main.postDelayed(timeout, 5000);
        // Pass transcript text only as a JSON string. Only return ruby spans. The
        // pitch prediction is available from analyze() for a future pitch view.
        view.evaluateJavascript("analyze(" + JSONObject.quote(request.sentence) + ").readings", json -> {
            if (view == null) return;
            main.removeCallbacks(timeout);
            busy = false;
            queue.removeFirst();
            request.callback.accept(parse(json, request.sentence));
            next();
        });
    }

    private static List<JapaneseReadings.Reading> parse(String json, String sentence) {
        if (json == null || json.equals("null")) return List.of();
        try {
            JSONArray spans = new JSONArray(json);
            List<JapaneseReadings.Reading> readings = new ArrayList<>();
            int previousEnd = 0;
            for (int i = 0; i < spans.length(); i++) {
                JSONArray span = spans.getJSONArray(i);
                int start = span.getInt(0), end = span.getInt(1);
                String kana = span.getString(2);
                if (start < previousEnd || end <= start || end > sentence.length() || kana.isEmpty()) return List.of();
                readings.add(new JapaneseReadings.Reading(start, end, kana));
                previousEnd = end;
            }
            return readings;
        } catch (JSONException invalid) {
            return List.of();
        }
    }

    private void fail() {
        if (closed || failed) return;
        failed = true;
        Log.w("Mecari", "Furigana unavailable.");
        destroyView();
        while (!queue.isEmpty()) queue.removeFirst().callback.accept(List.of());
    }

    private void destroyView() {
        ready = false;
        main.removeCallbacksAndMessages(null);
        WebView old = view;
        view = null;
        if (old != null) old.destroy();
    }

    void close() {
        closed = true;
        queue.clear();
        destroyView();
    }
}

package io.github.steph770.schmotify;

import android.annotation.SuppressLint;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/** Zeigt die Schmotify-Oberfläche und verbindet sie mit dem Abspieldienst. */
public class MainActivity extends ComponentActivity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final List<Consumer<PlaybackService>> pending = new ArrayList<>();
    private WebView web;
    private WebHost host;
    @Nullable private ListenableFuture<MediaController> controller;
    @Nullable private ValueCallback<Uri[]> fileWish;
    private String loadedWith;
    private volatile boolean packBusy;
    static boolean visible;            // Oberfläche ist gerade zu sehen
    private volatile boolean pageNew;  // neuere Oberfläche liegt bereit
    private long looked, hidden;       // zuletzt nach Updates gesehen, zuletzt verlassen

    private final ActivityResultLauncher<String[]> filePicker = registerForActivityResult(new ActivityResultContracts.OpenDocument(), u -> {
        if (fileWish != null) fileWish.onReceiveValue(u == null ? null : new Uri[]{u});
        fileWish = null;
    });

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(@Nullable Bundle b) {
        super.onCreate(b);
        host = new WebHost(this);
        web = new WebView(this);
        web.setBackgroundColor(getColor(R.color.bg));
        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, in) -> {
            Insets i = in.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setTextZoom(100);
        web.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        web.addJavascriptInterface(new Bridge(), "SchmotifyApp");
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) { return host.handle(r); }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                // Fremde Seiten gehören in den Browser und bekommen nie Zugriff auf die Brücke
                if (r.getUrl().toString().startsWith(WebHost.START)) return false;
                if (!WebHost.HOST.equals(r.getUrl().getHost())) try { startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl())); } catch (Exception ignored) { }
                return true;
            }
            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) { recreate(); return true; }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileWish != null) fileWish.onReceiveValue(null);
                fileWish = cb;
                filePicker.launch(new String[]{"*/*"});
                return true;
            }
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { if (web.canGoBack()) web.goBack(); else moveTaskToBack(true); }
        });
        PlaybackService.ui = json -> { if (web != null) web.evaluateJavascript("window.__schmo&&__schmo(" + json + ")", null); };
        Update.ui = this::tell;
        if (b == null && !Config.ready(this)) setup(); // b != null: Android baut die Seite nur neu auf
    }

    @Override protected void onStart() {
        super.onStart();
        controller = new MediaController.Builder(this, new SessionToken(this, new ComponentName(this, PlaybackService.class))).buildAsync();
        controller.addListener(() -> { flush(); if (PlaybackService.running != null) PlaybackService.running.push(null); }, getMainExecutor());
        // Neu laden, wenn sich die Adressen geändert haben
        String now = Config.home(this) + "|" + Config.web(this) + "|" + Config.key(this);
        visible = true;
        if (pageNew && System.currentTimeMillis() - hidden > 60_000) loadedWith = null; // neuere Oberfläche beim Zurückkommen zeigen
        if (System.currentTimeMillis() - looked > 3 * 3600_000L) {
            looked = System.currentTimeMillis();
            pool.execute(() -> { if (host.refreshPage()) pageNew = true; if (!Update.check()) looked = 0; });
        }
        if (!now.equals(loadedWith)) { loadedWith = now; pageNew = false; web.loadUrl(WebHost.START); }
        web.onResume();
    }

    @Override protected void onStop() {
        visible = false; hidden = System.currentTimeMillis();
        web.onPause();
        if (controller != null) MediaController.releaseFuture(controller);
        controller = null;
        super.onStop();
    }

    @Override protected void onDestroy() {
        PlaybackService.ui = null;
        Update.ui = null;
        pool.shutdownNow();
        ((ViewGroup) web.getParent()).removeView(web);
        web.destroy();
        web = null;
        super.onDestroy();
    }

    private void setup() { startActivity(new Intent(this, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)); }

    private void service(Consumer<PlaybackService> job) {
        main.post(() -> { if (PlaybackService.running != null) job.accept(PlaybackService.running); else pending.add(job); });
    }
    private void flush() {
        if (PlaybackService.running == null) return;
        List<Consumer<PlaybackService>> l = new ArrayList<>(pending);
        pending.clear();
        for (Consumer<PlaybackService> j : l) j.accept(PlaybackService.running);
    }
    /** Antwort vom Dienst holen (die Brücke läuft auf einem eigenen Faden und darf kurz warten). */
    private String ask(java.util.function.Function<PlaybackService, String> f) {
        AtomicReference<String> out = new AtomicReference<>("null");
        CountDownLatch done = new CountDownLatch(1);
        service(p -> { out.set(f.apply(p)); done.countDown(); });
        try { done.await(4, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        return out.get();
    }
    private void tell(JSONObject o) { main.post(() -> { if (web != null) web.evaluateJavascript("window.__schmo&&__schmo(" + o + ")", null); }); }

    /** Was die Oberfläche in der App aufrufen darf (window.SchmotifyApp). */
    private final class Bridge {
        @JavascriptInterface public void play(String json, int index, double seq) { service(p -> p.play(json, index, (long) seq)); }
        @JavascriptInterface public void load(String json, double seq) { service(p -> p.load(json, (long) seq)); }
        @JavascriptInterface public void insert(double qid, int at, String json) { service(p -> p.insert((long) qid, at, json)); }
        @JavascriptInterface public void clear(double seq) { service(p -> p.clear((long) seq)); }
        @JavascriptInterface public void jump(int index, double seq) { service(p -> p.jump(index, (long) seq)); }
        @JavascriptInterface public void resume() { service(PlaybackService::resume); }
        @JavascriptInterface public void pause() { service(PlaybackService::pause); }
        @JavascriptInterface public void seek(double ms) { service(p -> p.seek((long) ms)); }
        @JavascriptInterface public void tail(double qid, int after, String json) { service(p -> p.tail((long) qid, after, json)); }
        @JavascriptInterface public String queue() { return ask(PlaybackService::queueJson); }
        @JavascriptInterface public String state() { return ask(p -> p.state(null)); }

        @JavascriptInterface public void cover(String key, String base64) {
            byte[] d;
            try { d = Base64.decode(base64, Base64.DEFAULT); } catch (IllegalArgumentException e) { return; }
            if (Covers.put(MainActivity.this, key, d)) main.post(() -> { if (PlaybackService.running != null) PlaybackService.running.coverArrived(key); });
        }

        @JavascriptInterface public void loadPack(String pathAndQuery) {
            if (packBusy || !pathAndQuery.startsWith("/musik/")) return;
            packBusy = true;
            pool.execute(() -> {
                try {
                    long n = host.downloadPack(pathAndQuery, (got, total) -> packState("got", got, "total", total));
                    packState("size", n, "total", n);
                } catch (Exception e) {
                    Log.w("Schmotify", "Bibliothek laden", e);
                    try { tell(new JSONObject().put("pack", new JSONObject().put("err", String.valueOf(e.getMessage())))); } catch (JSONException ignored) { }
                } finally { packBusy = false; }
            });
        }
        private void packState(String k, long v, String k2, long v2) {
            try { tell(new JSONObject().put("pack", new JSONObject().put(k, v).put(k2, v2))); } catch (JSONException ignored) { }
        }
        @JavascriptInterface public void dropPack() { host.packFile().delete(); }

        @JavascriptInterface public String addresses() {
            try { return new JSONObject().put("home", Config.home(MainActivity.this)).put("web", Config.web(MainActivity.this)).toString(); } catch (JSONException e) { return "{}"; }
        }
        /* Abspielgeräte */
        @JavascriptInterface public void findDevices(String extra) {
            pool.execute(() -> {
                Map<String, String> known = devices();
                List<String> hosts = new ArrayList<>(known.values());
                if (!extra.trim().isEmpty()) hosts.add(extra.trim().replaceAll("[^A-Za-z0-9.:_-]", ""));
                Upnp.discover(MainActivity.this, hosts, 4000, d -> {
                    synchronized (Bridge.this) { Map<String, String> k = devices(); k.put(d.name, d.location); Config.prefs(MainActivity.this).edit().putString("devs", new JSONObject(k).toString()).apply(); }
                    try { tell(new JSONObject().put("dev", new JSONObject().put("name", d.name).put("model", d.model).put("id", d.id).put("loc", d.location).put("wiim", d.wiim()))); } catch (JSONException ignored) { }
                });
                try { tell(new JSONObject().put("devEnd", true)); } catch (JSONException ignored) { }
            });
        }
        private Map<String, String> devices() {
            Map<String, String> m = new HashMap<>();
            try { JSONObject o = new JSONObject(Config.prefs(MainActivity.this).getString("devs", "{}")); for (Iterator<String> i = o.keys(); i.hasNext(); ) { String k = i.next(); m.put(k, o.getString(k)); } } catch (JSONException ignored) { }
            return m;
        }
        /** Leere Adresse heißt: am Handy abspielen. */
        @JavascriptInterface public void output(String location) {
            if (location.isEmpty()) { service(p -> p.output(null, true)); return; }
            pool.execute(() -> {
                try {
                    Upnp.Device d = Upnp.describe(location);
                    if (d.transport == null) throw new java.io.IOException("kein Player");
                    service(p -> p.output(d, true));
                } catch (Exception e) {
                    Log.w("Schmotify", "Abspielgerät", e);
                    service(p -> p.push("Das Gerät antwortet nicht"));
                }
            });
        }
        @JavascriptInterface public void volume(int steps) { service(p -> p.volume(steps)); }

        /* Updates */
        @JavascriptInterface public void ready() { host.pageReady(); }
        @JavascriptInterface public String update() { return String.valueOf(Update.offer()); }
        @JavascriptInterface public void checkUpdate() { pool.execute(() -> { if (host.refreshPage()) pageNew = true; if (!Update.check()) main.post(() -> { if (PlaybackService.running != null) PlaybackService.running.push("GitHub ist gerade nicht erreichbar"); }); }); }
        @JavascriptInterface public void installUpdate() {
            if (!getPackageManager().canRequestPackageInstalls()) {
                main.post(() -> startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))));
                return;
            }
            pool.execute(() -> Update.install(getApplicationContext()));
        }

        @JavascriptInterface public String version() { return BuildConfig.VERSION_NAME; }
        @JavascriptInterface public void openSetup() { main.post(MainActivity.this::setup); }
        @JavascriptInterface public boolean addWidget() {
            AppWidgetManager m = AppWidgetManager.getInstance(MainActivity.this);
            if (!m.isRequestPinAppWidgetSupported()) return false;
            main.post(() -> m.requestPinAppWidget(new ComponentName(MainActivity.this, PlayerWidget.class), null, null));
            return true;
        }
    }
}

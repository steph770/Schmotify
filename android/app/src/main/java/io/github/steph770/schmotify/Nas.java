package io.github.steph770.schmotify;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Entscheidet, über welche Adresse die NAS gerade erreichbar ist: zuhause (Heimnetz) oder unterwegs.
 * Die Wahl gilt, bis sich das Netz ändert, eine Anfrage scheitert oder sie zu alt wird.
 */
final class Nas {
    enum Where { NONE, HOME, WEB }

    private static final long MAX_AGE = 600_000;
    private static Nas instance;

    static synchronized Nas get(Context c) {
        if (instance == null) instance = new Nas(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final ConnectivityManager cm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Object lock = new Object();
    private volatile Where where = Where.NONE;
    private volatile long checked;
    private volatile int netNo;
    private volatile Where shown = Where.NONE;
    private volatile String lastNet = "";

    private Nas(Context c) {
        ctx = c;
        cm = c.getSystemService(ConnectivityManager.class);
        cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
                String id = n + "|" + caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) + caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                        + caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) + caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
                if (!id.equals(lastNet)) { lastNet = id; reset(); }
            }
            @Override public void onLost(Network n) { lastNet = ""; netNo++; where = Where.NONE; }
        });
    }

    /** Wird am Hauptfaden aufgerufen, wenn das Netz oder die gewählte Adresse wechselt. */
    void addListener(Runnable r) { listeners.add(r); }
    void removeListener(Runnable r) { listeners.remove(r); }

    Where shown() { return shown; }

    /** Netz gewechselt oder Adressen geändert: Wahl verwerfen und gleich neu prüfen. */
    void reset() {
        netNo++;
        where = Where.NONE;
        main.removeCallbacks(probe);
        main.postDelayed(probe, 300);
    }

    private final Runnable probe = () -> pool.execute(() -> {
        try { resolve(); } catch (IOException ignored) { }
        tell();
    });

    private void tell() { main.post(() -> { for (Runnable r : listeners) r.run(); }); }

    String base(Where w) { return w == Where.HOME ? Config.home(ctx) : w == Where.WEB ? Config.web(ctx) : ""; }

    /** Nicht am Hauptfaden aufrufen. */
    Where resolve() throws IOException {
        Where w;
        synchronized (lock) {
            w = where;
            if (w != Where.NONE && SystemClock.elapsedRealtime() - checked < MAX_AGE) return w;
            int no = netNo;
            boolean home = !Config.home(ctx).isEmpty(), web = !Config.web(ctx).isEmpty();
            if (home && maybeHome() && reachable(Config.home(ctx), 1500)) w = Where.HOME;
            else if (web) w = Where.WEB;
            else throw new IOException("NAS nicht erreichbar");
            // Hat sich das Netz während der Prüfung geändert, gilt das Ergebnis nur für diese eine Anfrage
            if (no == netNo) { checked = SystemClock.elapsedRealtime(); where = w; }
        }
        if (w != shown) { shown = w; tell(); }
        return w;
    }

    /** Eine Anfrage über diese Adresse ist gescheitert: beim nächsten Mal neu prüfen. */
    void failed(Where w) { if (where == w) where = Where.NONE; }

    /** Rein über Mobilfunk ist man nie im Heimnetz, dann entfällt das Warten auf die Prüfung. */
    private boolean maybeHome() {
        Network n = cm.getActiveNetwork();
        NetworkCapabilities c = n == null ? null : cm.getNetworkCapabilities(n);
        if (c == null) return true;
        return c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                || c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || !c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
    }

    /**
     * Steht dort wirklich die Schmotify-NAS? Gefragt wird ohne Schlüssel, die NAS antwortet darauf mit 403.
     * So geht der Schlüssel nicht an ein fremdes Gerät, das in einem anderen WLAN zufällig dieselbe Adresse hat.
     */
    static boolean reachable(String base, int timeout) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + "/musik/").openConnection();
            c.setConnectTimeout(timeout); c.setReadTimeout(timeout + 1000);
            c.setUseCaches(false); c.setInstanceFollowRedirects(false);
            return c.getResponseCode() == 403;
        } catch (Exception e) { return false; }
        finally { if (c != null) c.disconnect(); }
    }

    /** Anfrage an die gerade passende Adresse, bei Verbindungsfehler ein zweiter Versuch mit neuer Prüfung. */
    HttpURLConnection open(String pathAndQuery, String method, Map<String, String> headers) throws IOException {
        IOException last = null;
        for (int i = 0; i < 2; i++) {
            Where w = resolve();
            HttpURLConnection c = null;
            try {
                c = connect(base(w) + pathAndQuery, method, headers);
                int code = c.getResponseCode();
                if (code >= 502 && code <= 504) throw new IOException("Fehler " + code);
                return c;
            } catch (IOException e) {
                if (c != null) c.disconnect();
                failed(w); last = e;
            }
        }
        throw last;
    }

    static HttpURLConnection connect(String url, String method, Map<String, String> headers) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(8000); c.setReadTimeout(20000);
        c.setUseCaches(false); c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Accept-Encoding", "identity");
        if (headers != null) for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
        return c;
    }
}

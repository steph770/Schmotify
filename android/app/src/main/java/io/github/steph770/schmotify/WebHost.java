package io.github.steph770.schmotify;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Beantwortet alle Anfragen der Oberfläche direkt aus der App: die Web-App selbst (aus der APK oder einer neueren
 * Fassung von GitHub) und alles unter /musik/ von der NAS, über die gerade passende Adresse.
 */
final class WebHost {
    /** Von Google für diesen Zweck reservierter Name, er führt nie ins Internet. */
    static final String HOST = "appassets.androidplatform.net";
    static final String START = "https://" + HOST + "/Schmotify/index.html";
    static final String PACK = "/__app/pack";
    /** An dieser Stelle der Web-App werden die Teile aus teile.json eingesetzt. */
    private static final String MARK = "(async function init() {";
    private static final String TAG = "Schmotify";

    private final Context ctx;
    private final Nas nas;

    WebHost(Context c) { ctx = c.getApplicationContext(); nas = Nas.get(ctx); }

    File packFile() { return new File(ctx.getCacheDir(), "bibliothek.pwb"); }

    WebResourceResponse handle(WebResourceRequest r) {
        Uri u = r.getUrl();
        if (!HOST.equals(u.getHost())) return null;
        String path = u.getEncodedPath() == null ? "/" : u.getEncodedPath();
        try {
            if (path.startsWith("/musik/")) return music(r, u);
            if (path.equals(PACK)) return pack(u);
            String name = u.getLastPathSegment();
            if (path.equals("/Schmotify/") || "index.html".equals(name)) return ok("text/html", page().getBytes(StandardCharsets.UTF_8));
            if (name != null && name.matches("[A-Za-z0-9-]+\\.(png|webmanifest)"))
                return new WebResourceResponse(name.endsWith("png") ? "image/png" : "application/manifest+json", null, ctx.getAssets().open("web/" + name));
        } catch (IOException e) {
            Log.w(TAG, path + ": " + e);
            return status(504, "NAS nicht erreichbar");
        }
        return status(404, "Not Found");
    }

    private WebResourceResponse music(WebResourceRequest r, Uri u) throws IOException {
        Map<String, String> h = new HashMap<>();
        boolean head = "HEAD".equals(r.getMethod());
        HttpURLConnection c = nas.open(u.getEncodedPath() + (u.getEncodedQuery() == null ? "" : "?" + u.getEncodedQuery()), head ? "HEAD" : "GET", h);
        int code = c.getResponseCode();
        if (code >= 300 && code < 400) { c.disconnect(); return status(502, "Umleitung"); }
        Map<String, String> out = new HashMap<>();
        for (String k : new String[]{"Content-Length", "Last-Modified", "Content-Range", "Accept-Ranges"}) if (c.getHeaderField(k) != null) out.put(k, c.getHeaderField(k));
        out.put("X-Size", String.valueOf(c.getContentLengthLong())); // Content-Length überschreibt WebView bei HEAD
        out.put("Cache-Control", "no-store");
        InputStream in = head ? new ByteArrayInputStream(new byte[0]) : code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) in = new ByteArrayInputStream(new byte[0]);
        return new WebResourceResponse("application/octet-stream", null, code, reason(code), out, in);
    }

    /**
     * Ausschnitt der heruntergeladenen Bibliotheksdatei: ?von=...&bis=... (bis ausschließlich).
     * Bewusst ohne Range-Kopfzeile, denn die wertet WebView selbst noch einmal aus und überspringt dann zu viel.
     */
    private WebResourceResponse pack(Uri u) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(packFile(), "r")) {
            long a = Long.parseLong(u.getQueryParameter("von")), end = Math.min(Long.parseLong(u.getQueryParameter("bis")), f.length());
            if (a < 0 || a >= end || end - a > (16 << 20)) return status(400, "Bad Request");
            byte[] b = new byte[(int) (end - a)];
            f.seek(a); f.readFully(b);
            return ok("application/octet-stream", b);
        } catch (NumberFormatException e) { return status(400, "Bad Request"); }
    }

    interface Progress { void at(long got, long total); }

    /** Lädt die Bibliotheksdatei und setzt nach einem Abbruch dort fort, wo es aufgehört hat. */
    long downloadPack(String pathAndQuery, Progress p) throws IOException {
        File f = packFile();
        f.delete();
        long got = 0, total = -1;
        String stamp = null;
        for (int fails = 0; ; ) {
            HttpURLConnection c = null;
            try {
                Map<String, String> h = new HashMap<>();
                if (got > 0) h.put("Range", "bytes=" + got + "-");
                c = nas.open(pathAndQuery, "GET", h);
                int code = c.getResponseCode();
                String mod = c.getHeaderField("Last-Modified");
                if (code != 200 && code != 206) throw new FatalException("Download fehlgeschlagen (" + code + ")");
                if (stamp != null && !stamp.equals(mod)) throw new FatalException("Die Bibliotheksdatei wurde gerade geändert, bitte noch einmal laden");
                stamp = mod;
                if (code == 200) { got = 0; total = c.getContentLengthLong(); }
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(f, code == 206)) {
                    byte[] b = new byte[1 << 16];
                    long told = 0;
                    for (int n; (n = in.read(b)) > 0; ) {
                        out.write(b, 0, n); got += n;
                        if (got - told > (1 << 19)) { told = got; p.at(got, total); }
                    }
                }
                if (total > 0 && got < total) throw new IOException("abgebrochen");
                p.at(got, got);
                return got;
            } catch (FatalException e) { throw e; }
            catch (IOException e) {
                if (++fails > 8) throw new IOException("NAS nicht erreichbar");
                try { Thread.sleep(700L * fails); } catch (InterruptedException x) { throw new IOException("abgebrochen"); }
            } finally { if (c != null) c.disconnect(); }
        }
    }
    static final class FatalException extends IOException { FatalException(String m) { super(m); } }

    /* ---------- Die Web-App ---------- */

    /** Ordner mit der nachgeladenen Oberfläche. */
    private File saved() { return new File(ctx.getFilesDir(), "oberflaeche"); }

    private String asset(String name) throws IOException { try (InputStream in = ctx.getAssets().open(name)) { return read(in); } }
    private static String file(File f) throws IOException { try (InputStream in = new FileInputStream(f)) { return read(in); } }

    private boolean useSaved() {
        SharedPreferences p = Config.prefs(ctx);
        // Nach einem App-Update gilt wieder die mitgelieferte Fassung, bis eine neuere geladen ist
        if (p.getInt("ui_app", 0) != BuildConfig.VERSION_CODE || !new File(saved(), "teile.json").exists()) return false;
        // Ist die nachgeladene Fassung zweimal hintereinander nicht bis zum Ende gestartet, taugt sie nichts
        if (p.getInt("ui_tries", 0) >= 2) {
            Log.w(TAG, "Nachgeladene Oberfläche startet nicht, nehme die mitgelieferte");
            p.edit().putInt("ui_app", 0).putInt("ui_tries", 0).putString("ui_bad", stamp()).apply();
            return false;
        }
        return true;
    }

    private String stamp() { try { return new JSONObject(file(new File(saved(), "teile.json"))).getString("stand"); } catch (Exception e) { return ""; } }

    /** Die Oberfläche ist vollständig gestartet. */
    void pageReady() { Config.prefs(ctx).edit().putInt("ui_tries", 0).apply(); }

    private String page() throws IOException {
        boolean own = useSaved();
        if (own) Config.prefs(ctx).edit().putInt("ui_tries", Config.prefs(ctx).getInt("ui_tries", 0) + 1).commit();
        String html = own ? file(new File(saved(), "index.html")) : asset("web/index.html");
        StringBuilder parts = new StringBuilder();
        try {
            JSONArray names = new JSONObject(own ? file(new File(saved(), "teile.json")) : asset("teile.json")).getJSONArray("teile");
            for (int i = 0; i < names.length(); i++) parts.append(own ? file(new File(saved(), names.getString(i))) : asset(names.getString(i))).append('\n');
        } catch (JSONException e) { throw new IOException(e); }
        String head = "<script>try { delete Navigator.prototype.serviceWorker; localStorage.setItem('pw.src', '\"nas\"'); localStorage.setItem('pw.nasKey', JSON.stringify("
                + JSONObject.quote(Config.key(ctx)) + ")); } catch (e) {}</script>";
        return html.replace("<head>", "<head>" + head).replace(MARK, parts + "APP.ready();\n" + MARK);
    }

    /**
     * Im Hintergrund nach einer neueren Oberfläche sehen. Alle Teile gehören zusammen und werden an ihrer Prüfsumme erkannt,
     * deshalb gilt die neue Fassung nur, wenn alle vollständig da sind. Liefert true, wenn eine bereitliegt.
     */
    boolean refreshPage() {
        SharedPreferences p = Config.prefs(ctx);
        try {
            JSONObject t = new JSONObject(new String(get(BuildConfig.KANAL + "web/teile.json", 50_000), StandardCharsets.UTF_8));
            String stand = t.getString("stand");
            boolean own = p.getInt("ui_app", 0) == BuildConfig.VERSION_CODE;
            if (t.getInt("api") > BuildConfig.API) return false; // braucht erst eine neuere App
            if (stand.equals(own ? stamp() : new JSONObject(asset("teile.json")).optString("stand")) || stand.equals(p.getString("ui_bad", ""))) return false;
            File neu = new File(ctx.getFilesDir(), "oberflaeche-neu");
            clear(neu); neu.mkdirs();
            JSONObject sums = t.getJSONObject("pruefsummen");
            for (Iterator<String> i = sums.keys(); i.hasNext(); ) {
                String n = i.next();
                if (!n.matches("[a-z-]+\\.(html|js)")) return false;
                byte[] b = get(BuildConfig.KANAL + "web/" + n + "?s=" + sums.getString(n).substring(0, 12), 4 << 20);
                if (!sha(b).equals(sums.getString(n))) return false; // Teile passen nicht zusammen, beim nächsten Mal wieder
                write(new File(neu, n), b);
            }
            if (!file(new File(neu, "index.html")).contains(MARK)) return false;
            write(new File(neu, "teile.json"), t.toString().getBytes(StandardCharsets.UTF_8));
            clear(saved());
            if (!neu.renameTo(saved())) return false;
            p.edit().putInt("ui_app", BuildConfig.VERSION_CODE).putInt("ui_tries", 0).apply();
            return true;
        } catch (IOException | JSONException e) { Log.i(TAG, "Oberfläche nachsehen: " + e); return false; }
    }

    private static void clear(File d) { File[] l = d.listFiles(); if (l != null) for (File f : l) f.delete(); d.delete(); }
    private static void write(File f, byte[] b) throws IOException { try (FileOutputStream o = new FileOutputStream(f)) { o.write(b); } }
    private static String sha(byte[] b) {
        try {
            StringBuilder s = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x));
            return s.toString();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** Kleine Datei aus dem Netz, höchstens max Bytes. */
    static byte[] get(String url, int max) throws IOException {
        HttpURLConnection c = Nas.connect(url, "GET", null);
        try {
            if (c.getResponseCode() != 200) throw new IOException("Antwort " + c.getResponseCode());
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[1 << 15];
            try (InputStream in = c.getInputStream()) { for (int n; (n = in.read(b)) > 0; ) { o.write(b, 0, n); if (o.size() > max) throw new IOException("zu groß"); } }
            return o.toByteArray();
        } finally { c.disconnect(); }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[1 << 15];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }

    private static WebResourceResponse ok(String mime, byte[] b) {
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "no-store");
        return new WebResourceResponse(mime, mime.startsWith("text/") ? "utf-8" : null, 200, "OK", h, new ByteArrayInputStream(b));
    }
    private static WebResourceResponse status(int code, String text) {
        return new WebResourceResponse("text/plain", "utf-8", code, reason(code), new HashMap<>(), new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }
    private static String reason(int code) { return code == 200 ? "OK" : code == 206 ? "Partial Content" : code == 403 ? "Forbidden" : code == 404 ? "Not Found" : String.format(Locale.ROOT, "Status %d", code); }
}

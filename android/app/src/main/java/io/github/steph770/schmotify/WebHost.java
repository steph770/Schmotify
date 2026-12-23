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
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
    /** An dieser Stelle der Web-App werden bruecke.js und playlist.js eingesetzt. */
    private static final String MARK = "(async function init() {";
    private static final String TAG = "Schmotify";
    private static final Pattern RANGE = Pattern.compile("bytes=(\\d+)-(\\d*)");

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
            if (path.equals(PACK)) return pack(r);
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
        for (Map.Entry<String, String> e : r.getRequestHeaders().entrySet()) if (e.getKey().equalsIgnoreCase("range")) h.put("Range", e.getValue());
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

    /** Ausschnitt der heruntergeladenen Bibliotheksdatei. */
    private WebResourceResponse pack(WebResourceRequest r) throws IOException {
        String range = null;
        for (Map.Entry<String, String> e : r.getRequestHeaders().entrySet()) if (e.getKey().equalsIgnoreCase("range")) range = e.getValue();
        Matcher m = RANGE.matcher(range == null ? "" : range);
        if (!m.matches()) return status(400, "Bad Request");
        try (RandomAccessFile f = new RandomAccessFile(packFile(), "r")) {
            long a = Long.parseLong(m.group(1)), end = m.group(2).isEmpty() ? f.length() - 1 : Math.min(Long.parseLong(m.group(2)), f.length() - 1);
            if (a > end || end - a > (16 << 20)) return status(416, "Range Not Satisfiable");
            byte[] b = new byte[(int) (end - a + 1)];
            f.seek(a); f.readFully(b);
            Map<String, String> h = new HashMap<>();
            h.put("Content-Length", String.valueOf(b.length));
            h.put("Content-Range", "bytes " + a + "-" + end + "/" + f.length());
            h.put("Cache-Control", "no-store");
            return new WebResourceResponse("application/octet-stream", null, 206, "Partial Content", h, new ByteArrayInputStream(b));
        }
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

    private File savedPage() { return new File(ctx.getFilesDir(), "index.html"); }

    private String page() throws IOException {
        SharedPreferences p = Config.prefs(ctx);
        String html = null;
        // Nach einem App-Update gilt wieder die mitgelieferte Fassung, bis eine neuere geladen ist
        if (p.getInt("page_app", 0) == BuildConfig.VERSION_CODE && savedPage().exists()) try (InputStream in = new FileInputStream(savedPage())) { html = read(in); }
        if (html == null || !html.contains(MARK)) try (InputStream in = ctx.getAssets().open("web/index.html")) { html = read(in); }
        String bridge;
        try (InputStream in = ctx.getAssets().open("bruecke.js")) { bridge = read(in); }
        try (InputStream in = ctx.getAssets().open("playlist.js")) { bridge += "\n" + read(in); }
        String head = "<script>try { delete Navigator.prototype.serviceWorker; localStorage.setItem('pw.src', '\"nas\"'); localStorage.setItem('pw.nasKey', JSON.stringify("
                + JSONObject.quote(Config.key(ctx)) + ")); } catch (e) {}</script>";
        return html.replace("<head>", "<head>" + head).replace(MARK, bridge + "\n" + MARK);
    }

    /** Im Hintergrund nach einer neueren Oberfläche sehen, sie gilt ab dem nächsten Start. */
    void refreshPage() {
        try {
            HttpURLConnection c = Nas.connect(BuildConfig.WEB_APP + "index.html", "GET", null);
            try {
                if (c.getResponseCode() != 200) return;
                String s = read(c.getInputStream());
                if (!s.contains(MARK) || !s.trim().endsWith("</html>")) return;
                File t = new File(savedPage().getPath() + ".tmp");
                try (FileOutputStream o = new FileOutputStream(t)) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
                if (t.renameTo(savedPage())) Config.prefs(ctx).edit().putInt("page_app", BuildConfig.VERSION_CODE).apply();
            } finally { c.disconnect(); }
        } catch (IOException ignored) { }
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
        return new WebResourceResponse(mime, "utf-8", 200, "OK", h, new ByteArrayInputStream(b));
    }
    private static WebResourceResponse status(int code, String text) {
        return new WebResourceResponse("text/plain", "utf-8", code, reason(code), new HashMap<>(), new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }
    private static String reason(int code) { return code == 200 ? "OK" : code == 206 ? "Partial Content" : code == 403 ? "Forbidden" : code == 404 ? "Not Found" : String.format(Locale.ROOT, "Status %d", code); }
}

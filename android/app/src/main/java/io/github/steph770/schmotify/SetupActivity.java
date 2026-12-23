package io.github.steph770.schmotify;

import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Adressen und Schlüssel eintragen und gleich prüfen. */
public class SetupActivity extends ComponentActivity {
    private static final int GOOD = 0xFF7BC67E, BAD = 0xFFE57373, MUTED = 0xFF9B9EA6;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private EditText home, web, key;
    private Button save;
    private TextView msg;
    private String triedAnyway = "";

    @Override protected void onCreate(@Nullable Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.setup);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.seite), (v, in) -> {
            Insets i = in.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        home = findViewById(R.id.home); web = findViewById(R.id.web); key = findViewById(R.id.key);
        save = findViewById(R.id.save); msg = findViewById(R.id.msg);
        if (b == null) { home.setText(Config.home(this)); web.setText(Config.web(this)); key.setText(Config.key(this)); }
        save.setOnClickListener(v -> check());
    }

    @Override protected void onDestroy() { pool.shutdownNow(); super.onDestroy(); }

    private void line(int id, String text, int color) {
        TextView t = findViewById(id);
        t.setText(text); t.setTextColor(color); t.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void check() {
        String h = "", w = "";
        boolean ok = true;
        line(R.id.home_ok, "", MUTED); line(R.id.web_ok, "", MUTED); line(R.id.key_ok, "", MUTED); msg.setText("");
        try { h = Config.address(home.getText().toString(), false); } catch (IllegalArgumentException e) { line(R.id.home_ok, e.getMessage(), BAD); ok = false; }
        try { w = Config.address(web.getText().toString(), true); } catch (IllegalArgumentException e) { line(R.id.web_ok, e.getMessage(), BAD); ok = false; }
        String k = key.getText().toString().trim();
        if (!k.matches("[A-Za-z0-9-]{16,}")) { line(R.id.key_ok, "Mindestens 16 Zeichen, nur Buchstaben a-z, Ziffern und Bindestrich", BAD); ok = false; }
        if (h.isEmpty() && w.isEmpty() && ok) { msg.setText("Bitte mindestens eine Adresse eintragen."); ok = false; }
        if (!ok) return;
        String all = h + "|" + w + "|" + k;
        if (all.equals(triedAnyway)) { store(h, w, k); return; }
        save.setEnabled(false); save.setText("Prüfe …");
        final String fh = h, fw = w;
        pool.execute(() -> {
            int a = fh.isEmpty() ? -2 : probe(fh, k), c = fw.isEmpty() ? -2 : probe(fw, k);
            runOnUiThread(() -> result(fh, fw, k, a, c, all));
        });
    }

    /** Antwort der NAS auf die Bibliotheksdatei: 200 passt, 403 falscher Schlüssel, 404 Datei fehlt, -1 nicht erreichbar. */
    private static int probe(String base, String key) {
        if (!Nas.reachable(base, 4000)) return -1;
        try {
            HttpURLConnection c = Nas.connect(base + Config.LIB + "?k=" + URLEncoder.encode(key, "UTF-8"), "HEAD", null);
            try { return c.getResponseCode(); } finally { c.disconnect(); }
        } catch (Exception e) { return -1; }
    }

    private void result(String h, String w, String k, int a, int c, String all) {
        if (isDestroyed()) return;
        save.setEnabled(true); save.setText("Prüfen und speichern");
        if (a != -2) line(R.id.home_ok, a == -1 ? (c > 0 ? "Von hier nicht erreichbar. Unterwegs ist das normal." : "Nicht erreichbar") : "Erreichbar ✓", a == -1 ? (c > 0 ? MUTED : BAD) : GOOD);
        if (c != -2) line(R.id.web_ok, c == -1 ? (a > 0 ? "Von hier nicht erreichbar. Im Heimnetz ist das bei manchen Routern normal." : "Nicht erreichbar") : "Erreichbar ✓", c == -1 ? (a > 0 ? MUTED : BAD) : GOOD);
        int best = a > 0 ? a : c;
        if (best == 200 || a == 200 || c == 200) { store(h, w, k); return; }
        if (best == 403) { line(R.id.key_ok, "Der Schlüssel passt nicht", BAD); return; }
        triedAnyway = all;
        msg.setText(best == 404 ? "Die NAS antwortet, aber schmotify-bibliothek.pwb liegt nicht im Musikordner. Noch einmal tippen speichert trotzdem."
                : "Keine der beiden Adressen antwortet gerade. Noch einmal tippen speichert trotzdem.");
    }

    private void store(String h, String w, String k) {
        Config.save(this, h, w, k);
        Nas.get(this).reset();
        finish();
    }
}

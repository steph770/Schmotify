package io.github.steph770.schmotify;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;
import androidx.annotation.Nullable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/** Neue Fassungen der App: nachsehen, herunterladen, installieren. Quelle ist der Zweig "android-apk" des Repos. */
final class Update {
    private static final String TAG = "Schmotify";
    /** Meldungen für die Oberfläche, solange sie offen ist. */
    @Nullable static volatile Consumer<JSONObject> ui;
    private static volatile JSONObject offer;
    private static volatile boolean busy;

    private Update() {}

    /** Angebot für die Oberfläche oder null, wenn die App aktuell ist. */
    @Nullable static JSONObject offer() { return offer; }

    private static void tell(String state, Object value) {
        Consumer<JSONObject> u = ui;
        if (u != null) try { u.accept(new JSONObject().put("upd", new JSONObject().put("state", state).put("value", value))); } catch (JSONException ignored) { }
    }

    /** Nicht am Hauptfaden. Liefert false, wenn sich nicht nachsehen ließ. */
    static boolean check() {
        try {
            JSONObject o = new JSONObject(new String(WebHost.get(BuildConfig.KANAL + "version.json", 20_000), "UTF-8"));
            offer = o.getInt("code") > BuildConfig.VERSION_CODE ? o : null;
            tell(offer == null ? "aktuell" : "neu", offer == null ? BuildConfig.VERSION_NAME : offer.getString("name"));
            return true;
        } catch (IOException | JSONException e) { Log.i(TAG, "Nach Updates sehen: " + e); return false; }
    }

    /** Nicht am Hauptfaden. */
    static void install(Context c) {
        JSONObject o = offer;
        if (o == null || busy) return;
        busy = true;
        File f = new File(c.getCacheDir(), "update.apk");
        try {
            MessageDigest sum = MessageDigest.getInstance("SHA-256");
            long total = o.getLong("size"), got = 0;
            HttpURLConnection h = Nas.connect(BuildConfig.KANAL + "Schmotify.apk?v=" + o.getInt("code"), "GET", null);
            try (InputStream in = h.getInputStream(); FileOutputStream out = new FileOutputStream(f)) {
                byte[] b = new byte[1 << 16];
                int shown = -1;
                for (int n; (n = in.read(b)) > 0; ) {
                    out.write(b, 0, n); sum.update(b, 0, n); got += n;
                    int p = (int) (got * 100 / Math.max(1, total));
                    if (p / 5 != shown) { shown = p / 5; tell("laedt", Math.min(100, p)); }
                }
            } finally { h.disconnect(); }
            StringBuilder hex = new StringBuilder();
            for (byte x : sum.digest()) hex.append(String.format("%02x", x));
            if (got != total || !hex.toString().equals(o.getString("sha256"))) throw new IOException("Der Download ist unvollständig");
            tell("installiert", o.getString("name"));
            hand(c, f, total);
        } catch (Exception e) {
            Log.w(TAG, "Update", e);
            tell("fehler", e instanceof IOException ? "Update konnte nicht geladen werden" : "Update fehlgeschlagen");
        } finally { busy = false; f.delete(); }
    }

    /** Übergibt die APK an Android. Ab dem zweiten Mal darf das ohne Rückfrage gehen, sonst fragt Android nach. */
    private static void hand(Context c, File f, long size) throws IOException {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(c.getPackageName());
        sp.setSize(size);
        sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(sp);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("schmotify", 0, size)) {
                byte[] b = new byte[1 << 16];
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
                s.fsync(out);
            }
            s.commit(PendingIntent.getBroadcast(c, id, new Intent(c, Result.class), PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT).getIntentSender());
        }
    }

    /** Antwort des Android-Installers. */
    public static final class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (ask != null) c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else if (st != PackageInstaller.STATUS_SUCCESS) {
                Log.w(TAG, "Installation: " + st + " " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
                tell("fehler", st == PackageInstaller.STATUS_FAILURE_ABORTED ? "Update abgebrochen" : "Android hat das Update abgelehnt");
            }
        }
    }
}

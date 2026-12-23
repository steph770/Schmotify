package io.github.steph770.schmotify;

import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Liest "schmotify://nas/musik/..." über die Adresse, die gerade passt. Bricht die Verbindung ab, öffnet ExoPlayer
 * an derselben Stelle neu, und dabei wird die Adresse neu gewählt. So wechselt die Quelle auch mitten im Lied.
 */
@OptIn(markerClass = UnstableApi.class)
final class NasDataSource implements DataSource {
    static final String PREFIX = "schmotify://nas";

    private final Nas nas;
    private final DefaultHttpDataSource http = new DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(8000).setReadTimeoutMs(10000).setUserAgent("Schmotify").createDataSource();
    private Nas.Where used = Nas.Where.NONE;
    @Nullable private Uri uri;

    NasDataSource(Nas nas) { this.nas = nas; }

    @Override public void addTransferListener(TransferListener l) { http.addTransferListener(l); }

    @Override public long open(DataSpec spec) throws IOException {
        IOException last = null;
        for (int i = 0; i < 2; i++) {
            Nas.Where w = nas.resolve();
            String q = spec.uri.getEncodedQuery();
            Uri real = Uri.parse(nas.base(w) + spec.uri.getEncodedPath() + (q == null ? "" : "?" + q));
            try {
                long n = http.open(spec.buildUpon().setUri(real).build());
                used = w; uri = spec.uri;
                return n;
            } catch (HttpDataSource.InvalidResponseCodeException e) {
                closeQuietly();
                if (e.responseCode < 500) throw e;
                nas.failed(w); last = e;
            } catch (IOException e) {
                closeQuietly();
                nas.failed(w); last = e;
            }
        }
        throw last;
    }

    @Override public int read(byte[] b, int off, int len) throws IOException {
        try { return http.read(b, off, len); }
        catch (IOException e) { nas.failed(used); throw e; }
    }

    @Nullable @Override public Uri getUri() { return uri; }
    @Override public Map<String, List<String>> getResponseHeaders() { return uri == null ? Collections.emptyMap() : http.getResponseHeaders(); }
    @Override public void close() throws IOException { uri = null; http.close(); }
    private void closeQuietly() { try { http.close(); } catch (IOException ignored) { } }
}

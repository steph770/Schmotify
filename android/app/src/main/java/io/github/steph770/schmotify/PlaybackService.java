package io.github.steph770.schmotify;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.session.DefaultMediaNotificationProvider;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Spielt die Musik, unabhängig davon, ob die Oberfläche offen ist. Steuert Benachrichtigung und Widget. */
@OptIn(markerClass = UnstableApi.class)
public class PlaybackService extends MediaSessionService {
    static final String TOGGLE = "io.github.steph770.schmotify.TOGGLE";
    static final String NEXT = "io.github.steph770.schmotify.NEXT";
    static final String PREV = "io.github.steph770.schmotify.PREV";
    private static final String TAG = "Schmotify", CHANNEL = "wiedergabe";
    private static final int NOTE_ID = 1001;

    /** Läuft im selben Prozess wie die Oberfläche, alle Zugriffe am Hauptfaden. */
    @Nullable static PlaybackService running;
    /** Empfänger der Zustandsmeldungen (die Oberfläche, solange sie offen ist). */
    @Nullable static Consumer<String> ui;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ExoPlayer phone;      // spielt am Handy
    private Player player;        // spielt gerade: phone oder ein WiimPlayer
    private boolean finding;      // zuletzt benutzter WiiM wird noch gesucht
    @Nullable private Runnable afterFinding;
    private MediaSession session;
    private Nas nas;
    private Queue queue = new Queue();
    private long seq;             // letzter verarbeiteter Befehl der Oberfläche
    private boolean waiting;      // Verbindung weg, wird fortgesetzt, sobald sie wieder da ist
    private int retries, skipped;

    @Override public void onCreate() {
        super.onCreate();
        running = this;
        nas = Nas.get(this);
        NotificationChannel ch = new NotificationChannel(CHANNEL, getString(R.string.kanal), NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
        DefaultMediaNotificationProvider np = new DefaultMediaNotificationProvider(this, s -> NOTE_ID, CHANNEL, R.string.kanal);
        np.setSmallIcon(R.drawable.ic_note);
        setMediaNotificationProvider(np);

        DefaultMediaSourceFactory sources = new DefaultMediaSourceFactory(() -> new NasDataSource(nas), new DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true))
                .setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy() {
                    @Override public int getMinimumLoadableRetryCount(int type) { return 40; } // überbrückt rund zwei Minuten ohne Verbindung
                    @Override public long getRetryDelayMsFor(LoadErrorInfo info) {
                        if (info.exception instanceof HttpDataSource.InvalidResponseCodeException && ((HttpDataSource.InvalidResponseCodeException) info.exception).responseCode < 500) return C.TIME_UNSET;
                        long d = super.getRetryDelayMsFor(info);
                        if (info.errorCount == 3) main.post(() -> { if (phone.getPlaybackState() == Player.STATE_BUFFERING) push("NAS nicht erreichbar, ich versuche es weiter"); });
                        return d == C.TIME_UNSET ? d : Math.min(300L * info.errorCount, 3000);
                    }
                });
        phone = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(sources)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setMaxSeekToPreviousPositionMs(4000)
                // Großzügig vorladen, damit kurze Funklöcher und der Wechsel der Adresse nicht zu hören sind
                .setLoadControl(new DefaultLoadControl.Builder().setBufferDurationsMs(60_000, 240_000, 1500, 3000).setTargetBufferBytes(48 << 20).build())
                .build();
        player = phone;
        session = new MediaSession.Builder(this, player)
                .setSessionActivity(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .setCallback(new MediaSession.Callback() {
                    @Override public ListenableFuture<MediaSession.MediaItemsWithStartPosition> onPlaybackResumption(MediaSession s, MediaSession.ControllerInfo c) {
                        List<MediaItem> l = items(queue.items, 0);
                        if (l.isEmpty()) return Futures.immediateFailedFuture(new IllegalStateException("leer"));
                        return Futures.immediateFuture(new MediaSession.MediaItemsWithStartPosition(l, Math.min(prefs().getInt("idx", 0), l.size() - 1), prefs().getLong("pos", 0)));
                    }
                }).build();
        player.addListener(listener);
        nas.addListener(netChanged);

        queue = Queue.load(this);
        List<MediaItem> l = items(queue.items, 0);
        if (!l.isEmpty()) player.setMediaItems(l, Math.min(prefs().getInt("idx", 0), l.size() - 1), prefs().getLong("pos", 0));
        findLastOutput();
    }

    private SharedPreferences prefs() { return Config.prefs(this); }

    @Override public MediaSession onGetSession(MediaSession.ControllerInfo c) { return session; }

    @Override public int onStartCommand(@Nullable Intent i, int flags, int id) {
        String a = i == null ? null : i.getAction();
        if (TOGGLE.equals(a) || NEXT.equals(a) || PREV.equals(a)) {
            boolean pause = TOGGLE.equals(a) && player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_IDLE && player.getPlaybackState() != Player.STATE_ENDED;
            // Android verlangt nach einem Tipp aufs Widget sofort eine Benachrichtigung, Media3 ersetzt sie gleich
            goForeground();
            if (player.getMediaItemCount() == 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY; }
            if (pause) pause(); else { if (NEXT.equals(a)) player.seekToNextMediaItem(); else if (PREV.equals(a)) player.seekToPrevious(); resume(); }
        }
        return super.onStartCommand(i, flags, id);
    }

    private void goForeground() {
        if (player.isPlaying()) return; // Media3 hält den Dienst schon im Vordergrund
        Notification n = new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_note).setContentTitle("Schmotify").setOngoing(true).build();
        try { startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK); }
        catch (RuntimeException e) { Log.w(TAG, "startForeground", e); }
    }

    @Override public void onDestroy() {
        savePosition();
        main.removeCallbacksAndMessages(null);
        nas.removeListener(netChanged);
        player.removeListener(listener);
        PlayerWidget.save(this, player.getCurrentMediaItem(), false, place());
        running = null;
        session.release();
        if (player != phone) player.release();
        phone.release();
        super.onDestroy();
    }

    /* ---------- Befehle der Oberfläche ---------- */

    void play(String json, int index, long seq) {
        if (finding) { afterFinding = () -> play(json, index, seq); return; }
        this.seq = seq;
        try { queue = Queue.parse(json); } catch (JSONException e) { Log.e(TAG, "Warteschlange", e); return; }
        queue.save(this);
        List<MediaItem> l = items(queue.items, 0);
        if (l.isEmpty()) return;
        clearTrouble();
        player.setMediaItems(l, Math.max(0, Math.min(index, l.size() - 1)), 0);
        player.prepare();
        player.play();
    }

    /** Playlist beginnen, ohne loszuspielen. */
    void load(String json, long seq) {
        this.seq = seq;
        try { queue = Queue.parse(json); } catch (JSONException e) { Log.e(TAG, "Warteschlange", e); return; }
        queue.save(this);
        clearTrouble();
        player.pause();
        player.setMediaItems(items(queue.items, 0), 0, 0);
        player.prepare();
    }

    /** Titel an dieser Stelle einfügen, was schon läuft, spielt ungestört weiter. */
    void insert(long qid, int at, String json) {
        if (qid != queue.id || at > player.getMediaItemCount()) return;
        try {
            JSONArray add = new JSONArray(json), all = new JSONArray();
            for (int i = 0; i < at; i++) all.put(queue.items.get(i));
            for (int i = 0; i < add.length(); i++) all.put(add.get(i));
            for (int i = at; i < queue.items.length(); i++) all.put(queue.items.get(i));
            boolean ended = player.getPlaybackState() == Player.STATE_ENDED;
            queue.items = all;
            queue.save(this);
            player.addMediaItems(at, items(add, at));
            if (ended) { player.pause(); player.seekTo(at, 0); } // war alles gespielt, steht der neue Titel bereit
            push(null);
        } catch (JSONException e) { Log.e(TAG, "Warteschlange", e); }
    }

    /** Playlist leeren. Läuft gerade etwas, bleibt nur dieser Titel übrig. */
    void clear(long seq) {
        this.seq = seq;
        int cur = player.getCurrentMediaItemIndex();
        if (showsPlaying() && cur < queue.items.length()) {
            JSONArray one = new JSONArray();
            one.put(queue.items.opt(cur));
            queue.items = one;
            player.removeMediaItems(cur + 1, player.getMediaItemCount());
            player.removeMediaItems(0, cur);
        } else {
            queue.items = new JSONArray();
            clearTrouble();
            player.stop();
            player.clearMediaItems();
        }
        queue.save(this);
        savePosition();
        PlayerWidget.save(this, player.getCurrentMediaItem(), showsPlaying(), place());
        push(null);
    }

    void jump(int index, long seq) {
        if (finding) { afterFinding = () -> jump(index, seq); return; }
        this.seq = seq;
        if (index < 0 || index >= player.getMediaItemCount()) return;
        clearTrouble();
        player.seekTo(index, 0);
        resume();
    }

    void resume() {
        if (finding) { afterFinding = this::resume; return; }
        clearTrouble();
        if (player.getPlaybackState() == Player.STATE_ENDED) player.seekToDefaultPosition(0);
        if (player.getPlaybackState() == Player.STATE_IDLE) player.prepare();
        player.play();
    }

    void pause() { afterFinding = null; clearTrouble(); player.pause(); }
    void seek(long ms) { player.seekTo(ms); push(null); }

    /** Alles nach diesem Titel ersetzen (neue Auswahl im Raster), der laufende Titel spielt ungestört weiter. */
    void tail(long qid, int after, String json) {
        if (qid != queue.id || after < player.getCurrentMediaItemIndex() || after >= player.getMediaItemCount()) return;
        try {
            JSONArray add = new JSONArray(json), all = new JSONArray();
            for (int i = 0; i <= after; i++) all.put(queue.items.get(i));
            for (int i = 0; i < add.length(); i++) all.put(add.get(i));
            queue.items = all;
            queue.save(this);
            player.replaceMediaItems(after + 1, player.getMediaItemCount(), items(add, after + 1));
        } catch (JSONException e) { Log.e(TAG, "Warteschlange", e); }
    }

    /* ---------- Abspielgerät ---------- */

    @Nullable WiimPlayer wiim() { return player instanceof WiimPlayer ? (WiimPlayer) player : null; }

    /** Woher oder wohin die Musik läuft, für das Symbol im Widget. */
    private String place() { return wiim() != null ? "OUT" : nas.shown().name(); }

    /** Abspielgerät wechseln, null ist das Handy. Musik und Stelle wandern mit. */
    void output(@Nullable Upnp.Device d, boolean keepPlaying) {
        WiimPlayer w = wiim();
        if (d == null ? w == null : w != null && w.device.id.equals(d.id)) { push(null); return; }
        boolean play = keepPlaying && showsPlaying();
        int at = player.getCurrentMediaItemIndex();
        long pos = Math.max(0, player.getCurrentPosition());
        Player old = player;
        clearTrouble();
        old.removeListener(listener);
        old.pause();
        player = d == null ? phone : new WiimPlayer(this, d, new WiimPlayer.Events() {
            @Override public void note(String text) { push(text); }
            @Override public void lost(String text) { if (wiim() != null) { output(null, false); push(text + ", die Musik ist wieder am Handy"); } }
        });
        List<MediaItem> l = items(queue.items, 0);
        if (!l.isEmpty()) { player.setMediaItems(l, Math.min(at, l.size() - 1), pos); player.prepare(); }
        if (old == phone) { phone.stop(); phone.clearMediaItems(); } else old.release();
        player.addListener(listener);
        session.setPlayer(player);
        prefs().edit().putString("out", d == null ? "" : d.location).putLong("out_at", System.currentTimeMillis()).apply();
        if (play && !l.isEmpty()) player.play();
        PlayerWidget.save(this, player.getCurrentMediaItem(), showsPlaying(), place());
        push(null);
    }

    void volume(int steps) {
        if (wiim() == null) return;
        for (int i = 0; i < Math.min(Math.abs(steps), 4); i++) if (steps > 0) player.increaseDeviceVolume(0); else player.decreaseDeviceVolume(0);
        push(null);
    }

    /** War vor Kurzem ein WiiM in Benutzung, dort weitermachen. Antwortet er nicht, bleibt es beim Handy. */
    private void findLastOutput() {
        String loc = prefs().getString("out", "");
        if (loc.isEmpty() || Upnp.wifi(this) == null || System.currentTimeMillis() - prefs().getLong("out_at", 0) > 2 * 3600_000L) return;
        finding = true;
        new Thread(() -> {
            Upnp.Device d = null;
            try { d = Upnp.describe(loc); } catch (java.io.IOException e) { Log.i(TAG, "WiiM nicht da: " + e); }
            final Upnp.Device f = d;
            main.post(() -> {
                if (running != this) return;
                finding = false;
                if (f != null && f.transport != null) output(f, false);
                Runnable r = afterFinding; afterFinding = null;
                if (r != null) r.run();
            });
        }).start();
    }

    String queueJson() { return queue.json(); }

    /** Ein Cover ist eingetroffen: betrifft es den laufenden Titel, Widget und Benachrichtigung auffrischen. */
    void coverArrived(String key) {
        MediaItem m = player.getCurrentMediaItem();
        if (m != null && key.equals(ck(m))) PlayerWidget.save(this, m, showsPlaying(), place());
    }

    static String ck(@Nullable MediaItem m) { return m == null || m.mediaMetadata.extras == null ? "" : m.mediaMetadata.extras.getString("ck", ""); }

    private List<MediaItem> items(JSONArray a, int offset) {
        List<MediaItem> l = new ArrayList<>(a.length());
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            String ck = o.optString("ck");
            android.os.Bundle x = new android.os.Bundle();
            x.putString("ck", ck);
            x.putLong("s", o.optLong("s"));
            MediaMetadata.Builder md = new MediaMetadata.Builder().setTitle(o.optString("t")).setArtist(o.optString("a")).setAlbumTitle(o.optString("l"))
                    .setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).setExtras(x);
            if (!ck.isEmpty()) md.setArtworkUri(Covers.uri(this, ck));
            // Der Link mit dem Schlüssel steht nur im Player selbst, andere Apps sehen bloß die laufende Nummer
            l.add(new MediaItem.Builder().setMediaId(queue.id + ":" + (offset + i)).setUri(Uri.parse(NasDataSource.PREFIX + o.optString("p"))).setMediaMetadata(md.build()).build());
        }
        return l;
    }

    /* ---------- Zustand ---------- */

    private boolean showsPlaying() {
        int s = player.getPlaybackState();
        return player.getPlayWhenReady() && (waiting || s == Player.STATE_READY || s == Player.STATE_BUFFERING);
    }

    String state(@Nullable String error) {
        try {
            long d = player.getDuration();
            return new JSONObject().put("qid", queue.id).put("seq", seq).put("idx", player.getCurrentMediaItemIndex()).put("n", player.getMediaItemCount())
                    .put("pos", Math.max(0, player.getCurrentPosition())).put("dur", d == C.TIME_UNSET ? 0 : d)
                    .put("play", showsPlaying()).put("run", player.isPlaying())
                    .put("where", nas.shown().name().toLowerCase()).put("out", wiim() == null ? JSONObject.NULL : wiim().device.name).put("outId", wiim() == null ? JSONObject.NULL : wiim().device.id).put("vol", wiim() == null ? -1 : wiim().volume()).put("err", error == null ? JSONObject.NULL : error).toString();
        } catch (JSONException e) { return "{}"; }
    }

    void push(@Nullable String error) { if (ui != null) ui.accept(state(error)); }

    private void savePosition() {
        if (player.getMediaItemCount() == 0) prefs().edit().putInt("idx", 0).putLong("pos", 0).apply(); else prefs().edit().putInt("idx", player.getCurrentMediaItemIndex()).putLong("pos", Math.max(0, player.getCurrentPosition())).apply();
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() { savePosition(); push(null); if (wiim() != null) prefs().edit().putLong("out_at", System.currentTimeMillis()).apply(); if (player.isPlaying()) main.postDelayed(this, 10_000); }
    };

    private final Player.Listener listener = new Player.Listener() {
        @Override public void onEvents(Player p, Player.Events e) {
            if (e.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                savePosition();
                PlayerWidget.save(PlaybackService.this, p.getCurrentMediaItem(), showsPlaying(), place());
                push(null);
                main.removeCallbacks(ticker);
                if (p.isPlaying()) { skipped = 0; retries = 0; main.postDelayed(ticker, 10_000); }
            } else if (e.containsAny(Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_DEVICE_VOLUME_CHANGED)) push(null);
        }
        @Override public void onPlayerError(PlaybackException e) { trouble(e); }
    };

    /* ---------- Störungen ---------- */

    private void clearTrouble() { waiting = false; retries = 0; main.removeCallbacks(again); }

    private final Runnable again = () -> { if (waiting) { waiting = false; if (player.getPlaybackState() == Player.STATE_IDLE) player.prepare(); } };
    private final Runnable netChanged = () -> {
        if (waiting) again.run();
        PlayerWidget.save(this, player.getCurrentMediaItem(), showsPlaying(), place());
        push(null);
    };

    private void trouble(PlaybackException e) {
        Log.w(TAG, "Wiedergabe: " + e.getErrorCodeName(), e);
        MediaItem m = player.getCurrentMediaItem();
        String title = m == null ? "" : String.valueOf(m.mediaMetadata.title);
        Throwable c = e.getCause();
        int code = c instanceof HttpDataSource.InvalidResponseCodeException ? ((HttpDataSource.InvalidResponseCodeException) c).responseCode : 0;
        if (code == 403) { player.pause(); push("NAS: Schlüssel passt nicht"); return; }
        if (code == 0 && c instanceof java.io.IOException && !(c instanceof androidx.media3.common.ParserException)) {
            // Keine Verbindung: Stelle merken und weiterspielen, sobald die NAS wieder antwortet
            waiting = true;
            if (retries == 0) push("NAS nicht erreichbar, ich versuche es weiter");
            if (retries++ < 40) main.postDelayed(again, Math.min(2000L * retries, 15_000));
            else { waiting = false; player.pause(); }
            return;
        }
        push((code == 404 ? "Nicht auf der NAS: " : "Lässt sich nicht abspielen: ") + title);
        if (skipped++ < 5 && player.hasNextMediaItem()) { player.seekToNextMediaItem(); player.prepare(); } else player.pause();
    }

}

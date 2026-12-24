package io.github.steph770.schmotify;

import android.content.Context;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.util.UnstableApi;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Spielt über einen Netzwerkplayer (WiiM) statt am Handy. Der WiiM holt jedes Lied selbst von der NAS, das Handy schickt
 * nur Links und Befehle und fragt regelmäßig nach dem Stand. Für den Rest der App verhält er sich wie der eingebaute Player,
 * deshalb funktionieren Widget, Benachrichtigung und Kopfhörertasten unverändert.
 */
@OptIn(markerClass = UnstableApi.class)
final class WiimPlayer extends SimpleBasePlayer {
    interface Events {
        /** Hinweis für die Oberfläche. */
        void note(String text);
        /** Gerät antwortet nicht mehr. */
        void lost(String text);
    }

    static final int VOLUME_STEP = 3;
    private static final String TAG = "Schmotify";
    private static final Commands COMMANDS = new Commands.Builder().addAll(COMMAND_PLAY_PAUSE, COMMAND_PREPARE, COMMAND_STOP, COMMAND_RELEASE, COMMAND_SEEK_TO_DEFAULT_POSITION,
            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_MEDIA_ITEM,
            COMMAND_SET_MEDIA_ITEM, COMMAND_CHANGE_MEDIA_ITEMS, COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_TIMELINE, COMMAND_GET_METADATA,
            // Lautstärke nur schrittweise: kein Regler, mit dem es aus Versehen laut wird
            COMMAND_GET_DEVICE_VOLUME, COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS).build();
    private static final DeviceInfo INFO = new DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(100).build();

    final Upnp.Device device;
    private final Events events;
    private final String base;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Getrennte Fäden: Befehle und Lautstärke warten nie auf eine langsame Statusabfrage
    private final ExecutorService io = Executors.newSingleThreadExecutor(), eye = Executors.newSingleThreadExecutor(), knob = Executors.newSingleThreadExecutor();
    private final PowerManager.WakeLock cpu;
    private final WifiManager.WifiLock wifi;

    // Alles Folgende nur am Hauptfaden, token darf überall gelesen werden
    private List<MediaItemData> list = new ArrayList<>();
    private int idx, phase = STATE_IDLE, skips, tries, foreign, fails, polls;
    private long pos, at, dur = -1;      // zuletzt bekannte Stelle, wann sie galt, Länge laut Gerät
    private boolean want;                // soll spielen
    private int why = PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST;
    private boolean loaded, started;     // Gerät hat unseren Titel / hat ihn auch wirklich angespielt
    private boolean running;             // Gerät spielt gerade
    private String mark = "", nextMark;  // Kennung im Link, daran ist der laufende Titel zu erkennen
    @Nullable private Object nextUid;
    private long quiet, lastOk = SystemClock.elapsedRealtime();
    private volatile long token;
    private volatile int volume = -1;
    private long volumeQuiet;
    private int turns;                   // zählt Änderungen der Lautstärke
    private boolean asking;              // eine Statusabfrage läuft noch
    private boolean released;
    private static int counter = (int) (System.currentTimeMillis() / 1000 % 1_000_000);

    WiimPlayer(Context c, Upnp.Device d, Events e) {
        super(Looper.getMainLooper());
        device = d; events = e;
        base = Config.home(c).isEmpty() ? Config.web(c) : Config.home(c);
        cpu = c.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "schmotify:wiim");
        wifi = c.getSystemService(WifiManager.class).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "schmotify:wiim");
        cpu.setReferenceCounted(false); wifi.setReferenceCounted(false);
        main.post(poll);
    }

    /* ---------- Zustand für Media3 ---------- */

    private static long now() { return SystemClock.elapsedRealtime(); }
    private long length() {
        if (dur > 0) return dur;
        long us = idx < list.size() ? list.get(idx).durationUs : C.TIME_UNSET;
        return us == C.TIME_UNSET ? -1 : us / 1000;
    }
    private long posNow() {
        long p = running ? pos + now() - at : pos, l = length();
        return Math.max(0, l > 0 ? Math.min(p, l) : p);
    }

    @Override protected State getState() {
        State.Builder b = new State.Builder().setAvailableCommands(COMMANDS).setPlayWhenReady(want, why).setDeviceInfo(INFO).setMaxSeekToPreviousPositionMs(4000)
                .setPlaylist(ImmutableList.copyOf(list)).setPlaybackState(list.isEmpty() && phase != STATE_IDLE ? STATE_ENDED : phase);
        if (!list.isEmpty()) b.setCurrentMediaItemIndex(idx).setContentPositionMs(running && want && phase == STATE_READY ? PositionSupplier.getExtrapolating(posNow(), 1f) : PositionSupplier.getConstant(posNow()));
        if (volume >= 0) b.setDeviceVolume(volume);
        return b.build();
    }

    int volume() { return volume; }

    private static MediaItemData data(MediaItem m) {
        long s = m.mediaMetadata.extras == null ? 0 : m.mediaMetadata.extras.getLong("s", 0);
        return new MediaItemData.Builder(new Object()).setMediaItem(m).setMediaMetadata(m.mediaMetadata).setIsSeekable(true).setDurationUs(s > 0 ? s * 1_000_000 : C.TIME_UNSET).build();
    }

    private static ListenableFuture<?> done() { return Futures.immediateVoidFuture(); }

    /* ---------- Befehle von Media3 ---------- */

    @Override protected ListenableFuture<?> handleSetMediaItems(List<MediaItem> items, int start, long ms) {
        list = new ArrayList<>();
        for (MediaItem m : items) list.add(data(m));
        idx = start == C.INDEX_UNSET ? 0 : Math.min(start, Math.max(0, list.size() - 1));
        place(ms == C.TIME_UNSET ? 0 : ms);
        if (list.isEmpty()) { if (loaded) quietly("Stop"); running = false; }
        loaded = false; skips = 0;
        if (phase == STATE_ENDED && !list.isEmpty()) phase = STATE_READY;
        if (want && phase != STATE_IDLE) begin();
        return done();
    }

    @Override protected ListenableFuture<?> handlePrepare() {
        if (phase == STATE_IDLE) phase = list.isEmpty() ? STATE_ENDED : STATE_READY;
        if (want && !loaded) begin();
        return done();
    }

    @Override protected ListenableFuture<?> handleSetPlayWhenReady(boolean play) {
        pos = posNow(); at = now();
        want = play; why = PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST;
        locks();
        if (phase == STATE_IDLE || phase == STATE_ENDED) return done();
        if (play && !loaded) begin();
        else if (loaded) {
            running = running && play;
            command(4000, () -> { if (play) transport("Play", "Speed", "1"); else transport("Pause"); });
        }
        return done();
    }

    @Override protected ListenableFuture<?> handleSeek(int index, long ms, @Player.Command int cmd) {
        if (index == C.INDEX_UNSET || index >= list.size()) return done();
        long p = ms == C.TIME_UNSET ? 0 : ms;
        boolean same = index == idx && loaded && started && phase != STATE_ENDED;
        if (phase == STATE_ENDED) phase = STATE_READY;
        idx = index; skips = 0;
        if (same) {
            pos = p; at = now();
            command(3000, () -> transport("Seek", "Unit", "REL_TIME", "Target", Upnp.clock(p)));
        } else {
            place(p); loaded = false;
            if (want && phase != STATE_IDLE) begin();
        }
        return done();
    }

    @Override protected ListenableFuture<?> handleAddMediaItems(int index, List<MediaItem> items) {
        List<MediaItemData> add = new ArrayList<>();
        for (MediaItem m : items) add.add(data(m));
        boolean first = list.isEmpty();
        list.addAll(Math.min(index, list.size()), add);
        if (!first && index <= idx) idx += add.size();
        nextChanged();
        return done();
    }

    @Override protected ListenableFuture<?> handleRemoveMediaItems(int from, int to) {
        to = Math.min(to, list.size());
        if (from >= to) return done();
        list.subList(from, to).clear();
        if (idx >= to) idx -= to - from;
        else if (idx >= from) { // der laufende Titel selbst ist weg
            idx = Math.min(from, Math.max(0, list.size() - 1)); place(0);
            if (list.isEmpty()) { if (loaded) quietly("Stop"); loaded = running = false; }
            else { loaded = false; if (want && phase != STATE_IDLE) begin(); }
        }
        nextChanged();
        return done();
    }

    @Override protected ListenableFuture<?> handleStop() {
        if (loaded) quietly("Stop");
        pos = posNow(); loaded = running = false; phase = STATE_IDLE;
        return done();
    }

    @Override protected ListenableFuture<?> handleRelease() {
        released = true; token++;
        main.removeCallbacksAndMessages(null);
        if (loaded) io.execute(() -> { try { transport("Stop"); } catch (IOException ignored) { } });
        io.shutdown(); eye.shutdown(); knob.shutdown();
        if (cpu.isHeld()) cpu.release();
        if (wifi.isHeld()) wifi.release();
        return done();
    }

    @Override protected ListenableFuture<?> handleIncreaseDeviceVolume(int flags) { change(VOLUME_STEP); return done(); }
    @Override protected ListenableFuture<?> handleDecreaseDeviceVolume(int flags) { change(-VOLUME_STEP); return done(); }

    private void change(int by) {
        if (volume < 0 || device.control == null) return;
        volume = Math.max(0, Math.min(100, volume + by));
        volumeQuiet = now() + 2000; turns++;
        int v = volume;
        // Bei schnellem Tippen zählt nur der letzte Wert
        knob.execute(() -> {
            if (v != volume) return;
            try { Upnp.call(device.control, device.controlType, "SetVolume", "Channel", "Master", "DesiredVolume", "" + v); } catch (IOException e) { Log.w(TAG, "WiiM Lautstärke: " + e); }
        });
    }

    /* ---------- Mit dem Gerät sprechen ---------- */

    private interface Job { void run() throws IOException; }

    private Map<String, String> transport(String action, String... args) throws IOException { return Upnp.call(device.transport, device.transportType, action, args); }

    private void run(Job j, boolean important) {
        if (released) return;
        io.execute(() -> {
            try { j.run(); }
            catch (Upnp.Refused e) { Log.w(TAG, "WiiM lehnt ab: " + e.getMessage()); }
            catch (IOException e) { Log.w(TAG, "WiiM: " + e); if (important) main.post(() -> failed()); }
        });
    }
    private void quietly(String action) { token++; run(() -> transport(action), false); }

    /** Befehl schicken. Antworten, die noch den Stand davor zeigen, werden für kurze Zeit nicht gedeutet. */
    private void command(long quietMs, Job j) {
        long t = ++token;
        quiet = now() + quietMs;
        run(() -> { if (t == token) j.run(); }, true);
        soon(600);
    }

    private void place(long ms) { pos = ms; at = now(); dur = -1; running = false; started = false; foreign = 0; tries = 0; }

    private String link(MediaItem m, String mark) {
        Uri u = m.localConfiguration == null ? Uri.EMPTY : m.localConfiguration.uri;
        String path = u.getEncodedPath(), ext = path == null || path.lastIndexOf('.') < 0 ? "" : path.substring(path.lastIndexOf('.')).toLowerCase();
        // Die Endung steht noch einmal ganz hinten, manche Player erkennen daran das Format
        return base + path + "?" + u.getEncodedQuery() + "&n=" + mark + "&x=" + ext;
    }

    private String about(MediaItem m, String link) {
        String x = link.substring(link.lastIndexOf('.') + 1), mime = x.equals("flac") ? "audio/flac" : x.equals("m4a") || x.equals("mp4") ? "audio/mp4" : x.equals("ogg") || x.equals("opus") ? "audio/ogg" : x.equals("wav") ? "audio/wav" : "audio/mpeg";
        long s = m.mediaMetadata.extras == null ? 0 : m.mediaMetadata.extras.getLong("s", 0);
        String artist = Upnp.esc(String.valueOf(m.mediaMetadata.artist));
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"1\" parentID=\"0\" restricted=\"1\"><dc:title>"
                + Upnp.esc(String.valueOf(m.mediaMetadata.title)) + "</dc:title><dc:creator>" + artist + "</dc:creator><upnp:artist>" + artist + "</upnp:artist><upnp:album>" + Upnp.esc(String.valueOf(m.mediaMetadata.albumTitle))
                + "</upnp:album><upnp:class>object.item.audioItem.musicTrack</upnp:class><res protocolInfo=\"http-get:*:" + mime + ":DLNA.ORG_OP=01;DLNA.ORG_FLAGS=01700000000000000000000000000000\""
                + (s > 0 ? " duration=\"" + Upnp.clock(s * 1000) + ".000\"" : "") + ">" + Upnp.esc(link) + "</res></item></DIDL-Lite>";
    }

    private static String newMark() { return Integer.toString(++counter, 36); }

    /** Den aktuellen Titel am Gerät starten, bei Bedarf mitten im Lied. */
    private void begin() {
        if (list.isEmpty() || released) return;
        MediaItem m = list.get(idx).mediaItem;
        long p = pos, t = ++token;
        loaded = true; started = false; running = false; phase = STATE_BUFFERING; dur = -1; foreign = 0;
        mark = newMark(); nextMark = null; nextUid = null;
        quiet = now() + 9000;
        String link = link(m, mark), about = about(m, link);
        run(() -> {
            if (t != token) return;
            transport("SetAVTransportURI", "CurrentURI", link, "CurrentURIMetaData", about);
            if (t != token) return;
            transport("Play", "Speed", "1");
            if (p < 1500) return;
            // Springen klappt erst, wenn das Gerät wirklich spielt
            for (int i = 0; i < 20 && t == token; i++) {
                if ("PLAYING".equals(transport("GetTransportInfo").get("CurrentTransportState"))) break;
                try { Thread.sleep(400); } catch (InterruptedException e) { return; }
            }
            if (t == token) transport("Seek", "Unit", "REL_TIME", "Target", Upnp.clock(p));
        }, true);
        soon(900);
    }

    /** Dem Gerät den nächsten Titel ankündigen, dann geht es ohne Pause und auch bei schlafendem Handy weiter. */
    private void announce() {
        if (!loaded || !started || released) return;
        MediaItemData n = idx + 1 < list.size() ? list.get(idx + 1) : null;
        if (n == null ? nextUid == null : n.uid == nextUid) return;
        nextUid = n == null ? null : n.uid;
        nextMark = n == null ? null : newMark();
        long t = token;
        String link = n == null ? "" : link(n.mediaItem, nextMark), about = n == null ? "" : about(n.mediaItem, link);
        run(() -> { if (t == token) transport("SetNextAVTransportURI", "NextURI", link, "NextURIMetaData", about); }, false);
    }
    private void nextChanged() { if (loaded && started) announce(); }

    private void advance() {
        if (idx + 1 < list.size()) { idx++; place(0); begin(); }
        else { pos = Math.max(0, length()); at = now(); running = false; loaded = false; phase = STATE_ENDED; }
    }

    /* ---------- Nachfragen, was das Gerät gerade tut ---------- */

    private final Runnable poll = this::ask;
    private void soon(long ms) { main.removeCallbacks(poll); if (!released) main.postDelayed(poll, ms); }

    private void ask() {
        if (released) return;
        if (asking) { soon(300); return; }
        asking = true;
        long t = token;
        int u = turns;
        boolean withVolume = polls++ % 3 == 0;
        boolean mine = loaded;
        eye.execute(() -> {
            try {
                Map<String, String> s = transport("GetTransportInfo"), p = mine ? transport("GetPositionInfo") : null;
                String v = withVolume && device.control != null ? Upnp.call(device.control, device.controlType, "GetVolume", "Channel", "Master").get("CurrentVolume") : null;
                main.post(() -> { asking = false; answer(t, s, p, u == turns ? v : null); });
            } catch (IOException e) {
                Log.i(TAG, "WiiM antwortet nicht: " + e);
                main.post(() -> { asking = false; failed(); });
            }
        });
        long left = length() - posNow();
        // Bei offener Oberfläche oder kurz vor dem Liedende öfter, sonst sparsam
        soon(MainActivity.visible || left > 0 && left < 12_000 || !started && want ? 1000 : want ? 5000 : 15_000);
    }

    private void failed() {
        if (released) return;
        if (++fails >= 4 && now() - lastOk > 15_000) {
            fails = 0;
            // Was das Gerät seit dem letzten Lebenszeichen gemacht hat, wissen wir nicht: dort weiter, wo es zuletzt sicher war
            pos = Math.max(0, posNow() - (running ? now() - lastOk : 0)); at = now(); running = false;
            events.lost(device.name + " ist nicht erreichbar");
        }
    }

    private void answer(long t, Map<String, String> s, @Nullable Map<String, String> p, @Nullable String v) {
        if (released) return;
        fails = 0; lastOk = now();
        boolean changed = false;
        if (v != null && v.trim().matches("\\d+") && now() > volumeQuiet && Integer.parseInt(v.trim()) != volume) { volume = Integer.parseInt(v.trim()); changed = true; }
        if (t == token && loaded && p != null) changed |= read(String.valueOf(s.get("CurrentTransportState")), p);
        if (changed) { locks(); invalidateState(); }
    }

    private boolean read(String state, Map<String, String> p) {
        String uri = p.getOrDefault("TrackURI", "");
        long rel = Upnp.millis(p.get("RelTime")), len = Upnp.millis(p.get("TrackDuration"));
        boolean calm = now() > quiet, plays = state.equals("PLAYING"), busy = state.equals("TRANSITIONING");
        boolean isNext = nextMark != null && uri.contains("n=" + nextMark + "&"), isOurs = !uri.startsWith("http") || uri.contains("n=" + mark + "&");
        if (isNext && (plays || busy)) { // Gerät ist von selbst weitergegangen
            idx++; place(Math.max(0, rel)); mark = nextMark; nextMark = null; nextUid = null; skips = 0;
            running = started = plays; phase = plays ? STATE_READY : STATE_BUFFERING;
            if (len > 0) dur = len;
            announce();
            return true;
        }
        if (!isOurs && (plays || busy)) {
            if (!calm || ++foreign < 2) return false;
            pos = posNow(); want = running = loaded = false; why = PLAY_WHEN_READY_CHANGE_REASON_REMOTE; phase = STATE_READY;
            events.note(device.name + " spielt jetzt etwas anderes");
            return true;
        }
        foreign = 0;
        if (plays) {
            boolean change = !running || phase != STATE_READY || !want;
            if (!want) { if (!calm) return false; want = true; why = PLAY_WHEN_READY_CHANGE_REASON_REMOTE; } // am Gerät fortgesetzt
            long before = posNow(), l = length();
            if (len > 0 && Math.abs(len - l) > 1500) { dur = len; change = true; }
            // Wiederholt das Gerät den Titel, statt weiterzugehen, helfen wir nach
            if (started && calm && rel >= 0 && rel < 4000 && l > 20_000 && before > l - 6000 && idx + 1 < list.size()) { advance(); return true; }
            if (rel >= 0 && (!running || Math.abs(rel - before) > 1500) && (calm || !started || Math.abs(rel - before) < 4000)) { pos = rel; at = now(); change = true; }
            running = started = true; phase = STATE_READY; skips = 0;
            announce();
            return change;
        }
        if (busy) { if (!want || phase == STATE_BUFFERING || !calm) return false; pos = posNow(); running = false; phase = STATE_BUFFERING; return true; }
        if (!calm) return false;
        if (state.startsWith("PAUSED")) {
            if (!want && !running) return false;
            pos = rel >= 0 ? rel : posNow(); running = false; want = false; why = PLAY_WHEN_READY_CHANGE_REASON_REMOTE; phase = STATE_READY;
            return true;
        }
        if (!want) return false; // steht, und das soll es auch
        long l = length();
        if (!started && tries++ < 1) begin(); // vielleicht nur ein Aussetzer, noch einmal
        else if (!started) { // hat den Titel gar nicht erst angespielt
            Log.w(TAG, "WiiM spielt den Titel nicht: " + state);
            events.note(device.name + " kann den Titel nicht abspielen: " + list.get(idx).mediaItem.mediaMetadata.title);
            if (++skips < 4 && idx + 1 < list.size()) advance(); else { want = running = loaded = false; phase = STATE_READY; }
        } else if (l > 0 && posNow() > l - 10_000) advance();
        else { pos = posNow(); want = running = loaded = false; why = PLAY_WHEN_READY_CHANGE_REASON_REMOTE; phase = STATE_READY; } // am Gerät gestoppt
        return true;
    }

    /** Solange Musik läuft, muss das Handy wach genug bleiben, um den jeweils nächsten Titel zu schicken. */
    private void locks() {
        boolean on = want && !released;
        if (on && !cpu.isHeld()) { cpu.acquire(6 * 3600_000L); wifi.acquire(); }
        if (!on && cpu.isHeld()) { cpu.release(); if (wifi.isHeld()) wifi.release(); }
    }
}

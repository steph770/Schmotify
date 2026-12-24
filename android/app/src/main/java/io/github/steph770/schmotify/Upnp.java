package io.github.steph770.schmotify;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.util.Log;
import android.util.Xml;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.xmlpull.v1.XmlPullParser;

/** Findet und steuert Netzwerkplayer wie den WiiM. UPnP ist der offene Standard dafür: Suche per Rundruf, Befehle als XML. */
final class Upnp {
    private static final String TAG = "Schmotify", RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1";
    static final int PORT = 49152; // üblicher Anschluss der Gerätebeschreibung beim WiiM

    private Upnp() {}

    static final class Device {
        String name = "", model = "", maker = "", id = "", location = "";
        String transport, transportType, control, controlType; // Steueradressen für Wiedergabe und Lautstärke
        boolean wiim() { return (name + model + maker).toLowerCase().matches(".*(wiim|linkplay).*"); }
    }

    /** Antwort des Geräts mit einer Fehlermeldung: Es ist also erreichbar, kann oder will aber nicht. */
    static final class Refused extends IOException { Refused(String m) { super(m); } }

    /* ---------- Suchen ---------- */

    /** Sucht einige Sekunden lang im Netz, zusätzlich gezielt bei bekannten Adressen. Meldet jedes Gerät einmal. */
    static void discover(Context c, List<String> hosts, int ms, Consumer<Device> found) {
        Set<String> seen = ConcurrentHashMap.newKeySet();
        ExecutorService ask = Executors.newFixedThreadPool(4);
        WifiManager.MulticastLock lock = c.getSystemService(WifiManager.class).createMulticastLock("schmotify");
        Consumer<String> look = loc -> { if (seen.add(loc)) ask.execute(() -> {
            try { Device d = describe(loc); if (d.transport != null && seen.add(d.id)) found.accept(d); } catch (Exception e) { Log.i(TAG, "Kein Player: " + loc + " " + e); }
        }); };
        for (String h : hosts) look.accept(h.contains("/") ? h : "http://" + h + (h.contains(":") ? "" : ":" + PORT) + "/description.xml");
        try (DatagramSocket s = new DatagramSocket()) {
            lock.acquire();
            Network n = wifi(c);
            if (n != null) n.bindSocket(s);
            s.setSoTimeout(300);
            byte[] q = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: " + RENDERER + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
            long start = System.currentTimeMillis();
            int sent = 0;
            byte[] b = new byte[4096];
            while (System.currentTimeMillis() - start < ms) {
                if (sent < 3 && System.currentTimeMillis() - start >= sent * 700L) {
                    sent++;
                    send(s, q, "239.255.255.250");
                    for (String h : hosts) send(s, q, h.replaceAll("^https?://", "").replaceAll("[:/].*", ""));
                }
                DatagramPacket p = new DatagramPacket(b, b.length);
                try { s.receive(p); } catch (SocketTimeoutException e) { continue; }
                for (String l : new String(b, 0, p.getLength(), StandardCharsets.UTF_8).split("\r?\n"))
                    if (l.toLowerCase().startsWith("location:")) {
                        String loc = l.substring(9).trim();
                        // Nur Geräte, die über sich selbst Auskunft geben
                        if (loc.startsWith("http://") && new URL(loc).getHost().equals(p.getAddress().getHostAddress())) look.accept(loc);
                    }
            }
        } catch (IOException e) { Log.w(TAG, "Suche im Netz", e); }
        finally { if (lock.isHeld()) lock.release(); }
        ask.shutdown();
        try { ask.awaitTermination(6, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
    }

    private static void send(DatagramSocket s, byte[] q, String host) {
        try { s.send(new DatagramPacket(q, q.length, InetAddress.getByName(host), 1900)); } catch (IOException e) { Log.i(TAG, "Rundruf an " + host + ": " + e); }
    }

    /** Das Heimnetz, falls das Handy in einem WLAN ist, sonst null. */
    static Network wifi(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        Network n = cm.getActiveNetwork();
        NetworkCapabilities k = n == null ? null : cm.getNetworkCapabilities(n);
        return k != null && (k.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || k.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) ? n : null;
    }

    /** Liest die Selbstbeschreibung eines Geräts. */
    static Device describe(String location) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(location).openConnection();
        c.setConnectTimeout(3000); c.setReadTimeout(4000); c.setUseCaches(false);
        try (InputStream in = c.getInputStream()) {
            Device d = new Device();
            d.location = location;
            String base = location, type = null, tag = null;
            XmlPullParser x = Xml.newPullParser();
            x.setInput(in, null);
            for (int e; (e = x.next()) != XmlPullParser.END_DOCUMENT; ) {
                if (e == XmlPullParser.START_TAG) tag = x.getName().replaceAll("^.*:", "");
                else if (e == XmlPullParser.END_TAG) tag = null;
                else if (e == XmlPullParser.TEXT && tag != null) {
                    String t = x.getText().trim();
                    if (t.isEmpty()) continue;
                    switch (tag) {
                        case "URLBase": base = t; break;
                        case "friendlyName": if (d.name.isEmpty()) d.name = t; break;
                        case "modelName": if (d.model.isEmpty()) d.model = t; break;
                        case "manufacturer": if (d.maker.isEmpty()) d.maker = t; break;
                        case "UDN": if (d.id.isEmpty()) d.id = t; break;
                        case "serviceType": type = t; break;
                        case "controlURL":
                            if (type != null && type.contains(":AVTransport:")) { d.transport = t; d.transportType = type; }
                            if (type != null && type.contains(":RenderingControl:")) { d.control = t; d.controlType = type; }
                            break;
                        default:
                    }
                }
            }
            if (d.transport != null) d.transport = new URL(new URL(base), d.transport).toString();
            if (d.control != null) d.control = new URL(new URL(base), d.control).toString();
            if (d.id.isEmpty()) d.id = location;
            if (d.name.isEmpty()) d.name = d.model.isEmpty() ? new URL(location).getHost() : d.model;
            return d;
        } catch (org.xmlpull.v1.XmlPullParserException e) { throw new IOException("Beschreibung unlesbar"); }
        finally { c.disconnect(); }
    }

    /* ---------- Befehle ---------- */

    /** Schickt einen Befehl, args abwechselnd Name und Wert. Liefert die Felder der Antwort. */
    static Map<String, String> call(String url, String type, String action, String... args) throws IOException {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:")
                .append(action).append(" xmlns:u=\"").append(type).append("\"><InstanceID>0</InstanceID>");
        for (int i = 0; i < args.length; i += 2) b.append('<').append(args[i]).append('>').append(esc(args[i + 1])).append("</").append(args[i]).append('>');
        byte[] body = b.append("</u:").append(action).append("></s:Body></s:Envelope>").toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(3000); c.setReadTimeout(9000); c.setUseCaches(false);
        c.setRequestMethod("POST"); c.setDoOutput(true); c.setFixedLengthStreamingMode(body.length);
        c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
        c.setRequestProperty("SOAPACTION", "\"" + type + "#" + action + "\"");
        c.setRequestProperty("Connection", "close"); // manche Geräte kommen mit offen gehaltenen Verbindungen nicht zurecht
        try {
            try (OutputStream o = c.getOutputStream()) { o.write(body); }
            int code = c.getResponseCode();
            Map<String, String> r;
            try (InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream()) { r = in == null ? new HashMap<>() : fields(in); }
            if (code >= 400) throw new Refused(action + ": " + r.getOrDefault("errorCode", "" + code) + " " + r.getOrDefault("errorDescription", ""));
            return r;
        } finally { c.disconnect(); }
    }

    private static Map<String, String> fields(InputStream in) throws IOException {
        Map<String, String> m = new HashMap<>();
        try {
            XmlPullParser x = Xml.newPullParser();
            x.setInput(in, null);
            String tag = null;
            for (int e; (e = x.next()) != XmlPullParser.END_DOCUMENT; ) {
                if (e == XmlPullParser.START_TAG) tag = x.getName().replaceAll("^.*:", "");
                else if (e == XmlPullParser.END_TAG) tag = null;
                else if (e == XmlPullParser.TEXT && tag != null) m.merge(tag, x.getText(), String::concat);
            }
        } catch (org.xmlpull.v1.XmlPullParserException e) { Log.i(TAG, "Antwort unlesbar: " + e); }
        return m;
    }

    static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;"); }

    /** "0:03:25" oder "0:03:25.500" in Millisekunden, -1 wenn unbekannt. */
    static long millis(String s) {
        if (s == null || !s.trim().matches("\\d+:\\d{1,2}:\\d{1,2}(\\.\\d+)?")) return -1;
        String[] p = s.trim().split(":");
        return (Long.parseLong(p[0]) * 3600 + Long.parseLong(p[1]) * 60) * 1000 + Math.round(Double.parseDouble(p[2]) * 1000);
    }
    static String clock(long ms) { long s = ms / 1000; return String.format(java.util.Locale.ROOT, "%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60); }
}

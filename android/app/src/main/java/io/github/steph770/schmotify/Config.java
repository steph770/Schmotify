package io.github.steph770.schmotify;

import android.content.Context;
import android.content.SharedPreferences;
import java.net.InetAddress;
import java.net.URI;

/** Adressen und Schlüssel der NAS. Liegt nur am Handy, nie im Repo. */
final class Config {
    static final String LIB = "/musik/schmotify-bibliothek.pwb";

    private Config() {}

    static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences("schmotify", Context.MODE_PRIVATE); }
    static String home(Context c) { return prefs(c).getString("home", ""); }
    static String web(Context c) { return prefs(c).getString("web", ""); }
    static String key(Context c) { return prefs(c).getString("key", ""); }
    static boolean ready(Context c) { return !key(c).isEmpty() && !(home(c).isEmpty() && web(c).isEmpty()); }

    static void save(Context c, String home, String web, String key) {
        prefs(c).edit().putString("home", home).putString("web", web).putString("key", key).apply();
    }

    /** Eingabe zu "http(s)://host[:port]" machen. Leere Eingabe bleibt leer, Unsinn wirft IllegalArgumentException. */
    static String address(String in, boolean web) {
        String s = in == null ? "" : in.trim();
        if (s.isEmpty()) return "";
        if (!s.matches("(?i)^https?://.*")) s = (web ? "https://" : "http://") + s;
        URI u;
        try { u = URI.create(s); } catch (Exception e) { throw new IllegalArgumentException("Adresse ist ungültig"); }
        String host = u.getHost();
        if (host == null || host.isEmpty()) throw new IllegalArgumentException("Adresse ist ungültig");
        String scheme = u.getScheme().toLowerCase();
        // Der Schlüssel steckt in jedem Link, deshalb nach außen nur verschlüsselt
        if (scheme.equals("http") && !isPrivate(host)) throw new IllegalArgumentException("Außerhalb des Heimnetzes nur mit https://");
        return scheme + "://" + host + (u.getPort() > 0 ? ":" + u.getPort() : "");
    }

    static boolean isPrivate(String host) {
        if (host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home") || !host.contains(".")) return true;
        if (!host.matches("[0-9.]+")) return false;
        try { InetAddress a = InetAddress.getByName(host); return a.isSiteLocalAddress() || a.isLoopbackAddress(); } catch (Exception e) { return false; }
    }
}

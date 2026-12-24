package io.github.steph770.schmotify;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.util.SizeF;
import android.view.View;
import android.widget.RemoteViews;
import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import java.util.LinkedHashMap;
import java.util.Map;

/** Player-Widget. Android sucht sich je nach Größe das passende der sechs Layouts aus. */
public class PlayerWidget extends AppWidgetProvider {
    private static final int[] ALL = {R.layout.widget_small, R.layout.widget_bar, R.layout.widget_square, R.layout.widget_mid, R.layout.widget_big, R.layout.widget_leiste};
    private static final SizeF[] SIZES = {new SizeF(90, 40), new SizeF(220, 40), new SizeF(90, 110), new SizeF(240, 120), new SizeF(230, 240), new SizeF(300, 40)};

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { m.updateAppWidget(ids, build(c)); }

    /** Zustand merken und alle Widgets neu zeichnen, aber nur, wenn sich etwas Sichtbares geändert hat. */
    static void save(Context c, @Nullable MediaItem item, boolean playing, String where) {
        SharedPreferences p = Config.prefs(c);
        String t = item == null ? "" : String.valueOf(item.mediaMetadata.title), a = item == null ? "" : String.valueOf(item.mediaMetadata.artist),
                l = item == null ? "" : String.valueOf(item.mediaMetadata.albumTitle), ck = PlaybackService.ck(item);
        String sum = t + "\n" + a + "\n" + l + "\n" + ck + "\n" + playing + "\n" + where + "\n" + Covers.file(c, ck.isEmpty() ? "-" : ck).lastModified();
        if (sum.equals(p.getString("w_sum", null))) return;
        p.edit().putString("w_sum", sum).putString("w_title", t).putString("w_artist", a).putString("w_album", l).putString("w_ck", ck)
                .putBoolean("w_play", playing).putString("w_where", where).apply();
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, PlayerWidget.class));
        if (ids.length > 0) m.updateAppWidget(ids, build(c));
    }

    private static RemoteViews build(Context c) {
        Map<SizeF, RemoteViews> map = new LinkedHashMap<>();
        for (int i = 0; i < ALL.length; i++) map.put(SIZES[i], one(c, i));
        return new RemoteViews(map);
    }

    static RemoteViews one(Context c, int i) {
        SharedPreferences p = Config.prefs(c);
        String title = p.getString("w_title", ""), artist = p.getString("w_artist", ""), album = p.getString("w_album", ""), where = p.getString("w_where", "NONE");
        boolean has = !title.isEmpty(), playing = has && PlaybackService.running != null && p.getBoolean("w_play", false);
        int lay = ALL[i];
        boolean small = lay == R.layout.widget_small, square = lay == R.layout.widget_square, bar = lay == R.layout.widget_bar, wide = lay == R.layout.widget_leiste;
        Bitmap cover = Covers.load(c, p.getString("w_ck", ""));
        PendingIntent open = PendingIntent.getActivity(c, 1, new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        RemoteViews v = new RemoteViews(c.getPackageName(), lay);
        v.setColorStateList(android.R.id.background, "setBackgroundTintList", ColorStateList.valueOf(Covers.tone(cover)));
        v.setOnClickPendingIntent(android.R.id.background, open);
        v.setOnClickPendingIntent(R.id.cover, open);
        if (cover != null) v.setImageViewBitmap(R.id.cover, cover); else v.setImageViewResource(R.id.cover, R.drawable.cover_leer);
        if (!small) {
            v.setTextViewText(R.id.title, has ? title : "Schmotify");
            v.setTextViewText(R.id.artist, !has ? "Album auswählen" : wide && !album.isEmpty() ? artist + " · " + album : artist);
        }
        if (!small && !square && !bar) {
            if (!wide) {
                v.setTextViewText(R.id.album, album);
                v.setViewVisibility(R.id.album, album.isEmpty() ? View.GONE : View.VISIBLE);
            }
            boolean known = !where.equals("NONE"), home = where.equals("HOME"), out = where.equals("OUT");
            v.setViewVisibility(R.id.where, known ? View.VISIBLE : wide ? View.GONE : View.INVISIBLE);
            v.setImageViewResource(R.id.where, out ? R.drawable.ic_speaker : home ? R.drawable.ic_home : R.drawable.ic_web);
            v.setContentDescription(R.id.where, out ? "Musik läuft am WiiM" : home ? "Musik kommt aus dem Heimnetz" : "Musik kommt über das Internet");
        }
        v.setImageViewResource(R.id.play, playing ? R.drawable.ic_pause : R.drawable.ic_play);
        v.setContentDescription(R.id.play, playing ? "Pause" : "Abspielen");
        v.setOnClickPendingIntent(R.id.play, has ? command(c, PlaybackService.TOGGLE, 2) : open);
        if (!square) v.setOnClickPendingIntent(R.id.next, has ? command(c, PlaybackService.NEXT, 3) : open);
        if (!square && !small) v.setOnClickPendingIntent(R.id.prev, has ? command(c, PlaybackService.PREV, 4) : open);
        return v;
    }

    private static PendingIntent command(Context c, String action, int code) {
        return PendingIntent.getForegroundService(c, code, new Intent(c, PlaybackService.class).setAction(action), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}

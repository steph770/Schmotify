package io.github.steph770.schmotify;

import android.app.Activity;
import android.os.Bundle;
import android.widget.FrameLayout;

/** Nur im Test: zeichnet die Widget-Layouts in typischen Größen eines Handys. */
public class WidgetSchau extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(0xFF8FA3B5);
        setContentView(f);
        // Layout, x, y, Breite, Höhe in dp
        int[][] v = {{0, 12, 60, 170, 80}, {2, 200, 60, 170, 180}, {1, 12, 260, 360, 84}, {3, 12, 360, 360, 180}, {4, 12, 560, 260, 280}, {3, 12, 160, 176, 90}};
        float d = getResources().getDisplayMetrics().density;
        for (int[] x : v) {
            FrameLayout c = new FrameLayout(this);
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams((int) (x[3] * d), (int) (x[4] * d));
            p.leftMargin = (int) (x[1] * d); p.topMargin = (int) (x[2] * d);
            f.addView(c, p);
            c.addView(PlayerWidget.one(this, x[0]).apply(getApplicationContext(), c));
        }
    }
}

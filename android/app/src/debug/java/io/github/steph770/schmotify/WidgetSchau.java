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
        int[][] v = {{5, 6, 40, 398, 92}, {5, 6, 140, 330, 64}, {0, 6, 214, 170, 80}, {2, 200, 214, 170, 180}, {1, 6, 404, 250, 74}, {3, 6, 488, 398, 180}, {4, 6, 678, 250, 240}};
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

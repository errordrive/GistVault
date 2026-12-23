package com.nayem.dynamicnotch;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.DisplayCutout;
import android.view.View;
import android.view.WindowInsets;

import java.util.List;

/**
 * Measures the REAL punch-hole camera so the island fits Nayem's
 * Galaxy M53 5G exactly. Primary: WindowInsets DisplayCutout rects
 * in a foreground activity, cached for the overlay service.
 * Fallback: M53 proportions (1080x2400, ~30dp hole, center ~24dp).
 * Pill math itself lives in Rust (NotchCore.geometry).
 */
final class IslandGeom {
    private IslandGeom() {}

    static Rect cutout(Context c, View anchor) {
        Rect r = measure(anchor);
        if (r != null && r.width() > 0 && r.height() > 0) {
            Ui.prefs(c).edit()
                    .putInt("cutoutL", r.left).putInt("cutoutT", r.top)
                    .putInt("cutoutR", r.right).putInt("cutoutB", r.bottom)
                    .apply();
            return r;
        }
        SharedPreferences p = Ui.prefs(c);
        int l = p.getInt("cutoutL", -1);
        if (l >= 0) {
            return new Rect(l, p.getInt("cutoutT", 0),
                    p.getInt("cutoutR", l + 1), p.getInt("cutoutB", 1));
        }
        return fallback(c);
    }

    private static Rect measure(View anchor) {
        if (anchor == null || Build.VERSION.SDK_INT < 28) return null;
        try {
            WindowInsets insets = anchor.getRootWindowInsets();
            if (insets == null) return null;
            DisplayCutout cut = insets.getDisplayCutout();
            if (cut == null) return null;
            List<Rect> rects = cut.getBoundingRects();
            if (rects == null || rects.isEmpty()) return null;
            int screenW = anchor.getResources().getDisplayMetrics().widthPixels;
            Rect best = null;
            int bestScore = Integer.MAX_VALUE;
            for (Rect r : rects) {
                if (r == null || r.width() <= 0) continue;
                int score = Math.abs(r.centerX() - screenW / 2) + Math.max(0, r.top) * 2;
                if (score < bestScore) { bestScore = score; best = r; }
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    static Rect fallback(Context c) {
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int w = dm.widthPixels;
        int d = Math.round(30 * dm.density);
        int cy = Math.round(24 * dm.density);
        return new Rect(w / 2 - d / 2, Math.max(0, cy - d / 2),
                w / 2 + d / 2, cy + d / 2);
    }

    /** Geometry for a state, calibration from prefs, math in Rust. */
    static int[] pill(Context c, View anchor, int state) {
        Rect cut = cutout(c, anchor);
        SharedPreferences p = Ui.prefs(c);
        int screenW = c.getResources().getDisplayMetrics().widthPixels;
        return NotchCore.geometry(state, cut.left, cut.top, cut.right, cut.bottom,
                screenW, Ui.density(c),
                p.getFloat("calX", 0f), p.getFloat("calY", 0f),
                p.getFloat("calW", 0f), p.getFloat("calH", 0f));
    }

    static String describe(Context c, View anchor) {
        Rect cut = cutout(c, anchor);
        float den = Ui.density(c);
        boolean measured = Ui.prefs(c).getInt("cutoutL", -1) >= 0;
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        return (measured ? "Camera detected: " : "Camera (M53 default, open app to measure): ")
                + Math.round(cut.width() / den) + "x" + Math.round(cut.height() / den)
                + "dp at x=" + Math.round(cut.centerX() / den)
                + "dp, y=" + Math.round(cut.centerY() / den) + "dp"
                + "  |  screen " + dm.widthPixels + "x" + dm.heightPixels
                + " @ " + den + "x";
    }
}

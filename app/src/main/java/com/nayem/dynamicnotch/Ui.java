package com.nayem.dynamicnotch;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Shared prefs + tiny view helpers. Premium minimal, no emoji icons. */
final class Ui {
    private Ui() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("dynamic_notch", Context.MODE_PRIVATE);
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static float density(Context c) {
        return c.getResources().getDisplayMetrics().density;
    }

    static GradientDrawable rounded(int color, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.BOLD));
        return t;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static void margins(View v, Context c, int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        v.setLayoutParams(lp);
    }

    static Bitmap drawableToBitmap(Drawable d, int sizePx) {
        if (d == null) return null;
        try {
            Bitmap b = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            d.setBounds(0, 0, sizePx, sizePx);
            d.draw(cv);
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    static final int WHITE = Color.WHITE;
    static final int DIM = Color.argb(170, 255, 255, 255);
    static final int FAINT = Color.argb(110, 255, 255, 255);
    static final int CARD = Color.argb(38, 255, 255, 255);
    static final int ACCENT = Color.rgb(10, 132, 255); // iOS blue
    static final int GREEN = Color.rgb(48, 209, 88);   // iOS green
    static final int RED = Color.rgb(255, 69, 58);     // iOS red
    static final int ORANGE = Color.rgb(255, 159, 10);
}

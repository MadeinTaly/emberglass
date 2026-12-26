package app.emberglass;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;

/** Colors, type and shapes of the interface: grey like the germanium of the lens, so that color always means temperature. */
final class Look {
    private Look() { }

    static final int BG = 0xff1e2123, PANEL = 0xff292d30, RAISED = 0xff363b3f, LINE = 0xff454b50,
            INK = 0xfff2f4f5, MUTED = 0xffb4bbc0, GLASS = 0xb81e2123, REC = 0xffff5a45;

    /** Archivo, one variable file: running text, labels and titles, figures. */
    static Typeface text = Typeface.DEFAULT, strong = Typeface.DEFAULT_BOLD, figure = Typeface.DEFAULT;
    private static boolean loaded;

    static synchronized void load(Context c) {
        if (loaded) return;
        loaded = true;
        text = face(c.getAssets(), 430, 100, text);
        strong = face(c.getAssets(), 600, 104, strong);
        figure = face(c.getAssets(), 520, 108, figure);
    }

    private static Typeface face(AssetManager a, int weight, int width, Typeface fallback) {
        Typeface t = new Typeface.Builder(a, "fonts/archivo.ttf").setFontVariationSettings("'wght' " + weight + ", 'wdth' " + width).build();
        return t != null ? t : fallback;
    }

    static GradientDrawable shape(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    /** A filled shape that answers the finger. */
    static Drawable touch(int color, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(color == INK ? 0x33000000 : 0x33ffffff),
                shape(color, radius), shape(0xffffffff, radius));
    }
}

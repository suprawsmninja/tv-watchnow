package com.luke.watchnow;

import android.content.Context;
import android.graphics.Typeface;
import android.util.SparseArray;

/** Outfit, the launcher's typeface, so Watch Now reads as part of the same Home. Built once per weight. */
final class Fonts {
    private static final SparseArray<Typeface> CACHE = new SparseArray<>();

    private Fonts() {}

    static Typeface get(Context ctx, int fontRes) {
        Typeface t = CACHE.get(fontRes);
        if (t == null) {
            try {
                t = ctx.getResources().getFont(fontRes);
            } catch (RuntimeException e) {
                t = Typeface.DEFAULT;
            }
            CACHE.put(fontRes, t);
        }
        return t;
    }
}

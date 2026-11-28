package com.luke.watchnow;

/** Small text helpers shared by the hero, the cards and the launcher's shelf. */
final class Text {
    private Text() {}

    /** Outfit's space is narrow: " · " reads as "2011·Comedy". One wider separator everywhere, as the launcher uses. */
    static String dots(String s) {
        if (s == null) return null;
        return s.replaceAll("\\s*·\\s*", "  ·  ");
    }
}

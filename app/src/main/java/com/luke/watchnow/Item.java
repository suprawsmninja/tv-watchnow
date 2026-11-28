package com.luke.watchnow;

/** One card: a Watch Next row from an app, or a title from TMDB / the Netflix Top 10. */
final class Item {
    String title;
    /** Second line on the card and in the hero, e.g. "S2 · E4" or "Movie · 2026". */
    String subtitle = "";
    String overview = "";
    /** Landscape art for the card (and the hero when there is no backdrop). https:// or content:// */
    String image;
    /** Full-screen hero art. */
    String backdrop;
    /** Portrait cover art, shown on a card until it is focused. */
    String poster;
    /** The streaming service it is on, null if unknown. */
    Services.Service service;
    /** Watch Next: the app's own package and intent. */
    String pkg;
    String intentUri;
    /** 0..1, or -1 when there is no progress to show. */
    float progress = -1f;
    /** Top 10 rank, 0 when not ranked. */
    int rank;
    /** For sorting / de-duplicating. */
    long time;
    double popularity;
    int tmdbId;
    boolean tv;
    /** Voice search: a web address the service's app opens straight at this title; null to open the app. */
    String link;
    /** Found through a person (an actor's known titles), not by its own title. */
    boolean viaPerson;
    /** The hero has only the app's small tile art: shown softened, never stretched sharp over the screen. */
    boolean softHero;
    /** Australian classification ("PG", "MA15+"), "" when there is none, null until looked up. */
    String cert;
    /** The "Surprise Me" tile at the end of Family Movie Night. */
    boolean shuffle;

    /** As Feed's cache and the Watch List keep it. */
    org.json.JSONObject toJson() throws org.json.JSONException {
        org.json.JSONObject o = new org.json.JSONObject().put("title", title).put("subtitle", subtitle)
                .put("overview", overview).put("image", image).put("backdrop", backdrop).put("poster", poster == null ? "" : poster)
                .put("service", service == null ? "" : service.name).put("rank", rank)
                .put("tmdbId", tmdbId).put("tv", tv).put("link", link == null ? "" : link);
        if (cert != null) o.put("cert", cert);
        return o;
    }

    static Item fromJson(org.json.JSONObject x) {
        Item it = new Item();
        it.title = x.optString("title");
        it.subtitle = x.optString("subtitle");
        it.overview = x.optString("overview");
        it.image = x.optString("image");
        it.backdrop = x.optString("backdrop");
        it.poster = x.optString("poster", "");
        if (it.poster.isEmpty()) it.poster = null;
        it.service = Services.byName(x.optString("service"));
        it.rank = x.optInt("rank");
        it.tmdbId = x.optInt("tmdbId");
        it.tv = x.optBoolean("tv");
        it.link = x.optString("link", "");
        if (it.link.isEmpty()) it.link = null;
        if (x.has("cert")) it.cert = x.optString("cert");
        return it;
    }

    String key() {
        if (shuffle) return "shuffle";
        if (tmdbId != 0) return (tv ? "tv:" : "movie:") + tmdbId;
        return (pkg == null ? "" : pkg) + "|" + title;
    }
}

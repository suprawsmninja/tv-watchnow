package com.luke.watchnow;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Builds the rows below the hero. The TMDB and Netflix rows are cached on disk and rebuilt at most every
 * few hours; Continue watching is read fresh every time, as it is local and cheap.
 */
final class Feed {
    static final String TAG = "WatchNow";
    private static final long MAX_AGE_MS = 6L * 60 * 60 * 1000;
    private static final String NETFLIX_TOP10 = "https://www.netflix.com/tudum/top10/data/all-weeks-countries.tsv";

    static final class Row {
        final String title;
        final List<Item> items;
        final boolean ranked;

        Row(String title, List<Item> items, boolean ranked) {
            this.title = title;
            this.items = items;
            this.ranked = ranked;
        }
    }

    private Feed() {}

    static Row continueWatching(Context ctx) {
        return new Row("Continue Watching", WatchNext.read(ctx), false);
    }

    static boolean cacheFresh(Context ctx) {
        File f = cacheFile(ctx);
        return f.exists() && System.currentTimeMillis() - f.lastModified() < MAX_AGE_MS;
    }

    /** The TMDB / Netflix rows from the network; saves them to the cache. Run off the main thread. */
    static List<Row> buildOnline(Context ctx, Tmdb tmdb) {
        List<Row> rows = new ArrayList<>();
        if (!tmdb.hasKey()) return rows;
        try {
            tmdb.loadProviders();
        } catch (IOException | JSONException e) {
            Log.w(TAG, "TMDB providers failed", e);
            return rows;
        }
        List<Services.Service> subs = Services.usable(false);
        List<Services.Service> all = Services.usable(true);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            // Top 10: what people are watching this week, kept to what's streaming here (not the catalogue's all-time
            // popular, which is mostly old). Topped up from the catalogue only if the week has too few here.
            Future<List<Item>> topTv = pool.submit(() -> thisWeek(tmdb, subs, true));
            Future<List<Item>> topMovies = pool.submit(() -> thisWeek(tmdb, subs, false));
            Future<List<Item>> netflix = pool.submit(() -> netflixTop10(tmdb));
            Future<List<Item>> newMovies = pool.submit(() -> merged(tmdb, all, false, Map.of(
                    "sort_by", "popularity.desc", "primary_release_date.gte", Tmdb.daysAgo(120),
                    "primary_release_date.lte", Tmdb.daysAgo(0), "vote_count.gte", "10")));
            Future<List<Item>> newTv = pool.submit(() -> merged(tmdb, all, true, Map.of(
                    "sort_by", "popularity.desc", "air_date.gte", Tmdb.daysAgo(30), "air_date.lte", Tmdb.daysAgo(-7),
                    "first_air_date.gte", Tmdb.daysAgo(365))));
            // Family Movie Night: kids' films fine for an eight-year-old (G and PG only), half from the last three
            // years and half well-loved classics from 1980 on, plus films like the ones the family gave a thumbs-up.
            String threeYearsAgo = Tmdb.daysAgo(3 * 365);
            Future<List<Item>> familyNew = pool.submit(() -> merged(tmdb, all, false, Map.of(
                    "sort_by", "popularity.desc", "certification_country", "AU", "certification.lte", "PG",
                    "with_genres", "10751|16", "primary_release_date.gte", threeYearsAgo, "vote_count.gte", "30")));
            Future<List<Item>> familyClassic = pool.submit(() -> merged(tmdb, all, false, Map.of(
                    "sort_by", "vote_count.desc", "certification_country", "AU", "certification.lte", "PG",
                    "with_genres", "10751", "primary_release_date.gte", "1980-01-01",
                    "primary_release_date.lte", threeYearsAgo, "vote_average.gte", "7", "vote_count.gte", "500")));
            Future<List<Item>> familyLiked = pool.submit(() -> {
                List<Item> out = new ArrayList<>();
                for (int id : first(new Ratings(ctx).likedMovies(), 5)) {
                    try {
                        out.addAll(tmdb.familyRecommendations(id, all, 3));
                    } catch (IOException | JSONException e) {
                        Log.w(TAG, "recommendations for " + id + " failed", e);
                    }
                }
                return out;
            });

            // Each row on its own: one feed timing out must not take the rows after it down with it.
            add(rows, "Top 10 Shows This Week", rank(safe(topTv), 10), true);
            add(rows, "Top 10 Movies This Week", rank(safe(topMovies), 10), true);
            add(rows, "Top 10 on Netflix in Australia", safe(netflix), true);
            List<Item> fresh = new ArrayList<>(safe(newTv));
            fresh.addAll(safe(newMovies));
            sortByPopularity(fresh);
            add(rows, "New on Your Services", first(dedupe(fresh), 20), false);
            add(rows, "Family Movie Night", familyMix(ctx, safe(familyLiked), safe(familyNew), safe(familyClassic)), false);
        } catch (Exception e) {
            Log.w(TAG, "building rows failed", e);
        } finally {
            pool.shutdownNow();
        }
        keepMissing(rows, load(ctx));
        // OK on any card opens the title itself where the app allows it. Small batches: one big Wikidata query
        // times out, and one slow batch shouldn't cost the others their links.
        List<Item> every = new ArrayList<>();
        for (Row r : rows) for (Item it : r.items) if (it.link == null && it.tmdbId != 0) every.add(it);
        int linked = 0;
        for (int i = 0; i < every.size(); i += 20) {
            List<Item> batch = every.subList(i, Math.min(every.size(), i + 20));
            try {
                Search.addLinks(batch);
            } catch (Exception e) {
                Log.w(TAG, "row links failed: " + e);
            }
            for (Item it : batch) if (it.link != null) linked++;
        }
        Log.i(TAG, "row links: " + linked + " of " + every.size());
        if (!rows.isEmpty()) save(ctx, rows);
        return rows;
    }

    private static List<Item> safe(Future<List<Item>> f) {
        try {
            return f.get(45, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            Log.w(TAG, "a row failed: " + e);
        }
        return new ArrayList<>();
    }

    /** A row that failed this time keeps its last good version, in its place, rather than vanishing. */
    private static void keepMissing(List<Row> rows, List<Row> cached) {
        for (int i = 0; i < cached.size(); i++) {
            Row old = cached.get(i);
            boolean have = false;
            for (Row r : rows) if (r.title.equals(old.title)) have = true;
            if (!have) rows.add(Math.min(i, rows.size()), old);
        }
    }

    /** Liked-alikes first, then new and classic in turn; nothing watched or turned down; 24 at most. */
    private static List<Item> familyMix(Context ctx, List<Item> liked, List<Item> fresh, List<Item> classic) {
        Ratings ratings = new Ratings(ctx);
        List<Item> out = new ArrayList<>(liked);
        for (int i = 0; i < Math.max(fresh.size(), classic.size()); i++) {
            if (i < fresh.size()) out.add(fresh.get(i));
            if (i < classic.size()) out.add(classic.get(i));
        }
        out.removeIf(ratings::hidden);
        return first(dedupe(out), 24);
    }

    /** Forces the next load to rebuild the online rows, after a thumbs-up changes what Family Movie Night offers. */
    static void invalidate(Context ctx) {
        //noinspection ResultOfMethodCallIgnored
        cacheFile(ctx).setLastModified(0);
    }

    private static void add(List<Row> rows, String title, List<Item> items, boolean ranked) {
        if (!items.isEmpty()) rows.add(new Row(title, items, ranked));
    }

    /** One discover call per service, merged by popularity, each title once. */
    /** This week's trending titles (first three pages, in order) that stream on one of these services. */
    private static List<Item> thisWeek(Tmdb tmdb, List<Services.Service> services, boolean tv) {
        List<Item> trending = new ArrayList<>();
        try {
            for (int page = 1; page <= 3; page++) trending.addAll(tmdb.trending(tv, page));
        } catch (IOException | JSONException e) {
            Log.w(TAG, "trending failed", e);
        }
        trending = dedupe(trending);
        ExecutorService lookups = Executors.newFixedThreadPool(8);
        List<Future<Services.Service>> on = new ArrayList<>();
        for (Item it : trending) on.add(lookups.submit(() -> tmdb.streamingOn(tv, it.tmdbId, services)));
        List<Item> out = new ArrayList<>();
        try {
            for (int i = 0; i < trending.size() && out.size() < 10; i++) {
                try {
                    Services.Service s = on.get(i).get(15, java.util.concurrent.TimeUnit.SECONDS);
                    if (s == null) continue;
                    trending.get(i).service = s;
                    out.add(trending.get(i));
                } catch (Exception e) {
                    Log.d(TAG, "providers failed for " + trending.get(i).title + ": " + e);
                }
            }
        } finally {
            lookups.shutdownNow();
        }
        if (out.size() < 10) {
            Set<String> have = new HashSet<>();
            for (Item it : out) have.add(it.key());
            for (Item it : merged(tmdb, services, tv, Map.of("sort_by", "popularity.desc"))) {
                if (out.size() >= 10) break;
                if (have.add(it.key())) out.add(it);
            }
        }
        Log.i(TAG, "top 10 " + (tv ? "shows" : "movies") + " this week: " + out.size() + " (" + trending.size() + " trending): " + titles(out));
        return out;
    }

    private static String titles(List<Item> items) {
        StringBuilder b = new StringBuilder();
        for (Item it : items) b.append(b.length() > 0 ? ", " : "").append(it.title);
        return b.toString();
    }

    private static List<Item> merged(Tmdb tmdb, List<Services.Service> services, boolean tv, Map<String, String> params) {
        List<Item> all = new ArrayList<>();
        for (Services.Service s : services) {
            try {
                all.addAll(tmdb.discover(tv, s, params));
            } catch (IOException | JSONException e) {
                Log.w(TAG, "discover " + s.name + " failed", e);
            }
        }
        sortByPopularity(all);
        return dedupe(all);
    }

    /** This week's Netflix Top 10 TV in Australia. The file is sorted by country, newest week first, so only its start is read. */
    static List<Item> netflixTop10(Tmdb tmdb) {
        String[] titles = new String[11];
        String[] week = {null};
        try {
            Http.lines(NETFLIX_TOP10, line -> {
                String[] f = line.split("\t", -1);
                if (f.length < 7 || f[0].equals("country_name")) return true;
                // Sorted by country, then newest week first: skip to Australia, stop when its block or week ends.
                if (!f[1].equals("AU")) return week[0] == null;
                if (week[0] == null) week[0] = f[2];
                if (!f[2].equals(week[0])) return false;
                if (f[3].startsWith("TV")) {
                    try {
                        int rank = Integer.parseInt(f[4]);
                        if (rank >= 1 && rank <= 10) titles[rank] = f[5];
                    } catch (NumberFormatException ignored) {
                    }
                }
                return true;
            });
        } catch (IOException e) {
            Log.w(TAG, "Netflix Top 10 failed", e);
        }
        List<Item> out = new ArrayList<>();
        Services.Service netflixService = Services.byName("Netflix");
        for (int rank = 1; rank <= 10; rank++) {
            if (titles[rank] == null) continue;
            try {
                Item it = tmdb.search(titles[rank], true);
                if (it == null) continue;
                it.rank = rank;
                it.service = netflixService;
                out.add(it);
            } catch (IOException | JSONException e) {
                Log.w(TAG, "search failed: " + titles[rank], e);
            }
        }
        Log.i(TAG, "Netflix AU Top 10 week " + week[0] + ": " + out.size() + " titles");
        return out;
    }

    private static List<Item> rank(List<Item> items, int n) {
        List<Item> out = first(items, n);
        for (int i = 0; i < out.size(); i++) out.get(i).rank = i + 1;
        return out;
    }

    private static void sortByPopularity(List<Item> items) {
        Collections.sort(items, (a, b) -> Double.compare(b.popularity, a.popularity));
    }

    private static List<Item> dedupe(List<Item> items) {
        Set<String> seen = new HashSet<>();
        List<Item> out = new ArrayList<>();
        for (Item it : items) if (seen.add(it.key())) out.add(it);
        return out;
    }

    private static <T> List<T> first(List<T> items, int n) {
        return new ArrayList<>(items.subList(0, Math.min(n, items.size())));
    }

    // ---- cache ----------------------------------------------------------------------------------

    private static File cacheFile(Context ctx) {
        return new File(ctx.getFilesDir(), "rows-v6.json");
    }

    private static void save(Context ctx, List<Row> rows) {
        try {
            JSONArray arr = new JSONArray();
            for (Row r : rows) {
                JSONObject o = new JSONObject().put("title", r.title).put("ranked", r.ranked);
                JSONArray items = new JSONArray();
                for (Item it : r.items) {
                    items.put(new JSONObject().put("title", it.title).put("subtitle", it.subtitle)
                            .put("overview", it.overview).put("image", it.image).put("backdrop", it.backdrop).put("poster", it.poster == null ? "" : it.poster)
                            .put("service", it.service == null ? "" : it.service.name).put("rank", it.rank)
                            .put("tmdbId", it.tmdbId).put("tv", it.tv).put("link", it.link == null ? "" : it.link));
                }
                arr.put(o.put("items", items));
            }
            File tmp = new File(ctx.getFilesDir(), "rows-v6.json.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(cacheFile(ctx))) Log.w(TAG, "cache rename failed");
        } catch (IOException | JSONException e) {
            Log.w(TAG, "cache save failed", e);
        }
    }

    static List<Row> load(Context ctx) {
        List<Row> rows = new ArrayList<>();
        File f = cacheFile(ctx);
        if (!f.exists()) return rows;
        try {
            JSONArray arr = new JSONArray(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                JSONArray items = o.getJSONArray("items");
                List<Item> list = new ArrayList<>();
                for (int j = 0; j < items.length(); j++) {
                    JSONObject x = items.getJSONObject(j);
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
                    list.add(it);
                }
                rows.add(new Row(o.getString("title"), list, o.optBoolean("ranked")));
            }
        } catch (IOException | JSONException e) {
            Log.w(TAG, "cache load failed", e);
        }
        return rows;
    }
}

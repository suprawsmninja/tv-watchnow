package com.luke.watchnow;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Full-screen art for the launcher's shelf: for each service's app, the backdrops of what is popular on it in
 * Australia, downloaded here so the launcher (which has no network access) reads them through ShelfProvider.
 * Watch Now's own tile gets a mix of every service.
 */
final class ShelfArt {
    private static final String TAG = "WatchNow";
    /** Four hours, so a new episode that dropped this morning leads the shelf by the evening. */
    static final long MAX_AGE_MS = 4L * 60 * 60 * 1000;
    private static final int PER_APP = 8;
    private static final Object LOCK = new Object();
    private static volatile boolean running;
    /** The season the index was built for ("null" for none), read back with it. */
    private static volatile String builtSeason = "?";

    static final class Slide {
        final String title, file, service, logo, meta, pkg, link;
        /** The title's YouTube trailer key, which the launcher plays behind the header; "" for none. */
        String trailer = "";
        /** For adults (MA15+, R18+): its trailer is held back in the daytime. */
        boolean adult;
        /** A small line over the title ("New episode", "Friday movie night"); "" for none. */
        String kicker = "";
        /** One of the slides the shelf opens on (this moment's picks), rather than the everyday mix. */
        boolean lead;

        Slide(String title, String file, String service, String logo, String meta, String pkg, String link) {
            this.link = link == null || link.isEmpty() ? null : link;
            this.title = title;
            this.file = file;
            this.service = service;
            this.logo = logo;
            this.meta = meta;
            this.pkg = pkg;
        }
    }

    private ShelfArt() {}

    static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "shelf");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private static File index(Context ctx) {
        return new File(ctx.getFilesDir(), "shelf-v8.json");
    }

    static boolean stale(Context ctx) {
        File f = index(ctx);
        if (!f.exists()) return true;
        long age = System.currentTimeMillis() - f.lastModified();
        // Also stale once the day has turned, so the daily pick changes in the morning, and when a season starts or ends.
        if (age > MAX_AGE_MS || day(f.lastModified()) != day()) return true;
        if ("?".equals(builtSeason)) load(ctx);
        String season = Moments.season(Moments.now(ctx));
        return !String.valueOf(season).equals(builtSeason);
    }

    private static long day() {
        return day(System.currentTimeMillis());
    }

    private static long day(long millis) {
        return (millis + java.util.TimeZone.getDefault().getOffset(millis)) / (24L * 60 * 60 * 1000);
    }

    /** Makes the next query rebuild the art (testing a pretend time). */
    static void invalidate(Context ctx) {
        //noinspection ResultOfMethodCallIgnored
        index(ctx).setLastModified(0);
    }

    /** Starts a rebuild in the background unless one is running or the art is fresh. */
    static void refreshIfStale(Context ctx) {
        if (running || !stale(ctx)) return;
        Context app = ctx.getApplicationContext();
        new Thread(() -> refresh(app), "shelf-art").start();
    }

    static void refresh(Context ctx) {
        synchronized (LOCK) {
            if (running) return;
            running = true;
        }
        try {
            Tmdb tmdb = new Tmdb(BuildConfig.TMDB_KEY);
            if (!tmdb.hasKey()) return;
            Services.resolve(ctx);
            tmdb.loadProviders();
            JSONObject out = new JSONObject();
            List<List<Item>> perService = new ArrayList<>();
            Set<String> keep = new HashSet<>();
            for (Services.Service s : Services.usable(true)) {
                List<Item> items = new ArrayList<>();
                for (boolean tv : new boolean[]{true, false}) {
                    try {
                        // What is new: shows that started in the last two years and aired in the last three months,
                        // films from the last year. Long-running shows (SVU, The Rookie) otherwise top it for ever.
                        items.addAll(tmdb.discover(tv, s, tv
                                ? Map.of("sort_by", "popularity.desc", "vote_count.gte", "10", "air_date.gte", Tmdb.daysAgo(90),
                                        "first_air_date.gte", Tmdb.daysAgo(730),
                                        "without_genres", "10763,10764,10767")   // no news, reality or talk shows
                                : Map.of("sort_by", "popularity.desc", "vote_count.gte", "10", "primary_release_date.gte", Tmdb.daysAgo(365))));
                    } catch (IOException | JSONException e) {
                        Log.w(TAG, "shelf art " + s.name + " failed", e);
                    }
                }
                if (items.size() < PER_APP) {   // a small catalogue: fall back to what is popular and still airing
                    try {
                        items.addAll(tmdb.discover(true, s, Map.of("sort_by", "popularity.desc", "vote_count.gte", "30",
                                "air_date.gte", Tmdb.daysAgo(180), "without_genres", "10763,10764,10767")));
                    } catch (IOException | JSONException e) {
                        Log.w(TAG, "shelf art " + s.name + " fallback failed", e);
                    }
                }
                Collections.sort(items, (a, b) -> Double.compare(b.popularity, a.popularity));
                // A different handful of the top twenty each day, so the shelf doesn't show the same eight all week.
                if (items.size() > 20) items.subList(20, items.size()).clear();
                Collections.shuffle(items, new Random(day() * 31L + s.pkg.hashCode()));
                // Netflix publishes what Australia actually watched this week: that goes first.
                if ("Netflix".equals(s.name)) items.addAll(0, Feed.netflixTop10(tmdb));
                Set<String> seen = new HashSet<>();
                items.removeIf(it -> !seen.add(it.key()));
                List<Item> picked = new ArrayList<>();
                for (Item it : items) {
                    if (picked.size() >= PER_APP) break;
                    if (download(ctx, it) != null) picked.add(it);
                }
                if (picked.isEmpty()) continue;
                out.put(s.pkg, slides(ctx, tmdb, picked, keep));
                if (!s.fta) perService.add(picked);
            }
            // Watch Now's tile: the top two of each subscription in turn.
            List<Item> mix = new ArrayList<>();
            for (int i = 0; i < 2; i++) for (List<Item> list : perService) if (list.size() > i) mix.add(list.get(i));
            if (!mix.isEmpty()) out.put(ctx.getPackageName(), slides(ctx, tmdb, mix, keep));
            moments(ctx, tmdb, out, keep);
            File tmp = new File(ctx.getFilesDir(), "shelf-v8.json.tmp");
            try (FileOutputStream o = new FileOutputStream(tmp)) {
                o.write(out.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(index(ctx))) Log.w(TAG, "shelf index rename failed");
            File[] files = dir(ctx).listFiles();
            if (files != null) for (File f : files) if (!keep.contains(f.getName())) //noinspection ResultOfMethodCallIgnored
                f.delete();
            Log.i(TAG, "shelf art for " + out.length() + " apps");
        } catch (IOException | JSONException | RuntimeException e) {
            Log.w(TAG, "shelf art failed", e);
        } finally {
            running = false;
        }
    }

    private static JSONArray slides(Context ctx, Tmdb tmdb, List<Item> items, Set<String> keep) throws JSONException {
        return slides(ctx, tmdb, items, keep, "");
    }

    private static JSONArray slides(Context ctx, Tmdb tmdb, List<Item> items, Set<String> keep, String kicker) throws JSONException {
        JSONArray arr = new JSONArray();
        try {
            Search.addLinks(items);   // the launcher's Watch pill opens the title itself where the app allows it
        } catch (Exception e) {
            Log.w(TAG, "shelf links failed: " + e);
        }
        for (Item it : items) {
            String file = fileName(it);
            keep.add(file);
            String logo = logo(ctx, tmdb, it);
            if (logo != null) keep.add(logo);
            arr.put(new JSONObject().put("title", it.title).put("file", file)
                    .put("service", it.service == null ? "" : it.service.name)
                    .put("logo", logo == null ? "" : logo).put("meta", withCert(it))
                    .put("link", it.link == null ? "" : it.link).put("kicker", kicker)
                    .put("trailer", trailer(ctx, tmdb, it)).put("adult", adult(ctx, tmdb, it))
                    .put("pkg", it.service == null || it.service.pkg == null ? "" : it.service.pkg));
        }
        return arr;
    }

    /** Whether the title is for adults (Tmdb.adult), looked up once and remembered. */
    static boolean adult(Context ctx, Tmdb tmdb, Item it) {
        android.content.SharedPreferences cache = ctx.getSharedPreferences("adult", Context.MODE_PRIVATE);
        String key = it.key();
        if (cache.contains(key)) return cache.getBoolean(key, false);
        try {
            boolean adult = tmdb.adult(it.tv, it.tmdbId);
            cache.edit().putBoolean(key, adult).apply();
            return adult;
        } catch (IOException | JSONException e) {
            return false;
        }
    }

    /** Trailers for adults wait until evening: none from 5 am to 6 pm (Moments' morning and day). */
    static boolean adultTrailersNow(Context ctx) {
        return Moments.daypart(Moments.now(ctx)) == Moments.Daypart.NIGHT;
    }

    /** The title's trailer key, looked up once and remembered ("" when TMDB has none). */
    private static String trailer(Context ctx, Tmdb tmdb, Item it) {
        android.content.SharedPreferences cache = ctx.getSharedPreferences("trailers-v2", Context.MODE_PRIVATE);
        String key = it.key();
        if (cache.contains(key)) return cache.getString(key, "");
        try {
            String found = tmdb.trailerKey(it.tv, it.tmdbId);
            cache.edit().putString(key, found == null ? "" : found).apply();
            return found == null ? "" : found;
        } catch (IOException | JSONException e) {
            return "";
        }
    }

    /** The title's logo (a transparent PNG, as Disney+ shows over its art), kept on disk; null when TMDB has none. */
    private static String logo(Context ctx, Tmdb tmdb, Item it) {
        String name = "logo_" + (it.tv ? "tv" : "movie") + "_" + it.tmdbId + ".png";
        File f = new File(dir(ctx), name);
        if (f.exists() && f.length() > 0) return name;
        try {
            String url = tmdb.logo(it.tv, it.tmdbId);
            if (url == null) return null;
            HttpURLConnection c = Http.open(url);
            File tmp = new File(dir(ctx), name + ".part");
            try (InputStream in = c.getInputStream(); FileOutputStream o = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            } finally {
                c.disconnect();
            }
            return tmp.renameTo(f) ? name : null;
        } catch (IOException | JSONException e) {
            Log.d(TAG, "logo failed: " + it.title + ": " + e);
            return null;
        }
    }

    private static String fileName(Item it) {
        return (it.tv ? "tv" : "movie") + "_" + it.tmdbId + ".jpg";
    }

    /** The backdrop at 1280 wide, kept on disk; null when it could not be fetched. */
    private static File download(Context ctx, Item it) {
        File f = new File(dir(ctx), fileName(it));
        if (f.exists() && f.length() > 0) return f;
        if (it.backdrop == null) return null;
        try {
            HttpURLConnection c = Http.open(it.backdrop);
            File tmp = new File(dir(ctx), f.getName() + ".part");
            try (InputStream in = c.getInputStream(); FileOutputStream o = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            } finally {
                c.disconnect();
            }
            return tmp.renameTo(f) ? f : null;
        } catch (IOException e) {
            Log.d(TAG, "backdrop failed: " + it.title + ": " + e);
            return null;
        }
    }

    /**
     * The shelf for one app. Watch Now's own tile opens on the moment's picks: a new episode of something being
     * watched, Friday movie night, the season's films, kids' picks in the morning and films at night, then the
     * everyday mix. A service's own tile opens on a new episode it has, then its usual art.
     */
    static List<Slide> read(Context ctx, String pkg) {
        List<Slide> out = new ArrayList<>();
        JSONObject o = load(ctx);
        if (o == null) return out;
        Calendar now = Moments.now(ctx);
        boolean home = pkg.equals(ctx.getPackageName());
        for (Slide s : list(o, "_upnext")) if (home || pkg.equals(s.pkg)) out.add(s);
        if (home) {
            boolean movieNight = Moments.movieNight(now);
            if (movieNight) out.addAll(list(o, "_movienight"));
            String season = Moments.season(now);
            if (season != null && season.equals(o.optString("_season_name"))) {
                List<Slide> festive = list(o, "_season");
                out.addAll(festive.subList(0, Math.min(movieNight ? 2 : 3, festive.size())));
            }
            if (!movieNight) {
                Moments.Daypart d = Moments.daypart(now);
                if (d == Moments.Daypart.MORNING) out.addAll(list(o, "_morning"));
                else if (d == Moments.Daypart.NIGHT) out.addAll(list(o, "_night"));
            }
        }
        for (Slide s : out) s.lead = true;
        out.addAll(list(o, pkg));
        Set<String> seen = new HashSet<>();
        out.removeIf(s -> !seen.add(s.file));
        if (out.size() > 16) out.subList(16, out.size()).clear();
        return out;
    }

    private static JSONObject load(Context ctx) {
        File f = index(ctx);
        if (!f.exists()) return null;
        try {
            JSONObject o = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            builtSeason = o.optString("_built_season", "null");
            return o;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "shelf index unreadable", e);
            return null;
        }
    }

    private static List<Slide> list(JSONObject o, String key) {
        List<Slide> out = new ArrayList<>();
        JSONArray arr = o.optJSONArray(key);
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s == null) continue;
            Slide slide = new Slide(s.optString("title"), s.optString("file"), s.optString("service"),
                    s.optString("logo"), s.optString("meta"), s.optString("pkg"), s.optString("link"));
            slide.kicker = s.optString("kicker");
            slide.trailer = s.optString("trailer");
            slide.adult = s.optBoolean("adult");
            out.add(slide);
        }
        return out;
    }

    // ---- the moment's picks ---------------------------------------------------------------------

    /** Builds the pools the shelf leads with at different times; each is skipped quietly if its lookups fail. */
    private static void moments(Context ctx, Tmdb tmdb, JSONObject out, Set<String> keep) throws JSONException {
        String season = Moments.season(Moments.now(ctx));
        out.put("_built_season", String.valueOf(season));
        builtSeason = String.valueOf(season);
        try {
            List<Item> next = upNext(ctx, tmdb);
            if (!next.isEmpty()) out.put("_upnext", slides(ctx, tmdb, next, keep, "New episode"));
            Log.i(TAG, "shelf up next: " + next.size());
        } catch (Exception e) {
            Log.w(TAG, "shelf up next failed: " + e);
        }
        List<Services.Service> all = Services.usable(true), subs = Services.usable(false);
        String threeYears = Tmdb.daysAgo(3 * 365), twoYears = Tmdb.daysAgo(2 * 365);
        // Kids' shows and family films for the morning. Kids only for shows: "Animation" alone brings in Family Guy.
        List<Item> morning = pool(ctx, tmdb, all, List.of(
                new Query(true, Map.of("sort_by", "popularity.desc", "with_genres", "10762", "vote_count.gte", "10",
                        "air_date.gte", Tmdb.daysAgo(730), "without_genres", "10763,10764,10767")),
                new Query(false, Map.of("sort_by", "popularity.desc", "certification_country", "AU", "certification.lte", "PG",
                        "with_genres", "10751|16", "primary_release_date.gte", Tmdb.daysAgo(5 * 365), "vote_count.gte", "30"))), 1);
        if (!morning.isEmpty()) out.put("_morning", slides(ctx, tmdb, morning, keep));
        // Films at night: well-liked recent ones, not the kids' ones.
        List<Item> night = pool(ctx, tmdb, subs.isEmpty() ? all : subs, List.of(
                new Query(false, Map.of("sort_by", "popularity.desc", "primary_release_date.gte", twoYears,
                        "vote_count.gte", "150", "vote_average.gte", "6.5", "without_genres", "16,10751,99"))), 2);
        if (!night.isEmpty()) out.put("_night", slides(ctx, tmdb, night, keep));
        // Friday movie night: a film the whole family can watch, with its Australian rating up front.
        List<Item> family = pool(ctx, tmdb, all, List.of(
                new Query(false, Map.of("sort_by", "popularity.desc", "certification_country", "AU", "certification.lte", "PG",
                        "with_genres", "10751|16", "primary_release_date.gte", threeYears, "vote_count.gte", "30")),
                new Query(false, Map.of("sort_by", "vote_count.desc", "certification_country", "AU", "certification.lte", "PG",
                        "with_genres", "10751", "primary_release_date.gte", "1980-01-01", "vote_average.gte", "7",
                        "vote_count.gte", "500"))), 3);
        Ratings ratings = new Ratings(ctx);
        family.removeIf(ratings::hidden);
        rate(tmdb, family);
        if (!family.isEmpty()) out.put("_movienight", slides(ctx, tmdb, family, keep, "Friday movie night"));
        if (season != null) {
            List<Item> festive = seasonal(ctx, tmdb, all, season);
            if (!festive.isEmpty()) {
                out.put("_season_name", season);
                out.put("_season", slides(ctx, tmdb, festive, keep, Moments.seasonKicker(season)));
            }
        }
    }

    /** The season's films on our services: kid-friendly, best-known first, a different few each day. */
    static List<Item> seasonal(Context ctx, Tmdb tmdb, List<Services.Service> services, String season) {
        try {
            String keyword = tmdb.keywordId(season);
            if (keyword == null) return new ArrayList<>();
            List<Item> items = pool(ctx, tmdb, services, List.of(new Query(false, Map.of("sort_by", "popularity.desc",
                    "with_keywords", keyword, "certification_country", "AU", "certification.lte", "PG",
                    "vote_count.gte", "50"))), 4);
            rate(tmdb, items);
            return items;
        } catch (Exception e) {
            Log.w(TAG, "seasonal " + season + " failed: " + e);
            return new ArrayList<>();
        }
    }

    /** Looks up each film's Australian rating (it.cert), for Friday movie night and the season's films. */
    static void rate(Tmdb tmdb, List<Item> items) {
        for (Item it : items) {
            try {
                if (it.cert == null) it.cert = tmdb.certification(it.tv, it.tmdbId);
            } catch (Exception e) {
                it.cert = "";
            }
        }
    }

    /** "2021 · PG · Family": the rating after the year, as the AU guide prints it. */
    static String withCert(Item it) {
        String sub = it.subtitle == null ? "" : it.subtitle;
        if (it.cert == null || it.cert.isEmpty()) return sub;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d{4})(\\s*·\\s*)?").matcher(sub);
        if (m.find()) return m.group(1) + " · " + it.cert + (sub.length() > m.end() ? " · " + sub.substring(m.end()) : "");
        return sub.isEmpty() ? it.cert : it.cert + " · " + sub;
    }

    private static final class Query {
        final boolean tv;
        final Map<String, String> params;

        Query(boolean tv, Map<String, String> params) {
            this.tv = tv;
            this.params = params;
        }
    }

    /** Up to PER_APP titles from these queries on these services: the top twenty, shuffled for the day. */
    private static List<Item> pool(Context ctx, Tmdb tmdb, List<Services.Service> services, List<Query> queries, int salt) {
        List<Item> items = new ArrayList<>();
        for (Services.Service s : services) {
            for (Query q : queries) {
                try {
                    items.addAll(tmdb.discover(q.tv, s, q.params));
                } catch (IOException | JSONException e) {
                    Log.w(TAG, "shelf pool " + s.name + " failed: " + e);
                }
            }
        }
        Collections.sort(items, (a, b) -> Double.compare(b.popularity, a.popularity));
        Set<String> seen = new HashSet<>();
        items.removeIf(it -> !seen.add(it.key()));
        if (items.size() > 20) items.subList(20, items.size()).clear();
        Collections.shuffle(items, new Random(day() * 131L + salt));
        List<Item> picked = new ArrayList<>();
        for (Item it : items) {
            if (picked.size() >= PER_APP) break;
            if (download(ctx, it) != null) picked.add(it);
        }
        return picked;
    }

    /**
     * New episodes of shows in Continue Watching: the show's latest episode aired in the last week, after it was
     * last watched here. The show's TMDB id is found by its exact name once and remembered.
     */
    private static List<Item> upNext(Context ctx, Tmdb tmdb) throws IOException, JSONException {
        List<Item> out = new ArrayList<>();
        android.content.SharedPreferences ids = ctx.getSharedPreferences("tv_ids", Context.MODE_PRIVATE);
        String today = Tmdb.daysAgo(0), weekAgo = Tmdb.daysAgo(7);
        int looked = 0;
        for (Item w : WatchNext.read(ctx)) {
            if (out.size() >= 3 || looked >= 10) break;
            if (w.service == null || w.service.pkg == null || w.title == null) continue;
            // A film in Continue Watching has no episodes; a show's row says S2 · E4, or nothing at all.
            if (!w.subtitle.isEmpty() && !w.subtitle.matches("^S\\d.*") && !w.subtitle.equals("New")) continue;
            looked++;
            int id = ids.getInt(w.title, -1);
            if (id < 0) {
                id = tmdb.tvIdByName(w.title);
                ids.edit().putInt(w.title, id).apply();
            }
            if (id == 0) continue;
            Tmdb.Show show = tmdb.show(id);
            Log.d(TAG, "up next? " + w.title + " (" + w.subtitle + ") latest S" + show.season + "E" + show.episode
                    + " aired " + show.lastAirDate);
            if (show.item == null || show.lastAirDate.length() != 10) continue;
            if (show.lastAirDate.compareTo(weekAgo) < 0 || show.lastAirDate.compareTo(today) > 0) continue;
            // Watched since it came out (a day's grace for US air dates landing here the next morning): not new.
            long aired = java.time.LocalDate.parse(show.lastAirDate).atStartOfDay(java.time.ZoneId.systemDefault())
                    .toInstant().toEpochMilli();
            if (w.time > aired + 24L * 60 * 60 * 1000) continue;
            Item it = show.item;
            it.service = w.service;
            it.subtitle = "S" + show.season + " E" + show.episode;
            if (download(ctx, it) != null) out.add(it);
        }
        return out;
    }
}

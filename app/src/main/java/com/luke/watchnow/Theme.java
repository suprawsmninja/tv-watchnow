package com.luke.watchnow;

import android.util.Log;

import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * "Christmas movies", "action films", "funny kids shows": a search for a kind of thing rather than a title. The words
 * become TMDB genres and, for anything else left over ("christmas", "dinosaurs"), a keyword; then the most popular
 * matches streaming on the household's services.
 */
final class Theme {
    private static final String TAG = "WatchNow";
    private static final int MAX = 20;

    private Theme() {}

    /** Words that say nothing about the theme, including the recogniser's usual slips ("section" for "selection"). */
    private static final Set<String> FILLER = new HashSet<>(java.util.Arrays.asList(
            "a", "an", "the", "some", "any", "good", "best", "great", "top", "new", "latest", "popular", "old", "classic",
            "classics", "of", "for", "to", "on", "with", "about", "and", "me", "us", "i", "we", "want", "watch",
            "show", "find", "play", "search", "selection", "section", "collection", "list", "lists", "please",
            "something", "stuff", "things", "ones", "type", "kind", "genre", "category", "themed", "theme",
            "rated", "rating", "classification", "or", "and", "from", "in", "era", "decade", "made", "released"));

    private static final String[] DECADE_WORDS = {"twenties", "thirties", "forties", "fifties", "sixties", "seventies",
            "eighties", "nineties"};

    /**
     * A decade or a year: "80s", "1980s", "eighties" → {1980, 1989}; "1994" → {1994, 1994}. A bare round year
     * ("1980") is a decade: it's how the recogniser writes "80s" ("1980 PG movies"). Null when the word is neither.
     */
    static int[] years(String w) {
        for (int i = 0; i < DECADE_WORDS.length; i++) if (w.equals(DECADE_WORDS[i])) return new int[]{1920 + 10 * i, 1929 + 10 * i};
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^'?(\\d0)'?s$").matcher(w);
        if (m.find()) {
            int d = Integer.parseInt(m.group(1));
            int start = d >= 30 ? 1900 + d : 2000 + d;
            return new int[]{start, start + 9};
        }
        m = java.util.regex.Pattern.compile("^((?:19|20)\\d\\d)('?s)?$").matcher(w);
        if (m.find()) {
            int y = Integer.parseInt(m.group(1));
            if (m.group(2) != null || y % 10 == 0) return new int[]{y - y % 10, y - y % 10 + 9};
            return new int[]{y, y};
        }
        return null;
    }

    /** Spoken classifications, as the recogniser writes them, to the AU label TMDB uses. */
    private static final Map<String, String> CERTS = new LinkedHashMap<>();
    static {
        CERTS.put("g", "G");
        CERTS.put("pg", "PG");
        CERTS.put("m", "M");
        CERTS.put("ma15", "MA15+");
        CERTS.put("ma", "MA15+");
        CERTS.put("r18", "R18+");
    }
    /** "PG or under": everything up to that classification. */
    private static final Set<String> AT_MOST = new HashSet<>(java.util.Arrays.asList("under", "below", "lower", "less", "max", "maximum"));

    /** The recogniser's ways of writing "MA 15+" and "R 18+" as one word each. */
    private static String tidy(String q) {
        return q.toLowerCase(Locale.ROOT).replace("science fiction", "scifi").replace("rom com", "romcom")
                .replaceAll("\\bm\\.?\\s*a\\.?\\s*15\\s*\\+?", "ma15").replaceAll("\\br\\s*18\\s*\\+?", "r18")
                .replaceAll("\\bp\\.?\\s*g\\b\\.?", "pg")
                .replaceAll("[^a-z0-9' -]", " ").trim();
    }

    private static final Set<String> MOVIE_WORDS = new HashSet<>(java.util.Arrays.asList("movie", "movies", "film", "films", "flick", "flicks"));
    private static final Set<String> TV_WORDS = new HashSet<>(java.util.Arrays.asList("shows", "series", "tv", "television", "episodes"));

    /** word → {movie genre id, tv genre id}; 0 where TMDB has no such genre for that kind. */
    private static final Map<String, int[]> GENRES = new LinkedHashMap<>();
    static {
        g(new int[]{28, 10759}, "action");
        g(new int[]{12, 10759}, "adventure", "adventures");
        g(new int[]{16, 16}, "animated", "animation", "cartoon", "cartoons", "anime");
        g(new int[]{35, 35}, "comedy", "comedies", "funny", "comedic");
        g(new int[]{80, 80}, "crime", "heist");
        g(new int[]{99, 99}, "documentary", "documentaries", "doco", "docos", "docuseries");
        g(new int[]{18, 18}, "drama", "dramas");
        g(new int[]{10751, 10751}, "family", "kids", "kid", "children", "childrens", "children's", "kids'");
        g(new int[]{14, 10765}, "fantasy");
        g(new int[]{27, 0}, "horror", "scary", "spooky");
        g(new int[]{9648, 9648}, "mystery", "mysteries", "whodunit", "whodunnit");
        g(new int[]{10749, 0}, "romance", "romantic", "romcom", "romcoms", "rom-com", "rom-coms", "love");
        g(new int[]{878, 10765}, "scifi", "sci-fi", "science-fiction", "sf");
        g(new int[]{53, 0}, "thriller", "thrillers", "suspense");
        g(new int[]{10752, 10768}, "war");
        g(new int[]{37, 37}, "western", "westerns", "cowboy");
        g(new int[]{10402, 0}, "musical", "musicals", "music");
        g(new int[]{36, 0}, "history", "historical");
        g(new int[]{0, 10764}, "reality");
    }

    private static void g(int[] ids, String... words) {
        for (String w : words) GENRES.put(w, ids);
    }

    /**
     * Said like a kind of thing rather than a title: it ends in "movies", "films" or "shows", or it is only genre
     * words ("comedies", "scary kids"). A real title that happens to look like this still gets found: when the theme
     * finds nothing, the title search runs.
     */
    static boolean looksLike(String query) {
        String q = tidy(query);
        String[] words = q.split("\\s+");
        if (words.length == 0) return false;
        if (words.length == 1 && words[0].matches("\\d{4}")) return false;   // "1917", "2012": films first
        String last = words[words.length - 1];
        if (words.length > 1 && (MOVIE_WORDS.contains(last) || last.equals("shows") || last.equals("series"))) return true;
        for (String w : words) if (!GENRES.containsKey(w) && !FILLER.contains(w) && !CERTS.containsKey(w) && !AT_MOST.contains(w) && years(w) == null) return false;
        return true;
    }

    /** Results for a theme, or an empty list when the words aren't one. */
    static List<Item> run(Tmdb tmdb, String query) {
        String q = tidy(query);
        boolean movies = false, shows = false, atMost = false;
        String cert = null;
        int[] span = null;
        List<int[]> genres = new ArrayList<>();
        StringBuilder rest = new StringBuilder();
        for (String w : q.trim().split("\\s+")) {
            if (w.isEmpty() || FILLER.contains(w)) continue;
            if (MOVIE_WORDS.contains(w)) { movies = true; continue; }
            if (TV_WORDS.contains(w)) { shows = true; continue; }
            int[] ids = GENRES.get(w);
            if (ids != null) { genres.add(ids); continue; }
            if (CERTS.containsKey(w)) { cert = CERTS.get(w); continue; }
            if (AT_MOST.contains(w)) { atMost = true; continue; }
            int[] y = years(w);
            if (y != null) { span = y; continue; }
            rest.append(rest.length() > 0 ? " " : "").append(w);
        }
        // TMDB filters shows by genre and keyword but not by classification: a rating means films, unless shows were asked.
        if (!movies && !shows) { movies = true; shows = cert == null; }
        try {
            String keyword = null;
            if (rest.length() > 0) {
                keyword = tmdb.keywordId(singular(rest.toString()));
                if (keyword == null) keyword = tmdb.keywordId(rest.toString());
                if (keyword == null) return new ArrayList<>();   // words we can't place: not a theme
            }
            if (keyword == null && genres.isEmpty() && cert == null && span == null) return new ArrayList<>();
            List<Services.Service> services = Services.usable(true);
            ExecutorService pool = Executors.newFixedThreadPool(6);
            List<Future<List<Item>>> pages = new ArrayList<>();
            for (boolean tv : new boolean[]{false, true}) {
                if (tv ? !shows : !movies) continue;
                StringBuilder ids = new StringBuilder();
                boolean impossible = false;
                for (int[] gi : genres) {
                    int id = gi[tv ? 1 : 0];
                    if (id == 0) { impossible = true; break; }
                    if (ids.indexOf(String.valueOf(id)) < 0) ids.append(ids.length() > 0 ? "," : "").append(id);
                }
                if (impossible) continue;   // "horror shows": TMDB has no TV horror genre
                Map<String, String> p = new java.util.HashMap<>();
                p.put("sort_by", "popularity.desc");
                p.put("vote_count.gte", tv ? "20" : "50");
                if (ids.length() > 0) p.put("with_genres", ids.toString());
                if (keyword != null) p.put("with_keywords", keyword);
                if (span != null) {
                    String from = tv ? "first_air_date.gte" : "primary_release_date.gte";
                    String to = tv ? "first_air_date.lte" : "primary_release_date.lte";
                    p.put(from, span[0] + "-01-01");
                    p.put(to, span[1] + "-12-31");
                    p.put("sort_by", "vote_count.desc");   // an era's best-known, not whatever is trending from it
                }
                if (cert != null && !tv) {
                    p.put("certification_country", "AU");
                    p.put(atMost ? "certification.lte" : "certification", cert);
                }
                for (Services.Service s : services) {
                    boolean isTv = tv;
                    pages.add(pool.submit(() -> tmdb.discover(isTv, s, p)));
                }
            }
            List<Item> all = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (Future<List<Item>> f : pages) {
                try {
                    for (Item it : f.get(15, TimeUnit.SECONDS)) if (seen.add(it.key())) all.add(it);
                } catch (Exception e) {
                    Log.w(TAG, "theme page failed: " + e);
                }
            }
            pool.shutdownNow();
            all.sort((a, b) -> Double.compare(b.popularity, a.popularity));
            if (all.size() > MAX) all = new ArrayList<>(all.subList(0, MAX));
            Log.i(TAG, "theme \"" + query + "\": genres=" + genres.size() + " keyword=" + keyword + " cert=" + cert + (span != null ? " years=" + span[0] + "-" + span[1] : "") + " -> " + all.size());
            return all;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "theme search failed: " + e);
            return new ArrayList<>();
        }
    }

    private static String singular(String s) {
        if (s.endsWith("ies")) return s.substring(0, s.length() - 3) + "y";
        if (s.endsWith("s") && !s.endsWith("ss")) return s.substring(0, s.length() - 1);
        return s;
    }
}

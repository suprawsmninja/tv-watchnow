package com.luke.watchnow;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Voice search: what was said, looked up on TMDB, kept to what is streaming on this house's services in Australia.
 * Each result carries a link straight to the title in its app when Wikidata knows the title's id on that service.
 */
final class Search {
    private static final String TAG = "WatchNow";
    private static final String WIKIDATA = "https://query.wikidata.org/sparql";
    private static final int MAX_LOOKUPS = 14;

    private Search() {}

    /** Results in TMDB's order of relevance, one card per title, on the first of its services in Services.ALL. */
    static List<Item> run(Context ctx, Tmdb tmdb, String query) throws IOException, JSONException {
        return run(ctx, tmdb, query, true);
    }

    /**
     * linkNow false: the cards come back without their deep links, so they can be shown at once; the caller adds the
     * links afterwards (addLinks), which for twenty titles can take Wikidata ten seconds or more.
     */
    static List<Item> run(Context ctx, Tmdb tmdb, String query, boolean linkNow) throws IOException, JSONException {
        Services.resolve(ctx);
        if (Services.usable(true).isEmpty()) tmdb.loadProviders();
        List<Services.Service> services = Services.usable(true);
        // A kind of thing ("christmas movies", "comedies") rather than a title or a person: TMDB's genres and keywords.
        if (Theme.looksLike(query)) {
            List<Item> themed = Theme.run(tmdb, query);
            if (!themed.isEmpty()) return linkNow ? withLinks(themed, query) : themed;
        }
        List<Item> candidates = tmdb.searchMulti(query);
        // When some titles match what was said, the loose matches TMDB adds after them are noise.
        String q = query.toLowerCase(java.util.Locale.ROOT);
        boolean anyTitle = false;
        for (Item it : candidates) if (!it.viaPerson && it.title.toLowerCase(java.util.Locale.ROOT).contains(q)) anyTitle = true;
        // A person's name ("tom cruise") keeps their films; a title keeps only titles that match it.
        boolean person = !candidates.isEmpty() && candidates.get(0).viaPerson;
        if (anyTitle) candidates.removeIf(it -> person ? !it.viaPerson && !it.title.toLowerCase(java.util.Locale.ROOT).contains(q)
                : !it.title.toLowerCase(java.util.Locale.ROOT).contains(q));
        if (candidates.size() > MAX_LOOKUPS) candidates = new ArrayList<>(candidates.subList(0, MAX_LOOKUPS));
        // One provider lookup per title, all at once.
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(8, candidates.size())));
        List<Future<Services.Service>> lookups = new ArrayList<>();
        for (Item it : candidates) lookups.add(pool.submit(() -> tmdb.streamingOn(it.tv, it.tmdbId, services)));
        List<Item> found = new ArrayList<>();
        try {
            for (int i = 0; i < candidates.size(); i++) {
                try {
                    Services.Service s = lookups.get(i).get(15, TimeUnit.SECONDS);
                    if (s != null) {
                        candidates.get(i).service = s;
                        found.add(candidates.get(i));
                    }
                } catch (ExecutionException | TimeoutException e) {
                    Log.w(TAG, "providers failed for " + candidates.get(i).title + ": " + e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } finally {
            pool.shutdownNow();
        }
        if (found.isEmpty()) {
            // Nothing by that name: perhaps it was a kind of thing after all ("dinosaur films").
            List<Item> themed = Theme.run(tmdb, query);
            if (!themed.isEmpty()) return linkNow ? withLinks(themed, query) : themed;
        }
        return linkNow ? withLinks(found, query) : found;
    }

    private static List<Item> withLinks(List<Item> found, String query) {
        try {
            addLinks(found);
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Wikidata links failed: " + e);   // the cards still open the app
        }
        StringBuilder log = new StringBuilder();
        for (Item it : found) log.append(it.title).append(" @ ").append(it.service.name).append(" -> ").append(it.link).append("; ");
        Log.i(TAG, "search \"" + query + "\": " + log);
        return found;
    }

    /** Titles like this one that stream on the household's services, in TMDB's order of likeness, up to 20. */
    static List<Item> similar(Tmdb tmdb, boolean tv, int id) throws IOException, JSONException {
        List<Services.Service> services = Services.usable(true);
        if (services.isEmpty()) {
            tmdb.loadProviders();
            services = Services.usable(true);
        }
        List<Services.Service> on = services;
        List<Item> candidates = tmdb.recommendations(tv, id);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<Services.Service>> lookups = new ArrayList<>();
        for (Item it : candidates) lookups.add(pool.submit(() -> tmdb.streamingOn(it.tv, it.tmdbId, on)));
        List<Item> found = new ArrayList<>();
        try {
            for (int i = 0; i < candidates.size() && found.size() < 20; i++) {
                try {
                    Services.Service s = lookups.get(i).get(15, TimeUnit.SECONDS);
                    if (s == null) continue;
                    candidates.get(i).service = s;
                    found.add(candidates.get(i));
                } catch (ExecutionException | TimeoutException e) {
                    Log.w(TAG, "providers failed for " + candidates.get(i).title + ": " + e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } finally {
            pool.shutdownNow();
        }
        Log.i(TAG, "similar to " + (tv ? "tv " : "movie ") + id + ": " + found.size() + " of " + candidates.size());
        return found;
    }

    /** Wikidata properties holding each service's own id for a film or a show. */
    private static final String[][] IDS = {
            // service, movie property, series property
            {"Netflix", "P1874", "P1874"},
            {"Disney+", "P7595", "P7596"},
            {"Apple TV", "P9586", "P9751"},
            // Prime Video (P8055) and Max (P8298) are left out: Wikidata holds ASINs and old HBO Max URNs,
            // and the TV apps open their home screen for those, so their cards simply open the app.
    };

    static void addLinks(List<Item> items) throws IOException, JSONException {
        StringBuilder movies = new StringBuilder(), shows = new StringBuilder();
        for (Item it : items) {
            if (it.service == null || idProperty(it.service.name, it.tv) == null) continue;
            (it.tv ? shows : movies).append(" \"").append(it.tmdbId).append('"');
        }
        if (movies.length() == 0 && shows.length() == 0) return;
        StringBuilder props = new StringBuilder();
        for (String[] row : IDS) props.append(" wdt:").append(row[1]).append(" wdt:").append(row[2]);
        String q = "SELECT ?tmdb ?kind ?p ?v WHERE {"
                + " { VALUES ?tmdb {" + movies + " } ?item wdt:P4947 ?tmdb . BIND(\"movie\" AS ?kind) }"
                + " UNION { VALUES ?tmdb {" + shows + " } ?item wdt:P4983 ?tmdb . BIND(\"tv\" AS ?kind) }"
                + " VALUES ?p {" + props + " } ?item ?p ?v }";
        String url = Uri.parse(WIKIDATA).buildUpon().appendQueryParameter("query", q)
                .appendQueryParameter("format", "json").build().toString();
        String body;
        try {
            body = Http.text(url);
        } catch (IOException first) {   // the public endpoint is sometimes slow; one more go
            body = Http.text(url);
        }
        JSONArray rows = new JSONObject(body).getJSONObject("results").getJSONArray("bindings");
        Map<String, Map<String, String>> ids = new HashMap<>();   // "tv:123" -> property -> id
        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.getJSONObject(i);
            String key = r.getJSONObject("kind").getString("value") + ":" + r.getJSONObject("tmdb").getString("value");
            String prop = r.getJSONObject("p").getString("value");
            prop = prop.substring(prop.lastIndexOf('/') + 1);
            Map<String, String> m = ids.computeIfAbsent(key, k -> new LinkedHashMap<>());
            m.putIfAbsent(prop, r.getJSONObject("v").getString("value"));
        }
        for (Item it : items) {
            Map<String, String> m = ids.get((it.tv ? "tv:" : "movie:") + it.tmdbId);
            String prop = it.service == null ? null : idProperty(it.service.name, it.tv);
            String id = m == null || prop == null ? null : m.get(prop);
            if (id != null) it.link = link(it.service.name, it.tv, id);
        }
    }

    private static String idProperty(String service, boolean tv) {
        for (String[] row : IDS) if (row[0].equals(service)) return tv ? row[2] : row[1];
        return null;
    }

    /** The web address each app answers for one title. */
    static String link(String service, boolean tv, String id) {
        String e = Uri.encode(id);
        switch (service) {
            case "Netflix": return "https://www.netflix.com/title/" + e;
            case "Disney+": return "https://www.disneyplus.com/" + (tv ? "series" : "movies") + "/-/" + e;
            case "Apple TV": return "https://tv.apple.com/au/" + (tv ? "show" : "movie") + "/" + e;
            default: return null;
        }
    }
}

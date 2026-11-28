package com.luke.watchnow;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The family's Watch List, shared by both TVs: Home Assistant's "Watch List" to-do list (todo.watch_list). Each entry's
 * name is the title, so it reads well in the HA app; its description is the TMDB key ("movie:2062"). A title typed in
 * on a phone has no key yet: the TV looks it up and writes the key back. Ticking an entry off in HA takes it off the
 * TVs. The cards themselves (art, service, link) are kept on the TV by key, so the row shows at once.
 */
final class WatchList {
    static final String ROW = "Watch List";
    private static final String TAG = "WatchNow";
    private static final String ENTITY = "todo.watch_list";
    private static final String KEY_PREFIX = "tmdb ";

    private static WatchList instance;

    static synchronized WatchList get(Context ctx) {
        if (instance == null) instance = new WatchList(ctx.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final SharedPreferences cards;
    /** One at a time, in order: an add then a quick remove must reach HA in that order. */
    private final ExecutorService writes = Executors.newSingleThreadExecutor();
    /** Newest first. */
    private volatile List<Item> current;

    private WatchList(Context app) {
        this.app = app;
        cards = app.getSharedPreferences("watchlist_cards", Context.MODE_PRIVATE);
        current = new ArrayList<>();
        for (String key : cards.getString("#order", "").split(",")) {
            Item it = card(key);
            if (it != null) current.add(it);
        }
    }

    /** Only TMDB titles: a Continue Watching tile is already on its own row. */
    static boolean fits(Item it) {
        return it.tmdbId != 0 && !it.shuffle;
    }

    List<Item> items() {
        return new ArrayList<>(current);
    }

    boolean contains(Item it) {
        for (Item x : current) if (x.key().equals(it.key())) return true;
        return false;
    }

    void add(Item it) {
        List<Item> list = without(it);
        list.add(0, it);
        keepCard(it);
        setCurrent(list);
        writes.execute(() -> {
            try {
                JSONObject d = new JSONObject().put("entity_id", ENTITY).put("item", it.title).put("description", describe(it));
                call("todo/add_item", d, false);
            } catch (Exception e) {
                Log.w(TAG, "watch list add failed: " + e);
            }
        });
    }

    /** watched: ticked off in HA, so it shows as done there; otherwise the entry goes. */
    void remove(Item it, boolean watched) {
        setCurrent(without(it));
        writes.execute(() -> {
            try {
                for (JSONObject e : entries()) {
                    if (!it.key().equals(keyOf(e))) continue;
                    JSONObject d = new JSONObject().put("entity_id", ENTITY).put("item", e.getString("uid"));
                    if (watched) call("todo/update_item", d.put("status", "completed"), false);
                    else call("todo/remove_item", d, false);
                }
            } catch (Exception e) {
                Log.w(TAG, "watch list remove failed: " + e);
            }
        });
    }

    /**
     * Reads the list from HA (on a worker thread), looking up anything typed in elsewhere. True when the row
     * changed.
     */
    boolean sync(Tmdb tmdb) {
        if (BuildConfig.HA_URL.isEmpty() || BuildConfig.HA_TOKEN.isEmpty()) return false;
        try {
            List<Item> list = new ArrayList<>();
            for (JSONObject e : entries()) {
                String key = keyOf(e);
                Item it = key == null ? null : card(key);
                if (it == null) {
                    it = lookUp(tmdb, e.optString("summary"), key);
                    if (it == null) continue;
                    keepCard(it);
                    if (key == null) {
                        // Typed on a phone: remember which title it turned out to be.
                        call("todo/update_item", new JSONObject().put("entity_id", ENTITY).put("item", e.getString("uid"))
                                .put("description", describe(it)), false);
                    }
                }
                list.add(0, it);   // HA keeps them oldest first
            }
            List<Item> before = current;
            boolean changed = before.size() != list.size();
            for (int i = 0; !changed && i < list.size(); i++) changed = !list.get(i).key().equals(before.get(i).key());
            if (changed) setCurrent(list);
            return changed;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "watch list sync failed: " + e);
            return false;
        }
    }

    // ---- HA ----------------------------------------------------------------------------------------

    /** The entries still to watch. */
    private List<JSONObject> entries() throws IOException, JSONException {
        JSONObject r = call("todo/get_items", new JSONObject().put("entity_id", ENTITY).put("status", "needs_action"), true);
        JSONArray items = r.getJSONObject("service_response").getJSONObject(ENTITY).getJSONArray("items");
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) out.add(items.getJSONObject(i));
        return out;
    }

    /** "On Netflix · 2007 · tmdb movie:2062": readable in the HA app, and the key for the TVs at the end. */
    private static String describe(Item it) {
        StringBuilder d = new StringBuilder();
        if (it.service != null) d.append("On ").append(it.service.name).append(" · ");
        return d.append(KEY_PREFIX).append(it.key()).toString();
    }

    private static String keyOf(JSONObject entry) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(KEY_PREFIX + "((?:movie|tv):\\d+)").matcher(entry.optString("description", ""));
        return m.find() ? m.group(1) : null;
    }

    private static JSONObject call(String service, JSONObject body, boolean response) throws IOException, JSONException {
        HttpURLConnection c = (HttpURLConnection) new URL(BuildConfig.HA_URL + "/api/services/" + service
                + (response ? "?return_response" : "")).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(10000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Authorization", "Bearer " + BuildConfig.HA_TOKEN);
        c.setRequestProperty("Content-Type", "application/json");
        try {
            try (OutputStream out = c.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code / 100 != 2) throw new IOException("HA " + service + ": HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                String text = new String(Http.bytes(in), StandardCharsets.UTF_8).trim();
                return text.startsWith("{") ? new JSONObject(text) : new JSONObject();
            }
        } finally {
            c.disconnect();
        }
    }

    // ---- cards -------------------------------------------------------------------------------------

    /** What an entry is: by its key when it has one, else by its name, on the household's services. */
    private Item lookUp(Tmdb tmdb, String title, String key) {
        if (title == null || title.trim().isEmpty() || !tmdb.hasKey()) return null;
        try {
            List<Item> found = Search.run(app, tmdb, title.trim(), true);
            for (Item it : found) if (key != null && it.key().equals(key)) return it;
            if (key == null) for (Item it : found) if (!it.viaPerson) return it;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "watch list lookup failed for " + title + ": " + e);
        }
        Log.i(TAG, "watch list: nothing streaming for \"" + title + "\"");
        return null;
    }

    private Item card(String key) {
        String raw = cards.getString(key, null);
        if (raw == null) return null;
        try {
            Item it = Item.fromJson(new JSONObject(raw));
            it.rank = 0;
            return it;
        } catch (JSONException e) {
            return null;
        }
    }

    private void keepCard(Item it) {
        try {
            cards.edit().putString(it.key(), it.toJson().toString()).apply();
        } catch (JSONException e) {
            Log.w(TAG, "watch list card not kept: " + e);
        }
    }

    private List<Item> without(Item gone) {
        List<Item> list = new ArrayList<>();
        for (Item x : current) if (!x.key().equals(gone.key())) list.add(x);
        return list;
    }

    private void setCurrent(List<Item> list) {
        current = list;
        StringBuilder order = new StringBuilder();
        for (Item it : list) order.append(order.length() > 0 ? "," : "").append(it.key());
        cards.edit().putString("#order", order.toString()).apply();
    }
}

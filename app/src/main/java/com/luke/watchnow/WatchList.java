package com.luke.watchnow;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;

/**
 * Titles the family has saved from the hold-OK menu to watch later, newest first. Kept whole on the TV, so the row
 * shows straight away without asking TMDB again.
 */
final class WatchList {
    static final String ROW = "Watch List";
    private static final String PREFS = "watchlist";
    private final SharedPreferences prefs;

    WatchList(Context ctx) {
        prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Only TMDB titles: a Continue Watching tile is already on its own row. */
    static boolean fits(Item it) {
        return it.tmdbId != 0 && !it.shuffle;
    }

    boolean contains(Item it) {
        for (Item x : items()) if (x.key().equals(it.key())) return true;
        return false;
    }

    void add(Item it) {
        List<Item> list = items();
        for (int i = list.size() - 1; i >= 0; i--) if (list.get(i).key().equals(it.key())) list.remove(i);
        list.add(0, it);
        save(list);
    }

    void remove(Item it) {
        List<Item> list = items();
        for (int i = list.size() - 1; i >= 0; i--) if (list.get(i).key().equals(it.key())) list.remove(i);
        save(list);
    }

    List<Item> items() {
        List<Item> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString("items", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                Item it = Item.fromJson(arr.getJSONObject(i));
                it.rank = 0;
                out.add(it);
            }
        } catch (JSONException e) {
            Log.w(Feed.TAG, "watch list unreadable: " + e);
        }
        return out;
    }

    private void save(List<Item> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Item it : list) arr.put(it.toJson());
            prefs.edit().putString("items", arr.toString()).apply();
        } catch (JSONException e) {
            Log.w(Feed.TAG, "watch list not saved: " + e);
        }
    }
}

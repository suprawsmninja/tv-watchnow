package com.luke.watchnow;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.format.DateFormat;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.LinearSmoothScroller;
import androidx.recyclerview.widget.RecyclerView;

import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Watch Now: one screen in the style of the Apple TV app. The focused title fills the screen behind its name;
 * the rows below are Continue Watching (from the TV's Watch Next table) and TMDB / Netflix rows for the
 * services in the house, in Australia.
 */
public class MainActivity extends Activity implements RowsAdapter.Listener {
    private static final String TAG = "WatchNow";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private static final String FAMILY = "Family Movie Night";
    private Images images;
    private Ratings ratings;
    private WatchList watchList;
    /** What the rows were last built from, so the Watch List row can be rebuilt in place. */
    private Feed.Row lastCw;
    private List<Feed.Row> lastOnline;
    private Tmdb tmdb;
    private Trailer trailer;
    private RowsAdapter adapter;
    private RecyclerView rowsView;
    private ImageView heroA, heroB;
    private boolean heroAShown = true;
    private String heroUri;
    private android.widget.ImageView heroServiceLogo;
    private TextView heroService, heroTitle, heroSub, heroOverview, clock, status, statusHint;
    private View stateBox, spinner, stateButtons, searchAgain, browse;
    private int focusedRow = -1;
    private Item pendingHero;
    private boolean refreshing;
    /** Voice search (the VoiceSearch alias, or a "query" extra): this screen shows only the results. */
    private boolean searchMode;
    private String searchQuery;
    /** The results row's heading: “x” on your services, or More Like X. */
    private String resultsRow;
    private static final int LISTEN = 1;

    private final Runnable showPendingHero = () -> {
        if (pendingHero != null) showHero(pendingHero);
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            clock.setText(DateFormat.getTimeFormat(MainActivity.this).format(new java.util.Date()));
            main.postDelayed(this, 30_000);
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        heroA = findViewById(R.id.heroA);
        heroB = findViewById(R.id.heroB);
        heroService = findViewById(R.id.heroService);
        heroServiceLogo = findViewById(R.id.heroServiceLogo);
        // Every wordmark in white, as Disney+ shows its brands: Apple TV's is black and would vanish over dark art.
        heroServiceLogo.setColorFilter(0xFFFFFFFF, android.graphics.PorterDuff.Mode.SRC_IN);
        heroTitle = findViewById(R.id.heroTitle);
        heroSub = findViewById(R.id.heroSub);
        heroOverview = findViewById(R.id.heroOverview);
        clock = findViewById(R.id.clock);
        status = findViewById(R.id.status);
        statusHint = findViewById(R.id.statusHint);
        stateBox = findViewById(R.id.stateBox);
        spinner = findViewById(R.id.spinner);
        stateButtons = findViewById(R.id.stateButtons);
        searchAgain = findViewById(R.id.searchAgain);
        browse = findViewById(R.id.browse);
        searchAgain.setOnClickListener(v -> searchAgain());
        browse.setOnClickListener(v -> {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            if (this instanceof SearchActivity) finish();
        });
        rowsView = findViewById(R.id.rows);

        images = new Images(this);
        ratings = new Ratings(this);
        watchList = WatchList.get(this);
        tmdb = new Tmdb(BuildConfig.TMDB_KEY);
        adapter = new RowsAdapter(this, images, this);
        trailer = new Trailer(this, tmdb);
        adapter.trailer = trailer;
        rowsView.setLayoutManager(new RowsLayoutManager(this));
        rowsView.setItemAnimator(null);
        rowsView.setAdapter(adapter);
        rowsView.setClipChildren(false);

        handleSearchIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent in) {
        super.onNewIntent(in);
        setIntent(in);
        handleSearchIntent(in);
    }

    /** The mic button opens the VoiceSearch alias; a "query" extra searches straight away. */
    private void handleSearchIntent(Intent in) {
        if (in.hasExtra("pretend_now")) {
            // Testing Friday movie night or Christmas: act as if it were then, for half an hour.
            Moments.pretend(this, in.getStringExtra("pretend_now"));
            Feed.invalidate(this);
            ShelfArt.invalidate(this);
            ShelfArt.refreshIfStale(this);
        }
        String query = in.getStringExtra("query");
        int similarId = in.getIntExtra("similar_id", 0);
        if (similarId > 0) {
            searchMode = true;
            runSimilar(similarId, in.getBooleanExtra("similar_tv", false), in.getStringExtra("similar_title"));
            return;
        }
        Log.i(TAG, "intent " + in.getComponent() + " query=" + query);
        boolean voice = in.getComponent() != null && in.getComponent().getClassName().endsWith(".VoiceSearch");
        if (query == null && !voice) {
            // Opened from the dock: leave any earlier search behind and show the rows again.
            if (searchMode) {
                searchMode = false;
                searchQuery = null;
                hideState();
                adapter.setRows(new ArrayList<>());
                heroUri = null;
                pendingHero = null;
                focusedRow = -1;
                load();
            }
            return;
        }
        searchMode = true;
        if (query != null) runSearch(query);
        else listen();
    }

    // ---- voice search ---------------------------------------------------------------------------

    /**
     * Search Again. With VoiceWatcher on, the remote's own mic button is the way in: the remote only streams sound
     * while that button is held, and an app asking for Assistant gets the TV's built-in mic instead, which is switched
     * off. So the screen asks for the button. Without VoiceWatcher, Google's speech recogniser listens.
     */
    private void searchAgain() {
        String on = android.provider.Settings.Secure.getString(getContentResolver(),
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (on != null && on.contains("com.luke.watchnow/.VoiceWatcher")) {
            showState(getString(R.string.speak_title), getString(R.string.speak_hint), false, true);
            searchAgain.setVisibility(View.GONE);
            browse.requestFocus();
            return;
        }
        listen();
    }

    /** Google's speech recognition listens; nothing is spoken back. */
    private void listen() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-AU")
                .putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.listen_prompt));
        try {
            // Google's own listener (it uses the remote's mic); otherwise a chooser appears between it and the TTS app.
            Intent google = new Intent(i).setPackage("com.google.android.katniss");
            startActivityForResult(google.resolveActivity(getPackageManager()) != null ? google : i, LISTEN);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_speech, Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != LISTEN) return;
        List<String> heard = data == null ? null : data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (result != RESULT_OK || heard == null || heard.isEmpty()) {
            if (searchQuery == null) finish();   // nothing said and no earlier results: back where we came from
            return;
        }
        runSearch(heard.get(0));
    }

    private void runSearch(String query) {
        Context app = getApplicationContext();
        runLookup(query, getString(R.string.searching, query), getString(R.string.search_row, query),
                () -> Search.run(app, tmdb, query, false));
    }

    /** "Find Similar" from the hold menu: titles like this one, on the household's services. */
    private void runSimilar(int id, boolean tv, String title) {
        runLookup("similar:" + (tv ? "tv:" : "movie:") + id, getString(R.string.finding_similar, title),
                getString(R.string.similar_row, title), () -> Search.similar(tmdb, tv, id));
    }

    private interface Lookup {
        List<Item> run() throws Exception;
    }

    /** Clears the screen, shows the waiting state, then the one row of results (or the empty state). */
    private void runLookup(String query, String waiting, String rowTitle, Lookup lookup) {
        searchQuery = query;
        resultsRow = rowTitle;
        adapter.setRows(new ArrayList<>());
        showState(waiting, getString(R.string.searching_hint), true, false);
        heroTitle.setText("");
        heroSub.setText("");
        heroOverview.setText("");
        heroServiceLogo.setImageBitmap(null);   // nothing from the last search left behind
        heroServiceLogo.setVisibility(View.GONE);
        heroService.setVisibility(View.INVISIBLE);
        heroA.animate().alpha(0f).setDuration(250).start();
        heroB.animate().alpha(0f).setDuration(250).start();
        heroUri = null;
        new Thread(() -> {   // its own thread: the shared executor may be busy or shut down
            List<Item> found;
            try {
                found = lookup.run();
            } catch (Exception e) {
                Log.w(TAG, "search failed for " + query, e);
                found = null;
            }
            List<Item> results = found;
            // The results first; their deep links (Play rather than Open) follow as Wikidata answers.
            main.post(() -> { if (!isDestroyed()) showResults(query, results); });
            if (results == null || results.isEmpty()) return;
            try {
                Search.addLinks(results);
            } catch (Exception e) {
                Log.w(TAG, "Wikidata links failed: " + e);
                return;
            }
            main.post(() -> { if (!isDestroyed() && query.equals(searchQuery)) adapter.refreshFocusedCaption(); });
        }, "search").start();
    }

    private void showResults(String query, List<Item> found) {
        if (!query.equals(searchQuery)) return;
        if (found == null || found.isEmpty()) {
            if (found == null) showState(getString(R.string.search_failed_title), getString(R.string.search_failed_hint), false, true);
            else if (query.startsWith("similar:")) showState(getString(R.string.similar_none_title), getString(R.string.similar_none_hint), false, true);
            else showState(getString(R.string.search_none_title, query), getString(R.string.search_none_hint), false, true);
            return;
        }
        hideState();
        List<Feed.Row> rows = new ArrayList<>();
        rows.add(new Feed.Row(resultsRow != null ? resultsRow : getString(R.string.search_row, query), found, false));
        adapter.setRows(rows);
        focusedRow = -1;
        rowsView.scrollToPosition(0);
        rowsView.post(() -> {
            RecyclerView.ViewHolder h = rowsView.findViewHolderForAdapterPosition(0);
            if (h != null) h.itemView.requestFocus();
        });
        showHero(found.get(0));
    }

    @Override protected void onResume() {
        super.onResume();
        main.post(tick);
        if (!searchMode) load();
    }

    @Override protected void onPause() {
        super.onPause();
        main.removeCallbacks(tick);
        trailer.stop();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        work.shutdownNow();
        images.shutdown();
        trailer.destroy();
    }

    /** Local rows and the cached online rows straight away; then the online rows again if the cache is stale. */
    private void load() {
        if (refreshing) return;
        refreshing = true;
        Context app = getApplicationContext();
        work.execute(() -> {
            Services.resolve(app);
            Feed.Row cw = Feed.continueWatching(app);
            addBackdrops(app, cw.items);
            WatchNext.logPreviewPrograms(app);
            ShelfArt.refreshIfStale(app);
            ServiceLogos.ensure(app, BuildConfig.TMDB_KEY);
            List<Feed.Row> cached = Feed.load(app);
            main.post(() -> show(cw, cached));
            // The shared Watch List, from Home Assistant: something may have been added on the other TV or a phone.
            if (watchList.sync(tmdb)) main.post(() -> {
                if (adapter.getItemCount() > 0) refreshRows(null);
                else show(cw, cached);
            });
            if (!Feed.cacheFresh(app) || cached.isEmpty()) {
                List<Feed.Row> online = Feed.buildOnline(app, tmdb);
                if (!online.isEmpty()) main.post(() -> show(cw, online));
            }
            main.post(() -> {
                refreshing = false;
                updateStatus();
            });
        });
    }

    /**
     * Continue Watching tiles are the apps' own small artwork, often with "NEW SEASON" printed on it: stretched
     * over the whole screen they look cheap. The hero gets the title's TMDB backdrop instead, remembered by title.
     */
    private void addBackdrops(Context app, List<Item> items) {
        android.content.SharedPreferences cache = app.getSharedPreferences("cw_backdrops2", MODE_PRIVATE);
        android.content.SharedPreferences.Editor edit = cache.edit();
        long now = System.currentTimeMillis();
        for (Item it : items) {
            if (it.title == null) continue;
            String key = norm(it.title);
            String url = cache.getString(key, null);
            if ((it.overview == null || it.overview.isEmpty())) it.overview = cache.getString(key + "#o", "");
            // A miss is remembered for a day only: TMDB may simply have been unreachable.
            if ("".equals(url) && now - cache.getLong(key + "#t", 0) > 24 * 3600_000L) url = null;
            if (url != null && !url.isEmpty() && !cache.contains(key + "#o")) url = null;   // cached before overviews were kept
            if (url == null && tmdb.hasKey()) {
                try {
                    url = "";
                    for (Item hit : tmdb.searchMulti(it.title)) {
                        if (hit.viaPerson) continue;
                        String h = norm(hit.title);
                        if (h.equals(key) || key.startsWith(h + " ") || h.startsWith(key + " ")) {
                            url = hit.backdrop;
                            edit.putString(key + "#o", hit.overview);
                            if (it.overview == null || it.overview.isEmpty()) it.overview = hit.overview;
                            break;
                        }
                    }
                    edit.putString(key, url).putLong(key + "#t", now);
                } catch (Exception e) {
                    Log.w(TAG, "no backdrop for " + it.title + ": " + e);
                    url = null;
                }
            }
            if (url != null && !url.isEmpty()) it.backdrop = url;
            else it.softHero = true;
        }
        edit.apply();
    }

    /** "The Lord of the Rings: The Rings of Power!" and "the lord of the rings the rings of power" match. */
    static String norm(String t) {
        return t.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private void show(Feed.Row continueWatching, List<Feed.Row> online) {
        lastCw = continueWatching;
        lastOnline = online;
        List<Feed.Row> rows = buildRows(continueWatching, online);
        if (sameRows(rows, adapter.rows())) return;
        boolean hadFocus = rowsView.hasFocus() || adapter.getItemCount() == 0;
        adapter.setRows(rows);
        updateStatus();
        if (rows.isEmpty()) return;
        if (hadFocus) {
            focusedRow = -1;
            rowsView.scrollToPosition(0);
            rowsView.post(() -> {
                RecyclerView.ViewHolder h = rowsView.findViewHolderForAdapterPosition(0);
                if (h != null) h.itemView.requestFocus();
            });
        }
        if (pendingHero == null) showHero(rows.get(0).items.get(0));
    }

    /** Continue Watching, then the Watch List, then the online rows, less anything watched or not for us. */
    private List<Feed.Row> buildRows(Feed.Row continueWatching, List<Feed.Row> online) {
        List<Feed.Row> rows = new ArrayList<>();
        if (!continueWatching.items.isEmpty()) rows.add(continueWatching);
        List<Item> saved = new ArrayList<>();
        for (Item it : watchList.items()) if (!ratings.hidden(it)) saved.add(it);
        if (!saved.isEmpty()) rows.add(new Feed.Row(WatchList.ROW, saved, false));
        java.util.Calendar now = Moments.now(this);
        String season = Moments.season(now);
        boolean movieNight = Moments.movieNight(now);
        for (Feed.Row r : online) {
            if (Moments.isSeasonRow(r.title) && !r.title.equals(season == null ? null : Moments.seasonRow(season))) continue;
            List<Item> items = new ArrayList<>();
            // Not on a service this TV is signed in to: left out.
            for (Item it : r.items) if (!ratings.hidden(it) && (it.service == null || it.service.pkg != null)) items.add(it);
            if (items.isEmpty()) continue;
            if (r.ranked) for (int i = 0; i < items.size(); i++) items.get(i).rank = i + 1;   // no gap where one was hidden
            if (r.title.equals(FAMILY) && items.size() >= 3) items.add(shuffleTile(items));
            Feed.Row row = new Feed.Row(r.title, items, r.ranked);
            // Friday evening: the family film pick is the top row. The season's row sits just under what's being watched.
            if (movieNight && r.title.equals(FAMILY)) rows.add(0, row);
            else if (Moments.isSeasonRow(r.title)) rows.add(Math.min(rows.size(), continueWatching.items.isEmpty() ? 0 : 1), row);
            else rows.add(row);
        }
        return rows;
    }

    /**
     * The Watch List changed under the focused card: rebuild the rows and put focus back on the same card, even when
     * the Watch List row has just appeared or gone above it.
     */
    private void refreshRows(Item card) {
        if (searchMode || lastCw == null) return;
        List<Feed.Row> before = adapter.rows();
        // A change from elsewhere (the other TV, a phone) must not pull focus out of a menu.
        boolean refocus = card != null || rowsView.hasFocus();
        int was = adapter.rememberedCard(focusedRow);
        String rowTitle = focusedRow >= 0 && focusedRow < before.size() ? before.get(focusedRow).title : null;
        List<Feed.Row> rows = buildRows(lastCw, lastOnline);
        adapter.setRows(rows);
        int row = Math.max(0, Math.min(focusedRow, rows.size() - 1)), pos = -1;   // its row gone: the one now in its place
        for (int i = 0; i < rows.size(); i++) {
            if (!rows.get(i).title.equals(rowTitle)) continue;
            row = i;
            if (card != null) for (int j = 0; j < rows.get(i).items.size(); j++) if (rows.get(i).items.get(j).key().equals(card.key())) pos = j;
            break;
        }
        if (rows.isEmpty()) return;
        if (pos < 0) pos = Math.min(was, rows.get(row).items.size() - 1);   // the card itself has gone: its neighbour
        int r = row, p = pos;
        adapter.remember(rows.get(r).title, p);
        if (!refocus) return;
        focusedRow = r;
        rowsView.scrollToPosition(r);
        rowsView.post(() -> {
            RecyclerView.ViewHolder h = rowsView.findViewHolderForAdapterPosition(r);
            if (h != null) adapter.focusCard(h, p);
        });
    }

    private static boolean sameRows(List<Feed.Row> a, List<Feed.Row> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Feed.Row x = a.get(i), y = b.get(i);
            if (!x.title.equals(y.title) || x.items.size() != y.items.size()) return false;
            for (int j = 0; j < x.items.size(); j++) if (!x.items.get(j).key().equals(y.items.get(j).key())) return false;
        }
        return true;
    }

    private void updateStatus() {
        if (searchMode) return;
        int msg = 0;
        if (!tmdb.hasKey()) msg = R.string.no_key;
        else if (adapter.getItemCount() == 0) msg = refreshing ? R.string.loading : R.string.nothing;
        if (msg == 0) hideState();
        else showState(getString(msg), null, msg == R.string.loading, false);
    }

    /** The message in the middle of the screen: searching (with a spinner), nothing found or offline (with buttons). */
    private void showState(String title, String hint, boolean busy, boolean buttons) {
        status.setText(title);
        statusHint.setText(hint);
        statusHint.setVisibility(hint == null ? View.GONE : View.VISIBLE);
        spinner.setVisibility(busy ? View.VISIBLE : View.GONE);
        stateButtons.setVisibility(buttons ? View.VISIBLE : View.GONE);
        if (stateBox.getVisibility() != View.VISIBLE) {
            stateBox.setAlpha(0f);
            stateBox.setVisibility(View.VISIBLE);
            stateBox.animate().alpha(1f).setDuration(200).start();
        }
        searchAgain.setVisibility(View.VISIBLE);
        if (buttons) searchAgain.requestFocus();
        findViewById(R.id.stateBg).setVisibility(searchMode ? View.VISIBLE : View.GONE);
        stateBox.announceForAccessibility(hint == null ? title : title + ". " + hint);
    }

    private void hideState() {
        stateBox.animate().cancel();
        stateBox.setVisibility(View.GONE);
        findViewById(R.id.stateBg).setVisibility(View.GONE);
    }

    /** Back from further down the rows goes to the top first, as the Apple TV app does; Back at the top leaves. */
    @Override public void onBackPressed() {
        if (!searchMode && focusedRow > 0 && adapter.getItemCount() > 0) {
            focusedRow = -1;
            rowsView.smoothScrollToPosition(0);
            rowsView.postDelayed(() -> {
                RecyclerView.ViewHolder h = rowsView.findViewHolderForAdapterPosition(0);
                if (h != null) h.itemView.requestFocus();
            }, 250);
            return;
        }
        super.onBackPressed();
    }

    /** A long overview ends at a sentence, not mid-word with an ellipsis. */
    static String trimOverview(String s) {
        if (s == null) return "";
        s = s.trim();
        if (s.length() <= 150) return s;
        int cut = -1;
        for (int i = 60; i < Math.min(s.length(), 150); i++) {
            char c = s.charAt(i);
            if ((c == '.' || c == '!' || c == '?') && (i + 1 == s.length() || s.charAt(i + 1) == ' ')) cut = i + 1;
        }
        return cut > 0 ? s.substring(0, cut) : s;
    }

    // ---- focus and the hero ---------------------------------------------------------------------

    /** Up/Down from a card: the next row, on the card last focused there (the first, the first time). */
    @Override public boolean onVertical(int row, int by) {
        int target = row + by;
        if (target < 0 || target >= adapter.getItemCount()) return false;
        int pos = adapter.rememberedCard(target);
        rowsView.scrollToPosition(target);
        rowsView.post(() -> {
            RecyclerView.ViewHolder h = rowsView.findViewHolderForAdapterPosition(target);
            if (h != null) adapter.focusCard(h, pos);
        });
        return true;
    }

    @Override public void onFocused(int row, Item item) {
        if (row != focusedRow) {
            focusedRow = row;
            LinearSmoothScroller s = new LinearSmoothScroller(this) {
                @Override protected int getVerticalSnapPreference() {
                    return SNAP_TO_START;
                }
            };
            s.setTargetPosition(row);
            RecyclerView.LayoutManager lm = rowsView.getLayoutManager();
            if (lm != null) lm.startSmoothScroll(s);
        }
        if (item.tmdbId != 0 && !searchMode) maybeShowHoldHint();
        // Only once focus rests: scrolling along a row should not load every backdrop it passes.
        pendingHero = item;
        main.removeCallbacks(showPendingHero);
        main.postDelayed(showPendingHero, 220);
    }

    /** The hero's name on one line where it can be: 40sp, stepping down to 28sp; two lines only beyond that. */
    private boolean fitTitle(String title) {
        float dp = getResources().getDisplayMetrics().density;
        float room = 520 * dp;
        android.text.TextPaint p = new android.text.TextPaint(heroTitle.getPaint());
        for (int sp : new int[]{40, 36, 32, 28}) {
            p.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, sp,
                    getResources().getDisplayMetrics()));
            if (p.measureText(title) <= room) {
                heroTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp);
                return true;
            }
        }
        heroTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 30);
        return false;
    }

    private static String withCert(Item it) {
        return ShelfArt.withCert(it);
    }

    private final java.util.Map<String, String> certs = new java.util.concurrent.ConcurrentHashMap<>();

    /** Looks up the classification off the main thread, and shows it if that title is still the hero. */
    private void lookUpCert(Item it) {
        String key = it.key();
        String known = certs.get(key);
        if (known != null) {
            it.cert = known;
            heroSub.setText(Text.dots(withCert(it)));
            return;
        }
        android.content.SharedPreferences prefs = getSharedPreferences("certs", MODE_PRIVATE);
        if (prefs.contains(key)) {
            it.cert = prefs.getString(key, "");
            certs.put(key, it.cert);
            heroSub.setText(Text.dots(withCert(it)));
            return;
        }
        if (!tmdb.hasKey()) return;
        Item shown = it;
        new Thread(() -> {
            String c;
            try {
                c = tmdb.certification(it.tv, it.tmdbId);
            } catch (Exception e) {
                Log.d(TAG, "certification failed for " + it.title + ": " + e);
                return;
            }
            certs.put(key, c);
            prefs.edit().putString(key, c).apply();
            runOnUiThread(() -> {
                it.cert = c;
                if (shown == focusedItem) heroSub.setText(Text.dots(withCert(it)));
            });
        }, "cert").start();
    }

    /**
     * The story fits the lines it has and ends cleanly: at the last full sentence that fits, else at the last
     * whole word with an ellipsis. Never mid-word.
     */
    private void fitOverview(String s, int lines) {
        heroOverview.setText(s);
        int w = heroOverview.getWidth() > 0 ? heroOverview.getWidth()
                : Math.round(520 * getResources().getDisplayMetrics().density);
        w -= heroOverview.getPaddingLeft() + heroOverview.getPaddingRight();
        if (s.isEmpty() || fits(s, w, lines)) return;
        String best = null;
        for (int i = s.length() - 2; i > 20; i--) {
            char c = s.charAt(i);
            if ((c == '.' || c == '!' || c == '?') && s.charAt(i + 1) == ' ' && fits(s.substring(0, i + 1), w, lines)) {
                best = s.substring(0, i + 1);
                break;
            }
        }
        if (best == null || best.length() < s.length() / 3) {
            for (int i = s.length() - 1; i > 0; i--) {
                if (s.charAt(i) != ' ') continue;
                String cand = s.substring(0, i).replaceAll("[,;:—–-]+$", "") + "…";
                if (fits(cand, w, lines)) { best = cand; break; }
            }
        }
        if (best != null) heroOverview.setText(best);
    }

    private boolean fits(String s, int w, int lines) {
        android.text.StaticLayout l = android.text.StaticLayout.Builder
                .obtain(s, 0, s.length(), heroOverview.getPaint(), w)
                .setLineSpacing(heroOverview.getLineSpacingExtra(), heroOverview.getLineSpacingMultiplier())
                .setIncludePad(heroOverview.getIncludeFontPadding())
                .build();
        return l.getLineCount() <= lines;
    }

    private boolean holdHintShown;

    /** Hold OK is invisible until someone tells you: a chip says so on the first four visits, then never again. */
    private void maybeShowHoldHint() {
        if (holdHintShown) return;
        holdHintShown = true;
        android.content.SharedPreferences p = getSharedPreferences("hints", MODE_PRIVATE);
        int seen = p.getInt("hold", 0);
        if (seen >= 4) return;
        p.edit().putInt("hold", seen + 1).apply();
        View hint = findViewById(R.id.holdHint);
        hint.setVisibility(View.VISIBLE);
        hint.animate().alpha(1f).setStartDelay(800).setDuration(300).withEndAction(() ->
                hint.animate().alpha(0f).setStartDelay(5000).setDuration(400).withEndAction(() ->
                        hint.setVisibility(View.GONE)).start()).start();
    }

    /** The title the hero is showing now. */
    private Item focusedItem;

    private void showHero(Item it) {
        focusedItem = it;
        heroTitle.setText(it.title);
        // A long name drops a size so the name and the overview stay clear of the first row.
        boolean oneLine = fitTitle(it.title);
        // A title that still needs two lines leaves room for one line of story, clear of the first row.
        heroOverview.setMaxLines(oneLine ? 2 : 1);
        heroSub.setText(Text.dots(withCert(it)));
        if (it.cert == null && it.tmdbId > 0 && !it.shuffle) lookUpCert(it);
        fitOverview(trimOverview(it.overview), oneLine ? 2 : 1);
        Services.Service svc = it.service != null ? it.service : Services.forPackage(it.pkg);
        android.graphics.Bitmap logo = ServiceLogos.get(this, svc);
        heroServiceLogo.setImageBitmap(logo);
        heroServiceLogo.setVisibility(logo != null ? View.VISIBLE : View.GONE);
        heroService.setVisibility(logo != null ? View.GONE : it.service == null && !it.shuffle ? View.INVISIBLE : View.VISIBLE);
        if (logo == null && (it.service != null || it.shuffle)) {
            // No wordmark for this service: its name in tracked capitals, the same weight a logo would have.
            // Surprise Me has no service: its row's name sits where the logo would.
            heroService.setText(it.shuffle ? "TONIGHT’S PICK" : it.service.name);
            heroService.setBackground(null);
            heroService.setPadding(0, 0, 0, 0);
        }
        String uri = it.backdrop != null && !it.backdrop.isEmpty() ? it.backdrop : it.image;
        // A softened picture is a different hero from the same picture shown sharp.
        if (uri == null || (it.softHero ? uri + "#soft" : uri).equals(heroUri)) return;
        heroUri = it.softHero ? uri + "#soft" : uri;
        ImageView next = heroAShown ? heroB : heroA;
        ImageView prev = heroAShown ? heroA : heroB;
        heroAShown = !heroAShown;
        next.animate().cancel();
        next.setAlpha(0f);
        images.load(uri, getResources().getDisplayMetrics().widthPixels, next);
        // Only an app's small tile to show: blurred and dimmed, a colour wash rather than a stretched picture.
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            next.setRenderEffect(it.softHero ? android.graphics.RenderEffect.createBlurEffect(60f, 60f,
                    android.graphics.Shader.TileMode.CLAMP) : null);
        }
        next.animate().alpha(it.shuffle ? 0.85f : it.softHero ? 0.55f : 1f).setStartDelay(120).setDuration(450).start();
        prev.animate().alpha(0f).setStartDelay(120).setDuration(450).start();
    }

    // ---- ratings and the slot machine -----------------------------------------------------------

    private static Item shuffleTile(List<Item> films) {
        Item it = new Item();
        it.shuffle = true;
        it.title = "Can’t decide?";
        // The count the machine really spins over: films OK can play straight away, when there are enough of them.
        int linked = 0;
        for (Item f : films) if (f.link != null) linked++;
        it.subtitle = linked >= SlotMachine.MIN_LINKED ? linked + " films ready to play" : "Family Movie Night  ·  " + films.size() + " films";
        it.overview = "Spin the fruit machine and it lands on one of them for tonight.";
        // Behind it: the row's first film, softened, since the tile is about the whole row rather than one title.
        for (Item f : films) if (f.backdrop != null && !f.backdrop.isEmpty()) { it.backdrop = f.backdrop; break; }
        it.softHero = true;
        return it;
    }

    @Override public void onShuffle(Feed.Row row) {
        List<Item> films = new ArrayList<>();
        for (Item it : row.items) if (!it.shuffle) films.add(it);
        new SlotMachine(this, images, films, this::onClicked).show();
    }

    /**
     * Hold OK: Watch List, Watched, thumbs up, thumbs down, Find Similar. Watched and thumbs-down titles leave the
     * rows at once.
     */
    @Override public void onLongPressed(Item it, View card) {
        boolean watched = ratings.watched(it);
        Ratings.Mark mark = ratings.mark(it);
        boolean fits = WatchList.fits(it);
        boolean saved = fits && watchList.contains(it);
        final int LIST = 0, WATCHED = 1, LIKE = 2, DISLIKE = 3, SIMILAR = 4;
        List<Integer> acts = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        // A choice already made offers to take it back, in words that say what OK will do.
        if (fits) { acts.add(LIST); labels.add(saved ? "Remove from Watch List" : "Add to Watch List"); }
        acts.add(WATCHED); labels.add(watched ? "Undo Watched" : "Mark as Watched");
        acts.add(LIKE); labels.add(mark == Ratings.Mark.LIKED ? "Undo More Like This" : "More Like This");
        acts.add(DISLIKE); labels.add(mark == Ratings.Mark.DISLIKED ? "Undo Not for Us" : "Not for Us");
        if (fits) { acts.add(SIMILAR); labels.add("Find Similar"); }
        int current = acts.indexOf(mark == Ratings.Mark.LIKED ? LIKE : mark == Ratings.Mark.DISLIKED ? DISLIKE : watched ? WATCHED : fits ? LIST : WATCHED);
        GlassMenu.show(this, it.title, labels.toArray(new String[0]), Math.max(0, current), which -> {
                    int act = acts.get(which);
                    if (act == SIMILAR) {
                        // Its own search screen, so Back returns to these rows.
                        startActivity(new Intent(Intent.ACTION_MAIN)
                                .setComponent(new android.content.ComponentName(this, "com.luke.watchnow.VoiceSearch"))
                                .putExtra("similar_id", it.tmdbId).putExtra("similar_tv", it.tv)
                                .putExtra("similar_title", it.title)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
                        return;
                    }
                    if (act == LIST) {
                        if (saved) watchList.remove(it, false);
                        else watchList.add(it);
                        refreshRows(it);
                        note(saved ? "Removed from your Watch List" : "Added to your Watch List");
                        return;
                    }
                    if (act == WATCHED) ratings.setWatched(it, !watched);
                    if (act == LIKE) ratings.setMark(it, mark == Ratings.Mark.LIKED ? Ratings.Mark.NONE : Ratings.Mark.LIKED);
                    if (act == DISLIKE) ratings.setMark(it, mark == Ratings.Mark.DISLIKED ? Ratings.Mark.NONE : Ratings.Mark.DISLIKED);
                    // Watched is done with: it leaves the Watch List too.
                    if (act == WATCHED && !watched && saved) watchList.remove(it, true);
                    if (ratings.hidden(it)) removeEverywhere(it);
                    else if (act == WATCHED) refreshRows(it);   // undone: back in the Watch List row too
                    // A thumbs-up changes Family Movie Night: rebuild it next time Watch Now opens.
                    if (act == LIKE) Feed.invalidate(getApplicationContext());
                    // Say what just happened, in words TalkBack reads too: the card may have just left the row.
                    String said;
                    if (act == WATCHED) said = !watched ? "Marked as watched. It won’t show here again" : "Back in your rows";
                    else if (act == LIKE) said = ratings.mark(it) == Ratings.Mark.LIKED ? "More like this next time" : "More Like This undone";
                    else said = ratings.mark(it) == Ratings.Mark.DISLIKED ? "Not for us. Fewer like this" : "Not for Us undone";
                    note(said);
                });
    }

    /**
     * A short glass note under the clock, in place of a system toast: fades in, stays 2.5s, fades out. TalkBack reads
     * it as it appears.
     */
    private void note(String text) {
        View hint = findViewById(R.id.holdHint);
        hint.animate().cancel();
        hint.setVisibility(View.GONE);   // one chip at a time in that corner
        TextView n = findViewById(R.id.note);
        n.setText(text);
        android.graphics.drawable.Drawable tick = getDrawable(R.drawable.ic_check);
        if (tick != null) {
            int size = Math.round(20 * getResources().getDisplayMetrics().density);
            tick.setBounds(0, 0, size, size);
        }
        n.setCompoundDrawablesRelative(tick, null, null, null);
        n.animate().cancel();
        n.setVisibility(View.VISIBLE);
        n.announceForAccessibility(text);
        boolean anim = android.animation.ValueAnimator.areAnimatorsEnabled();
        n.setAlpha(anim ? 0f : 1f);
        n.animate().alpha(1f).setDuration(anim ? 200 : 0).withEndAction(() ->
                n.animate().alpha(0f).setStartDelay(2500).setDuration(anim ? 300 : 0).withEndAction(() ->
                        n.setVisibility(View.GONE)).start()).start();
    }

    private void removeEverywhere(Item gone) {
        List<Feed.Row> rows = new ArrayList<>();
        for (Feed.Row r : adapter.rows()) {
            List<Item> items = new ArrayList<>();
            for (Item it : r.items) if (!it.key().equals(gone.key())) items.add(it);
            if (!items.isEmpty()) rows.add(new Feed.Row(r.title, items, r.ranked));
        }
        int row = Math.max(0, focusedRow);
        adapter.setRows(rows);
        rowsView.post(() -> {
            RecyclerView.ViewHolder h = rowsView.findViewHolderForAdapterPosition(Math.min(row, rows.size() - 1));
            if (h != null) h.itemView.requestFocus();
        });
    }

    // ---- opening a title ------------------------------------------------------------------------

    @Override public void onClicked(Item it) {
        // Voice search: straight to the title in its app, when Wikidata gave its id there.
        if (it.link != null && it.service != null && it.service.pkg != null) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(it.link))
                        .setPackage(it.service.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                Log.w(TAG, "link failed for " + it.link + ": " + e);
            }
        }
        if (it.intentUri != null) {
            try {
                Intent i = Intent.parseUri(it.intentUri, Intent.URI_INTENT_SCHEME);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            } catch (URISyntaxException | ActivityNotFoundException | SecurityException e) {
                Log.w(TAG, "Watch Next intent failed for " + it.pkg, e);
            }
        }
        String pkg = it.pkg != null ? it.pkg : it.service != null ? it.service.pkg : null;
        String name = it.service != null ? it.service.name : pkg;
        if (pkg == null) {
            note(getString(R.string.not_installed, name == null ? it.title : name));
            return;
        }
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) {
            note(getString(R.string.not_installed, name));
            return;
        }
        if (it.intentUri == null) Toast.makeText(this, getString(R.string.opening, name, it.title), Toast.LENGTH_SHORT).show();
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** The rows list scrolls itself (onFocused) instead of nudging the focused row just into view. */
    static final class RowsLayoutManager extends LinearLayoutManager {
        RowsLayoutManager(Context ctx) {
            super(ctx, VERTICAL, false);
        }

        @Override public boolean requestChildRectangleOnScreen(@NonNull RecyclerView parent, @NonNull View child,
                                                              @NonNull Rect rect, boolean immediate, boolean focusedChildVisible) {
            return false;
        }

        @Override protected int getExtraLayoutSpace(RecyclerView.State state) {
            return 600;
        }
    }
}

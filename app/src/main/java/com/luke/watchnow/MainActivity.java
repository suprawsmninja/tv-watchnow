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
    private Tmdb tmdb;
    private RowsAdapter adapter;
    private RecyclerView rowsView;
    private ImageView heroA, heroB;
    private boolean heroAShown = true;
    private String heroUri;
    private android.widget.ImageView heroServiceLogo;
    private TextView heroService, heroTitle, heroSub, heroOverview, clock, status;
    private int focusedRow = -1;
    private Item pendingHero;
    private boolean refreshing;
    /** Voice search (the VoiceSearch alias, or a "query" extra): this screen shows only the results. */
    private boolean searchMode;
    private String searchQuery;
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
        rowsView = findViewById(R.id.rows);

        images = new Images(this);
        ratings = new Ratings(this);
        tmdb = new Tmdb(BuildConfig.TMDB_KEY);
        adapter = new RowsAdapter(this, images, this);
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
        String query = in.getStringExtra("query");
        Log.i(TAG, "intent " + in.getComponent() + " query=" + query);
        boolean voice = in.getComponent() != null && in.getComponent().getClassName().endsWith(".VoiceSearch");
        if (query == null && !voice) return;
        searchMode = true;
        if (query != null) runSearch(query);
        else listen();
    }

    // ---- voice search ---------------------------------------------------------------------------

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
        searchQuery = query;
        adapter.setRows(new ArrayList<>());
        status.setText(getString(R.string.searching, query));
        status.setVisibility(View.VISIBLE);
        heroTitle.setText(getString(R.string.quoted, query));
        heroSub.setText("");
        heroOverview.setText("");
        heroServiceLogo.setImageBitmap(null);   // nothing from the last search left behind
        heroServiceLogo.setVisibility(View.GONE);
        heroService.setVisibility(View.INVISIBLE);
        heroA.animate().alpha(0f).setDuration(250).start();
        heroB.animate().alpha(0f).setDuration(250).start();
        heroUri = null;
        Context app = getApplicationContext();
        new Thread(() -> {   // its own thread: the shared executor may be busy or shut down
            List<Item> found;
            try {
                found = Search.run(app, tmdb, query);
            } catch (Exception e) {
                Log.w(TAG, "search failed for " + query, e);
                found = null;
            }
            List<Item> results = found;
            main.post(() -> { if (!isDestroyed()) showResults(query, results); });
        }, "search").start();
    }

    private void showResults(String query, List<Item> found) {
        if (!query.equals(searchQuery)) return;
        if (found == null || found.isEmpty()) {
            status.setText(getString(found == null ? R.string.search_failed : R.string.search_none, query));
            return;
        }
        status.setVisibility(View.GONE);
        List<Feed.Row> rows = new ArrayList<>();
        rows.add(new Feed.Row(getString(R.string.search_row, query), found, false));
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
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        work.shutdownNow();
        images.shutdown();
    }

    /** Local rows and the cached online rows straight away; then the online rows again if the cache is stale. */
    private void load() {
        if (refreshing) return;
        refreshing = true;
        Context app = getApplicationContext();
        work.execute(() -> {
            Services.resolve(app);
            Feed.Row cw = Feed.continueWatching(app);
            WatchNext.logPreviewPrograms(app);
            ShelfArt.refreshIfStale(app);
            ServiceLogos.ensure(app, BuildConfig.TMDB_KEY);
            List<Feed.Row> cached = Feed.load(app);
            main.post(() -> show(cw, cached));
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

    private void show(Feed.Row continueWatching, List<Feed.Row> online) {
        List<Feed.Row> rows = new ArrayList<>();
        if (!continueWatching.items.isEmpty()) rows.add(continueWatching);
        for (Feed.Row r : online) {
            List<Item> items = new ArrayList<>();
            for (Item it : r.items) if (!ratings.hidden(it)) items.add(it);
            if (items.isEmpty()) continue;
            if (r.title.equals(FAMILY) && items.size() >= 3) items.add(shuffleTile());
            rows.add(new Feed.Row(r.title, items, r.ranked));
        }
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
        status.setVisibility(msg == 0 ? View.GONE : View.VISIBLE);
        if (msg != 0) status.setText(msg);
    }

    // ---- focus and the hero ---------------------------------------------------------------------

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
        // Only once focus rests: scrolling along a row should not load every backdrop it passes.
        pendingHero = item;
        main.removeCallbacks(showPendingHero);
        main.postDelayed(showPendingHero, 220);
    }

    private void showHero(Item it) {
        heroTitle.setText(it.title);
        // A long name drops a size so the name and the overview stay clear of the first row.
        heroTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, it.title.length() > 24 ? 30 : 40);
        heroSub.setText(it.subtitle);
        heroOverview.setText(it.overview);
        Services.Service svc = it.service != null ? it.service : Services.forPackage(it.pkg);
        android.graphics.Bitmap logo = ServiceLogos.get(this, svc);
        heroServiceLogo.setImageBitmap(logo);
        heroServiceLogo.setVisibility(logo != null ? View.VISIBLE : View.GONE);
        heroService.setVisibility(logo != null ? View.GONE : it.service == null ? View.INVISIBLE : View.VISIBLE);
        if (logo == null && it.service != null) {
            heroService.setText(it.service.name);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(it.service.color);
            bg.setCornerRadius(6 * getResources().getDisplayMetrics().density);
            heroService.setBackground(bg);
        }
        String uri = it.backdrop != null && !it.backdrop.isEmpty() ? it.backdrop : it.image;
        if (uri == null || uri.equals(heroUri)) return;
        heroUri = uri;
        ImageView next = heroAShown ? heroB : heroA;
        ImageView prev = heroAShown ? heroA : heroB;
        heroAShown = !heroAShown;
        next.animate().cancel();
        next.setAlpha(0f);
        images.load(uri, getResources().getDisplayMetrics().widthPixels, next);
        next.animate().alpha(1f).setStartDelay(120).setDuration(450).start();
        prev.animate().alpha(0f).setStartDelay(120).setDuration(450).start();
    }

    // ---- ratings and the slot machine -----------------------------------------------------------

    private static Item shuffleTile() {
        Item it = new Item();
        it.shuffle = true;
        it.title = "Can't decide? Spin for a film";
        it.subtitle = "Surprise Me";
        it.overview = "A fruit machine spins through Family Movie Night and lands on one film for tonight.";
        return it;
    }

    @Override public void onShuffle(Feed.Row row) {
        List<Item> films = new ArrayList<>();
        for (Item it : row.items) if (!it.shuffle) films.add(it);
        new SlotMachine(this, images, films, this::onClicked).show();
    }

    /** Hold OK: Watched, thumbs up, thumbs down. Watched and thumbs-down titles leave the rows at once. */
    @Override public void onLongPressed(Item it, View card) {
        boolean watched = ratings.watched(it);
        Ratings.Mark mark = ratings.mark(it);
        String[] options = {
                watched ? "✓  Watched" : "Mark as Watched",
                mark == Ratings.Mark.LIKED ? "👍  Liked" : "👍  More Like This",
                mark == Ratings.Mark.DISLIKED ? "👎  Not for Us  ✓" : "👎  Not for Us",
        };
        GlassMenu.show(this, it.title, options, which -> {
                    if (which == 0) ratings.setWatched(it, !watched);
                    if (which == 1) ratings.setMark(it, mark == Ratings.Mark.LIKED ? Ratings.Mark.NONE : Ratings.Mark.LIKED);
                    if (which == 2) ratings.setMark(it, mark == Ratings.Mark.DISLIKED ? Ratings.Mark.NONE : Ratings.Mark.DISLIKED);
                    if (ratings.hidden(it)) removeEverywhere(it);
                    // A thumbs-up changes Family Movie Night: rebuild it next time Watch Now opens.
                    if (which == 1) Feed.invalidate(getApplicationContext());
                    Toast.makeText(this, which == 1 && ratings.mark(it) == Ratings.Mark.LIKED
                            ? "Thanks! More like this next time" : "Got it", Toast.LENGTH_SHORT).show();
                });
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
            Toast.makeText(this, getString(R.string.not_installed, name == null ? it.title : name), Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) {
            Toast.makeText(this, getString(R.string.not_installed, name), Toast.LENGTH_SHORT).show();
            return;
        }
        if (it.intentUri == null) Toast.makeText(this, getString(R.string.opening, name, it.title), Toast.LENGTH_LONG).show();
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

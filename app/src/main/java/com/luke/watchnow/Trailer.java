package com.luke.watchnow;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Trailer in the tile: once focus has rested on a title's card for a moment, its YouTube trailer plays in the
 * card, muted, as Apple TV and Netflix do. One WebView moves from card to card; it fades in only once the video
 * is actually playing, so a slow or refused trailer leaves the still picture as it was. OK still does what the
 * caption says: the WebView never takes focus.
 */
final class Trailer {
    private static final String TAG = "WatchNow";
    /** How long focus must rest on a card before its trailer starts. */
    private static final long REST_MS = 1600;
    /** How long a trailer may take to start before the card keeps its picture. */
    private static final long GIVE_UP_MS = 15000;
    /** Where the player claims to be embedded: YouTube refuses an embed with no origin (error 152/153). */
    private static final String ORIGIN = "https://watchnow.local/";

    private final Activity activity;
    private final Tmdb tmdb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    /** Trailer key by title key; "" when the title has none. */
    private final Map<String, String> keys = new HashMap<>();
    private WebView web;
    private FrameLayout card;
    private Item item;
    private int generation;
    private boolean enabled = true;
    /** A trailer failed to start on this TV: don't keep trying for the rest of this visit. */
    private boolean unreachable;
    private volatile boolean anyPlayed;

    Trailer(Activity activity, Tmdb tmdb) {
        this.activity = activity;
        this.tmdb = tmdb;
    }

    /** Focus arrived on a card: its trailer starts if focus is still there after a moment. */
    void focus(Item it, FrameLayout frame) {
        stop();
        if (!enabled || unreachable || it == null || it.shuffle || it.tmdbId == 0 || !tmdb.hasKey()) return;
        int gen = generation;
        item = it;
        card = frame;
        main.postDelayed(() -> {
            if (gen != generation) return;
            String known = keys.get(it.key());
            if (known != null) {
                play(known, gen);
                return;
            }
            work.execute(() -> {
                String key = null;
                try {
                    // Nothing for adults in the daytime.
                    if (ShelfArt.adultTrailersNow(activity) || !ShelfArt.adult(activity, tmdb, it)) {
                        key = tmdb.trailerKey(it.tv, it.tmdbId);
                    }
                } catch (Exception e) {
                    Log.d(TAG, "trailer lookup failed: " + it.title + ": " + e);
                }
                String found = key == null ? "" : key;
                main.post(() -> {
                    keys.put(it.key(), found);
                    if (gen == generation) play(found, gen);
                });
            });
        }, REST_MS);
    }

    /** Focus left the card, or the screen went away: the still picture comes back. */
    void stop() {
        generation++;
        main.removeCallbacksAndMessages(null);
        item = null;
        card = null;
        if (web == null) return;
        WebView w = web;
        w.animate().cancel();
        w.loadUrl("about:blank");
        if (w.getParent() instanceof ViewGroup) ((ViewGroup) w.getParent()).removeView(w);
        w.setAlpha(0f);
    }

    /** Whether this card is the one the trailer belongs to. */
    boolean on(View frame) {
        return frame != null && frame == card;
    }

    void setEnabled(boolean on) {
        enabled = on;
        if (!on) stop();
    }

    void destroy() {
        stop();
        work.shutdownNow();
        if (web != null) {
            web.destroy();
            web = null;
        }
    }

    private void play(String key, int gen) {
        if (!key.matches("[A-Za-z0-9_-]{6,20}") || card == null || !card.hasFocus() && !card.isFocused()) return;
        WebView w = webView();
        if (w.getParent() instanceof ViewGroup) ((ViewGroup) w.getParent()).removeView(w);
        w.setAlpha(0f);
        // Above the picture, under the title and the progress bar.
        card.addView(w, 1, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        w.setTag(gen);
        w.loadDataWithBaseURL(ORIGIN, html(key), "text/html", "utf-8", null);
        // Not playing within a while (a slow or blocked network): give up on this one and keep the picture.
        Item playing = item;
        main.postDelayed(() -> {
            if (gen != generation || web == null || web.getAlpha() > 0f) return;
            Log.d(TAG, "trailer gave up: " + (playing == null ? "?" : playing.title));
            if (playing != null) keys.put(playing.key(), "");
            unreachable = !anyPlayed;
            web.loadUrl("about:blank");
            if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
        }, GIVE_UP_MS);
        Log.i(TAG, "trailer " + key + " for " + (item == null ? "?" : item.title));
    }

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    private WebView webView() {
        if (web != null) return web;
        WebView w = new WebView(activity);
        w.setFocusable(false);
        w.setFocusableInTouchMode(false);
        w.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        w.setBackgroundColor(0);
        w.setVerticalScrollBarEnabled(false);
        w.setHorizontalScrollBarEnabled(false);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setDomStorageEnabled(true);
        w.setWebViewClient(new WebViewClient() {
            @Override public void onReceivedError(WebView v, android.webkit.WebResourceRequest r, android.webkit.WebResourceError e) {
                Log.d(TAG, "trailer load error " + r.getUrl() + ": " + e.getErrorCode() + " " + e.getDescription());
            }

            @Override public void onReceivedHttpError(WebView v, android.webkit.WebResourceRequest r, android.webkit.WebResourceResponse e) {
                Log.d(TAG, "trailer http " + e.getStatusCode() + " " + r.getUrl());
            }

            @Override public void onPageFinished(WebView v, String url) {
                Log.d(TAG, "trailer page loaded");
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(android.webkit.ConsoleMessage m) {
                Log.d(TAG, "trailer console: " + m.message());
                return true;
            }
        });
        w.addJavascriptInterface(new Object() {
            @JavascriptInterface public void playing() {
                Log.d(TAG, "trailer playing");
                anyPlayed = true;
                main.post(() -> {
                    if (web != null && web.getParent() != null) web.animate().alpha(1f).setDuration(500).start();
                });
            }

            @JavascriptInterface public void state(String s) {
                Log.d(TAG, "trailer state " + s);
            }

            @JavascriptInterface public void ended() {
                main.post(Trailer.this::fadeAway);
            }

            @JavascriptInterface public void failed(String code) {
                Log.d(TAG, "trailer error " + code);
                main.post(Trailer.this::fadeAway);
            }
        }, "Card");
        web = w;
        return w;
    }

    /** The trailer finished or failed: back to the still picture, gently. */
    private void fadeAway() {
        if (web == null || web.getParent() == null) return;
        int gen = generation;
        web.animate().alpha(0f).setDuration(400).withEndAction(() -> {
            if (gen != generation || web == null) return;
            web.loadUrl("about:blank");
            if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
        }).start();
    }

    /**
     * The player fills the card the way the picture does (cropped, never letterboxed), a little larger still so
     * YouTube's title strip and corner logo fall outside the card. It starts a few seconds in, past the studio cards.
     * A plain embed driven by its postMessage protocol, which is what YouTube's iframe API does. The privacy-enhanced
     * host (youtube-nocookie) loads but its video streams stall in a TV's WebView, so it is the standard host. Where
     * www.youtube.com can't be reached, nothing plays and the still picture stays.
     */
    private static String html(String key) {
        String origin = ORIGIN.substring(0, ORIGIN.length() - 1);
        String src = "https://www.youtube.com/embed/" + key + "?autoplay=1&mute=1&controls=0&disablekb=1&fs=0"
                + "&iv_load_policy=3&modestbranding=1&playsinline=1&rel=0&start=6&enablejsapi=1&widgetid=1&origin=" + origin;
        return "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<style>html,body{margin:0;height:100%;background:transparent;overflow:hidden}"
                + "iframe{position:absolute;border:0;pointer-events:none}</style></head><body>"
                + "<iframe id='f' allow='autoplay; encrypted-media' src='" + src + "'></iframe><script>"
                + "var f=document.getElementById('f'),heard=false,done=false;"
                + "function fit(){var W=innerWidth,H=innerHeight,w=Math.max(W,H*16/9)*1.4,h=w*9/16;f.style.width=w+'px';"
                + "f.style.height=h+'px';f.style.left=(W-w)/2+'px';f.style.top=(H-h)/2+'px';}"
                + "fit();addEventListener('resize',fit);"
                + "function send(o){f.contentWindow.postMessage(JSON.stringify(o),'*');}"
                + "function hello(){if(heard)return;send({event:'listening',id:1,channel:'widget'});setTimeout(hello,400);}"
                + "f.onload=hello;"
                + "function state(s){if(s==1&&!done){done=true;send({event:'command',func:'mute',args:[]});Card.playing();}"
                + "if(s==0)Card.ended();}"
                + "addEventListener('message',function(e){var d;try{d=JSON.parse(e.data)}catch(x){return}"
                + "if(d.event=='readyToListen'){send({event:'listening',id:1,channel:'widget'});return;}heard=true;"
                + "if(d.event=='onReady'){send({event:'command',func:'mute',args:[]});send({event:'command',func:'playVideo',args:[]});}"
                + "if(d.event=='onStateChange')state(d.info);"
                + "if(d.event=='infoDelivery'&&d.info&&d.info.playerState!==undefined)state(d.info.playerState);"
                + "if(d.event=='onError')Card.failed(''+d.info);});"
                + "</script></body></html>";
    }
}

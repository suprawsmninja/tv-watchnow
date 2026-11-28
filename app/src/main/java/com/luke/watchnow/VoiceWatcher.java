package com.luke.watchnow;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The remote's mic only reaches Google Assistant, and without Google's own launcher Assistant can't show what it
 * finds. So this watches Assistant's voice bar for what was said: when it's a title to watch rather than a
 * command Assistant handles itself, Watch Now's search opens over it with the same words.
 */
public final class VoiceWatcher extends AccessibilityService {
    private static final String TAG = "WatchNow";
    private static final String KATNISS = "com.google.android.katniss";
    private static final String QUERY_ID = KATNISS + ":id/user_query";
    /** Assistant answers these itself: opening apps, volume, playback, the time, the weather. */
    private static final Pattern COMMAND = Pattern.compile(
            "^(open|launch|start|turn|switch|set|volume|mute|unmute|pause|stop|resume|next|skip|previous|rewind|"
                    + "fast forward|go (home|back)|what|who|when|where|why|how|is|are|can|tell|show me the weather|"
                    + "cancel|never ?mind)\\b.*");
    /**
     * Assistant shows the words as they're heard, so wait until they stop changing: long enough to cover a pause
     * between words ("K-pop ... Demon Hunters"), short enough to get in before Assistant reports it can't help.
     */
    private static final long SETTLE_MS = 1000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private String pending, handled;

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || !KATNISS.contentEquals(root.getPackageName())) return;
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(QUERY_ID);
        if (nodes == null || nodes.isEmpty() || nodes.get(0).getText() == null) {
            handled = null;   // a new listening session: the next query is new even if the words repeat
            return;
        }
        String q = nodes.get(0).getText().toString().trim();
        if (q.isEmpty() || q.equals(pending) || q.equals(handled)) return;
        pending = q;
        main.removeCallbacks(check);
        main.postDelayed(check, SETTLE_MS);
    }

    private final Runnable check = () -> {
        String q = pending;
        pending = null;
        if (q == null) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || !KATNISS.contentEquals(root.getPackageName())) return;   // Assistant already acted
        if (COMMAND.matcher(q.toLowerCase(Locale.ROOT)).matches()) return;         // Assistant's to do
        handled = q;
        Log.i(TAG, "voice: searching for \"" + q + "\"");
        // Close Assistant before it reports that it can't show results, then open the search in its place.
        performGlobalAction(GLOBAL_ACTION_BACK);
        main.postDelayed(() -> startActivity(new Intent(Intent.ACTION_MAIN)
                .setComponent(new ComponentName(this, "com.luke.watchnow.VoiceSearch"))
                .putExtra("query", strip(q))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)), 150);
    };

    /** "watch severance", "find stranger things on netflix" -> the title. */
    static String strip(String q) {
        String s = q.replaceAll("(?i)^(play|watch|find|search( for)?|show me|i want to watch|put on)\\s+", "");
        s = s.replaceAll("(?i)\\s+on\\s+(netflix|disney( plus|\\+)?|prime( video)?|amazon|apple tv( plus|\\+)?|max|hbo max|stan|binge|youtube|abc iview|iview|sbs( on demand)?)$", "");
        return s.trim().isEmpty() ? q : s.trim();
    }

    @Override public void onInterrupt() {}
}

package com.luke.watchnow;

import android.content.Context;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/** The vertical list of rows; each row is a header and a horizontal list of cards. */
final class RowsAdapter extends RecyclerView.Adapter<RowsAdapter.RowHolder> {

    interface Listener {
        void onFocused(int row, Item item);
        void onClicked(Item item);
        /** Held OK on a TMDB title: watched, thumbs up or down. */
        void onLongPressed(Item item, View card);
        /** The row's "Surprise Me" tile. */
        void onShuffle(Feed.Row row);
        /** Up or Down from a card in this row; false leaves it to Android. */
        boolean onVertical(int row, int by);
    }

    private final Context ctx;
    private final Images images;
    private final Listener listener;
    private final float dp;
    private final RecyclerView.RecycledViewPool pool = new RecyclerView.RecycledViewPool();
    private List<Feed.Row> rows = new ArrayList<>();
    /** Plays a muted trailer in the card focus rests on; null for none. */
    Trailer trailer;

    RowsAdapter(Context ctx, Images images, Listener listener) {
        this.ctx = ctx;
        this.images = images;
        this.listener = listener;
        this.dp = ctx.getResources().getDisplayMetrics().density;
        pool.setMaxRecycledViews(0, 30);
    }

    /** Each row's last focused card, by row title, so coming back to a row lands where you left it. */
    private final java.util.Map<String, Integer> remembered = new java.util.HashMap<>();

    void remember(String rowTitle, int pos) {
        remembered.put(rowTitle, pos);
    }

    int rememberedCard(int row) {
        if (row < 0 || row >= rows.size()) return 0;
        Integer p = remembered.get(rows.get(row).title);
        return p == null ? 0 : Math.min(p, rows.get(row).items.size() - 1);
    }

    /** Focuses card pos of the row held by h, scrolling it into place first if it isn't laid out. */
    void focusCard(RecyclerView.ViewHolder h, int pos) {
        if (!(h instanceof RowHolder)) return;
        RecyclerView list = ((RowHolder) h).list;
        RecyclerView.ViewHolder c = list.findViewHolderForAdapterPosition(pos);
        if (c instanceof CardHolder && c.itemView.getLeft() >= 0) {
            ((CardHolder) c).frame.requestFocus();
            return;
        }
        list.scrollToPosition(pos);
        list.post(() -> {
            RecyclerView.ViewHolder late = list.findViewHolderForAdapterPosition(pos);
            if (late instanceof CardHolder) ((CardHolder) late).frame.requestFocus();
        });
    }

    void setRows(List<Feed.Row> rows) {
        if (!sameTitles(this.rows, rows)) remembered.clear();
        this.rows = rows;
        notifyDataSetChanged();
    }

    private static boolean sameTitles(List<Feed.Row> a, List<Feed.Row> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!a.get(i).title.equals(b.get(i).title)) return false;
        return true;
    }

    List<Feed.Row> rows() {
        return rows;
    }

    @Override public int getItemCount() {
        return rows.size();
    }

    @NonNull @Override public RowHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView header = new TextView(ctx);
        header.setTextColor(0xF2FFFFFF);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        header.setTypeface(Fonts.get(ctx, R.font.outfit_medium));
        header.setShadowLayer(8, 0, 1, 0x99000000);
        header.setPadding(px(56), 0, 0, px(4));
        header.setAccessibilityHeading(true);
        row.addView(header);
        RecyclerView list = new RecyclerView(ctx);
        list.setLayoutManager(new RowLayoutManager(ctx));
        list.setRecycledViewPool(pool);
        list.setClipToPadding(false);
        list.setClipChildren(false);
        // Room for the focused card to grow without being clipped. The wide right padding lets the last card
        // scroll to the left edge too, so it opens out on screen like the rest.
        int endRoom = ctx.getResources().getDisplayMetrics().widthPixels - px(56) - px(WIDE_W + 90);
        list.setPadding(px(56), px(10), Math.max(px(56), endRoom), px(14));
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        // Cards that have scrolled past the left edge disappear, as on Disney+: the focused card always leads the row.
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                hidePassed(rv);
            }
        });
        list.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> hidePassed((RecyclerView) v));
        list.setItemAnimator(null);
        row.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setClipChildren(false);
        return new RowHolder(row, header, list);
    }

    @Override public void onBindViewHolder(@NonNull RowHolder h, int position) {
        Feed.Row row = rows.get(position);
        h.header.setText(row.title);
        // Every row's cards line up with the Top 10 cards, which sit just right of their rank numbers.
        h.list.setTag(row.ranked);
        h.list.setPaddingRelative(px(56), h.list.getPaddingTop(),
                h.list.getPaddingEnd(), h.list.getPaddingBottom());
        h.list.setAdapter(new CardAdapter(row, position));
    }

    private CardHolder focusedHolder;
    private Item focusedCard;
    private boolean focusedRated;

    /** The focused card's line again, once something it depends on (its deep link) has arrived. */
    void refreshFocusedCaption() {
        if (focusedHolder == null || focusedCard == null || focusedCard.shuffle || !focusedHolder.frame.hasFocus()) return;
        focusedHolder.title.setText(caption(focusedCard, focusedRated));
    }

    /** Surprise Me: a small glyph and one line at poster width, the full label once it opens out. */
    private void restShuffle(CardHolder h, boolean focused) {
        h.shuffleLabel.setText("Surprise Me");
        h.shuffleLabel.setSingleLine(true);
        h.shuffleLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, focused ? 22 : 15);
        android.graphics.drawable.Drawable g = ctx.getDrawable(R.drawable.ic_shuffle);
        if (g != null) {
            int size = px(focused ? 44 : 36);
            g.setBounds(0, 0, size, size);
        }
        h.shuffleLabel.setCompoundDrawables(null, g, null, null);
        h.shuffleLabel.setCompoundDrawablePadding(px(focused ? 10 : 8));
    }

    private int rankOffset = -1;

    /** How far the "1" card's picture sits from the row's start: so #1's picture, too, lands on the 56dp line. */
    private int firstRankOffset() {
        if (rankOffset < 0) {
            android.text.TextPaint p = new android.text.TextPaint();
            p.setTypeface(Fonts.get(ctx, R.font.outfit_bold));
            p.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 84, ctx.getResources().getDisplayMetrics()));
            rankOffset = Math.max(0, Math.round(p.measureText("1")) - px(RANK_TUCK));
        }
        return rankOffset;
    }

    private int px(float v) {
        return Math.round(v * dp);
    }

    static final class RowHolder extends RecyclerView.ViewHolder {
        final TextView header;
        final RecyclerView list;

        RowHolder(View v, TextView header, RecyclerView list) {
            super(v);
            this.header = header;
            this.list = list;
        }
    }

    // ---- cards ----------------------------------------------------------------------------------

    private final class CardAdapter extends RecyclerView.Adapter<CardHolder> {
        private final Feed.Row row;
        private final int rowIndex;

        CardAdapter(Feed.Row row, int rowIndex) {
            this.row = row;
            this.rowIndex = rowIndex;
        }

        @Override public int getItemCount() {
            return row.items.size();
        }

        @NonNull @Override public CardHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new CardHolder(buildCard());
        }

        @Override public void onBindViewHolder(@NonNull CardHolder h, int position) {
            Item it = row.items.get(position);
            h.rank.setVisibility(row.ranked && it.rank > 0 ? View.VISIBLE : View.GONE);
            h.rank.setText(String.valueOf(it.rank));
            h.title.setText(it.title);
            // In a ranked row the caption starts on the row's 56dp line, under the number, like every other row.
            h.title.setTranslationX(row.ranked && it.rank > 0 ? -firstRankOffset() : 0);
            // No badge over the art: the service goes in the line under the selected card, and in the header.
            h.badge.setVisibility(View.GONE);
            if (it.progress >= 0f) {
                h.progressTrack.setVisibility(View.VISIBLE);
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) h.progress.getLayoutParams();
                lp.width = Math.max(px(6), Math.round(it.progress * (CARD_W * dp - px(24))));
                h.progress.setLayoutParams(lp);
            } else {
                h.progressTrack.setVisibility(View.GONE);
            }
            // Cover cards (Disney+ style): a portrait poster at rest, the wide picture and details once focused.
            // Surprise Me is a cover card too, so it sits in the row the same way: tall at rest, wide when focused.
            boolean cover = it.shuffle || it.poster != null && !it.poster.isEmpty();
            h.cover = cover;
            h.wideTitle.setVisibility(View.GONE);
            setFrameWidth(h, cover ? POSTER_W : CARD_W, cover ? COVER_H : CARD_H);
            h.title.setVisibility(cover ? View.INVISIBLE : View.VISIBLE);
            if (it.shuffle) {
                h.title.setText(it.title);
                restShuffle(h, false);
            } else if (cover) {
                h.title.setText(caption(it, rated(row)));
                h.wideTitle.setText(it.title);
                images.load(it.poster, px(POSTER_W), h.image);
            } else if (!it.shuffle) {
                images.load(it.image, Math.round(CARD_W * dp), h.image);
            }
            h.frame.setContentDescription(describe(it, row));
            h.frame.setOnClickListener(v -> {
                if (it.shuffle) listener.onShuffle(row);
                else listener.onClicked(it);
            });
            h.frame.setOnLongClickListener(v -> {
                if (it.shuffle || it.tmdbId == 0) return false;
                listener.onLongPressed(it, v);
                return true;
            });
            h.shuffleLabel.setVisibility(it.shuffle ? View.VISIBLE : View.GONE);
            if (it.shuffle) {
                h.image.setImageResource(R.drawable.shuffle_tile);
                h.badge.setVisibility(View.GONE);
            }
            h.frame.setOnKeyListener((v, keyCode, event) -> {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    return listener.onVertical(rowIndex, keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                }
                if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                if (event.getAction() == KeyEvent.ACTION_DOWN) step(h, keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return true;
            });
            h.frame.setOnFocusChangeListener((v, focused) -> {
                if (focused) {
                    focusedHolder = h;
                    focusedCard = it;
                    focusedRated = rated(row);
                    parkAtStart(h);
                    remembered.put(row.title, h.getBindingAdapterPosition());
                }
                if (h.cover) {
                    growTo(h, focused ? WIDE_W : POSTER_W);
                    h.title.setVisibility(focused && !it.shuffle ? View.VISIBLE : View.INVISIBLE);
                    h.title.setTextColor(0xE6FFFFFF);
                    if (it.shuffle) {
                        restShuffle(h, focused);
                    } else {
                        h.wideTitle.setVisibility(focused ? View.VISIBLE : View.GONE);
                        images.load(focused ? it.image : it.poster, px(focused ? WIDE_W : POSTER_W), h.image, true);
                    }
                } else {
                    float s = focused ? 1.06f : 1f;
                    h.frame.setPivotX(0);
                    h.frame.setPivotY(h.frame.getHeight());
                    h.frame.animate().scaleX(s).scaleY(s).translationZ(focused ? px(14) : 0).setDuration(160).start();
                    h.title.setTextColor(focused ? 0xFFFFFFFF : 0xB3FFFFFF);
                    h.title.setText(focused ? caption(it, rated(row)) : it.title);
                }
                if (h.cover) h.frame.animate().translationZ(focused ? px(14) : 0).setDuration(160).start();
                if (focused) listener.onFocused(rowIndex, it);
                if (trailer != null) {
                    if (focused) trailer.focus(it, h.frame);
                    else if (trailer.on(h.frame)) trailer.stop();
                }
            });
        }
    }

    /**
     * Left/Right move to the next card in this row only (never another row, never wrapping), even when that card is
     * not laid out yet: a growing cover card leaves the default focus search guessing.
     */
    private void step(CardHolder h, int by) {
        if (!(h.itemView.getParent() instanceof RecyclerView)) return;
        RecyclerView rv = (RecyclerView) h.itemView.getParent();
        RecyclerView.Adapter<?> a = rv.getAdapter();
        int target = h.getBindingAdapterPosition() + by;
        if (a == null || target < 0 || target >= a.getItemCount()) {
            // The end of the row: a small nudge, so the press isn't simply lost.
            View f = h.frame;
            f.animate().cancel();
            f.animate().translationX(px(8) * by).setDuration(90).withEndAction(() ->
                    f.animate().translationX(0).setDuration(140).start()).start();
            return;
        }
        RecyclerView.ViewHolder t = rv.findViewHolderForAdapterPosition(target);
        if (t instanceof CardHolder) {
            ((CardHolder) t).frame.requestFocus();
            return;
        }
        rv.scrollToPosition(target);
        rv.post(() -> {
            RecyclerView.ViewHolder late = rv.findViewHolderForAdapterPosition(target);
            if (late instanceof CardHolder) ((CardHolder) late).frame.requestFocus();
        });
    }

    /**
     * The line under a focused card says what OK will do, and little else (the hero above has the rest):
     * "▶ Play on Netflix" when it opens the title itself, "↗ Open Prime Video" when that app can only be opened at
     * its home, "▶ Resume on Disney+" for something part-watched. Then the year at most.
     */
    static String caption(Item it) {
        return caption(it, false);
    }

    static String caption(Item it, boolean rated) {
        String sub = it.subtitle == null ? "" : it.subtitle;
        if (it.pkg != null) {
            // Watch Next: the app opens straight at the episode. One verb per state across the row, then the episode;
            // the service is the logo in the hero just above.
            java.util.regex.Matcher ep = java.util.regex.Pattern.compile("^S(\\d+) · E(\\d+)").matcher(sub);
            String at = ep.find() ? "S" + ep.group(1) + " E" + ep.group(2) : "";
            String verb = it.progress > 0f ? "▶  Resume" : at.isEmpty() ? "▶  Play" : "▶  Play Next";
            return at.isEmpty() ? verb : verb + "  ·  " + at;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\b(19|20)\\d\\d\\b").matcher(sub);
        String year = m.find() ? m.group() : "";
        if (it.service == null) return year;
        String lead = it.link != null ? "▶  Play on " + it.service.name : "↗  Open " + it.service.name;
        // Family and seasonal films carry their Australian rating: "▶ Play on Disney+ · PG · 2021".
        if (rated && it.cert != null && !it.cert.isEmpty()) lead = lead + " · " + it.cert;
        return Text.dots(year.isEmpty() ? lead : lead + " · " + year);
    }

    /** Rows whose cards show the film's rating: Family Movie Night and the season's films. */
    static boolean rated(Feed.Row row) {
        return row.title.equals("Family Movie Night") || Moments.isSeasonRow(row.title);
    }

    /** What TalkBack reads for a card: the title, its service and details, and how far through it is. */
    private static String describe(Item it, Feed.Row row) {
        if (it.shuffle) return "Surprise Me. Spins Family Movie Night for one film";
        StringBuilder b = new StringBuilder();
        if (row.ranked && it.rank > 0) b.append("Number ").append(it.rank).append(", ");
        b.append(it.title);
        if (it.service != null) b.append(", on ").append(it.service.name);
        if (it.subtitle != null && !it.subtitle.isEmpty()) b.append(", ").append(it.subtitle.replace("·", ","));
        if (it.progress >= 0f) b.append(", ").append(Math.round(it.progress * 100)).append(" percent watched");
        return b.toString();
    }

    /** Where every row's focused picture starts, from the row's left edge. */
    private int cardX(RecyclerView rv) {
        // The first thing in each row starts on the 56dp line: the picture, or a Top 10 number with its card after it.
        return Boolean.TRUE.equals(rv.getTag()) ? px(56) + firstRankOffset() : px(56);
    }

    /** The picture's left edge inside its card (past the rank number, if any). */
    private static int frameOffset(CardHolder h) {
        int x = 0;
        for (View v = h.frame; v != null && v != h.itemView; v = (View) v.getParent()) x += v.getLeft();
        return x;
    }

    private void hidePassed(RecyclerView rv) {
        int edge = cardX(rv) - px(8);
        for (int i = 0; i < rv.getChildCount(); i++) {
            View c = rv.getChildAt(i);
            float x = c.getX() + c.getWidth();
            c.setAlpha(x <= edge ? 0f : x < rv.getPaddingLeft() + px(40) && c.getX() < edge ? 0.25f : 1f);
        }
    }

    /** The focused card sits at the row's left edge, as on Disney+, so a card that grows to the right always fits. */
    private void parkAtStart(CardHolder h) {
        if (!(h.itemView.getParent() instanceof RecyclerView)) return;
        RecyclerView rv = (RecyclerView) h.itemView.getParent();
        // The picture, not the rank number in front of it, parks at the row's line (cardX).
        int dx = h.itemView.getLeft() + frameOffset(h) - cardX(rv);
        if (dx != 0) rv.smoothScrollBy(dx, 0);
    }

    /** A row that scrolls only when parkAtStart says so. */
    private static final class RowLayoutManager extends LinearLayoutManager {
        RowLayoutManager(Context ctx) {
            super(ctx, HORIZONTAL, false);
        }

        @Override public boolean requestChildRectangleOnScreen(@NonNull RecyclerView parent, @NonNull View child,
                                                              @NonNull android.graphics.Rect rect, boolean immediate,
                                                              boolean focusedChildVisible) {
            return false;
        }
    }

    static final int CARD_W = 220, CARD_H = 124;
    /** Room a Top 10 rank number takes in front of its card, in dp. */
    static final int RANK_ROOM = 34;
    /** How far a Top 10 number tucks under its card: a little, so even a narrow "1" stays readable. */
    static final int RANK_TUCK = 4;
    /** Cover cards: poster at rest, wide when focused, the same height either way. */
    static final int COVER_H = 168, POSTER_W = 112, WIDE_W = 299;

    private void setFrameWidth(CardHolder h, int wDp, int hDp) {
        if (h.grow != null) h.grow.cancel();
        ViewGroup.LayoutParams lp = h.frame.getLayoutParams();
        lp.width = px(wDp);
        lp.height = px(hDp);
        h.frame.setLayoutParams(lp);
        ViewGroup.LayoutParams tl = h.title.getLayoutParams();
        tl.width = px(wDp);
        h.title.setLayoutParams(tl);
        h.frame.animate().cancel();
        h.frame.setScaleX(1f);
        h.frame.setScaleY(1f);
        h.frame.setTranslationZ(0);
    }

    /** Animates the card's width; the row lays out around it as it grows, as Disney+ does. */
    private void growTo(CardHolder h, int wDp) {
        if (h.grow != null) h.grow.cancel();
        ViewGroup.LayoutParams lp = h.frame.getLayoutParams();
        h.grow = android.animation.ValueAnimator.ofInt(h.frame.getWidth() > 0 ? h.frame.getWidth() : lp.width, px(wDp));
        h.grow.setDuration(180);
        h.grow.setInterpolator(new android.view.animation.DecelerateInterpolator());
        h.grow.addUpdateListener(a -> {
            lp.width = (int) a.getAnimatedValue();
            h.frame.setLayoutParams(lp);
            // The details line follows the card's width, or a poster's column would be as wide as a focused card.
            ViewGroup.LayoutParams tl = h.title.getLayoutParams();
            tl.width = lp.width;
            h.title.setLayoutParams(tl);
        });
        h.grow.start();
    }

    private View buildCard() {
        LinearLayout outer = new LinearLayout(ctx);
        outer.setOrientation(LinearLayout.HORIZONTAL);
        outer.setGravity(Gravity.BOTTOM);
        outer.setClipChildren(false);
        RecyclerView.LayoutParams olp = new RecyclerView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.setMarginEnd(px(22));
        outer.setLayoutParams(olp);

        // Apple TV's Top 10 look: a big rank number tucked behind the card's left edge.
        TextView rank = new TextView(ctx);
        rank.setTextColor(0xD9FFFFFF);
        rank.setTextSize(TypedValue.COMPLEX_UNIT_SP, 84);
        rank.setTypeface(Fonts.get(ctx, R.font.outfit_bold));
        rank.setIncludeFontPadding(false);
        rank.setShadowLayer(16, 0, 4, 0x99000000);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMarginEnd(-px(RANK_TUCK));
        rlp.bottomMargin = px(18);
        outer.addView(rank, rlp);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        outer.addView(col);

        FrameLayout frame = new FrameLayout(ctx);
        frame.setFocusable(true);
        frame.setFocusableInTouchMode(true);
        frame.setBackgroundResource(R.drawable.card_bg);
        frame.setForeground(ctx.getDrawable(R.drawable.card_focus));
        frame.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 12 * dp);
            }
        });
        frame.setClipToOutline(true);
        col.addView(frame, new LinearLayout.LayoutParams(px(CARD_W), px(CARD_H)));

        ImageView image = new ImageView(ctx);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView badge = new TextView(ctx);
        badge.setBackgroundResource(R.drawable.badge);
        badge.setTextColor(0xFFFFFFFF);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        badge.setPadding(px(6), px(2), px(6), px(2));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        blp.setMargins(px(8), px(8), 0, 0);
        frame.addView(badge, blp);

        // The title over the wide picture of a focused cover card, bottom left, as Disney+ puts its logos.
        TextView wideTitle = new TextView(ctx);
        wideTitle.setTextColor(0xFFFFFFFF);
        wideTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        wideTitle.setTypeface(Fonts.get(ctx, R.font.outfit_semibold));
        wideTitle.setShadowLayer(14, 0, 2, 0xE6000000);
        wideTitle.setMaxLines(2);
        wideTitle.setEllipsize(TextUtils.TruncateAt.END);
        wideTitle.setPadding(px(14), px(30), px(14), px(12));
        wideTitle.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xB3000000, 0x00000000}));
        wideTitle.setVisibility(View.GONE);
        frame.addView(wideTitle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        TextView shuffleLabel = new TextView(ctx);
        shuffleLabel.setText("Surprise Me");
        // A shuffle mark above the words, drawn like the app's other glyphs rather than an emoji.
        shuffleLabel.setCompoundDrawablesWithIntrinsicBounds(null, ctx.getDrawable(R.drawable.ic_shuffle), null, null);
        shuffleLabel.setCompoundDrawablePadding(px(8));
        shuffleLabel.setLineSpacing(0, 1.05f);
        shuffleLabel.setTextColor(0xFFFFFFFF);
        shuffleLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        shuffleLabel.setTypeface(Fonts.get(ctx, R.font.outfit_semibold));
        shuffleLabel.setGravity(Gravity.CENTER);
        shuffleLabel.setVisibility(View.GONE);
        frame.addView(shuffleLabel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        FrameLayout track = new FrameLayout(ctx);
        track.setBackgroundColor(0x66FFFFFF);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(4), Gravity.BOTTOM);
        tlp.setMargins(px(12), 0, px(12), px(10));
        frame.addView(track, tlp);
        View bar = new View(ctx);
        bar.setBackgroundColor(0xFFFFFFFF);
        track.addView(bar, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView title = new TextView(ctx);
        title.setTextColor(0xB3FFFFFF);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(Fonts.get(ctx, R.font.outfit_regular));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(px(CARD_W), ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.topMargin = px(10);
        col.addView(title, tl);

        CardHolder.tags(outer, rank, frame, image, badge, track, bar, title, shuffleLabel, wideTitle);
        return outer;
    }

    static final class CardHolder extends RecyclerView.ViewHolder {
        final TextView rank, badge, title, shuffleLabel, wideTitle;
        boolean cover;
        android.animation.ValueAnimator grow;
        final FrameLayout frame, progressTrack;
        final ImageView image;
        final View progress;

        CardHolder(View v) {
            super(v);
            Object[] t = (Object[]) v.getTag();
            rank = (TextView) t[0];
            frame = (FrameLayout) t[1];
            image = (ImageView) t[2];
            badge = (TextView) t[3];
            progressTrack = (FrameLayout) t[4];
            progress = (View) t[5];
            title = (TextView) t[6];
            shuffleLabel = (TextView) t[7];
            wideTitle = (TextView) t[8];
        }

        static void tags(View outer, Object... parts) {
            outer.setTag(parts);
        }
    }
}

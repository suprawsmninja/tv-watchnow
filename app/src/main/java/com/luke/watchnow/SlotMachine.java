package com.luke.watchnow;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;

/**
 * "Surprise Me": a fruit-machine reel that spins through Family Movie Night and slows to a stop on one film.
 * OK watches it; Left or Right spins again; Back closes.
 */
final class SlotMachine {
    private final Activity activity;
    private final Images images;
    private final List<Item> films;
    private final Consumer<Item> onPick;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private final float dp;
    private Dialog dialog;
    private ImageView reel;
    private TextView title, hint;
    private int at;
    private boolean spinning;
    private Item picked;

    SlotMachine(Activity activity, Images images, List<Item> films, Consumer<Item> onPick) {
        this.activity = activity;
        this.images = images;
        // Spin over the films OK can start straight away, when there are enough of them for a good spin.
        List<Item> linked = new ArrayList<>();
        for (Item f : films) if (f.link != null) linked.add(f);
        this.films = linked.size() >= MIN_LINKED ? linked : new ArrayList<>(films);
        this.onPick = onPick;
        this.dp = activity.getResources().getDisplayMetrics().density;
    }

    void show() {
        if (films.isEmpty()) return;
        dialog = new Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        Window w = dialog.getWindow();
        if (w != null) w.setBackgroundDrawable(new ColorDrawable(0xFF060608));

        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        // The stack is about 450dp of the screen's 540, centred: 45dp clear of the top and bottom edges.

        TextView heading = text(18, 0xD9FFFFFF);
        heading.setText("TONIGHT’S PICK");
        heading.setTypeface(Fonts.get(activity, R.font.outfit_semibold));
        heading.setLetterSpacing(0.14f);
        col.addView(heading);

        // The reel: one 16:9 window onto the film strip, in a gold arcade frame. The picture slides inside a dark
        // window clipped to the frame, so a drop never shows the gold behind it.
        FrameLayout frame = new FrameLayout(activity);
        GradientDrawable gold = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFFFFD54F, 0xFFFF8F00});
        gold.setCornerRadius(px(22));
        frame.setBackground(gold);
        frame.setPadding(px(4), px(4), px(4), px(4));
        frame.setElevation(px(18));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(px(REEL_W + 8), px(REEL_H + 8));
        flp.topMargin = px(18);
        col.addView(frame, flp);
        FrameLayout window = new FrameLayout(activity);
        window.setBackgroundColor(0xFF111111);
        window.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 18 * dp);
            }
        });
        window.setClipToOutline(true);
        frame.addView(window, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        reel = new ImageView(activity);
        reel.setScaleType(ImageView.ScaleType.CENTER_CROP);
        reel.setScaleX(OVERSCAN);
        reel.setScaleY(OVERSCAN);   // a little larger than the window, so the drop never shows its edge
        window.addView(reel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        title = text(28, 0xFFFFFFFF);
        title.setTypeface(Fonts.get(activity, R.font.outfit_semibold));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = px(20);
        col.addView(title, tlp);
        hint = text(19, 0xB3FFFFFF);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = px(6);
        col.addView(hint, hlp);

        // Landed: the film's details, then Play (focused) and Spin Again, as the empty-search screen offers its two.
        buttons = new LinearLayout(activity);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setVisibility(View.INVISIBLE);
        play = pill();
        again = pill();
        again.setText("Spin Again");
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.setMarginStart(px(16));
        buttons.addView(play);
        buttons.addView(again, alp);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = px(20);
        col.addView(buttons, blp);
        play.setOnClickListener(v -> {
            if (picked == null) return;
            dialog.dismiss();
            onPick.accept(picked);
        });
        again.setOnClickListener(v -> spin());

        // Behind it all: the film it lands on, blurred and dim, so the screen has the colour of tonight's pick.
        FrameLayout root = new FrameLayout(activity);
        glow = new ImageView(activity);
        glow.setScaleType(ImageView.ScaleType.CENTER_CROP);
        glow.setAlpha(0f);
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            glow.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(90f, 90f, android.graphics.Shader.TileMode.CLAMP));
        }
        root.addView(glow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dialog.setContentView(root);
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK) return false;
            // While the reel turns, the remote does nothing; once it lands, the two buttons take focus as usual.
            return spinning;
        });
        dialog.setOnDismissListener(d -> main.removeCallbacksAndMessages(null));
        dialog.show();
        // Every frame of the reel ready before it turns, so a step never waits on a picture.
        for (Item f : films) images.load(f.image, px(REEL_W), new ImageView(activity));
        at = random.nextInt(films.size());
        spin();
    }

    /** About 4 seconds: fast at first, slowing to a stop, then a bump as it lands. */
    private void spin() {
        spinning = true;
        picked = null;
        // While it turns, a quiet line says so: the remote is resting, not ignored.
        hint.setText("Spinning…");
        buttons.animate().cancel();
        buttons.setAlpha(0f);
        buttons.setVisibility(View.INVISIBLE);
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            // Animations off: no flashing reel, straight to tonight's film.
            at = (at + 1 + random.nextInt(films.size())) % films.size();
            Item it = films.get(at);
            images.load(it.image, px(REEL_W), reel);
            title.setText(it.title);
            land(it);
            return;
        }
        int steps = 20 + random.nextInt(Math.min(films.size(), 12));
        step(0, steps);
    }

    /** Step i of n: 40ms apart at first, easing out (cubic) to about half a second for the last few. */
    private void step(int i, int n) {
        at = (at + 1) % films.size();
        Item it = films.get(at);
        images.load(it.image, px(REEL_W), reel, true);   // the last frame stays up if this one isn't ready
        title.setText(it.title);
        if (i % 4 == 0 || n - i < 4) backdrop(it);
        double t = (double) i / n;
        long delay = Math.round(40 + 460 * t * t * t);
        reel.setTranslationY(-px(8));
        reel.animate().translationY(0).setDuration(Math.min(delay, 220)).start();
        if (i >= n) {
            land(it);
            return;
        }
        main.postDelayed(() -> step(i + 1, n), delay);
    }

    private void land(Item it) {
        spinning = false;
        picked = it;
        reel.animate().cancel();
        reel.setTranslationY(0);   // the cancelled drop would otherwise leave the picture short of the frame
        reel.setScaleX(OVERSCAN * 1.08f);
        reel.setScaleY(OVERSCAN * 1.08f);
        reel.animate().scaleX(OVERSCAN).scaleY(OVERSCAN).setDuration(380).start();
        hint.setText(Text.dots(it.service != null ? it.service.name + " · " + it.subtitle : it.subtitle));
        // The same promise as the row's caption: Play only when OK opens the film itself.
        play.setText(it.service == null ? "▶  Play" : it.link != null ? "▶  Play on " + it.service.name : "↗  Open " + it.service.name);
        backdrop(it);
        buttons.setVisibility(View.VISIBLE);
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) buttons.animate().alpha(1f).setDuration(220).start();
        else buttons.setAlpha(1f);
        play.requestFocus();
    }

    private static final int REEL_W = 432, REEL_H = 243;
    private static final float OVERSCAN = 1.08f;
    static final int MIN_LINKED = 6;
    private ImageView glow;

    /** The blurred colour behind the machine follows the reel, from the first frame, settling on the pick. */
    private void backdrop(Item it) {
        images.load(it.backdrop != null ? it.backdrop : it.image, px(480), glow, true);
        if (glow.getAlpha() < 0.3f) {
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) glow.animate().alpha(0.3f).setDuration(400).start();
            else glow.setAlpha(0.3f);
        }
    }
    private LinearLayout buttons;
    private TextView play, again;

    /** The app's glass pill: frosted at rest, white when focused. */
    private TextView pill() {
        TextView t = new TextView(activity);
        t.setBackgroundResource(R.drawable.pill_bg);
        t.setTextColor(activity.getColorStateList(R.color.pill_text));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        t.setTypeface(Fonts.get(activity, R.font.outfit_medium));
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(px(200));
        t.setPadding(px(28), px(12), px(28), px(12));
        t.setFocusable(true);
        t.setClickable(true);
        return t;
    }

    private TextView text(int sp, int color) {
        TextView t = new TextView(activity);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Fonts.get(activity, R.font.outfit_regular));
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        return t;
    }

    private int px(float v) {
        return Math.round(v * dp);
    }
}

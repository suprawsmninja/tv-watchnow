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
        this.films = new ArrayList<>(films);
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

        TextView heading = text(18, 0xB3FFFFFF);
        heading.setText("FAMILY MOVIE NIGHT");
        heading.setTypeface(Fonts.get(activity, R.font.outfit_semibold));
        heading.setLetterSpacing(0.14f);
        col.addView(heading);

        // The reel: one window onto the film strip, in a gold arcade frame.
        FrameLayout frame = new FrameLayout(activity);
        GradientDrawable gold = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFFFFD54F, 0xFFFF8F00});
        gold.setCornerRadius(px(22));
        frame.setBackground(gold);
        frame.setPadding(px(5), px(5), px(5), px(5));
        frame.setElevation(px(18));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(px(520), px(298));
        flp.topMargin = px(20);
        col.addView(frame, flp);
        reel = new ImageView(activity);
        reel.setScaleType(ImageView.ScaleType.CENTER_CROP);
        reel.setBackgroundColor(0xFF111111);
        reel.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 18 * dp);
            }
        });
        reel.setClipToOutline(true);
        frame.addView(reel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        title = text(30, 0xFFFFFFFF);
        title.setTypeface(Fonts.get(activity, R.font.outfit_semibold));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = px(22);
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
        blp.topMargin = px(22);
        col.addView(buttons, blp);
        play.setOnClickListener(v -> {
            if (picked == null) return;
            dialog.dismiss();
            onPick.accept(picked);
        });
        again.setOnClickListener(v -> spin());

        dialog.setContentView(col);
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK) return false;
            // While the reel turns, the remote does nothing; once it lands, the two buttons take focus as usual.
            return spinning;
        });
        dialog.setOnDismissListener(d -> main.removeCallbacksAndMessages(null));
        dialog.show();
        at = random.nextInt(films.size());
        spin();
    }

    /** About 3 seconds: fast at first, each step a little slower, then a bump as it lands. */
    private void spin() {
        spinning = true;
        picked = null;
        hint.setText("");
        buttons.setVisibility(View.INVISIBLE);
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            // Animations off: no flashing reel, straight to tonight's film.
            at = (at + 1 + random.nextInt(films.size())) % films.size();
            Item it = films.get(at);
            images.load(it.image, px(520), reel);
            title.setText(it.title);
            land(it);
            return;
        }
        int steps = 18 + random.nextInt(films.size() + 4);
        step(steps, 45);
    }

    private void step(int left, long delay) {
        at = (at + 1) % films.size();
        Item it = films.get(at);
        images.load(it.image, px(520), reel);
        title.setText(it.title);
        reel.setTranslationY(-px(24));
        reel.animate().translationY(0).setDuration(Math.min(delay, 220)).start();
        if (left <= 0) {
            land(it);
            return;
        }
        long next = left < 6 ? (long) (delay * 1.45) : (long) (delay * 1.07);
        main.postDelayed(() -> step(left - 1, next), delay);
    }

    private void land(Item it) {
        spinning = false;
        picked = it;
        reel.animate().cancel();
        reel.setTranslationY(0);   // the cancelled drop would otherwise leave the picture short of the frame
        reel.setScaleX(1.08f);
        reel.setScaleY(1.08f);
        reel.animate().scaleX(1f).scaleY(1f).setDuration(380).start();
        hint.setText(Text.dots(it.service != null ? it.service.name + " · " + it.subtitle : it.subtitle));
        play.setText(it.service != null ? "▶  Play on " + it.service.name : "▶  Play");
        buttons.setVisibility(View.VISIBLE);
        play.requestFocus();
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

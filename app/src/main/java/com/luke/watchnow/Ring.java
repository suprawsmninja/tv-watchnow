package com.luke.watchnow;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/** A thin white ring that turns while Watch Now is busy: big enough to see from the sofa. */
public final class Ring extends View {
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();

    public Ring(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        float w = 3.5f * ctx.getResources().getDisplayMetrics().density;
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeWidth(w);
        track.setColor(0x40FFFFFF);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeWidth(w);
        arc.setStrokeCap(Paint.Cap.ROUND);
        arc.setColor(0xE6FFFFFF);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onDraw(Canvas c) {
        float inset = track.getStrokeWidth();
        box.set(inset, inset, getWidth() - inset, getHeight() - inset);
        c.drawOval(box, track);
        // One turn every 0.9 s; with animations switched off it simply stands still.
        boolean moving = android.animation.ValueAnimator.areAnimatorsEnabled();
        float start = moving ? (android.os.SystemClock.uptimeMillis() % 900) / 900f * 360f : -90f;
        c.drawArc(box, start, 100f, false, arc);
        if (moving && isShown()) postInvalidateOnAnimation();
    }

    @Override protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (visibility == VISIBLE) invalidate();
    }
}

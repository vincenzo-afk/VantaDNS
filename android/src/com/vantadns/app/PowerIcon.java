package com.vantadns.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Power symbol drawn on canvas, so it never depends on the device font having the glyph. */
final class PowerIcon extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();

    PowerIcon(Context ctx) {
        super(ctx);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    void setColor(int color) {
        if (paint.getColor() == color) return;
        paint.setColor(color);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        float s = Math.min(getWidth(), getHeight()), cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = s * 0.2f;
        paint.setStrokeWidth(s * 0.045f);
        arc.set(cx - r, cy - r, cx + r, cy + r);
        c.drawArc(arc, -60, 300, false, paint);
        c.drawLine(cx, cy - r * 1.25f, cx, cy - r * 0.15f, paint);
    }
}

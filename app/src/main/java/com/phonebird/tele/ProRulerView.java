package com.phonebird.tele;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;

public final class ProRulerView extends View {
    public interface OnIndexChangeListener {
        void onIndexChanged(int index, boolean fromUser);
    }

    private final Paint minorTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint majorTickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint needlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float tickStepPx;
    private float majorTickHalfH;
    private float minorTickHalfH;
    private float needleHalfH;

    private int count = 1;
    private int majorInterval = 3;
    private int selectedIndex = 0;
    private float scrollIdx = 0f;
    private boolean dragging = false;
    private float lastX = 0f;

    private OnIndexChangeListener listener;

    public ProRulerView(Context context) {
        this(context, null);
    }

    public ProRulerView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    private void init(Context context) {
        float dp = context.getResources().getDisplayMetrics().density;
        tickStepPx = 14f * dp;
        minorTickHalfH = 5f * dp;
        majorTickHalfH = 8.5f * dp;
        needleHalfH = 12f * dp;

        minorTickPaint.setColor(0xFFFFFFFF);
        minorTickPaint.setStrokeWidth(Math.max(1.5f, 1.3f * dp));
        minorTickPaint.setStrokeCap(Paint.Cap.ROUND);

        majorTickPaint.setColor(0xFFFFFFFF);
        majorTickPaint.setStrokeWidth(Math.max(2f, 1.8f * dp));
        majorTickPaint.setStrokeCap(Paint.Cap.ROUND);

        needlePaint.setColor(0xFFFF8A00);
        needlePaint.setStrokeWidth(Math.max(3f, 2.5f * dp));
        needlePaint.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setOnIndexChangeListener(OnIndexChangeListener listener) {
        this.listener = listener;
    }

    public void configure(int count, int initialIndex, int majorInterval) {
        this.count = Math.max(1, count);
        this.majorInterval = Math.max(1, majorInterval);
        this.selectedIndex = clampIndex(initialIndex);
        this.scrollIdx = this.selectedIndex;
        invalidate();
    }

    public void setSelectedIndex(int index) {
        int clamped = clampIndex(index);
        if (!dragging) {
            this.selectedIndex = clamped;
            this.scrollIdx = clamped;
            invalidate();
        }
    }

    public int getSelectedIndex() {
        return selectedIndex;
    }

    public boolean isDragging() {
        return dragging;
    }

    private int clampIndex(int idx) {
        return Math.max(0, Math.min(Math.max(0, count - 1), idx));
    }

    static float computeNextScrollIndex(float current, float dx, float tickStepPx, int count) {
        if (count <= 1 || tickStepPx <= 0f) return 0f;
        return StabMath.clamp(current - dx / tickStepPx, 0f, Math.max(0, count - 1));
    }

    static float computeTickX(float cx, int index, float scrollIdx, float tickStepPx) {
        return cx + (index - scrollIdx) * tickStepPx;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (count <= 1) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                lastX = event.getX();
                ViewParent parent = getParent();
                if (parent != null) {
                    parent.requestDisallowInterceptTouchEvent(true);
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                float x = event.getX();
                float dx = x - lastX;
                lastX = x;
                scrollIdx = computeNextScrollIndex(scrollIdx, dx, tickStepPx, count);
                int newIdx = clampIndex(Math.round(scrollIdx));
                if (newIdx != selectedIndex) {
                    selectedIndex = newIdx;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    if (listener != null) {
                        listener.onIndexChanged(selectedIndex, true);
                    }
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                scrollIdx = selectedIndex;
                invalidate();
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float halfVis = cx / tickStepPx + 2f;
        int startIdx = Math.max(0, (int) Math.floor(scrollIdx - halfVis));
        int endIdx = Math.min(count - 1, (int) Math.ceil(scrollIdx + halfVis));

        for (int i = startIdx; i <= endIdx; i++) {
            float x = computeTickX(cx, i, scrollIdx, tickStepPx);
            float distFrac = Math.min(1f, Math.abs(x - cx) / Math.max(1f, cx));
            float edgeFade = distFrac > 0.72f
                    ? Math.max(0f, (1f - distFrac) / 0.28f)
                    : 1f;
            if (edgeFade <= 0.02f) continue;

            boolean isMajor = (i % majorInterval == 0);
            float halfH = isMajor ? majorTickHalfH : minorTickHalfH;
            int baseAlpha = isMajor ? 225 : 105;
            Paint p = isMajor ? majorTickPaint : minorTickPaint;
            p.setAlpha(Math.max(0, Math.min(255, Math.round(baseAlpha * edgeFade))));
            canvas.drawLine(x, cy - halfH, x, cy + halfH, p);
        }

        canvas.drawLine(cx, cy - needleHalfH, cx, cy + needleHalfH, needlePaint);
    }
}

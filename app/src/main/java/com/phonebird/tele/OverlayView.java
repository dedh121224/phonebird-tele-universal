package com.phonebird.tele;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.camera2.CaptureResult;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import java.util.Locale;

public final class OverlayView extends View {
    private final Paint crosshairPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint frameBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint evTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint evKnobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lockPillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lockPillTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint birdPrimaryPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint birdHeadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint birdCandidatePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint birdTagBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint birdTagTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private volatile boolean showOverlay = true;
    private volatile boolean aeLocked = false;
    private volatile boolean afLocked = false;
    private volatile boolean birdTrackEnabled = false;
    private volatile BirdTrackCore.TrackSnapshot birdSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
    private volatile int birdAfState = -1;
    private volatile String birdRuntimeBadge = "";
    private volatile BirdTracker birdTrackerRef = null;
    private volatile String line1 = "";
    private volatile String line2 = "";
    private volatile String line3 = "";
    private volatile String line4 = "";
    private volatile String line5 = "";
    private volatile String line6 = "";
    private volatile boolean showLine6 = false;
    private volatile float xUsage = 0f;
    private volatile float yUsage = 0f;
    private volatile Rect viewportRect = null;

    private volatile float focusTapX = -1f;
    private volatile float focusTapY = -1f;
    private volatile boolean focusHasAf = true;
    private volatile boolean focusEvAdjustable = true;
    private volatile float focusEvBias = 0f;
    private volatile String focusLabel = "AF/AE";
    private volatile int focusColor = 0xFFFFD54F;
    private volatile long focusTapDeadlineMs = 0L;
    private volatile long birdEvDeadlineMs = 0L;
    private volatile boolean birdEvAdjustable = true;
    private volatile float birdEvBias = 0f;

    private final RectF tmpRect = new RectF();

    public OverlayView(Context context) {
        this(context, null);
    }

    public OverlayView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        crosshairPaint.setColor(0xBBFFFFFF);
        crosshairPaint.setStrokeWidth(2.5f);
        crosshairPaint.setStyle(Paint.Style.STROKE);

        frameBorderPaint.setColor(0x55FFFFFF);
        frameBorderPaint.setStrokeWidth(2f);
        frameBorderPaint.setStyle(Paint.Style.STROKE);

        barBgPaint.setColor(0x66000000);
        barBgPaint.setStyle(Paint.Style.FILL);

        barFillPaint.setColor(0xFF4CAF50);
        barFillPaint.setStyle(Paint.Style.FILL);

        textBgPaint.setColor(0x88000000);
        textBgPaint.setStyle(Paint.Style.FILL);

        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(26f);
        textPaint.setTypeface(android.graphics.Typeface.MONOSPACE);

        focusPaint.setColor(0xFFFFD54F);
        focusPaint.setStrokeWidth(4.5f);
        focusPaint.setStyle(Paint.Style.STROKE);

        focusLabelPaint.setColor(0xFFFFD54F);
        focusLabelPaint.setTextSize(24f);
        focusLabelPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);

        evTrackPaint.setColor(0xCCFFFFFF);
        evTrackPaint.setStrokeWidth(4f);
        evTrackPaint.setStyle(Paint.Style.STROKE);

        evKnobPaint.setColor(0xFFFFD54F);
        evKnobPaint.setStyle(Paint.Style.FILL);

        lockPillBgPaint.setColor(0xBB181818);
        lockPillBgPaint.setStyle(Paint.Style.FILL);

        lockPillTextPaint.setTextSize(26f);
        lockPillTextPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);

        birdPrimaryPaint.setColor(0xFFFF3B30);
        birdPrimaryPaint.setStrokeWidth(5.5f);
        birdPrimaryPaint.setStyle(Paint.Style.STROKE);
        birdPrimaryPaint.setStrokeCap(Paint.Cap.SQUARE);

        birdHeadPaint.setColor(0xDDFF3B30);
        birdHeadPaint.setStrokeWidth(2.2f);
        birdHeadPaint.setStyle(Paint.Style.STROKE);

        birdCandidatePaint.setColor(0x99FFFFFF);
        birdCandidatePaint.setStrokeWidth(2.5f);
        birdCandidatePaint.setStyle(Paint.Style.STROKE);

        birdTagBgPaint.setColor(0xB8121212);
        birdTagBgPaint.setStyle(Paint.Style.FILL);

        birdTagTextPaint.setColor(0xFFFF3B30);
        birdTagTextPaint.setTextSize(23f);
        birdTagTextPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    }

    public void setShowOverlay(boolean show) {
        this.showOverlay = show;
        postInvalidate();
    }

    public void setBirdTrackState(boolean enabled, BirdTrackCore.TrackSnapshot snapshot, int afState) {
        this.birdTrackEnabled = enabled;
        this.birdSnapshot = (snapshot != null) ? snapshot : BirdTrackCore.TrackSnapshot.EMPTY;
        this.birdAfState = afState;
        postInvalidate();
    }

    public void setBirdTracker(BirdTracker tracker) {
        this.birdTrackerRef = tracker;
    }

    public void setBirdRuntimeBadge(String badge) {
        this.birdRuntimeBadge = (badge != null) ? badge : "";
        if (this.showOverlay) {
            postInvalidate();
        }
    }

    public void setLockIndicators(boolean aeLocked, boolean afLocked) {
        this.aeLocked = aeLocked;
        this.afLocked = afLocked;
        postInvalidate();
    }

    public void showFocusMeterIndicator(float x, float y, boolean hasAf, float evBias, boolean evAdjustable) {
        showFocusMeterIndicator(x, y, hasAf, evBias, evAdjustable,
                hasAf ? "AF/AE" : "AE測光",
                hasAf ? 0xFFFFD54F : 0xFF4DD0E1);
    }

    public void showFocusMeterIndicator(
            float x,
            float y,
            boolean hasAf,
            float evBias,
            boolean evAdjustable,
            String customLabel,
            int customColor) {
        focusTapX = x;
        focusTapY = y;
        focusHasAf = hasAf;
        focusEvBias = StabMath.clamp(evBias, -3.0f, 3.0f);
        focusEvAdjustable = evAdjustable;
        focusLabel = customLabel != null ? customLabel : (hasAf ? "AF/AE" : "AE測光");
        focusColor = customColor;
        focusTapDeadlineMs = SystemClock.uptimeMillis() + 3500L;
        postInvalidate();
    }

    public void showBirdEvControl(float evBias, boolean evAdjustable) {
        birdEvBias = StabMath.clamp(evBias, -3.0f, 3.0f);
        birdEvAdjustable = evAdjustable;
        birdEvDeadlineMs = SystemClock.uptimeMillis() + 4500L;
        focusTapDeadlineMs = 0L;
        postInvalidate();
    }

    public boolean isBirdEvControlVisible() {
        return birdTrackEnabled && birdSnapshot != null && birdSnapshot.hasPrimary
                && SystemClock.uptimeMillis() < birdEvDeadlineMs;
    }

    public boolean hasActiveBirdPrimary() {
        return birdTrackEnabled && birdSnapshot != null && birdSnapshot.hasPrimary;
    }

    public void clearBirdEvControl() {
        birdEvDeadlineMs = 0L;
        postInvalidate();
    }

    public void updateMeterEvDisplay(float evBias) {
        float clamped = StabMath.clamp(evBias, -3.0f, 3.0f);
        focusEvBias = clamped;
        birdEvBias = clamped;
        long now = SystemClock.uptimeMillis();
        if (now < focusTapDeadlineMs) {
            focusTapDeadlineMs = now + 3500L;
        }
        if (now < birdEvDeadlineMs) {
            birdEvDeadlineMs = now + 4500L;
        }
        postInvalidate();
    }

    public boolean isFocusIndicatorVisible() {
        return SystemClock.uptimeMillis() < focusTapDeadlineMs && focusTapX >= 0f && focusTapY >= 0f;
    }

    public void clearFocusIndicator() {
        focusTapDeadlineMs = 0L;
        postInvalidate();
    }

    public void postTelemetry(
            StabParams p,
            FrameMeta meta,
            float dx,
            float dy,
            float rollDeg,
            float mx,
            float my,
            float fps,
            Rect vp) {
        if (vp != null) {
            postTelemetry(p, meta, dx, dy, rollDeg, mx, my, fps, vp.left, vp.top, vp.right, vp.bottom);
        } else {
            this.viewportRect = null;
            postTelemetryInternal(p, meta, dx, dy, rollDeg, mx, my, fps);
        }
    }

    public void postTelemetry(
            StabParams p,
            FrameMeta meta,
            float dx,
            float dy,
            float rollDeg,
            float mx,
            float my,
            float fps,
            int vpLeft,
            int vpTop,
            int vpRight,
            int vpBottom) {
        Rect curVp = this.viewportRect;
        if (curVp == null || curVp.left != vpLeft || curVp.top != vpTop
                || curVp.right != vpRight || curVp.bottom != vpBottom) {
            this.viewportRect = new Rect(vpLeft, vpTop, vpRight, vpBottom);
        }
        postTelemetryInternal(p, meta, dx, dy, rollDeg, mx, my, fps);
    }

    private void postTelemetryInternal(
            StabParams p,
            FrameMeta meta,
            float dx,
            float dy,
            float rollDeg,
            float mx,
            float my,
            float fps) {
        this.showOverlay = p.showOverlay;
        this.birdTrackEnabled = p.birdTrackEnabled;
        this.birdAfState = meta.afState;
        float xRatio = mx > 0.5f ? Math.min(1f, Math.abs(dx) / mx) : 0f;
        float yRatio = my > 0.5f ? Math.min(1f, Math.abs(dy) / my) : 0f;
        this.xUsage = xRatio;
        this.yUsage = yRatio;

        if (p.showOverlay) {
            float equivMm = p.currentEquivFocalMm();
            float tcEquiv = equivMm * p.tcFactor;
            float effCropZ = p.effectiveCropZ();
            float totalEquiv = tcEquiv * effCropZ;

            String physId = meta.activePhysicalId.isEmpty() ? meta.openCameraId : meta.activePhysicalId;
            String expectedPhys = p.currentPhysicalId();
            String capStr = p.captureMode == StabParams.MODE_VIDEO ? "錄" : "拍";
            String idPart = p.currentAccessMode() == StabParams.ACCESS_PHYSICAL_ID
                    ? ("實體ID:" + meta.openCameraId)
                    : ("邏輯ID:" + meta.openCameraId + "/" + physId);
            boolean isTeleLens = (p.currentEquivFocalMm() >= 50f);
            String warn = "";
            if (p.currentAccessMode() == StabParams.ACCESS_LOGICAL_ZOOM) {
                if (!expectedPhys.isEmpty() && !meta.activePhysicalId.isEmpty() && !meta.activePhysicalId.equals(expectedPhys)) {
                    warn = " [⚠切鏡→ID:" + meta.activePhysicalId + "]";
                } else if (isTeleLens && meta.focalLengthMm > 0f && meta.focalLengthMm < 10f) {
                    warn = " [⚠切回廣角]";
                }
            }
            this.line1 = String.format(Locale.US,
                    "[%s]%s·%s (%s) f=%.1fmm Z:%.2fx%s",
                    capStr, p.activeLensLabel(), p.currentSlotLabel(), idPart,
                    meta.focalLengthMm, meta.zoomRatio, warn);

            this.line2 = String.format(Locale.US,
                    "等效:%.0f×%.2f=%.0fmm ×%.2f預覽≈%.0fmm %s %dx%d",
                    equivMm, p.tcFactor, tcEquiv, effCropZ, totalEquiv,
                    p.captureMode == StabParams.MODE_VIDEO ? p.videoAspectLabel() : p.photoAspectLabel(),
                    meta.streamW, meta.streamH);

            String expStr = StabParams.formatShutterNs(meta.exposureTimeNs);
            String aeMode = p.exposureModeShortLabel();
            String evPart = (!p.isFullManualExposure() && (!p.evAuto || Math.abs(p.evBias) > 0.05f))
                    ? (" " + StabParams.formatEvThirdStop(p.effectiveEvBias()) + "EV")
                    : "";
            String eisLabel;
            if (p.eisMode == StabParams.EIS_OFF) {
                eisLabel = "EIS:關";
            } else if (p.eisMode == StabParams.EIS_LOCKED) {
                eisLabel = "EIS:鎖定";
            } else {
                eisLabel = "EIS:標準";
            }
            this.line3 = String.format(Locale.US,
                    "%s%s %s f/%.1f ISO:%d %.0ffps | %s g:%.0f%%",
                    aeMode, evPart, expStr, meta.aperture, meta.iso, fps, eisLabel, p.gainFine * 100f);

            this.line4 = String.format(Locale.US,
                    "dx:%+.0fpx(%.0f%%) dy:%+.0fpx(%.0f%%) r:%+.1f° | %s %s",
                    dx, xRatio * 100f, dy, yRatio * 100f, rollDeg,
                    CameraController.shouldApplyUserNrAndEdge(p) ? p.edgeModeLabel() : "ISP:多幀自動",
                    p.colorProfileLabel());

            this.line5 = "TS:" + meta.timestampSourceLabel()
                    + (meta.isHighSpeedActive ? (" [HS " + p.videoFps + "fps直錄]") : "")
                    + (p.videoHlg10Input && p.captureMode == StabParams.MODE_VIDEO ? " [HLG10]" : "");
            BirdTracker bt = this.birdTrackerRef;
            BirdTracker.RuntimeStatus bs = (p.birdTrackEnabled && bt != null) ? bt.getRuntimeStatus() : null;
            if (bs != null) {
                this.line6 = bs.toHudLine(this.birdSnapshot);
                this.showLine6 = true;
            } else {
                this.line6 = "";
                this.showLine6 = false;
            }
        }
        postInvalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        Rect vp = this.viewportRect;
        if (vp != null && vp.width() > 0 && vp.height() > 0) {
            canvas.drawRect(vp, frameBorderPaint);
        }

        // Crosshair at viewport center (falls back to view center)
        float cx = (vp != null && vp.width() > 0) ? vp.exactCenterX() : w * 0.5f;
        float cy = (vp != null && vp.height() > 0) ? vp.exactCenterY() : h * 0.5f;
        float gap = 14f;
        float len = 34f;
        canvas.drawLine(cx - len, cy, cx - gap, cy, crosshairPaint);
        canvas.drawLine(cx + gap, cy, cx + len, cy, crosshairPaint);
        canvas.drawLine(cx, cy - len, cx, cy - gap, crosshairPaint);
        canvas.drawLine(cx, cy + gap, cx, cy + len, crosshairPaint);
        canvas.drawCircle(cx, cy, 4f, crosshairPaint);

        long now = SystemClock.uptimeMillis();
        if (now < focusTapDeadlineMs && focusTapX >= 0f && focusTapY >= 0f) {
            int color = focusColor;
            focusPaint.setColor(color);
            focusLabelPaint.setColor(color);
            evKnobPaint.setColor(color);

            float r = 52f;
            float cr = 18f;
            float l = focusTapX - r;
            float t = focusTapY - r;
            float ri = focusTapX + r;
            float b = focusTapY + r;
            // Corner brackets
            canvas.drawLine(l, t, l + cr, t, focusPaint);
            canvas.drawLine(l, t, l, t + cr, focusPaint);
            canvas.drawLine(ri - cr, t, ri, t, focusPaint);
            canvas.drawLine(ri, t, ri, t + cr, focusPaint);
            canvas.drawLine(l, b, l + cr, b, focusPaint);
            canvas.drawLine(l, b - cr, l, b, focusPaint);
            canvas.drawLine(ri - cr, b, ri, b, focusPaint);
            canvas.drawLine(ri, b - cr, ri, b, focusPaint);

            String tag = focusLabel;
            canvas.drawText(tag, l, Math.max(26f, t - 10f), focusLabelPaint);

            if (focusEvAdjustable) {
                boolean flipLeft = (focusTapX + r + 84f > w);
                float trackX = flipLeft ? (focusTapX - r - 26f) : (focusTapX + r + 26f);
                float trackH = 150f;
                float y0 = StabMath.clamp(focusTapY - trackH * 0.5f, 36f, Math.max(36f, h - trackH - 36f));
                float y1 = y0 + trackH;
                canvas.drawLine(trackX, y0, trackX, y1, evTrackPaint);

                float frac = (3.0f - StabMath.clamp(focusEvBias, -3.0f, 3.0f)) / 6.0f; // +3 top, -3 bottom
                float knobY = y0 + frac * trackH;
                canvas.drawCircle(trackX, knobY, 10f, evKnobPaint);
                canvas.drawCircle(trackX, knobY, 15f, focusPaint);

                String evStr = StabParams.formatEvThirdStop(focusEvBias);
                float evTextX = flipLeft ? (trackX - 72f) : (trackX + 18f);
                canvas.drawText(evStr, evTextX, knobY + 8f, focusLabelPaint);
            }
            postInvalidateDelayed(120L);
        }

        boolean portrait = h > w;
        if (aeLocked || afLocked) {
            float pillTop = portrait ? 20f : 96f;
            float pillH = 38f;
            float cursorX = w * 0.5f;
            String aeText = aeLocked ? "🔒 AE 測光鎖定" : null;
            String afText = afLocked ? "🔒 AF 對焦鎖定" : null;
            float aeW = aeText != null ? (lockPillTextPaint.measureText(aeText) + 26f) : 0f;
            float afW = afText != null ? (lockPillTextPaint.measureText(afText) + 26f) : 0f;
            float totalW = aeW + afW + ((aeText != null && afText != null) ? 12f : 0f);
            float startX = cursorX - totalW * 0.5f;
            if (aeText != null) {
                tmpRect.set(startX, pillTop, startX + aeW, pillTop + pillH);
                canvas.drawRoundRect(tmpRect, 18f, 18f, lockPillBgPaint);
                lockPillTextPaint.setColor(0xFFFF8A00);
                canvas.drawText(aeText, startX + 13f, pillTop + 27f, lockPillTextPaint);
                startX += aeW + 12f;
            }
            if (afText != null) {
                tmpRect.set(startX, pillTop, startX + afW, pillTop + pillH);
                canvas.drawRoundRect(tmpRect, 18f, 18f, lockPillBgPaint);
                lockPillTextPaint.setColor(0xFF26C6DA);
                canvas.drawText(afText, startX + 13f, pillTop + 27f, lockPillTextPaint);
            }
        }

        drawBirdTrackingOverlay(canvas, vp);

        if (!showOverlay) return;

        float left = 18f;
        float top = portrait ? 135f : 148f;
        float lineH = 33f;
        float boxW = Math.min(w - 36f, portrait ? w * 0.92f : 960f);
        int lines = showLine6 ? 6 : 5;
        float boxH = lineH * lines + 18f;
        tmpRect.set(left - 10f, top - 28f, left + boxW, top - 28f + boxH);
        canvas.drawRoundRect(tmpRect, 10f, 10f, textBgPaint);

        canvas.drawText(line1, left, top, textPaint);
        canvas.drawText(line2, left, top + lineH, textPaint);
        canvas.drawText(line3, left, top + lineH * 2f, textPaint);
        canvas.drawText(line4, left, top + lineH * 3f, textPaint);
        canvas.drawText(line5, left, top + lineH * 4f, textPaint);
        if (showLine6) {
            canvas.drawText(line6, left, top + lineH * 5f, textPaint);
        }

        float barW = portrait ? 150f : 200f;
        float barH = 12f;
        float barY1 = top - 28f + boxH + 14f;
        float barY2 = barY1 + 24f;
        drawUsageBar(canvas, "X餘量", left, barY1, barW, barH, xUsage);
        drawUsageBar(canvas, "Y餘量", left, barY2, barW, barH, yUsage);
    }

    private void drawUsageBar(Canvas canvas, String label, float x, float y, float w, float h, float ratio) {
        canvas.drawText(label, x, y + h - 1f, textPaint);
        float bx = x + 90f;
        tmpRect.set(bx, y, bx + w, y + h);
        canvas.drawRoundRect(tmpRect, 4f, 4f, barBgPaint);
        float clamped = Math.max(0f, Math.min(1f, ratio));
        if (clamped > 0.85f) {
            barFillPaint.setColor(0xFFFF5252);
        } else if (clamped > 0.65f) {
            barFillPaint.setColor(0xFFFFC107);
        } else {
            barFillPaint.setColor(0xFF4CAF50);
        }
        tmpRect.set(bx, y, bx + w * clamped, y + h);
        canvas.drawRoundRect(tmpRect, 4f, 4f, barFillPaint);
    }

    private void drawBirdTrackingOverlay(Canvas canvas, Rect vp) {
        if (!birdTrackEnabled || vp == null || vp.width() <= 0 || vp.height() <= 0) {
            return;
        }
        BirdTrackCore.TrackSnapshot snap = this.birdSnapshot;
        if (snap == null) {
            return;
        }
        float vpL = vp.left;
        float vpT = vp.top;
        float vpW = vp.width();
        float vpH = vp.height();

        if (snap.candidates != null) {
            for (int i = 0; i < snap.candidates.length; i++) {
                BirdTrackCore.DetectionBox c = snap.candidates[i];
                float cl = vpL + c.left * vpW;
                float ct = vpT + c.top * vpH;
                float cr = vpL + c.right * vpW;
                float cb = vpT + c.bottom * vpH;
                if (cr - cl >= 6f && cb - ct >= 6f) {
                    canvas.drawRect(cl, ct, cr, cb, birdCandidatePaint);
                }
            }
        }

        if (!snap.hasPrimary) {
            return;
        }
        float l = vpL + snap.left * vpW;
        float t = vpT + snap.top * vpH;
        float r = vpL + snap.right * vpW;
        float b = vpT + snap.bottom * vpH;
        float bw = r - l;
        float bh = b - t;
        if (bw < 6f || bh < 6f) {
            return;
        }

        int primaryAlpha = snap.predicting ? 175 : 255;
        birdPrimaryPaint.setAlpha(primaryAlpha);
        float arm = Math.max(18f, Math.min(Math.min(bw, bh) * 0.26f, 44f));
        float armX = Math.min(bw * 0.45f, arm);
        float armY = Math.min(bh * 0.45f, arm);

        // Red L-corner brackets
        canvas.drawLine(l, t, l + armX, t, birdPrimaryPaint);
        canvas.drawLine(l, t, l, t + armY, birdPrimaryPaint);
        canvas.drawLine(r - armX, t, r, t, birdPrimaryPaint);
        canvas.drawLine(r, t, r, t + armY, birdPrimaryPaint);
        canvas.drawLine(l, b, l + armX, b, birdPrimaryPaint);
        canvas.drawLine(l, b - armY, l, b, birdPrimaryPaint);
        canvas.drawLine(r - armX, b, r, b, birdPrimaryPaint);
        canvas.drawLine(r, b - armY, r, b, birdPrimaryPaint);

        // Head/eye-priority sub-box (cyan when real AI eye/head locked, amber/white when geometric fallback)
        float hx = vpL + snap.headX * vpW;
        float hy = vpT + snap.headY * vpH;
        float headHalf = Math.max(12f, Math.min(Math.min(bw, bh) * 0.16f, 28f));
        headHalf = Math.min(headHalf, Math.min(bw * 0.35f, bh * 0.35f));
        birdHeadPaint.setColor(snap.hasAiHead ? 0xFF00E5FF : 0xFFFFD54F);
        birdHeadPaint.setStyle(Paint.Style.STROKE);
        birdHeadPaint.setAlpha(snap.predicting ? 150 : 225);
        canvas.drawRect(hx - headHalf, hy - headHalf, hx + headHalf, hy + headHalf, birdHeadPaint);
        birdHeadPaint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(hx, hy, snap.hasAiHead ? 4.5f : 4f, birdHeadPaint);

        // Top-left tag: BIRD 86% + AF convergence
        int pct = Math.max(0, Math.min(100, Math.round(snap.score * 100f)));
        String afTag;
        int tagColor;
        if (snap.predicting) {
            afTag = " 預測";
            tagColor = 0xFFFFB74D;
        } else if (birdAfState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED
                || birdAfState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED) {
            afTag = " ●AF";
            tagColor = 0xFF4CAF50;
        } else if (birdAfState == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN
                || birdAfState == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN) {
            afTag = " ◌AF";
            tagColor = 0xFFFFC107;
        } else {
            afTag = " ○AF";
            tagColor = 0xFFFF3B30;
        }
        String eyeTag = snap.hasAiHead ? " 眼" : "";
        String motionTag = snap.fastMotion ? " 飛" : "";
        String label = "BIRD " + pct + "%" + eyeTag + motionTag + afTag;
        float textW = birdTagTextPaint.measureText(label);
        float tagH = 30f;
        float tagL = Math.max(vpL + 4f, l);
        float tagT = Math.max(vpT + 4f, t - tagH - 6f);
        tmpRect.set(tagL, tagT, tagL + textW + 14f, tagT + tagH);
        canvas.drawRoundRect(tmpRect, 6f, 6f, birdTagBgPaint);
        birdTagTextPaint.setColor(tagColor);
        canvas.drawText(label, tagL + 7f, tagT + 22f, birdTagTextPaint);

        // Draw EV brightness slider next to the bird tracking box when active
        long now = SystemClock.uptimeMillis();
        if (birdEvAdjustable && now < birdEvDeadlineMs) {
            int viewW = getWidth();
            int viewH = getHeight();
            boolean flipLeft = (r + 92f > Math.min(viewW, vpL + vpW));
            float trackX = flipLeft ? Math.max(vpL + 32f, l - 26f) : Math.min(vpL + vpW - 32f, r + 26f);
            float trackH = 150f;
            float midY = 0.5f * (t + b);
            float y0 = StabMath.clamp(midY - trackH * 0.5f, vpT + 36f, Math.max(vpT + 36f, Math.min(viewH, vpT + vpH) - trackH - 36f));
            float y1 = y0 + trackH;
            canvas.drawLine(trackX, y0, trackX, y1, evTrackPaint);

            float frac = (3.0f - StabMath.clamp(birdEvBias, -3.0f, 3.0f)) / 6.0f;
            float knobY = y0 + frac * trackH;
            focusPaint.setColor(0xFFFFD54F);
            focusLabelPaint.setColor(0xFFFFD54F);
            evKnobPaint.setColor(0xFFFFD54F);
            canvas.drawCircle(trackX, knobY, 10f, evKnobPaint);
            canvas.drawCircle(trackX, knobY, 15f, focusPaint);

            String evStr = StabParams.formatEvThirdStop(birdEvBias);
            float evTextX = flipLeft ? (trackX - 72f) : (trackX + 18f);
            canvas.drawText(evStr, evTextX, knobY + 8f, focusLabelPaint);
            postInvalidateDelayed(120L);
        }
    }
}

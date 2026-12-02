package com.phonebird.tele;

import android.media.Image;
import android.os.SystemClock;
import android.util.Range;

import java.nio.ByteBuffer;

public final class LumaMeter {
    public static final int MODE_OFF = 0;
    public static final int MODE_AUTO_ISO = 1;
    public static final int MODE_AUTO_SHUTTER = 2;
    public static final int MODE_METER_ONLY = 3;

    public interface ExposureUpdateListener {
        void onExposureAdjusted(int newIso, long newExpNs);
    }

    public interface HighlightEvListener {
        void onAutoHighlightEvChanged(float newBiasEv);
    }

    private static final long MIN_INTERVAL_MS = 100L; // max 10Hz
    private static final long HL_EVAL_INTERVAL_MS = 220L;
    private static final int SAMPLE_STEP = 4;

    private long lastEvalMs = 0L;
    private long lastHlEvalMs = 0L;
    private volatile float autoHighlightEv = 0f;
    private float lastNotifiedHlEv = 0f;
    private volatile HighlightEvListener highlightEvListener;
    private volatile int mode = MODE_OFF;
    private volatile int currentManualIso = 400;
    private volatile long currentManualExpNs = 1_000_000L;
    private volatile int minIso = 50;
    private volatile int maxIso = 6400;
    private volatile long minExpNs = 50_000L;
    private volatile long maxExpNs = 1_000_000_000L;
    private volatile long maxAutoShutterNs = 100_000_000L;
    private volatile float evBias = 0f;
    private volatile float meterNx = 0.5f;
    private volatile float meterNy = 0.5f;
    private volatile float measuredEvDelta = 0f;
    private volatile boolean hasMeasuredEv = false;
    private volatile boolean locked = false;

    public void setSensitivityRange(Range<Integer> range) {
        if (range != null) {
            minIso = Math.max(1, range.getLower());
            maxIso = Math.max(minIso, range.getUpper());
            currentManualIso = clampIso(currentManualIso);
        }
    }

    public void setExposureRange(Range<Long> range) {
        if (range != null) {
            minExpNs = Math.max(1_000L, range.getLower());
            maxExpNs = Math.max(minExpNs, range.getUpper());
            currentManualExpNs = clampAutoExp(currentManualExpNs);
        }
    }

    public void setMaxAutoShutterNs(long maxNs) {
        if (maxNs > 0L) {
            this.maxAutoShutterNs = maxNs;
            currentManualExpNs = clampAutoExp(currentManualExpNs);
        }
    }

    public void configure(int mode, int initIso, long initExpNs, float evBias) {
        this.mode = mode;
        this.evBias = evBias;
        if (initIso > 0) {
            this.currentManualIso = clampIso(initIso);
        }
        if (initExpNs > 0L) {
            this.currentManualExpNs = clampAutoExp(initExpNs);
        }
        if (mode == MODE_OFF) {
            this.hasMeasuredEv = false;
            this.autoHighlightEv = 0f;
            this.lastNotifiedHlEv = 0f;
        }
        this.lastEvalMs = 0L;
    }

    public void updateEvBias(float evBias) {
        this.evBias = evBias;
    }

    public void setMeterPoint(float nx, float ny) {
        this.meterNx = StabMath.clamp(nx, 0.15f, 0.85f);
        this.meterNy = StabMath.clamp(ny, 0.15f, 0.85f);
        this.lastEvalMs = 0L;
    }

    public void resetMeterPoint() {
        this.meterNx = 0.5f;
        this.meterNy = 0.5f;
        this.autoHighlightEv = 0f;
        this.lastNotifiedHlEv = 0f;
        this.lastEvalMs = 0L;
        this.lastHlEvalMs = 0L;
    }

    public void setHighlightEvListener(HighlightEvListener listener) {
        this.highlightEvListener = listener;
    }

    public float getAutoHighlightEv() {
        return autoHighlightEv;
    }

    public void resetAutoHighlightEv() {
        this.autoHighlightEv = 0f;
        this.lastNotifiedHlEv = 0f;
        this.lastHlEvalMs = 0L;
    }

    public int getMode() {
        return mode;
    }

    public int getCurrentManualIso() {
        return currentManualIso;
    }

    public long getCurrentManualExposureNs() {
        return currentManualExpNs;
    }

    public float getMeasuredEvDelta() {
        return measuredEvDelta;
    }

    public boolean hasMeasuredEv() {
        return hasMeasuredEv;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
    }

    public boolean isLocked() {
        return locked;
    }

    public static float computeEvDeltaFromMean(double mean) {
        double ev = Math.log(Math.max(mean, 1.0) / 118.0) / Math.log(2.0);
        return StabMath.clamp((float) ev, -3.0f, 3.0f);
    }

    /**
     * Damped highlight-weighted EV controller for Auto AE scenes:
     * Protects bright stadium lights / neon signs against dark night backgrounds from clipping
     * in CMOS ADC while gently relaxing back toward 0 EV when highlights fit inside headroom.
     */
    public static float evaluateAutoHighlightEvStep(
            float curBiasEv,
            double sceneMean,
            double clip245Frac,
            double clip232Frac) {
        float next = curBiasEv;
        if (sceneMean < 95.0) {
            if (clip245Frac > 0.0008 && sceneMean > 32.0) {
                float step = (clip245Frac > 0.0030) ? -0.45f : -0.30f;
                next = curBiasEv + step;
            } else if (clip232Frac < 0.0003) {
                next = Math.min(0f, curBiasEv + 0.17f);
            }
        } else {
            if (clip245Frac > 0.015) {
                next = Math.max(-0.67f, curBiasEv - 0.25f);
            } else if (clip232Frac < 0.003) {
                next = Math.min(0f, curBiasEv + 0.17f);
            }
        }
        return StabParams.snapEvToThirdStop(StabMath.clamp(next, -1.67f, 0.0f));
    }

    public void processImage(Image image, ExposureUpdateListener listener) {
        try {
            int curMode = this.mode;
            if (curMode == MODE_OFF) return;
            long now = SystemClock.uptimeMillis();
            if (now - lastEvalMs < MIN_INTERVAL_MS) return;
            lastEvalMs = now;

            Image.Plane yPlane = image.getPlanes()[0];
            ByteBuffer buf = yPlane.getBuffer();
            int width = image.getWidth();
            int height = image.getHeight();
            int rowStride = yPlane.getRowStride();
            int pixelStride = yPlane.getPixelStride();

            float cx = meterNx;
            float cy = meterNy;
            int xStart = Math.max(0, (int) (width * (cx - 0.15f)));
            int xEnd = Math.min(width, (int) (width * (cx + 0.15f)));
            int yStart = Math.max(0, (int) (height * (cy - 0.15f)));
            int yEnd = Math.min(height, (int) (height * (cy + 0.15f)));

            long sum = 0L;
            int count = 0;
            int limit = buf.limit();
            for (int y = yStart; y < yEnd; y += SAMPLE_STEP) {
                int rowBase = y * rowStride;
                for (int x = xStart; x < xEnd; x += SAMPLE_STEP) {
                    int idx = rowBase + x * pixelStride;
                    if (idx >= 0 && idx < limit) {
                        sum += (buf.get(idx) & 0xFF);
                        count++;
                    }
                }
            }
            if (count == 0) return;
            double mean = (double) sum / count;
            measuredEvDelta = computeEvDeltaFromMean(mean);
            hasMeasuredEv = true;

            if (!this.locked && (now - lastHlEvalMs >= HL_EVAL_INTERVAL_MS)) {
                lastHlEvalMs = now;
                long hlSum = 0L;
                int hlCnt = 0;
                int clip245 = 0;
                int clip232 = 0;
                int hlStep = 6;
                for (int y = 0; y < height; y += hlStep) {
                    int rowBase = y * rowStride;
                    for (int x = 0; x < width; x += hlStep) {
                        int idx = rowBase + x * pixelStride;
                        if (idx >= 0 && idx < limit) {
                            int v = buf.get(idx) & 0xFF;
                            hlSum += v;
                            hlCnt++;
                            if (v >= 245) clip245++;
                            if (v >= 232) clip232++;
                        }
                    }
                }
                if (hlCnt > 0) {
                    double sceneMean = (double) hlSum / hlCnt;
                    double f245 = (double) clip245 / hlCnt;
                    double f232 = (double) clip232 / hlCnt;
                    float nextHl = evaluateAutoHighlightEvStep(autoHighlightEv, sceneMean, f245, f232);
                    autoHighlightEv = nextHl;
                    HighlightEvListener hlListener = this.highlightEvListener;
                    if (hlListener != null && Math.abs(nextHl - lastNotifiedHlEv) >= 0.28f) {
                        lastNotifiedHlEv = nextHl;
                        hlListener.onAutoHighlightEvChanged(nextHl);
                    }
                }
            }

            if (this.locked || listener == null || (curMode != MODE_AUTO_ISO && curMode != MODE_AUTO_SHUTTER)) {
                return;
            }
            double target = 118.0 * Math.pow(2.0, evBias);
            double ratio = StabMath.clamp(target / Math.max(mean, 1.0), 0.5, 2.0);
            double stepRatio = Math.pow(ratio, 0.6);

            if (curMode == MODE_AUTO_ISO) {
                int nextIso = clampIso((int) Math.round(currentManualIso * stepRatio));
                double relDiff = Math.abs(nextIso - currentManualIso) / (double) Math.max(1, currentManualIso);
                if (relDiff > 0.06 && nextIso != currentManualIso) {
                    currentManualIso = nextIso;
                    listener.onExposureAdjusted(currentManualIso, currentManualExpNs);
                }
            } else if (curMode == MODE_AUTO_SHUTTER) {
                long nextExp = clampAutoExp((long) Math.round(currentManualExpNs * stepRatio));
                double relDiff = Math.abs(nextExp - currentManualExpNs) / (double) Math.max(1L, currentManualExpNs);
                if (relDiff > 0.06 && nextExp != currentManualExpNs) {
                    currentManualExpNs = nextExp;
                    listener.onExposureAdjusted(currentManualIso, currentManualExpNs);
                }
            }
        } finally {
            image.close();
        }
    }

    private int clampIso(int iso) {
        return Math.max(minIso, Math.min(maxIso, iso));
    }

    private long clampAutoExp(long expNs) {
        long hi = Math.max(minExpNs, Math.min(maxExpNs, maxAutoShutterNs));
        return Math.max(minExpNs, Math.min(hi, expNs));
    }
}

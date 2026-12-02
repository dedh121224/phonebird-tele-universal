package com.phonebird.tele;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Real-time hybrid visual motion tracker operating on 128x96 upright GL thumbnails.
 * Measures actual post-OIS optical image displacement directly from camera frames so
 * standard and tripod-locked stabilization remain rock-solid without fighting hardware OIS.
 */
public final class VisualStabTracker {
    public static final int THUMB_W = 128;
    public static final int THUMB_H = 96;
    private static final int COARSE_W = 32;
    private static final int COARSE_H = 24;
    private static final int COARSE_RANGE = 5;
    private static final int FINE_RANGE = 3;
    private static final int ANCHOR_FINE_RANGE = 3;

    private final float[] currLuma = new float[THUMB_W * THUMB_H];
    private final float[] prevLuma = new float[THUMB_W * THUMB_H];
    private final float[] anchorLuma = new float[THUMB_W * THUMB_H];
    private final float[] currCoarse = new float[COARSE_W * COARSE_H];
    private final float[] prevCoarse = new float[COARSE_W * COARSE_H];
    private final float[] patchDx = new float[9];
    private final float[] patchDy = new float[9];
    private final float[] matchResult = new float[3];

    private boolean hasPrev = false;
    private boolean hasAnchor = false;
    private long lastTsNs = 0L;
    private int lastSlotKey = Integer.MIN_VALUE;
    private int lastEisMode = StabParams.EIS_OFF;

    private float posX = 0f;
    private float posY = 0f;
    private float smoothX = 0f;
    private float smoothY = 0f;
    private float velEmaX = 0f;
    private float velEmaY = 0f;

    private float confEma = 0f;
    private float anchorPosX = 0f;
    private float anchorPosY = 0f;
    private int anchorMissCount = 0;

    public void reset() {
        hasPrev = false;
        hasAnchor = false;
        lastTsNs = 0L;
        posX = 0f;
        posY = 0f;
        smoothX = 0f;
        smoothY = 0f;
        velEmaX = 0f;
        velEmaY = 0f;
        confEma = 0f;
        anchorPosX = 0f;
        anchorPosY = 0f;
        anchorMissCount = 0;
    }

    public void updateHybrid(
            ByteBuffer rgba128x96,
            long frameTsNs,
            float wd,
            float hd,
            float mx,
            float my,
            int eisMode,
            float gainFine,
            int slotKey,
            float gyroStepX,
            float gyroStepY,
            boolean gyroStepValid,
            float fPxTotal,
            float[] outTxTyConf) {
        if (rgba128x96 == null || rgba128x96.remaining() < THUMB_W * THUMB_H * 4) {
            outTxTyConf[0] = 0f;
            outTxTyConf[1] = 0f;
            outTxTyConf[2] = 0f;
            return;
        }
        int basePos = rgba128x96.position();
        int n = THUMB_W * THUMB_H;
        for (int i = 0; i < n; i++) {
            int off = basePos + (i << 2);
            int r = rgba128x96.get(off) & 0xFF;
            int g = rgba128x96.get(off + 1) & 0xFF;
            int b = rgba128x96.get(off + 2) & 0xFF;
            currLuma[i] = (0.299f * r + 0.587f * g + 0.114f * b) * (1.0f / 255.0f);
        }
        processCurrLuma(
                frameTsNs, wd, hd, mx, my, eisMode, gainFine, slotKey,
                gyroStepX, gyroStepY, gyroStepValid, fPxTotal, outTxTyConf);
    }

    public void updateFromRgbaBuffer(
            ByteBuffer rgba128x96,
            long frameTsNs,
            float wd,
            float hd,
            float mx,
            float my,
            int eisMode,
            float gainFine,
            int slotKey,
            float[] outTxTyConf) {
        updateHybrid(
                rgba128x96, frameTsNs, wd, hd, mx, my, eisMode, gainFine, slotKey,
                0f, 0f, false, Math.max(wd, hd), outTxTyConf);
    }

    public void updateFromLuma(
            float[] newLuma128x96,
            long frameTsNs,
            float wd,
            float hd,
            float mx,
            float my,
            int eisMode,
            float gainFine,
            int slotKey,
            float[] outTxTyConf) {
        if (newLuma128x96 == null || newLuma128x96.length < THUMB_W * THUMB_H) {
            outTxTyConf[0] = 0f;
            outTxTyConf[1] = 0f;
            outTxTyConf[2] = 0f;
            return;
        }
        System.arraycopy(newLuma128x96, 0, currLuma, 0, THUMB_W * THUMB_H);
        processCurrLuma(
                frameTsNs, wd, hd, mx, my, eisMode, gainFine, slotKey,
                0f, 0f, false, Math.max(wd, hd), outTxTyConf);
    }

    private static float softShrink(float val, float db) {
        float a = Math.abs(val);
        return a <= db ? 0f : Math.copySign(a - db, val);
    }

    private void processCurrLuma(
            long frameTsNs,
            float wd,
            float hd,
            float mx,
            float my,
            int eisMode,
            float gainFine,
            int slotKey,
            float gyroStepX,
            float gyroStepY,
            boolean gyroStepValid,
            float fPxTotal,
            float[] outTxTyConf) {
        if (eisMode == StabParams.EIS_OFF || wd <= 0f || hd <= 0f) {
            reset();
            lastSlotKey = slotKey;
            lastEisMode = eisMode;
            outTxTyConf[0] = 0f;
            outTxTyConf[1] = 0f;
            outTxTyConf[2] = 0f;
            return;
        }

        double dt = (lastTsNs > 0L && frameTsNs > lastTsNs) ? (frameTsNs - lastTsNs) * 1e-9 : 0.0;
        if (!hasPrev || slotKey != lastSlotKey || eisMode != lastEisMode || dt > 0.35) {
            reset();
            lastSlotKey = slotKey;
            lastEisMode = eisMode;
            downsampleCoarse(currLuma, currCoarse);
            System.arraycopy(currLuma, 0, prevLuma, 0, currLuma.length);
            System.arraycopy(currCoarse, 0, prevCoarse, 0, currCoarse.length);
            if (eisMode == StabParams.EIS_LOCKED) {
                System.arraycopy(currLuma, 0, anchorLuma, 0, currLuma.length);
                anchorPosX = 0f;
                anchorPosY = 0f;
                anchorMissCount = 0;
                hasAnchor = true;
            }
            hasPrev = true;
            lastTsNs = frameTsNs;
            outTxTyConf[0] = 0f;
            outTxTyConf[1] = 0f;
            outTxTyConf[2] = 0f;
            return;
        }

        lastTsNs = frameTsNs;
        downsampleCoarse(currLuma, currCoarse);

        estimateMotion(prevLuma, prevCoarse, currLuma, currCoarse, 0, 0, matchResult);
        float pxPerThumbX = wd / THUMB_W;
        float pxPerThumbY = hd / THUMB_H;
        float visStepX = matchResult[0] * pxPerThumbX;
        float visStepY = matchResult[1] * pxPerThumbY;
        float conf = matchResult[2];

        float gStepX = gyroStepValid ? gyroStepX : 0f;
        float gStepY = gyroStepValid ? gyroStepY : 0f;

        if (gyroStepValid) {
            float gateX = Math.max(2.5f * pxPerThumbX, 0.25f * Math.max(0f, mx));
            float gateY = Math.max(2.5f * pxPerThumbY, 0.25f * Math.max(0f, my));
            if (Math.abs(visStepX - gStepX) > gateX || Math.abs(visStepY - gStepY) > gateY) {
                conf = 0f;
            }
        }

        float cFrame = (conf > 0.05f) ? conf : 0f;
        float alphaConf = (dt > 1e-4) ? (float) Math.min(1.0, dt / 0.2) : 0f;
        confEma += (cFrame - confEma) * alphaConf;
        float w = (cFrame > 0f)
                ? (gyroStepValid ? StabMath.clamp(confEma * 1.5f, 0f, 1f) : 1.0f)
                : 0f;

        float innX = visStepX - gStepX;
        float innY = visStepY - gStepY;
        if (eisMode == StabParams.EIS_STANDARD) {
            innX = softShrink(innX, 0.10f * pxPerThumbX);
            innY = softShrink(innY, 0.10f * pxPerThumbY);
        }
        float stepX = gStepX + w * innX;
        float stepY = gStepY + w * innY;
        posX += stepX;
        posY += stepY;

        if (dt > 1e-4) {
            float alphaVel = (float) Math.min(1.0, dt / 0.22);
            velEmaX += (stepX / (float) dt - velEmaX) * alphaVel;
            velEmaY += (stepY / (float) dt - velEmaY) * alphaVel;
        }

        if (eisMode == StabParams.EIS_LOCKED) {
            if (!hasAnchor) {
                System.arraycopy(currLuma, 0, anchorLuma, 0, currLuma.length);
                anchorPosX = posX;
                anchorPosY = posY;
                anchorMissCount = 0;
                hasAnchor = true;
            } else {
                int initThumbDx = Math.round((posX - anchorPosX) / pxPerThumbX);
                int initThumbDy = Math.round((posY - anchorPosY) / pxPerThumbY);
                boolean withinRange = Math.abs(initThumbDx) <= 12 && Math.abs(initThumbDy) <= 10;
                if (withinRange && cFrame > 0.15f) {
                    float ac = estimateFinePatches(
                            anchorLuma, currLuma, initThumbDx, initThumbDy, ANCHOR_FINE_RANGE, matchResult);
                    float measX = anchorPosX + matchResult[0] * pxPerThumbX;
                    float measY = anchorPosY + matchResult[1] * pxPerThumbY;
                    double errThumb = Math.hypot(
                            (measX - posX) / pxPerThumbX,
                            (measY - posY) / pxPerThumbY);
                    if (ac > 0.3f && errThumb <= 2.0) {
                        posX += (measX - posX) * 0.5f;
                        posY += (measY - posY) * 0.5f;
                        anchorMissCount = 0;
                    } else {
                        anchorMissCount++;
                    }
                }
                if ((!withinRange || anchorMissCount >= 8) && cFrame > 0.3f) {
                    System.arraycopy(currLuma, 0, anchorLuma, 0, currLuma.length);
                    anchorPosX = posX;
                    anchorPosY = posY;
                    anchorMissCount = 0;
                }
            }
        }

        double tauBase = (eisMode == StabParams.EIS_LOCKED) ? 4.0 : 0.5;
        double fSafe = (fPxTotal > 1f) ? fPxTotal : Math.max(1.0, Math.max(wd, hd));
        double speedRad = Math.hypot(velEmaX, velEmaY) / fSafe;
        double panBlend = StabMath.clamp((speedRad - 0.28) / 0.67, 0.0, 1.0);
        double fastTau = Math.min(tauBase, 0.16);
        double tauEff = tauBase + (fastTau - tauBase) * panBlend;
        float alpha = (dt > 1e-4) ? (float) Math.min(1.0, dt / Math.max(1e-4, tauEff)) : 0f;
        smoothX += (posX - smoothX) * alpha;
        smoothY += (posY - smoothY) * alpha;

        float g = Math.max(0f, gainFine);
        if (g > 1e-4f) {
            float pull = (dt > 1e-4) ? (float) Math.min(1.0, dt / 0.12) : 0f;
            float limX = 0.85f * Math.max(0f, mx) / g;
            float softX = 0.78f * Math.max(0f, mx) / g;
            float diffX = posX - smoothX;
            if (Math.abs(diffX) > limX) {
                smoothX = posX - Math.copySign(limX, diffX);
            } else if (Math.abs(diffX) > softX) {
                float targetX = posX - Math.copySign(softX, diffX);
                smoothX += (targetX - smoothX) * pull;
            }
            float limY = 0.85f * Math.max(0f, my) / g;
            float softY = 0.78f * Math.max(0f, my) / g;
            float diffY = posY - smoothY;
            if (Math.abs(diffY) > limY) {
                smoothY = posY - Math.copySign(limY, diffY);
            } else if (Math.abs(diffY) > softY) {
                float targetY = posY - Math.copySign(softY, diffY);
                smoothY += (targetY - smoothY) * pull;
            }
        }

        float rawTx = -g * (posX - smoothX);
        float rawTy = -g * (posY - smoothY);

        System.arraycopy(currLuma, 0, prevLuma, 0, currLuma.length);
        System.arraycopy(currCoarse, 0, prevCoarse, 0, currCoarse.length);

        outTxTyConf[0] = StabMath.softClampMargin(rawTx, mx);
        outTxTyConf[1] = StabMath.softClampMargin(rawTy, my);
        outTxTyConf[2] = cFrame;
    }

    private static void downsampleCoarse(float[] full, float[] coarse) {
        for (int cy = 0; cy < COARSE_H; cy++) {
            int fy = cy << 2;
            int r0 = fy * THUMB_W;
            int r1 = r0 + THUMB_W;
            int r2 = r1 + THUMB_W;
            int r3 = r2 + THUMB_W;
            int dstRow = cy * COARSE_W;
            for (int cx = 0; cx < COARSE_W; cx++) {
                int fx = cx << 2;
                float sum =
                        full[r0 + fx] + full[r0 + fx + 1] + full[r0 + fx + 2] + full[r0 + fx + 3]
                        + full[r1 + fx] + full[r1 + fx + 1] + full[r1 + fx + 2] + full[r1 + fx + 3]
                        + full[r2 + fx] + full[r2 + fx + 1] + full[r2 + fx + 2] + full[r2 + fx + 3]
                        + full[r3 + fx] + full[r3 + fx + 1] + full[r3 + fx + 2] + full[r3 + fx + 3];
                coarse[dstRow + cx] = sum * 0.0625f;
            }
        }
    }

    private void estimateMotion(
            float[] refFull,
            float[] refCoarse,
            float[] tgtFull,
            float[] tgtCoarse,
            int guessThumbDx,
            int guessThumbDy,
            float[] outDxDyConf) {
        int gxCoarse = guessThumbDx >> 2;
        int gyCoarse = guessThumbDy >> 2;

        float gradSum = 0f;
        int gradCnt = 0;
        for (int y = 5; y < COARSE_H - 5; y++) {
            int row = y * COARSE_W;
            for (int x = 7; x < COARSE_W - 7; x++) {
                float c = refCoarse[row + x];
                gradSum += Math.abs(refCoarse[row + x + 1] - c) + Math.abs(refCoarse[row + COARSE_W + x] - c);
                gradCnt++;
            }
        }
        if (gradCnt == 0 || (gradSum / gradCnt) < 0.006f) {
            outDxDyConf[0] = 0f;
            outDxDyConf[1] = 0f;
            outDxDyConf[2] = 0f;
            return;
        }

        int bestCDx = gxCoarse;
        int bestCDy = gyCoarse;
        float bestCSad = Float.MAX_VALUE;
        for (int dy = -COARSE_RANGE; dy <= COARSE_RANGE; dy++) {
            for (int dx = -COARSE_RANGE; dx <= COARSE_RANGE; dx++) {
                int sdx = gxCoarse + dx;
                int sdy = gyCoarse + dy;
                float sad = 0f;
                int cnt = 0;
                for (int y = 5; y < COARSE_H - 5; y++) {
                    int ty = y + sdy;
                    if (ty < 0 || ty >= COARSE_H) continue;
                    int rRow = y * COARSE_W;
                    int tRow = ty * COARSE_W;
                    for (int x = 7; x < COARSE_W - 7; x++) {
                        int tx = x + sdx;
                        if (tx < 0 || tx >= COARSE_W) continue;
                        sad += Math.abs(tgtCoarse[tRow + tx] - refCoarse[rRow + x]);
                        cnt++;
                    }
                }
                if (cnt >= 32) {
                    float score = (sad / cnt) + 0.00015f * (dx * dx + dy * dy);
                    if (score < bestCSad) {
                        bestCSad = score;
                        bestCDx = sdx;
                        bestCDy = sdy;
                    }
                }
            }
        }

        float conf = estimateFinePatches(refFull, tgtFull, bestCDx * 4, bestCDy * 4, FINE_RANGE, outDxDyConf);
        if (conf <= 0.01f) {
            outDxDyConf[0] = 0f;
            outDxDyConf[1] = 0f;
            outDxDyConf[2] = 0f;
        }
    }

    private float estimateFinePatches(
            float[] refFull,
            float[] tgtFull,
            int baseDx,
            int baseDy,
            int range,
            float[] outDxDyConf) {
        int valid = 0;
        float bestPatchSad = Float.MAX_VALUE;
        for (int py = 0; py < 3; py++) {
            int y0 = 14 + py * 24;
            int y1 = y0 + 20;
            for (int px = 0; px < 3; px++) {
                int x0 = 18 + px * 32;
                int x1 = x0 + 28;

                float gSum = 0f;
                int gCnt = 0;
                for (int y = y0; y < y1; y += 2) {
                    int row = y * THUMB_W;
                    for (int x = x0; x < x1; x += 2) {
                        float v = refFull[row + x];
                        gSum += Math.abs(refFull[row + x + 1] - v) + Math.abs(refFull[row + THUMB_W + x] - v);
                        gCnt++;
                    }
                }
                if (gCnt == 0 || (gSum / gCnt) < 0.008f) {
                    continue;
                }

                int bestDx = baseDx;
                int bestDy = baseDy;
                float bestCost = Float.MAX_VALUE;
                for (int dy = -range; dy <= range; dy++) {
                    for (int dx = -range; dx <= range; dx++) {
                        int sdx = baseDx + dx;
                        int sdy = baseDy + dy;
                        float sad = evalPatchSad(refFull, tgtFull, x0, y0, x1, y1, sdx, sdy);
                        if (sad < bestCost) {
                            bestCost = sad;
                            bestDx = sdx;
                            bestDy = sdy;
                        }
                    }
                }
                if (bestCost > 0.09f) {
                    continue;
                }

                float c0 = bestCost;
                float cL = evalPatchSad(refFull, tgtFull, x0, y0, x1, y1, bestDx - 1, bestDy);
                float cR = evalPatchSad(refFull, tgtFull, x0, y0, x1, y1, bestDx + 1, bestDy);
                float cU = evalPatchSad(refFull, tgtFull, x0, y0, x1, y1, bestDx, bestDy - 1);
                float cD = evalPatchSad(refFull, tgtFull, x0, y0, x1, y1, bestDx, bestDy + 1);

                float subX = 0f;
                float denomX = 2.0f * (cL + cR - 2.0f * c0);
                if (denomX > 1e-4f) {
                    subX = StabMath.clamp((cL - cR) / denomX, -0.45f, 0.45f);
                }
                float subY = 0f;
                float denomY = 2.0f * (cU + cD - 2.0f * c0);
                if (denomY > 1e-4f) {
                    subY = StabMath.clamp((cU - cD) / denomY, -0.45f, 0.45f);
                }

                patchDx[valid] = bestDx + subX;
                patchDy[valid] = bestDy + subY;
                valid++;
                if (bestCost < bestPatchSad) {
                    bestPatchSad = bestCost;
                }
            }
        }

        if (valid < 2) {
            outDxDyConf[2] = 0f;
            return 0f;
        }
        Arrays.sort(patchDx, 0, valid);
        Arrays.sort(patchDy, 0, valid);
        float medX = patchDx[valid / 2];
        float medY = patchDy[valid / 2];
        float conf = StabMath.clamp((valid / 4.0f) * (1.0f - bestPatchSad * 8.0f), 0.15f, 1.0f);
        outDxDyConf[0] = medX;
        outDxDyConf[1] = medY;
        outDxDyConf[2] = conf;
        return conf;
    }

    private static float evalPatchSad(
            float[] refFull,
            float[] tgtFull,
            int x0,
            int y0,
            int x1,
            int y1,
            int dx,
            int dy) {
        float sad = 0f;
        int cnt = 0;
        for (int y = y0; y < y1; y++) {
            int ty = y + dy;
            if (ty < 0 || ty >= THUMB_H) continue;
            int rRow = y * THUMB_W;
            int tRow = ty * THUMB_W;
            for (int x = x0; x < x1; x++) {
                int tx = x + dx;
                if (tx < 0 || tx >= THUMB_W) continue;
                sad += Math.abs(tgtFull[tRow + tx] - refFull[rRow + x]);
                cnt++;
            }
        }
        return cnt >= 48 ? (sad / cnt) : Float.MAX_VALUE;
    }
}

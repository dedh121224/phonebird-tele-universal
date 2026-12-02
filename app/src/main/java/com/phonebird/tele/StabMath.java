package com.phonebird.tele;

public final class StabMath {
    private static final float EQUIV_4_3_WIDTH_MM = 34.6f;

    private StabMath() {}

    public static void mapGyroToScreen(float gx, float gy, float gz, int displayRotDeg, float[] out) {
        int rot = ((displayRotDeg % 360) + 360) % 360;
        switch (rot) {
            case 90:
                out[0] = -gy;
                out[1] = gx;
                break;
            case 180:
                out[0] = -gx;
                out[1] = -gy;
                break;
            case 270:
                out[0] = gy;
                out[1] = -gx;
                break;
            case 0:
            default:
                out[0] = gx;
                out[1] = gy;
                break;
        }
        out[2] = gz;
    }

    public static float computeFocalPx(float wd, float equivFocalMm) {
        return computeFocalPx(wd, wd, equivFocalMm);
    }

    public static float computeFocalPx(float wd, float hd, float equivFocalMm) {
        return Math.max(wd, hd) * equivFocalMm / EQUIV_4_3_WIDTH_MM;
    }

    public static void computeViewportRect(
            int surfaceW,
            int surfaceH,
            float longOverShortAspect,
            boolean isPortrait,
            int[] outRect) {
        if (surfaceW <= 0 || surfaceH <= 0) {
            outRect[0] = 0;
            outRect[1] = 0;
            outRect[2] = Math.max(2, surfaceW);
            outRect[3] = Math.max(2, surfaceH);
            return;
        }
        float targetAspect;
        if (longOverShortAspect <= 0f) {
            targetAspect = (float) surfaceW / (float) surfaceH;
        } else if (isPortrait) {
            targetAspect = 1.0f / longOverShortAspect;
        } else {
            targetAspect = longOverShortAspect;
        }
        float surfAspect = (float) surfaceW / (float) surfaceH;
        int vpW;
        int vpH;
        if (surfAspect > targetAspect) {
            vpH = surfaceH & ~1;
            vpW = Math.round(surfaceH * targetAspect) & ~1;
        } else {
            vpW = surfaceW & ~1;
            vpH = Math.round(surfaceW / targetAspect) & ~1;
        }
        vpW = Math.max(2, Math.min(surfaceW, vpW));
        vpH = Math.max(2, Math.min(surfaceH, vpH));
        outRect[0] = (surfaceW - vpW) / 2;
        outRect[1] = (surfaceH - vpH) / 2;
        outRect[2] = vpW;
        outRect[3] = vpH;
    }

    public static float computeEffectiveGain(float tcFactor, float gainFine, int compMode) {
        if (compMode == StabParams.COMP_FULL) {
            return tcFactor * gainFine;
        }
        return Math.max(0f, tcFactor - 1.0f) * gainFine;
    }

    public static float computeMainEffectiveGain(
            float tcFactor, float gainFine, int compMode, boolean mainHasActiveOis) {
        if (!mainHasActiveOis || compMode == StabParams.COMP_FULL) {
            return tcFactor * gainFine;
        }
        return Math.max(0f, tcFactor - 1.0f) * gainFine;
    }

    public static float computeSubEffectiveGain(float gainFine, int compMode, boolean subHasActiveOis) {
        if (!subHasActiveOis || compMode == StabParams.COMP_FULL) {
            return gainFine;
        }
        return 0f;
    }

    public static float computeScaleK(float wd, float hd, float vw, float vh, float cropZ) {
        if (wd <= 0f || hd <= 0f || vw <= 0f || vh <= 0f) {
            return 1.0f;
        }
        float z = Math.max(1.0f, cropZ);
        return z * Math.max(vw / wd, vh / hd);
    }

    public static float computeMargins(float wd, float hd, float vw, float vh, float cropZ, float[] outMargins) {
        float k = computeScaleK(wd, hd, vw, vh, cropZ);
        outMargins[0] = Math.max(0f, (wd - vw / k) * 0.5f);
        outMargins[1] = Math.max(0f, (hd - vh / k) * 0.5f);
        return k;
    }

    public static long normalizeTimestampToRealtimeNs(
            long sensorTimestampNs,
            int declaredSource,
            long nowRealtimeNs,
            long nowMonoNs) {
        if (sensorTimestampNs <= 0L) {
            return nowRealtimeNs;
        }
        // CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME == 1
        if (declaredSource == 1 && Math.abs(nowRealtimeNs - sensorTimestampNs) < 60_000_000_000L) {
            return sensorTimestampNs;
        }
        long diffBoot = Math.abs(nowRealtimeNs - sensorTimestampNs);
        long diffMono = Math.abs(nowMonoNs - sensorTimestampNs);
        if (diffBoot <= diffMono + 5_000_000L) {
            return sensorTimestampNs;
        }
        return sensorTimestampNs + (nowRealtimeNs - nowMonoNs);
    }

    public static float softClampMargin(float val, float limit) {
        if (limit <= 1e-4f) return 0f;
        float absVal = Math.abs(val);
        float knee = 0.72f * limit;
        if (absVal <= knee) {
            return val;
        }
        float head = Math.max(1e-4f, limit - knee);
        float mapped = knee + head * (float) Math.tanh((absVal - knee) / head);
        return clamp(Math.copySign(mapped, val), -limit, limit);
    }

    public static void stepIntegrator(
            double[] theta,
            double[] s,
            float[] prevOmega,
            float[] currOmega,
            double dtSec,
            double tauSec,
            float fPx,
            float gain,
            float mx,
            float my) {
        stepIntegrator(theta, s, null, prevOmega, currOmega, dtSec, tauSec, fPx, gain, mx, my);
    }

    public static void stepIntegrator(
            double[] theta,
            double[] s,
            double[] omegaMean,
            float[] prevOmega,
            float[] currOmega,
            double dtSec,
            double tauSec,
            float fPx,
            float gain,
            float mx,
            float my) {
        if (dtSec <= 0.0 || dtSec > 0.25) {
            for (int i = 0; i < 3; i++) {
                prevOmega[i] = currOmega[i];
            }
            return;
        }
        for (int i = 0; i < 3; i++) {
            theta[i] += 0.5 * (prevOmega[i] + currOmega[i]) * dtSec;
            prevOmega[i] = currOmega[i];
        }

        smoothAndClampShake(theta, s, omegaMean, currOmega, dtSec, tauSec, fPx, gain, mx, my);
    }

    public static void stepSmoothingOnly(
            double[] theta,
            double[] s,
            float[] currOmega,
            double dtSec,
            double tauSec,
            float fPx,
            float gain,
            float mx,
            float my) {
        stepSmoothingOnly(theta, s, null, currOmega, dtSec, tauSec, fPx, gain, mx, my);
    }

    public static void stepSmoothingOnly(
            double[] theta,
            double[] s,
            double[] omegaMean,
            float[] currOmega,
            double dtSec,
            double tauSec,
            float fPx,
            float gain,
            float mx,
            float my) {
        if (dtSec <= 0.0 || dtSec > 0.25) {
            return;
        }
        smoothAndClampShake(theta, s, omegaMean, currOmega, dtSec, tauSec, fPx, gain, mx, my);
    }

    private static void smoothAndClampShake(
            double[] theta,
            double[] s,
            double[] omegaMean,
            float[] currOmega,
            double dtSec,
            double tauSec,
            float fPx,
            float gain,
            float mx,
            float my) {
        double panSpeed;
        if (omegaMean != null) {
            double alphaVel = Math.min(1.0, dtSec / 0.22);
            for (int i = 0; i < 3; i++) {
                omegaMean[i] += (currOmega[i] - omegaMean[i]) * alphaVel;
            }
            panSpeed = Math.hypot(omegaMean[0], omegaMean[1]);
        } else {
            panSpeed = Math.hypot(currOmega[0], currOmega[1]);
        }
        double panBlend = clamp((panSpeed - 0.28) / (0.95 - 0.28), 0.0, 1.0);
        double fastTau = Math.min(tauSec, 0.16);
        double tauEff = tauSec + (fastTau - tauSec) * panBlend;
        double alpha = Math.min(1.0, dtSec / Math.max(1e-4, tauEff));
        for (int i = 0; i < 3; i++) {
            s[i] += (theta[i] - s[i]) * alpha;
        }

        if (gain > 0f && fPx > 0f) {
            double denom = fPx * gain;
            double limX = 0.85 * mx / denom;
            double limY = 0.85 * my / denom;
            double softX = 0.78 * mx / denom;
            double softY = 0.78 * my / denom;
            double diffY = theta[1] - s[1];
            if (Math.abs(diffY) > limX) {
                s[1] = theta[1] - Math.copySign(limX, diffY);
            } else if (Math.abs(diffY) > softX) {
                double target = theta[1] - Math.copySign(softX, diffY);
                s[1] += (target - s[1]) * Math.min(1.0, dtSec / 0.12);
            }
            double diffX = theta[0] - s[0];
            if (Math.abs(diffX) > limY) {
                s[0] = theta[0] - Math.copySign(limY, diffX);
            } else if (Math.abs(diffX) > softY) {
                double target = theta[0] - Math.copySign(softY, diffX);
                s[0] += (target - s[0]) * Math.min(1.0, dtSec / 0.12);
            }
        }
        double limRoll = Math.toRadians(3.0);
        double diffZ = theta[2] - s[2];
        if (Math.abs(diffZ) > limRoll) {
            s[2] = theta[2] - Math.copySign(limRoll, diffZ);
        }
    }

    public static void stepCriticallyDampedSmoothing(
            double[] theta,
            double[] s2,
            double[] v2,
            double[] omegaMean,
            float[] currOmega,
            double dtSec,
            double tauSec,
            float fPx,
            float gain,
            float mx,
            float my) {
        stepCriticallyDampedSmoothing(
                theta, s2, v2, omegaMean, currOmega,
                dtSec, tauSec, fPx, gain, mx, my,
                StabParams.EIS_DAMPING_BALANCED);
    }

    /**
     * 2nd-order damped smoother with 3 response presets, margin-aware adaptive damping,
     * and focal/screen-velocity adaptive panning threshold.
     */
    public static void stepCriticallyDampedSmoothing(
            double[] theta,
            double[] s2,
            double[] v2,
            double[] omegaMean,
            float[] currOmega,
            double dtSec,
            double tauSec,
            float fPx,
            float gain,
            float mx,
            float my,
            int dampingPreset) {
        if (dtSec <= 0.0 || dtSec > 0.25) {
            return;
        }
        int preset = StabParams.normalizeEisDampingPreset(dampingPreset);
        boolean locked = (tauSec > 1.0);
        double baseTau;
        double fastTau;
        double zeta;
        if (preset == StabParams.EIS_DAMPING_RESPONSIVE) {
            baseTau = locked ? 3.0 : 0.55;
            fastTau = 0.14;
            zeta = 1.0;
        } else if (preset == StabParams.EIS_DAMPING_CINEMATIC) {
            baseTau = locked ? 8.0 : 1.8;
            fastTau = 0.28;
            zeta = 1.05;
        } else {
            baseTau = locked ? 5.0 : 1.0;
            fastTau = 0.20;
            zeta = 1.0;
        }
        fastTau = Math.min(baseTau, fastTau);

        double omegaX = (omegaMean != null) ? omegaMean[0] : (currOmega != null ? currOmega[0] : 0.0);
        double omegaY = (omegaMean != null) ? omegaMean[1] : (currOmega != null ? currOmega[1] : 0.0);
        double panSpeed = Math.hypot(omegaX, omegaY);
        double angBlend = clamp((panSpeed - 0.24) / (0.85 - 0.24), 0.0, 1.0);
        double pxBlend = 0.0;
        double denom = (gain > 0f && fPx > 0f) ? ((double) fPx * gain) : 0.0;
        if (denom > 0.0) {
            double rateX = (mx > 1e-3f) ? (Math.abs(omegaY) * denom / mx) : 0.0;
            double rateY = (my > 1e-3f) ? (Math.abs(omegaX) * denom / my) : 0.0;
            double marginRate = Math.hypot(rateX, rateY);
            pxBlend = clamp((marginRate - 0.80) / (2.80 - 0.80), 0.0, 1.0);
        }
        double panBlend = Math.max(angBlend, pxBlend);
        double tauEff = baseTau + (fastTau - baseTau) * panBlend;
        double marginTau = Math.min(tauEff, Math.max(0.10, fastTau * 0.80));

        int steps = Math.max(1, (int) Math.ceil(dtSec / 0.005));
        double h = dtSec / steps;
        for (int step = 0; step < steps; step++) {
            for (int i = 0; i < 3; i++) {
                double err = theta[i] - s2[i];
                double tauAxis = tauEff;
                double zetaAxis = zeta;
                double mBlend = 0.0;
                if ((i == 0 || i == 1) && denom > 0.0) {
                    double axisMargin = (i == 0) ? my : mx;
                    if (axisMargin > 1e-3) {
                        double frac = Math.abs(err) * denom / axisMargin;
                        if (frac > 0.55) {
                            double u = clamp((frac - 0.55) / (0.85 - 0.55), 0.0, 1.0);
                            mBlend = u * u * (3.0 - 2.0 * u);
                            tauAxis = tauEff + (marginTau - tauEff) * mBlend;
                            zetaAxis = zeta + 0.30 * mBlend;
                        }
                    }
                }
                double wnAxis = 2.0 / Math.max(0.05, tauAxis);
                double acc = wnAxis * wnAxis * err - 2.0 * zetaAxis * wnAxis * v2[i];
                v2[i] += acc * h;
                if (mBlend > 0.0) {
                    v2[i] *= Math.max(0.5, 1.0 - 2.5 * mBlend * h);
                }
                s2[i] += v2[i] * h;
            }
        }

        if (denom > 0.0) {
            if (mx > 1e-3f) {
                double hardX = 0.88 * mx / denom;
                double diffY = theta[1] - s2[1];
                if (Math.abs(diffY) > hardX) {
                    s2[1] = theta[1] - Math.copySign(hardX, diffY);
                    v2[1] *= 0.25;
                }
            }
            if (my > 1e-3f) {
                double hardY = 0.88 * my / denom;
                double diffX = theta[0] - s2[0];
                if (Math.abs(diffX) > hardY) {
                    s2[0] = theta[0] - Math.copySign(hardY, diffX);
                    v2[0] *= 0.25;
                }
            }
        }

        double limRoll = Math.toRadians(3.5);
        double diffZ = theta[2] - s2[2];
        if (Math.abs(diffZ) > limRoll) {
            s2[2] = theta[2] - Math.copySign(limRoll, diffZ);
            v2[2] *= 0.25;
        }
    }

    public static void transformStripVertex(
            float lx,
            float ly,
            int previewRot,
            boolean flipH,
            float scaleK,
            float tx,
            float ty,
            float rollDeg,
            boolean swapRotate90,
            float[] outXY) {
        int rot = ((previewRot % 360) + 360) % 360;
        float rx;
        float ry;
        if (rot == 0) {
            rx = lx;
            ry = ly;
        } else if (rot == 90) {
            rx = -ly;
            ry = lx;
        } else if (rot == 180) {
            rx = -lx;
            ry = -ly;
        } else if (rot == 270) {
            rx = ly;
            ry = -lx;
        } else {
            double rad = Math.toRadians(rot);
            double c = Math.cos(rad);
            double s = Math.sin(rad);
            rx = (float) (lx * c - ly * s);
            ry = (float) (lx * s + ly * c);
        }
        if (flipH) {
            rx = -rx;
        }
        float sx = rx * scaleK;
        float sy = ry * scaleK;
        double rRad = Math.toRadians(rollDeg);
        double rc = Math.cos(rRad);
        double rs = Math.sin(rRad);
        float px = (float) (sx * rc - sy * rs);
        float py = (float) (sx * rs + sy * rc);
        float qx = px + tx * scaleK;
        float qy = py + ty * scaleK;
        if (swapRotate90) {
            outXY[0] = -qy;
            outXY[1] = qx;
        } else {
            outXY[0] = qx;
            outXY[1] = qy;
        }
    }

    public static boolean interpolateShake(
            long[] timestamps,
            double[] theta0,
            double[] theta1,
            double[] theta2,
            double[] s0,
            double[] s1,
            double[] s2,
            int writePos,
            int count,
            int capacity,
            long queryT,
            double[] outShake) {
        if (count <= 0) {
            outShake[0] = 0.0;
            outShake[1] = 0.0;
            outShake[2] = 0.0;
            return false;
        }
        int oldestIdx = (writePos - count + capacity) % capacity;
        int newestIdx = (writePos - 1 + capacity) % capacity;
        if (queryT <= timestamps[oldestIdx]) {
            outShake[0] = theta0[oldestIdx] - s0[oldestIdx];
            outShake[1] = theta1[oldestIdx] - s1[oldestIdx];
            outShake[2] = theta2[oldestIdx] - s2[oldestIdx];
            return true;
        }
        if (queryT >= timestamps[newestIdx]) {
            outShake[0] = theta0[newestIdx] - s0[newestIdx];
            outShake[1] = theta1[newestIdx] - s1[newestIdx];
            outShake[2] = theta2[newestIdx] - s2[newestIdx];
            return true;
        }

        int lo = 0;
        int hi = count - 1;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            int idx = (oldestIdx + mid) % capacity;
            if (timestamps[idx] <= queryT) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        int i0 = (oldestIdx + lo) % capacity;
        int i1 = (oldestIdx + hi) % capacity;
        long t0 = timestamps[i0];
        long t1 = timestamps[i1];
        double a = (t1 > t0) ? (double) (queryT - t0) / (double) (t1 - t0) : 0.0;
        double sh0A = theta0[i0] - s0[i0];
        double sh0B = theta0[i1] - s0[i1];
        double sh1A = theta1[i0] - s1[i0];
        double sh1B = theta1[i1] - s1[i1];
        double sh2A = theta2[i0] - s2[i0];
        double sh2B = theta2[i1] - s2[i1];
        outShake[0] = sh0A + (sh0B - sh0A) * a;
        outShake[1] = sh1A + (sh1B - sh1A) * a;
        outShake[2] = sh2A + (sh2B - sh2A) * a;
        return true;
    }

    public static void computeCorrection(
            double shakeSx,
            double shakeSy,
            double shakeZ,
            float fPx,
            float gain,
            float rollGain,
            float mx,
            float my,
            boolean eisOff,
            boolean invertX,
            boolean invertY,
            boolean invertRoll,
            float[] outCorr) {
        if (eisOff) {
            outCorr[0] = 0f;
            outCorr[1] = 0f;
            outCorr[2] = 0f;
            return;
        }
        float tx = (float) (-gain * fPx * shakeSy);
        float ty = (float) (+gain * fPx * shakeSx);
        float rollDeg = (float) Math.toDegrees(rollGain * shakeZ);

        if (invertX) tx = -tx;
        if (invertY) ty = -ty;
        if (invertRoll) rollDeg = -rollDeg;

        tx = softClampMargin(tx, mx);
        ty = softClampMargin(ty, my);
        outCorr[0] = tx;
        outCorr[1] = ty;
        outCorr[2] = rollDeg;
    }

    public static void computeImageStepFromGyro(
            double dTheta0,
            double dTheta1,
            float fPx,
            float gain,
            boolean invX,
            boolean invY,
            float[] outStep) {
        float[] tmp = new float[3];
        computeCorrection(
                dTheta0, dTheta1, 0.0,
                fPx, gain, 0f,
                1e9f, 1e9f,
                false,
                invX, invY, false,
                tmp);
        outStep[0] = -tmp[0];
        outStep[1] = -tmp[1];
    }

    public static void computeJpegCropRect(
            int jw,
            int jh,
            float wd,
            float hd,
            float vw,
            float vh,
            float cropZ,
            float tx,
            float ty,
            int[] outRect) {
        if (jw <= 0 || jh <= 0 || wd <= 0f || hd <= 0f || vw <= 0f || vh <= 0f) {
            outRect[0] = 0;
            outRect[1] = 0;
            outRect[2] = Math.max(1, jw);
            outRect[3] = Math.max(1, jh);
            return;
        }
        float k = computeScaleK(wd, hd, vw, vh, cropZ);
        float visW = vw / k;
        float visH = vh / k;
        float cxStream = wd * 0.5f - tx;
        float cyStream = hd * 0.5f + ty;

        float s = (float) jw / wd;
        float cxJ = cxStream * s;
        float cyJ = jh * 0.5f + (cyStream - hd * 0.5f) * s;

        int cropW = Math.min(jw, Math.max(2, Math.round(visW * s) & ~1));
        int cropH = Math.min(jh, Math.max(2, Math.round(visH * s) & ~1));
        int left = Math.round(cxJ - cropW * 0.5f);
        int top = Math.round(cyJ - cropH * 0.5f);
        left = Math.max(0, Math.min(jw - cropW, left));
        top = Math.max(0, Math.min(jh - cropH, top));
        outRect[0] = left;
        outRect[1] = top;
        outRect[2] = left + cropW;
        outRect[3] = top + cropH;
    }

    public static void computeJpegAspectCropRect(
            int jw,
            int jh,
            float longOverShortAspect,
            int[] outRect) {
        if (jw <= 0 || jh <= 0) {
            outRect[0] = 0;
            outRect[1] = 0;
            outRect[2] = Math.max(1, jw);
            outRect[3] = Math.max(1, jh);
            return;
        }
        boolean isPortrait = jh > jw;
        float aspect = longOverShortAspect > 0f
                ? longOverShortAspect
                : (isPortrait ? (float) jh / jw : (float) jw / jh);
        float targetAspect = isPortrait ? (1.0f / aspect) : aspect;
        float curAspect = (float) jw / (float) jh;
        if (Math.abs(curAspect - targetAspect) < 0.015f) {
            outRect[0] = 0;
            outRect[1] = 0;
            outRect[2] = jw;
            outRect[3] = jh;
            return;
        }
        int cropW;
        int cropH;
        if (curAspect > targetAspect) {
            cropH = jh & ~1;
            cropW = Math.round(cropH * targetAspect) & ~1;
        } else {
            cropW = jw & ~1;
            cropH = Math.round(cropW / targetAspect) & ~1;
        }
        cropW = Math.max(2, Math.min(jw, cropW));
        cropH = Math.max(2, Math.min(jh, cropH));
        int left = Math.max(0, (jw - cropW) / 2);
        int top = Math.max(0, (jh - cropH) / 2);
        outRect[0] = left;
        outRect[1] = top;
        outRect[2] = left + cropW;
        outRect[3] = top + cropH;
    }

    public static void screenTapToSensorNormalized(
            float touchX,
            float touchY,
            float vw,
            float vh,
            float wd,
            float hd,
            float cropZ,
            float tx,
            float ty,
            int sensorOrientation,
            int displayRotDeg,
            float[] outNorm) {
        float k = computeScaleK(wd, hd, vw, vh, cropZ);
        float vx = touchX - vw * 0.5f;
        float vy = vh * 0.5f - touchY;

        float sxDisp = vx / k - tx;
        float syDisp = vy / k - ty;

        float nxDisp = clamp(0.5f + sxDisp / wd, 0f, 1f);
        float nyDisp = clamp(0.5f - syDisp / hd, 0f, 1f);

        int r = ((sensorOrientation - displayRotDeg) % 360 + 360) % 360;
        float nxSens;
        float nySens;
        switch (r) {
            case 90:
                nxSens = nyDisp;
                nySens = 1.0f - nxDisp;
                break;
            case 180:
                nxSens = 1.0f - nxDisp;
                nySens = 1.0f - nyDisp;
                break;
            case 270:
                nxSens = 1.0f - nyDisp;
                nySens = nxDisp;
                break;
            case 0:
            default:
                nxSens = nxDisp;
                nySens = nyDisp;
                break;
        }
        outNorm[0] = clamp(nxSens, 0f, 1f);
        outNorm[1] = clamp(nySens, 0f, 1f);
    }

    public static void applyZoomToSensorNormalized(float nx, float ny, float zoomRatio, float[] outZoomed) {
        float z = Math.max(1.0f, zoomRatio);
        outZoomed[0] = clamp(0.5f + (nx - 0.5f) / z, 0f, 1f);
        outZoomed[1] = clamp(0.5f + (ny - 0.5f) / z, 0f, 1f);
    }

    public static void computeHdrBracketExposure(
            int baseIso,
            long baseExpNs,
            int minIso,
            int maxIso,
            long minExpNs,
            long maxExpNs,
            int[] outIso,
            long[] outExpNs) {
        int loIso = Math.max(1, minIso);
        int hiIso = Math.max(loIso, maxIso);
        long loExp = Math.max(1_000L, minExpNs);
        long hiExp = Math.max(loExp, maxExpNs);

        int midIso = Math.max(loIso, Math.min(hiIso, baseIso));
        long midExp = Math.max(loExp, Math.min(hiExp, baseExpNs));
        outIso[1] = midIso;
        outExpNs[1] = midExp;

        // [0] Short frame (-1.7 EV, factor 2^-1.7 = 0.307786): shorten shutter first
        double shortTargetProduct = midIso * (double) midExp * 0.307786;
        long shortExp = Math.max(loExp, Math.min(hiExp, Math.round(midExp * 0.307786)));
        int shortIso = (int) Math.round(shortTargetProduct / Math.max(1L, shortExp));
        outIso[0] = Math.max(loIso, Math.min(hiIso, shortIso));
        outExpNs[0] = shortExp;

        // [2] Long frame (+1.3 EV, factor 2^+1.3 = 2.462289): cap handheld shutter at 40ms unless base already slower
        double longTargetProduct = midIso * (double) midExp * 2.462289;
        long longCap = Math.min(hiExp, Math.max(midExp, 40_000_000L));
        long longExp = Math.max(loExp, Math.min(longCap, Math.round(midExp * 2.462289)));
        int longIso = (int) Math.round(longTargetProduct / Math.max(1L, longExp));
        outIso[2] = Math.max(loIso, Math.min(hiIso, longIso));
        outExpNs[2] = longExp;
    }

    public static void computeEvShiftedExposure(
            int baseIso,
            long baseExpNs,
            float deltaEv,
            int minIso,
            int maxIso,
            long minExpNs,
            long maxExpNs,
            long maxShCapNs,
            int[] outIso,
            long[] outExpNs) {
        int loIso = Math.max(1, minIso);
        int hiIso = Math.max(loIso, maxIso);
        long loExp = Math.max(1_000L, minExpNs);
        long hiExp = Math.max(loExp, maxExpNs);

        int bIso = Math.max(loIso, Math.min(hiIso, baseIso));
        long bExp = Math.max(loExp, Math.min(hiExp, baseExpNs));
        double scale = Math.pow(2.0, deltaEv);
        double targetProduct = bIso * (double) bExp * scale;

        // Shift ISO first within [loIso, hiIso], then shift shutter cleanly for overflow
        int iso = (int) Math.max(loIso, Math.min(hiIso, Math.round(bIso * scale)));
        long shCap = Math.min(hiExp, Math.max(bExp, maxShCapNs > 0L ? maxShCapNs : hiExp));
        long exp = Math.round(targetProduct / Math.max(1, iso));
        exp = Math.max(loExp, Math.min(shCap, exp));

        outIso[0] = iso;
        outExpNs[0] = exp;
    }

    public static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }

    public static double clamp(double val, double min, double max) {
        return Math.max(min, Math.min(max, val));
    }

    public static int pickFpsRangeIndex(int[] lowers, int[] uppers, int targetFps, boolean preferVariable) {
        if (lowers == null || uppers == null || lowers.length == 0 || lowers.length != uppers.length) {
            return -1;
        }
        int wanted = Math.min(60, Math.max(24, targetFps));
        if (preferVariable) {
            int bestVar = -1;
            int bestLower = Integer.MAX_VALUE;
            for (int i = 0; i < lowers.length; i++) {
                if (uppers[i] == wanted && lowers[i] < uppers[i]) {
                    if (bestVar < 0 || lowers[i] < bestLower) {
                        bestVar = i;
                        bestLower = lowers[i];
                    }
                }
            }
            if (bestVar >= 0) return bestVar;
        }
        for (int i = 0; i < lowers.length; i++) {
            if (lowers[i] == wanted && uppers[i] == wanted) return i;
        }
        for (int i = 0; i < lowers.length; i++) {
            if (uppers[i] == wanted) return i;
        }
        for (int i = 0; i < lowers.length; i++) {
            if (lowers[i] == 30 && uppers[i] == 30) return i;
        }
        int best = 0;
        for (int i = 1; i < lowers.length; i++) {
            if (uppers[i] <= 60 && uppers[i] >= uppers[best]) {
                best = i;
            }
        }
        return best;
    }

    public static boolean shouldUseAeLockForYuvBurst(
            int stackMode,
            boolean usesManualSensorExposure,
            boolean aeLockUsedManualEvShift) {
        return stackMode == StabParams.STACK_RAW_MFNR
                && !usesManualSensorExposure
                && !aeLockUsedManualEvShift;
    }

    public static void computeFrontCameraRotationAndFlip(
            int devOrientDeg,
            boolean texMirrored,
            int[] outRotAndFlip) {
        int dev = ((devOrientDeg % 360) + 360) % 360;
        if (texMirrored) {
            outRotAndFlip[0] = (360 - dev) % 360;
            outRotAndFlip[1] = 1;
        } else {
            outRotAndFlip[0] = dev;
            outRotAndFlip[1] = 0;
        }
    }

    public static void mapCorrectionToEncodeAxes(
            float tx,
            float ty,
            int previewRot,
            int rearEncRot,
            boolean isFrontUnmirrored,
            float[] outEncTxTy) {
        int deltaRot = isFrontUnmirrored
                ? (((previewRot - rearEncRot) % 360 + 360) % 360)
                : (((rearEncRot - previewRot) % 360 + 360) % 360);
        float rawTx = tx;
        float rawTy = ty;
        if (deltaRot == 90) {
            rawTx = -ty;
            rawTy = tx;
        } else if (deltaRot == 180) {
            rawTx = -tx;
            rawTy = -ty;
        } else if (deltaRot == 270) {
            rawTx = ty;
            rawTy = -tx;
        }
        outEncTxTy[0] = rawTx;
        outEncTxTy[1] = rawTy;
    }

    public static boolean shouldResetTcOnLensTap(float lensEquivFocalMm, float currentTcFactor) {
        return lensEquivFocalMm < 45.0f && Math.abs(currentTcFactor - 1.0f) >= 0.02f;
    }

    public static final int GYRO_BIAS_STATE_SIZE = 6;
    public static final double GYRO_BIAS_MAX_RAD_S = 0.025;
    private static final double GYRO_BIAS_RAW_THRESH_RAD_S = 0.035;
    private static final double GYRO_BIAS_RESIDUAL_THRESH_RAD_S = 0.028;
    private static final double GYRO_BIAS_INST_DEV_MAX_RAD_S = 0.025;
    private static final double GYRO_BIAS_JITTER_THRESH_RAD_S = 0.010;
    private static final double GYRO_BIAS_DWELL_SEC = 0.40;
    private static final double GYRO_BIAS_TAU_SEC = 1.5;

    /**
     * Updates online 3-axis stationary gyroscope bias estimate when angular velocity is low and stable.
     *
     * @param rx raw gyroscope X (rad/s)
     * @param ry raw gyroscope Y (rad/s)
     * @param rz raw gyroscope Z (rad/s)
     * @param dtSec sample delta time in seconds
     * @param bias output 3-axis bias estimate (rad/s), clamped to +-GYRO_BIAS_MAX_RAD_S
     * @param state scratch state of length >= GYRO_BIAS_STATE_SIZE
     * @return true if bias was updated on this sample
     */
    public static boolean updateGyroBiasEstimate(
            float rx,
            float ry,
            float rz,
            double dtSec,
            double[] bias,
            double[] state) {
        if (bias == null || bias.length < 3 || state == null || state.length < GYRO_BIAS_STATE_SIZE) {
            return false;
        }
        if (!Float.isFinite(rx) || !Float.isFinite(ry) || !Float.isFinite(rz)) {
            state[4] = 0.0;
            return false;
        }
        if (state[5] < 0.5) {
            state[0] = rx;
            state[1] = ry;
            state[2] = rz;
            state[3] = 0.0;
            state[4] = 0.0;
            state[5] = 1.0;
            return false;
        }
        if (dtSec <= 0.0 || dtSec > 0.25) {
            state[0] = rx;
            state[1] = ry;
            state[2] = rz;
            state[4] = 0.0;
            return false;
        }

        double dev0 = rx - state[0];
        double dev1 = ry - state[1];
        double dev2 = rz - state[2];
        double devMag = Math.sqrt(dev0 * dev0 + dev1 * dev1 + dev2 * dev2);

        double alphaFast = Math.min(1.0, dtSec / 0.08);
        state[0] += dev0 * alphaFast;
        state[1] += dev1 * alphaFast;
        state[2] += dev2 * alphaFast;

        double alphaJit = Math.min(1.0, dtSec / 0.12);
        state[3] += (devMag - state[3]) * alphaJit;

        double rawMag = Math.sqrt((double) rx * rx + (double) ry * ry + (double) rz * rz);
        double res0 = rx - bias[0];
        double res1 = ry - bias[1];
        double res2 = rz - bias[2];
        double resMag = Math.sqrt(res0 * res0 + res1 * res1 + res2 * res2);

        if (rawMag <= GYRO_BIAS_RAW_THRESH_RAD_S
                && resMag <= GYRO_BIAS_RESIDUAL_THRESH_RAD_S
                && devMag <= GYRO_BIAS_INST_DEV_MAX_RAD_S
                && state[3] <= GYRO_BIAS_JITTER_THRESH_RAD_S) {
            state[4] += dtSec;
            if (state[4] >= GYRO_BIAS_DWELL_SEC) {
                double alphaBias = Math.min(1.0, dtSec / GYRO_BIAS_TAU_SEC);
                bias[0] = clamp(bias[0] + (rx - bias[0]) * alphaBias, -GYRO_BIAS_MAX_RAD_S, GYRO_BIAS_MAX_RAD_S);
                bias[1] = clamp(bias[1] + (ry - bias[1]) * alphaBias, -GYRO_BIAS_MAX_RAD_S, GYRO_BIAS_MAX_RAD_S);
                bias[2] = clamp(bias[2] + (rz - bias[2]) * alphaBias, -GYRO_BIAS_MAX_RAD_S, GYRO_BIAS_MAX_RAD_S);
                return true;
            }
            return false;
        }
        state[4] = 0.0;
        return false;
    }

    /**
     * Smoothly updates the hybrid visual-vs-gyro blend weight in [0, 1] to prevent abrupt jumps.
     */
    public static float updateHybridBlendWeight(
            float prevBlend,
            boolean visualValid,
            float visualConf,
            double dtSec) {
        float prev = clamp(prevBlend, 0f, 1f);
        if (dtSec > 0.35) {
            return 0f;
        }
        float target = (visualValid && visualConf > 0.15f)
                ? clamp((visualConf - 0.15f) / 0.40f, 0f, 1f)
                : 0f;
        if (dtSec <= 1e-4) {
            return prev;
        }
        double tau = (target >= prev) ? 0.15 : 0.25;
        float alpha = clamp((float) (dtSec / tau), 0f, 1f);
        return clamp(prev + (target - prev) * alpha, 0f, 1f);
    }

    /**
     * Composes a fused center base translation with per-strip gyro rolling-shutter deltas and soft-clamps to margins.
     */
    public static void applyBaseTranslationToRollingShutterStrips(
            float baseTx,
            float baseTy,
            float mx,
            float my,
            int stripCount,
            float[] stripTx,
            float[] stripTy) {
        if (stripCount <= 0 || stripTx == null || stripTy == null
                || stripTx.length <= stripCount || stripTy.length <= stripCount) {
            return;
        }
        float centerTx;
        float centerTy;
        int mid = stripCount >>> 1;
        if ((stripCount & 1) == 0) {
            centerTx = stripTx[mid];
            centerTy = stripTy[mid];
        } else {
            centerTx = 0.5f * (stripTx[mid] + stripTx[mid + 1]);
            centerTy = 0.5f * (stripTy[mid] + stripTy[mid + 1]);
        }
        for (int i = 0; i <= stripCount; i++) {
            stripTx[i] = softClampMargin(baseTx + (stripTx[i] - centerTx), mx);
            stripTy[i] = softClampMargin(baseTy + (stripTy[i] - centerTy), my);
        }
    }

    public static final long VISUAL_SAMPLE_MIN_INTERVAL_NS = 66_000_000L;

    /**
     * Returns true when enough time has elapsed since the previous visual tracking sample (~12-15 Hz).
     */
    public static boolean shouldTriggerVisualSample(long lastSampleNs, long currFrameNs, long minIntervalNs) {
        if (currFrameNs <= 0L) {
            return false;
        }
        if (lastSampleNs <= 0L) {
            return true;
        }
        return (currFrameNs - lastSampleNs) >= Math.max(0L, minIntervalNs);
    }

    /**
     * Smoothly updates low-frequency visual-vs-gyro drift residual at the PBO readback timestamp.
     */
    public static void updateVisualDriftResidual(
            float[] residualXY,
            float visualTx,
            float visualTy,
            float gyroTx,
            float gyroTy,
            boolean visualValid,
            float visualConf,
            double sampleDtSec,
            float mx,
            float my) {
        if (residualXY == null || residualXY.length < 2) {
            return;
        }
        if (sampleDtSec > 0.35) {
            residualXY[0] = 0f;
            residualXY[1] = 0f;
            return;
        }
        float maxResX = Math.max(0f, mx) * 2.0f;
        float maxResY = Math.max(0f, my) * 2.0f;
        if (!visualValid || visualConf <= 0.15f) {
            if (sampleDtSec > 1e-4) {
                float decay = clamp((float) (sampleDtSec / 0.30), 0f, 1f);
                residualXY[0] = clamp(residualXY[0] * (1.0f - decay), -maxResX, maxResX);
                residualXY[1] = clamp(residualXY[1] * (1.0f - decay), -maxResY, maxResY);
            }
            return;
        }
        float targetX = clamp(visualTx - gyroTx, -maxResX, maxResX);
        float targetY = clamp(visualTy - gyroTy, -maxResY, maxResY);
        float alpha = (sampleDtSec > 1e-4) ? clamp((float) (sampleDtSec / 0.12), 0f, 1f) : 1.0f;
        residualXY[0] = clamp(residualXY[0] + (targetX - residualXY[0]) * alpha, -maxResX, maxResX);
        residualXY[1] = clamp(residualXY[1] + (targetY - residualXY[1]) * alpha, -maxResY, maxResY);
    }

    /**
     * Adds blended visual drift residual onto live gyro correction without introducing phase lag.
     */
    public static void applyVisualResidualToCorrection(
            float[] dispCorr,
            float residualX,
            float residualY,
            float hybridBlend,
            float mx,
            float my) {
        if (dispCorr == null || dispCorr.length < 2 || hybridBlend <= 0f) {
            return;
        }
        float w = clamp(hybridBlend, 0f, 1f);
        float limX = Math.max(0f, mx);
        float limY = Math.max(0f, my);
        dispCorr[0] = clamp(dispCorr[0] + w * residualX, -limX, limX);
        dispCorr[1] = clamp(dispCorr[1] + w * residualY, -limY, limY);
    }

    /**
     * Double-buffered metadata ring pairing asynchronous PBO readbacks with their exact capture timestamps.
     */
    public static final class VisualPboSlotRing {
        private final boolean[] pending = new boolean[2];
        private final long[] frameTsNs = new long[2];
        private final int[] slotKey = new int[2];
        private final int[] eisMode = new int[2];
        private final float[] wd = new float[2];
        private final float[] hd = new float[2];
        private final float[] dispVw = new float[2];
        private final float[] dispVh = new float[2];
        private final float[] mx = new float[2];
        private final float[] my = new float[2];
        private final float[] extraZ = new float[2];
        private final boolean[] mainOisActive = new boolean[2];
        private int writeIdx = 0;

        public void reset() {
            for (int i = 0; i < 2; i++) {
                pending[i] = false;
                frameTsNs[i] = 0L;
                slotKey[i] = Integer.MIN_VALUE;
                eisMode[i] = StabParams.EIS_OFF;
                wd[i] = 0f;
                hd[i] = 0f;
                dispVw[i] = 0f;
                dispVh[i] = 0f;
                mx[i] = 0f;
                my[i] = 0f;
                extraZ[i] = 1f;
                mainOisActive[i] = false;
            }
            writeIdx = 0;
        }

        public int currentWriteSlot() {
            return writeIdx;
        }

        public int currentReadSlot() {
            return 1 - writeIdx;
        }

        public boolean isReadSlotReady(int expectedSlotKey, int expectedEisMode) {
            int r = currentReadSlot();
            return pending[r] && slotKey[r] == expectedSlotKey && eisMode[r] == expectedEisMode;
        }

        public long getFrameTsNs(int slot) { return frameTsNs[slot]; }
        public float getWd(int slot) { return wd[slot]; }
        public float getHd(int slot) { return hd[slot]; }
        public float getDispVw(int slot) { return dispVw[slot]; }
        public float getDispVh(int slot) { return dispVh[slot]; }
        public float getMx(int slot) { return mx[slot]; }
        public float getMy(int slot) { return my[slot]; }
        public float getExtraZ(int slot) { return extraZ[slot]; }
        public boolean isMainOisActive(int slot) { return mainOisActive[slot]; }

        public void markSlotConsumed(int slot) {
            pending[slot] = false;
        }

        public void recordWriteSlot(
                long tsNs,
                int key,
                int mode,
                float w,
                float h,
                float vw,
                float vh,
                float marginX,
                float marginY,
                float shaderExtraZ,
                boolean oisActive) {
            int wSlot = writeIdx;
            pending[wSlot] = true;
            frameTsNs[wSlot] = tsNs;
            slotKey[wSlot] = key;
            eisMode[wSlot] = mode;
            wd[wSlot] = w;
            hd[wSlot] = h;
            dispVw[wSlot] = vw;
            dispVh[wSlot] = vh;
            mx[wSlot] = marginX;
            my[wSlot] = marginY;
            extraZ[wSlot] = shaderExtraZ;
            mainOisActive[wSlot] = oisActive;
            writeIdx = 1 - wSlot;
        }
    }
}

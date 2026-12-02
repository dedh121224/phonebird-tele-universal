package com.phonebird.tele;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;

public final class GyroStabilizer implements SensorEventListener {
    private static final int RING_CAP = 4096;
    private static final int GYRO_PERIOD_US = 2500;

    private final SensorManager sensorManager;
    private final Sensor gyroSensor;

    private HandlerThread gyroThread;
    private Handler gyroHandler;
    private boolean registered = false;

    private final Object lock = new Object();
    private final long[] ringTs = new long[RING_CAP];
    private final double[] ringTheta0 = new double[RING_CAP];
    private final double[] ringTheta1 = new double[RING_CAP];
    private final double[] ringTheta2 = new double[RING_CAP];
    private final double[] ringS0 = new double[RING_CAP];
    private final double[] ringS1 = new double[RING_CAP];
    private final double[] ringS2 = new double[RING_CAP];
    private final double[] ringS2_0 = new double[RING_CAP];
    private final double[] ringS2_1 = new double[RING_CAP];
    private final double[] ringS2_2 = new double[RING_CAP];
    private final double[] ringTheta2_0 = new double[RING_CAP];
    private final double[] ringTheta2_1 = new double[RING_CAP];
    private final double[] ringTheta2_2 = new double[RING_CAP];
    private int writePos = 0;
    private int count = 0;

    private final double[] theta = new double[3];
    private final double[] s = new double[3];
    private final double[] theta2 = new double[3];
    private final double[] s2 = new double[3];
    private final double[] v2 = new double[3];
    private final double[] omegaMean = new double[3];
    private final double[] omegaMean2 = new double[3];
    private final float[] prevOmega = new float[3];
    private final float[] mappedOmega = new float[3];
    private final float[] prevOmegaAdv = new float[3];
    private final float[] mappedOmegaAdv = new float[3];
    private final double[] gyroBias = new double[3];
    private final double[] gyroBiasState = new double[StabMath.GYRO_BIAS_STATE_SIZE];
    private final float[] sensorMargins = new float[2];
    private final double[] tmpDeltaTh0 = new double[3];
    private final double[] tmpDeltaTh1 = new double[3];
    private long lastEventTs = 0L;
    private boolean dampedBiasStateSynced = false;

    private volatile StabParams params;
    private volatile int displayRotDeg = 90;
    private volatile float streamWd = 1920f;
    private volatile float streamHd = 1080f;
    private volatile float viewW = 1920f;
    private volatile float viewH = 1080f;
    private volatile float mainShaderExtraZoom = 1.0f;
    private volatile boolean mainOisPhysicallyActive = true;


    public GyroStabilizer(Context context, StabParams initialParams) {
        this.sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        this.gyroSensor = sensorManager != null ? sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) : null;
        this.params = initialParams;
    }

    public boolean hasGyroscope() {
        return gyroSensor != null;
    }

    public Sensor getGyroSensor() {
        return gyroSensor;
    }

    public void setParams(StabParams params) {
        this.params = params;
    }

    public void updateGeometry(int displayRotDeg, float wd, float hd, float vw, float vh) {
        if (displayRotDeg != this.displayRotDeg) {
            this.displayRotDeg = displayRotDeg;
            synchronized (lock) {
                for (int i = 0; i < 3; i++) {
                    s[i] = theta[i];
                    s2[i] = theta2[i];
                    v2[i] = 0.0;
                    omegaMean[i] = 0.0;
                    omegaMean2[i] = 0.0;
                }
            }
        }
        if (wd > 0f) this.streamWd = wd;
        if (hd > 0f) this.streamHd = hd;
        if (vw > 0f) this.viewW = vw;
        if (vh > 0f) this.viewH = vh;
    }

    public void updateMainTrackingHints(float shaderExtraZoom, boolean mainOisPhysicallyActive) {
        this.mainShaderExtraZoom = Math.max(1.0f, shaderExtraZoom);
        this.mainOisPhysicallyActive = mainOisPhysicallyActive;
    }


    public void start() {
        if (gyroSensor == null || registered) return;
        resetState();
        gyroThread = new HandlerThread("GyroThread");
        gyroThread.start();
        gyroHandler = new Handler(gyroThread.getLooper());
        try {
            registered = sensorManager.registerListener(this, gyroSensor, GYRO_PERIOD_US, gyroHandler);
        } catch (RuntimeException ignored) {
            registered = false;
        }
        if (!registered) {
            try {
                registered = sensorManager.registerListener(this, gyroSensor, SensorManager.SENSOR_DELAY_FASTEST, gyroHandler);
            } catch (RuntimeException ignored) {
                registered = false;
            }
        }
        if (!registered) {
            try {
                registered = sensorManager.registerListener(this, gyroSensor, SensorManager.SENSOR_DELAY_GAME, gyroHandler);
            } catch (RuntimeException ignored) {
                registered = false;
            }
        }
    }

    public void stop() {
        if (registered && sensorManager != null) {
            sensorManager.unregisterListener(this);
            registered = false;
        }
        if (gyroThread != null) {
            gyroThread.quitSafely();
            try {
                gyroThread.join(300);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            gyroThread = null;
            gyroHandler = null;
        }
    }

    public void resetState() {
        synchronized (lock) {
            writePos = 0;
            count = 0;
            lastEventTs = 0L;
            dampedBiasStateSynced = false;
            for (int i = 0; i < 3; i++) {
                theta[i] = 0.0;
                s[i] = 0.0;
                theta2[i] = 0.0;
                s2[i] = 0.0;
                v2[i] = 0.0;
                omegaMean[i] = 0.0;
                omegaMean2[i] = 0.0;
                prevOmega[i] = 0f;
                prevOmegaAdv[i] = 0f;
                gyroBias[i] = 0.0;
            }
            for (int i = 0; i < gyroBiasState.length; i++) {
                gyroBiasState[i] = 0.0;
            }
        }
    }

    private void syncDampedBiasStateFromPrimaryLocked() {
        for (int i = 0; i < 3; i++) {
            theta2[i] = theta[i];
            s2[i] = s[i];
            v2[i] = 0.0;
            omegaMean2[i] = omegaMean[i];
            prevOmegaAdv[i] = prevOmega[i];
            gyroBias[i] = 0.0;
        }
        for (int i = 0; i < gyroBiasState.length; i++) {
            gyroBiasState[i] = 0.0;
        }
        if (count > 0) {
            System.arraycopy(ringTheta0, 0, ringTheta2_0, 0, RING_CAP);
            System.arraycopy(ringTheta1, 0, ringTheta2_1, 0, RING_CAP);
            System.arraycopy(ringTheta2, 0, ringTheta2_2, 0, RING_CAP);
            System.arraycopy(ringS0, 0, ringS2_0, 0, RING_CAP);
            System.arraycopy(ringS1, 0, ringS2_1, 0, RING_CAP);
            System.arraycopy(ringS2, 0, ringS2_2, 0, RING_CAP);
        }
        dampedBiasStateSynced = true;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() != Sensor.TYPE_GYROSCOPE) return;
        StabParams p = this.params;
        int rot = this.displayRotDeg;
        float wd = this.streamWd;
        float hd = this.streamHd;
        float vw = this.viewW;
        float vh = this.viewH;

        float rx = event.values[0];
        float ry = event.values[1];
        float rz = event.values[2];
        StabMath.mapGyroToScreen(rx, ry, rz, rot, mappedOmega);

        long ts = event.timestamp;
        boolean eisOff = (p == null || p.effectiveEisMode() == StabParams.EIS_OFF);
        boolean dampedBiasEnabled = (p != null && p.eisDampedBiasEnabled);

        float[] margins = sensorMargins;
        float fPx = 0f;
        float gain = 0f;
        double tauSec = 0.0;
        if (!eisOff) {
            float extraZoom = Math.max(1.0f, this.mainShaderExtraZoom);
            StabMath.computeMargins(wd, hd, vw, vh, p.effectiveCropZ() * extraZoom, margins);
            fPx = StabMath.computeFocalPx(wd, hd, p.currentEquivFocalMm() / extraZoom);
            gain = StabMath.computeMainEffectiveGain(
                    p.tcFactor, p.gainFine, p.compMode, this.mainOisPhysicallyActive);
            tauSec = p.tauSeconds();
        }
        synchronized (lock) {
            if (lastEventTs == 0L) {
                prevOmega[0] = mappedOmega[0];
                prevOmega[1] = mappedOmega[1];
                prevOmega[2] = mappedOmega[2];
                lastEventTs = ts;
                if (dampedBiasEnabled) {
                    StabMath.updateGyroBiasEstimate(rx, ry, rz, 0.0, gyroBias, gyroBiasState);
                    StabMath.mapGyroToScreen(
                            rx - (float) gyroBias[0],
                            ry - (float) gyroBias[1],
                            rz - (float) gyroBias[2],
                            rot,
                            mappedOmegaAdv);
                    prevOmegaAdv[0] = mappedOmegaAdv[0];
                    prevOmegaAdv[1] = mappedOmegaAdv[1];
                    prevOmegaAdv[2] = mappedOmegaAdv[2];
                    dampedBiasStateSynced = true;
                } else {
                    dampedBiasStateSynced = false;
                }
            } else {
                double dt = (ts - lastEventTs) * 1e-9;
                lastEventTs = ts;
                if (dampedBiasEnabled && !dampedBiasStateSynced) {
                    syncDampedBiasStateFromPrimaryLocked();
                }
                if (eisOff) {
                    if (dt > 0.0 && dt <= 0.25) {
                        for (int i = 0; i < 3; i++) {
                            theta[i] += 0.5 * (prevOmega[i] + mappedOmega[i]) * dt;
                        }
                    }
                    for (int i = 0; i < 3; i++) {
                        prevOmega[i] = mappedOmega[i];
                        s[i] = theta[i];
                            omegaMean[i] = 0.0;
                        }
                    if (dampedBiasEnabled) {
                        StabMath.updateGyroBiasEstimate(rx, ry, rz, dt, gyroBias, gyroBiasState);
                        StabMath.mapGyroToScreen(
                                rx - (float) gyroBias[0],
                                ry - (float) gyroBias[1],
                                rz - (float) gyroBias[2],
                                rot,
                                mappedOmegaAdv);
                        if (dt > 0.0 && dt <= 0.25) {
                            for (int i = 0; i < 3; i++) {
                                theta2[i] += 0.5 * (prevOmegaAdv[i] + mappedOmegaAdv[i]) * dt;
                            }
                        }
                        for (int i = 0; i < 3; i++) {
                            prevOmegaAdv[i] = mappedOmegaAdv[i];
                            s2[i] = theta2[i];
                            v2[i] = 0.0;
                                            omegaMean2[i] = 0.0;
                        }
                    } else {
                        dampedBiasStateSynced = false;
                    }
                } else {
                    StabMath.stepIntegrator(theta, s, omegaMean, prevOmega, mappedOmega,
                            dt, tauSec, fPx, gain, margins[0], margins[1]);
                    if (dampedBiasEnabled) {
                        StabMath.updateGyroBiasEstimate(rx, ry, rz, dt, gyroBias, gyroBiasState);
                        StabMath.mapGyroToScreen(
                                rx - (float) gyroBias[0],
                                ry - (float) gyroBias[1],
                                rz - (float) gyroBias[2],
                                rot,
                                mappedOmegaAdv);
                        if (dt > 0.0 && dt <= 0.25) {
                            double alphaVel = Math.min(1.0, dt / 0.22);
                            for (int i = 0; i < 3; i++) {
                                theta2[i] += 0.5 * (prevOmegaAdv[i] + mappedOmegaAdv[i]) * dt;
                                omegaMean2[i] += (mappedOmegaAdv[i] - omegaMean2[i]) * alphaVel;
                            }
                        }
                        for (int i = 0; i < 3; i++) {
                            prevOmegaAdv[i] = mappedOmegaAdv[i];
                        }
                        StabMath.stepCriticallyDampedSmoothing(theta2, s2, v2, omegaMean2, mappedOmegaAdv,
                                dt, tauSec, fPx, gain, margins[0], margins[1], p.eisDampingPreset);
                    } else {
                        dampedBiasStateSynced = false;
                    }
                }
            }

            ringTs[writePos] = ts;
            ringTheta0[writePos] = theta[0];
            ringTheta1[writePos] = theta[1];
            ringTheta2[writePos] = theta[2];
            ringS0[writePos] = s[0];
            ringS1[writePos] = s[1];
            ringS2[writePos] = s[2];
            if (dampedBiasEnabled) {
                ringTheta2_0[writePos] = theta2[0];
                ringTheta2_1[writePos] = theta2[1];
                ringTheta2_2[writePos] = theta2[2];
                ringS2_0[writePos] = s2[0];
                ringS2_1[writePos] = s2[1];
                ringS2_2[writePos] = s2[2];
            }
            writePos = (writePos + 1) % RING_CAP;
            if (count < RING_CAP) count++;
        }
    }

    public double computeWindowMeanSpeedRadPerSec(long startRealtimeNs, long durationNs) {
        long dur = Math.max(2_000_000L, durationNs);
        long endNs = startRealtimeNs + dur;
        double[] thStart = new double[3];
        double[] thEnd = new double[3];
        double[] dummy = new double[3];
        synchronized (lock) {
            if (count < 2) return 0.0;
            boolean ok0 = StabMath.interpolateShake(
                    ringTs, ringTheta0, ringTheta1, ringTheta2,
                    ringS0, ringS1, ringS2,
                    writePos, count, RING_CAP, startRealtimeNs, dummy);
            if (!ok0) return 0.0;
            int oldestIdx = (writePos - count + RING_CAP) % RING_CAP;
            int newestIdx = (writePos - 1 + RING_CAP) % RING_CAP;
            if (endNs < ringTs[oldestIdx] || startRealtimeNs > ringTs[newestIdx]) {
                return 0.0;
            }
            sampleThetaLocked(startRealtimeNs, ringTheta0, ringTheta1, ringTheta2, thStart);
            sampleThetaLocked(endNs, ringTheta0, ringTheta1, ringTheta2, thEnd);
        }
        double d0 = thEnd[0] - thStart[0];
        double d1 = thEnd[1] - thStart[1];
        double d2 = thEnd[2] - thStart[2];
        double angularDisp = Math.sqrt(d0 * d0 + d1 * d1 + 0.25 * d2 * d2);
        return angularDisp / (dur * 1e-9);
    }

    private void sampleThetaLocked(
            long queryT,
            double[] th0,
            double[] th1,
            double[] th2,
            double[] outTh) {
        int oldestIdx = (writePos - count + RING_CAP) % RING_CAP;
        int newestIdx = (writePos - 1 + RING_CAP) % RING_CAP;
        if (queryT <= ringTs[oldestIdx]) {
            outTh[0] = th0[oldestIdx];
            outTh[1] = th1[oldestIdx];
            outTh[2] = th2[oldestIdx];
            return;
        }
        if (queryT >= ringTs[newestIdx]) {
            outTh[0] = th0[newestIdx];
            outTh[1] = th1[newestIdx];
            outTh[2] = th2[newestIdx];
            return;
        }
        int lo = 0;
        int hi = count - 1;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            int idx = (oldestIdx + mid) % RING_CAP;
            if (ringTs[idx] <= queryT) lo = mid;
            else hi = mid;
        }
        int i0 = (oldestIdx + lo) % RING_CAP;
        int i1 = (oldestIdx + hi) % RING_CAP;
        long t0 = ringTs[i0];
        long t1 = ringTs[i1];
        double a = (t1 > t0) ? (double) (queryT - t0) / (double) (t1 - t0) : 0.0;
        outTh[0] = th0[i0] + (th0[i1] - th0[i0]) * a;
        outTh[1] = th1[i0] + (th1[i1] - th1[i0]) * a;
        outTh[2] = th2[i0] + (th2[i1] - th2[i0]) * a;
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    public void getCorrection(
            long tRealtimeNs,
            float wd,
            float hd,
            float vw,
            float vh,
            StabParams p,
            float[] outCorr,
            float[] outMargins) {
        getCorrection(tRealtimeNs, wd, hd, vw, vh, p, 1.0f, true, outCorr, outMargins);
    }

    public void getCorrection(
            long tRealtimeNs,
            float wd,
            float hd,
            float vw,
            float vh,
            StabParams p,
            float shaderExtraZoom,
            boolean mainOisPhysicallyActive,
            float[] outCorr,
            float[] outMargins) {
        float extraZoom = Math.max(1.0f, shaderExtraZoom);
        StabMath.computeMargins(wd, hd, vw, vh, p.effectiveCropZ() * extraZoom, outMargins);
        boolean eisOff = (p.effectiveEisMode() == StabParams.EIS_OFF);
        if (eisOff) {
            outCorr[0] = 0f;
            outCorr[1] = 0f;
            outCorr[2] = 0f;
            return;
        }
        double[] shake = new double[3];
        boolean ok;
        synchronized (lock) {
            double[] srcTh0 = p.eisDampedBiasEnabled ? ringTheta2_0 : ringTheta0;
            double[] srcTh1 = p.eisDampedBiasEnabled ? ringTheta2_1 : ringTheta1;
            double[] srcTh2 = p.eisDampedBiasEnabled ? ringTheta2_2 : ringTheta2;
            double[] srcS0 = p.eisDampedBiasEnabled ? ringS2_0 : ringS0;
            double[] srcS1 = p.eisDampedBiasEnabled ? ringS2_1 : ringS1;
            double[] srcS2 = p.eisDampedBiasEnabled ? ringS2_2 : ringS2;
            ok = StabMath.interpolateShake(
                    ringTs, srcTh0, srcTh1, srcTh2,
                    srcS0, srcS1, srcS2,
                    writePos, count, RING_CAP, tRealtimeNs, shake);
        }
        if (!ok) {
            outCorr[0] = 0f;
            outCorr[1] = 0f;
            outCorr[2] = 0f;
            return;
        }
        float fPx = StabMath.computeFocalPx(wd, hd, p.currentEquivFocalMm() / extraZoom);
        float gain = StabMath.computeMainEffectiveGain(p.tcFactor, p.gainFine, p.compMode, mainOisPhysicallyActive);
        float rollGain = p.rollEnabled ? (p.gainFine * p.rollStrength) : 0f;
        StabMath.computeCorrection(
                shake[0], shake[1], shake[2],
                fPx, gain, rollGain,
                outMargins[0], outMargins[1],
                false,
                p.invertX, p.invertY, p.invertRoll,
                outCorr);
    }

    public boolean getRollingShutterCorrections(
            long frameStartRealtimeNs,
            long skewNs,
            int stripCount,
            float wd,
            float hd,
            float vw,
            float vh,
            StabParams p,
            float shaderExtraZoom,
            boolean mainOisPhysicallyActive,
            float[] outTx,
            float[] outTy,
            float[] outRollDeg) {
        if (stripCount <= 0 || skewNs <= 0L || p == null || p.effectiveEisMode() == StabParams.EIS_OFF
                || outTx == null || outTy == null || outRollDeg == null
                || outTx.length <= stripCount || outTy.length <= stripCount || outRollDeg.length <= stripCount) {
            return false;
        }
        float extraZoom = Math.max(1.0f, shaderExtraZoom);
        float[] margins = new float[2];
        StabMath.computeMargins(wd, hd, vw, vh, p.effectiveCropZ() * extraZoom, margins);
        float fPx = StabMath.computeFocalPx(wd, hd, p.currentEquivFocalMm() / extraZoom);
        float gain = StabMath.computeMainEffectiveGain(p.tcFactor, p.gainFine, p.compMode, mainOisPhysicallyActive);
        float rollGain = p.rollEnabled ? (p.gainFine * p.rollStrength) : 0f;

        double[] shake = new double[3];
        float[] corr = new float[3];
        double[] srcTh0 = p.eisDampedBiasEnabled ? ringTheta2_0 : ringTheta0;
        double[] srcTh1 = p.eisDampedBiasEnabled ? ringTheta2_1 : ringTheta1;
        double[] srcTh2 = p.eisDampedBiasEnabled ? ringTheta2_2 : ringTheta2;
        double[] srcS0 = p.eisDampedBiasEnabled ? ringS2_0 : ringS0;
        double[] srcS1 = p.eisDampedBiasEnabled ? ringS2_1 : ringS1;
        double[] srcS2 = p.eisDampedBiasEnabled ? ringS2_2 : ringS2;
        synchronized (lock) {
            if (count < 2) return false;
            for (int i = 0; i <= stripCount; i++) {
                long qTs = frameStartRealtimeNs + Math.round((skewNs * (double) i) / stripCount);
                if (!StabMath.interpolateShake(
                        ringTs, srcTh0, srcTh1, srcTh2,
                        srcS0, srcS1, srcS2,
                        writePos, count, RING_CAP, qTs, shake)) {
                    return false;
                }
                StabMath.computeCorrection(
                        shake[0], shake[1], shake[2],
                        fPx, gain, rollGain,
                        margins[0], margins[1],
                        false,
                        p.invertX, p.invertY, p.invertRoll,
                        corr);
                outTx[i] = corr[0];
                outTy[i] = corr[1];
                outRollDeg[i] = corr[2];
            }
        }
        return true;
    }



    private boolean sampleDeltaTheta(
            long t0RealtimeNs,
            long t1RealtimeNs,
            boolean useDebiased,
            double[] outDelta) {
        return sampleDeltaTheta(t0RealtimeNs, t1RealtimeNs, useDebiased, 250_000_000L, outDelta);
    }

    private boolean sampleDeltaTheta(
            long t0RealtimeNs,
            long t1RealtimeNs,
            boolean useDebiased,
            long maxDeltaNs,
            double[] outDelta) {
        if (t1RealtimeNs <= t0RealtimeNs || (t1RealtimeNs - t0RealtimeNs) > maxDeltaNs) {
            return false;
        }
        double[] srcTh0 = useDebiased ? ringTheta2_0 : ringTheta0;
        double[] srcTh1 = useDebiased ? ringTheta2_1 : ringTheta1;
        double[] srcTh2 = useDebiased ? ringTheta2_2 : ringTheta2;
        synchronized (lock) {
            if (count < 2) {
                return false;
            }
            int oldestIdx = (writePos - count + RING_CAP) % RING_CAP;
            int newestIdx = (writePos - 1 + RING_CAP) % RING_CAP;
            if (t0RealtimeNs < ringTs[oldestIdx] || t1RealtimeNs > ringTs[newestIdx] + 30_000_000L) {
                return false;
            }
            sampleThetaLocked(t0RealtimeNs, srcTh0, srcTh1, srcTh2, tmpDeltaTh0);
            sampleThetaLocked(t1RealtimeNs, srcTh0, srcTh1, srcTh2, tmpDeltaTh1);
            outDelta[0] = tmpDeltaTh1[0] - tmpDeltaTh0[0];
            outDelta[1] = tmpDeltaTh1[1] - tmpDeltaTh0[1];
            if (outDelta.length >= 3) {
                outDelta[2] = tmpDeltaTh1[2] - tmpDeltaTh0[2];
            }
        }
        return true;
    }

    public boolean getOverlayImageStep(
            long t0RealtimeNs,
            long t1RealtimeNs,
            float wd,
            float hd,
            StabParams p,
            float shaderExtraZoom,
            boolean mainOisPhysicallyActive,
            float[] outStep) {
        return getOverlayImageStep(
                t0RealtimeNs, t1RealtimeNs, wd, hd, p, shaderExtraZoom, mainOisPhysicallyActive,
                outStep, new double[3], new float[3]);
    }

    public boolean getOverlayImageStep(
            long t0RealtimeNs,
            long t1RealtimeNs,
            float wd,
            float hd,
            StabParams p,
            float shaderExtraZoom,
            boolean mainOisPhysicallyActive,
            float[] outStep,
            double[] scratchDTheta,
            float[] scratchCorr) {
        if (outStep == null || outStep.length < 3) {
            return false;
        }
        outStep[0] = 0f;
        outStep[1] = 0f;
        outStep[2] = 0f;
        if (p == null || wd <= 0f || hd <= 0f || scratchDTheta == null || scratchDTheta.length < 3
                || scratchCorr == null || scratchCorr.length < 3) {
            return false;
        }
        if (!sampleDeltaTheta(t0RealtimeNs, t1RealtimeNs, p.eisDampedBiasEnabled,
                BirdTrackCore.MAX_REPROJECT_AGE_NS, scratchDTheta)) {
            return false;
        }
        float extraZoom = Math.max(1.0f, shaderExtraZoom);
        float fPx = StabMath.computeFocalPx(wd, hd, p.currentEquivFocalMm() / extraZoom);
        float gain = StabMath.computeMainEffectiveGain(p.tcFactor, 1.0f, p.compMode, mainOisPhysicallyActive);
        StabMath.computeCorrection(
                scratchDTheta[0], scratchDTheta[1], scratchDTheta[2],
                fPx, gain, 1.0f,
                1e9f, 1e9f,
                false,
                p.invertX, p.invertY, p.invertRoll,
                scratchCorr);
        outStep[0] = -scratchCorr[0];
        outStep[1] = -scratchCorr[1];
        outStep[2] = -scratchCorr[2];
        return true;
    }

    public boolean getImageStepPx(
            long t0RealtimeNs,
            long t1RealtimeNs,
            float wd,
            float hd,
            StabParams p,
            float shaderExtraZoom,
            boolean mainOisPhysicallyActive,
            float[] outStepPx) {
        outStepPx[0] = 0f;
        outStepPx[1] = 0f;
        if (p == null || p.effectiveEisMode() == StabParams.EIS_OFF || wd <= 0f || hd <= 0f) {
            return false;
        }
        double[] dTheta = new double[2];
        if (!sampleDeltaTheta(t0RealtimeNs, t1RealtimeNs, p.eisDampedBiasEnabled, dTheta)) {
            return false;
        }
        float extraZoom = Math.max(1.0f, shaderExtraZoom);
        float fPx = StabMath.computeFocalPx(wd, hd, p.currentEquivFocalMm() / extraZoom);
        float gain = StabMath.computeMainEffectiveGain(p.tcFactor, 1.0f, p.compMode, mainOisPhysicallyActive);
        StabMath.computeImageStepFromGyro(dTheta[0], dTheta[1], fPx, gain, p.invertX, p.invertY, outStepPx);
        return true;
    }

}

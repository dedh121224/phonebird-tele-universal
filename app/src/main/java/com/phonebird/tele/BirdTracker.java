package com.phonebird.tele;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Message;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import org.tensorflow.lite.DataType;
import org.tensorflow.lite.Interpreter;
import org.tensorflow.lite.Tensor;
import org.tensorflow.lite.gpu.CompatibilityList;
import org.tensorflow.lite.gpu.GpuDelegate;

import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lazy-initialized native TensorFlow Lite YOLO bird detector and background tracking state runner.
 * Uses YOLO11n (320) Stage-1 detection with optional Stage-2 bird-eye pose cascade, configurable sampling resolution,
 * configurable class decode mode (Auto / COCO / Single bird / Bird + Bird-Head), and live
 * GPU-to-CPU fallback telemetry verification.
 */
public final class BirdTracker implements Handler.Callback {
    private static final String TAG = "BirdTracker";
    public static final int THUMB_W = 640;
    public static final int THUMB_H = 640;
    public static final int THUMB_BYTES = THUMB_W * THUMB_H * 4;
    public static final String MODEL_ASSET_PATH = "bird_detector_yolo11n.tflite";

    static final float[] BYTE_TO_UNIT_FLOAT = new float[256];
    static {
        for (int i = 0; i < 256; i++) {
            BYTE_TO_UNIT_FLOAT[i] = i / 255.0f;
        }
    }

    private static final int MSG_CONFIGURE = 1;
    private static final int MSG_INFER = 2;
    private static final int MSG_SHUTDOWN = 3;

    public static final class RuntimeStatus {
        public static final RuntimeStatus IDLE = new RuntimeStatus(
                false, BirdTrackCore.MODEL_YOLO11N, false, false, false, "",
                0, 0, 0, 0f, BirdTrackCore.CLASS_MODE_AUTO,
                false, false, false, 0f, BirdTrackCore.MIN_SCORE);

        public final boolean active;
        public final int modelType;
        public final boolean requestedGpu;
        public final boolean usingGpu;
        public final boolean fellBackToCpu;
        public final String fallbackReason;
        public final int modelInputSize;
        public final int sampleRes;
        public final int outChannels;
        public final float avgInferMs;
        public final int classMode;
        public final boolean eyePoseEnabled;
        public final boolean eyePoseUsingGpu;
        public final boolean eyePoseFellBackToCpu;
        public final float eyePoseAvgMs;
        public final float minScore;

        public RuntimeStatus(
                boolean active,
                int modelType,
                boolean requestedGpu,
                boolean usingGpu,
                boolean fellBackToCpu,
                String fallbackReason,
                int modelInputSize,
                int sampleRes,
                int outChannels,
                float avgInferMs,
                int classMode) {
            this(active, modelType, requestedGpu, usingGpu, fellBackToCpu, fallbackReason,
                    modelInputSize, sampleRes, outChannels, avgInferMs, classMode,
                    false, false, false, 0f, BirdTrackCore.MIN_SCORE);
        }

        public RuntimeStatus(
                boolean active,
                int modelType,
                boolean requestedGpu,
                boolean usingGpu,
                boolean fellBackToCpu,
                String fallbackReason,
                int modelInputSize,
                int sampleRes,
                int outChannels,
                float avgInferMs,
                int classMode,
                boolean eyePoseEnabled,
                boolean eyePoseUsingGpu,
                boolean eyePoseFellBackToCpu,
                float eyePoseAvgMs,
                float minScore) {
            this.active = active;
            this.modelType = modelType;
            this.requestedGpu = requestedGpu;
            this.usingGpu = usingGpu;
            this.fellBackToCpu = fellBackToCpu;
            this.fallbackReason = (fallbackReason != null) ? fallbackReason : "";
            this.modelInputSize = modelInputSize;
            this.sampleRes = sampleRes;
            this.outChannels = outChannels;
            this.avgInferMs = avgInferMs;
            this.classMode = classMode;
            this.eyePoseEnabled = eyePoseEnabled;
            this.eyePoseUsingGpu = eyePoseUsingGpu;
            this.eyePoseFellBackToCpu = eyePoseFellBackToCpu;
            this.eyePoseAvgMs = eyePoseAvgMs;
            this.minScore = BirdTrackCore.normalizeMinScore(minScore);
        }

        public String toSettingsSummary() {
            String modelName = BirdTrackCore.modelShortLabel(modelType);
            if (!active) {
                return "推論後端: 未啟動（已選 " + modelName + " · " + BirdTrackCore.classModeLabel(classMode) + "）";
            }
            String msPart = (avgInferMs > 0.1f)
                    ? String.format(Locale.US, " %.0fms", avgInferMs)
                    : "";
            String resPart = (modelInputSize > 0)
                    ? (" · 模型" + modelInputSize + "/採樣" + (sampleRes > 0 ? sampleRes : modelInputSize))
                    : "";
            String eyePart = "";
            if (eyePoseEnabled) {
                String eyeBe = eyePoseUsingGpu ? "GPU" : (eyePoseFellBackToCpu ? "CPU⚠" : "待命");
                String eyeMs = (eyePoseAvgMs > 0.1f) ? String.format(Locale.US, " %.0fms", eyePoseAvgMs) : "";
                eyePart = " + 鳥眼:" + eyeBe + eyeMs;
            }
            if (usingGpu) {
                return "推論後端: " + modelName + " · GPU-FP16" + msPart + resPart + eyePart;
            }
            if (fellBackToCpu) {
                String why = fallbackReason.isEmpty() ? "" : (" [" + fallbackReason + "]");
                return "推論後端: " + modelName + " · ⚠已退回CPU" + msPart + resPart + eyePart + why;
            }
            return "推論後端: " + modelName + " · CPU-XNNPACK (省電)" + msPart + resPart + eyePart;
        }

        public String toHudBadge() {
            if (!active) {
                return "";
            }
            String shortM = "11n";
            String backend = usingGpu ? "GPU" : (fellBackToCpu ? "CPU⚠" : "CPU");
            String msPart = (avgInferMs > 0.1f) ? String.format(Locale.US, " %.0fms", avgInferMs) : "";
            return "[" + shortM + " " + backend + msPart + "]";
        }

        public String toHudLine(BirdTrackCore.TrackSnapshot snap) {
            int confPct = Math.round(minScore * 100f);
            String modelName = BirdTrackCore.modelShortLabel(modelType);
            if (!active) {
                return "鳥追: 待命(" + modelName + " 門檻" + confPct + "%)";
            }
            String backend = usingGpu ? "GPU-FP16" : (fellBackToCpu ? "⚠CPU退回" : "CPU");
            String msPart = (avgInferMs > 0.1f) ? String.format(Locale.US, " %.0fms", avgInferMs) : "";
            String resPart = (modelInputSize > 0)
                    ? (" " + modelInputSize + "/" + (sampleRes > 0 ? sampleRes : modelInputSize))
                    : "";
            String eyePart = "";
            if (eyePoseEnabled) {
                String eyeBe = eyePoseUsingGpu ? "GPU" : (eyePoseFellBackToCpu ? "CPU⚠" : "待命");
                String eyeMs = (eyePoseAvgMs > 0.1f) ? String.format(Locale.US, "%.0fms", eyePoseAvgMs) : "--";
                eyePart = " +眼:" + eyeBe + " " + eyeMs;
            }
            String lockPart = "";
            if (snap != null && snap.hasPrimary) {
                lockPart = snap.hasAiHead ? " [眼鎖]" : " [身鎖]";
                if (snap.fastMotion) {
                    lockPart += "[飛]";
                }
            }
            return "鳥追: " + modelName + " " + backend + msPart + resPart + eyePart + " ≥" + confPct + "%" + lockPart;
        }
    }

    public interface Listener {
        void onTrackUpdated(BirdTrackCore.TrackSnapshot snapshot, boolean targetTimedOutClear);
        void onDetectorError(String message);
        default void onRuntimeStatusChanged(RuntimeStatus status) {}
    }

    private final Context appContext;
    private final Listener listener;
    private final Object lifecycleLock = new Object();
    private final Object stateLock = new Object();
    private final BirdTrackCore.TrackerState trackerState = new BirdTrackCore.TrackerState();
    private final AtomicBoolean inferBusy = new AtomicBoolean(false);

    private HandlerThread workerThread;
    private Handler workerHandler;

    private volatile boolean enabled = false;
    private volatile boolean paused = false;
    private volatile int configuredTier = StabParams.DEFAULT_BIRD_TRACK_TIER;
    private volatile boolean predictEnabled = StabParams.DEFAULT_BIRD_TRACK_PREDICT_ENABLED;
    private volatile boolean flightPredictEnabled = false;
    private volatile int configuredModelType = BirdTrackCore.MODEL_YOLO11N;
    private volatile int configuredInputRes = BirdTrackCore.RES_AUTO;
    private volatile int configuredClassMode = BirdTrackCore.CLASS_MODE_AUTO;
    private volatile boolean eyePoseEnabled = false;
    private volatile float configuredMinScore = BirdTrackCore.MIN_SCORE;
    private volatile BirdTrackCore.TrackSnapshot latestSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
    private volatile RuntimeStatus latestRuntimeStatus = RuntimeStatus.IDLE;
    private volatile boolean errorNotified = false;
    private int stateGeneration = 0;

    // Pending submission metadata (written under lifecycleLock while inferBusy==true, consumed in handleInfer)
    private int pendingFrameW = THUMB_W;
    private int pendingFrameH = THUMB_H;
    private long pendingCaptureTimeMs = 0L;
    private long pendingCaptureRealtimeNs = 0L;
    private float pendingCapTx = 0f;
    private float pendingCapTy = 0f;
    private float pendingCapRollDeg = 0f;
    private float pendingCapScaleK = 1f;
    private float pendingCapDispVw = 0f;
    private float pendingCapDispVh = 0f;
    private int pendingCapSlotKey = 0;
    private long pendingCamStepFromRealtimeNs = 0L;
    private float pendingCamStepX = 0f;
    private float pendingCamStepY = 0f;
    private float pendingCamStepRollDeg = 0f;
    private boolean pendingCamStepValid = false;
    private int pendingGeneration = 0;

    // Last-applied capture metadata guarded by stateLock
    private long lastMetaRealtimeNs = 0L;
    private float lastMetaTx = 0f;
    private float lastMetaTy = 0f;
    private float lastMetaRollDeg = 0f;
    private float lastMetaScaleK = 1f;
    private float lastMetaDispVw = 0f;
    private float lastMetaDispVh = 0f;
    private int lastMetaSlotKey = 0;

    // Worker-thread only resources
    private Interpreter interpreter;
    private GpuDelegate gpuDelegate;
    private boolean usingGpuDelegate = false;
    private boolean fellBackToCpu = false;
    private String lastFallbackReason = "";
    private int detectorTier = -1;
    private int detectorModelType = -1;
    private volatile int modelInputW = THUMB_W;
    private volatile int modelInputH = THUMB_H;
    private DataType modelInputType = DataType.FLOAT32;
    private int outDim1 = 84;
    private int outDim2 = 8400;
    private float emaInferMs = 0f;
    private int inferFrameCount = 0;
    private long lastStatusPublishMs = 0L;
    private byte[] stagingRgba;
    private ByteBuffer inputBuf;
    private FloatBuffer inputFloatBuf;
    private float[] inputRowFloats;
    private byte[] inputRowBytes;
    private ByteBuffer outputBuf;
    private float[] outputFloats;
    private final List<BirdTrackCore.DetectionBox> scratchBoxes = new ArrayList<>(12);
    // Stage-2 ROI bird-eye pose interpreter (lazy-initialized only when eyePoseEnabled == true)
    private Interpreter eyePoseInterpreter;
    private GpuDelegate eyePoseGpuDelegate;
    private boolean eyePoseUsingGpu = false;
    private boolean eyePoseFellBackToCpu = false;
    private int eyePoseInputW = 640;
    private int eyePoseInputH = 640;
    private int eyePoseOutDim1 = 23;
    private int eyePoseOutDim2 = 8400;
    private float emaEyePoseMs = 0f;
    private int eyePoseFrameCount = 0;
    private ByteBuffer eyePoseInputBuf;
    private FloatBuffer eyePoseInputFloatBuf;
    private float[] eyePoseInputRowFloats;
    private ByteBuffer eyePoseOutputBuf;
    private float[] eyePoseOutputFloats;
    private final List<BirdTrackCore.DetectionBox> scratchEyeBoxes = new ArrayList<>(6);
    private final float[] scratchEyeRoi = new float[4];

    public BirdTracker(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean isActive() {
        return enabled && !paused;
    }

    public boolean isIdleForFrame() {
        return enabled && !paused && !inferBusy.get();
    }

    public BirdTrackCore.TrackSnapshot getLatestSnapshot() {
        return latestSnapshot;
    }

    public RuntimeStatus getRuntimeStatus() {
        return latestRuntimeStatus;
    }

    public int getEffectiveSampleRes() {
        int cfg = BirdTrackCore.normalizeInputRes(configuredInputRes);
        if (cfg != BirdTrackCore.RES_AUTO) {
            return cfg;
        }
        if (eyePoseEnabled) {
            return BirdTrackCore.RES_640;
        }
        if (detectorModelType == configuredModelType && modelInputW >= 160 && modelInputW <= 640) {
            return modelInputW;
        }
        return BirdTrackCore.RES_320;
    }

    public void configure(boolean enable, int tier) {
        configure(enable, tier, this.predictEnabled, this.configuredModelType, this.configuredInputRes, this.configuredClassMode);
    }

    public void configure(boolean enable, int tier, boolean predictEnabled) {
        configure(enable, tier, predictEnabled, this.configuredModelType, this.configuredInputRes, this.configuredClassMode);
    }

    public void configure(
            boolean enable,
            int tier,
            boolean predictEnabled,
            int modelType,
            int inputRes,
            int classMode) {
        configure(enable, tier, predictEnabled, this.flightPredictEnabled, modelType, inputRes, classMode);
    }

    public void configure(
            boolean enable,
            int tier,
            boolean predictEnabled,
            boolean flightPredictEnabled,
            int modelType,
            int inputRes,
            int classMode) {
        configure(enable, tier, predictEnabled, flightPredictEnabled,
                modelType, inputRes, classMode, this.eyePoseEnabled, this.configuredMinScore);
    }

    public void configure(
            boolean enable,
            int tier,
            boolean predictEnabled,
            boolean flightPredictEnabled,
            int modelType,
            int inputRes,
            int classMode,
            boolean eyePoseEnabled,
            float minScore) {
        int normTier = StabParams.normalizeBirdTrackTier(tier);
        int normModel = BirdTrackCore.normalizeModelType(modelType);
        int normRes = BirdTrackCore.normalizeInputRes(inputRes);
        int normClass = BirdTrackCore.normalizeClassMode(classMode);
        float normMinScore = BirdTrackCore.normalizeMinScore(minScore);
        boolean shouldRun;
        synchronized (lifecycleLock) {
            this.enabled = enable;
            this.configuredTier = normTier;
            this.predictEnabled = predictEnabled;
            this.flightPredictEnabled = flightPredictEnabled;
            this.configuredModelType = normModel;
            this.configuredInputRes = normRes;
            this.configuredClassMode = normClass;
            this.eyePoseEnabled = eyePoseEnabled;
            this.configuredMinScore = normMinScore;
            shouldRun = enable && !paused;
            if (!shouldRun) {
                resetStateAndNotifyEmpty();
                publishRuntimeStatus(new RuntimeStatus(
                        false, normModel, false, false, false, "",
                        0, 0, 0, 0f, normClass,
                        eyePoseEnabled, false, false, 0f, normMinScore), true);
                stopWorkerLocked(null);
                return;
            }
            ensureWorkerLocked();
            workerHandler.removeMessages(MSG_CONFIGURE);
            workerHandler.obtainMessage(MSG_CONFIGURE, normTier, normModel).sendToTarget();
        }
    }

    public void setPaused(boolean pause) {
        boolean shouldRun;
        int tierCopy;
        int modelCopy;
        synchronized (lifecycleLock) {
            if (this.paused == pause) {
                return;
            }
            this.paused = pause;
            shouldRun = this.enabled && !pause;
            tierCopy = this.configuredTier;
            modelCopy = this.configuredModelType;
            if (!shouldRun) {
                resetStateAndNotifyEmpty();
                publishRuntimeStatus(new RuntimeStatus(
                        false, modelCopy, false, false, false, "",
                        0, 0, 0, 0f, this.configuredClassMode,
                        this.eyePoseEnabled, false, false, 0f, this.configuredMinScore), true);
                stopWorkerLocked(null);
                return;
            }
            ensureWorkerLocked();
            workerHandler.removeMessages(MSG_CONFIGURE);
            workerHandler.obtainMessage(MSG_CONFIGURE, tierCopy, modelCopy).sendToTarget();
        }
    }

    public boolean trySubmitRgbaFrame(ByteBuffer rgbaBuf, int width, int height, long nowMs, int tier) {
        return trySubmitRgbaFrame(
                rgbaBuf, width, height, nowMs, tier,
                0L, 0f, 0f, 0f, 1f, 0f, 0f, 0);
    }

    public boolean trySubmitRgbaFrame(
            ByteBuffer rgbaBuf,
            int width,
            int height,
            long captureTimeMs,
            int tier,
            long captureRealtimeNs,
            float capTx,
            float capTy,
            float capRollDeg,
            float capScaleK,
            float capDispVw,
            float capDispVh,
            int capSlotKey) {
        return trySubmitRgbaFrame(
                rgbaBuf, width, height, captureTimeMs, tier,
                captureRealtimeNs, capTx, capTy, capRollDeg, capScaleK, capDispVw, capDispVh, capSlotKey,
                0L, 0f, 0f, 0f, false);
    }

    public boolean trySubmitRgbaFrame(
            ByteBuffer rgbaBuf,
            int width,
            int height,
            long captureTimeMs,
            int tier,
            long captureRealtimeNs,
            float capTx,
            float capTy,
            float capRollDeg,
            float capScaleK,
            float capDispVw,
            float capDispVh,
            int capSlotKey,
            long camStepFromRealtimeNs,
            float camStepX,
            float camStepY,
            float camStepRollDeg,
            boolean camStepValid) {
        if (!isActive() || rgbaBuf == null || width < 64 || height < 64 || width != height) {
            return false;
        }
        int neededBytes = width * height * 4;
        if (rgbaBuf.remaining() < neededBytes) {
            return false;
        }
        if (!inferBusy.compareAndSet(false, true)) {
            return false;
        }
        try {
            Handler h;
            synchronized (lifecycleLock) {
                if (!enabled || paused || workerHandler == null) {
                    inferBusy.set(false);
                    return false;
                }
                if (stagingRgba == null || stagingRgba.length < neededBytes) {
                    stagingRgba = new byte[neededBytes];
                }
                int prevPos = rgbaBuf.position();
                rgbaBuf.get(stagingRgba, 0, neededBytes);
                rgbaBuf.position(prevPos);
                int gen;
                synchronized (stateLock) {
                    gen = stateGeneration;
                }
                pendingFrameW = width;
                pendingFrameH = height;
                pendingCaptureTimeMs = captureTimeMs;
                pendingCaptureRealtimeNs = captureRealtimeNs;
                pendingCapTx = capTx;
                pendingCapTy = capTy;
                pendingCapRollDeg = capRollDeg;
                pendingCapScaleK = capScaleK;
                pendingCapDispVw = capDispVw;
                pendingCapDispVh = capDispVh;
                pendingCapSlotKey = capSlotKey;
                pendingCamStepFromRealtimeNs = camStepFromRealtimeNs;
                pendingCamStepX = camStepX;
                pendingCamStepY = camStepY;
                pendingCamStepRollDeg = camStepRollDeg;
                pendingCamStepValid = camStepValid;
                pendingGeneration = gen;
                h = workerHandler;
            }
            h.obtainMessage(MSG_INFER, StabParams.normalizeBirdTrackTier(tier), configuredModelType).sendToTarget();
            return true;
        } catch (Exception e) {
            inferBusy.set(false);
            Log.w(TAG, "trySubmitRgbaFrame failed", e);
            return false;
        }
    }

    public boolean isPointInPrimaryBox(float normX, float normY) {
        if (!isActive()) {
            return false;
        }
        return BirdTrackCore.isPointInsidePrimary(latestSnapshot, normX, normY, BirdTrackCore.TAP_HIT_PADDING);
    }

    public BirdTrackCore.TrackSnapshot trySelectCandidateAt(float normX, float normY, long nowMs) {
        if (!isActive()) {
            return null;
        }
        BirdTrackCore.TrackSnapshot switched;
        synchronized (stateLock) {
            switched = trackerState.selectCandidateAt(normX, normY, nowMs);
            if (switched != null) {
                if (lastMetaRealtimeNs > 0L) {
                    switched = switched.withCaptureMeta(
                            lastMetaRealtimeNs, lastMetaTx, lastMetaTy, lastMetaRollDeg,
                            lastMetaScaleK, lastMetaDispVw, lastMetaDispVh, lastMetaSlotKey);
                }
                latestSnapshot = switched;
            }
        }
        return switched;
    }

    public void resetTrackingState() {
        boolean hadPrimary;
        synchronized (stateLock) {
            stateGeneration++;
            hadPrimary = (latestSnapshot != null && latestSnapshot.hasPrimary);
            trackerState.reset();
            lastMetaRealtimeNs = 0L;
            lastMetaTx = 0f;
            lastMetaTy = 0f;
            lastMetaRollDeg = 0f;
            lastMetaScaleK = 1f;
            lastMetaDispVw = 0f;
            lastMetaDispVh = 0f;
            lastMetaSlotKey = 0;
            latestSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
        }
        if (listener != null) {
            listener.onTrackUpdated(BirdTrackCore.TrackSnapshot.EMPTY, hadPrimary);
        }
    }

    public void checkTimeoutIfNeeded(long nowMs) {
        if (!isActive()) {
            return;
        }
        BirdTrackCore.UpdateResult res;
        synchronized (stateLock) {
            res = trackerState.checkTimeout(nowMs);
            if (res != null) {
                latestSnapshot = res.snapshot;
            }
        }
        if (res != null && listener != null) {
            listener.onTrackUpdated(res.snapshot, res.targetTimedOutClear);
        }
    }

    public void releaseBlocking() {
        CountDownLatch latch = new CountDownLatch(1);
        HandlerThread oldThread;
        synchronized (lifecycleLock) {
            enabled = false;
            paused = false;
            resetStateAndNotifyEmpty();
            oldThread = stopWorkerLocked(latch);
        }
        if (oldThread != null) {
            try {
                latch.await(800L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            try {
                oldThread.join(300L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (lifecycleLock) {
            stagingRgba = null;
        }
    }

    private void resetStateAndNotifyEmpty() {
        synchronized (stateLock) {
            stateGeneration++;
            trackerState.reset();
            lastMetaRealtimeNs = 0L;
            lastMetaTx = 0f;
            lastMetaTy = 0f;
            lastMetaRollDeg = 0f;
            lastMetaScaleK = 1f;
            lastMetaDispVw = 0f;
            lastMetaDispVh = 0f;
            lastMetaSlotKey = 0;
            latestSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
        }
        errorNotified = false;
        if (listener != null) {
            listener.onTrackUpdated(BirdTrackCore.TrackSnapshot.EMPTY, false);
        }
    }

    private void publishRuntimeStatus(RuntimeStatus status, boolean force) {
        long now = SystemClock.uptimeMillis();
        if (!force && (now - lastStatusPublishMs) < 400L) {
            return;
        }
        lastStatusPublishMs = now;
        latestRuntimeStatus = status;
        if (listener != null) {
            listener.onRuntimeStatusChanged(status);
        }
    }

    private void ensureWorkerLocked() {
        if (workerThread == null) {
            workerThread = new HandlerThread("BirdTracker", Process.THREAD_PRIORITY_MORE_FAVORABLE);
            workerThread.start();
            workerHandler = new Handler(workerThread.getLooper(), this);
        }
    }

    private HandlerThread stopWorkerLocked(CountDownLatch latch) {
        Handler h = workerHandler;
        HandlerThread t = workerThread;
        workerHandler = null;
        workerThread = null;
        if (h != null) {
            h.removeMessages(MSG_CONFIGURE);
            h.removeMessages(MSG_INFER);
            h.obtainMessage(MSG_SHUTDOWN, latch).sendToTarget();
        } else if (latch != null) {
            latch.countDown();
        }
        return t;
    }

    @Override
    public boolean handleMessage(Message msg) {
        switch (msg.what) {
            case MSG_CONFIGURE:
                ensureDetectorForTierAndModel(msg.arg1, msg.arg2);
                return true;
            case MSG_INFER: {
                try {
                    handleInfer(msg.arg1, msg.arg2);
                } finally {
                    inferBusy.set(false);
                }
                return true;
            }
            case MSG_SHUTDOWN:
                releaseWorkerResources();
                if (msg.obj instanceof CountDownLatch) {
                    ((CountDownLatch) msg.obj).countDown();
                }
                return true;
            default:
                return false;
        }
    }

    private boolean ensureDetectorForTierAndModel(int tier, int modelType) {
        int normTier = StabParams.normalizeBirdTrackTier(tier);
        int normModel = BirdTrackCore.normalizeModelType(modelType);
        // Always prefer GPU across all tiers (including 5Hz Eco: fast GPU burst is more power-efficient than slow CPU)
        boolean wantGpu = true;
        if (interpreter != null && detectorTier == normTier && detectorModelType == normModel) {
            return true;
        }
        if (interpreter != null && detectorModelType == normModel) {
            detectorTier = normTier;
            publishRuntimeStatus(buildCurrentStatus(wantGpu, getEffectiveSampleRes()), true);
            return true;
        }
        closeDetectorOnly();
        emaInferMs = 0f;
        inferFrameCount = 0;
        fellBackToCpu = false;
        lastFallbackReason = "";

        String assetPath = BirdTrackCore.modelAssetPath(normModel);
        if (wantGpu) {
            String gpuErr = tryCreateInterpreter(assetPath, true);
            if (gpuErr == null) {
                detectorTier = normTier;
                detectorModelType = normModel;
                publishRuntimeStatus(buildCurrentStatus(true, getEffectiveSampleRes()), true);
                return true;
            }
            fellBackToCpu = true;
            lastFallbackReason = gpuErr;
            Log.w(TAG, "GPU delegate unavailable for " + assetPath + " (" + gpuErr + "), falling back to CPU XNNPACK");
        }
        String cpuErr = tryCreateInterpreter(assetPath, false);
        if (cpuErr == null) {
            detectorTier = normTier;
            detectorModelType = normModel;
            publishRuntimeStatus(buildCurrentStatus(wantGpu, getEffectiveSampleRes()), true);
            return true;
        }
        if (!errorNotified && listener != null) {
            errorNotified = true;
            listener.onDetectorError("YOLO 模型載入失敗（" + assetPath + "：" + cpuErr + "）");
        }
        return false;
    }

    private RuntimeStatus buildCurrentStatus(boolean requestedGpu, int sampleRes) {
        int channels = Math.min(outDim1, outDim2);
        return new RuntimeStatus(
                isActive() && interpreter != null,
                (detectorModelType >= 0) ? detectorModelType : configuredModelType,
                requestedGpu,
                usingGpuDelegate,
                fellBackToCpu,
                lastFallbackReason,
                modelInputW,
                sampleRes,
                channels,
                emaInferMs,
                configuredClassMode,
                eyePoseEnabled,
                eyePoseUsingGpu,
                eyePoseFellBackToCpu,
                emaEyePoseMs,
                configuredMinScore);
    }

    private MappedByteBuffer loadModelFile(String assetPath) throws Exception {
        try (AssetFileDescriptor afd = appContext.getAssets().openFd(assetPath);
             FileInputStream fis = new FileInputStream(afd.getFileDescriptor())) {
            FileChannel channel = fis.getChannel();
            return channel.map(FileChannel.MapMode.READ_ONLY, afd.getStartOffset(), afd.getDeclaredLength());
        }
    }

    /**
     * Returns null on success, or a short diagnostic reason string on failure.
     */
    private String tryCreateInterpreter(String assetPath, boolean useGpu) {
        GpuDelegate createdGpu = null;
        Interpreter createdInterp = null;
        try {
            MappedByteBuffer modelBuf = loadModelFile(assetPath);
            Interpreter.Options opts = new Interpreter.Options();
            opts.setNumThreads(4);
            opts.setUseXNNPACK(true);
            if (useGpu) {
                GpuDelegate.Options gpuOpts;
                try (CompatibilityList compat = new CompatibilityList()) {
                    gpuOpts = compat.isDelegateSupportedOnThisDevice()
                            ? compat.getBestOptionsForThisDevice()
                            : new GpuDelegate.Options();
                } catch (Throwable ignored) {
                    gpuOpts = new GpuDelegate.Options();
                }
                gpuOpts.setPrecisionLossAllowed(true);
                gpuOpts.setInferencePreference(GpuDelegate.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED);
                createdGpu = new GpuDelegate(gpuOpts);
                opts.addDelegate(createdGpu);
            }
            createdInterp = new Interpreter(modelBuf, opts);
            createdInterp.allocateTensors();

            Tensor inTensor = createdInterp.getInputTensor(0);
            int[] inShape = inTensor.shape();
            if (inShape == null || inShape.length != 4 || inShape[3] != 3) {
                throw new IllegalStateException("輸入維度異常");
            }
            int h = inShape[1];
            int w = inShape[2];
            DataType inType = inTensor.dataType();

            Tensor outTensor = createdInterp.getOutputTensor(0);
            int[] outShape = outTensor.shape();
            if (outShape == null || outShape.length < 2) {
                throw new IllegalStateException("輸出維度異常");
            }
            int d1 = (outShape.length == 3) ? outShape[1] : outShape[0];
            int d2 = (outShape.length == 3) ? outShape[2] : outShape[1];

            int inBytes = (inType == DataType.UINT8) ? (w * h * 3) : (w * h * 3 * 4);
            if (inputBuf == null || inputBuf.capacity() != inBytes) {
                inputBuf = ByteBuffer.allocateDirect(inBytes).order(ByteOrder.nativeOrder());
                inputFloatBuf = (inType == DataType.UINT8) ? null : inputBuf.asFloatBuffer();
            }
            if (inType == DataType.UINT8) {
                if (inputRowBytes == null || inputRowBytes.length != w * 3) {
                    inputRowBytes = new byte[w * 3];
                }
            } else {
                if (inputRowFloats == null || inputRowFloats.length != w * 3) {
                    inputRowFloats = new float[w * 3];
                }
                if (inputFloatBuf == null) {
                    inputFloatBuf = inputBuf.asFloatBuffer();
                }
            }
            int outElems = d1 * d2;
            int outBytes = outElems * 4;
            if (outputBuf == null || outputBuf.capacity() != outBytes) {
                outputBuf = ByteBuffer.allocateDirect(outBytes).order(ByteOrder.nativeOrder());
            }
            if (outputFloats == null || outputFloats.length != outElems) {
                outputFloats = new float[outElems];
            }

            this.interpreter = createdInterp;
            this.gpuDelegate = createdGpu;
            this.usingGpuDelegate = useGpu;
            this.modelInputW = w;
            this.modelInputH = h;
            this.modelInputType = inType;
            this.outDim1 = d1;
            this.outDim2 = d2;
            Log.i(TAG, "YOLO BirdTracker ready (" + assetPath + ", " + (useGpu ? "GPU" : "CPU-XNNPACK")
                    + ") in=" + w + "x" + h + " " + inType + " out=[" + d1 + "," + d2 + "]");
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "TFLite Interpreter init failed (" + assetPath + ", gpu=" + useGpu + ")", t);
            if (createdInterp != null) {
                try {
                    createdInterp.close();
                } catch (Exception ignored) {
                }
            }
            if (createdGpu != null) {
                try {
                    createdGpu.close();
                } catch (Exception ignored) {
                }
            }
            String msg = t.getMessage();
            if (msg != null && msg.length() > 48) {
                msg = msg.substring(0, 48) + "...";
            }
            return (msg != null && !msg.isEmpty()) ? msg : t.getClass().getSimpleName();
        }
    }

    private void fillInputBufferFromGlRgba(byte[] srcRgba, int srcW, int srcH) {
        final int dstW = modelInputW;
        final int dstH = modelInputH;
        final boolean isUint8 = (modelInputType == DataType.UINT8);
        final int rowBytes = srcW * 4;
        final float[] lut = BYTE_TO_UNIT_FLOAT;

        if (isUint8) {
            inputBuf.rewind();
            byte[] rowOut = inputRowBytes;
            if (dstW == srcW && dstH == srcH) {
                for (int y = 0; y < dstH; y++) {
                    int rowOff = (srcH - 1 - y) * rowBytes;
                    int dstIdx = 0;
                    for (int x = 0; x < dstW; x++) {
                        int off = rowOff + (x << 2);
                        rowOut[dstIdx++] = srcRgba[off];
                        rowOut[dstIdx++] = srcRgba[off + 1];
                        rowOut[dstIdx++] = srcRgba[off + 2];
                    }
                    inputBuf.put(rowOut);
                }
            } else {
                for (int y = 0; y < dstH; y++) {
                    int srcY = Math.min(srcH - 1, (y * srcH) / dstH);
                    int rowOff = (srcH - 1 - srcY) * rowBytes;
                    int dstIdx = 0;
                    for (int x = 0; x < dstW; x++) {
                        int srcX = Math.min(srcW - 1, (x * srcW) / dstW);
                        int off = rowOff + (srcX << 2);
                        rowOut[dstIdx++] = srcRgba[off];
                        rowOut[dstIdx++] = srcRgba[off + 1];
                        rowOut[dstIdx++] = srcRgba[off + 2];
                    }
                    inputBuf.put(rowOut);
                }
            }
            inputBuf.rewind();
            return;
        }

        // Bulk FloatBuffer row transfer + 256-entry LUT avoids 1.2M per-float JNI buffer calls
        inputFloatBuf.rewind();
        float[] rowOut = inputRowFloats;
        if (dstW == srcW && dstH == srcH) {
            for (int y = 0; y < dstH; y++) {
                int rowOff = (srcH - 1 - y) * rowBytes;
                int dstIdx = 0;
                for (int x = 0; x < dstW; x++) {
                    int off = rowOff + (x << 2);
                    rowOut[dstIdx++] = lut[srcRgba[off] & 0xFF];
                    rowOut[dstIdx++] = lut[srcRgba[off + 1] & 0xFF];
                    rowOut[dstIdx++] = lut[srcRgba[off + 2] & 0xFF];
                }
                inputFloatBuf.put(rowOut);
            }
        } else {
            for (int y = 0; y < dstH; y++) {
                int srcY = Math.min(srcH - 1, (y * srcH) / dstH);
                int rowOff = (srcH - 1 - srcY) * rowBytes;
                int dstIdx = 0;
                for (int x = 0; x < dstW; x++) {
                    int srcX = Math.min(srcW - 1, (x * srcW) / dstW);
                    int off = rowOff + (srcX << 2);
                    rowOut[dstIdx++] = lut[srcRgba[off] & 0xFF];
                    rowOut[dstIdx++] = lut[srcRgba[off + 1] & 0xFF];
                    rowOut[dstIdx++] = lut[srcRgba[off + 2] & 0xFF];
                }
                inputFloatBuf.put(rowOut);
            }
        }
        inputBuf.rewind();
    }

    private void handleInfer(int tier, int modelType) {
        if (!isActive()) {
            return;
        }
        int frameW = pendingFrameW;
        int frameH = pendingFrameH;
        long capTimeMs = pendingCaptureTimeMs;
        long capRealtimeNs = pendingCaptureRealtimeNs;
        float capTx = pendingCapTx;
        float capTy = pendingCapTy;
        float capRollDeg = pendingCapRollDeg;
        float capScaleK = pendingCapScaleK;
        float capDispVw = pendingCapDispVw;
        float capDispVh = pendingCapDispVh;
        int capSlotKey = pendingCapSlotKey;
        long camStepFromRealtimeNs = pendingCamStepFromRealtimeNs;
        float camStepX = pendingCamStepX;
        float camStepY = pendingCamStepY;
        float camStepRollDeg = pendingCamStepRollDeg;
        boolean camStepValid = pendingCamStepValid;
        int reqGen = pendingGeneration;

        if (!ensureDetectorForTierAndModel(tier, modelType) || interpreter == null) {
            return;
        }
        byte[] src = stagingRgba;
        if (src == null || src.length < frameW * frameH * 4) {
            return;
        }

        fillInputBufferFromGlRgba(src, frameW, frameH);
        long t0 = SystemClock.elapsedRealtimeNanos();
        if (!runInferenceWithCpuFallback(tier, modelType) || !isActive()) {
            return;
        }
        float inferMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f;
        inferFrameCount++;
        if (inferFrameCount <= 2) {
            // Reset EMA on frame #2 so frame #1 OpenCL kernel warm-up spike does not skew steady-state ms
            emaInferMs = inferMs;
        } else {
            emaInferMs = 0.75f * emaInferMs + 0.25f * inferMs;
        }
        outputBuf.rewind();
        outputBuf.asFloatBuffer().get(outputFloats);

        float minScoreCfg = configuredMinScore;
        float decodeFloor = predictEnabled
                ? BirdTrackCore.computeHoldMinScore(minScoreCfg)
                : minScoreCfg;
        BirdTrackCore.decodeYoloDetections(
                outputFloats,
                outDim1,
                outDim2,
                modelInputW,
                modelInputH,
                configuredClassMode,
                decodeFloor,
                BirdTrackCore.YOLO_NMS_IOU_THRESHOLD,
                BirdTrackCore.YOLO_MAX_RESULTS,
                scratchBoxes);

        // Stage-2 Two-Stage Cascade: run eye-pose ONLY on a cropped ROI of a Stage-1 verified bird
        if (eyePoseEnabled) {
            runStage2EyePoseRefinement(src, frameW, frameH, minScoreCfg);
        } else if (eyePoseInterpreter != null) {
            closeEyePoseDetectorOnly();
        }
        publishRuntimeStatus(buildCurrentStatus(true, frameW), inferFrameCount <= 2);

        long stateTimeMs = (capTimeMs > 0L) ? capTimeMs : SystemClock.uptimeMillis();
        BirdTrackCore.UpdateResult update;
        BirdTrackCore.TrackSnapshot enriched;
        synchronized (stateLock) {
            if (!isActive() || reqGen != stateGeneration) {
                return;
            }
            boolean camCompOk = camStepValid
                    && lastMetaRealtimeNs > 0L
                    && lastMetaRealtimeNs == camStepFromRealtimeNs
                    && lastMetaSlotKey == capSlotKey
                    && capDispVw > 0f && capDispVh > 0f && capScaleK > 0f;
            float camDxGl = camCompOk ? (capScaleK * (camStepX + (capTx - lastMetaTx))) : 0f;
            float camDyGl = camCompOk ? (capScaleK * (camStepY + (capTy - lastMetaTy))) : 0f;
            float camDeltaRollDeg = camCompOk ? (camStepRollDeg + (capRollDeg - lastMetaRollDeg)) : 0f;
            update = trackerState.updateDetections(
                    scratchBoxes, stateTimeMs, predictEnabled, flightPredictEnabled,
                    camDxGl, camDyGl, camDeltaRollDeg, capDispVw, capDispVh, camCompOk,
                    minScoreCfg);
            lastMetaRealtimeNs = capRealtimeNs;
            lastMetaTx = capTx;
            lastMetaTy = capTy;
            lastMetaRollDeg = capRollDeg;
            lastMetaScaleK = capScaleK;
            lastMetaDispVw = capDispVw;
            lastMetaDispVh = capDispVh;
            lastMetaSlotKey = capSlotKey;
            enriched = update.snapshot.withCaptureMeta(
                    capRealtimeNs, capTx, capTy, capRollDeg,
                    capScaleK, capDispVw, capDispVh, capSlotKey);
            latestSnapshot = enriched;
        }
        if (listener != null) {
            listener.onTrackUpdated(enriched, update.targetTimedOutClear);
        }
    }

    private boolean runInferenceWithCpuFallback(int tier, int modelType) {
        if (interpreter == null) {
            return false;
        }
        try {
            inputBuf.rewind();
            outputBuf.rewind();
            interpreter.run(inputBuf, outputBuf);
            return true;
        } catch (Throwable t) {
            if (usingGpuDelegate) {
                String reason = (t.getMessage() != null && !t.getMessage().isEmpty())
                        ? t.getMessage()
                        : t.getClass().getSimpleName();
                if (reason.length() > 48) {
                    reason = reason.substring(0, 48) + "...";
                }
                Log.w(TAG, "GPU YOLO inference failed at runtime, falling back to CPU XNNPACK: " + reason, t);
                closeDetectorOnly();
                fellBackToCpu = true;
                lastFallbackReason = "執行期失敗:" + reason;
                String assetPath = BirdTrackCore.modelAssetPath(modelType);
                if (tryCreateInterpreter(assetPath, false) == null && interpreter != null) {
                    detectorTier = StabParams.normalizeBirdTrackTier(tier);
                    detectorModelType = BirdTrackCore.normalizeModelType(modelType);
                    publishRuntimeStatus(buildCurrentStatus(true, pendingFrameW), true);
                    try {
                        inputBuf.rewind();
                        outputBuf.rewind();
                        interpreter.run(inputBuf, outputBuf);
                        return true;
                    } catch (Throwable retryErr) {
                        Log.w(TAG, "CPU fallback YOLO inference failed", retryErr);
                    }
                }
            } else {
                Log.w(TAG, "YOLO inference failed on CPU", t);
            }
            return false;
        }
    }

    private void runStage2EyePoseRefinement(byte[] srcRgba, int srcW, int srcH, float minScoreCfg) {
        if (scratchBoxes.isEmpty()) {
            return;
        }
        // Pick the best Stage-1 bird to refine: prefer one matching current primary, else highest-ranked >= minScoreCfg
        BirdTrackCore.TrackSnapshot curSnap = latestSnapshot;
        int targetIdx = -1;
        if (curSnap != null && curSnap.hasPrimary) {
            float bestIou = -1f;
            float bestDist = 0.28f;
            float pcx = 0.5f * (curSnap.left + curSnap.right);
            float pcy = 0.5f * (curSnap.top + curSnap.bottom);
            for (int i = 0; i < scratchBoxes.size(); i++) {
                BirdTrackCore.DetectionBox b = scratchBoxes.get(i);
                if (b.score < minScoreCfg) continue;
                float iou = BirdTrackCore.computeIoU(
                        curSnap.left, curSnap.top, curSnap.right, curSnap.bottom,
                        b.left, b.top, b.right, b.bottom);
                if (iou > bestIou && iou >= 0.12f) {
                    bestIou = iou;
                    targetIdx = i;
                }
            }
            if (targetIdx < 0) {
                for (int i = 0; i < scratchBoxes.size(); i++) {
                    BirdTrackCore.DetectionBox b = scratchBoxes.get(i);
                    if (b.score < minScoreCfg) continue;
                    float dist = (float) Math.hypot(b.centerX() - pcx, b.centerY() - pcy);
                    if (dist < bestDist) {
                        bestDist = dist;
                        targetIdx = i;
                    }
                }
            }
        }
        if (targetIdx < 0) {
            float bestRank = -1f;
            for (int i = 0; i < scratchBoxes.size(); i++) {
                BirdTrackCore.DetectionBox b = scratchBoxes.get(i);
                if (b.score < minScoreCfg) continue;
                float centerDist = (float) (Math.hypot(b.centerX() - 0.5f, b.centerY() - 0.5f) / 0.70710678);
                float rank = b.score * (1f - 0.25f * BirdTrackCore.clamp(centerDist, 0f, 1f));
                if (rank > bestRank) {
                    bestRank = rank;
                    targetIdx = i;
                }
            }
        }
        if (targetIdx < 0) {
            return;
        }
        if (!ensureEyePoseDetector()) {
            return;
        }
        BirdTrackCore.DetectionBox targetBird = scratchBoxes.get(targetIdx);
        BirdTrackCore.computeEyePoseCropRoi(targetBird, scratchEyeRoi);
        float roiL = scratchEyeRoi[0];
        float roiT = scratchEyeRoi[1];
        float roiR = scratchEyeRoi[2];
        float roiB = scratchEyeRoi[3];
        fillEyePoseInputFromRoi(srcRgba, srcW, srcH, roiL, roiT, roiR, roiB);

        long t0 = SystemClock.elapsedRealtimeNanos();
        if (!runEyePoseInferenceWithFallback() || !isActive()) {
            return;
        }
        float eyeMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f;
        eyePoseFrameCount++;
        if (eyePoseFrameCount <= 2) {
            emaEyePoseMs = eyeMs;
        } else {
            emaEyePoseMs = 0.75f * emaEyePoseMs + 0.25f * eyeMs;
        }

        eyePoseOutputBuf.rewind();
        eyePoseOutputBuf.asFloatBuffer().get(eyePoseOutputFloats);
        BirdTrackCore.decodeYoloDetections(
                eyePoseOutputFloats,
                eyePoseOutDim1,
                eyePoseOutDim2,
                eyePoseInputW,
                eyePoseInputH,
                BirdTrackCore.CLASS_MODE_EYE_POSE,
                BirdTrackCore.EYE_POSE_STAGE2_MIN_SCORE,
                BirdTrackCore.YOLO_NMS_IOU_THRESHOLD,
                4,
                scratchEyeBoxes);
        BirdTrackCore.DetectionBox refined = BirdTrackCore.mapEyePoseRoiResultToFullFrame(
                scratchEyeBoxes, roiL, roiT, roiR, roiB, targetBird);
        scratchBoxes.set(targetIdx, refined);
    }

    private boolean ensureEyePoseDetector() {
        if (eyePoseInterpreter != null) {
            return true;
        }
        eyePoseFellBackToCpu = false;
        emaEyePoseMs = 0f;
        eyePoseFrameCount = 0;
        if (tryCreateEyePoseInterpreter(true) == null) {
            return true;
        }
        eyePoseFellBackToCpu = true;
        return tryCreateEyePoseInterpreter(false) == null;
    }

    private String tryCreateEyePoseInterpreter(boolean useGpu) {
        GpuDelegate createdGpu = null;
        Interpreter createdInterp = null;
        try {
            MappedByteBuffer modelBuf = loadModelFile(BirdTrackCore.EYE_POSE_MODEL_ASSET_PATH);
            Interpreter.Options opts = new Interpreter.Options();
            opts.setNumThreads(4);
            opts.setUseXNNPACK(true);
            if (useGpu) {
                GpuDelegate.Options gpuOpts;
                try (CompatibilityList compat = new CompatibilityList()) {
                    gpuOpts = compat.isDelegateSupportedOnThisDevice()
                            ? compat.getBestOptionsForThisDevice()
                            : new GpuDelegate.Options();
                } catch (Throwable ignored) {
                    gpuOpts = new GpuDelegate.Options();
                }
                gpuOpts.setPrecisionLossAllowed(true);
                gpuOpts.setInferencePreference(GpuDelegate.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED);
                createdGpu = new GpuDelegate(gpuOpts);
                opts.addDelegate(createdGpu);
            }
            createdInterp = new Interpreter(modelBuf, opts);
            createdInterp.allocateTensors();

            Tensor inTensor = createdInterp.getInputTensor(0);
            int[] inShape = inTensor.shape();
            int h = inShape[1];
            int w = inShape[2];
            Tensor outTensor = createdInterp.getOutputTensor(0);
            int[] outShape = outTensor.shape();
            int d1 = (outShape.length == 3) ? outShape[1] : outShape[0];
            int d2 = (outShape.length == 3) ? outShape[2] : outShape[1];

            int inBytes = w * h * 3 * 4;
            if (eyePoseInputBuf == null || eyePoseInputBuf.capacity() != inBytes) {
                eyePoseInputBuf = ByteBuffer.allocateDirect(inBytes).order(ByteOrder.nativeOrder());
                eyePoseInputFloatBuf = eyePoseInputBuf.asFloatBuffer();
            }
            if (eyePoseInputRowFloats == null || eyePoseInputRowFloats.length != w * 3) {
                eyePoseInputRowFloats = new float[w * 3];
            }
            int outElems = d1 * d2;
            int outBytes = outElems * 4;
            if (eyePoseOutputBuf == null || eyePoseOutputBuf.capacity() != outBytes) {
                eyePoseOutputBuf = ByteBuffer.allocateDirect(outBytes).order(ByteOrder.nativeOrder());
            }
            if (eyePoseOutputFloats == null || eyePoseOutputFloats.length != outElems) {
                eyePoseOutputFloats = new float[outElems];
            }
            this.eyePoseInterpreter = createdInterp;
            this.eyePoseGpuDelegate = createdGpu;
            this.eyePoseUsingGpu = useGpu;
            this.eyePoseInputW = w;
            this.eyePoseInputH = h;
            this.eyePoseOutDim1 = d1;
            this.eyePoseOutDim2 = d2;
            Log.i(TAG, "Stage-2 EyePose ready (" + (useGpu ? "GPU" : "CPU") + ") in=" + w + "x" + h + " out=[" + d1 + "," + d2 + "]");
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "Stage-2 EyePose init failed (gpu=" + useGpu + ")", t);
            if (createdInterp != null) {
                try { createdInterp.close(); } catch (Exception ignored) {}
            }
            if (createdGpu != null) {
                try { createdGpu.close(); } catch (Exception ignored) {}
            }
            return (t.getMessage() != null) ? t.getMessage() : t.getClass().getSimpleName();
        }
    }

    private void fillEyePoseInputFromRoi(
            byte[] srcRgba, int srcW, int srcH,
            float roiL, float roiT, float roiR, float roiB) {
        final int dstW = eyePoseInputW;
        final int dstH = eyePoseInputH;
        final int rowBytes = srcW * 4;
        final float[] lut = BYTE_TO_UNIT_FLOAT;
        final float roiW = roiR - roiL;
        final float roiH = roiB - roiT;
        final float invDstW = 1.0f / dstW;
        final float invDstH = 1.0f / dstH;
        final int maxSrcX = srcW - 1;
        final int maxSrcY = srcH - 1;

        eyePoseInputFloatBuf.rewind();
        float[] rowOut = eyePoseInputRowFloats;
        for (int y = 0; y < dstH; y++) {
            float ny = roiT + (y + 0.5f) * invDstH * roiH;
            int srcY = Math.max(0, Math.min(maxSrcY, (int) (ny * srcH)));
            int rowOff = (maxSrcY - srcY) * rowBytes;
            int dstIdx = 0;
            for (int x = 0; x < dstW; x++) {
                float nx = roiL + (x + 0.5f) * invDstW * roiW;
                int srcX = Math.max(0, Math.min(maxSrcX, (int) (nx * srcW)));
                int off = rowOff + (srcX << 2);
                rowOut[dstIdx++] = lut[srcRgba[off] & 0xFF];
                rowOut[dstIdx++] = lut[srcRgba[off + 1] & 0xFF];
                rowOut[dstIdx++] = lut[srcRgba[off + 2] & 0xFF];
            }
            eyePoseInputFloatBuf.put(rowOut);
        }
        eyePoseInputBuf.rewind();
    }

    private boolean runEyePoseInferenceWithFallback() {
        if (eyePoseInterpreter == null) {
            return false;
        }
        try {
            eyePoseInputBuf.rewind();
            eyePoseOutputBuf.rewind();
            eyePoseInterpreter.run(eyePoseInputBuf, eyePoseOutputBuf);
            return true;
        } catch (Throwable t) {
            if (eyePoseUsingGpu) {
                Log.w(TAG, "Stage-2 EyePose GPU failed, falling back to CPU", t);
                closeEyePoseDetectorOnly();
                eyePoseFellBackToCpu = true;
                if (tryCreateEyePoseInterpreter(false) == null && eyePoseInterpreter != null) {
                    try {
                        eyePoseInputBuf.rewind();
                        eyePoseOutputBuf.rewind();
                        eyePoseInterpreter.run(eyePoseInputBuf, eyePoseOutputBuf);
                        return true;
                    } catch (Throwable ignored) {}
                }
            }
            return false;
        }
    }

    private void closeEyePoseDetectorOnly() {
        if (eyePoseInterpreter != null) {
            try { eyePoseInterpreter.close(); } catch (Exception ignored) {}
            eyePoseInterpreter = null;
        }
        if (eyePoseGpuDelegate != null) {
            try { eyePoseGpuDelegate.close(); } catch (Exception ignored) {}
            eyePoseGpuDelegate = null;
        }
        eyePoseUsingGpu = false;
        emaEyePoseMs = 0f;
        eyePoseFrameCount = 0;
    }

    private void closeDetectorOnly() {
        if (interpreter != null) {
            try {
                interpreter.close();
            } catch (Exception ignored) {
            }
            interpreter = null;
        }
        if (gpuDelegate != null) {
            try {
                gpuDelegate.close();
            } catch (Exception ignored) {
            }
            gpuDelegate = null;
        }
        usingGpuDelegate = false;
        detectorTier = -1;
        detectorModelType = -1;
    }

    private void releaseWorkerResources() {
        closeDetectorOnly();
        closeEyePoseDetectorOnly();
        eyePoseInputBuf = null;
        eyePoseInputFloatBuf = null;
        eyePoseInputRowFloats = null;
        eyePoseOutputBuf = null;
        eyePoseOutputFloats = null;
        scratchEyeBoxes.clear();
        inputBuf = null;
        inputFloatBuf = null;
        inputRowFloats = null;
        inputRowBytes = null;
        outputBuf = null;
        outputFloats = null;
        scratchBoxes.clear();
        HandlerThread t = Thread.currentThread() instanceof HandlerThread
                ? (HandlerThread) Thread.currentThread()
                : null;
        if (t != null) {
            t.quitSafely();
        }
    }
}

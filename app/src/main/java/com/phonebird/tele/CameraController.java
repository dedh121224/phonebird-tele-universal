package com.phonebird.tele;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.DynamicRangeProfiles;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.ExifInterface;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.util.Range;
import android.util.Rational;
import android.util.Size;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

public final class CameraController {
    private static final String TAG = "CameraController";
    public static volatile String lastDiagnosticNote = "";
    private static final List<String> RAW_BENCHMARK_LOG = new ArrayList<>();

    public static void recordRawBenchmark(String line) {
        if (line == null || line.isEmpty()) return;
        synchronized (RAW_BENCHMARK_LOG) {
            RAW_BENCHMARK_LOG.add(0, line);
            while (RAW_BENCHMARK_LOG.size() > 10) {
                RAW_BENCHMARK_LOG.remove(RAW_BENCHMARK_LOG.size() - 1);
            }
        }
    }

    public static List<String> getRawBenchmarkLogSnapshot() {
        synchronized (RAW_BENCHMARK_LOG) {
            return new ArrayList<>(RAW_BENCHMARK_LOG);
        }
    }

    public static final class PhotoSizeOption {
        public final int width;
        public final int height;
        public final boolean isMaxRes;

        public PhotoSizeOption(int width, int height, boolean isMaxRes) {
            this.width = width;
            this.height = height;
            this.isMaxRes = isMaxRes;
        }

        public long area() {
            return (long) width * height;
        }
    }

    public static final class CameraCapabilitiesInfo {
        public final String cameraId;
        public final boolean hasManualSensor;
        public final boolean hasRaw;
        public final boolean hasHlg10;
        public final boolean hasEdgeControl;
        public final boolean hasNrControl;
        public final boolean hasTonemapCurve;
        public final float minFocusDistance;
        public final float defaultAperture;
        public final Range<Float> zoomRange;
        public final Range<Integer> isoRange;
        public final Range<Long> exposureRange;
        public final Range<Integer> aeCompRange;
        public final float aeCompStep;
        public final List<PhotoSizeOption> photoSizes;
        public final List<Integer> supportedNormalFps;
        public final Map<Integer, Size> highSpeedMaxSizeForFps;
        public final Map<Integer, List<Size>> highSpeedSizesForFps;

        public CameraCapabilitiesInfo(
                String cameraId,
                boolean hasManualSensor,
                boolean hasRaw,
                boolean hasHlg10,
                boolean hasEdgeControl,
                boolean hasNrControl,
                boolean hasTonemapCurve,
                float minFocusDistance,
                float defaultAperture,
                Range<Float> zoomRange,
                Range<Integer> isoRange,
                Range<Long> exposureRange,
                Range<Integer> aeCompRange,
                float aeCompStep,
                List<PhotoSizeOption> photoSizes,
                List<Integer> supportedNormalFps,
                Map<Integer, Size> highSpeedMaxSizeForFps,
                Map<Integer, List<Size>> highSpeedSizesForFps) {
            this.cameraId = cameraId;
            this.hasManualSensor = hasManualSensor;
            this.hasRaw = hasRaw;
            this.hasHlg10 = hasHlg10;
            this.hasEdgeControl = hasEdgeControl;
            this.hasNrControl = hasNrControl;
            this.hasTonemapCurve = hasTonemapCurve;
            this.minFocusDistance = minFocusDistance;
            this.defaultAperture = defaultAperture;
            this.zoomRange = zoomRange;
            this.isoRange = isoRange;
            this.exposureRange = exposureRange;
            this.aeCompRange = aeCompRange;
            this.aeCompStep = aeCompStep;
            this.photoSizes = photoSizes;
            this.supportedNormalFps = supportedNormalFps;
            this.highSpeedMaxSizeForFps = highSpeedMaxSizeForFps;
            this.highSpeedSizesForFps = highSpeedSizesForFps;
        }
    }

    public interface Callback {
        void onToast(String msg);
        void onFallbackHighSpeedTo60();
        void onCameraOpenedInfo(CameraCapabilitiesInfo info);
        void onLensRuntimeStatus(String openId, String activePhysicalId, float focalLengthMm, float zoomRatio, boolean isPhysicalDirect);
        void onCaptureBusyChanged(boolean capturing);
        void onPhotoSaved(boolean success, String message, PhotoSaver.SavedMedia media);
        void onHighSpeedRecordingStopped(VideoRecorder.SavedVideoResult result);
        void onHighSpeedRecordingError(String message);
        void onLockStateChanged(boolean aeLocked, boolean afLocked);
        void onZslRuntimeStateChanged(boolean warm);
    }

    private static final class RawZslFrameHolder {
        final Image image;
        final long timestampNs;
        final long exposureTimeNs;
        final int iso;

        RawZslFrameHolder(Image image, long timestampNs, long exposureTimeNs, int iso) {
            this.image = image;
            this.timestampNs = timestampNs;
            this.exposureTimeNs = exposureTimeNs;
            this.iso = iso;
        }
    }

    private static final class PendingShot {
        final long shotId;
        final String baseName;
        final int jpegOrient;
        final int exifOrient;
        final float wd, hd, vw, vh;
        final float captureTx, captureTy;
        final boolean hasCaptureTxTy;
        final StabParams params;
        final CubeLut activeLut;
        final boolean expectRaw;
        final float[] birdBoxNorm;

        long sensorTimestamp = -1L;
        TotalCaptureResult result;
        byte[] jpegBytes;
        Image rawImage;
        boolean jpegDispatched = false;
        boolean rawDispatched = false;
        boolean timedOut = false;

        PendingShot(long shotId, String baseName, int jpegOrient, int exifOrient,
                    float wd, float hd, float vw, float vh,
                    float captureTx, float captureTy, boolean hasCaptureTxTy,
                    StabParams params, CubeLut activeLut, boolean expectRaw, float[] birdBoxNorm) {
            this.shotId = shotId;
            this.baseName = baseName;
            this.jpegOrient = jpegOrient;
            this.exifOrient = exifOrient;
            this.wd = wd;
            this.hd = hd;
            this.vw = vw;
            this.vh = vh;
            this.captureTx = captureTx;
            this.captureTy = captureTy;
            this.hasCaptureTxTy = hasCaptureTxTy;
            this.params = params;
            this.activeLut = activeLut;
            this.expectRaw = expectRaw;
            this.birdBoxNorm = birdBoxNorm;
        }
    }

    private static final class PendingRawBurst {
        final long burstId;
        final int stackMode;
        final int expectedCount;
        final String baseName;
        final String dngBaseName;
        final int jpegOrient;
        final int exifOrient;
        final float wd, hd, vw, vh;
        final float captureTx, captureTy;
        final boolean hasCaptureTxTy;
        final float sensorCropZoom;
        final float liftEv;
        final StabParams params;
        final CubeLut activeLut;
        final boolean expectDng;
        final float[] birdBoxNorm;
        final long submitElapsedMs;
        final long[] plannedExpNs;
        final int[] plannedIso;
        final RawProcessor.RawFrameSnapshot[] frames;
        final TotalCaptureResult[] results;
        final long[] sensorTimestampsNs;
        final Map<Long, Integer> tsToSlot = new HashMap<>();

        long lastImageArrivedElapsedMs = 0L;
        long refTimestampNs = -1L;
        int receivedRawCount = 0;
        int receivedResultCount = 0;
        int fifoNextSlot = 0;
        Image dngImage = null;
        boolean dispatched = false;
        boolean dngDispatched = false;

        PendingRawBurst(
                long burstId,
                int stackMode,
                int expectedCount,
                String baseName,
                int jpegOrient,
                int exifOrient,
                float wd,
                float hd,
                float vw,
                float vh,
                float captureTx,
                float captureTy,
                boolean hasCaptureTxTy,
                float sensorCropZoom,
                float liftEv,
                StabParams params,
                CubeLut activeLut,
                boolean expectDng,
                float[] birdBoxNorm,
                long submitElapsedMs,
                long[] plannedExpNs,
                int[] plannedIso) {
            this.burstId = burstId;
            this.stackMode = stackMode;
            this.expectedCount = expectedCount;
            this.baseName = baseName;
            this.dngBaseName = baseName + "_" + StabParams.buildPhotoTechSuffix(
                    stackMode, expectedCount, false, params.superRes25Mp && stackMode != StabParams.STACK_RAW_SINGLE);
            this.jpegOrient = jpegOrient;
            this.exifOrient = exifOrient;
            this.wd = wd;
            this.hd = hd;
            this.vw = vw;
            this.vh = vh;
            this.captureTx = captureTx;
            this.captureTy = captureTy;
            this.hasCaptureTxTy = hasCaptureTxTy;
            this.sensorCropZoom = sensorCropZoom;
            this.liftEv = liftEv;
            this.params = params;
            this.activeLut = activeLut;
            this.expectDng = expectDng;
            this.birdBoxNorm = birdBoxNorm;
            this.submitElapsedMs = submitElapsedMs;
            this.plannedExpNs = plannedExpNs;
            this.plannedIso = plannedIso;
            this.frames = new RawProcessor.RawFrameSnapshot[expectedCount];
            this.results = new TotalCaptureResult[expectedCount];
            this.sensorTimestampsNs = new long[expectedCount];
        }
    }

    private static final class YuvZslFrameHolder {
        final Image image;
        final long timestampNs;
        final long exposureTimeNs;
        final int iso;

        YuvZslFrameHolder(Image image, long timestampNs, long exposureTimeNs, int iso) {
            this.image = image;
            this.timestampNs = timestampNs;
            this.exposureTimeNs = exposureTimeNs;
            this.iso = iso;
        }
    }

    private static final class PendingYuvBurst {
        final long burstId;
        final int stackMode;
        final boolean isIsz;
        final boolean isMaxResCrop;
        final int expectedCount;
        final String baseName;
        final int jpegOrient;
        final float wd, hd, vw, vh;
        final float captureTx, captureTy;
        final boolean hasCaptureTxTy;
        final float sensorCropZoom;
        final float liftEv;
        final StabParams params;
        final CubeLut activeLut;
        final YuvProcessor.PreviewColorRef previewColorRef;
        final float[] birdBoxNorm;
        final long submitElapsedMs;
        final long[] plannedExpNs;
        final int[] plannedIso;
        final YuvProcessor.YuvFrameSnapshot[] frames;
        final TotalCaptureResult[] results;
        final long[] sensorTimestampsNs;
        final Map<Long, Integer> tsToSlot = new HashMap<>();

        long lastImageArrivedElapsedMs = 0L;
        long refTimestampNs = -1L;
        int receivedYuvCount = 0;
        int receivedResultCount = 0;
        int fifoNextSlot = 0;
        boolean dispatched = false;

        PendingYuvBurst(
                long burstId,
                int stackMode,
                boolean isIsz,
                boolean isMaxResCrop,
                int expectedCount,
                String baseName,
                int jpegOrient,
                float wd,
                float hd,
                float vw,
                float vh,
                float captureTx,
                float captureTy,
                boolean hasCaptureTxTy,
                float sensorCropZoom,
                float liftEv,
                StabParams params,
                CubeLut activeLut,
                YuvProcessor.PreviewColorRef previewColorRef,
                float[] birdBoxNorm,
                long submitElapsedMs,
                long[] plannedExpNs,
                int[] plannedIso) {
            this.burstId = burstId;
            this.stackMode = stackMode;
            this.isIsz = isIsz;
            this.isMaxResCrop = isMaxResCrop;
            this.expectedCount = expectedCount;
            this.baseName = baseName;
            this.jpegOrient = jpegOrient;
            this.wd = wd;
            this.hd = hd;
            this.vw = vw;
            this.vh = vh;
            this.captureTx = captureTx;
            this.captureTy = captureTy;
            this.hasCaptureTxTy = hasCaptureTxTy;
            this.sensorCropZoom = sensorCropZoom;
            this.liftEv = liftEv;
            this.params = params;
            this.activeLut = activeLut;
            this.previewColorRef = previewColorRef;
            this.birdBoxNorm = birdBoxNorm;
            this.submitElapsedMs = submitElapsedMs;
            this.plannedExpNs = plannedExpNs;
            this.plannedIso = plannedIso;
            this.frames = new YuvProcessor.YuvFrameSnapshot[expectedCount];
            this.results = new TotalCaptureResult[expectedCount];
            this.sensorTimestampsNs = new long[expectedCount];
        }
    }

    private static final class PendingHybridBurst {
        final long burstId;
        final int stackMode;
        final int expectedCount;
        final String baseName;
        final String dngBaseName;
        final int jpegOrient;
        final int exifOrient;
        final float wd, hd, vw, vh;
        final float captureTx, captureTy;
        final boolean hasCaptureTxTy;
        final float liftEv;
        final float yuvLiftEv;
        final StabParams params;
        final CubeLut activeLut;
        final YuvProcessor.PreviewColorRef previewColorRef;
        final boolean expectDng;
        final float[] birdBoxNorm;
        final long submitElapsedMs;
        final long[] plannedExpNs;
        final int[] plannedIso;
        final RawProcessor.RawFrameSnapshot[] rawFrames;
        final YuvProcessor.YuvFrameSnapshot[] yuvFrames;
        final TotalCaptureResult[] results;
        final long[] sensorTimestampsNs;
        final Map<Long, Integer> tsToSlot = new HashMap<>();

        long lastImageArrivedElapsedMs = 0L;
        long refTimestampNs = -1L;
        int receivedRawCount = 0;
        int receivedYuvCount = 0;
        int receivedResultCount = 0;
        int rawFifoNextSlot = 0;
        int yuvFifoNextSlot = 0;
        Image dngImage = null;
        boolean dispatched = false;
        boolean dngDispatched = false;

        PendingHybridBurst(
                long burstId,
                int stackMode,
                int expectedCount,
                String baseName,
                int jpegOrient,
                int exifOrient,
                float wd,
                float hd,
                float vw,
                float vh,
                float captureTx,
                float captureTy,
                boolean hasCaptureTxTy,
                float liftEv,
                float yuvLiftEv,
                StabParams params,
                CubeLut activeLut,
                YuvProcessor.PreviewColorRef previewColorRef,
                boolean expectDng,
                float[] birdBoxNorm,
                long submitElapsedMs,
                long[] plannedExpNs,
                int[] plannedIso) {
            this.burstId = burstId;
            this.stackMode = stackMode;
            this.expectedCount = expectedCount;
            this.baseName = baseName;
            this.dngBaseName = baseName + "_" + StabParams.buildPhotoTechSuffix(
                    stackMode, expectedCount, false,
                    params.superRes25Mp && stackMode != StabParams.STACK_RAW_SINGLE,
                    StabParams.MF_ENGINE_HYBRID, false);
            this.jpegOrient = jpegOrient;
            this.exifOrient = exifOrient;
            this.wd = wd;
            this.hd = hd;
            this.vw = vw;
            this.vh = vh;
            this.captureTx = captureTx;
            this.captureTy = captureTy;
            this.hasCaptureTxTy = hasCaptureTxTy;
            this.liftEv = liftEv;
            this.yuvLiftEv = yuvLiftEv;
            this.params = params;
            this.activeLut = activeLut;
            this.previewColorRef = previewColorRef;
            this.expectDng = expectDng;
            this.birdBoxNorm = birdBoxNorm;
            this.submitElapsedMs = submitElapsedMs;
            this.plannedExpNs = plannedExpNs;
            this.plannedIso = plannedIso;
            this.rawFrames = new RawProcessor.RawFrameSnapshot[expectedCount];
            this.yuvFrames = new YuvProcessor.YuvFrameSnapshot[expectedCount];
            this.results = new TotalCaptureResult[expectedCount];
            this.sensorTimestampsNs = new long[expectedCount];
        }
    }

    private final Context context;
    private final CameraManager cameraManager;
    private final FrameMeta frameMeta;
    private final LumaMeter lumaMeter;
    private final GyroStabilizer gyro;
    private final RenderThread renderThread;
    private final PhotoSaver photoSaver;
    private final Callback callback;

    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private Executor cameraExecutor;

    private volatile StabParams params;
    private volatile CubeLut activeLut;
    private SurfaceTexture previewTexture;
    private Surface previewSurface;

    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private CameraCharacteristics currentChars;
    private CameraCapabilitiesInfo currentCapsInfo;
    private String openCameraId = "";
    private boolean openedViaPhysicalFallbackGuard = false;
    private boolean isOpeningCamera = false;
    private boolean isClosingCamera = false;
    private boolean pendingReopenAfterClose = false;
    private long nextReopenDelayMs = 0L;
    private int physicalOpenRetryCount = 0;
    private int serviceReconnectRetries = 0;
    private long openAttemptToken = 0L;
    private String lastReportedLensKey = "";

    private ImageReader yuvReader;
    private ImageReader yuvBurstReader;
    private ImageReader jpegReader;
    private ImageReader rawReader;
    private Surface hsPersistentSurface;
    private Size activeHsSize = null;
    private Range<Integer> activeHsPreviewRange = null;
    private Range<Integer> activeHsRecordRange = null;
    private volatile boolean highSpeedRecordingActive = false;
    private VideoRecorder activeHsRecorder = null;
    private String lastHighSpeedError = "";
    private Size previewSize = new Size(1440, 1080);
    private Size yuvSize = new Size(640, 360);
    private Size fullYuvSize = new Size(4096, 3072);
    private Size jpegSize = new Size(4096, 3072);
    private Size rawSize = new Size(4096, 3072);
    private Size maxResRawSize = null;
    private Size maxResYuvSize = null;
    private Size[] maxResStSizes = null;
    private boolean selectedPhotoIsMaxRes = false;
    private boolean selectedRawBurstIsMaxRes = false;
    private boolean selectedYuvBurstIsMaxRes = false;
    private boolean selectedVideoIsMaxRes = false;
    private boolean activeMainHasOis = false;
    private boolean fallbackLogicalForActiveSlot = false;
    private final Set<String> failedPhysicalCameraIds = new LinkedHashSet<>();
    private int sessionFallbackLevel = 0;
    private int highSpeedFallbackLevel = 0;
    private Size highSpeedInitialChoice = null;

    private boolean tapFocusActive = false;
    private MeteringRectangle[] tapAfRegions = null;
    private volatile BirdTracker birdTracker;
    private volatile long manualTapAfYieldUntilMs = 0L;
    private boolean birdAfActive = false;
    private MeteringRectangle[] birdAfRegions = null;
    private final BirdTrackCore.BirdAfGate birdAfGate = new BirdTrackCore.BirdAfGate();
    private boolean birdAeActive = false;
    private MeteringRectangle[] birdAeRegions = null;
    private float lastBirdAeX = 0.5f;
    private float lastBirdAeY = 0.5f;
    private long lastBirdAeMs = 0L;

    private void resetBirdAfAeLocked() {
        birdAfActive = false;
        birdAfRegions = null;
        birdAfGate.reset();
        birdAeActive = false;
        birdAeRegions = null;
        lastBirdAeMs = 0L;
    }
    private boolean tapMeterActive = false;
    private MeteringRectangle[] tapAeRegions = null;
    private volatile boolean aeLocked = false;
    private boolean aeLockUsedManualEvShift = false;
    private int aeLockBaseIso = 0;
    private long aeLockBaseExpNs = 0L;
    private float aeLockBaseEv = 0f;
    private long aeLockToken = 0L;
    private volatile boolean afLocked = false;
    private PendingRawBurst activeRawBurst = null;
    private PendingYuvBurst activeYuvBurst = null;
    private PendingHybridBurst activeHybridBurst = null;
    private long nextBurstId = 1L;
    private final ArrayDeque<RawZslFrameHolder> rawZslRing = new ArrayDeque<>(8);
    private final ArrayDeque<YuvZslFrameHolder> yuvZslRing = new ArrayDeque<>(8);
    private final Map<Long, TotalCaptureResult> recentRawResults = new LinkedHashMap<>();
    private boolean oisForceOnRejected = false;
    private int hsMetaCounter = 0;
    private int actualTargetFps = 30;
    private Range<Integer> activeFpsRange = null;
    private boolean activeHighSpeedSession = false;
    private Range<Float> activeZoomRange = null;
    private Range<Long> activeExpRange = null;
    private Range<Integer> activeIsoRange = null;
    private long maxFrameDurationNs = 100_000_000L;
    private Rect activeArrayRect = new Rect(0, 0, 4000, 3000);
    private int[] supportedOisModes = null;
    private int[] supportedVideoStabModes = null;
    private int[] supportedAfModes = null;
    private int[] supportedEdgeModes = null;
    private int[] supportedNrModes = null;
    private int[] supportedTonemapModes = null;
    private int maxAfRegions = 0;
    private int maxAeRegions = 0;
    private Range<Integer> aeCompRange = null;
    private Rational aeCompStep = new Rational(1, 1);

    private volatile boolean previewPaused = false;
    private boolean pendingRecreateSessionOnResume = false;
    private boolean pendingReopenOnResume = false;
    private volatile boolean zslRuntimeWarm = false;
    private final Runnable zslWarmTimeoutRunnable = () -> {
        if (!CameraController.this.isStarted
                || CameraController.this.params == null
                || !CameraController.this.params.isSmartZslMode()
                || !CameraController.this.zslRuntimeWarm) {
            return;
        }
        setZslRuntimeWarmLocked(false);
        clearRawZslRing();
        clearYuvZslRing();
        recentRawResults.clear();
        if (!previewPaused && cameraDevice != null && captureSession != null) {
            updateRepeatingRequest();
        }
    };

    private void setZslRuntimeWarmLocked(boolean warm) {
        boolean changed = (this.zslRuntimeWarm != warm);
        this.zslRuntimeWarm = warm;
        frameMeta.zslRuntimeWarm = warm;
        if (changed && callback != null) {
            callback.onZslRuntimeStateChanged(warm);
        }
    }

    private void cancelSmartZslWarmLocked(boolean clearRings) {
        if (cameraHandler != null) {
            cameraHandler.removeCallbacks(zslWarmTimeoutRunnable);
        }
        setZslRuntimeWarmLocked(false);
        if (clearRings) {
            clearRawZslRing();
            clearYuvZslRing();
            recentRawResults.clear();
        }
    }

    private void armSmartZslWarmWindow() {
        StabParams p = this.params;
        if (p == null || !p.isEffectiveZslEnabled()) {
            cancelSmartZslWarmLocked(true);
            return;
        }
        if (p.zslWarmTimeoutSec <= 0) {
            if (cameraHandler != null) {
                cameraHandler.removeCallbacks(zslWarmTimeoutRunnable);
            }
            return;
        }
        if (previewPaused || !isStarted || cameraDevice == null || captureSession == null || cameraHandler == null) {
            return;
        }
        boolean wasWarm = this.zslRuntimeWarm;
        setZslRuntimeWarmLocked(true);
        cameraHandler.removeCallbacks(zslWarmTimeoutRunnable);
        cameraHandler.postDelayed(zslWarmTimeoutRunnable, p.zslWarmTimeoutSec * 1000L);
        if (!wasWarm) {
            updateRepeatingRequest();
        }
    }

    private boolean isZslStreamPermittedNow(StabParams p) {
        return p != null
                && p.isEffectiveZslEnabled()
                && !previewPaused
                && (p.zslWarmTimeoutSec <= 0 || zslRuntimeWarm);
    }

    private boolean resolveEisCaptureOffset(
            StabParams p,
            long refTsNs,
            long expNs,
            long skewNs,
            float wd,
            float hd,
            float vw,
            float vh,
            float existingTx,
            float existingTy,
            boolean hasExisting,
            float[] outTxTy) {
        if (hasExisting) {
            outTxTy[0] = existingTx;
            outTxTy[1] = existingTy;
            return true;
        }
        if (gyro != null && p != null && wd > 0f && hd > 0f && vw > 0f && vh > 0f) {
            long tRealtimeNs = FrameMeta.toRealtimeNs(refTsNs, frameMeta.timestampSource)
                    + expNs / 2L
                    + skewNs / 2L
                    + (long) (p.timeOffsetMs * 1_000_000.0f);
            float[] corr = new float[3];
            float[] margins = new float[2];
            gyro.getCorrection(tRealtimeNs, wd, hd, vw, vh, p, corr, margins);
            outTxTy[0] = corr[0];
            outTxTy[1] = corr[1];
            return true;
        }
        outTxTy[0] = 0f;
        outTxTy[1] = 0f;
        return false;
    }

    private long nextShotId = 1L;
    private final Map<Long, PendingShot> shotsById = new HashMap<>();
    private final Map<Long, PendingShot> shotsByTimestamp = new HashMap<>();

    private boolean isStarted = false;

    private final Runnable closeTimeoutRunnable = () -> {
        if (isClosingCamera) {
            Log.w(TAG, "Timed out waiting for camera onClosed, forcing reopen");
            isClosingCamera = false;
            if (pendingReopenAfterClose && isStarted && previewTexture != null) {
                pendingReopenAfterClose = false;
                physicalOpenRetryCount = 0;
                openTargetCameraNow();
            }
        }
    };

    public CameraController(
            Context context,
            StabParams initialParams,
            FrameMeta frameMeta,
            LumaMeter lumaMeter,
            GyroStabilizer gyro,
            RenderThread renderThread,
            PhotoSaver photoSaver,
            Callback callback) {
        this.context = context.getApplicationContext();
        this.cameraManager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        this.params = initialParams;
        this.frameMeta = frameMeta;
        this.lumaMeter = lumaMeter;
        this.gyro = gyro;
        this.renderThread = renderThread;
        this.photoSaver = photoSaver;
        this.callback = callback;
        this.lumaMeter.setHighlightEvListener(newBiasEv -> {
            if (cameraHandler != null && isStarted && params != null
                    && params.captureMode == StabParams.MODE_PHOTO
                    && params.evAuto && !params.usesManualSensorExposure()) {
                cameraHandler.post(this::updateRepeatingRequest);
            }
        });
    }

    public void setActiveLut(CubeLut lut) {
        this.activeLut = lut;
    }

    public void setBirdTracker(BirdTracker tracker) {
        this.birdTracker = tracker;
    }

    public void start() {
        if (isStarted) return;
        isStarted = true;
        cameraThread = new HandlerThread("CameraThread");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());
        cameraExecutor = command -> {
            if (cameraHandler != null) cameraHandler.post(command);
        };
        if (previewTexture != null) {
            cameraHandler.post(this::openTargetCamera);
        }
    }

    public void stop() {
        isStarted = false;
        if (cameraHandler != null) {
            final HandlerThread t = cameraThread;
            cameraHandler.post(() -> {
                cameraHandler.removeCallbacks(closeTimeoutRunnable);
                previewPaused = false;
                pendingRecreateSessionOnResume = false;
                pendingReopenOnResume = false;
                cancelSmartZslWarmLocked(true);
                resetBirdAfAeLocked();
                manualTapAfYieldUntilMs = 0L;
                isOpeningCamera = false;
                isClosingCamera = false;
                pendingReopenAfterClose = false;
                closeCameraInternal();
                if (t != null) t.quitSafely();
            });
            try {
                if (t != null) t.join(800);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            cameraThread = null;
            cameraHandler = null;
            cameraExecutor = null;
        }
    }

    public void setSurfaceTexture(SurfaceTexture st) {
        this.previewTexture = st;
        if (cameraHandler != null && isStarted) {
            cameraHandler.post(this::openTargetCamera);
        }
    }

    private static int desiredLumaMode(StabParams p) {
        if (p.isoAuto && !p.shutterAuto) return LumaMeter.MODE_AUTO_ISO;
        if (!p.isoAuto && p.shutterAuto) return LumaMeter.MODE_AUTO_SHUTTER;
        if (!p.isoAuto && !p.shutterAuto) return LumaMeter.MODE_METER_ONLY;
        if (p.captureMode == StabParams.MODE_PHOTO && p.evAuto) return LumaMeter.MODE_METER_ONLY;
        return LumaMeter.MODE_OFF;
    }

    public boolean isHighSpeedSessionActive() {
        return activeHighSpeedSession
                && hsPersistentSurface != null
                && captureSession instanceof CameraConstrainedHighSpeedCaptureSession;
    }

    public void onParamsUpdated(StabParams newParams) {
        StabParams old = this.params;
        this.params = newParams;
        if (cameraHandler == null || !isStarted) return;
        cameraHandler.post(() -> {
            long maxAutoSh = (newParams.captureMode == StabParams.MODE_VIDEO)
                    ? (1_000_000_000L / Math.max(24, Math.min(60, newParams.videoFps)))
                    : 100_000_000L;
            lumaMeter.setMaxAutoShutterNs(maxAutoSh);

            int oldLuma = desiredLumaMode(old);
            int newLuma = desiredLumaMode(newParams);
            int refIso = !old.isoAuto ? old.manualIso : (frameMeta.lastAeIso > 0 ? frameMeta.lastAeIso : frameMeta.iso);
            long refExpNs = !old.shutterAuto ? old.manualShutterNs : (frameMeta.lastAeExposureNs > 0L ? frameMeta.lastAeExposureNs : frameMeta.exposureTimeNs);
            double refProduct = Math.max(100, refIso) * (double) Math.max(100_000L, refExpNs);

            if (newLuma == LumaMeter.MODE_AUTO_ISO) {
                if (oldLuma == LumaMeter.MODE_AUTO_ISO && old.manualShutterNs == newParams.manualShutterNs) {
                    lumaMeter.updateEvBias(newParams.effectiveEvBias());
                } else {
                    int initIso = (int) Math.round(refProduct / Math.max(10_000L, newParams.manualShutterNs));
                    lumaMeter.configure(LumaMeter.MODE_AUTO_ISO, initIso, newParams.manualShutterNs, newParams.effectiveEvBias());
                }
            } else if (newLuma == LumaMeter.MODE_AUTO_SHUTTER) {
                if (oldLuma == LumaMeter.MODE_AUTO_SHUTTER && old.manualIso == newParams.manualIso) {
                    lumaMeter.updateEvBias(newParams.effectiveEvBias());
                } else {
                    long initExp = Math.round(refProduct / Math.max(25, newParams.manualIso));
                    lumaMeter.configure(LumaMeter.MODE_AUTO_SHUTTER, newParams.manualIso, initExp, newParams.effectiveEvBias());
                }
            } else {
                lumaMeter.configure(newLuma, newParams.manualIso, newParams.manualShutterNs, newParams.effectiveEvBias());
            }
            if (old.evAuto != newParams.evAuto || !newParams.evAuto) {
                lumaMeter.resetAutoHighlightEv();
            }



            boolean zslPolicyChanged = (old.captureMode != newParams.captureMode)
                    || (old.activeSlot != newParams.activeSlot)
                    || (old.photoStackMode != newParams.photoStackMode)
                    || (old.effectiveMultiFrameEngine() != newParams.effectiveMultiFrameEngine())
                    || (old.isEffectiveZslEnabled() != newParams.isEffectiveZslEnabled())
                    || (old.zslWarmTimeoutSec != newParams.zslWarmTimeoutSec);
            if (zslPolicyChanged) {
                cancelSmartZslWarmLocked(false);
            }

            String desiredId = resolveDesiredCameraId(newParams);
            if (!desiredId.isEmpty() && (!desiredId.equals(openCameraId) || isClosingCamera || isOpeningCamera)) {
                if (previewPaused) {
                    pendingReopenOnResume = true;
                    cancelSmartZslWarmLocked(true);
                } else {
                    openTargetCamera();
                }
                return;
            }

            boolean needRecreateSession = (old.captureMode != newParams.captureMode);
            if (!needRecreateSession && newParams.captureMode == StabParams.MODE_VIDEO) {
                needRecreateSession = (old.videoFps != newParams.videoFps)
                        || (old.videoRes != newParams.videoRes)
                        || (old.videoAspect != newParams.videoAspect)
                        || (old.videoHlg10Input != newParams.videoHlg10Input)
                        || (old.videoOversample != newParams.videoOversample)
                        || (old.isIszZoomSlot() != newParams.isIszZoomSlot())
                        || (desiredLumaMode(old) != desiredLumaMode(newParams))
;
            } else if (!needRecreateSession && newParams.captureMode == StabParams.MODE_PHOTO) {
                needRecreateSession = (old.photoResW != newParams.photoResW)
                        || (old.photoResH != newParams.photoResH)
                        || (old.photoPreview720p != newParams.photoPreview720p)
                        || (old.photoIncludesRaw() != newParams.photoIncludesRaw())
                        || (old.isEffectiveZslEnabled() != newParams.isEffectiveZslEnabled())
                        || (old.isRawPipelineMode() != newParams.isRawPipelineMode())
                        || (old.effectiveMultiFrameEngine() != newParams.effectiveMultiFrameEngine())
                        || (old.isIszZoomSlot() != newParams.isIszZoomSlot())
                        || (old.activeLens() != newParams.activeLens())
;
            }

            if (!isRawZslStreamingActive(newParams)) {
                clearRawZslRing();
            }
            if (!isYuvZslStreamingActive(newParams)) {
                clearYuvZslRing();
            }
            if (!isRawZslStreamingActive(newParams) && !isYuvZslStreamingActive(newParams)) {
                recentRawResults.clear();
            }

            if (!newParams.birdTrackEnabled || newParams.manualFocus) {
                resetBirdAfAeLocked();
            }

            if (previewPaused) {
                if (needRecreateSession) {
                    pendingRecreateSessionOnResume = true;
                }
                return;
            }

            if (needRecreateSession && cameraDevice != null) {
                sessionFallbackLevel = 0;
                highSpeedFallbackLevel = 0;
                highSpeedInitialChoice = null;
                lastHighSpeedError = "";
                createSession();
            } else {
                updateRepeatingRequest();
            }
        });
    }

    public void pausePreview() {
        if (cameraHandler == null || !isStarted) return;
        cameraHandler.post(() -> {
            if (previewPaused) return;
            previewPaused = true;
            resetBirdAfAeLocked();
            cancelSmartZslWarmLocked(true);
            if (captureSession != null) {
                try {
                    captureSession.stopRepeating();
                } catch (Exception ignored) {
                }
            }
        });
    }

    public void resumePreview() {
        if (cameraHandler == null || !isStarted) return;
        cameraHandler.post(() -> {
            if (!previewPaused) return;
            previewPaused = false;
            if (callback != null) {
                callback.onZslRuntimeStateChanged(zslRuntimeWarm);
            }
            if (pendingReopenOnResume || cameraDevice == null) {
                pendingReopenOnResume = false;
                pendingRecreateSessionOnResume = false;
                openTargetCamera();
            } else if (pendingRecreateSessionOnResume || captureSession == null) {
                pendingRecreateSessionOnResume = false;
                sessionFallbackLevel = 0;
                highSpeedFallbackLevel = 0;
                highSpeedInitialChoice = null;
                lastHighSpeedError = "";
                createSession();
            } else {
                updateRepeatingRequest();
            }
        });
    }

    public boolean isAeLocked() {
        return aeLocked;
    }

    public boolean isAfLocked() {
        return afLocked;
    }

    private void notifyLockState() {
        if (callback != null) {
            callback.onLockStateChanged(aeLocked, afLocked);
        }
    }

    private void notifyCaptureBusy(boolean capturing) {
        if (callback != null) {
            callback.onCaptureBusyChanged(capturing);
        }
    }

    private void captureAeLockBaseline(StabParams p) {
        aeLockBaseIso = (!p.isoAuto) ? p.manualIso
                : (lumaMeter.getMode() == LumaMeter.MODE_AUTO_ISO
                ? lumaMeter.getCurrentManualIso()
                : (frameMeta.iso > 0 ? frameMeta.iso : 400));
        aeLockBaseExpNs = (!p.shutterAuto) ? p.manualShutterNs
                : (lumaMeter.getMode() == LumaMeter.MODE_AUTO_SHUTTER
                ? lumaMeter.getCurrentManualExposureNs()
                : (frameMeta.exposureTimeNs > 0L ? frameMeta.exposureTimeNs : 10_000_000L));
        aeLockBaseEv = p.effectiveEvBias();
    }

    public void setAeLocked(boolean lock) {
        if (cameraHandler == null || !isStarted) return;
        cameraHandler.post(() -> {
            aeLockToken++;
            aeLockUsedManualEvShift = false;
            if (lock) {
                captureAeLockBaseline(this.params);
                aeLocked = true;
                lumaMeter.setLocked(true);
            } else {
                aeLocked = false;
                lumaMeter.setLocked(false);
            }
            notifyLockState();
            updateRepeatingRequest();
        });
    }

    public void setAfLocked(boolean lock) {
        if (cameraHandler == null || !isStarted) return;
        cameraHandler.post(() -> {
            StabParams p = this.params;
            if (lock) {
                afLocked = true;
                tapFocusActive = true;
                resetBirdAfAeLocked();
                notifyLockState();
                updateRepeatingRequest();
            } else {
                afLocked = false;
                tapFocusActive = false;
                tapAfRegions = null;
                resetBirdAfAeLocked();
                notifyLockState();
                if (cameraDevice != null && captureSession != null && previewSurface != null && !activeHighSpeedSession && !p.manualFocus) {
                    try {
                        CaptureRequest.Builder cancel = createActiveRepeatingCompatibleBuilder(p, true);
                        applyCommonSettings(cancel, false);
                        cancel.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
                        captureSession.capture(cancel.build(), previewCallback, cameraHandler);
                    } catch (Exception ignored) {
                    }
                }
                updateRepeatingRequest();
            }
        });
    }

    private void mapTouchToSensorNorm(float touchX, float touchY, float vw, float vh, StabParams p,
                                      float[] outNorm, float[] outZoomedNorm) {
        float wd = renderThread.getLatestWd();
        float hd = renderThread.getLatestHd();
        float tx = renderThread.getLatestTx();
        float ty = renderThread.getLatestTy();
        int rotDeg = renderThread.getEffectivePreviewRot();
        float effCropZ = p.effectiveCropZ() * Math.max(1.0f, frameMeta.shaderExtraZoom);
        StabMath.screenTapToSensorNormalized(
                touchX, touchY, vw, vh, wd, hd, effCropZ, tx, ty,
                frameMeta.sensorOrientation, rotDeg, outNorm);
        float zoom = Math.max(1.0f, frameMeta.zoomRatio);
        StabMath.applyZoomToSensorNormalized(outNorm[0], outNorm[1], zoom, outZoomedNorm);
    }

    public void longPressSpotLockAe(float touchX, float touchY, float vw, float vh) {
        if (cameraHandler == null || !isStarted) return;
        cameraHandler.post(() -> {
            if (cameraDevice == null || captureSession == null || previewSurface == null) return;
            StabParams p = this.params;
            if (p.isFullManualExposure()) {
                postToast("全手動 M 模式曝光已固定");
                return;
            }
            float[] norm = new float[2];
            float[] zoomedNorm = new float[2];
            mapTouchToSensorNorm(touchX, touchY, vw, vh, p, norm, zoomedNorm);
            float zoom = Math.max(1.0f, frameMeta.zoomRatio);

            lumaMeter.setMeterPoint(norm[0], norm[1]);
            if (maxAeRegions > 0) {
                MeteringRectangle aeRect = buildMeteringRect(zoomedNorm[0], zoomedNorm[1], 0.06f / zoom);
                tapAeRegions = aeRect != null ? new MeteringRectangle[]{aeRect} : null;
                tapMeterActive = (tapAeRegions != null);
            } else {
                tapAeRegions = null;
                tapMeterActive = false;
            }

            aeLocked = false;
            aeLockUsedManualEvShift = false;
            lumaMeter.setLocked(false);
            notifyLockState();
            updateRepeatingRequest();

            final long lockTok = ++aeLockToken;
            cameraHandler.postDelayed(() -> {
                if (lockTok != aeLockToken || !isStarted || cameraDevice == null) return;
                captureAeLockBaseline(this.params);
                aeLockUsedManualEvShift = false;
                aeLocked = true;
                lumaMeter.setLocked(true);
                notifyLockState();
                updateRepeatingRequest();
                postToast("🔒 已鎖定該點測光 (AE-L)｜對焦維持獨立");
            }, 450L);
        });
    }

    static MeteringRectangle buildCenteredMeteringRect(Rect arrayRect, float halfFrac, int weight) {
        if (arrayRect == null || arrayRect.width() <= 0 || arrayRect.height() <= 0) {
            return null;
        }
        int aw = arrayRect.width();
        int ah = arrayRect.height();
        int cx = arrayRect.left + aw / 2;
        int cy = arrayRect.top + ah / 2;
        int halfW = Math.max(10, Math.round(aw * halfFrac));
        int halfH = Math.max(10, Math.round(ah * halfFrac));
        int left = Math.max(arrayRect.left, Math.min(arrayRect.right - 2 * halfW, cx - halfW));
        int top = Math.max(arrayRect.top, Math.min(arrayRect.bottom - 2 * halfH, cy - halfH));
        int w = Math.max(2, Math.min(2 * halfW, arrayRect.right - left));
        int h = Math.max(2, Math.min(2 * halfH, arrayRect.bottom - top));
        return new MeteringRectangle(left, top, w, h, weight);
    }

    private MeteringRectangle buildMeteringRect(float nx, float ny, float halfFrac) {
        if (activeArrayRect == null || activeArrayRect.width() <= 0 || activeArrayRect.height() <= 0) {
            return null;
        }
        int aw = activeArrayRect.width();
        int ah = activeArrayRect.height();
        int cx = activeArrayRect.left + Math.round(nx * aw);
        int cy = activeArrayRect.top + Math.round(ny * ah);
        int halfW = Math.max(10, Math.round(aw * halfFrac));
        int halfH = Math.max(10, Math.round(ah * halfFrac));
        int left = Math.max(activeArrayRect.left, Math.min(activeArrayRect.right - 2 * halfW, cx - halfW));
        int top = Math.max(activeArrayRect.top, Math.min(activeArrayRect.bottom - 2 * halfH, cy - halfH));
        int w = Math.max(2, Math.min(2 * halfW, activeArrayRect.right - left));
        int h = Math.max(2, Math.min(2 * halfH, activeArrayRect.bottom - top));
        return new MeteringRectangle(left, top, w, h, MeteringRectangle.METERING_WEIGHT_MAX - 1);
    }

    public void tapToFocusAndMeter(float touchX, float touchY, float vw, float vh) {
        if (cameraHandler == null || !isStarted) return;
        cameraHandler.post(() -> {
            if (cameraDevice == null || captureSession == null || previewSurface == null) return;
            StabParams p = this.params;

            float[] norm = new float[2];
            float[] zoomedNorm = new float[2];
            mapTouchToSensorNorm(touchX, touchY, vw, vh, p, norm, zoomedNorm);
            float zoom = Math.max(1.0f, frameMeta.zoomRatio);

            if (!aeLocked) {
                lumaMeter.setMeterPoint(norm[0], norm[1]);
                if (maxAeRegions > 0) {
                    MeteringRectangle aeRect = buildMeteringRect(zoomedNorm[0], zoomedNorm[1], 0.06f / zoom);
                    tapAeRegions = aeRect != null ? new MeteringRectangle[]{aeRect} : null;
                    tapMeterActive = (tapAeRegions != null);
                } else {
                    tapAeRegions = null;
                    tapMeterActive = false;
                }
            }

            if (p.manualFocus || afLocked) {
                if (!aeLocked) {
                    updateRepeatingRequest();
                }
                return;
            }

            if (maxAfRegions > 0) {
                MeteringRectangle afRect = buildMeteringRect(zoomedNorm[0], zoomedNorm[1], 0.035f / zoom);
                tapAfRegions = afRect != null ? new MeteringRectangle[]{afRect} : null;
            } else {
                tapAfRegions = null;
            }
            tapFocusActive = true;
            manualTapAfYieldUntilMs = SystemClock.uptimeMillis() + 4000L;
            resetBirdAfAeLocked();

            try {
                updateRepeatingRequest();
                CaptureRequest.Builder trig;
                if (activeHighSpeedSession) {
                    trig = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                    trig.addTarget(previewSurface);
                    if (highSpeedRecordingActive && hsPersistentSurface != null) {
                        trig.addTarget(hsPersistentSurface);
                    }
                    applyHighSpeedSettings(trig, highSpeedRecordingActive);
                } else {
                    trig = createActiveRepeatingCompatibleBuilder(p, true);
                    applyCommonSettings(trig, false);
                }
                trig.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
                if (activeHighSpeedSession && captureSession instanceof CameraConstrainedHighSpeedCaptureSession) {
                    List<CaptureRequest> burst = ((CameraConstrainedHighSpeedCaptureSession) captureSession)
                            .createHighSpeedRequestList(trig.build());
                    captureSession.captureBurst(burst, previewCallback, cameraHandler);
                } else {
                    captureSession.capture(trig.build(), previewCallback, cameraHandler);
                }
            } catch (Exception e) {
                Log.w(TAG, "tapToFocusAndMeter failed", e);
            }
        });
    }

    public void updateBirdTrackingAf(float headNormX, float headNormY, boolean forceImmediate) {
        updateBirdTrackingAf(headNormX, headNormY, null, forceImmediate);
    }

    public void updateBirdTrackingAf(BirdTrackCore.TrackSnapshot snapshot, boolean forceImmediate) {
        if (snapshot == null || !snapshot.hasPrimary) {
            return;
        }
        updateBirdTrackingAf(snapshot.headX, snapshot.headY, snapshot, forceImmediate);
    }

    private void updateBirdTrackingAf(
            float headNormX, float headNormY, BirdTrackCore.TrackSnapshot explicitSnap, boolean forceImmediate) {
        if (cameraHandler == null || !isStarted || renderThread == null) return;
        cameraHandler.post(() -> {
            if (previewPaused || cameraDevice == null || captureSession == null || previewSurface == null) {
                return;
            }
            StabParams p = this.params;
            if (p == null || !p.birdTrackEnabled) {
                return;
            }
            long nowMs = SystemClock.uptimeMillis();
            if (!forceImmediate && nowMs < manualTapAfYieldUntilMs) {
                return;
            }
            BirdTrackCore.TrackSnapshot activeSnap = explicitSnap;
            if (!forceImmediate || activeSnap == null) {
                BirdTrackCore.TrackSnapshot proj = renderThread.getLatestProjectedBirdSnapshot();
                if (proj != null && proj.hasPrimary) {
                    activeSnap = proj;
                }
            }
            boolean fastMotion = (activeSnap != null && activeSnap.hasPrimary && activeSnap.fastMotion);
            float targetHeadX = headNormX;
            float targetHeadY = headNormY;
            float boxW = 0.12f;
            float boxH = 0.12f;
            float bodyCx = headNormX;
            float bodyCy = headNormY;
            if (activeSnap != null && activeSnap.hasPrimary) {
                float[] lead = new float[2];
                BirdTrackCore.computeLeadHeadPoint(
                        activeSnap, fastMotion ? BirdTrackCore.AF_LEAD_TIME_SEC : 0f, lead);
                targetHeadX = lead[0];
                targetHeadY = lead[1];
                boxW = Math.max(0.02f, activeSnap.right - activeSnap.left);
                boxH = Math.max(0.02f, activeSnap.bottom - activeSnap.top);
                bodyCx = 0.5f * (activeSnap.left + activeSnap.right);
                bodyCy = 0.5f * (activeSnap.top + activeSnap.bottom);
            }

            boolean canAf = !p.manualFocus && !afLocked;
            boolean dispatchAf = canAf && birdAfGate.shouldDispatchAf(
                    targetHeadX, targetHeadY, nowMs, p.birdTrackTier, forceImmediate, fastMotion);

            boolean canAe = !p.isFullManualExposure() && !aeLocked && maxAeRegions > 0;
            float aeMove = (float) Math.hypot(bodyCx - lastBirdAeX, bodyCy - lastBirdAeY);
            boolean dispatchAe = canAe && (forceImmediate || !birdAeActive
                    || ((nowMs - lastBirdAeMs) >= 240L && aeMove >= 0.045f));

            if (!dispatchAf && !dispatchAe) {
                return;
            }
            float vw = renderThread.getLatestVpW();
            float vh = renderThread.getLatestVpH();
            if (vw <= 0f || vh <= 0f) {
                return;
            }
            float zoom = Math.max(1.0f, frameMeta.zoomRatio);
            boolean needCancelTap = false;

            if (dispatchAf) {
                float hx = BirdTrackCore.clamp(targetHeadX, 0f, 1f);
                float hy = BirdTrackCore.clamp(targetHeadY, 0f, 1f);
                float[] norm = new float[2];
                float[] zoomedNorm = new float[2];
                mapTouchToSensorNorm(hx * vw, hy * vh, vw, vh, p, norm, zoomedNorm);
                if (maxAfRegions > 0) {
                    // Keep tight head-eye AF when perched; widen dynamically during takeoff/flight
                    float afHalfFrac = fastMotion
                            ? BirdTrackCore.clamp(Math.max(0.085f, Math.max(boxW, boxH) * 0.55f), 0.085f, 0.14f)
                            : 0.045f;
                    MeteringRectangle afRect = buildMeteringRect(zoomedNorm[0], zoomedNorm[1], afHalfFrac / zoom);
                    birdAfRegions = afRect != null ? new MeteringRectangle[]{afRect} : null;
                } else {
                    birdAfRegions = null;
                }
                needCancelTap = tapFocusActive;
                if (forceImmediate) {
                    manualTapAfYieldUntilMs = 0L;
                }
                tapFocusActive = false;
                tapAfRegions = null;
                birdAfActive = (birdAfRegions != null);
                birdAfGate.recordAfDispatched(hx, hy, nowMs);
            }

            if (dispatchAe) {
                float bx = BirdTrackCore.clamp(bodyCx, 0f, 1f);
                float by = BirdTrackCore.clamp(bodyCy, 0f, 1f);
                float[] aeNorm = new float[2];
                float[] aeZoomedNorm = new float[2];
                mapTouchToSensorNorm(bx * vw, by * vh, vw, vh, p, aeNorm, aeZoomedNorm);
                lumaMeter.setMeterPoint(aeNorm[0], aeNorm[1]);
                float aeHalfFrac = BirdTrackCore.clamp(Math.max(boxW, boxH) * 0.55f, 0.06f, 0.16f);
                MeteringRectangle aeRect = buildMeteringRect(aeZoomedNorm[0], aeZoomedNorm[1], aeHalfFrac / zoom);
                birdAeRegions = aeRect != null ? new MeteringRectangle[]{aeRect} : null;
                birdAeActive = (birdAeRegions != null);
                if (forceImmediate) {
                    tapMeterActive = false;
                    tapAeRegions = null;
                }
                lastBirdAeX = bx;
                lastBirdAeY = by;
                lastBirdAeMs = nowMs;
            }

            if (needCancelTap && !activeHighSpeedSession) {
                try {
                    CaptureRequest.Builder cancel = createActiveRepeatingCompatibleBuilder(p, true);
                    applyCommonSettings(cancel, false);
                    cancel.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
                    captureSession.capture(cancel.build(), previewCallback, cameraHandler);
                } catch (Exception ignored) {
                }
            }
            updateRepeatingRequest();
        });
    }

    public void clearBirdTrackingAf() {
        if (cameraHandler == null || !isStarted) return;
        cameraHandler.post(() -> {
            if (!birdAfActive && birdAfRegions == null && !birdAfGate.isActive()
                    && !birdAeActive && birdAeRegions == null) {
                return;
            }
            resetBirdAfAeLocked();
            if (!previewPaused && cameraDevice != null && captureSession != null && previewSurface != null) {
                updateRepeatingRequest();
            }
        });
    }

    private float[] snapshotBirdBurnInBox(StabParams p, int expectedPreviewRot) {
        BirdTracker bt = this.birdTracker;
        if (p == null || !p.birdTrackEnabled || !p.birdTrackBurnIn || bt == null) {
            return null;
        }
        BirdTrackCore.TrackSnapshot snap = (renderThread != null)
                ? renderThread.getLatestProjectedBirdSnapshot()
                : null;
        if (snap == null || !snap.hasPrimary) {
            snap = bt.getLatestSnapshot();
        }
        if (snap == null || !snap.hasPrimary) {
            return null;
        }
        int currPreviewRot = (renderThread != null) ? renderThread.getEffectivePreviewRot() : expectedPreviewRot;
        float[] out = new float[5];
        BirdTrackCore.mapNormalizedBoxToPhotoOrientation(
                snap.left, snap.top, snap.right, snap.bottom,
                currPreviewRot, expectedPreviewRot, out);
        out[4] = snap.score;
        return out;
    }

    public void resetAutoFocusAndMeter() {
        if (cameraHandler == null || !isStarted) return;
        cameraHandler.post(() -> {
            aeLockToken++;
            aeLocked = false;
            aeLockUsedManualEvShift = false;
            afLocked = false;
            manualTapAfYieldUntilMs = 0L;
            resetBirdAfAeLocked();
            lumaMeter.setLocked(false);
            tapFocusActive = false;
            tapAfRegions = null;
            tapMeterActive = false;
            tapAeRegions = null;
            lumaMeter.resetMeterPoint();
            notifyLockState();
            if (cameraDevice == null || captureSession == null || previewSurface == null) return;
            try {
                if (!activeHighSpeedSession) {
                    CaptureRequest.Builder cancel = createActiveRepeatingCompatibleBuilder(this.params, true);
                    applyCommonSettings(cancel, false);
                    cancel.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
                    captureSession.capture(cancel.build(), previewCallback, cameraHandler);
                }
            } catch (Exception ignored) {
            }
            updateRepeatingRequest();
        });
    }

    public void takePhoto() {
        if (cameraHandler == null || !isStarted) {
            notifyCaptureBusy(false);
            return;
        }
        cameraHandler.post(() -> {
            if (previewPaused) {
                notifyCaptureBusy(false);
                return;
            }
            StabParams p = this.params;
            if (p.captureMode != StabParams.MODE_PHOTO) {
                notifyCaptureBusy(false);
                postToast("目前為錄影模式");
                return;
            }
            if (p.photoStackMode == StabParams.STACK_RAW_SINGLE) {
                takePhotoRawPipeline(p);
                return;
            }
            if (p.isMultiFrameMode()) {
                int mfEngine = p.effectiveMultiFrameEngine();
                if (mfEngine == StabParams.MF_ENGINE_YUV || !frameMeta.rawSupported) {
                    takePhotoYuvPipeline(p);
                } else if (mfEngine == StabParams.MF_ENGINE_HYBRID) {
                    takePhotoHybridPipeline(p);
                } else {
                    takePhotoRawPipeline(p);
                }
                return;
            }
            if (cameraDevice == null || captureSession == null || jpegReader == null || previewSurface == null) {
                notifyCaptureBusy(false);
                postToast("相機尚未就緒，無法拍照");
                return;
            }
            String baseName = "PhoneBird_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
            int deviceOrientation = renderThread.getCaptureDeviceOrientation();
            notifyCaptureBusy(false);
            try {
                CaptureRequest.Builder still = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
                still.addTarget(jpegReader.getSurface());
                if (!p.isIszZoomSlot()) {
                    still.addTarget(previewSurface);
                }
                boolean expectRaw = (rawReader != null && p.photoIncludesRaw());
                if (expectRaw) {
                    still.addTarget(rawReader.getSurface());
                }
                applyCommonSettings(still, true);

                if (selectedPhotoIsMaxRes && Build.VERSION.SDK_INT >= 31) {
                    still.set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION);
                    if (p.isIszZoomSlot() && activeZoomRange != null) {
                        still.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f);
                    }
                }

                int jpegOrient = (frameMeta.sensorOrientation + deviceOrientation) % 360;
                still.set(CaptureRequest.JPEG_ORIENTATION, jpegOrient);
                still.set(CaptureRequest.JPEG_QUALITY, (byte) 97);

                long shotId = nextShotId++;
                still.setTag(shotId);

                int expectedPreviewRot = (360 - deviceOrientation) % 360;
                boolean swapAxes = (expectedPreviewRot % 180) != (renderThread.getEffectivePreviewRot() % 180);
                boolean exactMatchPreview = (expectedPreviewRot == renderThread.getEffectivePreviewRot());
                float latestWd = renderThread.getLatestWd();
                float latestHd = renderThread.getLatestHd();
                float vpW = renderThread.getLatestVpW();
                float vpH = renderThread.getLatestVpH();
                float wd = swapAxes ? latestHd : latestWd;
                float hd = swapAxes ? latestWd : latestHd;
                float vw = swapAxes ? (vpH > 0 ? vpH : 1080f) : (vpW > 0 ? vpW : 1440f);
                float vh = swapAxes ? (vpW > 0 ? vpW : 1440f) : (vpH > 0 ? vpH : 1080f);
                float captureTx = exactMatchPreview ? renderThread.getLatestTx() : 0f;
                float captureTy = exactMatchPreview ? renderThread.getLatestTy() : 0f;
                float[] birdBoxNorm = snapshotBirdBurnInBox(p, expectedPreviewRot);
                PendingShot shot = new PendingShot(
                        shotId, baseName, jpegOrient, degreesToExifOrientation(jpegOrient),
                        wd, hd, vw, vh, captureTx, captureTy, exactMatchPreview,
                        p, activeLut, expectRaw, birdBoxNorm);
                shotsById.put(shotId, shot);

                cameraHandler.postDelayed(() -> {
                    PendingShot pending = shotsById.get(shotId);
                    if (pending != null) {
                        pending.timedOut = true;
                        tryFlushShot(pending);
                        cleanupShotIfDone(pending);
                    }
                }, 2500L);

                captureSession.capture(still.build(), new CameraCaptureSession.CaptureCallback() {
                    @Override
                    public void onCaptureStarted(CameraCaptureSession session, CaptureRequest request, long timestamp, long frameNumber) {
                        Object tag = request.getTag();
                        if (tag instanceof Long) {
                            PendingShot ps = shotsById.get(tag);
                            if (ps != null) {
                                ps.sensorTimestamp = timestamp;
                                shotsByTimestamp.put(timestamp, ps);
                            }
                        }
                    }

                    @Override
                    public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {
                        Object tag = request.getTag();
                        if (tag instanceof Long) {
                            PendingShot ps = shotsById.get(tag);
                            if (ps != null) {
                                ps.result = result;
                                tryFlushShot(ps);
                                cleanupShotIfDone(ps);
                            }
                        }
                    }
                }, cameraHandler);
            } catch (Exception e) {
                Log.e(TAG, "takePhoto failed", e);
                notifyCaptureBusy(false);
                postToast("拍照失敗: " + e.getMessage());
            }
        });
    }

    private void resolveEffectiveBaseExposure(StabParams p, int[] outIso, long[] outExpNs) {
        if (!p.usesManualSensorExposure()) {
            if (aeLocked && aeLockBaseIso > 0 && aeLockBaseExpNs > 0L
                    && (aeLockUsedManualEvShift || Math.abs(p.effectiveEvBias() - aeLockBaseEv) > 0.05f)
                    && frameMeta.hasManualSensor
                    && activeIsoRange != null && activeExpRange != null) {
                StabMath.computeEvShiftedExposure(
                        aeLockBaseIso, aeLockBaseExpNs, p.effectiveEvBias() - aeLockBaseEv,
                        activeIsoRange.getLower(), activeIsoRange.getUpper(),
                        activeExpRange.getLower(), activeExpRange.getUpper(),
                        100_000_000L, outIso, outExpNs);
            } else {
                outIso[0] = frameMeta.iso > 0 ? frameMeta.iso : 400;
                outExpNs[0] = frameMeta.exposureTimeNs > 0L ? frameMeta.exposureTimeNs : 10_000_000L;
            }
            return;
        }
        int rawIso = p.isoAuto ? lumaMeter.getCurrentManualIso() : p.manualIso;
        long rawExp = p.shutterAuto ? lumaMeter.getCurrentManualExposureNs() : p.manualShutterNs;
        if (aeLocked && !p.isFullManualExposure()) {
            double shift = Math.pow(2.0, p.effectiveEvBias() - aeLockBaseEv);
            if (p.isoAuto && aeLockBaseIso > 0) {
                rawIso = (int) Math.round(aeLockBaseIso * shift);
            } else if (p.shutterAuto && aeLockBaseExpNs > 0L) {
                rawExp = Math.round(aeLockBaseExpNs * shift);
            }
        }
        if (activeIsoRange != null) {
            rawIso = Math.max(activeIsoRange.getLower(), Math.min(activeIsoRange.getUpper(), rawIso));
        }
        if (activeExpRange != null) {
            rawExp = clampLong(rawExp, activeExpRange.getLower(), activeExpRange.getUpper());
        }
        outIso[0] = rawIso;
        outExpNs[0] = rawExp;
    }

    private static final class BurstPlan {
        final int stackMode;
        final int expected;
        final long[] plannedExp;
        final int[] plannedIso;
        final float liftEv;
        final int jpegOrient;
        final int exifOrient;
        final String baseName;
        final float wd;
        final float hd;
        final float vw;
        final float vh;
        final float captureTx;
        final float captureTy;
        final boolean hasCaptureTxTy;
        final float sensorCropZoom;
        final float[] birdBoxNorm;

        BurstPlan(
                int stackMode,
                int expected,
                long[] plannedExp,
                int[] plannedIso,
                float liftEv,
                int jpegOrient,
                int exifOrient,
                String baseName,
                float wd,
                float hd,
                float vw,
                float vh,
                float captureTx,
                float captureTy,
                boolean hasCaptureTxTy,
                float sensorCropZoom,
                float[] birdBoxNorm) {
            this.stackMode = stackMode;
            this.expected = expected;
            this.plannedExp = plannedExp;
            this.plannedIso = plannedIso;
            this.liftEv = liftEv;
            this.jpegOrient = jpegOrient;
            this.exifOrient = exifOrient;
            this.baseName = baseName;
            this.wd = wd;
            this.hd = hd;
            this.vw = vw;
            this.vh = vh;
            this.captureTx = captureTx;
            this.captureTy = captureTy;
            this.hasCaptureTxTy = hasCaptureTxTy;
            this.sensorCropZoom = sensorCropZoom;
            this.birdBoxNorm = birdBoxNorm;
        }
    }

    private static final class ResolvedBurstMeta {
        final TotalCaptureResult metaResult;
        final int exifIso;
        final long exifExpNs;
        final float aperture;
        final float focalMm;

        ResolvedBurstMeta(TotalCaptureResult metaResult, int exifIso, long exifExpNs, float aperture, float focalMm) {
            this.metaResult = metaResult;
            this.exifIso = exifIso;
            this.exifExpNs = exifExpNs;
            this.aperture = aperture;
            this.focalMm = focalMm;
        }
    }

    private void clearRawZslRing() {
        while (!rawZslRing.isEmpty()) {
            RawZslFrameHolder h = rawZslRing.pollFirst();
            if (h != null && h.image != null) {
                try { h.image.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void clearYuvZslRing() {
        while (!yuvZslRing.isEmpty()) {
            YuvZslFrameHolder h = yuvZslRing.pollFirst();
            if (h != null && h.image != null) {
                try { h.image.close(); } catch (Exception ignored) {}
            }
        }
    }

    private boolean isRawZslStreamingActive(StabParams p) {
        return p != null
                && p.captureMode == StabParams.MODE_PHOTO
                && p.photoStackMode == StabParams.STACK_RAW_MFNR
                && p.effectiveMultiFrameEngine() == StabParams.MF_ENGINE_RAW
                && isZslStreamPermittedNow(p)
                && frameMeta.rawSupported
                && rawReader != null;
    }

    private boolean isYuvZslStreamingActive(StabParams p) {
        return p != null
                && p.captureMode == StabParams.MODE_PHOTO
                && p.photoStackMode == StabParams.STACK_RAW_MFNR
                && (p.effectiveMultiFrameEngine() == StabParams.MF_ENGINE_YUV || !frameMeta.rawSupported)
                && isZslStreamPermittedNow(p)
                && yuvBurstReader != null;
    }

    private boolean isAnyBurstInFlight() {
        return (activeRawBurst != null && !activeRawBurst.dispatched)
                || (activeYuvBurst != null && !activeYuvBurst.dispatched)
                || (activeHybridBurst != null && !activeHybridBurst.dispatched);
    }

    private CaptureRequest.Builder createBurstBuilderForPipeline(StabParams p) throws Exception {
        boolean useStill = (p != null && p.isIszZoomSlot());
        CaptureRequest.Builder b = cameraDevice.createCaptureRequest(
                useStill ? CameraDevice.TEMPLATE_STILL_CAPTURE : CameraDevice.TEMPLATE_PREVIEW);
        b.set(CaptureRequest.CONTROL_CAPTURE_INTENT,
                useStill ? CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE
                         : CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW);
        return b;
    }

    private void applyFastBurstIspOverrides(CaptureRequest.Builder b) {
        if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_OFF)) {
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF);
        } else if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)) {
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL);
        } else if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_FAST)) {
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST);
        }
        if (containsInt(supportedEdgeModes, CaptureRequest.EDGE_MODE_OFF)) {
            b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF);
        } else if (containsInt(supportedEdgeModes, CaptureRequest.EDGE_MODE_FAST)) {
            b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST);
        }
    }

    private void applyFastYuvBurstIspOverrides(CaptureRequest.Builder b, StabParams p) {
        boolean wantHalIszRemosaic = (p != null && p.isIszZoomSlot());
        if (wantHalIszRemosaic) {
            // Multi-frame bursts never read user NR/Edge settings.
            // Use MINIMAL/FAST NR on 50MP 1:1 ISZ bursts to avoid HAL NR_HQ pre-smear of fine foliage,
            // and keep EDGE_MODE_FAST (avoiding HIGH_QUALITY halo).
            if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)) {
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL);
            } else if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_FAST)) {
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST);
            }
            if (containsInt(supportedEdgeModes, CaptureRequest.EDGE_MODE_FAST)) {
                b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST);
            } else if (containsInt(supportedEdgeModes, CaptureRequest.EDGE_MODE_OFF)) {
                b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF);
            }
            return;
        }
        if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)) {
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL);
        } else if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_FAST)) {
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST);
        } else if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_OFF)) {
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF);
        }
        if (containsInt(supportedEdgeModes, CaptureRequest.EDGE_MODE_OFF)) {
            b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF);
        } else if (containsInt(supportedEdgeModes, CaptureRequest.EDGE_MODE_FAST)) {
            b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST);
        }
    }

    private BurstPlan prepareBurstPlan(StabParams p, float hdrUnderEv) {
        int stackMode = p.photoStackMode;
        int expected = p.effectiveStackFrames();
        int[] baseIsoArr = new int[1];
        long[] baseExpArr = new long[1];
        resolveEffectiveBaseExposure(p, baseIsoArr, baseExpArr);

        long[] plannedExp = new long[expected];
        int[] plannedIso = new int[expected];
        float liftEv = 0f;

        if (stackMode == StabParams.STACK_RAW_HDR_GCAM
                && frameMeta.hasManualSensor && activeIsoRange != null && activeExpRange != null) {
            int[] underIso = new int[1];
            long[] underExp = new long[1];
            StabMath.computeEvShiftedExposure(
                    baseIsoArr[0], baseExpArr[0], hdrUnderEv,
                    activeIsoRange.getLower(), activeIsoRange.getUpper(),
                    activeExpRange.getLower(), activeExpRange.getUpper(),
                    40_000_000L, underIso, underExp);

            int anchorCount = (!p.isFullManualExposure() && expected >= 2) ? (expected >= 6 ? 2 : 1) : 0;
            int[] anchorIso = new int[]{underIso[0]};
            long[] anchorExp = new long[]{underExp[0]};
            if (anchorCount > 0) {
                float anchorEv = (hdrUnderEv < -0.75f) ? -2.5f : -2.2f;
                StabMath.computeEvShiftedExposure(
                        baseIsoArr[0], baseExpArr[0], anchorEv,
                        activeIsoRange.getLower(), activeIsoRange.getUpper(),
                        activeExpRange.getLower(), activeExpRange.getUpper(),
                        20_000_000L, anchorIso, anchorExp);
            }

            for (int i = 0; i < expected; i++) {
                boolean isAnchor = i >= (expected - anchorCount);
                plannedIso[i] = isAnchor ? anchorIso[0] : underIso[0];
                plannedExp[i] = isAnchor ? anchorExp[0] : underExp[0];
            }
            liftEv = Math.max(0f, -hdrUnderEv);
        } else {
            for (int i = 0; i < expected; i++) {
                plannedIso[i] = baseIsoArr[0];
                plannedExp[i] = baseExpArr[0];
            }
        }

        int deviceOrientation = renderThread.getCaptureDeviceOrientation();
        int jpegOrient = (frameMeta.sensorOrientation + deviceOrientation) % 360;
        int exifOrient = degreesToExifOrientation(jpegOrient);
        String baseName = "PhoneBird_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());

        int expectedPreviewRot = (360 - deviceOrientation) % 360;
        boolean swapAxes = (expectedPreviewRot % 180) != (renderThread.getEffectivePreviewRot() % 180);
        boolean exactMatchPreview = (expectedPreviewRot == renderThread.getEffectivePreviewRot());
        float latestWd = renderThread.getLatestWd();
        float latestHd = renderThread.getLatestHd();
        float vpW = renderThread.getLatestVpW();
        float vpH = renderThread.getLatestVpH();
        float wd = swapAxes ? latestHd : latestWd;
        float hd = swapAxes ? latestWd : latestHd;
        float vw = swapAxes ? (vpH > 0 ? vpH : 1080f) : (vpW > 0 ? vpW : 1440f);
        float vh = swapAxes ? (vpW > 0 ? vpW : 1440f) : (vpH > 0 ? vpH : 1080f);
        float captureTx = exactMatchPreview ? renderThread.getLatestTx() : 0f;
        float captureTy = exactMatchPreview ? renderThread.getLatestTy() : 0f;
        float sensorCropZoom = p.currentSensorCropZoom();
        float[] birdBoxNorm = snapshotBirdBurnInBox(p, expectedPreviewRot);

        return new BurstPlan(
                stackMode, expected, plannedExp, plannedIso, liftEv,
                jpegOrient, exifOrient, baseName, wd, hd, vw, vh,
                captureTx, captureTy, exactMatchPreview, sensorCropZoom, birdBoxNorm);
    }

    private void applyBurstExposureOverride(
            CaptureRequest.Builder b,
            StabParams p,
            int expected,
            int stackMode,
            long expNsIn,
            int isoIn) {
        applyBurstExposureOverride(b, p, expected, stackMode, expNsIn, isoIn, false);
    }

    private void applyBurstExposureOverride(
            CaptureRequest.Builder b,
            StabParams p,
            int expected,
            int stackMode,
            long expNsIn,
            int isoIn,
            boolean preferAeLock) {
        if (preferAeLock) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            b.set(CaptureRequest.CONTROL_AE_LOCK, true);
            return;
        }
        boolean lockManualExp = (expected > 1 || stackMode == StabParams.STACK_RAW_HDR_GCAM)
                && frameMeta.hasManualSensor && activeExpRange != null && activeIsoRange != null;
        if (lockManualExp) {
            long expNs = clampLong(expNsIn, activeExpRange.getLower(), activeExpRange.getUpper());
            int iso = Math.max(activeIsoRange.getLower(), Math.min(activeIsoRange.getUpper(), isoIn));
            long minFd = Math.max(expNs, 16_666_667L);
            long fd = clampLong(minFd, expNs, Math.max(expNs, maxFrameDurationNs));
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs);
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, fd);
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso);
        } else if (expected > 1 && !p.usesManualSensorExposure()) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            b.set(CaptureRequest.CONTROL_AE_LOCK, true);
        }
    }

    private static TotalCaptureResult firstNonNullResult(TotalCaptureResult[] results) {
        if (results == null) return null;
        for (TotalCaptureResult r : results) {
            if (r != null) return r;
        }
        return null;
    }

    private ResolvedBurstMeta resolveBurstMeta(TotalCaptureResult[] results, int fallbackIso, long fallbackExpNs) {
        TotalCaptureResult metaResult = firstNonNullResult(results);
        int exifIso = fallbackIso;
        long exifExp = fallbackExpNs;
        float aperture = frameMeta.aperture;
        float focalMm = frameMeta.focalLengthMm;
        if (metaResult != null) {
            Integer rIso = metaResult.get(CaptureResult.SENSOR_SENSITIVITY);
            if (rIso != null && rIso > 0) exifIso = rIso;
            Long rExp = metaResult.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            if (rExp != null && rExp > 0L) exifExp = rExp;
            Float rAp = metaResult.get(CaptureResult.LENS_APERTURE);
            if (rAp != null && rAp > 0f) aperture = rAp;
            Float rFl = metaResult.get(CaptureResult.LENS_FOCAL_LENGTH);
            if (rFl != null && rFl > 0f) focalMm = rFl;
        }
        return new ResolvedBurstMeta(metaResult, exifIso, exifExp, aperture, focalMm);
    }

    private void takePhotoRawPipeline(StabParams p) {
        if (!frameMeta.rawSupported) {
            notifyCaptureBusy(false);
            postToast("此鏡頭不支援 RAW_SENSOR");
            return;
        }
        if (cameraDevice == null || captureSession == null || rawReader == null || previewSurface == null) {
            notifyCaptureBusy(false);
            postToast("RAW 串流尚未就緒");
            return;
        }
        if (isAnyBurstInFlight()) {
            notifyCaptureBusy(true);
            return;
        }
        if (photoSaver.getPendingRawJobCount() >= p.rawQueueLimit) {
            notifyCaptureBusy(false);
            return;
        }

        BurstPlan plan = prepareBurstPlan(p, -0.85f);
        int stackMode = plan.stackMode;
        int expected = plan.expected;
        long[] plannedExp = plan.plannedExp;
        int[] plannedIso = plan.plannedIso;
        float liftEv = plan.liftEv;
        int jpegOrient = plan.jpegOrient;
        int exifOrient = plan.exifOrient;
        boolean expectDng = p.photoIncludesRaw();
        String baseName = plan.baseName;
        float wd = plan.wd;
        float hd = plan.hd;
        float vw = plan.vw;
        float vh = plan.vh;
        float sensorCropZoom = plan.sensorCropZoom;

        // P0 RAW ZSL path (zero shutter lag when RAW MFNR ZSL ring holds >= 2 cached RAW frames)
        if (stackMode == StabParams.STACK_RAW_MFNR && isRawZslStreamingActive(p) && rawZslRing.size() >= 2) {
            notifyCaptureBusy(true);
            long drainStartMs = SystemClock.elapsedRealtime();
            int take = Math.min(expected, rawZslRing.size());
            List<RawZslFrameHolder> polled = new ArrayList<>(take);
            while (!rawZslRing.isEmpty() && polled.size() < take) {
                RawZslFrameHolder h = rawZslRing.pollLast(); // newest-first so index 0 matches shutter instant
                if (h != null && h.image != null) {
                    polled.add(h);
                }
            }
            if (polled.size() >= 2) {
                if (gyro != null) {
                    int steadiestIdx = 0;
                    double minShake = Double.MAX_VALUE;
                    for (int i = 0; i < polled.size(); i++) {
                        RawZslFrameHolder cand = polled.get(i);
                        long rtNs = FrameMeta.toRealtimeNs(cand.timestampNs, frameMeta.timestampSource);
                        double sp = gyro.computeWindowMeanSpeedRadPerSec(rtNs, Math.max(100_000L, cand.exposureTimeNs));
                        if (sp >= 0.0 && sp < minShake) {
                            minShake = sp;
                            steadiestIdx = i;
                        }
                    }
                    if (steadiestIdx > 0) {
                        polled.add(0, polled.remove(steadiestIdx));
                    }
                }
                List<RawProcessor.RawFrameSnapshot> zslSnaps = new ArrayList<>(polled.size());
                long[] tsArr = new long[polled.size()];
                Image dngImg = null;
                long refTsNs = polled.get(0).timestampNs > 0L ? polled.get(0).timestampNs : System.nanoTime();
                for (int i = 0; i < polled.size(); i++) {
                    RawZslFrameHolder h = polled.get(i);
                    tsArr[i] = h.timestampNs;
                    boolean keepDng = (expectDng && i == 0);
                    try {
                        zslSnaps.add(RawProcessor.RawFrameSnapshot.fromImageFast(h.image, h.exposureTimeNs, h.iso, !keepDng));
                        if (keepDng) dngImg = h.image;
                    } catch (Exception ex) {
                        try { h.image.close(); } catch (Exception ignored) {}
                    }
                }
                TotalCaptureResult metaResult = null;
                for (long tsKey : tsArr) {
                    if (tsKey > 0L && recentRawResults.containsKey(tsKey)) {
                        metaResult = recentRawResults.get(tsKey);
                        break;
                    }
                }
                if (metaResult == null && !recentRawResults.isEmpty()) {
                    for (TotalCaptureResult r : recentRawResults.values()) {
                        metaResult = r;
                    }
                }
                clearRawZslRing();
                recentRawResults.clear();

                if (!zslSnaps.isEmpty()) {
                    if (dngImg != null) {
                        if (metaResult != null) {
                            String dngStem = baseName + "_" + StabParams.buildPhotoTechSuffix(
                                    stackMode, zslSnaps.size(), true, p.superRes25Mp);
                            saveRawDngTracked(dngImg, metaResult, dngStem, exifOrient);
                        } else {
                            try { dngImg.close(); } catch (Exception ignored) {}
                        }
                    }

                    int exifIso = zslSnaps.get(0).iso;
                    long exifExp = zslSnaps.get(0).exposureTimeNs;
                    float aperture = frameMeta.aperture;
                    float focalMm = frameMeta.focalLengthMm;
                    if (metaResult != null) {
                        Integer rIso = metaResult.get(CaptureResult.SENSOR_SENSITIVITY);
                        if (rIso != null && rIso > 0) exifIso = rIso;
                        Long rExp = metaResult.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                        if (rExp != null && rExp > 0L) exifExp = rExp;
                        Float rAp = metaResult.get(CaptureResult.LENS_APERTURE);
                        if (rAp != null && rAp > 0f) aperture = rAp;
                        Float rFl = metaResult.get(CaptureResult.LENS_FOCAL_LENGTH);
                        if (rFl != null && rFl > 0f) focalMm = rFl;
                    }

                    RawProcessor.RawMetadata rawMeta = RawProcessor.RawMetadata.extract(currentChars, metaResult, 0f, exifIso);
                    long wallMs = Math.max(0L, SystemClock.elapsedRealtime() - drainStartMs);
                    RawProcessor.RawTimingStats timingStats = new RawProcessor.RawTimingStats(
                            formatCaptureCameraId(metaResult), p.currentSlotLabel(), p.photoStackShortTag(),
                            expected, zslSnaps.size(), zslSnaps.get(0).width, zslSnaps.get(0).height,
                            wallMs, tsArr, rawMeta.summaryTag());
                    timingStats.usedZsl = true;

                    ExifHelper.ShotExif exif = buildShotExif(p, exifIso, exifExp, aperture, focalMm);
                    float[] eisTxTy = new float[2];
                    boolean hasEisTxTy = resolveEisCaptureOffset(
                            p, refTsNs, exifExp, frameMeta.rollingShutterSkewNs,
                            wd, hd, vw, vh, plan.captureTx, plan.captureTy, plan.hasCaptureTxTy, eisTxTy);
                    photoSaver.saveRawPipelineStill(
                            zslSnaps, rawMeta, timingStats, stackMode, sensorCropZoom, true,
                            jpegOrient, p, activeLut, exif, null, refTsNs, exifExp,
                            frameMeta.rollingShutterSkewNs, frameMeta.timestampSource,
                            wd, hd, vw, vh, baseName,
                            eisTxTy[0], eisTxTy[1], hasEisTxTy,
                            plan.birdBoxNorm, null);
                        armSmartZslWarmWindow();
                    notifyCaptureBusy(false);
                    return;
                }
                if (dngImg != null) {
                    try { dngImg.close(); } catch (Exception ignored) {}
                }
            } else {
                for (RawZslFrameHolder h : polled) {
                    try { h.image.close(); } catch (Exception ignored) {}
                }
            }
        }
        clearRawZslRing();
        recentRawResults.clear();

        long burstId = nextBurstId++;
        long submitElapsedMs = SystemClock.elapsedRealtime();
        PendingRawBurst burst = new PendingRawBurst(
                burstId, stackMode, expected, baseName, jpegOrient, exifOrient,
                wd, hd, vw, vh, plan.captureTx, plan.captureTy, plan.hasCaptureTxTy,
                sensorCropZoom, liftEv,
                p, activeLut, expectDng, plan.birdBoxNorm, submitElapsedMs, plannedExp, plannedIso);
        activeRawBurst = burst;
        notifyCaptureBusy(true);

        try {
            List<CaptureRequest> reqs = new ArrayList<>(expected);
            for (int i = 0; i < expected; i++) {
                CaptureRequest.Builder b = createBurstBuilderForPipeline(p);
                b.addTarget(rawReader.getSurface());
                b.addTarget(previewSurface);
                applyCommonSettings(b, true);
                if (selectedRawBurstIsMaxRes && Build.VERSION.SDK_INT >= 31) {
                    b.set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION);
                    if (activeZoomRange != null) {
                        b.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f);
                    }
                }
                applyFastBurstIspOverrides(b);
                b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON);
                applyBurstExposureOverride(b, p, expected, stackMode, plannedExp[i], plannedIso[i]);
                b.setTag(new Object[]{burst, i});
                reqs.add(b.build());
            }

            cameraHandler.postDelayed(() -> {
                if (activeRawBurst == burst && !burst.dispatched) {
                    tryFlushRawBurst(burst, true);
                }
            }, 4500L);

            CameraCaptureSession.CaptureCallback cb = new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureStarted(CameraCaptureSession session, CaptureRequest request, long timestamp, long frameNumber) {
                    Object tag = request.getTag();
                    if (tag instanceof Object[]) {
                        Object[] arr = (Object[]) tag;
                        if (arr.length >= 2 && arr[0] == burst && arr[1] instanceof Integer) {
                            int slotIdx = (Integer) arr[1];
                            burst.tsToSlot.put(timestamp, slotIdx);
                            if (slotIdx >= 0 && slotIdx < burst.expectedCount) {
                                burst.sensorTimestampsNs[slotIdx] = timestamp;
                            }
                            if (slotIdx == 0 || burst.refTimestampNs <= 0L) {
                                burst.refTimestampNs = timestamp;
                            }
                        }
                    }
                }

                @Override
                public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {
                    Object tag = request.getTag();
                    if (tag instanceof Object[]) {
                        Object[] arr = (Object[]) tag;
                        if (arr.length >= 2 && arr[0] == burst && arr[1] instanceof Integer) {
                            int slotIdx = (Integer) arr[1];
                            if (slotIdx >= 0 && slotIdx < burst.expectedCount && burst.results[slotIdx] == null) {
                                burst.results[slotIdx] = result;
                                burst.receivedResultCount++;
                            }
                            dispatchRawBurstDngIfReady(burst);
                            tryFlushRawBurst(burst, false);
                        }
                    }
                }
            };

            if (expected == 1) {
                captureSession.capture(reqs.get(0), cb, cameraHandler);
            } else {
                captureSession.captureBurst(reqs, cb, cameraHandler);
            }
        } catch (Exception e) {
            Log.e(TAG, "takePhotoRawPipeline failed", e);
            if (burst.dngImage != null) {
                burst.dngImage.close();
                burst.dngImage = null;
            }
            if (activeRawBurst == burst) activeRawBurst = null;
            notifyCaptureBusy(false);
            postToast("RAW 連拍失敗: " + e.getMessage());
        }
    }

    private void dispatchRawBurstDngIfReady(PendingRawBurst burst) {
        if (burst == null || !burst.expectDng || burst.dngDispatched || burst.dngImage == null) return;
        TotalCaptureResult res = burst.results[0];
        if (res == null) {
            for (TotalCaptureResult r : burst.results) {
                if (r != null) {
                    res = r;
                    break;
                }
            }
        }
        if (res == null) return;
        burst.dngDispatched = true;
        Image rawImg = burst.dngImage;
        burst.dngImage = null;
        saveRawDngTracked(rawImg, res, burst.dngBaseName, burst.exifOrient);
    }

    private void tryFlushRawBurst(PendingRawBurst burst, boolean forceTimeout) {
        if (burst == null || burst.dispatched) return;
        boolean haveAnyResult = (burst.receivedResultCount > 0);
        if (!forceTimeout && (burst.receivedRawCount < burst.expectedCount || !haveAnyResult)) {
            return;
        }
        burst.dispatched = true;
        if (activeRawBurst == burst) {
            activeRawBurst = null;
        }

        List<RawProcessor.RawFrameSnapshot> collected = new ArrayList<>(burst.receivedRawCount);
        for (int i = 0; i < burst.expectedCount; i++) {
            if (burst.frames[i] != null) {
                collected.add(burst.frames[i]);
            }
        }
        if (collected.isEmpty()) {
            if (burst.dngImage != null) {
                burst.dngImage.close();
                burst.dngImage = null;
            }
            notifyCaptureBusy(false);
            postToast("RAW 連拍逾時未取得影格");
            return;
        }

        ResolvedBurstMeta rm = resolveBurstMeta(
                burst.results, collected.get(0).iso, collected.get(0).exposureTimeNs);

        if (burst.dngImage != null && !burst.dngDispatched) {
            if (rm.metaResult != null) {
                dispatchRawBurstDngIfReady(burst);
            } else {
                burst.dngImage.close();
                burst.dngImage = null;
            }
        }

        RawProcessor.RawMetadata rawMeta = RawProcessor.RawMetadata.extract(
                currentChars, rm.metaResult, burst.liftEv, rm.exifIso);
        long captureWallMs = (burst.lastImageArrivedElapsedMs >= burst.submitElapsedMs)
                ? (burst.lastImageArrivedElapsedMs - burst.submitElapsedMs)
                : 0L;
        RawProcessor.RawTimingStats timingStats = new RawProcessor.RawTimingStats(
                formatCaptureCameraId(rm.metaResult),
                burst.params.currentSlotLabel(),
                burst.params.photoStackShortTag(),
                burst.expectedCount,
                collected.size(),
                collected.get(0).width,
                collected.get(0).height,
                captureWallMs,
                burst.sensorTimestampsNs,
                rawMeta.summaryTag());

        long refTsNs = burst.refTimestampNs > 0L ? burst.refTimestampNs : System.nanoTime();
        ExifHelper.ShotExif exif = buildShotExif(burst.params, rm.exifIso, rm.exifExpNs, rm.aperture, rm.focalMm);
        float[] eisTxTy = new float[2];
        boolean hasEisTxTy = resolveEisCaptureOffset(
                burst.params, refTsNs, rm.exifExpNs, frameMeta.rollingShutterSkewNs,
                burst.wd, burst.hd, burst.vw, burst.vh,
                burst.captureTx, burst.captureTy, burst.hasCaptureTxTy, eisTxTy);

        photoSaver.saveRawPipelineStill(
                collected,
                rawMeta,
                timingStats,
                burst.stackMode,
                burst.sensorCropZoom,
                false,
                burst.jpegOrient,
                burst.params,
                burst.activeLut,
                exif,
                null,
                refTsNs,
                rm.exifExpNs,
                frameMeta.rollingShutterSkewNs,
                frameMeta.timestampSource,
                burst.wd,
                burst.hd,
                burst.vw,
                burst.vh,
                burst.baseName,
                eisTxTy[0],
                eisTxTy[1],
                hasEisTxTy,
                burst.birdBoxNorm,
                null);
        if (burst.stackMode == StabParams.STACK_RAW_MFNR) {
            armSmartZslWarmWindow();
        }
        notifyCaptureBusy(false);
    }

    private void takePhotoYuvPipeline(StabParams p) {
        if (cameraDevice == null || captureSession == null || yuvBurstReader == null || previewSurface == null) {
            notifyCaptureBusy(false);
            postToast("YUV 串流尚未就緒");
            return;
        }
        if (isAnyBurstInFlight()) {
            notifyCaptureBusy(true);
            return;
        }
        if (photoSaver.getPendingRawJobCount() >= p.rawQueueLimit) {
            notifyCaptureBusy(false);
            return;
        }

        boolean isIsz = p.isIszZoomSlot();
        boolean maxResYuvCrop = selectedYuvBurstIsMaxRes && isIsz;
        BurstPlan plan = prepareBurstPlan(p, -0.67f);
        boolean preferAeLock = StabMath.shouldUseAeLockForYuvBurst(
                plan.stackMode, p.usesManualSensorExposure(), aeLocked && aeLockUsedManualEvShift);
        float yuvLiftEv = (plan.liftEv > 0.01f) ? (plan.liftEv * 0.85f) : 0f;
        YuvProcessor.PreviewColorRef previewColorRef =
                (renderThread != null) ? renderThread.capturePreviewColorRef(45) : null;

        // Zero-shutter-lag ring drain when YUV MFNR ZSL ring holds >= 2 cached frames
        if (plan.stackMode == StabParams.STACK_RAW_MFNR && isYuvZslStreamingActive(p) && yuvZslRing.size() >= 2) {
            notifyCaptureBusy(true);
            long drainStartMs = SystemClock.elapsedRealtime();
            int take = Math.min(plan.expected, yuvZslRing.size());
            List<YuvZslFrameHolder> polled = new ArrayList<>(take);
            while (!yuvZslRing.isEmpty() && polled.size() < take) {
                YuvZslFrameHolder h = yuvZslRing.pollLast();
                if (h != null && h.image != null) {
                    polled.add(h);
                }
            }
            if (polled.size() >= 2) {
                if (gyro != null) {
                    int steadiestIdx = 0;
                    double minShake = Double.MAX_VALUE;
                    for (int i = 0; i < polled.size(); i++) {
                        YuvZslFrameHolder cand = polled.get(i);
                        long rtNs = FrameMeta.toRealtimeNs(cand.timestampNs, frameMeta.timestampSource);
                        double sp = gyro.computeWindowMeanSpeedRadPerSec(rtNs, Math.max(100_000L, cand.exposureTimeNs));
                        if (sp >= 0.0 && sp < minShake) {
                            minShake = sp;
                            steadiestIdx = i;
                        }
                    }
                    if (steadiestIdx > 0) {
                        polled.add(0, polled.remove(steadiestIdx));
                    }
                }
                List<YuvProcessor.YuvFrameSnapshot> zslSnaps = new ArrayList<>(polled.size());
                long[] tsArr = new long[polled.size()];
                long refTsNs = polled.get(0).timestampNs > 0L ? polled.get(0).timestampNs : System.nanoTime();
                for (int i = 0; i < polled.size(); i++) {
                    YuvZslFrameHolder h = polled.get(i);
                    tsArr[i] = h.timestampNs;
                    try {
                        zslSnaps.add(YuvProcessor.YuvFrameSnapshot.fromImageFast(h.image, h.exposureTimeNs, h.iso, true));
                    } catch (Exception ex) {
                        try { h.image.close(); } catch (Exception ignored) {}
                    }
                }
                TotalCaptureResult metaResult = null;
                for (long tsKey : tsArr) {
                    if (tsKey > 0L && recentRawResults.containsKey(tsKey)) {
                        metaResult = recentRawResults.get(tsKey);
                        break;
                    }
                }
                if (metaResult == null && !recentRawResults.isEmpty()) {
                    for (TotalCaptureResult r : recentRawResults.values()) {
                        metaResult = r;
                    }
                }
                clearYuvZslRing();
                recentRawResults.clear();

                if (!zslSnaps.isEmpty()) {
                    YuvProcessor.UvSwapFixResult uvFix = YuvProcessor.fixUvSwapAgainstPreview(zslSnaps, previewColorRef);
                    ResolvedBurstMeta rm = resolveBurstMeta(
                            new TotalCaptureResult[]{metaResult},
                            zslSnaps.get(0).iso,
                            zslSnaps.get(0).exposureTimeNs);
                    long wallMs = Math.max(0L, SystemClock.elapsedRealtime() - drainStartMs);
                    String metaSummary = isIsz ? "YUV_420_888 (ISZ 12MP)" : "YUV_420_888";
                    if (isIsz || uvFix.swappedFrames > 0) {
                        metaSummary = metaSummary + " [" + uvFix.toDiagToken() + "]";
                    }
                    RawProcessor.RawTimingStats timingStats = new RawProcessor.RawTimingStats(
                            formatCaptureCameraId(metaResult), p.currentSlotLabel(), p.photoStackShortTag(),
                            plan.expected, zslSnaps.size(), zslSnaps.get(0).width, zslSnaps.get(0).height,
                            wallMs, tsArr, metaSummary);
                    timingStats.usedZsl = true;

                    ExifHelper.ShotExif exif = buildShotExif(p, rm.exifIso, rm.exifExpNs, rm.aperture, rm.focalMm);
                    float[] eisTxTy = new float[2];
                    boolean hasEisTxTy = resolveEisCaptureOffset(
                            p, refTsNs, rm.exifExpNs, frameMeta.rollingShutterSkewNs,
                            plan.wd, plan.hd, plan.vw, plan.vh,
                            plan.captureTx, plan.captureTy, plan.hasCaptureTxTy, eisTxTy);
                    photoSaver.saveYuvPipelineStill(
                            zslSnaps, timingStats, plan.stackMode, isIsz, 0f, rm.exifIso, true,
                            plan.jpegOrient, p, activeLut, exif, null, refTsNs, rm.exifExpNs,
                            frameMeta.rollingShutterSkewNs, frameMeta.timestampSource,
                            plan.wd, plan.hd, plan.vw, plan.vh, plan.baseName,
                            eisTxTy[0], eisTxTy[1], hasEisTxTy,
                            plan.birdBoxNorm, null);
                        armSmartZslWarmWindow();
                    notifyCaptureBusy(false);
                    return;
                }
            } else {
                for (YuvZslFrameHolder h : polled) {
                    try { h.image.close(); } catch (Exception ignored) {}
                }
            }
        }
        clearYuvZslRing();
        recentRawResults.clear();

        long burstId = nextBurstId++;
        long submitElapsedMs = SystemClock.elapsedRealtime();
        PendingYuvBurst burst = new PendingYuvBurst(
                burstId, plan.stackMode, isIsz, maxResYuvCrop, plan.expected, plan.baseName, plan.jpegOrient,
                plan.wd, plan.hd, plan.vw, plan.vh,
                plan.captureTx, plan.captureTy, plan.hasCaptureTxTy,
                plan.sensorCropZoom, yuvLiftEv,
                p, activeLut, previewColorRef, plan.birdBoxNorm, submitElapsedMs, plan.plannedExp, plan.plannedIso);
        activeYuvBurst = burst;
        notifyCaptureBusy(true);

        try {
            List<CaptureRequest> reqs = new ArrayList<>(plan.expected);
            for (int i = 0; i < plan.expected; i++) {
                CaptureRequest.Builder b = createBurstBuilderForPipeline(p);
                b.addTarget(yuvBurstReader.getSurface());
                if (!isIsz) {
                    b.addTarget(previewSurface);
                }
                applyCommonSettings(b, true);
                if (selectedYuvBurstIsMaxRes && Build.VERSION.SDK_INT >= 31) {
                    b.set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION);
                    if (activeZoomRange != null) {
                        b.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f);
                    }
                }
                applyFastYuvBurstIspOverrides(b, p);
                applyBurstExposureOverride(b, p, plan.expected, plan.stackMode, plan.plannedExp[i], plan.plannedIso[i], preferAeLock);
                b.setTag(new Object[]{burst, i});
                reqs.add(b.build());
            }

            cameraHandler.postDelayed(() -> {
                if (activeYuvBurst == burst && !burst.dispatched) {
                    tryFlushYuvBurst(burst, true);
                }
            }, 4500L);

            CameraCaptureSession.CaptureCallback cb = new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureStarted(CameraCaptureSession session, CaptureRequest request, long timestamp, long frameNumber) {
                    Object tag = request.getTag();
                    if (tag instanceof Object[]) {
                        Object[] arr = (Object[]) tag;
                        if (arr.length >= 2 && arr[0] == burst && arr[1] instanceof Integer) {
                            int slotIdx = (Integer) arr[1];
                            burst.tsToSlot.put(timestamp, slotIdx);
                            if (slotIdx >= 0 && slotIdx < burst.expectedCount) {
                                burst.sensorTimestampsNs[slotIdx] = timestamp;
                            }
                            if (slotIdx == 0 || burst.refTimestampNs <= 0L) {
                                burst.refTimestampNs = timestamp;
                            }
                        }
                    }
                }

                @Override
                public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {
                    Object tag = request.getTag();
                    if (tag instanceof Object[]) {
                        Object[] arr = (Object[]) tag;
                        if (arr.length >= 2 && arr[0] == burst && arr[1] instanceof Integer) {
                            int slotIdx = (Integer) arr[1];
                            if (slotIdx >= 0 && slotIdx < burst.expectedCount && burst.results[slotIdx] == null) {
                                burst.results[slotIdx] = result;
                                burst.receivedResultCount++;
                            }
                            tryFlushYuvBurst(burst, false);
                        }
                    }
                }
            };

            if (plan.expected == 1) {
                captureSession.capture(reqs.get(0), cb, cameraHandler);
            } else {
                captureSession.captureBurst(reqs, cb, cameraHandler);
            }
        } catch (Exception e) {
            Log.e(TAG, "takePhotoYuvPipeline failed", e);
            if (activeYuvBurst == burst) activeYuvBurst = null;
            notifyCaptureBusy(false);
            postToast("YUV 連拍失敗: " + e.getMessage());
        }
    }

    private void tryFlushYuvBurst(PendingYuvBurst burst, boolean forceTimeout) {
        if (burst == null || burst.dispatched) return;
        boolean haveAnyResult = (burst.receivedResultCount > 0);
        if (!forceTimeout && (burst.receivedYuvCount < burst.expectedCount || !haveAnyResult)) {
            return;
        }
        burst.dispatched = true;
        if (activeYuvBurst == burst) {
            activeYuvBurst = null;
        }

        List<YuvProcessor.YuvFrameSnapshot> collected = new ArrayList<>(burst.receivedYuvCount);
        for (int i = 0; i < burst.expectedCount; i++) {
            if (burst.frames[i] != null) {
                collected.add(burst.frames[i]);
            }
        }
        if (collected.isEmpty()) {
            notifyCaptureBusy(false);
            postToast("YUV 連拍逾時未取得影格");
            return;
        }

        YuvProcessor.UvSwapFixResult uvFix = YuvProcessor.fixUvSwapAgainstPreview(collected, burst.previewColorRef);
        ResolvedBurstMeta rm = resolveBurstMeta(
                burst.results, collected.get(0).iso, collected.get(0).exposureTimeNs);
        long captureWallMs = (burst.lastImageArrivedElapsedMs >= burst.submitElapsedMs)
                ? (burst.lastImageArrivedElapsedMs - burst.submitElapsedMs)
                : 0L;
        String metaSummary;
        if (burst.isIsz) {
            Float rZoom = (rm.metaResult != null && Build.VERSION.SDK_INT >= 30)
                    ? rm.metaResult.get(CaptureResult.CONTROL_ZOOM_RATIO) : null;
            Integer rNr = (rm.metaResult != null) ? rm.metaResult.get(CaptureResult.NOISE_REDUCTION_MODE) : null;
            Integer rEdge = (rm.metaResult != null) ? rm.metaResult.get(CaptureResult.EDGE_MODE) : null;
            YuvProcessor.YuvFrameSnapshot f0 = collected.get(0);
            metaSummary = String.format(Locale.US, "YUV_420_888 (ISZ Z=%s NR=%s EDGE=%s PS=%d/%d %s)",
                    rZoom != null ? String.format(Locale.US, "%.2f", rZoom) : "?",
                    rNr != null ? String.valueOf(rNr) : "?",
                    rEdge != null ? String.valueOf(rEdge) : "?",
                    f0.uPixelStride, f0.vPixelStride, uvFix.toDiagToken());
        } else if (uvFix.swappedFrames > 0) {
            metaSummary = "YUV_420_888 (" + uvFix.toDiagToken() + ")";
        } else {
            metaSummary = "YUV_420_888";
        }
        RawProcessor.RawTimingStats timingStats = new RawProcessor.RawTimingStats(
                formatCaptureCameraId(rm.metaResult),
                burst.params.currentSlotLabel(),
                burst.params.photoStackShortTag(),
                burst.expectedCount,
                collected.size(),
                collected.get(0).width,
                collected.get(0).height,
                captureWallMs,
                burst.sensorTimestampsNs,
                metaSummary);

        long refTsNs = burst.refTimestampNs > 0L ? burst.refTimestampNs : System.nanoTime();
        ExifHelper.ShotExif exif = buildShotExif(burst.params, rm.exifIso, rm.exifExpNs, rm.aperture, rm.focalMm);
        float[] eisTxTy = new float[2];
        boolean hasEisTxTy = resolveEisCaptureOffset(
                burst.params, refTsNs, rm.exifExpNs, frameMeta.rollingShutterSkewNs,
                burst.wd, burst.hd, burst.vw, burst.vh,
                burst.captureTx, burst.captureTy, burst.hasCaptureTxTy, eisTxTy);

        photoSaver.saveYuvPipelineStill(
                collected,
                timingStats,
                burst.stackMode,
                burst.isIsz,
                burst.liftEv,
                rm.exifIso,
                false,
                burst.jpegOrient,
                burst.params,
                burst.activeLut,
                exif,
                null,
                refTsNs,
                rm.exifExpNs,
                frameMeta.rollingShutterSkewNs,
                frameMeta.timestampSource,
                burst.wd,
                burst.hd,
                burst.vw,
                burst.vh,
                burst.baseName,
                eisTxTy[0],
                eisTxTy[1],
                hasEisTxTy,
                burst.birdBoxNorm,
                null);
        if (burst.stackMode == StabParams.STACK_RAW_MFNR && !burst.isIsz) {
            armSmartZslWarmWindow();
        }
        notifyCaptureBusy(false);
    }

    private void takePhotoHybridPipeline(StabParams p) {
        if (!frameMeta.rawSupported || p.isIszZoomSlot()) {
            takePhotoYuvPipeline(p);
            return;
        }
        if (cameraDevice == null || captureSession == null || rawReader == null
                || yuvBurstReader == null || previewSurface == null) {
            notifyCaptureBusy(false);
            postToast("RAW+YUV 串流尚未就緒");
            return;
        }
        if (isAnyBurstInFlight()) {
            notifyCaptureBusy(true);
            return;
        }
        if (photoSaver.getPendingRawJobCount() >= p.rawQueueLimit) {
            notifyCaptureBusy(false);
            return;
        }

        BurstPlan plan = prepareBurstPlan(p, -0.85f);
        boolean preferAeLock = StabMath.shouldUseAeLockForYuvBurst(
                plan.stackMode, p.usesManualSensorExposure(), aeLocked && aeLockUsedManualEvShift);
        float yuvLiftEv = preferAeLock ? 0f : (plan.liftEv * 0.85f);
        boolean expectDng = p.photoIncludesRaw();
        clearRawZslRing();
        clearYuvZslRing();
        recentRawResults.clear();

        YuvProcessor.PreviewColorRef previewColorRef =
                (renderThread != null) ? renderThread.capturePreviewColorRef(45) : null;

        long burstId = nextBurstId++;
        long submitElapsedMs = SystemClock.elapsedRealtime();
        PendingHybridBurst burst = new PendingHybridBurst(
                burstId, plan.stackMode, plan.expected, plan.baseName, plan.jpegOrient, plan.exifOrient,
                plan.wd, plan.hd, plan.vw, plan.vh,
                plan.captureTx, plan.captureTy, plan.hasCaptureTxTy,
                plan.liftEv, yuvLiftEv,
                p, activeLut, previewColorRef, expectDng, plan.birdBoxNorm, submitElapsedMs, plan.plannedExp, plan.plannedIso);
        activeHybridBurst = burst;
        notifyCaptureBusy(true);

        try {
            List<CaptureRequest> reqs = new ArrayList<>(plan.expected);
            for (int i = 0; i < plan.expected; i++) {
                CaptureRequest.Builder b = createBurstBuilderForPipeline(p);
                b.addTarget(rawReader.getSurface());
                b.addTarget(yuvBurstReader.getSurface());
                b.addTarget(previewSurface);
                applyCommonSettings(b, true);
                applyFastYuvBurstIspOverrides(b, p);
                b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON);
                applyBurstExposureOverride(b, p, plan.expected, plan.stackMode, plan.plannedExp[i], plan.plannedIso[i], preferAeLock);
                b.setTag(new Object[]{burst, i});
                reqs.add(b.build());
            }

            cameraHandler.postDelayed(() -> {
                if (activeHybridBurst == burst && !burst.dispatched) {
                    tryFlushHybridBurst(burst, true);
                }
            }, 4500L);

            CameraCaptureSession.CaptureCallback cb = new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureStarted(CameraCaptureSession session, CaptureRequest request, long timestamp, long frameNumber) {
                    Object tag = request.getTag();
                    if (tag instanceof Object[]) {
                        Object[] arr = (Object[]) tag;
                        if (arr.length >= 2 && arr[0] == burst && arr[1] instanceof Integer) {
                            int slotIdx = (Integer) arr[1];
                            burst.tsToSlot.put(timestamp, slotIdx);
                            if (slotIdx >= 0 && slotIdx < burst.expectedCount) {
                                burst.sensorTimestampsNs[slotIdx] = timestamp;
                            }
                            if (slotIdx == 0 || burst.refTimestampNs <= 0L) {
                                burst.refTimestampNs = timestamp;
                            }
                        }
                    }
                }

                @Override
                public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {
                    Object tag = request.getTag();
                    if (tag instanceof Object[]) {
                        Object[] arr = (Object[]) tag;
                        if (arr.length >= 2 && arr[0] == burst && arr[1] instanceof Integer) {
                            int slotIdx = (Integer) arr[1];
                            if (slotIdx >= 0 && slotIdx < burst.expectedCount && burst.results[slotIdx] == null) {
                                burst.results[slotIdx] = result;
                                burst.receivedResultCount++;
                            }
                            dispatchHybridBurstDngIfReady(burst);
                            tryFlushHybridBurst(burst, false);
                        }
                    }
                }
            };

            if (plan.expected == 1) {
                captureSession.capture(reqs.get(0), cb, cameraHandler);
            } else {
                captureSession.captureBurst(reqs, cb, cameraHandler);
            }
        } catch (Exception e) {
            Log.e(TAG, "takePhotoHybridPipeline failed", e);
            if (burst.dngImage != null) {
                burst.dngImage.close();
                burst.dngImage = null;
            }
            if (activeHybridBurst == burst) activeHybridBurst = null;
            notifyCaptureBusy(false);
            postToast("RAW+YUV 連拍失敗: " + e.getMessage());
        }
    }

    private void dispatchHybridBurstDngIfReady(PendingHybridBurst burst) {
        if (burst == null || !burst.expectDng || burst.dngDispatched || burst.dngImage == null) return;
        TotalCaptureResult res = firstNonNullResult(burst.results);
        if (res == null) return;
        burst.dngDispatched = true;
        Image rawImg = burst.dngImage;
        burst.dngImage = null;
        saveRawDngTracked(rawImg, res, burst.dngBaseName, burst.exifOrient);
    }

    private void tryFlushHybridBurst(PendingHybridBurst burst, boolean forceTimeout) {
        if (burst == null || burst.dispatched) return;
        boolean haveAnyResult = (burst.receivedResultCount > 0);
        if (!forceTimeout && (burst.receivedRawCount < burst.expectedCount
                || burst.receivedYuvCount < burst.expectedCount
                || !haveAnyResult)) {
            return;
        }
        burst.dispatched = true;
        if (activeHybridBurst == burst) {
            activeHybridBurst = null;
        }

        List<RawProcessor.RawFrameSnapshot> collectedRaw = new ArrayList<>(burst.receivedRawCount);
        List<YuvProcessor.YuvFrameSnapshot> collectedYuv = new ArrayList<>(burst.receivedYuvCount);
        for (int i = 0; i < burst.expectedCount; i++) {
            if (burst.rawFrames[i] != null) collectedRaw.add(burst.rawFrames[i]);
            if (burst.yuvFrames[i] != null) collectedYuv.add(burst.yuvFrames[i]);
        }

        if (collectedRaw.isEmpty() && collectedYuv.isEmpty()) {
            if (burst.dngImage != null) {
                burst.dngImage.close();
                burst.dngImage = null;
            }
            notifyCaptureBusy(false);
            postToast("RAW+YUV 連拍逾時未取得影格");
            return;
        }

        if (collectedRaw.isEmpty()) {
            if (burst.dngImage != null) {
                burst.dngImage.close();
                burst.dngImage = null;
            }
            YuvProcessor.UvSwapFixResult uvFix = YuvProcessor.fixUvSwapAgainstPreview(collectedYuv, burst.previewColorRef);
            ResolvedBurstMeta rm = resolveBurstMeta(
                    burst.results, collectedYuv.get(0).iso, collectedYuv.get(0).exposureTimeNs);
            long captureWallMs = (burst.lastImageArrivedElapsedMs >= burst.submitElapsedMs)
                    ? (burst.lastImageArrivedElapsedMs - burst.submitElapsedMs)
                    : 0L;
            String fbSummary = uvFix.swappedFrames > 0
                    ? ("YUV_420_888 (HybridFallback " + uvFix.toDiagToken() + ")")
                    : "YUV_420_888 (HybridFallback)";
            RawProcessor.RawTimingStats timingStats = new RawProcessor.RawTimingStats(
                    formatCaptureCameraId(rm.metaResult), burst.params.currentSlotLabel(), burst.params.photoStackShortTag(),
                    burst.expectedCount, collectedYuv.size(),
                    collectedYuv.get(0).width, collectedYuv.get(0).height,
                    captureWallMs, burst.sensorTimestampsNs, fbSummary);
            long refTsNs = burst.refTimestampNs > 0L ? burst.refTimestampNs : System.nanoTime();
            ExifHelper.ShotExif exif = buildShotExif(burst.params, rm.exifIso, rm.exifExpNs, rm.aperture, rm.focalMm);
            float[] eisTxTy = new float[2];
            boolean hasEisTxTy = resolveEisCaptureOffset(
                    burst.params, refTsNs, rm.exifExpNs, frameMeta.rollingShutterSkewNs,
                    burst.wd, burst.hd, burst.vw, burst.vh,
                    burst.captureTx, burst.captureTy, burst.hasCaptureTxTy, eisTxTy);
            photoSaver.saveYuvPipelineStill(
                    collectedYuv, timingStats, burst.stackMode, false, burst.yuvLiftEv, rm.exifIso, false,
                    burst.jpegOrient, burst.params, burst.activeLut, exif, null, refTsNs, rm.exifExpNs,
                    frameMeta.rollingShutterSkewNs, frameMeta.timestampSource,
                    burst.wd, burst.hd, burst.vw, burst.vh, burst.baseName,
                    eisTxTy[0], eisTxTy[1], hasEisTxTy,
                    burst.birdBoxNorm, null);
            notifyCaptureBusy(false);
            return;
        }

        ResolvedBurstMeta rm = resolveBurstMeta(
                burst.results, collectedRaw.get(0).iso, collectedRaw.get(0).exposureTimeNs);
        if (burst.dngImage != null && !burst.dngDispatched) {
            if (rm.metaResult != null) {
                dispatchHybridBurstDngIfReady(burst);
            } else {
                burst.dngImage.close();
                burst.dngImage = null;
            }
        }

        RawProcessor.RawMetadata rawMeta = RawProcessor.RawMetadata.extract(
                currentChars, rm.metaResult, burst.liftEv, rm.exifIso);
        long captureWallMs = (burst.lastImageArrivedElapsedMs >= burst.submitElapsedMs)
                ? (burst.lastImageArrivedElapsedMs - burst.submitElapsedMs)
                : 0L;
        long refTsNs = burst.refTimestampNs > 0L ? burst.refTimestampNs : System.nanoTime();
        ExifHelper.ShotExif exif = buildShotExif(burst.params, rm.exifIso, rm.exifExpNs, rm.aperture, rm.focalMm);

        if (collectedYuv.isEmpty()) {
            RawProcessor.RawTimingStats timingStats = new RawProcessor.RawTimingStats(
                    formatCaptureCameraId(rm.metaResult), burst.params.currentSlotLabel(), burst.params.photoStackShortTag(),
                    burst.expectedCount, collectedRaw.size(),
                    collectedRaw.get(0).width, collectedRaw.get(0).height,
                    captureWallMs, burst.sensorTimestampsNs, rawMeta.summaryTag() + " (NoYuvFallback)");
            float[] eisTxTy = new float[2];
            boolean hasEisTxTy = resolveEisCaptureOffset(
                    burst.params, refTsNs, rm.exifExpNs, frameMeta.rollingShutterSkewNs,
                    burst.wd, burst.hd, burst.vw, burst.vh,
                    burst.captureTx, burst.captureTy, burst.hasCaptureTxTy, eisTxTy);
            photoSaver.saveRawPipelineStill(
                    collectedRaw, rawMeta, timingStats, burst.stackMode, 1.0f, false,
                    burst.jpegOrient, burst.params, burst.activeLut, exif, null, refTsNs, rm.exifExpNs,
                    frameMeta.rollingShutterSkewNs, frameMeta.timestampSource,
                    burst.wd, burst.hd, burst.vw, burst.vh, burst.baseName,
                    eisTxTy[0], eisTxTy[1], hasEisTxTy,
                    burst.birdBoxNorm, null);
            notifyCaptureBusy(false);
            return;
        }

        YuvProcessor.UvSwapFixResult uvFix = YuvProcessor.fixUvSwapAgainstPreview(collectedYuv, burst.previewColorRef);
        String hybridSummary = rawMeta.summaryTag() + "+YUV"
                + (uvFix.swappedFrames > 0 ? (" [" + uvFix.toDiagToken() + "]") : "");
        RawProcessor.RawTimingStats timingStats = new RawProcessor.RawTimingStats(
                formatCaptureCameraId(rm.metaResult),
                burst.params.currentSlotLabel(),
                burst.params.photoStackShortTag(),
                burst.expectedCount,
                Math.min(collectedRaw.size(), collectedYuv.size()),
                collectedRaw.get(0).width,
                collectedRaw.get(0).height,
                captureWallMs,
                burst.sensorTimestampsNs,
                hybridSummary);

        float[] eisTxTy = new float[2];
        boolean hasEisTxTy = resolveEisCaptureOffset(
                burst.params, refTsNs, rm.exifExpNs, frameMeta.rollingShutterSkewNs,
                burst.wd, burst.hd, burst.vw, burst.vh,
                burst.captureTx, burst.captureTy, burst.hasCaptureTxTy, eisTxTy);
        photoSaver.saveHybridPipelineStill(
                collectedRaw,
                collectedYuv,
                rawMeta,
                timingStats,
                burst.stackMode,
                burst.yuvLiftEv,
                rm.exifIso,
                burst.jpegOrient,
                burst.params,
                burst.activeLut,
                exif,
                null,
                refTsNs,
                rm.exifExpNs,
                frameMeta.rollingShutterSkewNs,
                frameMeta.timestampSource,
                burst.wd,
                burst.hd,
                burst.vw,
                burst.vh,
                burst.baseName,
                eisTxTy[0],
                eisTxTy[1],
                hasEisTxTy,
                burst.birdBoxNorm,
                null);
        notifyCaptureBusy(false);
    }

    private ExifHelper.ShotExif buildShotExif(StabParams p, int iso, long expNs, float aperture, float focalMm) {
        float effZ = p.effectiveCropZ();
        float equiv35 = p.currentEquivFocalMm() * p.tcFactor;
        String eisLabel = p.effectiveEisMode() == StabParams.EIS_OFF ? "OFF"
                : (p.effectiveEisMode() == StabParams.EIS_LOCKED ? "LOCKED" : "STANDARD");
        return new ExifHelper.ShotExif(
                iso, expNs, aperture, focalMm, equiv35,
                openCameraId, p.currentSlotLabel(), p.tcFactor, effZ,
                eisLabel, p.colorProfileLabel(), System.currentTimeMillis());
    }

    private void tryFlushShot(PendingShot shot) {
        if (shot == null) return;
        if (!shot.jpegDispatched && shot.jpegBytes != null && (shot.result != null || shot.timedOut)) {
            shot.jpegDispatched = true;
            long expNs = frameMeta.exposureTimeNs;
            long skewNs = frameMeta.rollingShutterSkewNs;
            int iso = frameMeta.iso;
            float aperture = frameMeta.aperture;
            float focalMm = frameMeta.focalLengthMm;
            if (shot.result != null) {
                Long exp = shot.result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                if (exp != null && exp > 0) expNs = exp;
                Long skew = shot.result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW);
                if (skew != null && skew >= 0) skewNs = skew;
                Integer resIso = shot.result.get(CaptureResult.SENSOR_SENSITIVITY);
                if (resIso != null && resIso > 0) iso = resIso;
                Float resAp = shot.result.get(CaptureResult.LENS_APERTURE);
                if (resAp != null && resAp > 0f) aperture = resAp;
                Float resFl = shot.result.get(CaptureResult.LENS_FOCAL_LENGTH);
                if (resFl != null && resFl > 0f) focalMm = resFl;
            }
            StabParams p = shot.params;
            ExifHelper.ShotExif exif = buildShotExif(p, iso, expNs, aperture, focalMm);

            long ts = shot.sensorTimestamp > 0 ? shot.sensorTimestamp : System.nanoTime();
            float postCropZoom = (selectedPhotoIsMaxRes && p.isIszZoomSlot()) ? p.currentSensorCropZoom() : 1.0f;
            float[] eisTxTy = new float[2];
            boolean hasEisTxTy = resolveEisCaptureOffset(
                    p, ts, expNs, skewNs,
                    shot.wd, shot.hd, shot.vw, shot.vh,
                    shot.captureTx, shot.captureTy, shot.hasCaptureTxTy, eisTxTy);
            photoSaver.saveStill(
                    shot.jpegBytes,
                    ts,
                    expNs,
                    skewNs,
                    frameMeta.timestampSource,
                    p,
                    shot.activeLut,
                    null,
                    shot.wd,
                    shot.hd,
                    shot.vw,
                    shot.vh,
                    exif,
                    shot.baseName,
                    shot.jpegOrient,
                    postCropZoom,
                    eisTxTy[0],
                    eisTxTy[1],
                    hasEisTxTy,
                    shot.birdBoxNorm,
                    null);
            shot.jpegBytes = null;
        }

        if (!shot.rawDispatched && shot.rawImage != null && shot.result != null) {
            shot.rawDispatched = true;
            Image rawImg = shot.rawImage;
            shot.rawImage = null;
            saveRawDngTracked(rawImg, shot.result, shot.baseName + "_SINGLE", shot.exifOrient);
        }
    }

    private void cleanupShotIfDone(PendingShot shot) {
        if (shot == null) return;
        boolean rawDone = !shot.expectRaw || shot.rawDispatched || shot.timedOut;
        if (shot.jpegDispatched && rawDone) {
            if (shot.rawImage != null) {
                shot.rawImage.close();
                shot.rawImage = null;
            }
            shotsById.remove(shot.shotId);
            if (shot.sensorTimestamp > 0) {
                shotsByTimestamp.remove(shot.sensorTimestamp);
            }
            if (shotsById.isEmpty()) {
                notifyCaptureBusy(false);
            }
        }
    }

    private void saveRawDngTracked(
            Image rawImage,
            TotalCaptureResult result,
            String baseName,
            int orientDeg) {
        photoSaver.saveRawDng(rawImage, result, currentChars, baseName, orientDeg,
                (ok, msg, media) -> {
                    if (callback != null) callback.onPhotoSaved(ok, msg, media);
                });
    }

    private static boolean isHighSpeedVideo(StabParams p) {
        return p != null && p.captureMode == StabParams.MODE_VIDEO && p.videoFps >= 120;
    }

    private CaptureRequest.Builder createActiveRepeatingCompatibleBuilder(StabParams p, boolean unused) throws Exception {
        boolean isVideo = (p.captureMode == StabParams.MODE_VIDEO);
        int template = isVideo ? CameraDevice.TEMPLATE_RECORD : CameraDevice.TEMPLATE_PREVIEW;
        CaptureRequest.Builder b = cameraDevice.createCaptureRequest(template);
        b.addTarget(previewSurface);
        return b;
    }

    private String resolveDesiredCameraId(StabParams p) {
        if (p != null && p.currentAccessMode() == StabParams.ACCESS_PHYSICAL_ID) {
            String physId = p.currentPhysicalId();
            if (!physId.isEmpty() && !failedPhysicalCameraIds.contains(physId)) {
                fallbackLogicalForActiveSlot = false;
                return physId;
            }
            fallbackLogicalForActiveSlot = true;
            return findBestLogicalBackCameraId();
        }
        fallbackLogicalForActiveSlot = false;
        return findBestLogicalBackCameraId();
    }

    private String findBestLogicalBackCameraId() {
        try {
            String[] ids = cameraManager.getCameraIdList();
            String bestId = "";
            boolean bestIsLogical = false;
            float bestMaxZoom = -1f;
            for (String id : ids) {
                CameraCharacteristics c = cameraManager.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraCharacteristics.LENS_FACING_BACK) continue;

                boolean isLogical = false;
                int[] caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
                if (caps != null) {
                    for (int cap : caps) {
                        if (cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) {
                            isLogical = true;
                            break;
                        }
                    }
                }
                float maxZoom = 1.0f;
                if (Build.VERSION.SDK_INT >= 30) {
                    Range<Float> zr = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                    if (zr != null) maxZoom = zr.getUpper();
                }

                if (bestId.isEmpty()
                        || (isLogical && !bestIsLogical)
                        || (isLogical == bestIsLogical && maxZoom > bestMaxZoom)) {
                    bestId = id;
                    bestIsLogical = isLogical;
                    bestMaxZoom = maxZoom;
                }
            }
            if (bestId.isEmpty() && ids.length > 0) return ids[0];
            return bestId;
        } catch (Exception e) {
            Log.e(TAG, "findBestLogicalBackCameraId failed", e);
            return "0";
        }
    }

    private void openTargetCamera() {
        if (!isStarted || previewTexture == null) return;
        if (isClosingCamera || isOpeningCamera) {
            pendingReopenAfterClose = true;
            return;
        }
        if (cameraDevice != null) {
            pendingReopenAfterClose = true;
            closeCameraInternal();
            return;
        }
        physicalOpenRetryCount = 0;
        highSpeedFallbackLevel = 0;
        highSpeedInitialChoice = null;
        lastHighSpeedError = "";
        openTargetCameraNow();
    }

    @SuppressLint("MissingPermission")
    private void openTargetCameraNow() {
        if (!isStarted || previewTexture == null || isClosingCamera || isOpeningCamera || cameraDevice != null) return;

        StabParams p = this.params;
        String targetId = resolveDesiredCameraId(p);
        if (targetId.isEmpty()) {
            postToast("找不到可用的後置鏡頭");
            return;
        }
        openedViaPhysicalFallbackGuard = (p.currentAccessMode() == StabParams.ACCESS_PHYSICAL_ID);
        final long attemptToken = ++openAttemptToken;

        try {
            currentChars = cameraManager.getCameraCharacteristics(targetId);
            openCameraId = targetId;
            lumaMeter.resetAutoHighlightEv();
            parseCharacteristics(targetId, currentChars);
            sessionFallbackLevel = 0;
            isOpeningCamera = true;

            cameraManager.openCamera(targetId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    isOpeningCamera = false;
                    if (!isStarted) {
                        camera.close();
                        return;
                    }
                    String latestDesired = resolveDesiredCameraId(CameraController.this.params);
                    if (!latestDesired.isEmpty() && !targetId.equals(latestDesired)) {
                        isClosingCamera = true;
                        pendingReopenAfterClose = true;
                        openCameraId = "";
                        cameraHandler.removeCallbacks(closeTimeoutRunnable);
                        cameraHandler.postDelayed(closeTimeoutRunnable, 500L);
                        camera.close();
                        return;
                    }
                    openedViaPhysicalFallbackGuard = false;
                    serviceReconnectRetries = 0;
                    oisForceOnRejected = false;
                    aeLocked = false;
                    aeLockUsedManualEvShift = false;
                    afLocked = false;
                    lumaMeter.setLocked(false);
                    notifyLockState();
                    cameraDevice = camera;
                    createSession();
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    isOpeningCamera = false;
                    camera.close();
                    if (cameraDevice == camera) {
                        cameraDevice = null;
                        openCameraId = "";
                    }
                }

                @Override
                public void onClosed(CameraDevice camera) {
                    isOpeningCamera = false;
                    isClosingCamera = false;
                    if (cameraHandler != null) {
                        cameraHandler.removeCallbacks(closeTimeoutRunnable);
                    }
                    if (pendingReopenAfterClose && isStarted && previewTexture != null) {
                        pendingReopenAfterClose = false;
                        physicalOpenRetryCount = 0;
                        long delayMs = nextReopenDelayMs;
                        nextReopenDelayMs = 0L;
                        if (delayMs > 0L && cameraHandler != null) {
                            cameraHandler.postDelayed(CameraController.this::openTargetCameraNow, delayMs);
                        } else {
                            openTargetCameraNow();
                        }
                    }
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    isOpeningCamera = false;
                    boolean wasHighSpeed = activeHighSpeedSession;
                    closeReadersAndSessionOnly();
                    if (cameraDevice == camera) cameraDevice = null;
                    openCameraId = "";

                    lastDiagnosticNote = "onError(code=" + error + ", hs=" + wasHighSpeed
                            + ", id=" + targetId + ", detail=" + lastHighSpeedError + ")";

                    if (wasHighSpeed && isStarted && previewTexture != null && !pendingReopenAfterClose) {
                        openedViaPhysicalFallbackGuard = false;
                        if (error == CameraDevice.StateCallback.ERROR_CAMERA_DEVICE
                                || error == CameraDevice.StateCallback.ERROR_CAMERA_SERVICE) {
                            nextReopenDelayMs = 1100L;
                        }
                        if (advanceHighSpeedFallbackLevel()) {
                            isClosingCamera = true;
                            pendingReopenAfterClose = true;
                            if (cameraHandler != null) {
                                cameraHandler.removeCallbacks(closeTimeoutRunnable);
                                cameraHandler.postDelayed(closeTimeoutRunnable, 500L);
                            }
                        } else {
                            highSpeedFallbackLevel = 0;
                            highSpeedInitialChoice = null;
                            isClosingCamera = true;
                            pendingReopenAfterClose = false;
                            if (cameraHandler != null) {
                                cameraHandler.removeCallbacks(closeTimeoutRunnable);
                                cameraHandler.postDelayed(closeTimeoutRunnable, 500L);
                            }
                            postToast(params.videoFps + "fps 高速串流異常 (code " + error
                                    + (lastHighSpeedError.isEmpty() ? "" : ": " + lastHighSpeedError)
                                    + ")，已記錄至診斷並退回 60fps");
                            if (callback != null) callback.onFallbackHighSpeedTo60();
                        }
                        camera.close();
                        return;
                    }

                    camera.close();
                    if (pendingReopenAfterClose && isStarted && previewTexture != null) {
                        // Pending lens switch will run on onClosed
                        return;
                    }
                    boolean transientInUse = (error == CameraDevice.StateCallback.ERROR_CAMERA_IN_USE
                            || error == CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE
                            || error == CameraDevice.StateCallback.ERROR_CAMERA_DEVICE
                            || error == CameraDevice.StateCallback.ERROR_CAMERA_SERVICE);
                    if (transientInUse && physicalOpenRetryCount < 1 && cameraHandler != null) {
                        physicalOpenRetryCount++;
                        long waitMs = (error == 4 || error == 5) ? 1100L : 300L;
                        Log.w(TAG, "Transient open error " + error + " for ID " + targetId + ", retrying in " + waitMs + "ms");
                        cameraHandler.postDelayed(() -> {
                            if (attemptToken == openAttemptToken && isStarted && previewTexture != null
                                    && !isClosingCamera && !isOpeningCamera && cameraDevice == null) {
                                openTargetCameraNow();
                            }
                        }, waitMs);
                        return;
                    }
                    handleOpenFailure(targetId, "相機錯誤代碼 " + error);
                }
            }, cameraHandler);
        } catch (Exception e) {
            isOpeningCamera = false;
            Log.e(TAG, "openCamera exception for id " + targetId, e);
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            lastDiagnosticNote = "openCamera(" + targetId + ") ex: " + msg;
            openCameraId = "";
            boolean serviceRestarting = msg.contains("Unable to")
                    || msg.contains("DISCONNECTED")
                    || msg.contains("service")
                    || msg.contains("dead");
            if (serviceRestarting && serviceReconnectRetries < 2 && isStarted && previewTexture != null && cameraHandler != null) {
                serviceReconnectRetries++;
                postToast("相機服務重啟中，1.2秒後自動重連 (" + serviceReconnectRetries + "/2)...");
                cameraHandler.postDelayed(() -> {
                    if (attemptToken == openAttemptToken && isStarted && previewTexture != null
                            && !isClosingCamera && !isOpeningCamera && cameraDevice == null) {
                        openTargetCameraNow();
                    }
                }, 1200L);
                return;
            }
            handleOpenFailure(targetId, msg);
        }
    }

    private void handleOpenFailure(String failedId, String reason) {
        boolean wasPhysicalAttempt = openedViaPhysicalFallbackGuard;
        openedViaPhysicalFallbackGuard = false;
        String logicalId = findBestLogicalBackCameraId();
        if (wasPhysicalAttempt && failedId != null && !failedId.isEmpty()
                && !failedId.equals(logicalId) && !failedPhysicalCameraIds.contains(failedId)) {
            failedPhysicalCameraIds.add(failedId);
            fallbackLogicalForActiveSlot = true;
            lastDiagnosticNote = "Physical ID " + failedId + " open failed (" + reason + "), fallback -> logical " + logicalId;
            postToast("實體鏡頭 ID " + failedId + " 無法直開，已自動切換邏輯多攝縮放");
            if (isStarted && previewTexture != null && cameraHandler != null) {
                cameraHandler.postDelayed(this::openTargetCameraNow, 150L);
            }
            return;
        }
        postToast("開啟鏡頭 ID " + failedId + " 失敗: " + reason);
    }

    private void maybeReportLensStatus(float focalMm, float zoomRatio, String physId) {
        if (callback == null) return;
        boolean physDirect = (this.params.currentAccessMode() == StabParams.ACCESS_PHYSICAL_ID);
        String effPhys = physId != null ? physId : "";
        String key = openCameraId + "|" + effPhys + "|"
                + Math.round(focalMm * 10f) + "|" + Math.round(zoomRatio * 10f) + "|" + physDirect;
        if (!key.equals(lastReportedLensKey)) {
            lastReportedLensKey = key;
            callback.onLensRuntimeStatus(openCameraId, effPhys, focalMm, zoomRatio, physDirect);
        }
    }

    private void parseCharacteristics(String id, CameraCharacteristics c) {
        frameMeta.openCameraId = id;
        frameMeta.activePhysicalId = "";
        maxResRawSize = null;
        maxResYuvSize = null;
        maxResStSizes = null;

        float[] focals = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        float initFocal = (focals != null && focals.length > 0) ? focals[0] : 0f;
        frameMeta.focalLengthMm = initFocal;
        lastReportedLensKey = "";
        maybeReportLensStatus(initFocal, this.params.currentTargetZoomRatio(), "");

        Integer orient = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
        frameMeta.sensorOrientation = orient != null ? orient : 90;

        Integer tsSrc = c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE);
        frameMeta.timestampSource = tsSrc != null
                ? tsSrc
                : CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN;

        Float minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        frameMeta.minFocusDistance = minFocus != null ? minFocus : 0f;
        frameMeta.focusDistance = -1f;

        float[] apertures = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
        float defAperture = (apertures != null && apertures.length > 0) ? apertures[0] : 2.0f;
        frameMeta.aperture = defAperture;

        activeArrayRect = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (activeArrayRect == null) activeArrayRect = new Rect(0, 0, 4000, 3000);

        Integer maxAf = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
        maxAfRegions = maxAf != null ? maxAf : 0;
        Integer maxAe = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE);
        maxAeRegions = maxAe != null ? maxAe : 0;

        if (Build.VERSION.SDK_INT >= 30) {
            activeZoomRange = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
        } else {
            activeZoomRange = null;
        }

        supportedOisModes = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
        supportedVideoStabModes = c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
        supportedAfModes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        supportedEdgeModes = c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES);
        supportedNrModes = c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
        supportedTonemapModes = c.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES);

        aeCompRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
        Rational step = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
        aeCompStep = (step != null && step.floatValue() > 0f) ? step : new Rational(1, 1);

        boolean manualCap = false;
        boolean rawCap = false;
        boolean hlg10Cap = false;
        boolean postProcCap = false;
        int[] caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (caps != null) {
            for (int cap : caps) {
                if (cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) manualCap = true;
                if (cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW) rawCap = true;
                if (cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING) postProcCap = true;
                if (Build.VERSION.SDK_INT >= 33
                        && cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT) {
                    hlg10Cap = true;
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            DynamicRangeProfiles drp = c.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES);
            if (drp != null) {
                hlg10Cap = drp.getSupportedProfiles().contains(DynamicRangeProfiles.HLG10);
            } else {
                hlg10Cap = false;
            }
        }
        frameMeta.hlg10Supported = hlg10Cap;

        activeExpRange = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
        activeIsoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
        Long maxFd = c.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION);
        maxFrameDurationNs = maxFd != null ? maxFd : 1_000_000_000L;

        frameMeta.hasManualSensor = manualCap && activeExpRange != null && activeIsoRange != null;
        if (activeIsoRange != null) {
            lumaMeter.setSensitivityRange(activeIsoRange);
        }
        if (activeExpRange != null) {
            lumaMeter.setExposureRange(activeExpRange);
        }

        StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        List<PhotoSizeOption> photoSizes = new ArrayList<>();
        Map<Integer, Size> hsMap = new LinkedHashMap<>();
        Map<Integer, List<Size>> hsSizesMap = new LinkedHashMap<>();
        boolean hasRawSizes = false;

        if (map != null) {
            Size[] yuvArr = map.getOutputSizes(ImageFormat.YUV_420_888);
            yuvSize = chooseYuvSize(yuvArr);
            Size[] rawArr = map.getOutputSizes(ImageFormat.RAW_SENSOR);
            if (rawArr != null && rawArr.length > 0) {
                hasRawSizes = true;
                rawSize = largestSize(rawArr);
            }
            fullYuvSize = chooseFullYuvSize(yuvArr, hasRawSizes ? rawSize : null);
            addUniquePhotoSizes(photoSizes, map.getOutputSizes(ImageFormat.JPEG), false);
            addUniquePhotoSizes(photoSizes, map.getHighResolutionOutputSizes(ImageFormat.JPEG), false);

            if (Build.VERSION.SDK_INT >= 31) {
                StreamConfigurationMap maxMap = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION);
                if (maxMap != null) {
                    addUniquePhotoSizes(photoSizes, maxMap.getOutputSizes(ImageFormat.JPEG), true);
                    addUniquePhotoSizes(photoSizes, maxMap.getHighResolutionOutputSizes(ImageFormat.JPEG), true);
                    maxResStSizes = maxMap.getOutputSizes(SurfaceTexture.class);
                    Size[] maxRawArr = maxMap.getOutputSizes(ImageFormat.RAW_SENSOR);
                    if (maxRawArr != null) {
                        for (Size s : maxRawArr) {
                            if ((long) s.getWidth() * s.getHeight() > 20_000_000L
                                    && (maxResRawSize == null || (long) s.getWidth() * s.getHeight() > (long) maxResRawSize.getWidth() * maxResRawSize.getHeight())) {
                                maxResRawSize = s;
                            }
                        }
                    }
                    Size[] maxYuvArr = maxMap.getOutputSizes(ImageFormat.YUV_420_888);
                    if (maxYuvArr != null) {
                        for (Size s : maxYuvArr) {
                            if ((long) s.getWidth() * s.getHeight() > 20_000_000L
                                    && (maxResYuvSize == null || (long) s.getWidth() * s.getHeight() > (long) maxResYuvSize.getWidth() * maxResYuvSize.getHeight())) {
                                maxResYuvSize = s;
                            }
                        }
                    }
                }
            }
            Collections.sort(photoSizes, (a, b) -> Long.compare(b.area(), a.area()));

            Size[] hsSizes = map.getHighSpeedVideoSizes();
            if (hsSizes != null) {
                for (int targetHs : new int[]{120, 240}) {
                    List<Size> matching = new ArrayList<>();
                    for (Size s : hsSizes) {
                        Range<Integer>[] ranges = map.getHighSpeedVideoFpsRangesFor(s);
                        if (ranges == null) continue;
                        for (Range<Integer> r : ranges) {
                            if (r.getUpper() == targetHs) {
                                matching.add(s);
                                break;
                            }
                        }
                    }
                    if (!matching.isEmpty()) {
                        Collections.sort(matching, (a, b) -> Long.compare((long) b.getWidth() * b.getHeight(), (long) a.getWidth() * a.getHeight()));
                        hsSizesMap.put(targetHs, matching);
                        hsMap.put(targetHs, matching.get(0));
                    }
                }
            }
        }
        frameMeta.rawSupported = rawCap && hasRawSizes;

        List<Integer> normalFps = new ArrayList<>();
        Range<Integer>[] fpsRanges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (fpsRanges != null) {
            for (int f : new int[]{24, 30, 60}) {
                for (Range<Integer> r : fpsRanges) {
                    if (r.getUpper() == f) {
                        normalFps.add(f);
                        break;
                    }
                }
            }
        }
        if (normalFps.isEmpty()) normalFps.add(30);

        boolean hasEdgeCtrl = postProcCap || (supportedEdgeModes != null && supportedEdgeModes.length > 1);
        boolean hasNrCtrl = postProcCap || (supportedNrModes != null && supportedNrModes.length > 1);
        boolean hasTmCurve = false;

        currentCapsInfo = new CameraCapabilitiesInfo(
                id,
                frameMeta.hasManualSensor,
                frameMeta.rawSupported,
                hlg10Cap,
                hasEdgeCtrl,
                hasNrCtrl,
                hasTmCurve,
                frameMeta.minFocusDistance,
                defAperture,
                activeZoomRange,
                activeIsoRange,
                activeExpRange,
                aeCompRange,
                aeCompStep != null ? aeCompStep.floatValue() : 0.333f,
                photoSizes,
                normalFps,
                hsMap,
                hsSizesMap);

        if (callback != null) {
            callback.onCameraOpenedInfo(currentCapsInfo);
        }
    }

    private static void addUniquePhotoSizes(List<PhotoSizeOption> out, Size[] sizes, boolean isMaxRes) {
        if (sizes == null) return;
        for (Size s : sizes) {
            boolean exists = false;
            for (PhotoSizeOption opt : out) {
                if (opt.width == s.getWidth() && opt.height == s.getHeight()) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                out.add(new PhotoSizeOption(s.getWidth(), s.getHeight(), isMaxRes));
            }
        }
    }

    public void startHighSpeedRecording(int codecType, int bitrateTier) {
        if (cameraHandler == null || !isStarted) return;
        cameraHandler.post(() -> {
            if (!isHighSpeedSessionActive() || activeHsSize == null) {
                if (callback != null) callback.onHighSpeedRecordingError("高速錄影 Session 尚未就緒");
                return;
            }
            if (highSpeedRecordingActive) return;

            VideoRecorder rec = new VideoRecorder(context);
            try {
                int deviceOrientation = renderThread.getCaptureDeviceOrientation();
                int orientHint = (frameMeta.sensorOrientation + deviceOrientation) % 360;
                rec.prepareDirectHighSpeed(
                        hsPersistentSurface,
                        activeHsSize.getWidth(),
                        activeHsSize.getHeight(),
                        actualTargetFps,
                        orientHint,
                        codecType,
                        bitrateTier);
                activeHsRecorder = rec;
                highSpeedRecordingActive = true;
                frameMeta.isHighSpeedRecording = true;
                updateRepeatingRequest();
            } catch (Exception e) {
                Log.e(TAG, "startHighSpeedRecording failed", e);
                highSpeedRecordingActive = false;
                frameMeta.isHighSpeedRecording = false;
                activeHsRecorder = null;
                rec.abort();
                if (callback != null) {
                    callback.onHighSpeedRecordingError("無法啟動 " + actualTargetFps + "fps 高速錄影: " + e.getMessage());
                }
            }
        });
    }

    public void stopHighSpeedRecording() {
        if (cameraHandler == null) return;
        cameraHandler.post(() -> {
            if (!highSpeedRecordingActive && activeHsRecorder == null) {
                if (callback != null) callback.onHighSpeedRecordingStopped(null);
                return;
            }
            highSpeedRecordingActive = false;
            frameMeta.isHighSpeedRecording = false;
            if (captureSession != null) {
                try {
                    captureSession.stopRepeating();
                } catch (Exception ignored) {
                }
            }
            VideoRecorder rec = activeHsRecorder;
            activeHsRecorder = null;
            VideoRecorder.SavedVideoResult res = rec != null ? rec.stopAndFinishDirect() : null;
            if (callback != null) {
                callback.onHighSpeedRecordingStopped(res);
            }
            if (isStarted && cameraDevice != null && params.captureMode == StabParams.MODE_VIDEO && params.videoFps >= 120) {
                createSession();
            }
        });
    }

    private void createSession() {
        if (cameraDevice == null || previewTexture == null || currentChars == null) return;
        closeReadersAndSessionOnly();

        StabParams p = this.params;
        StreamConfigurationMap map = currentChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return;

        activeHighSpeedSession = false;
        frameMeta.isHighSpeedActive = false;
        frameMeta.isHighSpeedRecording = false;

        if (p.captureMode == StabParams.MODE_VIDEO) {
            createNormalVideoSession(map, p);
        } else {
            createPhotoSession(map, p);
        }
    }

    private boolean advanceHighSpeedFallbackLevel() {
        List<Size> sizes = currentCapsInfo != null ? currentCapsInfo.highSpeedSizesForFps.get(params.videoFps) : null;
        if (sizes == null || sizes.isEmpty()) return false;
        if (highSpeedFallbackLevel == 0) {
            highSpeedFallbackLevel = 1;
            return true;
        }
        Size base = highSpeedInitialChoice != null ? highSpeedInitialChoice : pickPreferredHighSpeedSize(sizes, params.videoRes);
        Size smaller = pickSmallerHighSpeedSize(sizes, base);
        if (highSpeedFallbackLevel == 1 && smaller != null) {
            highSpeedFallbackLevel = 2;
            return true;
        }
        if (highSpeedFallbackLevel == 2 && smaller != null) {
            highSpeedFallbackLevel = 3;
            return true;
        }
        return false;
    }

    private static Size pickPreferredHighSpeedSize(List<Size> sortedDesc, int videoRes) {
        if (sortedDesc == null || sortedDesc.isEmpty()) return null;
        if (videoRes == StabParams.VRES_1080P) {
            for (Size s : sortedDesc) {
                if (s.getWidth() <= 1920 && s.getHeight() >= 1080) return s;
            }
            for (int i = sortedDesc.size() - 1; i >= 0; i--) {
                if (sortedDesc.get(i).getHeight() >= 1080) return sortedDesc.get(i);
            }
        } else {
            for (Size s : sortedDesc) {
                if (s.getHeight() >= 2160 || s.getWidth() >= 3840) return s;
            }
        }
        return sortedDesc.get(0);
    }

    private static Size pickSmallerHighSpeedSize(List<Size> sortedDesc, Size cur) {
        if (sortedDesc == null || cur == null) return null;
        long curArea = (long) cur.getWidth() * cur.getHeight();
        if (curArea > 1920L * 1080L) {
            for (Size s : sortedDesc) {
                if (s.getWidth() == 1920 && s.getHeight() == 1080) return s;
            }
        }
        for (Size s : sortedDesc) {
            long area = (long) s.getWidth() * s.getHeight();
            if (area < curArea && s.getHeight() >= 720) {
                return s;
            }
        }
        return null;
    }

    private void handleHighSpeedFailure(String reason) {
        lastHighSpeedError = reason != null ? reason : "unknown";
        activeHighSpeedSession = false;
        frameMeta.isHighSpeedActive = false;
        frameMeta.isHighSpeedRecording = false;
        highSpeedRecordingActive = false;
        if (advanceHighSpeedFallbackLevel()) {
            Log.w(TAG, "HS failed (" + lastHighSpeedError + "), retrying fallback level " + highSpeedFallbackLevel);
            createSession();
        } else {
            int failedFps = params.videoFps;
            highSpeedFallbackLevel = 0;
            highSpeedInitialChoice = null;
            postToast(failedFps + "fps 高速初始化失敗(" + lastHighSpeedError + ")，退回 60fps");
            if (callback != null) callback.onFallbackHighSpeedTo60();
        }
    }

    @SuppressWarnings("deprecation")
    private void createHighSpeedSession(StreamConfigurationMap map, Size hsSize, int hsFps, boolean useLegacyApi) {
        previewSize = hsSize;
        activeHsSize = hsSize;
        frameMeta.streamW = previewSize.getWidth();
        frameMeta.streamH = previewSize.getHeight();
        previewTexture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
        renderThread.setStreamSize(previewSize.getWidth(), previewSize.getHeight());
        previewSurface = new Surface(previewTexture);

        Range<Integer>[] hsRanges = map.getHighSpeedVideoFpsRangesFor(hsSize);
        activeHsPreviewRange = pickHighSpeedPreviewRange(hsRanges, hsFps);
        activeHsRecordRange = pickHighSpeedRecordRange(hsRanges, hsFps);
        activeFpsRange = activeHsPreviewRange;
        actualTargetFps = hsFps;
        activeHighSpeedSession = true;
        frameMeta.isHighSpeedActive = true;
        frameMeta.isHighSpeedRecording = false;
        highSpeedRecordingActive = false;

        try {
            hsPersistentSurface = VideoRecorder.createPreconfiguredPersistentSurface(
                    hsSize.getWidth(), hsSize.getHeight(), hsFps, params.videoCodec, params.videoBitrateTier);
        } catch (Exception e) {
            Log.e(TAG, "createPreconfiguredPersistentSurface failed", e);
            handleHighSpeedFailure("Surface: " + e.getMessage());
            return;
        }

        CameraCaptureSession.StateCallback hsCallback = new CameraCaptureSession.StateCallback() {
            @Override
            public void onConfigured(CameraCaptureSession session) {
                if (cameraDevice == null || !isStarted) {
                    session.close();
                    return;
                }
                captureSession = session;
                if (!previewPaused) {
                    updateRepeatingRequest();
                }
            }

            @Override
            public void onConfigureFailed(CameraCaptureSession session) {
                session.close();
                handleHighSpeedFailure("onConfigureFailed lvl=" + highSpeedFallbackLevel
                        + " " + hsSize.getWidth() + "x" + hsSize.getHeight() + " api=" + (useLegacyApi ? "legacy" : "cfg"));
            }
        };

        try {
            if (useLegacyApi) {
                cameraDevice.createConstrainedHighSpeedCaptureSession(
                        Arrays.asList(previewSurface, hsPersistentSurface),
                        hsCallback,
                        cameraHandler);
            } else {
                List<OutputConfiguration> outputs = new ArrayList<>();
                outputs.add(new OutputConfiguration(previewSurface));
                outputs.add(new OutputConfiguration(hsPersistentSurface));
                SessionConfiguration config = new SessionConfiguration(
                        SessionConfiguration.SESSION_HIGH_SPEED,
                        outputs,
                        cameraExecutor,
                        hsCallback);
                cameraDevice.createCaptureSession(config);
            }
        } catch (Exception e) {
            Log.e(TAG, "createHighSpeedSession failed", e);
            handleHighSpeedFailure("createSession: " + e.getMessage());
        }
    }

    private void createNormalVideoSession(StreamConfigurationMap map, StabParams p) {
        selectedPhotoIsMaxRes = false;
        selectedRawBurstIsMaxRes = false;
        selectedYuvBurstIsMaxRes = false;

        activeMainHasOis = containsInt(supportedOisModes, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
        frameMeta.mainOisSupported = activeMainHasOis;

        Size[] stSizes = map.getOutputSizes(SurfaceTexture.class);
        boolean fallback1080 = (sessionFallbackLevel >= 3);
        previewSize = chooseVideoPreviewSize(map, stSizes, p, fallback1080);
        if (p.videoOversample == StabParams.VSAMPLE_8K_16_9 && previewSize.getWidth() < 7000 && sessionFallbackLevel == 0) {
            if (previewSize.getWidth() >= 4000 && previewSize.getHeight() >= 3000) {
                postToast("未開放 8K，已啟用感測器原生 "
                        + previewSize.getWidth() + "×" + previewSize.getHeight() + " 超採錄製");
            } else {
                postToast("此機型第三方 Camera2 未開放 8K 串流，已以 "
                        + previewSize.getWidth() + "×" + previewSize.getHeight() + " 錄製");
            }
        }
        frameMeta.streamW = previewSize.getWidth();
        frameMeta.streamH = previewSize.getHeight();
        previewTexture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
        renderThread.setStreamSize(previewSize.getWidth(), previewSize.getHeight());
        previewSurface = new Surface(previewTexture);

        OutputConfiguration previewOut = new OutputConfiguration(previewSurface);
        boolean tryHlg = (sessionFallbackLevel < 2) && p.videoHlg10Input && frameMeta.hlg10Supported && Build.VERSION.SDK_INT >= 33;
        if (tryHlg) {
            previewOut.setDynamicRangeProfile(DynamicRangeProfiles.HLG10);
        }
        if (Build.VERSION.SDK_INT >= 33 && sessionFallbackLevel == 0
                && previewSize.getWidth() <= 3840 && previewSize.getHeight() <= 2160 && currentChars != null) {
            long[] streamUseCases = currentChars.get(CameraCharacteristics.SCALER_AVAILABLE_STREAM_USE_CASES);
            if (containsLong(streamUseCases, CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_VIDEO_RECORD)) {
                previewOut.setStreamUseCase(CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_VIDEO_RECORD);
            }
        }

        List<OutputConfiguration> outputs = new ArrayList<>();
        outputs.add(previewOut);

        boolean includeYuv = (sessionFallbackLevel == 0
                && desiredLumaMode(p) != LumaMeter.MODE_OFF);
        if (includeYuv) {
            yuvReader = ImageReader.newInstance(yuvSize.getWidth(), yuvSize.getHeight(), ImageFormat.YUV_420_888, 3);
            yuvReader.setOnImageAvailableListener(reader -> {
                Image img = reader.acquireLatestImage();
                if (img != null) {
                    lumaMeter.processImage(img, (newIso, newExpNs) -> {
                        if (cameraHandler != null) cameraHandler.post(this::updateRepeatingRequest);
                    });
                }
            }, cameraHandler);
            outputs.add(new OutputConfiguration(yuvReader.getSurface()));
        }

        startRegularSession(outputs, true);
    }

    private void createPhotoSession(StreamConfigurationMap map, StabParams p) {
        activeMainHasOis = containsInt(supportedOisModes, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
        frameMeta.mainOisSupported = activeMainHasOis;
        selectedVideoIsMaxRes = false;
        previewSize = choosePhotoPreviewSize(map, map.getOutputSizes(SurfaceTexture.class), p.photoPreview720p);
        frameMeta.streamW = previewSize.getWidth();
        frameMeta.streamH = previewSize.getHeight();
        previewTexture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
        renderThread.setStreamSize(previewSize.getWidth(), previewSize.getHeight());
        previewSurface = new Surface(previewTexture);

        long[] streamUseCases = (Build.VERSION.SDK_INT >= 33 && currentChars != null)
                ? currentChars.get(CameraCharacteristics.SCALER_AVAILABLE_STREAM_USE_CASES)
                : null;
        boolean useIszStillUseCase = Build.VERSION.SDK_INT >= 33
                && p.isIszZoomSlot()
                && p.currentAccessMode() == StabParams.ACCESS_LOGICAL_ZOOM
                && sessionFallbackLevel <= 1
                && containsLong(streamUseCases, CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_STILL_CAPTURE);

        List<OutputConfiguration> outputs = new ArrayList<>();
        OutputConfiguration previewOutCfg = new OutputConfiguration(previewSurface);
        if (useIszStillUseCase && containsLong(streamUseCases, CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_PREVIEW)) {
            previewOutCfg.setStreamUseCase(CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_PREVIEW);
        }
        outputs.add(previewOutCfg);

        boolean multiFrame = p.isMultiFrameMode();
        int mfEngine = p.effectiveMultiFrameEngine();
        boolean rawSingleMode = (p.photoStackMode == StabParams.STACK_RAW_SINGLE) && frameMeta.rawSupported;
        boolean needRawBurst = rawSingleMode
                || (multiFrame && (mfEngine == StabParams.MF_ENGINE_RAW || mfEngine == StabParams.MF_ENGINE_HYBRID)
                && frameMeta.rawSupported);
        boolean needYuvBurst = multiFrame
                && (mfEngine == StabParams.MF_ENGINE_YUV || mfEngine == StabParams.MF_ENGINE_HYBRID || !frameMeta.rawSupported);
        boolean rawPipeMode = needRawBurst || needYuvBurst;
        if (p.fastGpuPipeline && (rawPipeMode || rawSingleMode)) {
            photoSaver.prewarmGpuAsync();
        }
        boolean includeYuv = (sessionFallbackLevel == 0);
        boolean includeRaw = needRawBurst
                || (!rawPipeMode && (sessionFallbackLevel <= 1) && p.photoIncludesRaw() && frameMeta.rawSupported);

        boolean allowMaxResPhysIsz = Build.VERSION.SDK_INT >= 31
                && p.isIszZoomSlot()
                && p.currentAccessMode() == StabParams.ACCESS_PHYSICAL_ID
                && sessionFallbackLevel < 2;

        selectedPhotoIsMaxRes = false;
        selectedRawBurstIsMaxRes = false;
        selectedYuvBurstIsMaxRes = false;
        if (!rawPipeMode && sessionFallbackLevel < 4) {
            PhotoSizeOption chosen = resolveChosenPhotoSize(p, sessionFallbackLevel >= 3);
            jpegSize = new Size(chosen.width, chosen.height);
            selectedPhotoIsMaxRes = chosen.isMaxRes && sessionFallbackLevel < 3;
            jpegReader = ImageReader.newInstance(jpegSize.getWidth(), jpegSize.getHeight(), ImageFormat.JPEG, 3);
            jpegReader.setOnImageAvailableListener(this::onJpegAvailable, cameraHandler);
            OutputConfiguration jpegOutCfg = new OutputConfiguration(jpegReader.getSurface());
            if (useIszStillUseCase && !selectedPhotoIsMaxRes) {
                jpegOutCfg.setStreamUseCase(CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_STILL_CAPTURE);
            }
            outputs.add(jpegOutCfg);
        }

        if (includeRaw) {
            boolean useMaxRaw = allowMaxResPhysIsz && needRawBurst && maxResRawSize != null;
            Size chosenRaw = useMaxRaw ? maxResRawSize : rawSize;
            selectedRawBurstIsMaxRes = useMaxRaw;
            boolean rawZslWant = (p.photoStackMode == StabParams.STACK_RAW_MFNR)
                    && (mfEngine == StabParams.MF_ENGINE_RAW)
                    && p.isEffectiveZslEnabled();
            int rawBufCount = useMaxRaw ? 2 : (rawPipeMode
                    ? (sessionFallbackLevel >= 2 ? 6 : (rawZslWant ? 10 : 8))
                    : 3);
            rawReader = ImageReader.newInstance(chosenRaw.getWidth(), chosenRaw.getHeight(), ImageFormat.RAW_SENSOR, rawBufCount);
            rawReader.setOnImageAvailableListener(this::onRawAvailable, cameraHandler);
            outputs.add(new OutputConfiguration(rawReader.getSurface()));
        }

        Size preferredLensYuvSize = resolvePreferredYuvBurstSize(map, p);
        Size chosenYuvBurst = (allowMaxResPhysIsz && maxResYuvSize != null) ? maxResYuvSize : preferredLensYuvSize;
        if (needYuvBurst && chosenYuvBurst != null) {
            selectedYuvBurstIsMaxRes = (allowMaxResPhysIsz && maxResYuvSize != null && chosenYuvBurst == maxResYuvSize);
            boolean yuvZslWant = (p.photoStackMode == StabParams.STACK_RAW_MFNR)
                    && (mfEngine == StabParams.MF_ENGINE_YUV || !frameMeta.rawSupported)
                    && p.isEffectiveZslEnabled();
            long yuvArea = (long) chosenYuvBurst.getWidth() * chosenYuvBurst.getHeight();
            int yuvBurstBufCount = selectedYuvBurstIsMaxRes
                    ? (yuvArea > 60_000_000L ? 3 : 5)
                    : ((sessionFallbackLevel >= 2) ? 6 : (yuvZslWant ? 10 : 8));
            yuvBurstReader = ImageReader.newInstance(
                    chosenYuvBurst.getWidth(), chosenYuvBurst.getHeight(), ImageFormat.YUV_420_888, yuvBurstBufCount);
            yuvBurstReader.setOnImageAvailableListener(this::onYuvBurstAvailable, cameraHandler);
            OutputConfiguration yuvBurstOutCfg = new OutputConfiguration(yuvBurstReader.getSurface());
            if (useIszStillUseCase && !selectedYuvBurstIsMaxRes) {
                yuvBurstOutCfg.setStreamUseCase(CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_STILL_CAPTURE);
            }
            outputs.add(yuvBurstOutCfg);
        }

        if (includeYuv) {
            yuvReader = ImageReader.newInstance(yuvSize.getWidth(), yuvSize.getHeight(), ImageFormat.YUV_420_888, 3);
            yuvReader.setOnImageAvailableListener(reader -> {
                Image img = reader.acquireLatestImage();
                if (img != null) {
                    lumaMeter.processImage(img, (newIso, newExpNs) -> {
                        if (cameraHandler != null) cameraHandler.post(this::updateRepeatingRequest);
                    });
                }
            }, cameraHandler);
            outputs.add(new OutputConfiguration(yuvReader.getSurface()));
        }

        startRegularSession(outputs, false);
    }

    private void startRegularSession(List<OutputConfiguration> outputs, boolean isVideoMode) {
        try {
            SessionConfiguration config = new SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    outputs,
                    cameraExecutor,
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            if (cameraDevice == null || !isStarted) {
                                session.close();
                                return;
                            }
                            captureSession = session;
                            if (!previewPaused) {
                                updateRepeatingRequest();
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            session.close();
                            int maxLvl = isVideoMode ? 3 : 4;
                            if (sessionFallbackLevel < maxLvl) {
                                sessionFallbackLevel++;
                                Log.w(TAG, "Session configure failed, retrying level " + sessionFallbackLevel);
                                createSession();
                            } else {
                                postToast("建立相機串流 Session 失敗");
                            }
                        }
                    });
            cameraDevice.createCaptureSession(config);
        } catch (Exception e) {
            Log.e(TAG, "createCaptureSession failed", e);
            postToast("建立相機串流失敗: " + e.getMessage());
        }
    }

    private PhotoSizeOption resolveChosenPhotoSize(StabParams p, boolean forceStandard12Mp) {
        if (!forceStandard12Mp && p.photoResW > 0 && p.photoResH > 0 && currentCapsInfo != null) {
            for (PhotoSizeOption opt : currentCapsInfo.photoSizes) {
                if (opt.width == p.photoResW && opt.height == p.photoResH) {
                    return opt;
                }
            }
        }
        if (currentCapsInfo != null && !currentCapsInfo.photoSizes.isEmpty()) {
            if (!forceStandard12Mp && p != null && p.photoResW <= 0) {
                int[] nativeWh = new int[2];
                resolveTargetLensNativeArraySize(p, nativeWh);
                if (nativeWh[0] > 0 && nativeWh[1] > 0) {
                    for (PhotoSizeOption opt : currentCapsInfo.photoSizes) {
                        if (!opt.isMaxRes && opt.width == nativeWh[0] && opt.height == nativeWh[1]) {
                            return opt;
                        }
                    }
                }
            }
            for (PhotoSizeOption opt : currentCapsInfo.photoSizes) {
                if (!forceStandard12Mp && !opt.isMaxRes) {
                    return opt;
                }
                if (forceStandard12Mp && !opt.isMaxRes && opt.area() <= 13_000_000L) {
                    return opt;
                }
            }
            return currentCapsInfo.photoSizes.get(0);
        }
        return new PhotoSizeOption(4096, 3072, false);
    }

    private void onJpegAvailable(ImageReader reader) {
        Image img = reader.acquireLatestImage();
        if (img == null) return;
        byte[] bytes;
        long ts = img.getTimestamp();
        try {
            ByteBuffer buf = img.getPlanes()[0].getBuffer();
            bytes = new byte[buf.remaining()];
            buf.get(bytes);
        } finally {
            img.close();
        }

        PendingShot shot = shotsByTimestamp.get(ts);
        if (shot == null) {
            // Fallback if capture callback didn't fire onCaptureStarted before image arrived
            StabParams p = this.params;
            float vpW = renderThread.getLatestVpW();
            float vpH = renderThread.getLatestVpH();
            shot = new PendingShot(-1L,
                    "PhoneBird_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date()),
                    0, ExifInterface.ORIENTATION_NORMAL,
                    renderThread.getLatestWd(), renderThread.getLatestHd(),
                    vpW > 0 ? vpW : 1440f, vpH > 0 ? vpH : 1080f,
                    0f, 0f, false,
                    p, activeLut, false, null);
            shot.sensorTimestamp = ts;
            shot.timedOut = true;
        }
        shot.jpegBytes = bytes;
        tryFlushShot(shot);
        cleanupShotIfDone(shot);
    }

    private void onRawAvailable(ImageReader reader) {
        Image img = reader.acquireNextImage();
        if (img == null) return;
        long ts = img.getTimestamp();

        PendingRawBurst rawBurst = this.activeRawBurst;
        if (rawBurst != null && !rawBurst.dispatched && rawBurst.expectedCount > 0) {
            Integer slotObj = rawBurst.tsToSlot.get(ts);
            int slotIdx = slotObj != null ? slotObj : rawBurst.fifoNextSlot;
            while (slotIdx < rawBurst.expectedCount && rawBurst.frames[slotIdx] != null) {
                slotIdx++;
            }
            if (slotIdx >= rawBurst.expectedCount) {
                img.close();
                return;
            }
            rawBurst.fifoNextSlot = Math.max(rawBurst.fifoNextSlot, slotIdx + 1);
            rawBurst.lastImageArrivedElapsedMs = SystemClock.elapsedRealtime();
            if (rawBurst.sensorTimestampsNs[slotIdx] <= 0L) {
                rawBurst.sensorTimestampsNs[slotIdx] = ts;
            }
            boolean keepForDng = (rawBurst.expectDng && slotIdx == 0 && rawBurst.dngImage == null && !rawBurst.dngDispatched);
            rawBurst.frames[slotIdx] = RawProcessor.RawFrameSnapshot.fromImageFast(
                    img, rawBurst.plannedExpNs[slotIdx], rawBurst.plannedIso[slotIdx], !keepForDng);
            if (keepForDng) {
                rawBurst.dngImage = img;
                dispatchRawBurstDngIfReady(rawBurst);
            }
            rawBurst.receivedRawCount++;
            tryFlushRawBurst(rawBurst, false);
            return;
        }

        PendingHybridBurst hybridBurst = this.activeHybridBurst;
        if (hybridBurst != null && !hybridBurst.dispatched && hybridBurst.expectedCount > 0) {
            Integer slotObj = hybridBurst.tsToSlot.get(ts);
            int slotIdx = slotObj != null ? slotObj : hybridBurst.rawFifoNextSlot;
            while (slotIdx < hybridBurst.expectedCount && hybridBurst.rawFrames[slotIdx] != null) {
                slotIdx++;
            }
            if (slotIdx >= hybridBurst.expectedCount) {
                img.close();
                return;
            }
            hybridBurst.rawFifoNextSlot = Math.max(hybridBurst.rawFifoNextSlot, slotIdx + 1);
            hybridBurst.lastImageArrivedElapsedMs = SystemClock.elapsedRealtime();
            if (hybridBurst.sensorTimestampsNs[slotIdx] <= 0L) {
                hybridBurst.sensorTimestampsNs[slotIdx] = ts;
            }
            boolean keepForDng = (hybridBurst.expectDng && slotIdx == 0 && hybridBurst.dngImage == null && !hybridBurst.dngDispatched);
            hybridBurst.rawFrames[slotIdx] = RawProcessor.RawFrameSnapshot.fromImageFast(
                    img, hybridBurst.plannedExpNs[slotIdx], hybridBurst.plannedIso[slotIdx], !keepForDng);
            if (keepForDng) {
                hybridBurst.dngImage = img;
                dispatchHybridBurstDngIfReady(hybridBurst);
            }
            hybridBurst.receivedRawCount++;
            tryFlushHybridBurst(hybridBurst, false);
            return;
        }

        PendingShot shot = shotsByTimestamp.get(ts);
        if (shot != null) {
            shot.rawImage = img;
            tryFlushShot(shot);
            cleanupShotIfDone(shot);
            return;
        }
        if (isRawZslStreamingActive(this.params)) {
            rawZslRing.addLast(new RawZslFrameHolder(img, ts, frameMeta.exposureTimeNs, frameMeta.iso));
            while (rawZslRing.size() > 6) {
                RawZslFrameHolder old = rawZslRing.pollFirst();
                if (old != null && old.image != null) {
                    try { old.image.close(); } catch (Exception ignored) {}
                }
            }
            return;
        }
        img.close();
    }

    private void onYuvBurstAvailable(ImageReader reader) {
        Image img = reader.acquireNextImage();
        if (img == null) return;
        long ts = img.getTimestamp();

        PendingYuvBurst yuvBurst = this.activeYuvBurst;
        if (yuvBurst != null && !yuvBurst.dispatched && yuvBurst.expectedCount > 0) {
            Integer slotObj = yuvBurst.tsToSlot.get(ts);
            int slotIdx = slotObj != null ? slotObj : yuvBurst.fifoNextSlot;
            while (slotIdx < yuvBurst.expectedCount && yuvBurst.frames[slotIdx] != null) {
                slotIdx++;
            }
            if (slotIdx >= yuvBurst.expectedCount) {
                img.close();
                return;
            }
            yuvBurst.fifoNextSlot = Math.max(yuvBurst.fifoNextSlot, slotIdx + 1);
            yuvBurst.lastImageArrivedElapsedMs = SystemClock.elapsedRealtime();
            if (yuvBurst.sensorTimestampsNs[slotIdx] <= 0L) {
                yuvBurst.sensorTimestampsNs[slotIdx] = ts;
            }
            yuvBurst.frames[slotIdx] = yuvBurst.isMaxResCrop
                    ? YuvProcessor.YuvFrameSnapshot.fromImageCenterCropFast(
                            img, yuvBurst.sensorCropZoom, yuvBurst.plannedExpNs[slotIdx], yuvBurst.plannedIso[slotIdx], true)
                    : YuvProcessor.YuvFrameSnapshot.fromImageFast(
                            img, yuvBurst.plannedExpNs[slotIdx], yuvBurst.plannedIso[slotIdx], true);
            yuvBurst.receivedYuvCount++;
            tryFlushYuvBurst(yuvBurst, false);
            return;
        }

        PendingHybridBurst hybridBurst = this.activeHybridBurst;
        if (hybridBurst != null && !hybridBurst.dispatched && hybridBurst.expectedCount > 0) {
            Integer slotObj = hybridBurst.tsToSlot.get(ts);
            int slotIdx = slotObj != null ? slotObj : hybridBurst.yuvFifoNextSlot;
            while (slotIdx < hybridBurst.expectedCount && hybridBurst.yuvFrames[slotIdx] != null) {
                slotIdx++;
            }
            if (slotIdx >= hybridBurst.expectedCount) {
                img.close();
                return;
            }
            hybridBurst.yuvFifoNextSlot = Math.max(hybridBurst.yuvFifoNextSlot, slotIdx + 1);
            hybridBurst.lastImageArrivedElapsedMs = SystemClock.elapsedRealtime();
            if (hybridBurst.sensorTimestampsNs[slotIdx] <= 0L) {
                hybridBurst.sensorTimestampsNs[slotIdx] = ts;
            }
            hybridBurst.yuvFrames[slotIdx] = YuvProcessor.YuvFrameSnapshot.fromImageFast(
                    img, hybridBurst.plannedExpNs[slotIdx], hybridBurst.plannedIso[slotIdx], true);
            hybridBurst.receivedYuvCount++;
            tryFlushHybridBurst(hybridBurst, false);
            return;
        }

        if (isYuvZslStreamingActive(this.params)) {
            yuvZslRing.addLast(new YuvZslFrameHolder(img, ts, frameMeta.exposureTimeNs, frameMeta.iso));
            while (yuvZslRing.size() > 6) {
                YuvZslFrameHolder old = yuvZslRing.pollFirst();
                if (old != null && old.image != null) {
                    try { old.image.close(); } catch (Exception ignored) {}
                }
            }
            return;
        }
        img.close();
    }

    private void updateRepeatingRequest() {
        if (cameraDevice == null || captureSession == null || previewSurface == null || previewPaused) return;
        try {
            if (activeHighSpeedSession && captureSession instanceof CameraConstrainedHighSpeedCaptureSession) {
                CaptureRequest.Builder b = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                b.addTarget(previewSurface);
                if (highSpeedRecordingActive && hsPersistentSurface != null) {
                    b.addTarget(hsPersistentSurface);
                }
                applyHighSpeedSettings(b, highSpeedRecordingActive);
                List<CaptureRequest> burst = ((CameraConstrainedHighSpeedCaptureSession) captureSession)
                        .createHighSpeedRequestList(b.build());
                captureSession.setRepeatingBurst(burst, previewCallback, cameraHandler);
            } else {
                boolean rawZslStreaming = isRawZslStreamingActive(params);
                boolean yuvZslStreaming = isYuvZslStreamingActive(params);
                CaptureRequest.Builder b = createActiveRepeatingCompatibleBuilder(params, true);
                if (rawZslStreaming) {
                    b.addTarget(rawReader.getSurface());
                }
                if (yuvZslStreaming) {
                    b.addTarget(yuvBurstReader.getSurface());
                }
                if (yuvReader != null && desiredLumaMode(params) != LumaMeter.MODE_OFF) {
                    b.addTarget(yuvReader.getSurface());
                }
                applyCommonSettings(b, false);
                if (rawZslStreaming || yuvZslStreaming) {
                    selectNormalFpsRange(30, true);
                    if (activeFpsRange != null) {
                        b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, activeFpsRange);
                    }
                    b.set(CaptureRequest.CONTROL_CAPTURE_INTENT, CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW);
                    if (rawZslStreaming) {
                        b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON);
                    }
                    if (yuvZslStreaming) {
                        applyFastYuvBurstIspOverrides(b, params);
                    }
                }
                captureSession.setRepeatingRequest(b.build(), previewCallback, cameraHandler);
            }
        } catch (Exception e) {
            Log.w(TAG, "updateRepeatingRequest failed", e);
            String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            lastDiagnosticNote = "updateRepeatingRequest ex: " + err;
            if (activeHighSpeedSession) {
                lastHighSpeedError = err;
                if (highSpeedRecordingActive) {
                    highSpeedRecordingActive = false;
                    frameMeta.isHighSpeedRecording = false;
                    VideoRecorder rec = activeHsRecorder;
                    activeHsRecorder = null;
                    if (rec != null) rec.abort();
                    if (callback != null) {
                        callback.onHighSpeedRecordingError("高速錄影啟動失敗: " + err);
                    }
                } else {
                    handleHighSpeedFailure("repeating: " + err);
                }

            } else if (params.isEffectiveOisEnabled()
                    && !containsInt(supportedOisModes, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                    && !oisForceOnRejected) {
                oisForceOnRejected = true;
                updateRepeatingRequest();
            }
        }
    }

    private void applyHighSpeedSettings(CaptureRequest.Builder b, boolean forRecording) {
        StabParams p = this.params;
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
        b.set(CaptureRequest.CONTROL_AE_LOCK, aeLocked);
        Range<Integer> range = forRecording ? activeHsRecordRange : activeHsPreviewRange;
        if (range == null) range = activeFpsRange;
        if (range != null) {
            b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range);
        }

        boolean minimalMode = (highSpeedFallbackLevel == 1 || highSpeedFallbackLevel == 3);
        if (minimalMode) {
            if (containsInt(supportedAfModes, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
            }
            return;
        }

        if (containsInt(supportedVideoStabModes, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)) {
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
        }
        int hsDesiredOis = p.isEffectiveOisEnabled()
                ? CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                : CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF;
        if (containsInt(supportedOisModes, hsDesiredOis)) {
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, hsDesiredOis);
        }
        int hsDesiredEdge = (p.edgeMode == StabParams.EDGE_OFF && containsInt(supportedEdgeModes, CaptureRequest.EDGE_MODE_OFF))
                ? CaptureRequest.EDGE_MODE_OFF
                : CaptureRequest.EDGE_MODE_FAST;
        if (containsInt(supportedEdgeModes, hsDesiredEdge)) {
            b.set(CaptureRequest.EDGE_MODE, hsDesiredEdge);
        }
        if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_FAST)) {
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST);
        } else if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_OFF)) {
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF);
        }

        if (Build.VERSION.SDK_INT >= 30 && activeZoomRange != null) {
            float targetZoom = p.currentTargetZoomRatio();
            float clampedZoom = StabMath.clamp(targetZoom, activeZoomRange.getLower(), activeZoomRange.getUpper());
            if (Math.abs(clampedZoom - 1.0f) > 0.01f) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, clampedZoom);
            }
        }
        if (aeCompRange != null && aeCompStep != null && aeCompStep.floatValue() > 0f
                && !p.evAuto && !p.isFullManualExposure() && Math.abs(p.evBias) > 0.05f) {
            int steps = Math.round(p.effectiveEvBias() / aeCompStep.floatValue());
            steps = Math.max(aeCompRange.getLower(), Math.min(aeCompRange.getUpper(), steps));
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, steps);
        }
        if (tapMeterActive && tapAeRegions != null && maxAeRegions > 0) {
            b.set(CaptureRequest.CONTROL_AE_REGIONS, tapAeRegions);
        } else if (p.birdTrackEnabled && birdAeActive && birdAeRegions != null && maxAeRegions > 0) {
            b.set(CaptureRequest.CONTROL_AE_REGIONS, birdAeRegions);
        }
        if (p.manualFocus && frameMeta.minFocusDistance > 0f) {
            if (containsInt(supportedAfModes, CaptureRequest.CONTROL_AF_MODE_OFF)) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
            }
            float dist = StabMath.clamp(p.focusDist, 0f, frameMeta.minFocusDistance);
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, dist);
        } else if (afLocked || tapFocusActive) {
            if (containsInt(supportedAfModes, CaptureRequest.CONTROL_AF_MODE_AUTO)) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            }
            if (tapAfRegions != null && maxAfRegions > 0) {
                b.set(CaptureRequest.CONTROL_AF_REGIONS, tapAfRegions);
            }
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
        } else if (containsInt(supportedAfModes, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
            if (p.birdTrackEnabled && birdAfActive && birdAfRegions != null && maxAfRegions > 0) {
                b.set(CaptureRequest.CONTROL_AF_REGIONS, birdAfRegions);
            }
        }
    }

    private void applyCommonSettings(CaptureRequest.Builder b, boolean forStill) {
        StabParams p = this.params;

        boolean maxResStill = forStill && ((selectedPhotoIsMaxRes && p.photoStackMode == StabParams.STACK_SINGLE)
                || selectedRawBurstIsMaxRes || selectedYuvBurstIsMaxRes);
        boolean useShaderZoom = !forStill && selectedVideoIsMaxRes;
        if (!forStill) {
            frameMeta.shaderExtraZoom = useShaderZoom ? Math.max(1.0f, p.currentSensorCropZoom()) : 1.0f;
            if (selectedVideoIsMaxRes && Build.VERSION.SDK_INT >= 31) {
                b.set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION);
            }
        }

        // Zoom ratio (clamped safely to hardware range; falls back to logical zoom if physical open failed)
        if (Build.VERSION.SDK_INT >= 30 && activeZoomRange != null) {
            if (maxResStill || (!forStill && selectedVideoIsMaxRes)) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f);
            } else {
                float targetZoom = fallbackLogicalForActiveSlot
                        ? p.currentLogicalZoomRatio()
                        : p.currentTargetZoomRatio();
                float clampedZoom = StabMath.clamp(targetZoom, activeZoomRange.getLower(), activeZoomRange.getUpper());
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, clampedZoom);
            }
        }

        // FPS range
        if (activeHighSpeedSession) {
            if (activeFpsRange != null) {
                b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, activeFpsRange);
            }
        } else {
            int desiredSessionFps = p.effectiveSessionTargetFps();
            selectNormalFpsRange(desiredSessionFps, p.captureMode == StabParams.MODE_PHOTO);
            if (activeFpsRange != null && (!forStill || p.isIszZoomSlot())) {
                b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, activeFpsRange);
            }
        }

        // Video stabilization (0=OFF, 1=ON, 2=PREVIEW_STABILIZATION) — video mode only to avoid HAL photo crop
        int desiredVideoStab = CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF;
        if (p.shouldApplyHardwareVideoStab(forStill)) {
            if (p.videoStabMode == StabParams.VSTAB_PREVIEW) {
                if (Build.VERSION.SDK_INT >= 33
                        && containsInt(supportedVideoStabModes, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION)) {
                    desiredVideoStab = CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION;
                } else if (containsInt(supportedVideoStabModes, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)) {
                    desiredVideoStab = CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON;
                }
            } else if (p.videoStabMode == StabParams.VSTAB_ON) {
                desiredVideoStab = CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON;
            }
        }
        if (containsInt(supportedVideoStabModes, desiredVideoStab)) {
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, desiredVideoStab);
        }

        // OIS (allow user override test even when HAL advertises only [0])
        int desiredOis = p.isEffectiveOisEnabled()
                ? CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                : CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF;
        if (containsInt(supportedOisModes, desiredOis)) {
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, desiredOis);
        } else if (p.isEffectiveOisEnabled() && !oisForceOnRejected) {
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON);
        }

        // Edge (Sharpening) & Noise Reduction: apply user preferences ONLY in Video or single-frame Photo
        if (shouldApplyUserNrAndEdge(p)) {
            int desiredEdge = mapEdgeMode(p.edgeMode);
            if (desiredEdge >= 0 && containsInt(supportedEdgeModes, desiredEdge)) {
                b.set(CaptureRequest.EDGE_MODE, desiredEdge);
            }
            int desiredNr = mapNrMode(p.nrMode);
            if (desiredNr >= 0 && containsInt(supportedNrModes, desiredNr)) {
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, desiredNr);
            }
        } else {
            if (containsInt(supportedEdgeModes, CaptureRequest.EDGE_MODE_OFF)) {
                b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF);
            } else if (containsInt(supportedEdgeModes, CaptureRequest.EDGE_MODE_FAST)) {
                b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST);
            }
            if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)) {
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL);
            } else if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_FAST)) {
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST);
            } else if (containsInt(supportedNrModes, CaptureRequest.NOISE_REDUCTION_MODE_OFF)) {
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF);
            }
        }

        // Tonemap mode (keep fast; HLG10 handled by dynamic range profile)
        if (containsInt(supportedTonemapModes, CameraMetadata.TONEMAP_MODE_FAST)) {
            b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_FAST);
        }

        // Exposure (3-axis Auto / Manual ISO / Manual Shutter / EV / AE-L Lock)
        if (p.usesManualSensorExposure() && frameMeta.hasManualSensor) {
            int[] isoArr = new int[1];
            long[] expArr = new long[1];
            resolveEffectiveBaseExposure(p, isoArr, expArr);
            long expNs = clampLong(expArr[0], activeExpRange.getLower(), activeExpRange.getUpper());
            int iso = Math.max(activeIsoRange.getLower(), Math.min(activeIsoRange.getUpper(), isoArr[0]));
            long minFrameDur = Math.max(expNs, 1_000_000_000L / Math.max(1, actualTargetFps));
            long frameDur = clampLong(minFrameDur, expNs, Math.max(expNs, maxFrameDurationNs));
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs);
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, frameDur);
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso);
        } else if (aeLocked
                && (aeLockUsedManualEvShift || Math.abs(p.effectiveEvBias() - aeLockBaseEv) > 0.05f)
                && frameMeta.hasManualSensor
                && activeIsoRange != null && activeExpRange != null
                && aeLockBaseIso > 0
                && aeLockBaseExpNs > 0L) {
            aeLockUsedManualEvShift = true;
            int[] isoArr = new int[1];
            long[] expArr = new long[1];
            long maxAutoSh = (p.captureMode == StabParams.MODE_VIDEO)
                    ? (1_000_000_000L / Math.max(24, Math.min(60, actualTargetFps)))
                    : 100_000_000L;
            StabMath.computeEvShiftedExposure(
                    aeLockBaseIso, aeLockBaseExpNs, p.effectiveEvBias() - aeLockBaseEv,
                    activeIsoRange.getLower(), activeIsoRange.getUpper(),
                    activeExpRange.getLower(), activeExpRange.getUpper(),
                    maxAutoSh, isoArr, expArr);
            long minFrameDur = Math.max(expArr[0], 1_000_000_000L / Math.max(1, actualTargetFps));
            long frameDur = clampLong(minFrameDur, expArr[0], Math.max(expArr[0], maxFrameDurationNs));
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF);
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, expArr[0]);
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, frameDur);
            b.set(CaptureRequest.SENSOR_SENSITIVITY, isoArr[0]);
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            b.set(CaptureRequest.CONTROL_AE_LOCK, aeLocked);
            float biasEv = (p.evAuto && p.captureMode == StabParams.MODE_PHOTO)
                    ? lumaMeter.getAutoHighlightEv()
                    : p.effectiveEvBias();
            if (aeCompRange != null && aeCompStep != null && aeCompStep.floatValue() > 0f) {
                int steps = Math.round(biasEv / aeCompStep.floatValue());
                steps = Math.max(aeCompRange.getLower(), Math.min(aeCompRange.getUpper(), steps));
                b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, steps);
            }
            if (tapMeterActive && tapAeRegions != null && maxAeRegions > 0) {
                b.set(CaptureRequest.CONTROL_AE_REGIONS, tapAeRegions);
            } else if (p.birdTrackEnabled && birdAeActive && birdAeRegions != null && maxAeRegions > 0) {
                b.set(CaptureRequest.CONTROL_AE_REGIONS, birdAeRegions);
            }
        }

        // Focus (independent AF-L lock + C-AF)
        if (p.manualFocus && frameMeta.minFocusDistance > 0f) {
            if (containsInt(supportedAfModes, CaptureRequest.CONTROL_AF_MODE_OFF)) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF);
            }
            float dist = StabMath.clamp(p.focusDist, 0f, frameMeta.minFocusDistance);
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, dist);
        } else if (afLocked || tapFocusActive) {
            if (containsInt(supportedAfModes, CaptureRequest.CONTROL_AF_MODE_AUTO)) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            }
            if (tapAfRegions != null && maxAfRegions > 0) {
                b.set(CaptureRequest.CONTROL_AF_REGIONS, tapAfRegions);
            }
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
        } else {
            int desiredAf = (p.captureMode == StabParams.MODE_VIDEO)
                    ? CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                    : CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE;
            if (containsInt(supportedAfModes, desiredAf)) {
                b.set(CaptureRequest.CONTROL_AF_MODE, desiredAf);
            } else if (containsInt(supportedAfModes, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            } else if (containsInt(supportedAfModes, CaptureRequest.CONTROL_AF_MODE_AUTO)) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            }
            if (p.birdTrackEnabled && birdAfActive && birdAfRegions != null && maxAfRegions > 0) {
                b.set(CaptureRequest.CONTROL_AF_REGIONS, birdAfRegions);
            }
        }
    }

    private void selectNormalFpsRange(int targetFps, boolean preferVariable) {
        actualTargetFps = 30;
        activeFpsRange = null;
        if (currentChars == null) return;
        Range<Integer>[] ranges = currentChars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null || ranges.length == 0) return;

        int[] lowers = new int[ranges.length];
        int[] uppers = new int[ranges.length];
        for (int i = 0; i < ranges.length; i++) {
            lowers[i] = ranges[i].getLower();
            uppers[i] = ranges[i].getUpper();
        }
        int idx = StabMath.pickFpsRangeIndex(lowers, uppers, targetFps, preferVariable);
        if (idx >= 0 && idx < ranges.length) {
            activeFpsRange = ranges[idx];
            actualTargetFps = ranges[idx].getUpper();
        }
    }

    private static Range<Integer> pickHighSpeedPreviewRange(Range<Integer>[] ranges, int fps) {
        if (ranges == null || ranges.length == 0) return new Range<>(60, fps);
        for (Range<Integer> r : ranges) {
            if (r.getLower() == 60 && r.getUpper() == fps) return r;
        }
        for (Range<Integer> r : ranges) {
            if (r.getLower() == 30 && r.getUpper() == fps) return r;
        }
        for (Range<Integer> r : ranges) {
            if (r.getLower() < r.getUpper() && r.getUpper() == fps) return r;
        }
        return pickHighSpeedRecordRange(ranges, fps);
    }

    private static Range<Integer> pickHighSpeedRecordRange(Range<Integer>[] ranges, int fps) {
        if (ranges == null || ranges.length == 0) return new Range<>(fps, fps);
        for (Range<Integer> r : ranges) {
            if (r.getLower() == fps && r.getUpper() == fps) return r;
        }
        for (Range<Integer> r : ranges) {
            if (r.getUpper() == fps) return r;
        }
        return ranges[0];
    }

    private final CameraCaptureSession.CaptureCallback previewCallback = new CameraCaptureSession.CaptureCallback() {
        @Override
        public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {
            if (activeHighSpeedSession && (++hsMetaCounter & 7) != 0) {
                return;
            }
            Long exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            if (exp != null && exp > 0) frameMeta.exposureTimeNs = exp;

            Long skew = result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW);
            if (skew != null && skew >= 0) frameMeta.rollingShutterSkewNs = skew;

            Integer iso = result.get(CaptureResult.SENSOR_SENSITIVITY);
            if (iso != null && iso > 0) frameMeta.iso = iso;

            Float fl = result.get(CaptureResult.LENS_FOCAL_LENGTH);
            if (fl != null) frameMeta.focalLengthMm = fl;

            Float ap = result.get(CaptureResult.LENS_APERTURE);
            if (ap != null && ap > 0f) frameMeta.aperture = ap;

            Float fDist = result.get(CaptureResult.LENS_FOCUS_DISTANCE);
            if (fDist != null && fDist >= 0f) frameMeta.focusDistance = fDist;

            Integer afSt = result.get(CaptureResult.CONTROL_AF_STATE);
            if (afSt != null) frameMeta.afState = afSt;

            Long fd = result.get(CaptureResult.SENSOR_FRAME_DURATION);
            if (fd != null && fd > 0) frameMeta.frameDurationNs = fd;

            Integer edge = result.get(CaptureResult.EDGE_MODE);
            if (edge != null) frameMeta.activeEdgeMode = edge;

            Integer nr = result.get(CaptureResult.NOISE_REDUCTION_MODE);
            if (nr != null) frameMeta.activeNrMode = nr;

            Integer ois = result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE);
            if (ois != null) frameMeta.activeOisMode = ois;

            Integer vstab = result.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE);
            if (vstab != null) frameMeta.activeVideoStabMode = vstab;

            if (Build.VERSION.SDK_INT >= 30) {
                Float zr = result.get(CaptureResult.CONTROL_ZOOM_RATIO);
                if (zr != null) frameMeta.zoomRatio = zr;
            }
            if (Build.VERSION.SDK_INT >= 29) {
                String physId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
                if (physId != null) frameMeta.activePhysicalId = physId;
            }

            Integer aeMode = result.get(CaptureResult.CONTROL_AE_MODE);
            if (aeMode != null && aeMode != CaptureResult.CONTROL_AE_MODE_OFF) {
                if (iso != null && iso > 0) frameMeta.lastAeIso = iso;
                if (exp != null && exp > 0) frameMeta.lastAeExposureNs = exp;
            }

            if (isRawZslStreamingActive(CameraController.this.params)
                    || isYuvZslStreamingActive(CameraController.this.params)) {
                Long resTs = result.get(CaptureResult.SENSOR_TIMESTAMP);
                if (resTs != null && resTs > 0L) {
                    recentRawResults.put(resTs, result);
                    while (recentRawResults.size() > 16) {
                        Long oldest = recentRawResults.keySet().iterator().next();
                        recentRawResults.remove(oldest);
                    }
                }
            }

            maybeReportLensStatus(frameMeta.focalLengthMm, frameMeta.zoomRatio, frameMeta.activePhysicalId);
        }
    };

    private String formatCaptureCameraId(TotalCaptureResult res) {
        String phys = "";
        if (Build.VERSION.SDK_INT >= 29 && res != null) {
            try {
                String pId = res.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID);
                if (pId != null && !pId.isEmpty()) phys = pId;
            } catch (Exception ignored) {
            }
        }
        if (phys.isEmpty() && frameMeta.activePhysicalId != null && !frameMeta.activePhysicalId.isEmpty()) {
            phys = frameMeta.activePhysicalId;
        }
        if (!phys.isEmpty() && !phys.equals(openCameraId)) {
            return openCameraId + "/" + phys;
        }
        return openCameraId;
    }

    static float computeEquivFocalMm(CameraCharacteristics c, float fallbackMm) {
        if (c == null) return fallbackMm;
        try {
            float[] focals = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            android.util.SizeF phys = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            if (focals != null && focals.length > 0 && phys != null) {
                double diag = Math.hypot(phys.getWidth(), phys.getHeight());
                if (diag > 0.1) {
                    return (float) (focals[0] * (43.2666 / diag));
                }
            }
        } catch (Exception ignored) {
        }
        return fallbackMm;
    }

    private void closeReadersAndSessionOnly() {
        highSpeedRecordingActive = false;
        activeMainHasOis = false;
        selectedVideoIsMaxRes = false;
        if (activeHsRecorder != null) {
            activeHsRecorder.abort();
            activeHsRecorder = null;
        }
        if (captureSession != null) {
            try { captureSession.stopRepeating(); } catch (Exception ignored) {}
            try { captureSession.close(); } catch (Exception ignored) {}
            captureSession = null;
        }
        activeHighSpeedSession = false;
        frameMeta.isHighSpeedActive = false;
        frameMeta.isHighSpeedRecording = false;
        frameMeta.shaderExtraZoom = 1.0f;
        activeHsSize = null;
        activeHsPreviewRange = null;
        activeHsRecordRange = null;
        if (previewSurface != null) {
            previewSurface.release();
            previewSurface = null;
        }
        if (yuvReader != null) {
            yuvReader.close();
            yuvReader = null;
        }
        if (yuvBurstReader != null) {
            yuvBurstReader.close();
            yuvBurstReader = null;
        }
        if (jpegReader != null) {
            jpegReader.close();
            jpegReader = null;
        }
        clearRawZslRing();
        clearYuvZslRing();
        recentRawResults.clear();
        cancelSmartZslWarmLocked(false);
        boolean hadActiveBurst = false;
        if (activeRawBurst != null) {
            if (activeRawBurst.dngImage != null) {
                activeRawBurst.dngImage.close();
                activeRawBurst.dngImage = null;
            }
            activeRawBurst.dispatched = true;
            activeRawBurst = null;
            hadActiveBurst = true;
        }
        if (activeYuvBurst != null) {
            activeYuvBurst.dispatched = true;
            activeYuvBurst = null;
            hadActiveBurst = true;
        }
        if (activeHybridBurst != null) {
            if (activeHybridBurst.dngImage != null) {
                activeHybridBurst.dngImage.close();
                activeHybridBurst.dngImage = null;
            }
            activeHybridBurst.dispatched = true;
            activeHybridBurst = null;
            hadActiveBurst = true;
        }
        if (hadActiveBurst) {
            notifyCaptureBusy(false);
        }
        if (rawReader != null) {
            rawReader.close();
            rawReader = null;
        }
        if (hsPersistentSurface != null) {
            hsPersistentSurface.release();
            hsPersistentSurface = null;
        }
    }

    private void closeCameraInternal() {
        previewPaused = false;
        pendingRecreateSessionOnResume = false;
        pendingReopenOnResume = false;
        closeReadersAndSessionOnly();
        for (PendingShot ps : shotsById.values()) {
            if (ps.rawImage != null) {
                ps.rawImage.close();
                ps.rawImage = null;
            }
        }
        shotsById.clear();
        shotsByTimestamp.clear();
        if (cameraDevice != null) {
            isClosingCamera = true;
            CameraDevice devToClose = cameraDevice;
            cameraDevice = null;
            openCameraId = "";
            if (cameraHandler != null) {
                cameraHandler.removeCallbacks(closeTimeoutRunnable);
                cameraHandler.postDelayed(closeTimeoutRunnable, 500L);
            }
            try {
                devToClose.close();
            } catch (Exception ignored) {
                isClosingCamera = false;
                if (cameraHandler != null) cameraHandler.removeCallbacks(closeTimeoutRunnable);
            }
        } else {
            openCameraId = "";
        }
    }

    private static Size choosePhotoPreviewSize(StreamConfigurationMap map, Size[] sizes, boolean lowPower720p) {
        if (sizes == null || sizes.length == 0) return new Size(1440, 1080);
        int[] widths = new int[sizes.length];
        int[] heights = new int[sizes.length];
        long[] minDurs = new long[sizes.length];
        for (int i = 0; i < sizes.length; i++) {
            widths[i] = sizes[i].getWidth();
            heights[i] = sizes[i].getHeight();
            minDurs[i] = map != null ? map.getOutputMinFrameDuration(SurfaceTexture.class, sizes[i]) : 0L;
        }
        int idx = pickPhotoPreviewSizeIndex(widths, heights, minDurs, lowPower720p);
        return (idx >= 0 && idx < sizes.length) ? sizes[idx] : sizes[0];
    }

    static int pickPhotoPreviewSizeIndex(
            int[] widths,
            int[] heights,
            long[] minDursNs,
            boolean lowPower720p) {
        if (widths == null || heights == null || widths.length == 0 || widths.length != heights.length) {
            return -1;
        }
        if (lowPower720p) {
            int best43Fps60 = -1;
            long best43Fps60Area = -1L;
            int best43Le960x720 = -1;
            long best43Le960x720Area = -1L;
            int bestAnyFps60 = -1;
            long bestAnyFps60Area = -1L;
            int bestAnyLe1280x720 = -1;
            long bestAnyLe1280x720Area = -1L;
            int smallestGe640x480 = -1;
            long smallestGe640x480Area = Long.MAX_VALUE;
            for (int i = 0; i < widths.length; i++) {
                int w = widths[i];
                int h = heights[i];
                if (w <= 0 || h <= 0) continue;
                long area = (long) w * h;
                long minDur = (minDursNs != null && i < minDursNs.length) ? minDursNs[i] : 0L;
                float ratio = (float) w / (float) h;
                if (w >= 640 && h >= 480) {
                    if (Math.abs(ratio - (4f / 3f)) < 0.03f && w <= 960 && h <= 720) {
                        if (minDur <= 17_500_000L && area > best43Fps60Area) {
                            best43Fps60 = i;
                            best43Fps60Area = area;
                        }
                        if (area > best43Le960x720Area) {
                            best43Le960x720 = i;
                            best43Le960x720Area = area;
                        }
                    }
                    if (w <= 1280 && h <= 720) {
                        if (minDur <= 17_500_000L && area > bestAnyFps60Area) {
                            bestAnyFps60 = i;
                            bestAnyFps60Area = area;
                        }
                        if (area > bestAnyLe1280x720Area) {
                            bestAnyLe1280x720 = i;
                            bestAnyLe1280x720Area = area;
                        }
                    }
                    if (area < smallestGe640x480Area) {
                        smallestGe640x480 = i;
                        smallestGe640x480Area = area;
                    }
                }
            }
            if (best43Fps60 >= 0) return best43Fps60;
            if (best43Le960x720 >= 0) return best43Le960x720;
            if (bestAnyFps60 >= 0) return bestAnyFps60;
            if (bestAnyLe1280x720 >= 0) return bestAnyLe1280x720;
            if (smallestGe640x480 >= 0) return smallestGe640x480;
        }

        int best43Fps60 = -1;
        long best43Fps60Area = -1L;
        int best43Le1920 = -1;
        long best43Le1920Area = -1L;
        int smallest43Gt1920 = -1;
        long smallest43Gt1920Area = Long.MAX_VALUE;
        int best169 = -1;
        long best169Area = -1L;
        for (int i = 0; i < widths.length; i++) {
            int w = widths[i];
            int h = heights[i];
            if (w <= 0 || h <= 0) continue;
            long area = (long) w * h;
            long minDur = (minDursNs != null && i < minDursNs.length) ? minDursNs[i] : 0L;
            float ratio = (float) w / (float) h;
            if (Math.abs(ratio - (4f / 3f)) < 0.03f) {
                if (w <= 1920 && h <= 1440) {
                    if (minDur <= 17_500_000L && area > best43Fps60Area) {
                        best43Fps60 = i;
                        best43Fps60Area = area;
                    }
                    if (area > best43Le1920Area) {
                        best43Le1920 = i;
                        best43Le1920Area = area;
                    }
                } else if (area < smallest43Gt1920Area) {
                    smallest43Gt1920 = i;
                    smallest43Gt1920Area = area;
                }
            } else if (w <= 1920 && h <= 1080 && area > best169Area) {
                best169 = i;
                best169Area = area;
            }
        }
        if (best43Fps60 >= 0) return best43Fps60;
        if (best43Le1920 >= 0) return best43Le1920;
        if (smallest43Gt1920 >= 0) return smallest43Gt1920;
        if (best169 >= 0) return best169;
        return 0;
    }

    static int pickNativeSensorVideoSizeIndex(
            int[] widths,
            int[] heights,
            long[] minDursNs,
            long maxAllowedDurNs,
            int nativeW,
            int nativeH) {
        if (widths == null || heights == null || widths.length == 0 || widths.length != heights.length) {
            return -1;
        }
        if (nativeW > 0 && nativeH > 0) {
            for (int i = 0; i < widths.length; i++) {
                long d = (minDursNs != null && i < minDursNs.length) ? minDursNs[i] : 0L;
                if (d > 0L && d > maxAllowedDurNs) continue;
                if (widths[i] == nativeW && heights[i] == nativeH) {
                    return i;
                }
            }
        }
        int bestIdx = -1;
        long bestArea = 0L;
        for (int i = 0; i < widths.length; i++) {
            long d = (minDursNs != null && i < minDursNs.length) ? minDursNs[i] : 0L;
            if (d > 0L && d > maxAllowedDurNs) continue;
            int w = widths[i];
            int h = heights[i];
            if (w >= 4000 && w <= 4096 && h >= 3000 && h <= 3072) {
                long area = (long) w * h;
                if (area > bestArea) {
                    bestArea = area;
                    bestIdx = i;
                }
            }
        }
        return bestIdx;
    }

    private Size chooseVideoPreviewSize(StreamConfigurationMap map, Size[] sizes, StabParams p, boolean force1080Fallback) {
        selectedVideoIsMaxRes = false;
        if (sizes == null || sizes.length == 0) return new Size(1920, 1080);
        if (force1080Fallback) {
            for (Size s : sizes) {
                if (s.getWidth() == 1920 && s.getHeight() == 1080) return s;
            }
        }
        int targetFps = Math.min(60, Math.max(24, p.effectiveSessionTargetFps()));
        long maxAllowedDurNs = (long) (1_000_000_000.0 / (targetFps - 1.5));

        int desiredMinH;
        if (p.videoOversample == StabParams.VSAMPLE_8K_16_9) {
            desiredMinH = 4320;
        } else if (p.videoRes == StabParams.VRES_4K || p.videoOversample == StabParams.VSAMPLE_4K_16_9) {
            desiredMinH = 2160;
        } else {
            desiredMinH = 1080;
        }
        if (p.isIszZoomSlot()) {
            desiredMinH = Math.max(desiredMinH, 2160);
        }

        boolean tryMaxResIszVideo = Build.VERSION.SDK_INT >= 31
                && p.isIszZoomSlot()
                && p.currentAccessMode() == StabParams.ACCESS_PHYSICAL_ID
                && targetFps <= 30
                && sessionFallbackLevel == 0
                && maxResStSizes != null && maxResStSizes.length > 0;

        boolean has8k = false;
        if (p.videoOversample == StabParams.VSAMPLE_8K_16_9) {
            for (Size s : sizes) {
                long d = map != null ? map.getOutputMinFrameDuration(SurfaceTexture.class, s) : 0L;
                if ((d <= 0L || d <= maxAllowedDurNs) && (s.getWidth() >= 7680 || s.getHeight() >= 4320)) {
                    has8k = true;
                    break;
                }
            }
        }

        // Force full 4:3 sensor readout (4096x3072 on 3X/10X/0.6X, 4080x3064 on 1X) at <=30fps for ISZ video
        // (prevents CamX falling into 4096x2304 16:9 2x2 binned mode) and for 8K oversample fallback (12.6MP -> 4K).
        boolean wantFullSensor43Video = sessionFallbackLevel <= 1
                && targetFps <= 30
                && !tryMaxResIszVideo
                && (p.isIszZoomSlot() || (p.videoOversample == StabParams.VSAMPLE_8K_16_9 && !has8k));
        if (wantFullSensor43Video) {
            int[] nativeWh = new int[2];
            resolveTargetLensNativeArraySize(p, nativeWh);
            int[] ws = new int[sizes.length];
            int[] hs = new int[sizes.length];
            long[] durs = new long[sizes.length];
            for (int i = 0; i < sizes.length; i++) {
                ws[i] = sizes[i].getWidth();
                hs[i] = sizes[i].getHeight();
                durs[i] = map != null ? map.getOutputMinFrameDuration(SurfaceTexture.class, sizes[i]) : 0L;
            }
            int natIdx = pickNativeSensorVideoSizeIndex(ws, hs, durs, maxAllowedDurNs, nativeWh[0], nativeWh[1]);
            if (natIdx >= 0 && natIdx < sizes.length) {
                return sizes[natIdx];
            }
        }

        int maxW = (p.videoOversample == StabParams.VSAMPLE_8K_16_9 || tryMaxResIszVideo)
                ? 8192 : Math.max(4096, p.isIszZoomSlot() ? 4096 : 4096);
        int maxH = (p.videoOversample == StabParams.VSAMPLE_8K_16_9 || tryMaxResIszVideo)
                ? 6144 : Math.max(3072, p.isIszZoomSlot() ? 3072 : 3072);
        float targetAspect = p.currentLongOverShortAspect();
        boolean wantFull43 = (Math.abs(targetAspect - 4f / 3f) < 0.05f || Math.abs(targetAspect - 1.0f) < 0.05f);

        StreamConfigurationMap maxMap = null;
        Size[] searchSizes = sizes;
        if ((p.videoOversample == StabParams.VSAMPLE_8K_16_9 || tryMaxResIszVideo)
                && Build.VERSION.SDK_INT >= 31 && currentChars != null) {
            if (!has8k || tryMaxResIszVideo) {
                maxMap = currentChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION);
                if (maxMap != null) {
                    Size[] maxSt = maxMap.getOutputSizes(SurfaceTexture.class);
                    if (maxSt != null && maxSt.length > 0) {
                        List<Size> merged = new ArrayList<>(Arrays.asList(sizes));
                        merged.addAll(Arrays.asList(maxSt));
                        searchSizes = merged.toArray(new Size[0]);
                    }
                }
            }
        }

        Size bestMatch = null;
        int bestMatchIdx = -1;
        Size bestAspectMatch = null;
        int bestAspectIdx = -1;
        Size bestSupported = null;
        int bestSupportedIdx = -1;
        for (int i = 0; i < searchSizes.length; i++) {
            Size s = searchSizes[i];
            StreamConfigurationMap srcMap = (i < sizes.length) ? map : maxMap;
            long minDur = srcMap != null ? srcMap.getOutputMinFrameDuration(SurfaceTexture.class, s) : 0L;
            if (minDur > 0 && minDur > maxAllowedDurNs) continue;

            int w = s.getWidth();
            int h = s.getHeight();
            if (w > maxW || h > maxH) continue;

            if (bestSupported == null || (long) w * h > (long) bestSupported.getWidth() * bestSupported.getHeight()) {
                bestSupported = s;
                bestSupportedIdx = i;
            }

            float ratio = (float) w / (float) h;
            boolean aspectOk = wantFull43
                    ? Math.abs(ratio - (4f / 3f)) < 0.04f
                    : (Math.abs(ratio - targetAspect) < 0.08f || Math.abs(ratio - (16f / 9f)) < 0.04f);
            if (!aspectOk) continue;

            if (bestAspectMatch == null || (long) w * h > (long) bestAspectMatch.getWidth() * bestAspectMatch.getHeight()) {
                bestAspectMatch = s;
                bestAspectIdx = i;
            }

            if (h >= desiredMinH || (desiredMinH >= 4320 && w >= 7680) || (desiredMinH == 2160 && w >= 3840)) {
                if (bestMatch == null) {
                    bestMatch = s;
                    bestMatchIdx = i;
                } else {
                    boolean currExact = Math.abs(ratio - targetAspect) < 0.04f;
                    boolean prevExact = Math.abs(((float) bestMatch.getWidth() / bestMatch.getHeight()) - targetAspect) < 0.04f;
                    if (currExact && !prevExact) {
                        bestMatch = s;
                        bestMatchIdx = i;
                    } else if (currExact == prevExact && (long) w * h < (long) bestMatch.getWidth() * bestMatch.getHeight()) {
                        bestMatch = s;
                        bestMatchIdx = i;
                    }
                }
            }
        }
        Size chosen;
        int chosenIdx;
        if (bestMatch != null) {
            chosen = bestMatch;
            chosenIdx = bestMatchIdx;
        } else if (bestAspectMatch != null) {
            chosen = bestAspectMatch;
            chosenIdx = bestAspectIdx;
        } else if (bestSupported != null) {
            chosen = bestSupported;
            chosenIdx = bestSupportedIdx;
        } else {
            chosen = sizes[0];
            chosenIdx = 0;
        }
        if (chosenIdx >= sizes.length) {
            selectedVideoIsMaxRes = true;
        }
        return chosen;
    }

    private static Size chooseYuvSize(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return new Size(640, 360);
        Size best169 = null;
        int bestDiff169 = Integer.MAX_VALUE;
        Size bestAny = sizes[0];
        int bestDiffAny = Integer.MAX_VALUE;
        for (Size s : sizes) {
            int w = s.getWidth();
            int h = s.getHeight();
            int diff = Math.abs(w - 640);
            float ratio = (float) w / (float) h;
            if (Math.abs(ratio - (16f / 9f)) < 0.03f && diff < bestDiff169) {
                bestDiff169 = diff;
                best169 = s;
            }
            if (diff < bestDiffAny) {
                bestDiffAny = diff;
                bestAny = s;
            }
        }
        return best169 != null ? best169 : bestAny;
    }

    private void resolveTargetLensNativeArraySize(StabParams p, int[] outWh) {
        outWh[0] = 0;
        outWh[1] = 0;
        if (p == null || cameraManager == null) return;
        String physId = p.currentPhysicalId();
        if (physId.isEmpty()) return;
        try {
            CameraCharacteristics pc = cameraManager.getCameraCharacteristics(physId);
            Rect arr = pc.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            if (arr != null && arr.width() > 0 && arr.height() > 0) {
                outWh[0] = arr.width();
                outWh[1] = arr.height();
            }
        } catch (Exception ignored) {
        }
    }

    private Size resolvePreferredYuvBurstSize(StreamConfigurationMap map, StabParams p) {
        Size[] yuvSizes = (map != null) ? map.getOutputSizes(ImageFormat.YUV_420_888) : null;
        if (yuvSizes == null || yuvSizes.length == 0) {
            return fullYuvSize;
        }
        int[] nativeWh = new int[2];
        resolveTargetLensNativeArraySize(p, nativeWh);
        int[] ws = new int[yuvSizes.length];
        int[] hs = new int[yuvSizes.length];
        for (int i = 0; i < yuvSizes.length; i++) {
            ws[i] = yuvSizes[i].getWidth();
            hs[i] = yuvSizes[i].getHeight();
        }
        int rawW = (rawSize != null) ? rawSize.getWidth() : 0;
        int rawH = (rawSize != null) ? rawSize.getHeight() : 0;
        int idx = pickBestStillSizeIndex(ws, hs, nativeWh[0], nativeWh[1], rawW, rawH);
        return (idx >= 0 && idx < yuvSizes.length) ? yuvSizes[idx] : fullYuvSize;
    }

    static int pickBestStillSizeIndex(
            int[] widths,
            int[] heights,
            int preferredW,
            int preferredH,
            int rawW,
            int rawH) {
        if (widths == null || heights == null || widths.length == 0 || widths.length != heights.length) {
            return -1;
        }
        if (preferredW > 0 && preferredH > 0) {
            for (int i = 0; i < widths.length; i++) {
                if (widths[i] == preferredW && heights[i] == preferredH) {
                    return i;
                }
            }
        }
        if (rawW > 0 && rawH > 0) {
            for (int i = 0; i < widths.length; i++) {
                if (widths[i] == rawW && heights[i] == rawH) {
                    return i;
                }
            }
        }
        int bestIdx = 0;
        long bestArea = (long) widths[0] * heights[0];
        for (int i = 1; i < widths.length; i++) {
            long area = (long) widths[i] * heights[i];
            if (area > bestArea) {
                bestArea = area;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static boolean containsLong(long[] arr, long val) {
        if (arr == null) return false;
        for (long v : arr) {
            if (v == val) return true;
        }
        return false;
    }

    private static Size chooseFullYuvSize(Size[] sizes, Size rawSize) {
        if (sizes == null || sizes.length == 0) {
            return rawSize != null ? rawSize : new Size(4096, 3072);
        }
        if (rawSize != null) {
            for (Size s : sizes) {
                if (s.getWidth() == rawSize.getWidth() && s.getHeight() == rawSize.getHeight()) {
                    return s;
                }
            }
        }
        return largestSize(sizes);
    }

    private static Size largestSize(Size[] sizes) {
        Size best = sizes[0];
        for (Size s : sizes) {
            if ((long) s.getWidth() * s.getHeight() > (long) best.getWidth() * best.getHeight()) {
                best = s;
            }
        }
        return best;
    }

    public static boolean shouldApplyUserNrAndEdge(StabParams p) {
        if (p == null) return true;
        return p.captureMode == StabParams.MODE_VIDEO
                || p.photoStackMode == StabParams.STACK_SINGLE;
    }

    static int mapEdgeMode(int mode) {
        switch (mode) {
            case StabParams.EDGE_OFF: return CaptureRequest.EDGE_MODE_OFF;
            case StabParams.EDGE_FAST: return CaptureRequest.EDGE_MODE_FAST;
            case StabParams.EDGE_HQ: return CaptureRequest.EDGE_MODE_HIGH_QUALITY;
            case StabParams.EDGE_AUTO: return -1;
            default: return CaptureRequest.EDGE_MODE_OFF;
        }
    }

    static int mapNrMode(int mode) {
        switch (mode) {
            case StabParams.NR_MINIMAL: return CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL;
            case StabParams.NR_OFF: return CaptureRequest.NOISE_REDUCTION_MODE_OFF;
            case StabParams.NR_FAST: return CaptureRequest.NOISE_REDUCTION_MODE_FAST;
            case StabParams.NR_HQ: return CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY;
            case StabParams.NR_AUTO: return -1;
            default: return CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL;
        }
    }

    private static int degreesToExifOrientation(int deg) {
        int d = ((deg % 360) + 360) % 360;
        switch (d) {
            case 90: return ExifInterface.ORIENTATION_ROTATE_90;
            case 180: return ExifInterface.ORIENTATION_ROTATE_180;
            case 270: return ExifInterface.ORIENTATION_ROTATE_270;
            default: return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    private static boolean containsInt(int[] arr, int val) {
        if (arr == null) return false;
        for (int v : arr) {
            if (v == val) return true;
        }
        return false;
    }

    private static long clampLong(long v, long min, long max) {
        return Math.max(min, Math.min(max, v));
    }

    private void postToast(String msg) {
        if (callback != null) callback.onToast(msg);
    }
}

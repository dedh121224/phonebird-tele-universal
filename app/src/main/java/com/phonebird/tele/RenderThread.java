package com.phonebird.tele;

import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.opengl.GLES20;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Message;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class RenderThread implements SurfaceTexture.OnFrameAvailableListener, Handler.Callback {
    private static final String TAG = "RenderThread";

    private static final int MSG_INIT = 1;
    private static final int MSG_SET_DISPLAY_SURFACE = 2;
    private static final int MSG_SET_DISPLAY_SIZE = 3;
    private static final int MSG_CLEAR_DISPLAY_SURFACE = 4;
    private static final int MSG_SET_STREAM_SIZE = 5;
    private static final int MSG_START_RECORDING = 6;
    private static final int MSG_STOP_RECORDING = 7;
    private static final int MSG_RELEASE = 8;
    private static final int MSG_SET_LUT = 9;
    private static final int MSG_CAPTURE_COLOR_REF = 10;
    private static final int MSG_RESET_HYBRID = 11;
    private static final int MSG_RESET_BIRD = 12;

    private static final class ColorRefRequest {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile YuvProcessor.PreviewColorRef result;
    }

    public interface Listener {
        void onSurfaceTextureReady(SurfaceTexture st);
        void onRecordingStopped(VideoRecorder.SavedVideoResult result);
        void onRecordingError(String message);
    }

    public static final class StartRecordRequest {
        public final VideoRecorder recorder;
        public final int fps;
        public final boolean isPortrait;
        public final float longOverShortAspect;
        public final int videoRes;
        public final int codec;
        public final int bitrateTier;
        public final StabParams paramsSnapshot;
        public final int recordRotDeg;

        public StartRecordRequest(
                VideoRecorder recorder,
                int fps,
                boolean isPortrait,
                float longOverShortAspect,
                int videoRes,
                int codec,
                int bitrateTier,
                StabParams paramsSnapshot) {
            this(recorder, fps, isPortrait, longOverShortAspect, videoRes, codec, bitrateTier, paramsSnapshot, -1);
        }

        public StartRecordRequest(
                VideoRecorder recorder,
                int fps,
                boolean isPortrait,
                float longOverShortAspect,
                int videoRes,
                int codec,
                int bitrateTier,
                StabParams paramsSnapshot,
                int recordRotDeg) {
            this.recorder = recorder;
            this.fps = fps;
            this.isPortrait = isPortrait;
            this.longOverShortAspect = longOverShortAspect;
            this.videoRes = videoRes;
            this.codec = codec;
            this.bitrateTier = bitrateTier;
            this.paramsSnapshot = paramsSnapshot;
            this.recordRotDeg = recordRotDeg;
        }
    }

    private final GyroStabilizer gyro;
    private final FrameMeta frameMeta;
    private final OverlayView overlayView;
    private final Listener listener;

    private HandlerThread thread;
    private Handler handler;

    private EglCore eglCore;
    private EglSurfaceBase offscreenSurface;
    private WindowSurface displaySurface;
    private WindowSurface encoderSurface;
    private TexProgram texProgram;
    private int oesTexId = 0;
    private SurfaceTexture surfaceTexture;

    private VideoRecorder activeRecorder;
    private int activeRecordRotDeg = -1;
    private CubeLut pendingLut;

    private volatile StabParams params;
    private volatile int streamW = 1920;
    private volatile int streamH = 1080;
    private volatile int viewW = 1920;
    private volatile int viewH = 1080;
    private volatile int displayRotDeg = 90;
    private volatile int captureDeviceOrientDeg = 0;

    private volatile float latestWd = 1920f;
    private volatile float latestHd = 1080f;
    private volatile float latestVpW = 1920f;
    private volatile float latestVpH = 1080f;
    private volatile float latestVpX = 0f;
    private volatile float latestVpY = 0f;
    private volatile float latestTx = 0f;
    private volatile float latestTy = 0f;

    private final int[] vpRect = new int[4];
    private final float[] texMatrix = new float[16];
    private final float[] dispCorr = new float[3];
    private final float[] dispMargins = new float[2];
    private final float[] encMargins = new float[2];
    private final float[] encTxTy = new float[2];
    private final float[] rsDispTx = new float[TexProgram.MAX_RS_STRIPS + 1];
    private final float[] rsDispTy = new float[TexProgram.MAX_RS_STRIPS + 1];
    private final float[] rsDispRoll = new float[TexProgram.MAX_RS_STRIPS + 1];
    private final float[] rsEncTx = new float[TexProgram.MAX_RS_STRIPS + 1];
    private final float[] rsEncTy = new float[TexProgram.MAX_RS_STRIPS + 1];

    private final VisualStabTracker visualTracker = new VisualStabTracker();
    private final StabMath.VisualPboSlotRing visPboRing = new StabMath.VisualPboSlotRing();
    private final float[] visTxTyConf = new float[3];
    private final float[] gyroStepPx = new float[2];
    private final float[] visResidualXY = new float[2];
    private final float[] pboGyroCorr = new float[3];
    private final float[] pboGyroMargins = new float[2];
    private ByteBuffer visThumbBuf;
    private boolean hybridActive = false;
    private long prevVisualFrameTimeNs = 0L;
    private long lastHybridTickNs = 0L;
    private long lastVisualSampleNs = 0L;
    private long lastVisualResidualTsNs = 0L;
    private int lastHybridSlotKey = Integer.MIN_VALUE;
    private int lastHybridEisMode = StabParams.EIS_OFF;
    private float hybridBlend = 0f;
    private boolean lastVisualValid = false;
    private float lastVisualConf = 0f;

    private volatile BirdTracker birdTracker;
    private volatile boolean birdPaused = false;
    private final boolean[] birdPboPending = new boolean[2];
    private final long[] birdPboCapRealtimeNs = new long[2];
    private final long[] birdPboCapUptimeMs = new long[2];
    private final float[] birdPboCapTx = new float[2];
    private final float[] birdPboCapTy = new float[2];
    private final float[] birdPboCapRollDeg = new float[2];
    private final float[] birdPboCapScaleK = new float[2];
    private final float[] birdPboCapDispVw = new float[2];
    private final float[] birdPboCapDispVh = new float[2];
    private final int[] birdPboCapSlotKey = new int[2];
    private int birdPboWriteIdx = 0;
    private long lastBirdSampleMs = 0L;
    private int lastBirdSlotKey = Integer.MIN_VALUE;
    private ByteBuffer birdThumbBuf;
    private final int[] birdEncGlRect = new int[4];
    private volatile BirdTrackCore.TrackSnapshot latestProjectedBirdSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
    private final float[] birdOverlayStep = new float[3];
    private final double[] birdOverlayDThetaScratch = new double[3];
    private final float[] birdOverlayCorrScratch = new float[3];
    private BirdTrackCore.TrackSnapshot lastOverlayBirdSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
    private int lastOverlayBirdAfState = Integer.MIN_VALUE;
    private boolean lastOverlayBirdEnabled = false;

    private volatile long lastFrameTsNs = 0L;
    private long lastDisplaySwapNs = 0L;
    private float emaFps = 0f;
    private long lastHudUpdateNs = 0L;
    private boolean displayIsCurrent = false;
    private ByteBuffer colorRefReadBuf;

    public RenderThread(
            StabParams initialParams,
            GyroStabilizer gyro,
            FrameMeta frameMeta,
            OverlayView overlayView,
            Listener listener) {
        this.params = initialParams;
        this.gyro = gyro;
        this.frameMeta = frameMeta;
        this.overlayView = overlayView;
        this.listener = listener;
    }

    public void start() {
        if (thread != null) return;
        thread = new HandlerThread("RenderThread");
        thread.start();
        handler = new Handler(thread.getLooper(), this);
        handler.sendEmptyMessage(MSG_INIT);
    }

    public void setParams(StabParams params) {
        this.params = params;
        if ((params == null || !params.eisVisualHybridEnabled || params.effectiveEisMode() == StabParams.EIS_OFF)
                && handler != null) {
            handler.removeMessages(MSG_RESET_HYBRID);
            handler.sendEmptyMessage(MSG_RESET_HYBRID);
        }
        if ((params == null || !params.birdTrackEnabled) && handler != null) {
            handler.removeMessages(MSG_RESET_BIRD);
            handler.sendEmptyMessage(MSG_RESET_BIRD);
        }
    }

    public void setBirdTracker(BirdTracker tracker) {
        this.birdTracker = tracker;
        if (tracker == null && handler != null) {
            handler.removeMessages(MSG_RESET_BIRD);
            handler.sendEmptyMessage(MSG_RESET_BIRD);
        }
    }

    public void setBirdPaused(boolean paused) {
        this.birdPaused = paused;
        if (paused && handler != null) {
            handler.removeMessages(MSG_RESET_BIRD);
            handler.sendEmptyMessage(MSG_RESET_BIRD);
        }
    }

    public void setLut(CubeLut lut) {
        this.pendingLut = lut;
        if (handler != null) {
            handler.obtainMessage(MSG_SET_LUT, lut).sendToTarget();
        }
    }

    public void setDisplayRotation(int rotDeg) {
        this.displayRotDeg = rotDeg;
    }

    public void setCaptureDeviceOrientation(int devOrientDeg) {
        this.captureDeviceOrientDeg = ((devOrientDeg % 360) + 360) % 360;
    }

    public int getCaptureDeviceOrientation() {
        return captureDeviceOrientDeg;
    }

    public long getLastFrameTimestampNs() {
        return lastFrameTsNs;
    }

    public void setStreamSize(int w, int h) {
        this.streamW = w;
        this.streamH = h;
        if (handler != null) {
            handler.obtainMessage(MSG_SET_STREAM_SIZE, w, h).sendToTarget();
        }
    }

    public void setDisplaySurface(Surface surface) {
        if (handler != null) {
            handler.obtainMessage(MSG_SET_DISPLAY_SURFACE, surface).sendToTarget();
        }
    }

    public void setDisplaySize(int w, int h) {
        this.viewW = w;
        this.viewH = h;
        if (handler != null) {
            handler.obtainMessage(MSG_SET_DISPLAY_SIZE, w, h).sendToTarget();
        }
    }

    public void clearDisplaySurfaceBlocking() {
        if (handler == null) return;
        CountDownLatch latch = new CountDownLatch(1);
        handler.obtainMessage(MSG_CLEAR_DISPLAY_SURFACE, latch).sendToTarget();
        try {
            latch.await(500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    public void startRecording(StartRecordRequest req) {
        if (handler == null) return;
        handler.obtainMessage(MSG_START_RECORDING, req).sendToTarget();
    }

    public void stopRecordingBlocking() {
        if (handler == null) return;
        CountDownLatch latch = new CountDownLatch(1);
        handler.obtainMessage(MSG_STOP_RECORDING, latch).sendToTarget();
        try {
            latch.await(2000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    public void releaseBlocking() {
        if (handler == null) return;
        CountDownLatch latch = new CountDownLatch(1);
        handler.obtainMessage(MSG_RELEASE, latch).sendToTarget();
        try {
            latch.await(1000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        if (thread != null) {
            thread.quitSafely();
            try {
                thread.join(300);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            thread = null;
            handler = null;
        }
    }

    public YuvProcessor.PreviewColorRef capturePreviewColorRef(int timeoutMs) {
        Handler h = this.handler;
        if (h == null || lastFrameTsNs == 0L) return null;
        ColorRefRequest req = new ColorRefRequest();
        h.obtainMessage(MSG_CAPTURE_COLOR_REF, req).sendToTarget();
        try {
            req.latch.await(Math.max(10, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            return null;
        }
        return req.result;
    }

    public float getLatestWd() { return latestWd; }
    public float getLatestHd() { return latestHd; }
    public float getLatestVpW() { return latestVpW; }
    public float getLatestVpH() { return latestVpH; }
    public float getLatestVpX() { return latestVpX; }
    public float getLatestVpY() { return latestVpY; }
    public float getLatestTx() { return latestTx; }
    public float getLatestTy() { return latestTy; }
    public BirdTrackCore.TrackSnapshot getLatestProjectedBirdSnapshot() { return latestProjectedBirdSnapshot; }

    public int getEffectivePreviewRot() {
        StabParams p = this.params;
        return p.previewRotOverride >= 0 ? p.previewRotOverride : displayRotDeg;
    }

    @Override
    public boolean handleMessage(Message msg) {
        switch (msg.what) {
            case MSG_INIT:
                initGl();
                return true;
            case MSG_SET_DISPLAY_SURFACE:
                attachDisplaySurface((Surface) msg.obj);
                return true;
            case MSG_SET_DISPLAY_SIZE:
                viewW = msg.arg1;
                viewH = msg.arg2;
                return true;
            case MSG_CLEAR_DISPLAY_SURFACE:
                releaseDisplaySurface();
                if (msg.obj instanceof CountDownLatch) {
                    ((CountDownLatch) msg.obj).countDown();
                }
                return true;
            case MSG_SET_STREAM_SIZE:
                streamW = msg.arg1;
                streamH = msg.arg2;
                resetHybridState();
                resetBirdState();
                if (surfaceTexture != null) {
                    surfaceTexture.setDefaultBufferSize(streamW, streamH);
                }
                return true;
            case MSG_SET_LUT:
                if (texProgram != null && offscreenSurface != null) {
                    if (displaySurface != null) {
                        if (!displayIsCurrent) {
                            displaySurface.makeCurrent();
                            displayIsCurrent = true;
                        }
                    } else {
                        offscreenSurface.makeCurrent();
                        displayIsCurrent = false;
                    }
                    texProgram.uploadLut3d((CubeLut) msg.obj);
                }
                return true;
            case MSG_START_RECORDING:
                handleStartRecording((StartRecordRequest) msg.obj);
                return true;
            case MSG_STOP_RECORDING:
                handleStopRecording();
                if (msg.obj instanceof CountDownLatch) {
                    ((CountDownLatch) msg.obj).countDown();
                }
                return true;
            case MSG_RELEASE:
                handleRelease();
                if (msg.obj instanceof CountDownLatch) {
                    ((CountDownLatch) msg.obj).countDown();
                }
                return true;
            case MSG_CAPTURE_COLOR_REF:
                handleCaptureColorRef((ColorRefRequest) msg.obj);
                return true;
            case MSG_RESET_HYBRID:
                resetHybridState();
                return true;
            case MSG_RESET_BIRD:
                resetBirdState();
                return true;
            default:
                return false;
        }
    }

    private void handleCaptureColorRef(ColorRefRequest req) {
        if (req == null) return;
        try {
            if (texProgram == null || oesTexId == 0 || lastFrameTsNs == 0L
                    || (displaySurface == null && offscreenSurface == null)) {
                return;
            }
            if (displaySurface != null) {
                if (!displayIsCurrent) {
                    displaySurface.makeCurrent();
                    displayIsCurrent = true;
                }
            } else {
                offscreenSurface.makeCurrent();
                displayIsCurrent = false;
            }
            boolean swapped = Math.abs(texMatrix[0]) < 0.5f;
            float natW = swapped ? streamH : streamW;
            float natH = swapped ? streamW : streamH;
            if (natW <= 0f || natH <= 0f) return;
            final int gridSize = 36;
            if (colorRefReadBuf == null) {
                colorRefReadBuf = ByteBuffer.allocateDirect(gridSize * gridSize * 4);
            }
            if (texProgram.renderUprightThumbnail(
                    oesTexId, texMatrix, natW, natH, natW, natH,
                    0, false, gridSize, gridSize, colorRefReadBuf)) {
                req.result = YuvProcessor.PreviewColorRef.fromRgbaBuffer(colorRefReadBuf, gridSize, gridSize);
            }
        } catch (Exception e) {
            Log.w(TAG, "capturePreviewColorRef failed", e);
        } finally {
            req.latch.countDown();
        }
    }

    private void initGl() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
        eglCore = new EglCore(null, EglCore.FLAG_RECORDABLE | EglCore.FLAG_TRY_GLES3);
        offscreenSurface = new EglSurfaceBase(eglCore);
        offscreenSurface.createOffscreenSurface(16, 16);
        offscreenSurface.makeCurrent();
        displayIsCurrent = false;

        texProgram = new TexProgram(eglCore.getGlVersion() >= 3);
        if (pendingLut != null) {
            texProgram.uploadLut3d(pendingLut);
        }
        oesTexId = texProgram.createOesTexture();
        surfaceTexture = new SurfaceTexture(oesTexId);
        surfaceTexture.setDefaultBufferSize(streamW, streamH);
        surfaceTexture.setOnFrameAvailableListener(this, handler);

        if (listener != null) {
            listener.onSurfaceTextureReady(surfaceTexture);
        }
    }

    private void attachDisplaySurface(Surface surface) {
        releaseDisplaySurface();
        if (surface == null || !surface.isValid() || eglCore == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    surface.setFrameRate(60f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                            Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
                } catch (Exception ignored) {
                }
            }
            displaySurface = new WindowSurface(eglCore, surface, false);
            displaySurface.makeCurrent();
            displayIsCurrent = true;
            viewW = displaySurface.getWidth();
            viewH = displaySurface.getHeight();
        } catch (Exception e) {
            Log.e(TAG, "attachDisplaySurface failed", e);
            releaseDisplaySurface();
        }
    }

    private void releaseDisplaySurface() {
        displayIsCurrent = false;
        if (displaySurface != null) {
            if (offscreenSurface != null) {
                try {
                    offscreenSurface.makeCurrent();
                    displayIsCurrent = false;
                } catch (Exception ignored) {
                }
            }
            displaySurface.release();
            displaySurface = null;
        }
    }

    private void handleStartRecording(StartRecordRequest req) {
        if (activeRecorder != null || eglCore == null) return;
        try {
            boolean hlgActive = (req.paramsSnapshot != null
                    && req.paramsSnapshot.videoHlg10Input
                    && frameMeta.hlg10Supported);
            Surface inputSurface = req.recorder.prepare(
                    req.fps, req.isPortrait, req.longOverShortAspect,
                    req.videoRes, req.codec, req.bitrateTier,
                    req.paramsSnapshot, streamW, streamH, hlgActive);
            encoderSurface = new WindowSurface(eglCore, inputSurface, false);
            activeRecordRotDeg = req.recordRotDeg >= 0
                    ? (((req.recordRotDeg % 360) + 360) % 360)
                    : ((360 - captureDeviceOrientDeg) % 360);
            activeRecorder = req.recorder;
        } catch (Exception e) {
            Log.e(TAG, "startRecording failed", e);
            req.recorder.abort();
            if (encoderSurface != null) {
                encoderSurface.release();
                encoderSurface = null;
            }
            activeRecorder = null;
            if (listener != null) {
                listener.onRecordingError("無法啟動錄影: " + e.getMessage());
            }
        }
    }

    private void handleStopRecording() {
        if (activeRecorder == null) return;
        VideoRecorder.SavedVideoResult result = null;
        try {
            if (encoderSurface != null) {
                encoderSurface.makeCurrent();
                displayIsCurrent = false;
            }
            result = activeRecorder.stopAndFinish();
        } catch (Exception e) {
            Log.e(TAG, "stopRecording error", e);
            activeRecorder.abort();
        } finally {
            if (offscreenSurface != null) {
                try {
                    offscreenSurface.makeCurrent();
                    displayIsCurrent = false;
                } catch (Exception ignored) {
                }
            }
            if (encoderSurface != null) {
                encoderSurface.release();
                encoderSurface = null;
            }
            activeRecorder = null;
            activeRecordRotDeg = -1;
        }
        if (listener != null) {
            listener.onRecordingStopped(result);
        }
    }

    private boolean ensureGlContextCurrent() {
        if (eglCore == null) return false;
        try {
            if (displaySurface != null) {
                if (!displayIsCurrent) {
                    displaySurface.makeCurrent();
                    displayIsCurrent = true;
                }
                return true;
            }
            if (offscreenSurface != null) {
                offscreenSurface.makeCurrent();
                displayIsCurrent = false;
                return true;
            }
        } catch (Exception e) {
            Log.w(TAG, "ensureGlContextCurrent failed", e);
        }
        return false;
    }

    private void resetHybridState() {
        visualTracker.reset();
        visPboRing.reset();
        if (texProgram != null && texProgram.hasThumbPbo() && ensureGlContextCurrent()) {
            texProgram.releaseThumbPbo();
        }
        hybridActive = false;
        prevVisualFrameTimeNs = 0L;
        lastHybridTickNs = 0L;
        lastVisualSampleNs = 0L;
        lastVisualResidualTsNs = 0L;
        lastHybridSlotKey = Integer.MIN_VALUE;
        lastHybridEisMode = StabParams.EIS_OFF;
        hybridBlend = 0f;
        visResidualXY[0] = 0f;
        visResidualXY[1] = 0f;
        lastVisualValid = false;
        lastVisualConf = 0f;
    }

    private void resetBirdState() {
        birdPboPending[0] = false;
        birdPboPending[1] = false;
        birdPboCapRealtimeNs[0] = 0L;
        birdPboCapRealtimeNs[1] = 0L;
        birdPboCapUptimeMs[0] = 0L;
        birdPboCapUptimeMs[1] = 0L;
        birdPboCapSlotKey[0] = 0;
        birdPboCapSlotKey[1] = 0;
        birdPboWriteIdx = 0;
        lastBirdSampleMs = 0L;
        lastBirdSlotKey = Integer.MIN_VALUE;
        birdThumbBuf = null;
        latestProjectedBirdSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
        lastOverlayBirdSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
        lastOverlayBirdAfState = Integer.MIN_VALUE;
        if (texProgram != null && texProgram.hasBirdResources() && ensureGlContextCurrent()) {
            texProgram.releaseBirdResources();
        }
    }

    private static boolean shouldPushBirdOverlayUpdate(
            BirdTrackCore.TrackSnapshot prev,
            int prevAfState,
            BirdTrackCore.TrackSnapshot cur,
            int curAfState) {
        if (prev == null) prev = BirdTrackCore.TrackSnapshot.EMPTY;
        if (cur == null) cur = BirdTrackCore.TrackSnapshot.EMPTY;
        boolean prevEmpty = !prev.hasPrimary && prev.candidates.length == 0;
        boolean curEmpty = !cur.hasPrimary && cur.candidates.length == 0;
        if (prevEmpty && curEmpty) {
            return false;
        }
        if (prev.hasPrimary != cur.hasPrimary
                || prev.trackId != cur.trackId
                || prev.predicting != cur.predicting
                || prev.candidates.length != cur.candidates.length) {
            return true;
        }
        final float thresh = 0.0008f;
        if (cur.hasPrimary) {
            if (prevAfState != curAfState || Math.abs(prev.score - cur.score) >= 0.01f) {
                return true;
            }
            if (Math.abs(prev.left - cur.left) >= thresh
                    || Math.abs(prev.top - cur.top) >= thresh
                    || Math.abs(prev.right - cur.right) >= thresh
                    || Math.abs(prev.bottom - cur.bottom) >= thresh
                    || Math.abs(prev.headX - cur.headX) >= thresh
                    || Math.abs(prev.headY - cur.headY) >= thresh) {
                return true;
            }
        }
        for (int i = 0; i < cur.candidates.length; i++) {
            BirdTrackCore.DetectionBox a = prev.candidates[i];
            BirdTrackCore.DetectionBox b = cur.candidates[i];
            if (Math.abs(a.left - b.left) >= thresh
                    || Math.abs(a.top - b.top) >= thresh
                    || Math.abs(a.right - b.right) >= thresh
                    || Math.abs(a.bottom - b.bottom) >= thresh) {
                return true;
            }
        }
        return false;
    }

    private void processVisualSample(
            StabParams p,
            ByteBuffer rgbaBuf,
            long sampleTsNs,
            float sWd,
            float sHd,
            float sDispVw,
            float sDispVh,
            float sMx,
            float sMy,
            int sEisMode,
            int sSlotKey,
            float sExtraZ,
            boolean sMainOis) {
        boolean gyroStepValid = (prevVisualFrameTimeNs > 0L && sampleTsNs > prevVisualFrameTimeNs)
                && gyro.getImageStepPx(
                        prevVisualFrameTimeNs, sampleTsNs,
                        sWd, sHd, p, sExtraZ, sMainOis, gyroStepPx);
        if (!gyroStepValid) {
            gyroStepPx[0] = 0f;
            gyroStepPx[1] = 0f;
        }
        float fPx = StabMath.computeFocalPx(sWd, sHd, p.currentEquivFocalMm() / Math.max(1.0f, sExtraZ));
        float fPxTotal = fPx * Math.max(1.0f, p.tcFactor);
        visualTracker.updateHybrid(
                rgbaBuf, sampleTsNs, sWd, sHd,
                sMx, sMy, sEisMode, p.gainFine, sSlotKey,
                gyroStepPx[0], gyroStepPx[1], gyroStepValid, fPxTotal, visTxTyConf);
        prevVisualFrameTimeNs = sampleTsNs;

        gyro.getCorrection(sampleTsNs, sWd, sHd, sDispVw, sDispVh, p, sExtraZ, sMainOis, pboGyroCorr, pboGyroMargins);
        double sampleDt = (lastVisualResidualTsNs > 0L && sampleTsNs > lastVisualResidualTsNs)
                ? (sampleTsNs - lastVisualResidualTsNs) * 1e-9
                : (StabMath.VISUAL_SAMPLE_MIN_INTERVAL_NS * 1e-9);
        StabMath.updateVisualDriftResidual(
                visResidualXY,
                visTxTyConf[0], visTxTyConf[1],
                pboGyroCorr[0], pboGyroCorr[1],
                true, visTxTyConf[2], sampleDt, sMx, sMy);
        lastVisualResidualTsNs = sampleTsNs;
        lastVisualValid = true;
        lastVisualConf = visTxTyConf[2];
    }

    private void handleRelease() {
        handleStopRecording();
        releaseDisplaySurface();
        ensureGlContextCurrent();
        resetHybridState();
        resetBirdState();
        visThumbBuf = null;
        if (surfaceTexture != null) {
            surfaceTexture.setOnFrameAvailableListener(null);
            surfaceTexture.release();
            surfaceTexture = null;
        }
        if (texProgram != null) {
            texProgram.release();
            texProgram = null;
        }
        if (offscreenSurface != null) {
            offscreenSurface.releaseEglSurface();
            offscreenSurface = null;
        }
        if (eglCore != null) {
            eglCore.release();
            eglCore = null;
        }
        colorRefReadBuf = null;
    }

    @Override
    public void onFrameAvailable(SurfaceTexture st) {
        if (eglCore == null || texProgram == null) return;
        try {
            if (displaySurface != null) {
                if (!displayIsCurrent) {
                    displaySurface.makeCurrent();
                    displayIsCurrent = true;
                }
            } else if (offscreenSurface != null) {
                offscreenSurface.makeCurrent();
                displayIsCurrent = false;
            }
            st.updateTexImage();
        } catch (Exception e) {
            Log.w(TAG, "updateTexImage failed", e);
            return;
        }

        long ts = st.getTimestamp();
        if (lastFrameTsNs > 0 && ts > lastFrameTsNs) {
            float instFps = 1e9f / (float) (ts - lastFrameTsNs);
            if (instFps > 1f && instFps < 360f) {
                emaFps = emaFps == 0f ? instFps : (emaFps * 0.85f + instFps * 0.15f);
                frameMeta.measuredFps = emaFps;
            }
        }
        lastFrameTsNs = ts;

        if (frameMeta.isHighSpeedActive && activeRecorder == null) {
            long nowNs = System.nanoTime();
            long minIntervalNs = frameMeta.isHighSpeedRecording ? 32_000_000L : 16_000_000L;
            if (lastDisplaySwapNs != 0L && (nowNs - lastDisplaySwapNs) < minIntervalNs) {
                return;
            }
            lastDisplaySwapNs = nowNs;
        }

        st.getTransformMatrix(texMatrix);

        StabParams p = this.params;
        boolean swapped = Math.abs(texMatrix[0]) < 0.5f;
        float natW = swapped ? streamH : streamW;
        float natH = swapped ? streamW : streamH;
        int previewRot = p.previewRotOverride >= 0 ? p.previewRotOverride : displayRotDeg;
        float wd = (previewRot % 180 == 0) ? natW : natH;
        float hd = (previewRot % 180 == 0) ? natH : natW;
        latestWd = wd;
        latestHd = hd;

        boolean isPortrait = (previewRot % 180 == 0);
        StabMath.computeViewportRect(viewW, viewH, p.currentLongOverShortAspect(), isPortrait, vpRect);
        float vpX = vpRect[0];
        float vpY = vpRect[1];
        float dispVw = vpRect[2];
        float dispVh = vpRect[3];
        latestVpX = vpX;
        latestVpY = vpY;
        latestVpW = dispVw;
        latestVpH = dispVh;

        gyro.updateGeometry(previewRot, wd, hd, dispVw, dispVh);

        long frameTimeRealtimeNs = frameMeta.toRealtimeNs(ts)
                + frameMeta.exposureTimeNs / 2L
                + frameMeta.rollingShutterSkewNs / 2L
                + (long) (p.timeOffsetMs * 1_000_000.0f);

        float extraZ = Math.max(1.0f, frameMeta.shaderExtraZoom);
        boolean mainOisActive = frameMeta.mainOisSupported
                && p.isEffectiveOisEnabled();
        gyro.updateMainTrackingHints(extraZ, mainOisActive);

        gyro.getCorrection(frameTimeRealtimeNs, wd, hd, dispVw, dispVh, p, extraZ, mainOisActive, dispCorr, dispMargins);

        boolean halVstabHandling = (p.captureMode == StabParams.MODE_VIDEO
                && frameMeta.activeVideoStabMode > 0
                && p.tcFactor <= 1.02f);
        if (halVstabHandling) {
            dispCorr[0] = 0f;
            dispCorr[1] = 0f;
            dispCorr[2] = 0f;
        }

        int eisMode = p.effectiveEisMode();
        boolean eisActive = (eisMode != StabParams.EIS_OFF && !halVstabHandling);
        boolean visualHybridEnabled = p.eisVisualHybridEnabled && eisActive;
        boolean rsStripsEnabled = p.eisRsStripsEnabled && eisActive;
        if (!visualHybridEnabled) {
            if (hybridActive || (texProgram != null && texProgram.hasThumbPbo())) {
                resetHybridState();
            }
        } else {
            int openCamHash = (frameMeta.openCameraId != null) ? frameMeta.openCameraId.hashCode() : 0;
            int physCamHash = (frameMeta.activePhysicalId != null) ? frameMeta.activePhysicalId.hashCode() : 0;
            int slotKey = p.activeSlot;
            slotKey = 31 * slotKey + p.currentAccessMode();
            slotKey = 31 * slotKey + previewRot;
            slotKey = 31 * slotKey + p.captureMode;
            slotKey = 31 * slotKey + openCamHash;
            slotKey = 31 * slotKey + physCamHash;
            slotKey = 31 * slotKey + Math.round(wd);
            slotKey = 31 * slotKey + Math.round(hd);
            slotKey = 31 * slotKey + Math.round(extraZ * 100f);
            slotKey = 31 * slotKey + Math.round(p.tcFactor * 100f);
            slotKey = 31 * slotKey + p.compMode;
            slotKey = 31 * slotKey + (mainOisActive ? 1 : 0);

            double hybridDt = (lastHybridTickNs > 0L && frameTimeRealtimeNs > lastHybridTickNs)
                    ? (frameTimeRealtimeNs - lastHybridTickNs) * 1e-9
                    : 0.0;
            if (!hybridActive || slotKey != lastHybridSlotKey || eisMode != lastHybridEisMode || hybridDt > 0.35) {
                resetHybridState();
                hybridActive = true;
                lastHybridSlotKey = slotKey;
                lastHybridEisMode = eisMode;
                hybridDt = 0.0;
            }
            lastHybridTickNs = frameTimeRealtimeNs;

            if (StabMath.shouldTriggerVisualSample(
                    lastVisualSampleNs, frameTimeRealtimeNs, StabMath.VISUAL_SAMPLE_MIN_INTERVAL_NS)) {
                lastVisualSampleNs = frameTimeRealtimeNs;
                if (visThumbBuf == null) {
                    visThumbBuf = ByteBuffer.allocateDirect(VisualStabTracker.THUMB_W * VisualStabTracker.THUMB_H * 4);
                }
                if (texProgram.supportsAsyncThumbPbo()) {
                    int readSlot = visPboRing.currentReadSlot();
                    if (visPboRing.isReadSlotReady(slotKey, eisMode)) {
                        long pboTs = visPboRing.getFrameTsNs(readSlot);
                        float pboWd = visPboRing.getWd(readSlot);
                        float pboHd = visPboRing.getHd(readSlot);
                        float pboVw = visPboRing.getDispVw(readSlot);
                        float pboVh = visPboRing.getDispVh(readSlot);
                        float pboMx = visPboRing.getMx(readSlot);
                        float pboMy = visPboRing.getMy(readSlot);
                        float pboExtraZ = visPboRing.getExtraZ(readSlot);
                        boolean pboOis = visPboRing.isMainOisActive(readSlot);
                        visPboRing.markSlotConsumed(readSlot);
                        if (texProgram.readBackThumbnailPbo(
                                readSlot, VisualStabTracker.THUMB_W, VisualStabTracker.THUMB_H, visThumbBuf)) {
                            processVisualSample(
                                    p, visThumbBuf, pboTs, pboWd, pboHd, pboVw, pboVh,
                                    pboMx, pboMy, eisMode, slotKey, pboExtraZ, pboOis);
                        } else {
                            lastVisualValid = false;
                            lastVisualConf = 0f;
                        }
                    }
                    int writeSlot = visPboRing.currentWriteSlot();
                    boolean enqueued = texProgram.enqueueUprightThumbnailPbo(
                            writeSlot, oesTexId, texMatrix, natW, natH, wd, hd, previewRot, false,
                            VisualStabTracker.THUMB_W, VisualStabTracker.THUMB_H);
                    if (enqueued) {
                        visPboRing.recordWriteSlot(
                                frameTimeRealtimeNs, slotKey, eisMode, wd, hd, dispVw, dispVh,
                                dispMargins[0], dispMargins[1], extraZ, mainOisActive);
                    } else if (!texProgram.supportsAsyncThumbPbo()) {
                        boolean visOk = texProgram.renderUprightThumbnail(
                                oesTexId, texMatrix, natW, natH, wd, hd, previewRot, false,
                                VisualStabTracker.THUMB_W, VisualStabTracker.THUMB_H, visThumbBuf);
                        if (visOk) {
                            processVisualSample(
                                    p, visThumbBuf, frameTimeRealtimeNs, wd, hd, dispVw, dispVh,
                                    dispMargins[0], dispMargins[1], eisMode, slotKey, extraZ, mainOisActive);
                        } else {
                            lastVisualValid = false;
                            lastVisualConf = 0f;
                        }
                    }
                } else {
                    boolean visOk = texProgram.renderUprightThumbnail(
                            oesTexId, texMatrix, natW, natH, wd, hd, previewRot, false,
                            VisualStabTracker.THUMB_W, VisualStabTracker.THUMB_H, visThumbBuf);
                    if (visOk) {
                        processVisualSample(
                                p, visThumbBuf, frameTimeRealtimeNs, wd, hd, dispVw, dispVh,
                                dispMargins[0], dispMargins[1], eisMode, slotKey, extraZ, mainOisActive);
                    } else {
                        lastVisualValid = false;
                        lastVisualConf = 0f;
                    }
                }
            }
            if (lastVisualResidualTsNs > 0L && (frameTimeRealtimeNs - lastVisualResidualTsNs) > 350_000_000L) {
                lastVisualValid = false;
                lastVisualConf = 0f;
            }
            hybridBlend = StabMath.updateHybridBlendWeight(hybridBlend, lastVisualValid, lastVisualConf, hybridDt);
            StabMath.applyVisualResidualToCorrection(
                    dispCorr, visResidualXY[0], visResidualXY[1], hybridBlend, dispMargins[0], dispMargins[1]);
        }
        latestTx = dispCorr[0];
        latestTy = dispCorr[1];

        boolean inputIsHlg = (p.captureMode == StabParams.MODE_VIDEO && p.videoHlg10Input && frameMeta.hlg10Supported);
        float effCropZ = p.effectiveCropZ() * extraZ;

        int rsStrips = Math.max(1, Math.min(TexProgram.MAX_RS_STRIPS, p.eisRsStripCount));
        boolean useRsStrips = false;
        if (rsStripsEnabled && frameMeta.rollingShutterSkewNs >= 500_000L) {
            long effSkewNs = Math.min(frameMeta.rollingShutterSkewNs, 45_000_000L);
            long frameStartRealtimeNs = frameMeta.toRealtimeNs(ts)
                    + frameMeta.exposureTimeNs / 2L
                    + (long) (p.timeOffsetMs * 1_000_000.0f);
            useRsStrips = gyro.getRollingShutterCorrections(
                    frameStartRealtimeNs, effSkewNs, rsStrips,
                    wd, hd, dispVw, dispVh, p, extraZ, mainOisActive,
                    rsDispTx, rsDispTy, rsDispRoll);
            if (useRsStrips && visualHybridEnabled && hybridBlend > 0f) {
                StabMath.applyBaseTranslationToRollingShutterStrips(
                        dispCorr[0], dispCorr[1], dispMargins[0], dispMargins[1],
                        rsStrips, rsDispTx, rsDispTy);
            }
        }

        float scaleK = StabMath.computeScaleK(wd, hd, dispVw, dispVh, effCropZ);
        BirdTracker bt = this.birdTracker;
        if (!p.birdTrackEnabled || birdPaused || bt == null || !bt.isActive()) {
            if (birdThumbBuf != null || (texProgram != null && texProgram.hasBirdResources())
                    || lastBirdSlotKey != Integer.MIN_VALUE) {
                resetBirdState();
            }
            if (lastOverlayBirdEnabled) {
                lastOverlayBirdEnabled = false;
                lastOverlayBirdSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
                lastOverlayBirdAfState = Integer.MIN_VALUE;
                latestProjectedBirdSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
                if (overlayView != null) {
                    overlayView.setBirdTrackState(false, BirdTrackCore.TrackSnapshot.EMPTY, -1);
                }
            }
        } else if (dispVw > 0f && dispVh > 0f) {
            int birdSlotKey = p.activeSlot;
            birdSlotKey = 31 * birdSlotKey + p.currentAccessMode();
            birdSlotKey = 31 * birdSlotKey + previewRot;
            birdSlotKey = 31 * birdSlotKey + p.captureMode;
            birdSlotKey = 31 * birdSlotKey + Math.round(wd);
            birdSlotKey = 31 * birdSlotKey + Math.round(hd);
            birdSlotKey = 31 * birdSlotKey + Math.round(dispVw);
            birdSlotKey = 31 * birdSlotKey + Math.round(dispVh);
            birdSlotKey = 31 * birdSlotKey + Math.round(extraZ * 100f);
            birdSlotKey = 31 * birdSlotKey + Math.round(p.tcFactor * 100f);
            birdSlotKey = 31 * birdSlotKey + Math.round(p.effectiveCropZ() * 100f);
            birdSlotKey = 31 * birdSlotKey + eisMode;

            if (lastBirdSlotKey != Integer.MIN_VALUE && birdSlotKey != lastBirdSlotKey) {
                birdPboPending[0] = false;
                birdPboPending[1] = false;
                birdPboWriteIdx = 0;
                lastBirdSampleMs = 0L;
                latestProjectedBirdSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
                lastOverlayBirdSnapshot = BirdTrackCore.TrackSnapshot.EMPTY;
                lastOverlayBirdAfState = Integer.MIN_VALUE;
                bt.resetTrackingState();
            }
            lastBirdSlotKey = birdSlotKey;

            long nowMs = SystemClock.uptimeMillis();
            bt.checkTimeoutIfNeeded(nowMs);
            BirdTrackCore.TierConfig tierCfg = BirdTrackCore.TierConfig.forTier(p.birdTrackTier);
            BirdTrackCore.TrackSnapshot curSnapForRate = bt.getLatestSnapshot();
            long effectiveInferIntervalMs = (curSnapForRate != null && curSnapForRate.hasPrimary
                    && (curSnapForRate.fastMotion || curSnapForRate.predicting))
                    ? Math.max(33L, tierCfg.inferIntervalMs / 2L)
                    : tierCfg.inferIntervalMs;

            int birdSampleRes = bt.getEffectiveSampleRes();
            int birdSampleBytes = birdSampleRes * birdSampleRes * 4;
            int birdSampleKey = 31 * birdSlotKey + birdSampleRes;

            if (texProgram.supportsAsyncThumbPbo()) {
                int readSlot = 1 - birdPboWriteIdx;
                if (birdPboPending[readSlot] && bt.isIdleForFrame()) {
                    birdPboPending[readSlot] = false;
                    if (birdPboCapSlotKey[readSlot] == birdSampleKey) {
                        if (birdThumbBuf == null || birdThumbBuf.capacity() < birdSampleBytes) {
                            birdThumbBuf = ByteBuffer.allocateDirect(birdSampleBytes);
                        }
                        birdThumbBuf.clear();
                        birdThumbBuf.limit(birdSampleBytes);
                        if (texProgram.readBackBirdThumbnailPbo(
                                readSlot, birdSampleRes, birdSampleRes, birdThumbBuf)) {
                            long prevNs = (curSnapForRate != null && curSnapForRate.hasPrimary
                                    && curSnapForRate.capSlotKey == birdSlotKey)
                                    ? curSnapForRate.captureRealtimeNs : 0L;
                            boolean camStepOk = (prevNs > 0L && birdPboCapRealtimeNs[readSlot] > prevNs
                                    && (birdPboCapRealtimeNs[readSlot] - prevNs) <= BirdTrackCore.MAX_REPROJECT_AGE_NS)
                                    && gyro.getOverlayImageStep(
                                            prevNs, birdPboCapRealtimeNs[readSlot],
                                            wd, hd, p, extraZ, mainOisActive,
                                            birdOverlayStep, birdOverlayDThetaScratch, birdOverlayCorrScratch);
                            bt.trySubmitRgbaFrame(
                                    birdThumbBuf, birdSampleRes, birdSampleRes,
                                    birdPboCapUptimeMs[readSlot], p.birdTrackTier,
                                    birdPboCapRealtimeNs[readSlot],
                                    birdPboCapTx[readSlot], birdPboCapTy[readSlot], birdPboCapRollDeg[readSlot],
                                    birdPboCapScaleK[readSlot], birdPboCapDispVw[readSlot], birdPboCapDispVh[readSlot],
                                    birdSlotKey,
                                    prevNs,
                                    camStepOk ? birdOverlayStep[0] : 0f,
                                    camStepOk ? birdOverlayStep[1] : 0f,
                                    camStepOk ? birdOverlayStep[2] : 0f,
                                    camStepOk);
                        }
                    }
                }
                int writeSlot = birdPboWriteIdx;
                if (!birdPboPending[writeSlot]
                        && (lastBirdSampleMs == 0L || (nowMs - lastBirdSampleMs) >= effectiveInferIntervalMs)
                        && bt.isIdleForFrame()) {
                    long nowRealtimeNs = SystemClock.elapsedRealtimeNanos();
                    long sensorAgeMs = (frameTimeRealtimeNs > 0L && nowRealtimeNs > frameTimeRealtimeNs)
                            ? Math.min(250L, (nowRealtimeNs - frameTimeRealtimeNs) / 1_000_000L)
                            : 0L;
                    long capUptimeMs = Math.max(1L, nowMs - sensorAgeMs);
                    boolean enq = texProgram.enqueueBirdThumbnailPbo(
                            writeSlot, oesTexId, texMatrix, natW, natH,
                            dispVw, dispVh, previewRot, scaleK,
                            dispCorr[0], dispCorr[1], dispCorr[2], inputIsHlg,
                            birdSampleRes, birdSampleRes,
                            useRsStrips, frameMeta.sensorOrientation, swapped,
                            rsDispTx, rsDispTy, rsDispRoll, rsStrips);
                    if (enq) {
                        birdPboCapRealtimeNs[writeSlot] = frameTimeRealtimeNs;
                        birdPboCapUptimeMs[writeSlot] = capUptimeMs;
                        birdPboCapTx[writeSlot] = dispCorr[0];
                        birdPboCapTy[writeSlot] = dispCorr[1];
                        birdPboCapRollDeg[writeSlot] = dispCorr[2];
                        birdPboCapScaleK[writeSlot] = scaleK;
                        birdPboCapDispVw[writeSlot] = dispVw;
                        birdPboCapDispVh[writeSlot] = dispVh;
                        birdPboCapSlotKey[writeSlot] = birdSampleKey;
                        birdPboPending[writeSlot] = true;
                        birdPboWriteIdx = 1 - writeSlot;
                        lastBirdSampleMs = nowMs;
                    } else if (!texProgram.supportsAsyncThumbPbo()) {
                        if (birdThumbBuf == null || birdThumbBuf.capacity() < birdSampleBytes) {
                            birdThumbBuf = ByteBuffer.allocateDirect(birdSampleBytes);
                        }
                        birdThumbBuf.clear();
                        birdThumbBuf.limit(birdSampleBytes);
                        if (texProgram.renderBirdThumbnailSync(
                                oesTexId, texMatrix, natW, natH,
                                dispVw, dispVh, previewRot, scaleK,
                                dispCorr[0], dispCorr[1], dispCorr[2], inputIsHlg,
                                birdSampleRes, birdSampleRes, birdThumbBuf,
                                useRsStrips, frameMeta.sensorOrientation, swapped,
                                rsDispTx, rsDispTy, rsDispRoll, rsStrips)) {
                            lastBirdSampleMs = nowMs;
                            long prevNs = (curSnapForRate != null && curSnapForRate.hasPrimary
                                    && curSnapForRate.capSlotKey == birdSlotKey)
                                    ? curSnapForRate.captureRealtimeNs : 0L;
                            boolean camStepOk = (prevNs > 0L && frameTimeRealtimeNs > prevNs
                                    && (frameTimeRealtimeNs - prevNs) <= BirdTrackCore.MAX_REPROJECT_AGE_NS)
                                    && gyro.getOverlayImageStep(
                                            prevNs, frameTimeRealtimeNs,
                                            wd, hd, p, extraZ, mainOisActive,
                                            birdOverlayStep, birdOverlayDThetaScratch, birdOverlayCorrScratch);
                            bt.trySubmitRgbaFrame(
                                    birdThumbBuf, birdSampleRes, birdSampleRes,
                                    capUptimeMs, p.birdTrackTier,
                                    frameTimeRealtimeNs,
                                    dispCorr[0], dispCorr[1], dispCorr[2], scaleK, dispVw, dispVh, birdSlotKey,
                                    prevNs,
                                    camStepOk ? birdOverlayStep[0] : 0f,
                                    camStepOk ? birdOverlayStep[1] : 0f,
                                    camStepOk ? birdOverlayStep[2] : 0f,
                                    camStepOk);
                        }
                    }
                }
            } else if ((lastBirdSampleMs == 0L || (nowMs - lastBirdSampleMs) >= effectiveInferIntervalMs)
                    && bt.isIdleForFrame()) {
                if (birdThumbBuf == null || birdThumbBuf.capacity() < birdSampleBytes) {
                    birdThumbBuf = ByteBuffer.allocateDirect(birdSampleBytes);
                }
                birdThumbBuf.clear();
                birdThumbBuf.limit(birdSampleBytes);
                long nowRealtimeNs = SystemClock.elapsedRealtimeNanos();
                long sensorAgeMs = (frameTimeRealtimeNs > 0L && nowRealtimeNs > frameTimeRealtimeNs)
                        ? Math.min(250L, (nowRealtimeNs - frameTimeRealtimeNs) / 1_000_000L)
                        : 0L;
                long capUptimeMs = Math.max(1L, nowMs - sensorAgeMs);
                if (texProgram.renderBirdThumbnailSync(
                        oesTexId, texMatrix, natW, natH,
                        dispVw, dispVh, previewRot, scaleK,
                        dispCorr[0], dispCorr[1], dispCorr[2], inputIsHlg,
                        birdSampleRes, birdSampleRes, birdThumbBuf,
                        useRsStrips, frameMeta.sensorOrientation, swapped,
                        rsDispTx, rsDispTy, rsDispRoll, rsStrips)) {
                    lastBirdSampleMs = nowMs;
                    long prevNs = (curSnapForRate != null && curSnapForRate.hasPrimary
                            && curSnapForRate.capSlotKey == birdSlotKey)
                            ? curSnapForRate.captureRealtimeNs : 0L;
                    boolean camStepOk = (prevNs > 0L && frameTimeRealtimeNs > prevNs
                            && (frameTimeRealtimeNs - prevNs) <= BirdTrackCore.MAX_REPROJECT_AGE_NS)
                            && gyro.getOverlayImageStep(
                                    prevNs, frameTimeRealtimeNs,
                                    wd, hd, p, extraZ, mainOisActive,
                                    birdOverlayStep, birdOverlayDThetaScratch, birdOverlayCorrScratch);
                    bt.trySubmitRgbaFrame(
                            birdThumbBuf, birdSampleRes, birdSampleRes,
                            capUptimeMs, p.birdTrackTier,
                            frameTimeRealtimeNs,
                            dispCorr[0], dispCorr[1], dispCorr[2], scaleK, dispVw, dispVh, birdSlotKey,
                            prevNs,
                            camStepOk ? birdOverlayStep[0] : 0f,
                            camStepOk ? birdOverlayStep[1] : 0f,
                            camStepOk ? birdOverlayStep[2] : 0f,
                            camStepOk);
                }
            }

            BirdTrackCore.TrackSnapshot rawSnap = bt.getLatestSnapshot();
            BirdTrackCore.TrackSnapshot projectedSnap = rawSnap;
            if (rawSnap != null && (rawSnap.hasPrimary || rawSnap.candidates.length > 0)) {
                boolean stepOk = gyro.getOverlayImageStep(
                        rawSnap.captureRealtimeNs, frameTimeRealtimeNs,
                        wd, hd, p, extraZ, mainOisActive,
                        birdOverlayStep, birdOverlayDThetaScratch, birdOverlayCorrScratch);
                if (stepOk) {
                    projectedSnap = BirdTrackCore.reprojectSnapshotToFrame(
                            rawSnap, frameTimeRealtimeNs,
                            dispCorr[0], dispCorr[1], dispCorr[2],
                            scaleK, dispVw, dispVh, birdSlotKey,
                            birdOverlayStep[0], birdOverlayStep[1], birdOverlayStep[2]);
                }
            }
            if (projectedSnap == null) {
                projectedSnap = BirdTrackCore.TrackSnapshot.EMPTY;
            }
            latestProjectedBirdSnapshot = projectedSnap;
            lastOverlayBirdEnabled = true;
            int curAfState = frameMeta.afState;
            if (overlayView != null && shouldPushBirdOverlayUpdate(
                    lastOverlayBirdSnapshot, lastOverlayBirdAfState, projectedSnap, curAfState)) {
                lastOverlayBirdSnapshot = projectedSnap;
                lastOverlayBirdAfState = curAfState;
                overlayView.setBirdTrackState(true, projectedSnap, curAfState);
            }
        }

        if (displaySurface != null && viewW > 0 && viewH > 0) {
            if (!frameMeta.isHighSpeedActive) {
                lastDisplaySwapNs = ts;
            }
            if (!displayIsCurrent) {
                displaySurface.makeCurrent();
                displayIsCurrent = true;
            }
            GLES20.glViewport(0, 0, viewW, viewH);
            texProgram.clearFullSurface();
            int glY = viewH - vpRect[1] - vpRect[3];
            GLES20.glViewport(vpRect[0], glY, vpRect[2], vpRect[3]);
            if (useRsStrips) {
                texProgram.drawRollingShutterStrips(
                        oesTexId, texMatrix, natW, natH,
                        dispVw, dispVh, false,
                        previewRot, frameMeta.sensorOrientation, swapped, scaleK,
                        rsDispTx, rsDispTy, rsDispRoll, rsStrips,
                        inputIsHlg, p.colorProfile, p.lutStrength, false, p.previewSupersampleEnabled);
            } else {
                texProgram.draw(oesTexId, texMatrix, natW, natH,
                        dispVw, dispVh, dispVw, dispVh, false,
                        previewRot, scaleK, dispCorr[0], dispCorr[1], dispCorr[2],
                        inputIsHlg, p.colorProfile, p.lutStrength, false, p.previewSupersampleEnabled);
            }
            displaySurface.swapBuffers();
        }

        if (activeRecorder != null && encoderSurface != null) {
            try {
                int encW = activeRecorder.getCodecWidth();
                int encH = activeRecorder.getCodecHeight();
                float targetW = activeRecorder.getLogicalWidth();
                float targetH = activeRecorder.getLogicalHeight();
                boolean swapRot90 = activeRecorder.isSwapRotate90();
                int encRot = (activeRecordRotDeg >= 0) ? activeRecordRotDeg : previewRot;
                float encWd = (encRot % 180 == 0) ? natW : natH;
                float encHd = (encRot % 180 == 0) ? natH : natW;

                float encScaleK = StabMath.computeMargins(encWd, encHd, targetW, targetH, effCropZ, encMargins);

                encoderSurface.makeCurrent();
                displayIsCurrent = false;
                GLES20.glViewport(0, 0, encW, encH);
                texProgram.clearFullSurface();
                if (useRsStrips) {
                    for (int i = 0; i <= rsStrips; i++) {
                        StabMath.mapCorrectionToEncodeAxes(
                                rsDispTx[i], rsDispTy[i], previewRot, encRot, false, encTxTy);
                        rsEncTx[i] = StabMath.softClampMargin(encTxTy[0], encMargins[0]);
                        rsEncTy[i] = StabMath.softClampMargin(encTxTy[1], encMargins[1]);
                    }
                    texProgram.drawRollingShutterStrips(
                            oesTexId, texMatrix, natW, natH,
                            (float) encW, (float) encH, swapRot90,
                            encRot, frameMeta.sensorOrientation, swapped, encScaleK,
                            rsEncTx, rsEncTy, rsDispRoll, rsStrips,
                            inputIsHlg, p.colorProfile, p.lutStrength, false);
                } else {
                    StabMath.mapCorrectionToEncodeAxes(dispCorr[0], dispCorr[1], previewRot, encRot, false, encTxTy);
                    float encTx = StabMath.softClampMargin(encTxTy[0], encMargins[0]);
                    float encTy = StabMath.softClampMargin(encTxTy[1], encMargins[1]);
                    texProgram.draw(oesTexId, texMatrix, natW, natH,
                            targetW, targetH, (float) encW, (float) encH, swapRot90,
                            encRot, encScaleK, encTx, encTy, dispCorr[2],
                            inputIsHlg, p.colorProfile, p.lutStrength);
                }
                if (p.birdTrackEnabled && p.birdTrackBurnIn && bt != null) {
                    BirdTrackCore.TrackSnapshot snap = latestProjectedBirdSnapshot;
                    if (snap == null || !snap.hasPrimary) {
                        snap = bt.getLatestSnapshot();
                    }
                    if (snap != null && snap.hasPrimary) {
                        BirdTrackCore.mapNormalizedBoxToGlSurface(
                                snap.left, snap.top, snap.right, snap.bottom,
                                previewRot, encRot, swapRot90, encW, encH, birdEncGlRect);
                        TexProgram.drawRedCornerBracketsScissor(
                                encW, encH,
                                birdEncGlRect[0], birdEncGlRect[1], birdEncGlRect[2], birdEncGlRect[3]);
                        int birdBurnCcwDeg = (((encRot - previewRot) + (swapRot90 ? 90 : 0)) % 360 + 360) % 360;
                        TexProgram.drawBirdScoreTagScissor(
                                encW, encH,
                                birdEncGlRect[0], birdEncGlRect[1], birdEncGlRect[2], birdEncGlRect[3],
                                snap.score, birdBurnCcwDeg);
                    }
                }
                encoderSurface.setPresentationTime(ts);
                encoderSurface.swapBuffers();
                activeRecorder.drainEncoder(false);
            } catch (Exception e) {
                Log.e(TAG, "encode frame error", e);
                handleStopRecording();
                if (listener != null) {
                    listener.onRecordingError("錄影中斷: " + e.getMessage());
                }
            }
        }

        if (overlayView != null && (ts - lastHudUpdateNs > 66_000_000L || lastHudUpdateNs == 0L)) {
            lastHudUpdateNs = ts;
            overlayView.postTelemetry(
                    p,
                    frameMeta,
                    dispCorr[0],
                    dispCorr[1],
                    dispCorr[2],
                    dispMargins[0],
                    dispMargins[1],
                    emaFps,
                    vpRect[0],
                    vpRect[1],
                    vpRect[0] + vpRect[2],
                    vpRect[1] + vpRect[3]);
        }
    }
}

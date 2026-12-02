package com.phonebird.tele;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.DngCreator;
import android.hardware.camera2.TotalCaptureResult;
import android.media.ExifInterface;
import android.media.Image;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;

import androidx.heifwriter.HeifWriter;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public final class PhotoSaver {
    private static final String TAG = "PhotoSaver";
    private static final String SAVE_REL_PATH = Environment.DIRECTORY_DCIM + "/Camera";

    public static final class SavedMedia {
        public final Uri uri;
        public final String displayName;
        public final String mimeType;
        public final Bitmap thumbnail;

        public SavedMedia(Uri uri, String displayName, String mimeType, Bitmap thumbnail) {
            this.uri = uri;
            this.displayName = displayName;
            this.mimeType = mimeType;
            this.thumbnail = thumbnail;
        }
    }

    public interface SaveCallback {
        void onSaved(boolean success, String message, SavedMedia media);
    }

    public interface QueueListener {
        void onRawQueueCountChanged(int pendingCount);
    }

    private static volatile PhotoSaver sInstance;

    public static PhotoSaver getInstance(Context context) {
        PhotoSaver inst = sInstance;
        if (inst == null) {
            synchronized (PhotoSaver.class) {
                inst = sInstance;
                if (inst == null) {
                    inst = new PhotoSaver(context.getApplicationContext());
                    sInstance = inst;
                }
            }
        }
        return inst;
    }

    private final Context context;
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final ExecutorService rawExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService rawPipelineExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger pendingRawJobs = new AtomicInteger(0);
    private volatile QueueListener queueListener;
    private volatile QueueListener serviceQueueListener;
    private volatile SaveCallback saveResultListener;
    private volatile SavedMedia latestSavedMedia;
    private volatile boolean appInForeground = false;

    private PhotoSaver(Context context) {
        this.context = context.getApplicationContext();
    }

    public void setAppInForeground(boolean inForeground) {
        this.appInForeground = inForeground;
    }

    public void setQueueListener(QueueListener listener) {
        this.queueListener = listener;
        if (listener != null) {
            listener.onRawQueueCountChanged(Math.max(0, pendingRawJobs.get()));
        }
    }

    void setServiceQueueListener(QueueListener listener) {
        this.serviceQueueListener = listener;
    }

    public void setSaveResultListener(SaveCallback listener) {
        this.saveResultListener = listener;
    }

    public SavedMedia getLatestSavedMedia() {
        return latestSavedMedia;
    }

    public int getPendingRawJobCount() {
        return pendingRawJobs.get();
    }

    public void prewarmGpuAsync() {
        if (pendingRawJobs.get() > 0) return;
        try {
            rawPipelineExecutor.execute(GpuPhotoProcessor::prewarmShaders);
        } catch (RuntimeException ignored) {
        }
    }

    private void notifyQueueCount(int count) {
        int clamped = Math.max(0, count);
        QueueListener l = queueListener;
        if (l != null) {
            l.onRawQueueCountChanged(clamped);
        }
        QueueListener svc = serviceQueueListener;
        if (svc != null) {
            svc.onRawQueueCountChanged(clamped);
        }
    }

    private void dispatchSaveResult(
            SaveCallback perCall,
            boolean notifyGlobal,
            boolean success,
            String message,
            SavedMedia media) {
        if (notifyGlobal && success && media != null) {
            latestSavedMedia = media;
        }
        if (perCall != null) {
            perCall.onSaved(success, message, media);
        }
        if (notifyGlobal) {
            SaveCallback global = saveResultListener;
            if (global != null) {
                global.onSaved(success, message, media);
            }
        }
    }

    private void releaseOffscreenGlIfBackground() {
        if (appInForeground) return;
        try {
            rawPipelineExecutor.execute(() -> {
                if (pendingRawJobs.get() == 0 && !appInForeground) {
                    GpuPhotoProcessor.releaseGlSession();
                }
            });
        } catch (RuntimeException ignored) {
        }
    }

    public void saveStill(
            byte[] jpegBytes,
            long imageTimestampNs,
            long exposureNs,
            long skewNs,
            int timestampSource,
            StabParams params,
            CubeLut activeLut,
            GyroStabilizer gyro,
            float wd,
            float hd,
            float vw,
            float vh,
            ExifHelper.ShotExif shotExif,
            String baseName,
            SaveCallback callback) {
        saveStill(jpegBytes, imageTimestampNs, exposureNs, skewNs, timestampSource,
                params, activeLut, gyro, wd, hd, vw, vh, shotExif, baseName, -1, 1.0f, callback);
    }

    public void saveStill(
            byte[] jpegBytes,
            long imageTimestampNs,
            long exposureNs,
            long skewNs,
            int timestampSource,
            StabParams params,
            CubeLut activeLut,
            GyroStabilizer gyro,
            float wd,
            float hd,
            float vw,
            float vh,
            ExifHelper.ShotExif shotExif,
            String baseName,
            int expectedJpegOrient,
            float postCropZoom,
            SaveCallback callback) {
        saveStill(jpegBytes, imageTimestampNs, exposureNs, skewNs, timestampSource,
                params, activeLut, gyro, wd, hd, vw, vh, shotExif, baseName,
                expectedJpegOrient, postCropZoom, 0f, 0f, false, callback);
    }

    public void saveStill(
            byte[] jpegBytes,
            long imageTimestampNs,
            long exposureNs,
            long skewNs,
            int timestampSource,
            StabParams params,
            CubeLut activeLut,
            GyroStabilizer gyro,
            float wd,
            float hd,
            float vw,
            float vh,
            ExifHelper.ShotExif shotExif,
            String baseName,
            int expectedJpegOrient,
            float postCropZoom,
            float captureTx,
            float captureTy,
            boolean hasCaptureTxTy,
            SaveCallback callback) {
        saveStill(jpegBytes, imageTimestampNs, exposureNs, skewNs, timestampSource,
                params, activeLut, gyro, wd, hd, vw, vh, shotExif, baseName,
                expectedJpegOrient, postCropZoom, captureTx, captureTy, hasCaptureTxTy, null, callback);
    }

    public void saveStill(
            byte[] jpegBytes,
            long imageTimestampNs,
            long exposureNs,
            long skewNs,
            int timestampSource,
            StabParams params,
            CubeLut activeLut,
            GyroStabilizer gyro,
            float wd,
            float hd,
            float vw,
            float vh,
            ExifHelper.ShotExif shotExif,
            String baseName,
            int expectedJpegOrient,
            float postCropZoom,
            float captureTx,
            float captureTy,
            boolean hasCaptureTxTy,
            float[] birdBoxNorm,
            SaveCallback callback) {
        executor.execute(() -> {
            String stem = (baseName != null && !baseName.isEmpty())
                    ? baseName
                    : ("PhoneBird_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date()));
            String techTag = StabParams.buildPhotoTechSuffix(StabParams.STACK_SINGLE, 1, false, false);
            Bitmap decoded = null;
            Bitmap fullBmp = null;
            try {
                decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length);
                if (decoded == null) {
                    dispatchSaveResult(callback, true, false, "解碼影像失敗", null);
                    return;
                }
                int resolvedRot = resolveSimpleJpegRotationDeg(decoded, jpegBytes, expectedJpegOrient);
                if (params.fastGpuPipeline && resolvedRot >= 0 && (resolvedRot != 0 || postCropZoom > 1.05f)) {
                    int rotW = (resolvedRot == 90 || resolvedRot == 270) ? decoded.getHeight() : decoded.getWidth();
                    int rotH = (resolvedRot == 90 || resolvedRot == 270) ? decoded.getWidth() : decoded.getHeight();
                    int cw = (postCropZoom > 1.05f)
                            ? Math.max(2, Math.min(rotW, Math.round(rotW / postCropZoom) & ~1))
                            : rotW;
                    int ch = (postCropZoom > 1.05f)
                            ? Math.max(2, Math.min(rotH, Math.round(rotH / postCropZoom) & ~1))
                            : rotH;
                    int cx = Math.max(0, (rotW - cw) / 2);
                    int cy = Math.max(0, (rotH - ch) / 2);
                    fullBmp = GpuPhotoProcessor.transformAndColorGradeBitmapGpu(
                            decoded, resolvedRot, cx, cy, cx + cw, cy + ch,
                            StabParams.COLOR_NATIVE, null, 0f);
                }
                if (fullBmp != null) {
                    decoded.recycle();
                    decoded = null;
                } else {
                    fullBmp = applyExifOrientation(decoded, jpegBytes);
                    if (expectedJpegOrient >= 0 && decoded.getWidth() >= decoded.getHeight()) {
                        boolean wantLandscape = (expectedJpegOrient % 180 == 0);
                        boolean gotLandscape = fullBmp.getWidth() >= fullBmp.getHeight();
                        if (wantLandscape != gotLandscape) {
                            if (fullBmp != decoded) {
                                fullBmp.recycle();
                            }
                            if (expectedJpegOrient % 360 == 0) {
                                fullBmp = decoded;
                            } else {
                                Matrix fixM = new Matrix();
                                fixM.postRotate(((expectedJpegOrient % 360) + 360) % 360);
                                fullBmp = Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), fixM, true);
                            }
                        }
                    }
                    if (fullBmp != decoded) {
                        decoded.recycle();
                    }
                    decoded = null;

                    if (postCropZoom > 1.05f && fullBmp != null) {
                        int fw = fullBmp.getWidth();
                        int fh = fullBmp.getHeight();
                        int cw = Math.max(2, Math.min(fw, Math.round(fw / postCropZoom) & ~1));
                        int ch = Math.max(2, Math.min(fh, Math.round(fh / postCropZoom) & ~1));
                        int cx = Math.max(0, (fw - cw) / 2);
                        int cy = Math.max(0, (fh - ch) / 2);
                        Bitmap zoomCropped = Bitmap.createBitmap(fullBmp, cx, cy, cw, ch);
                        if (zoomCropped != fullBmp) {
                            fullBmp.recycle();
                            fullBmp = zoomCropped;
                        }
                    }
                }

                Bitmap toSave = fullBmp;
                fullBmp = null;
                saveOrigAndOrCroppedBitmap(
                        toSave, stem, techTag, "", params, activeLut, shotExif,
                        gyro, imageTimestampNs, exposureNs, skewNs, timestampSource,
                        wd, hd, vw, vh, captureTx, captureTy, hasCaptureTxTy, true, birdBoxNorm, callback);
            } catch (Exception e) {
                dispatchSaveResult(callback, true, false, "儲存照片失敗: " + e.getMessage(), null);
            } finally {
                if (fullBmp != null) fullBmp.recycle();
                if (decoded != null) decoded.recycle();
            }
        });
    }

    private static String resolveStem(String baseName) {
        return (baseName != null && !baseName.isEmpty())
                ? baseName
                : ("PhoneBird_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date()));
    }

    private static Bitmap applySuperRes25MpIfNeeded(Bitmap fullBmp, int stackMode, StabParams params) {
        if (fullBmp == null) return null;
        boolean want25Mp = params.superRes25Mp && (stackMode != StabParams.STACK_RAW_SINGLE);
        if (want25Mp && Math.max(fullBmp.getWidth(), fullBmp.getHeight()) < 5000) {
            int upW = Math.round(fullBmp.getWidth() * 1.41421356f) & ~1;
            int upH = Math.round(fullBmp.getHeight() * 1.41421356f) & ~1;
            Bitmap scaled = params.fastGpuPipeline
                    ? GpuPhotoProcessor.upscaleBitmapCatmullRomGpu(fullBmp, upW, upH)
                    : null;
            if (scaled == null) {
                scaled = Bitmap.createScaledBitmap(fullBmp, upW, upH, true);
            }
            if (scaled != fullBmp) {
                fullBmp.recycle();
                return scaled;
            }
        }
        return fullBmp;
    }

    private interface PipelineWork {
        void run(java.util.concurrent.atomic.AtomicBoolean handedOffToSave) throws Exception;
    }

    private void enqueueRawQueueTask(PipelineWork work, Runnable cleanup, SaveCallback callback) {
        int cur = pendingRawJobs.incrementAndGet();
        if (cur == 1) {
            PhotoProcessingService.startForPendingJobs(context, cur);
        }
        notifyQueueCount(cur);
        try {
            rawPipelineExecutor.execute(() -> {
                java.util.concurrent.atomic.AtomicBoolean handedOff = new java.util.concurrent.atomic.AtomicBoolean(false);
                try {
                    work.run(handedOff);
                } catch (OutOfMemoryError oom) {
                    Log.e(TAG, "Multi-frame pipeline OOM", oom);
                    if (cleanup != null) cleanup.run();
                    if (!handedOff.get()) {
                        dispatchSaveResult(callback, true, false, "記憶體不足，建議在設定中調降背景佇列上限", null);
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Multi-frame pipeline failed", e);
                    if (!handedOff.get()) {
                        dispatchSaveResult(callback, true, false, "顯影失敗: " + e.getMessage(), null);
                    }
                } finally {
                    if (cleanup != null) cleanup.run();
                    if (!handedOff.get()) {
                        int rem = Math.max(0, pendingRawJobs.decrementAndGet());
                        notifyQueueCount(rem);
                        if (rem == 0) {
                            releaseOffscreenGlIfBackground();
                        }
                    }
                }
            });
        } catch (RuntimeException rex) {
            int rem = Math.max(0, pendingRawJobs.decrementAndGet());
            notifyQueueCount(rem);
            if (rem == 0) {
                releaseOffscreenGlIfBackground();
            }
            if (cleanup != null) cleanup.run();
            dispatchSaveResult(callback, true, false, "背景佇列無法提交任務", null);
        }
    }

    private void handOffDevelopedBitmapToSave(
            java.util.concurrent.atomic.AtomicBoolean handedOff,
            Bitmap toSave,
            String stem,
            String techTag,
            String tagPrefix,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif shotExif,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            float captureTx,
            float captureTy,
            boolean hasCaptureTxTy,
            boolean needCpuColor,
            float[] birdBoxNorm,
            SaveCallback callback) throws Exception {
        try {
            handedOff.set(true);
            executor.execute(() -> {
                try {
                    saveOrigAndOrCroppedBitmap(
                            toSave, stem, techTag, tagPrefix, params, activeLut, shotExif,
                            gyro, refTimestampNs, refExposureNs, skewNs, timestampSource,
                            wd, hd, vw, vh, captureTx, captureTy, hasCaptureTxTy, needCpuColor, birdBoxNorm, callback);
                } catch (OutOfMemoryError oom) {
                    Log.e(TAG, "Save pipeline OOM", oom);
                    toSave.recycle();
                    dispatchSaveResult(callback, true, false, "儲存記憶體不足，建議調降背景佇列上限", null);
                } catch (Exception e) {
                    Log.e(TAG, "Async photo save failed", e);
                    toSave.recycle();
                    dispatchSaveResult(callback, true, false, "儲存照片失敗: " + e.getMessage(), null);
                } finally {
                    int rem = Math.max(0, pendingRawJobs.decrementAndGet());
                    notifyQueueCount(rem);
                    if (rem == 0) {
                        releaseOffscreenGlIfBackground();
                    }
                }
            });
        } catch (RuntimeException rex) {
            handedOff.set(false);
            saveOrigAndOrCroppedBitmap(
                    toSave, stem, techTag, tagPrefix, params, activeLut, shotExif,
                    gyro, refTimestampNs, refExposureNs, skewNs, timestampSource,
                    wd, hd, vw, vh, captureTx, captureTy, hasCaptureTxTy, needCpuColor, birdBoxNorm, callback);
        }
    }

    public void saveRawPipelineStill(
            List<RawProcessor.RawFrameSnapshot> snapshots,
            RawProcessor.RawMetadata rawMeta,
            RawProcessor.RawTimingStats timingStats,
            int stackMode,
            float sensorCropZoom,
            boolean usedZsl,
            int jpegOrient,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif shotExif,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            String baseName,
            SaveCallback callback) {
        saveRawPipelineStill(
                snapshots, rawMeta, timingStats, stackMode, sensorCropZoom, usedZsl,
                jpegOrient, params, activeLut, shotExif, gyro,
                refTimestampNs, refExposureNs, skewNs, timestampSource,
                wd, hd, vw, vh, baseName, 0f, 0f, false, callback);
    }

    public void saveRawPipelineStill(
            List<RawProcessor.RawFrameSnapshot> snapshots,
            RawProcessor.RawMetadata rawMeta,
            RawProcessor.RawTimingStats timingStats,
            int stackMode,
            float sensorCropZoom,
            boolean usedZsl,
            int jpegOrient,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif shotExif,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            String baseName,
            float captureTx,
            float captureTy,
            boolean hasCaptureTxTy,
            SaveCallback callback) {
        saveRawPipelineStill(
                snapshots, rawMeta, timingStats, stackMode, sensorCropZoom, usedZsl,
                jpegOrient, params, activeLut, shotExif, gyro,
                refTimestampNs, refExposureNs, skewNs, timestampSource,
                wd, hd, vw, vh, baseName, captureTx, captureTy, hasCaptureTxTy, null, callback);
    }

    public void saveRawPipelineStill(
            List<RawProcessor.RawFrameSnapshot> snapshots,
            RawProcessor.RawMetadata rawMeta,
            RawProcessor.RawTimingStats timingStats,
            int stackMode,
            float sensorCropZoom,
            boolean usedZsl,
            int jpegOrient,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif shotExif,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            String baseName,
            float captureTx,
            float captureTy,
            boolean hasCaptureTxTy,
            float[] birdBoxNorm,
            SaveCallback callback) {
        enqueueRawQueueTask(handedOff -> {
            String stem = resolveStem(baseName);
            Bitmap fullBmp = null;
            try {
                if (snapshots == null || snapshots.isEmpty() || rawMeta == null) {
                    dispatchSaveResult(callback, true, false, "RAW 管線未取得有效影格", null);
                    return;
                }
                int rawW = snapshots.get(0).width;
                int rawH = snapshots.get(0).height;
                int actualFrames = snapshots.size();

                int roiX = 0, roiY = 0, roiW = rawW, roiH = rawH;
                if (sensorCropZoom > 1.01f) {
                    roiW = Math.max(64, Math.min(rawW, Math.round(rawW / sensorCropZoom) & ~1));
                    roiH = Math.max(64, Math.min(rawH, Math.round(rawH / sensorCropZoom) & ~1));
                    roiX = Math.max(0, ((rawW - roiW) / 2) & ~1);
                    roiY = Math.max(0, ((rawH - roiH) / 2) & ~1);
                }

                int effColorProfile = params.applyLutToPhoto ? params.colorProfile : StabParams.COLOR_NATIVE;
                CubeLut effLut = params.applyLutToPhoto ? activeLut : null;
                boolean gpuDone = false;

                if (params.fastGpuPipeline) {
                    Bitmap gpuCompBmp = GpuRawProcessor.mergeAndDevelopRawGpu(
                            snapshots, rawMeta, timingStats, roiX, roiY, roiW, roiH,
                            jpegOrient, effColorProfile, effLut, params.lutStrength);
                    if (gpuCompBmp != null) {
                        snapshots.clear();
                        fullBmp = gpuCompBmp;
                        gpuDone = true;
                    }
                }

                if (!gpuDone) {
                    long tMerge0 = SystemClock.elapsedRealtime();
                    short[] mergedBayer16 = RawProcessor.mergeRawFrames(snapshots, rawMeta);
                    snapshots.clear();
                    if (timingStats != null) {
                        timingStats.mergeMs = SystemClock.elapsedRealtime() - tMerge0;
                        timingStats.usedGpuCompute = false;
                    }

                    long tDev0 = SystemClock.elapsedRealtime();
                    if (params.fastGpuPipeline) {
                        Bitmap gpuBmp = GpuRawProcessor.renderRawToBitmapGpu(
                                mergedBayer16, rawW, rawH, roiX, roiY, roiW, roiH,
                                rawMeta, jpegOrient, effColorProfile, effLut, params.lutStrength);
                        if (gpuBmp != null) {
                            fullBmp = gpuBmp;
                            gpuDone = true;
                        }
                    }
                    if (!gpuDone) {
                        fullBmp = RawProcessor.developToBitmapCpu(
                                mergedBayer16, rawW, rawH, roiX, roiY, roiW, roiH, rawMeta, jpegOrient);
                    }
                    mergedBayer16 = null;
                    if (timingStats != null) {
                        timingStats.developMs = SystemClock.elapsedRealtime() - tDev0;
                        timingStats.usedGpu = gpuDone;
                    }
                }

                fullBmp = applySuperRes25MpIfNeeded(fullBmp, stackMode, params);

                if (timingStats != null) {
                    timingStats.usedZsl = usedZsl;
                    CameraController.recordRawBenchmark(timingStats.toDiagLine());
                }

                boolean want25Mp = params.superRes25Mp && (stackMode != StabParams.STACK_RAW_SINGLE);
                String techTag = StabParams.buildPhotoTechSuffix(
                        stackMode, actualFrames, usedZsl, want25Mp, StabParams.MF_ENGINE_RAW, false);
                String tagPrefix = (timingStats != null) ? timingStats.toCompactToastTag() : "RAW ";

                Bitmap toSave = fullBmp;
                fullBmp = null;
                handOffDevelopedBitmapToSave(
                        handedOff, toSave, stem, techTag, tagPrefix, params, activeLut, shotExif,
                        gyro, refTimestampNs, refExposureNs, skewNs, timestampSource,
                        wd, hd, vw, vh, captureTx, captureTy, hasCaptureTxTy, !gpuDone, birdBoxNorm, callback);
            } catch (Exception e) {
                Log.e(TAG, "saveRawPipelineStill failed", e);
                dispatchSaveResult(callback, true, false, "RAW 顯影失敗: " + e.getMessage(), null);
            } finally {
                if (fullBmp != null) fullBmp.recycle();
            }
        }, () -> {
            if (snapshots != null) snapshots.clear();
        }, callback);
    }

    public void saveYuvPipelineStill(
            List<YuvProcessor.YuvFrameSnapshot> snapshots,
            RawProcessor.RawTimingStats timingStats,
            int stackMode,
            boolean isIsz,
            float expLiftEv,
            int iso,
            boolean usedZsl,
            int jpegOrient,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif shotExif,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            String baseName,
            SaveCallback callback) {
        saveYuvPipelineStill(
                snapshots, timingStats, stackMode, isIsz, expLiftEv, iso, usedZsl,
                jpegOrient, params, activeLut, shotExif, gyro,
                refTimestampNs, refExposureNs, skewNs, timestampSource,
                wd, hd, vw, vh, baseName, 0f, 0f, false, callback);
    }

    public void saveYuvPipelineStill(
            List<YuvProcessor.YuvFrameSnapshot> snapshots,
            RawProcessor.RawTimingStats timingStats,
            int stackMode,
            boolean isIsz,
            float expLiftEv,
            int iso,
            boolean usedZsl,
            int jpegOrient,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif shotExif,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            String baseName,
            float captureTx,
            float captureTy,
            boolean hasCaptureTxTy,
            SaveCallback callback) {
        saveYuvPipelineStill(
                snapshots, timingStats, stackMode, isIsz, expLiftEv, iso, usedZsl,
                jpegOrient, params, activeLut, shotExif, gyro,
                refTimestampNs, refExposureNs, skewNs, timestampSource,
                wd, hd, vw, vh, baseName, captureTx, captureTy, hasCaptureTxTy, null, callback);
    }

    public void saveYuvPipelineStill(
            List<YuvProcessor.YuvFrameSnapshot> snapshots,
            RawProcessor.RawTimingStats timingStats,
            int stackMode,
            boolean isIsz,
            float expLiftEv,
            int iso,
            boolean usedZsl,
            int jpegOrient,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif shotExif,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            String baseName,
            float captureTx,
            float captureTy,
            boolean hasCaptureTxTy,
            float[] birdBoxNorm,
            SaveCallback callback) {
        enqueueRawQueueTask(handedOff -> {
            String stem = resolveStem(baseName);
            Bitmap fullBmp = null;
            try {
                if (snapshots == null || snapshots.isEmpty()) {
                    dispatchSaveResult(callback, true, false, "YUV 管線未取得有效影格", null);
                    return;
                }
                int actualFrames = snapshots.size();
                int effColorProfile = params.applyLutToPhoto ? params.colorProfile : StabParams.COLOR_NATIVE;
                CubeLut effLut = params.applyLutToPhoto ? activeLut : null;
                boolean gpuDone = false;

                if (params.fastGpuPipeline) {
                    boolean want25MpGpu = params.superRes25Mp && (stackMode != StabParams.STACK_RAW_SINGLE);
                    Bitmap gpuBmp = GpuYuvProcessor.mergeAndDevelopYuvGpu(
                            snapshots, timingStats, expLiftEv, iso, jpegOrient,
                            effColorProfile, effLut, params.lutStrength, -1L, isIsz, want25MpGpu);
                    if (gpuBmp != null) {
                        snapshots.clear();
                        fullBmp = gpuBmp;
                        gpuDone = true;
                    }
                }
                if (!gpuDone) {
                    long tCpu0 = SystemClock.elapsedRealtime();
                    fullBmp = YuvProcessor.mergeAndDevelopYuvCpu(snapshots, expLiftEv, jpegOrient, -1L);
                    snapshots.clear();
                    if (timingStats != null) {
                        timingStats.mergeMs = SystemClock.elapsedRealtime() - tCpu0;
                        timingStats.usedGpuCompute = false;
                        timingStats.usedGpu = false;
                    }
                }
                if (fullBmp == null) {
                    dispatchSaveResult(callback, true, false, "YUV 合成失敗", null);
                    return;
                }

                fullBmp = applySuperRes25MpIfNeeded(fullBmp, stackMode, params);

                if (timingStats != null) {
                    timingStats.usedZsl = usedZsl;
                    CameraController.recordRawBenchmark(timingStats.toDiagLine());
                }

                boolean want25Mp = params.superRes25Mp && (stackMode != StabParams.STACK_RAW_SINGLE);
                String techTag = StabParams.buildPhotoTechSuffix(
                        stackMode, actualFrames, usedZsl, want25Mp, StabParams.MF_ENGINE_YUV, isIsz);
                String tagPrefix = (timingStats != null) ? timingStats.toCompactToastTag() : "YUV ";

                Bitmap toSave = fullBmp;
                fullBmp = null;
                handOffDevelopedBitmapToSave(
                        handedOff, toSave, stem, techTag, tagPrefix, params, activeLut, shotExif,
                        gyro, refTimestampNs, refExposureNs, skewNs, timestampSource,
                        wd, hd, vw, vh, captureTx, captureTy, hasCaptureTxTy, !gpuDone, birdBoxNorm, callback);
            } catch (Exception e) {
                Log.e(TAG, "saveYuvPipelineStill failed", e);
                dispatchSaveResult(callback, true, false, "YUV 顯影失敗: " + e.getMessage(), null);
            } finally {
                if (fullBmp != null) fullBmp.recycle();
            }
        }, () -> {
            if (snapshots != null) snapshots.clear();
        }, callback);
    }

    public void saveHybridPipelineStill(
            List<RawProcessor.RawFrameSnapshot> rawSnapshots,
            List<YuvProcessor.YuvFrameSnapshot> yuvSnapshots,
            RawProcessor.RawMetadata rawMeta,
            RawProcessor.RawTimingStats timingStats,
            int stackMode,
            float expLiftEv,
            int iso,
            int jpegOrient,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif shotExif,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            String baseName,
            SaveCallback callback) {
        saveHybridPipelineStill(
                rawSnapshots, yuvSnapshots, rawMeta, timingStats, stackMode, expLiftEv, iso,
                jpegOrient, params, activeLut, shotExif, gyro,
                refTimestampNs, refExposureNs, skewNs, timestampSource,
                wd, hd, vw, vh, baseName, 0f, 0f, false, callback);
    }

    public void saveHybridPipelineStill(
            List<RawProcessor.RawFrameSnapshot> rawSnapshots,
            List<YuvProcessor.YuvFrameSnapshot> yuvSnapshots,
            RawProcessor.RawMetadata rawMeta,
            RawProcessor.RawTimingStats timingStats,
            int stackMode,
            float expLiftEv,
            int iso,
            int jpegOrient,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif shotExif,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            String baseName,
            float captureTx,
            float captureTy,
            boolean hasCaptureTxTy,
            SaveCallback callback) {
        saveHybridPipelineStill(
                rawSnapshots, yuvSnapshots, rawMeta, timingStats, stackMode, expLiftEv, iso,
                jpegOrient, params, activeLut, shotExif, gyro,
                refTimestampNs, refExposureNs, skewNs, timestampSource,
                wd, hd, vw, vh, baseName, captureTx, captureTy, hasCaptureTxTy, null, callback);
    }

    public void saveHybridPipelineStill(
            List<RawProcessor.RawFrameSnapshot> rawSnapshots,
            List<YuvProcessor.YuvFrameSnapshot> yuvSnapshots,
            RawProcessor.RawMetadata rawMeta,
            RawProcessor.RawTimingStats timingStats,
            int stackMode,
            float expLiftEv,
            int iso,
            int jpegOrient,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif shotExif,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            String baseName,
            float captureTx,
            float captureTy,
            boolean hasCaptureTxTy,
            float[] birdBoxNorm,
            SaveCallback callback) {
        enqueueRawQueueTask(handedOff -> {
            String stem = resolveStem(baseName);
            Bitmap rawBmp = null;
            Bitmap yuvBmp = null;
            Bitmap fullBmp = null;
            try {
                if (rawSnapshots == null || rawSnapshots.isEmpty() || rawMeta == null) {
                    dispatchSaveResult(callback, true, false, "混合管線未取得有效 RAW 影格", null);
                    return;
                }
                int rawW = rawSnapshots.get(0).width;
                int rawH = rawSnapshots.get(0).height;
                int actualFrames = rawSnapshots.size();
                int[] refIdxOut = new int[]{0};
                boolean rawGpuDone = false;

                if (params.fastGpuPipeline) {
                    rawBmp = GpuRawProcessor.mergeAndDevelopRawGpu(
                            rawSnapshots, rawMeta, timingStats, 0, 0, rawW, rawH,
                            jpegOrient, StabParams.COLOR_NATIVE, null, 1.0f, refIdxOut);
                    rawGpuDone = (rawBmp != null);
                }
                if (!rawGpuDone) {
                    long tMerge0 = SystemClock.elapsedRealtime();
                    int[] coarse = rawSnapshots.size() >= 2
                            ? RawProcessor.estimateCoarseGlobalAlignment(rawSnapshots, rawMeta)
                            : new int[]{0};
                    refIdxOut[0] = coarse[0];
                    short[] b16 = RawProcessor.mergeRawFrames(rawSnapshots, rawMeta);
                    if (timingStats != null) {
                        timingStats.mergeMs = SystemClock.elapsedRealtime() - tMerge0;
                        timingStats.usedGpuCompute = false;
                    }
                    long tDev0 = SystemClock.elapsedRealtime();
                    if (params.fastGpuPipeline) {
                        rawBmp = GpuRawProcessor.renderRawToBitmapGpu(
                                b16, rawW, rawH, 0, 0, rawW, rawH,
                                rawMeta, jpegOrient, StabParams.COLOR_NATIVE, null, 1.0f);
                        rawGpuDone = (rawBmp != null);
                    }
                    if (!rawGpuDone) {
                        rawBmp = RawProcessor.developToBitmapCpu(b16, rawW, rawH, 0, 0, rawW, rawH, rawMeta, jpegOrient);
                    }
                    if (timingStats != null) {
                        timingStats.developMs = SystemClock.elapsedRealtime() - tDev0;
                        timingStats.usedGpu = rawGpuDone;
                    }
                }
                int safeRef = Math.max(0, Math.min(rawSnapshots.size() - 1, refIdxOut[0]));
                long chosenRefTsNs = rawSnapshots.get(safeRef).timestampNs;
                rawSnapshots.clear();

                long yuvMergeMs = 0L;
                long yuvDevMs = 0L;
                if (yuvSnapshots != null && !yuvSnapshots.isEmpty()) {
                    RawProcessor.RawTimingStats yuvStats = new RawProcessor.RawTimingStats(
                            "", "", "", actualFrames, yuvSnapshots.size(),
                            yuvSnapshots.get(0).width, yuvSnapshots.get(0).height, 0L, null, "");
                    boolean yuvGpuDone = false;
                    if (params.fastGpuPipeline) {
                        yuvBmp = GpuYuvProcessor.mergeAndDevelopYuvGpu(
                                yuvSnapshots, yuvStats, expLiftEv, iso, jpegOrient,
                                StabParams.COLOR_NATIVE, null, 1.0f, chosenRefTsNs);
                        yuvGpuDone = (yuvBmp != null);
                    }
                    if (!yuvGpuDone) {
                        long tY0 = SystemClock.elapsedRealtime();
                        yuvBmp = YuvProcessor.mergeAndDevelopYuvCpu(yuvSnapshots, expLiftEv, jpegOrient, chosenRefTsNs);
                        yuvStats.mergeMs = SystemClock.elapsedRealtime() - tY0;
                    }
                    yuvMergeMs = yuvStats.mergeMs;
                    yuvDevMs = yuvStats.developMs;
                    yuvSnapshots.clear();
                }

                int effColorProfile = params.applyLutToPhoto ? params.colorProfile : StabParams.COLOR_NATIVE;
                CubeLut effLut = params.applyLutToPhoto ? activeLut : null;
                boolean needCpuColor = false;

                if (rawBmp != null && yuvBmp != null
                        && rawBmp.getWidth() == yuvBmp.getWidth()
                        && rawBmp.getHeight() == yuvBmp.getHeight()) {
                    long tBlend0 = SystemClock.elapsedRealtime();
                    boolean gpuBlend = false;
                    if (params.fastGpuPipeline) {
                        fullBmp = GpuYuvProcessor.blendRawAndYuvGpu(
                                rawBmp, yuvBmp, effColorProfile, effLut, params.lutStrength);
                        gpuBlend = (fullBmp != null);
                    }
                    if (!gpuBlend) {
                        fullBmp = YuvProcessor.blendRawAndYuvCpu(rawBmp, yuvBmp);
                        needCpuColor = true;
                    }
                    rawBmp.recycle();
                    rawBmp = null;
                    yuvBmp.recycle();
                    yuvBmp = null;
                    if (timingStats != null) {
                        timingStats.mergeMs += yuvMergeMs;
                        timingStats.developMs += yuvDevMs + (SystemClock.elapsedRealtime() - tBlend0);
                    }
                } else if (rawBmp != null) {
                    fullBmp = rawBmp;
                    rawBmp = null;
                    needCpuColor = true;
                } else if (yuvBmp != null) {
                    fullBmp = yuvBmp;
                    yuvBmp = null;
                    needCpuColor = true;
                } else {
                    dispatchSaveResult(callback, true, false, "混合管線顯影失敗", null);
                    return;
                }

                fullBmp = applySuperRes25MpIfNeeded(fullBmp, stackMode, params);
                if (timingStats != null) {
                    timingStats.usedZsl = false;
                    CameraController.recordRawBenchmark(timingStats.toDiagLine());
                }

                boolean want25Mp = params.superRes25Mp && (stackMode != StabParams.STACK_RAW_SINGLE);
                String techTag = StabParams.buildPhotoTechSuffix(
                        stackMode, actualFrames, false, want25Mp, StabParams.MF_ENGINE_HYBRID, false);
                String tagPrefix = (timingStats != null) ? timingStats.toCompactToastTag() : "HYBRID ";

                Bitmap toSave = fullBmp;
                fullBmp = null;
                handOffDevelopedBitmapToSave(
                        handedOff, toSave, stem, techTag, tagPrefix, params, activeLut, shotExif,
                        gyro, refTimestampNs, refExposureNs, skewNs, timestampSource,
                        wd, hd, vw, vh, captureTx, captureTy, hasCaptureTxTy, needCpuColor, birdBoxNorm, callback);
            } catch (Exception e) {
                Log.e(TAG, "saveHybridPipelineStill failed", e);
                dispatchSaveResult(callback, true, false, "RAW+YUV 混合顯影失敗: " + e.getMessage(), null);
            } finally {
                if (rawBmp != null) rawBmp.recycle();
                if (yuvBmp != null) yuvBmp.recycle();
                if (fullBmp != null) fullBmp.recycle();
            }
        }, () -> {
            if (rawSnapshots != null) rawSnapshots.clear();
            if (yuvSnapshots != null) yuvSnapshots.clear();
        }, callback);
    }

    private void saveOrigAndOrCroppedBitmap(
            Bitmap fullBmp,
            String stem,
            String techTag,
            String tagPrefix,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif baseShotExif,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            float captureTx,
            float captureTy,
            boolean hasCaptureTxTy,
            boolean needCpuColor,
            float[] birdBoxNorm,
            SaveCallback callback) throws Exception {
        Bitmap origBmp = null;
        Bitmap cropBmp = null;
        try {
            int jw = fullBmp.getWidth();
            int jh = fullBmp.getHeight();
            float aspect = params.currentLongOverShortAspect();
            float effCropZ = params.effectiveCropZ();
            boolean canCrop = (effCropZ > 1.01f);
            int saveMode = params.photoCropSaveMode;

            float baseEquiv35 = params.currentEquivFocalMm() * params.tcFactor;
            ExifHelper.ShotExif origExif = ExifHelper.withCropAndEquiv(baseShotExif, baseEquiv35, 1.0f);
            ExifHelper.ShotExif cropExif = ExifHelper.withCropAndEquiv(baseShotExif, baseEquiv35 * effCropZ, effCropZ);

            int[] aspectRect = new int[4];
            StabMath.computeJpegAspectCropRect(jw, jh, aspect, aspectRect);

            if (canCrop && (saveMode == StabParams.PHOTO_SAVE_CROP_ONLY || saveMode == StabParams.PHOTO_SAVE_BOTH)) {
                int[] eisRect = new int[4];
                computeEisRectOnFullBitmap(
                        jw, jh, aspect, effCropZ, params, gyro,
                        refTimestampNs, refExposureNs, skewNs, timestampSource,
                        wd, hd, vw, vh, captureTx, captureTy, hasCaptureTxTy, eisRect);
                boolean needOrigAlso = (saveMode == StabParams.PHOTO_SAVE_BOTH);
                cropBmp = sliceBitmapRect(fullBmp, eisRect, needOrigAlso);
                if (needOrigAlso) {
                    origBmp = sliceBitmapRect(fullBmp, aspectRect, false);
                    if (origBmp != fullBmp) {
                        fullBmp.recycle();
                    }
                    fullBmp = null;

                    Bitmap oToSave = origBmp;
                    origBmp = null;
                    applyColorAndSaveBitmap(
                            oToSave, stem + "_" + techTag + "_ORIG", tagPrefix + "原圖 ",
                            params, activeLut, origExif, 0, ExifInterface.ORIENTATION_NORMAL, needCpuColor, false, null, null);

                    Bitmap cToSave = cropBmp;
                    cropBmp = null;
                    applyColorAndSaveBitmap(
                            cToSave, stem + "_" + techTag + "_CROP", tagPrefix + "原圖+裁切 ",
                            params, activeLut, cropExif, 0, ExifInterface.ORIENTATION_NORMAL, needCpuColor, true, birdBoxNorm, callback);
                    return;
                }

                if (cropBmp != fullBmp) {
                    fullBmp.recycle();
                }
                fullBmp = null;
                Bitmap cToSave = cropBmp;
                cropBmp = null;
                applyColorAndSaveBitmap(
                        cToSave, stem + "_" + techTag + "_CROP", tagPrefix + "裁切 ",
                        params, activeLut, cropExif, 0, ExifInterface.ORIENTATION_NORMAL, needCpuColor, true, birdBoxNorm, callback);
                return;
            }

            float[] origBurnBox = birdBoxNorm;
            if (canCrop && birdBoxNorm != null && birdBoxNorm.length >= 4
                    && params.birdTrackEnabled && params.birdTrackBurnIn) {
                int[] eisRect = new int[4];
                computeEisRectOnFullBitmap(
                        jw, jh, aspect, effCropZ, params, gyro,
                        refTimestampNs, refExposureNs, skewNs, timestampSource,
                        wd, hd, vw, vh, captureTx, captureTy, hasCaptureTxTy, eisRect);
                origBurnBox = new float[birdBoxNorm.length >= 5 ? 5 : 4];
                BirdTrackCore.mapPreviewBoxIntoOrigPhoto(birdBoxNorm, eisRect, aspectRect, origBurnBox);
                if (birdBoxNorm.length >= 5) {
                    origBurnBox[4] = birdBoxNorm[4];
                }
            }

            origBmp = sliceBitmapRect(fullBmp, aspectRect, false);
            if (origBmp != fullBmp) {
                fullBmp.recycle();
            }
            fullBmp = null;
            Bitmap oToSave = origBmp;
            origBmp = null;
            applyColorAndSaveBitmap(
                    oToSave, stem + "_" + techTag, tagPrefix,
                    params, activeLut, origExif, 0, ExifInterface.ORIENTATION_NORMAL, needCpuColor, true, origBurnBox, callback);
        } finally {
            if (cropBmp != null && cropBmp != fullBmp) cropBmp.recycle();
            if (origBmp != null && origBmp != fullBmp) origBmp.recycle();
            if (fullBmp != null) fullBmp.recycle();
        }
    }

    private static void computeEisRectOnFullBitmap(
            int jw,
            int jh,
            float aspect,
            float effCropZ,
            StabParams params,
            GyroStabilizer gyro,
            long refTimestampNs,
            long refExposureNs,
            long skewNs,
            int timestampSource,
            float wd,
            float hd,
            float vw,
            float vh,
            float captureTx,
            float captureTy,
            boolean hasCaptureTxTy,
            int[] outRect) {
        if (hasCaptureTxTy && wd > 0f && hd > 0f && vw > 0f && vh > 0f) {
            StabMath.computeJpegCropRect(jw, jh, wd, hd, vw, vh, effCropZ, captureTx, captureTy, outRect);
            return;
        }
        if (gyro != null && wd > 0f && hd > 0f && vw > 0f && vh > 0f) {
            long tRealtimeNs = FrameMeta.toRealtimeNs(refTimestampNs, timestampSource)
                    + refExposureNs / 2L
                    + skewNs / 2L
                    + (long) (params.timeOffsetMs * 1_000_000.0f);
            float[] corr = new float[3];
            float[] margins = new float[2];
            gyro.getCorrection(tRealtimeNs, wd, hd, vw, vh, params, corr, margins);
            StabMath.computeJpegCropRect(jw, jh, wd, hd, vw, vh, effCropZ, corr[0], corr[1], outRect);
            return;
        }
        int[] ar = new int[4];
        StabMath.computeJpegAspectCropRect(jw, jh, aspect, ar);
        int aw = ar[2] - ar[0];
        int ah = ar[3] - ar[1];
        int cw = Math.max(2, Math.min(jw, Math.round(aw / effCropZ) & ~1));
        int ch = Math.max(2, Math.min(jh, Math.round(ah / effCropZ) & ~1));
        int left = Math.max(0, (jw - cw) / 2);
        int top = Math.max(0, (jh - ch) / 2);
        outRect[0] = left;
        outRect[1] = top;
        outRect[2] = left + cw;
        outRect[3] = top + ch;
    }

    private static Bitmap sliceBitmapRect(Bitmap src, int[] rect, boolean forceSeparateCopy) {
        int jw = src.getWidth();
        int jh = src.getHeight();
        int cropW = Math.max(2, Math.min(jw - Math.max(0, rect[0]), rect[2] - rect[0]));
        int cropH = Math.max(2, Math.min(jh - Math.max(0, rect[1]), rect[3] - rect[1]));
        if (rect[0] == 0 && rect[1] == 0 && cropW == jw && cropH == jh) {
            if (!forceSeparateCopy) return src;
            Bitmap.Config cfg = src.getConfig() != null ? src.getConfig() : Bitmap.Config.ARGB_8888;
            return src.copy(cfg, false);
        }
        return Bitmap.createBitmap(src, Math.max(0, rect[0]), Math.max(0, rect[1]), cropW, cropH);
    }

    private void applyColorAndSaveBitmap(
            Bitmap baseBmp,
            String stem,
            String tagPrefix,
            StabParams params,
            CubeLut activeLut,
            ExifHelper.ShotExif shotExif,
            int containerRotDeg,
            int exifOrientation,
            boolean needCpuColor,
            boolean notifyResult,
            float[] birdBoxNorm,
            SaveCallback callback) throws Exception {
        Bitmap outputBmp = baseBmp;
        Bitmap styled = null;
        Bitmap thumb = null;
        try {
            if (needCpuColor && params.applyLutToPhoto) {
                boolean wantMasterSoft = (params.colorProfile == StabParams.COLOR_MASTER_SOFT);
                boolean wantCustomLut = (params.colorProfile == StabParams.COLOR_CUSTOM_LUT && activeLut != null);
                if (wantMasterSoft || wantCustomLut) {
                    if (params.fastGpuPipeline) {
                        styled = GpuPhotoProcessor.applyColorProfileGpu(
                                outputBmp, params.colorProfile, activeLut, params.lutStrength);
                    }
                    if (styled == null) {
                        styled = wantMasterSoft
                                ? CubeLut.applyMasterSoftToBitmap(outputBmp, params.lutStrength)
                                : activeLut.applyToBitmap(outputBmp, params.lutStrength);
                    }
                    if (styled != null) {
                        outputBmp = styled;
                    }
                }
            }
            if (birdBoxNorm != null && birdBoxNorm.length >= 4
                    && params.birdTrackEnabled && params.birdTrackBurnIn) {
                if (!outputBmp.isMutable()) {
                    Bitmap mutableCopy = outputBmp.copy(Bitmap.Config.ARGB_8888, true);
                    if (mutableCopy != null) {
                        if (styled != null && styled != baseBmp) {
                            styled.recycle();
                        }
                        styled = mutableCopy;
                        outputBmp = mutableCopy;
                    }
                }
                if (outputBmp.isMutable()) {
                    drawBirdBracketsOnBitmap(outputBmp, birdBoxNorm);
                }
            }

            int rawW = outputBmp.getWidth();
            int rawH = outputBmp.getHeight();
            int dispW = (containerRotDeg % 180 != 0) ? rawH : rawW;
            int dispH = (containerRotDeg % 180 != 0) ? rawW : rawH;
            double outMp = (rawW * (double) rawH) / 1_000_000.0;

            if (notifyResult || callback != null) {
                Bitmap rawThumb = makeCenterSquareThumb(outputBmp, 160);
                if (rawThumb != null && (containerRotDeg % 360) != 0) {
                    thumb = rotateBitmapDegrees(rawThumb, containerRotDeg);
                    if (thumb != rawThumb) rawThumb.recycle();
                } else {
                    thumb = rawThumb;
                }
            }

            ExifHelper.ShotExif jpegExif = ExifHelper.withOrientation(shotExif, exifOrientation);

            if (params.photoUsesHeic()) {
                try {
                    // HeifWriter writes irot atom when containerRotDeg != 0, so keep embedded EXIF orientation normal to prevent double rotation.
                    ExifHelper.ShotExif heicExif = (((containerRotDeg % 360) + 360) % 360 != 0)
                            ? ExifHelper.withOrientation(shotExif, ExifInterface.ORIENTATION_NORMAL)
                            : jpegExif;
                    String heicName = stem + ".heic";
                    Uri uri = saveBitmapAsHeic(outputBmp, heicName, heicExif, containerRotDeg);
                    dispatchSaveResult(
                            callback,
                            notifyResult,
                            true,
                            String.format(Locale.US, "已儲存 %sHEIC: %d×%d (%.1fMP)", tagPrefix, dispW, dispH, outMp),
                            new SavedMedia(uri, heicName, "image/heic", thumb));
                    return;
                } catch (Exception heicErr) {
                    Log.w(TAG, "HEIC save failed, fallback to JPEG", heicErr);
                    String jpgName = stem + ".jpg";
                    Uri uri = saveBitmapAsJpeg(outputBmp, jpgName, jpegExif);
                    dispatchSaveResult(
                            callback,
                            notifyResult,
                            true,
                            String.format(Locale.US, "HEIC失敗已轉存 %sJPG: %d×%d (%.1fMP)", tagPrefix, dispW, dispH, outMp),
                            new SavedMedia(uri, jpgName, "image/jpeg", thumb));
                    return;
                }
            }

            String fileName = stem + ".jpg";
            Uri uri = saveBitmapAsJpeg(outputBmp, fileName, jpegExif);
            dispatchSaveResult(
                    callback,
                    notifyResult,
                    true,
                    String.format(Locale.US, "已儲存 %sJPG: %d×%d (%.1fMP)", tagPrefix, dispW, dispH, outMp),
                    new SavedMedia(uri, fileName, "image/jpeg", thumb));
        } catch (Exception e) {
            if (thumb != null) thumb.recycle();
            throw e;
        } finally {
            if (styled != null && styled != baseBmp) styled.recycle();
            if (baseBmp != null) baseBmp.recycle();
        }
    }

    private static void drawBirdBracketsOnBitmap(Bitmap bmp, float[] normBox) {
        if (bmp == null || !bmp.isMutable() || normBox == null || normBox.length < 4) {
            return;
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float l = BirdTrackCore.clamp(Math.min(normBox[0], normBox[2]), 0f, 1f) * w;
        float t = BirdTrackCore.clamp(Math.min(normBox[1], normBox[3]), 0f, 1f) * h;
        float r = BirdTrackCore.clamp(Math.max(normBox[0], normBox[2]), 0f, 1f) * w;
        float b = BirdTrackCore.clamp(Math.max(normBox[1], normBox[3]), 0f, 1f) * h;
        float bw = r - l;
        float bh = b - t;
        if (bw < 12f || bh < 12f) {
            return;
        }
        float stroke = Math.max(4f, Math.min(w, h) * 0.005f);
        float arm = Math.max(stroke * 2.5f, Math.min(bw, bh) * 0.26f);
        float armX = Math.min(bw * 0.45f, arm);
        float armY = Math.min(bh * 0.45f, arm);

        Canvas canvas = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFF3B30);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(stroke);
        p.setStrokeCap(Paint.Cap.SQUARE);

        canvas.drawLine(l, t, l + armX, t, p);
        canvas.drawLine(l, t, l, t + armY, p);
        canvas.drawLine(r - armX, t, r, t, p);
        canvas.drawLine(r, t, r, t + armY, p);
        canvas.drawLine(l, b, l + armX, b, p);
        canvas.drawLine(l, b - armY, l, b, p);
        canvas.drawLine(r - armX, b, r, b, p);
        canvas.drawLine(r, b - armY, r, b, p);

        // Burn in confidence label ("BIRD XX%") matching preview HUD when score is present
        if (normBox.length >= 5 && normBox[4] >= 0f) {
            int pct = Math.max(0, Math.min(100, Math.round(normBox[4] * 100f)));
            String label = "BIRD " + pct + "%";
            Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setColor(0xFFFF3B30);
            float textSize = Math.max(24f, Math.min(w, h) * 0.022f);
            textPaint.setTextSize(textSize);
            textPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);

            Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            bgPaint.setColor(0xC0121212);
            bgPaint.setStyle(Paint.Style.FILL);

            float padH = textSize * 0.35f;
            float padV = textSize * 0.25f;
            float textW = textPaint.measureText(label);
            float tagW = textW + padH * 2f;
            float tagH = textSize + padV * 2f;
            float tagL = Math.max(stroke, Math.min(w - tagW - stroke, l));
            float tagT = (t - tagH - stroke >= stroke) ? (t - tagH - stroke) : Math.min(h - tagH - stroke, t + stroke);
            android.graphics.RectF bgRect = new android.graphics.RectF(tagL, tagT, tagL + tagW, tagT + tagH);
            canvas.drawRoundRect(bgRect, textSize * 0.22f, textSize * 0.22f, bgPaint);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float baselineY = tagT + (tagH - (fm.descent - fm.ascent)) * 0.5f - fm.ascent;
            canvas.drawText(label, tagL + padH, baselineY, textPaint);
        }
    }

    private static Bitmap rotateBitmapDegrees(Bitmap src, int degrees) {
        int d = ((degrees % 360) + 360) % 360;
        if (d == 0) return src;
        Matrix m = new Matrix();
        m.postRotate(d);
        return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
    }

    public void saveRawDng(
            Image rawImage,
            TotalCaptureResult captureResult,
            CameraCharacteristics chars,
            String baseName,
            int exifOrientation,
            SaveCallback callback) {
        rawExecutor.execute(() -> {
            String stem = (baseName != null && !baseName.isEmpty())
                    ? baseName
                    : ("PhoneBird_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date()));
            String fileName = stem + ".dng";
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng");
            values.put(MediaStore.Images.Media.RELATIVE_PATH, SAVE_REL_PATH);
            values.put(MediaStore.Images.Media.IS_PENDING, 1);

            Uri uri = null;
            try {
                uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) throw new IOException("無法建立 DNG MediaStore 項目");
                try (DngCreator dngCreator = new DngCreator(chars, captureResult);
                     OutputStream os = resolver.openOutputStream(uri)) {
                    if (os == null) throw new IOException("無法開啟 DNG 輸出串流");
                    dngCreator.setOrientation(exifOrientation);
                    dngCreator.writeImage(os, rawImage);
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                resolver.update(uri, done, null, null);
                if (callback != null) {
                    callback.onSaved(true, "已儲存 DNG: " + fileName, null);
                }
            } catch (Exception e) {
                Log.e(TAG, "saveRawDng failed", e);
                if (uri != null) {
                    try { resolver.delete(uri, null, null); } catch (Exception ignored) {}
                }
                if (callback != null) {
                    callback.onSaved(false, "DNG 儲存失敗: " + e.getMessage(), null);
                }
            } finally {
                rawImage.close();
            }
        });
    }

    public void shutdown() {
        try {
            rawPipelineExecutor.execute(GpuPhotoProcessor::releaseGlSession);
        } catch (RuntimeException ignored) {
            GpuPhotoProcessor.releaseGlSession();
        }
        executor.shutdown();
        rawExecutor.shutdown();
        rawPipelineExecutor.shutdown();
    }

    public static Bitmap makeCenterSquareThumb(Bitmap src, int size) {
        if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) return null;
        int w = src.getWidth();
        int h = src.getHeight();
        int side = Math.min(w, h);
        int x = (w - side) / 2;
        int y = (h - side) / 2;
        Bitmap square = (x == 0 && y == 0) ? src : Bitmap.createBitmap(src, x, y, side, side);
        Bitmap scaled = Bitmap.createScaledBitmap(square, size, size, true);
        if (square != src && square != scaled) {
            square.recycle();
        }
        return scaled;
    }

    private Uri saveBitmapAsJpeg(Bitmap bmp, String fileName, ExifHelper.ShotExif exif) throws IOException {
        byte[] jpegWithExif = ExifHelper.serializeBitmapJpegWithExif(context.getCacheDir(), bmp, 97, exif);
        return writeBytesToMediaStore(jpegWithExif, fileName, "image/jpeg");
    }

    private Uri saveBitmapAsHeic(Bitmap bmp, String fileName, ExifHelper.ShotExif exif, int rotationDeg) throws Exception {
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/heic");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, SAVE_REL_PATH);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);

        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) {
            throw new IOException("無法建立 HEIC MediaStore 項目");
        }
        byte[] exifBlock = ExifHelper.buildExifApp1Block(context.getCacheDir(), exif);
        ParcelFileDescriptor pfd = null;
        HeifWriter writer = null;
        try {
            pfd = resolver.openFileDescriptor(uri, "rw");
            if (pfd == null) throw new IOException("無法開啟 HEIC FileDescriptor");
            int normRot = ((rotationDeg % 360) + 360) % 360;
            HeifWriter.Builder builder = new HeifWriter.Builder(
                    pfd.getFileDescriptor(),
                    bmp.getWidth(),
                    bmp.getHeight(),
                    HeifWriter.INPUT_MODE_BITMAP)
                    .setQuality(98)
                    .setMaxImages(1);
            if (normRot != 0) {
                builder.setRotation(normRot);
            }
            writer = builder.build();
            writer.start();
            if (exifBlock != null && exifBlock.length > 0) {
                writer.addExifData(0, exifBlock, 0, exifBlock.length);
            }
            writer.addBitmap(bmp);
            writer.stop(5000L);
            writer.close();
            writer = null;
            pfd.close();
            pfd = null;

            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            return uri;
        } catch (Exception e) {
            if (writer != null) {
                try { writer.close(); } catch (Exception ignored) {}
            }
            if (pfd != null) {
                try { pfd.close(); } catch (Exception ignored) {}
            }
            try { resolver.delete(uri, null, null); } catch (Exception ignored) {}
            throw e;
        }
    }

    private Uri writeBytesToMediaStore(byte[] bytes, String fileName, String mimeType) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Images.Media.MIME_TYPE, mimeType);
        values.put(MediaStore.Images.Media.RELATIVE_PATH, SAVE_REL_PATH);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);

        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) {
            throw new IOException("無法建立 MediaStore 檔案");
        }
        try (OutputStream os = resolver.openOutputStream(uri)) {
            if (os == null) throw new IOException("無法開啟輸出串流");
            os.write(bytes);
        } catch (IOException e) {
            resolver.delete(uri, null, null);
            throw e;
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.Images.Media.IS_PENDING, 0);
        resolver.update(uri, done, null, null);
        return uri;
    }

    /**
     * Resolves simple CW rotation (0/90/180/270) for single-pass GPU rotate+crop.
     * Returns -1 if EXIF specifies a flip/mirror transform so caller uses Matrix fallback.
     */
    private static int resolveSimpleJpegRotationDeg(Bitmap decoded, byte[] jpegBytes, int expectedJpegOrient) {
        int deg = 0;
        try {
            ExifInterface exif = new ExifInterface(new ByteArrayInputStream(jpegBytes));
            int orient = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            switch (orient) {
                case ExifInterface.ORIENTATION_NORMAL:
                case ExifInterface.ORIENTATION_UNDEFINED:
                    deg = 0;
                    break;
                case ExifInterface.ORIENTATION_ROTATE_90:
                    deg = 90;
                    break;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    deg = 180;
                    break;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    deg = 270;
                    break;
                default:
                    return -1;
            }
        } catch (Exception ignored) {
            deg = 0;
        }
        if (expectedJpegOrient >= 0 && decoded.getWidth() >= decoded.getHeight()) {
            boolean wantLandscape = (expectedJpegOrient % 180 == 0);
            boolean gotLandscape = (deg == 0 || deg == 180);
            if (wantLandscape != gotLandscape) {
                deg = ((expectedJpegOrient % 360) + 360) % 360;
            }
        }
        return deg;
    }

    private static Bitmap applyExifOrientation(Bitmap src, byte[] jpegBytes) {
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try (ByteArrayInputStream bis = new ByteArrayInputStream(jpegBytes)) {
            ExifInterface exif = new ExifInterface(bis);
            orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException ignored) {
        }
        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90:
                m.postRotate(90);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                m.postRotate(180);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                m.postRotate(270);
                break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                m.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                m.postScale(1, -1);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                m.postRotate(90);
                m.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                m.postRotate(270);
                m.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_NORMAL:
            default:
                return src;
        }
        return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
    }
}

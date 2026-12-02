package com.phonebird.tele;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class VideoRecorder {
    private static final String TAG = "VideoRecorder";
    private static final int I_FRAME_INTERVAL = 1;
    private static final String SAVE_REL_PATH = Environment.DIRECTORY_DCIM + "/Camera";

    public static final class SavedVideoResult {
        public final Uri uri;
        public final String displayName;
        public final String mimeType;
        public final Bitmap thumbnail;

        public SavedVideoResult(Uri uri, String displayName, String mimeType, Bitmap thumbnail) {
            this.uri = uri;
            this.displayName = displayName;
            this.mimeType = mimeType;
            this.thumbnail = thumbnail;
        }
    }

    private final Context context;
    private MediaCodec encoder;
    private Surface inputSurface;
    private boolean ownsInputSurface = true;
    private MediaMuxer muxer;
    private ParcelFileDescriptor pfd;
    private Uri outputUri;
    private String displayName;
    private int trackIndex = -1;
    private boolean muxerStarted = false;
    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
    private volatile boolean stopDirectRequested = false;
    private Thread directDrainThread = null;

    private int logicalWidth = 1920;
    private int logicalHeight = 1080;
    private int codecWidth = 1920;
    private int codecHeight = 1080;
    private boolean swapRotate90 = false;
    private int orientationHint = 0;

    private long firstPtsUs = -1L;
    private long lastMuxPtsUs = -1L;

    public VideoRecorder(Context context) {
        this.context = context.getApplicationContext();
    }

    public int getLogicalWidth() { return logicalWidth; }
    public int getLogicalHeight() { return logicalHeight; }
    public int getCodecWidth() { return codecWidth; }
    public int getCodecHeight() { return codecHeight; }
    public boolean isSwapRotate90() { return swapRotate90; }

    public Surface prepare(
            int fps,
            boolean isPortrait,
            float longOverShortAspect,
            int videoRes,
            int codecType,
            int bitrateTier,
            StabParams paramsSnapshot,
            int actualStreamW,
            int actualStreamH,
            boolean hlgActive) throws IOException {
        boolean oversampleBoost = (paramsSnapshot != null
                && paramsSnapshot.videoOversample != StabParams.VSAMPLE_NATIVE);
        return prepareGlSurfaceInternal(
                fps, isPortrait, longOverShortAspect, videoRes, codecType, bitrateTier, oversampleBoost,
                codecTag -> {
                    String tsName = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                    String suffix = StabParams.buildVideoFileSuffix(
                            paramsSnapshot, actualStreamW, actualStreamH, hlgActive, codecTag);
                    return "PhoneBird_" + tsName + "_" + suffix + ".mp4";
                });
    }

    public Surface prepareSub(
            int fps,
            boolean isPortrait,
            float longOverShortAspect,
            int subVideoRes,
            int codecType,
            int bitrateTier,
            StabParams paramsSnapshot,
            String subLensTag) throws IOException {
        return prepareGlSurfaceInternal(
                fps, isPortrait, longOverShortAspect, subVideoRes, codecType, bitrateTier, false,
                codecTag -> {
                    String tsName = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                    String resTag = (subVideoRes == StabParams.VRES_4K ? "4K" : "1080p") + fps;
                    String eisTag = (paramsSnapshot != null && paramsSnapshot.eisMode == StabParams.EIS_OFF)
                            ? "EISoff"
                            : ((paramsSnapshot != null && paramsSnapshot.eisMode == StabParams.EIS_LOCKED)
                                    ? "EISlock"
                                    : "EISstd");
                    String tag = (subLensTag != null && !subLensTag.isEmpty()) ? subLensTag : "SUB";
                    return "PhoneBird_" + tsName + "_SUB_" + tag + "_" + resTag + "_" + eisTag + "_" + codecTag + ".mp4";
                });
    }

    private interface NameFactory {
        String build(String codecTag);
    }

    private Surface prepareGlSurfaceInternal(
            int fps,
            boolean isPortrait,
            float longOverShortAspect,
            int videoRes,
            int codecType,
            int bitrateTier,
            boolean oversampleBoost,
            NameFactory nameFactory) throws IOException {
        computeTargetDimensions(videoRes, longOverShortAspect, isPortrait);

        String mime = (codecType == StabParams.VCODEC_HEVC)
                ? MediaFormat.MIMETYPE_VIDEO_HEVC
                : MediaFormat.MIMETYPE_VIDEO_AVC;

        MediaCodecInfo.VideoCapabilities caps = findVideoCapabilities(mime);
        if (caps == null && !mime.equals(MediaFormat.MIMETYPE_VIDEO_AVC)) {
            mime = MediaFormat.MIMETYPE_VIDEO_AVC;
            caps = findVideoCapabilities(mime);
        }

        resolveCodecSizeAndOrientation(caps);
        int bitRate = computeBitrate(codecWidth, codecHeight, fps, mime, bitrateTier, caps, oversampleBoost);

        try {
            configureEncoder(mime, codecWidth, codecHeight, fps, bitRate);
        } catch (Exception e) {
            if (!mime.equals(MediaFormat.MIMETYPE_VIDEO_AVC)) {
                Log.w(TAG, "HEVC configure failed, falling back to AVC", e);
                mime = MediaFormat.MIMETYPE_VIDEO_AVC;
                caps = findVideoCapabilities(mime);
                resolveCodecSizeAndOrientation(caps);
                bitRate = computeBitrate(codecWidth, codecHeight, fps, mime, bitrateTier, caps, oversampleBoost);
                configureEncoder(mime, codecWidth, codecHeight, fps, bitRate);
            } else {
                throw new IOException("編碼器初始化失敗: " + e.getMessage(), e);
            }
        }

        String codecTag = mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC) ? "HEVC" : "AVC";
        displayName = nameFactory.build(codecTag);

        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, displayName);
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.RELATIVE_PATH, SAVE_REL_PATH);
        values.put(MediaStore.Video.Media.IS_PENDING, 1);

        ContentResolver resolver = context.getContentResolver();
        outputUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
        if (outputUri == null) {
            releaseAll(false);
            throw new IOException("無法建立 MediaStore 影片檔案");
        }
        pfd = resolver.openFileDescriptor(outputUri, "rw");
        if (pfd == null) {
            releaseAll(false);
            throw new IOException("無法開啟影片 FileDescriptor");
        }
        muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        if (orientationHint != 0) {
            muxer.setOrientationHint(orientationHint);
        }
        trackIndex = -1;
        muxerStarted = false;
        firstPtsUs = -1L;
        lastMuxPtsUs = -1L;
        return inputSurface;
    }

    public static Surface createPreconfiguredPersistentSurface(int width, int height, int fps, int codecType, int bitrateTier) throws IOException {
        Surface surface = MediaCodec.createPersistentInputSurface();
        String primaryMime = (codecType == StabParams.VCODEC_HEVC || width >= 3840)
                ? MediaFormat.MIMETYPE_VIDEO_HEVC
                : MediaFormat.MIMETYPE_VIDEO_AVC;
        MediaCodecInfo.VideoCapabilities primaryCaps = findVideoCapabilities(primaryMime);
        int primaryBitrate = computeBitrate(width, height, fps, primaryMime, bitrateTier, primaryCaps);
        MediaCodecInfo.VideoCapabilities avcCaps = findVideoCapabilities(MediaFormat.MIMETYPE_VIDEO_AVC);
        int avcBitrate = computeBitrate(width, height, fps, MediaFormat.MIMETYPE_VIDEO_AVC, bitrateTier, avcCaps);
        try {
            if (tryConfigurePersistentSurface(surface, primaryMime, width, height, fps, primaryBitrate)) {
                return surface;
            }
            if (!primaryMime.equals(MediaFormat.MIMETYPE_VIDEO_AVC)
                    && tryConfigurePersistentSurface(surface, MediaFormat.MIMETYPE_VIDEO_AVC, width, height, fps, avcBitrate)) {
                return surface;
            }
            if (tryConfigurePersistentSurface(surface, primaryMime, width, height, 30, primaryBitrate)) {
                return surface;
            }
            if (!primaryMime.equals(MediaFormat.MIMETYPE_VIDEO_AVC)
                    && tryConfigurePersistentSurface(surface, MediaFormat.MIMETYPE_VIDEO_AVC, width, height, 30, avcBitrate)) {
                return surface;
            }
            surface.release();
            throw new IOException("PersistentSurface 預配置失敗 (" + width + "x" + height + "@" + fps + ")");
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            try { surface.release(); } catch (Exception ignored) {}
            throw new IOException("PersistentSurface 初始化失敗: " + e.getMessage(), e);
        }
    }

    private static MediaFormat buildVideoFormat(String mime, int w, int h, int fps, int bitRate, boolean includeHighSpeedRates) {
        MediaFormat fmt = MediaFormat.createVideoFormat(mime, w, h);
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, Math.max(1, fps));
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL);
        if (fps >= 60) {
            fmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
            if (includeHighSpeedRates) {
                fmt.setInteger(MediaFormat.KEY_OPERATING_RATE, fps);
                fmt.setInteger(MediaFormat.KEY_CAPTURE_RATE, fps);
            }
        }
        return fmt;
    }

    private static void configureCodecWithHsFallback(MediaCodec codec, String mime, int w, int h, int fps, int bitRate) {
        try {
            codec.configure(buildVideoFormat(mime, w, h, fps, bitRate, fps >= 60), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        } catch (RuntimeException firstErr) {
            if (fps >= 60) {
                Log.w(TAG, "Encoder configure with operating/capture rate failed for " + fps + "fps, retrying", firstErr);
                codec.reset();
                codec.configure(buildVideoFormat(mime, w, h, fps, bitRate, false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            } else {
                throw firstErr;
            }
        }
    }

    private static boolean tryConfigurePersistentSurface(Surface surface, String mime, int w, int h, int fps, int bitRate) {
        MediaCodec tmp = null;
        try {
            tmp = MediaCodec.createEncoderByType(mime);
            configureCodecWithHsFallback(tmp, mime, w, h, fps, bitRate);
            tmp.setInputSurface(surface);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "tryConfigurePersistentSurface failed for " + mime + " " + w + "x" + h + "@" + fps, e);
            return false;
        } finally {
            if (tmp != null) {
                try { tmp.release(); } catch (Exception ignored) {}
            }
        }
    }

    public void prepareDirectHighSpeed(
            Surface persistentSurface,
            int width,
            int height,
            int fps,
            int orientHint,
            int codecType,
            int bitrateTier) throws IOException {
        prepareDirectInternal(persistentSurface, width, height, fps, orientHint, codecType, bitrateTier, null, "HsMuxDrain");
    }

    public void prepareDirectSurface(
            Surface persistentSurface,
            int width,
            int height,
            int fps,
            int orientHint,
            int codecType,
            int bitrateTier,
            String subLensTag) throws IOException {
        prepareDirectInternal(persistentSurface, width, height, fps, orientHint, codecType, bitrateTier, subLensTag, "SubMuxDrain");
    }

    private void prepareDirectInternal(
            Surface persistentSurface,
            int width,
            int height,
            int fps,
            int orientHint,
            int codecType,
            int bitrateTier,
            String subLensTag,
            String drainThreadName) throws IOException {
        if (persistentSurface == null || !persistentSurface.isValid()) {
            throw new IOException("直連編碼 Surface 無效");
        }
        logicalWidth = width;
        logicalHeight = height;
        codecWidth = width;
        codecHeight = height;
        swapRotate90 = false;
        this.orientationHint = orientHint;

        String mime = (codecType == StabParams.VCODEC_HEVC || width >= 3840)
                ? MediaFormat.MIMETYPE_VIDEO_HEVC
                : MediaFormat.MIMETYPE_VIDEO_AVC;
        MediaCodecInfo.VideoCapabilities caps = findVideoCapabilities(mime);
        if (caps == null && !mime.equals(MediaFormat.MIMETYPE_VIDEO_AVC)) {
            mime = MediaFormat.MIMETYPE_VIDEO_AVC;
            caps = findVideoCapabilities(mime);
        }
        int bitRate = computeBitrate(width, height, fps, mime, bitrateTier, caps);

        try {
            configureEncoderWithSurface(mime, width, height, fps, bitRate, persistentSurface);
        } catch (Exception e) {
            if (!mime.equals(MediaFormat.MIMETYPE_VIDEO_AVC)) {
                Log.w(TAG, "Direct HEVC configure failed, falling back to AVC", e);
                mime = MediaFormat.MIMETYPE_VIDEO_AVC;
                caps = findVideoCapabilities(mime);
                bitRate = computeBitrate(width, height, fps, mime, bitrateTier, caps);
                try {
                    configureEncoderWithSurface(mime, width, height, fps, bitRate, persistentSurface);
                } catch (Exception e2) {
                    throw new IOException("編碼器初始化失敗: " + e2.getMessage(), e2);
                }
            } else {
                throw new IOException("編碼器初始化失敗: " + e.getMessage(), e);
            }
        }

        String tsName = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String codecTag = mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC) ? "HEVC" : "AVC";
        if (subLensTag != null && !subLensTag.isEmpty()) {
            displayName = "PhoneBird_" + tsName + "_SUB_" + subLensTag + "_" + fps + "fps_" + codecTag + ".mp4";
        } else {
            displayName = "PhoneBird_" + tsName + "_" + fps + "fps_" + codecTag + ".mp4";
        }

        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, displayName);
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.RELATIVE_PATH, SAVE_REL_PATH);
        values.put(MediaStore.Video.Media.IS_PENDING, 1);

        ContentResolver resolver = context.getContentResolver();
        outputUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
        if (outputUri == null) {
            releaseAll(false);
            throw new IOException("無法建立 MediaStore 高速影片檔案");
        }
        pfd = resolver.openFileDescriptor(outputUri, "rw");
        if (pfd == null) {
            releaseAll(false);
            throw new IOException("無法開啟高速影片 FileDescriptor");
        }
        muxer = new MediaMuxer(pfd.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        if (orientationHint != 0) {
            muxer.setOrientationHint(orientationHint);
        }
        trackIndex = -1;
        muxerStarted = false;
        firstPtsUs = -1L;
        lastMuxPtsUs = -1L;
        stopDirectRequested = false;

        directDrainThread = new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
            while (!stopDirectRequested) {
                try {
                    drainEncoderWithTimeout(false, 5_000L);
                } catch (Exception e) {
                    if (!stopDirectRequested) {
                        Log.w(TAG, "HsMuxDrain error", e);
                    }
                    break;
                }
            }
        }, drainThreadName != null ? drainThreadName : "DirectMuxDrain");
        directDrainThread.start();
    }

    private void configureEncoderWithSurface(String mime, int w, int h, int fps, int bitRate, Surface persistentSurface) throws IOException {
        initEncoder(mime, w, h, fps, bitRate, persistentSurface);
    }

    private void configureEncoder(String mime, int w, int h, int fps, int bitRate) throws IOException {
        initEncoder(mime, w, h, fps, bitRate, null);
    }

    private void initEncoder(String mime, int w, int h, int fps, int bitRate, Surface persistentSurface) throws IOException {
        if (encoder != null) {
            try { encoder.release(); } catch (Exception ignored) {}
            encoder = null;
        }
        encoder = MediaCodec.createEncoderByType(mime);
        configureCodecWithHsFallback(encoder, mime, w, h, fps, bitRate);
        if (persistentSurface != null) {
            encoder.setInputSurface(persistentSurface);
            ownsInputSurface = false;
            inputSurface = null;
        } else {
            ownsInputSurface = true;
            inputSurface = encoder.createInputSurface();
        }
        encoder.start();
    }

    private void computeTargetDimensions(int videoRes, float aspect, boolean isPortrait) {
        int shortEdge = (videoRes == StabParams.VRES_4K) ? 2160 : 1080;

        int longEdge;
        if (Math.abs(aspect - (16f / 9f)) < 0.05f) {
            longEdge = (shortEdge == 2160) ? 3840 : 1920;
        } else if (Math.abs(aspect - (21f / 9f)) < 0.05f) {
            if (shortEdge == 2160) {
                longEdge = 3840;
                shortEdge = 1648;
            } else {
                longEdge = 2528;
            }
        } else if (Math.abs(aspect - (4f / 3f)) < 0.05f) {
            longEdge = round16(shortEdge * 4.0f / 3.0f);
        } else {
            // 1:1 square
            longEdge = round16(shortEdge);
            shortEdge = longEdge;
        }

        if (isPortrait) {
            logicalWidth = shortEdge;
            logicalHeight = longEdge;
        } else {
            logicalWidth = longEdge;
            logicalHeight = shortEdge;
        }
    }

    private void resolveCodecSizeAndOrientation(MediaCodecInfo.VideoCapabilities caps) {
        int tw = alignEven(logicalWidth);
        int th = alignEven(logicalHeight);
        if (caps == null || caps.isSizeSupported(tw, th)) {
            codecWidth = tw;
            codecHeight = th;
            swapRotate90 = false;
            orientationHint = 0;
            return;
        }
        if (tw < th && caps.isSizeSupported(th, tw)) {
            codecWidth = th;
            codecHeight = tw;
            swapRotate90 = true;
            orientationHint = 90;
            return;
        }
        // Try rounding to 16
        int tw16 = round16(tw);
        int th16 = round16(th);
        if (caps.isSizeSupported(tw16, th16)) {
            codecWidth = tw16;
            codecHeight = th16;
            logicalWidth = tw16;
            logicalHeight = th16;
            swapRotate90 = false;
            orientationHint = 0;
            return;
        }
        if (tw16 < th16 && caps.isSizeSupported(th16, tw16)) {
            codecWidth = th16;
            codecHeight = tw16;
            logicalWidth = tw16;
            logicalHeight = th16;
            swapRotate90 = true;
            orientationHint = 90;
            return;
        }
        // Safe fallback to 1920x1080 (with rotate if portrait)
        if (tw < th) {
            codecWidth = 1920;
            codecHeight = 1080;
            logicalWidth = 1080;
            logicalHeight = 1920;
            swapRotate90 = true;
            orientationHint = 90;
        } else {
            codecWidth = 1920;
            codecHeight = 1080;
            logicalWidth = 1920;
            logicalHeight = 1080;
            swapRotate90 = false;
            orientationHint = 0;
        }
    }

    private static MediaCodecInfo.VideoCapabilities findVideoCapabilities(String mime) {
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (!info.isEncoder()) continue;
                for (String type : info.getSupportedTypes()) {
                    if (type.equalsIgnoreCase(mime)) {
                        return info.getCapabilitiesForType(type).getVideoCapabilities();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static int computeBitrate(
            int w,
            int h,
            int fps,
            String mime,
            int tier,
            MediaCodecInfo.VideoCapabilities caps) {
        return computeBitrate(w, h, fps, mime, tier, caps, false);
    }

    private static int computeBitrate(
            int w,
            int h,
            int fps,
            String mime,
            int tier,
            MediaCodecInfo.VideoCapabilities caps,
            boolean oversampleBoost) {
        double base1080p30;
        if (tier == StabParams.VBITRATE_STD) {
            base1080p30 = 12_000_000.0;
        } else if (tier == StabParams.VBITRATE_ULTRA) {
            base1080p30 = 30_000_000.0;
        } else {
            base1080p30 = 18_000_000.0;
        }
        double pixelScale = (w * (double) h) / (1920.0 * 1080.0);
        double fpsScale = Math.pow(Math.max(24, fps) / 30.0, 0.75);
        double codecScale = mime.equals(MediaFormat.MIMETYPE_VIDEO_HEVC) ? 0.70 : 1.0;
        double osScale = oversampleBoost ? 1.35 : 1.0;
        int br = (int) Math.round(base1080p30 * pixelScale * fpsScale * codecScale * osScale);
        br = Math.max(4_000_000, Math.min(100_000_000, br));
        if (caps != null && caps.getBitrateRange() != null) {
            br = caps.getBitrateRange().clamp(br);
        }
        return br;
    }

    private static int round16(float v) {
        return Math.max(16, (Math.round(v / 16.0f)) * 16);
    }

    private static int alignEven(int v) {
        return Math.max(16, v & ~1);
    }

    public void drainEncoder(boolean endOfStream) {
        drainEncoderWithTimeout(endOfStream, endOfStream ? 10_000L : 0L);
    }

    private void drainEncoderWithTimeout(boolean endOfStream, long timeoutUs) {
        if (encoder == null) return;
        if (endOfStream) {
            try {
                encoder.signalEndOfInputStream();
            } catch (Exception e) {
                Log.w(TAG, "signalEndOfInputStream failed", e);
            }
        }

        int eosLoopLimit = 200;
        while (true) {
            if (!endOfStream && stopDirectRequested) {
                break;
            }
            int outIndex = encoder.dequeueOutputBuffer(bufferInfo, timeoutUs);
            if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream || --eosLoopLimit <= 0) {
                    break;
                }
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxerStarted) {
                    throw new RuntimeException("format changed twice");
                }
                MediaFormat newFormat = encoder.getOutputFormat();
                trackIndex = muxer.addTrack(newFormat);
                muxer.start();
                muxerStarted = true;
            } else if (outIndex >= 0) {
                ByteBuffer encodedData = encoder.getOutputBuffer(outIndex);
                if (encodedData == null) {
                    encoder.releaseOutputBuffer(outIndex, false);
                    continue;
                }
                if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    bufferInfo.size = 0;
                }
                if (bufferInfo.size > 0 && muxerStarted) {
                    encodedData.position(bufferInfo.offset);
                    encodedData.limit(bufferInfo.offset + bufferInfo.size);
                    if (firstPtsUs < 0) {
                        firstPtsUs = bufferInfo.presentationTimeUs;
                    }
                    long normPts = bufferInfo.presentationTimeUs - firstPtsUs;
                    if (normPts <= lastMuxPtsUs) {
                        normPts = lastMuxPtsUs + 1L;
                    }
                    lastMuxPtsUs = normPts;
                    bufferInfo.presentationTimeUs = normPts;
                    muxer.writeSampleData(trackIndex, encodedData, bufferInfo);
                }
                encoder.releaseOutputBuffer(outIndex, false);
                if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break;
                }
            }
        }
    }

    public SavedVideoResult stopAndFinish() {
        try {
            drainEncoder(true);
        } catch (Exception e) {
            Log.w(TAG, "drain on stop error", e);
        }
        boolean success = muxerStarted && lastMuxPtsUs >= 0;
        Uri committedUri = releaseAll(success);
        if (!success || committedUri == null) {
            return null;
        }
        Bitmap thumb = extractVideoThumb(committedUri);
        return new SavedVideoResult(committedUri, displayName, "video/mp4", thumb);
    }

    public SavedVideoResult stopAndFinishDirect() {
        stopDirectRequested = true;
        if (directDrainThread != null) {
            try {
                directDrainThread.join(1500L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            directDrainThread = null;
        }
        return stopAndFinish();
    }

    public void abort() {
        stopDirectRequested = true;
        if (directDrainThread != null) {
            try {
                directDrainThread.join(500L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            directDrainThread = null;
        }
        releaseAll(false);
    }

    private Bitmap extractVideoThumb(Uri uri) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(context, uri);
            Bitmap frame = mmr.getFrameAtTime(0);
            if (frame != null) {
                Bitmap thumb = PhotoSaver.makeCenterSquareThumb(frame, 160);
                if (thumb != frame) frame.recycle();
                return thumb;
            }
        } catch (Exception e) {
            Log.w(TAG, "extractVideoThumb failed", e);
        } finally {
            try { mmr.release(); } catch (Exception ignored) {}
        }
        return null;
    }

    private Uri releaseAll(boolean commitMedia) {
        if (encoder != null) {
            try { encoder.stop(); } catch (Exception ignored) {}
            try { encoder.release(); } catch (Exception ignored) {}
            encoder = null;
        }
        if (inputSurface != null) {
            if (ownsInputSurface) {
                try { inputSurface.release(); } catch (Exception ignored) {}
            }
            inputSurface = null;
        }
        if (muxer != null) {
            if (muxerStarted) {
                try {
                    muxer.stop();
                } catch (Exception e) {
                    Log.w(TAG, "muxer.stop failed", e);
                    commitMedia = false;
                }
            }
            try { muxer.release(); } catch (Exception ignored) {}
            muxer = null;
            muxerStarted = false;
        }
        if (pfd != null) {
            try { pfd.close(); } catch (Exception ignored) {}
            pfd = null;
        }
        Uri resultUri = null;
        if (outputUri != null) {
            ContentResolver resolver = context.getContentResolver();
            if (commitMedia) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Video.Media.IS_PENDING, 0);
                try {
                    resolver.update(outputUri, done, null, null);
                    resultUri = outputUri;
                } catch (Exception e) {
                    Log.w(TAG, "Failed to clear IS_PENDING", e);
                }
            } else {
                try { resolver.delete(outputUri, null, null); } catch (Exception ignored) {}
            }
            outputUri = null;
        }
        return resultUri;
    }
}

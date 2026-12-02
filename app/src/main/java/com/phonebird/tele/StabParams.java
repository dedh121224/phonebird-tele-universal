package com.phonebird.tele;

import java.util.Locale;

/**
 * Immutable snapshot of camera, stabilization, exposure, color, and bird-tracking settings.
 * Dynamically backed by {@link LensCatalog.DeviceProfile} for universal Android multi-camera support.
 */
public final class StabParams {
    public static final int MODE_PHOTO = 0;
    public static final int MODE_VIDEO = 1;

    public static final int DEFAULT_RAW_QUEUE_LIMIT = 3;
    public static final int MIN_RAW_QUEUE_LIMIT = 1;
    public static final int MAX_RAW_QUEUE_LIMIT = 6;

    public static final int DEFAULT_ZSL_WARM_TIMEOUT_SEC = 10;
    public static final int ZSL_WARM_ALWAYS_ON = 0;
    public static final int MIN_ZSL_WARM_TIMEOUT_SEC = 0;
    public static final int MAX_ZSL_WARM_TIMEOUT_SEC = 60;

    public static final float MIN_TC_FACTOR = 0.5f;
    public static final float MAX_TC_FACTOR = 30.0f;
    public static final float[] DEFAULT_TC_PRESETS = {1.0f, 1.7f, 3.5f};

    public static final int EIS_DAMPING_RESPONSIVE = 0;
    public static final int EIS_DAMPING_BALANCED = 1;
    public static final int EIS_DAMPING_CINEMATIC = 2;
    public static final int DEFAULT_EIS_DAMPING_PRESET = EIS_DAMPING_BALANCED;

    public static final int EIS_RS_STRIPS_16 = 16;
    public static final int EIS_RS_STRIPS_32 = 32;
    public static final int EIS_RS_STRIPS_64 = 64;
    public static final int DEFAULT_EIS_RS_STRIP_COUNT = EIS_RS_STRIPS_16;

    public static final float ROLL_STRENGTH_LOW = 0.4f;
    public static final float ROLL_STRENGTH_MID = 0.7f;
    public static final float ROLL_STRENGTH_HIGH = 1.0f;
    public static final float DEFAULT_ROLL_STRENGTH = ROLL_STRENGTH_HIGH;

    public static final int BIRD_TIER_ECO = 0;
    public static final int BIRD_TIER_BALANCED = 1;
    public static final int BIRD_TIER_PERFORMANCE = 2;
    public static final int DEFAULT_BIRD_TRACK_TIER = BIRD_TIER_BALANCED;
    public static final boolean DEFAULT_BIRD_TRACK_PREDICT_ENABLED = true;
    public static final boolean DEFAULT_PHOTO_PREVIEW_720P = false;
    public static final boolean DEFAULT_PREVIEW_SUPERSAMPLE_ENABLED = true;

    public static final int ACCESS_LOGICAL_ZOOM = 0;
    public static final int ACCESS_PHYSICAL_ID = 1;

    public static final int EIS_OFF = 0;
    public static final int EIS_STANDARD = 1;
    public static final int EIS_LOCKED = 2;

    public static final int COMP_RESIDUAL = 0;
    public static final int COMP_FULL = 1;

    public static final int ASPECT_4_3 = 0;
    public static final int ASPECT_3_2 = 1;
    public static final int ASPECT_16_9 = 2;
    public static final int ASPECT_1_1 = 3;

    public static final int FMT_JPG = 0;
    public static final int FMT_HEIC = 1;
    public static final int FMT_RAW_JPG = 2;
    public static final int FMT_RAW_HEIC = 3;

    public static final int PHOTO_SAVE_ORIG_ONLY = 0;
    public static final int PHOTO_SAVE_CROP_ONLY = 1;
    public static final int PHOTO_SAVE_BOTH = 2;

    public static final int STACK_SINGLE = 0;
    public static final int STACK_RAW_SINGLE = 4;
    public static final int STACK_RAW_MFNR = 5;
    public static final int STACK_RAW_HDR_GCAM = 6;

    public static final int MF_ENGINE_RAW = 0;
    public static final int MF_ENGINE_YUV = 1;
    public static final int MF_ENGINE_HYBRID = 2;

    public static final int VASPECT_16_9 = 0;
    public static final int VASPECT_4_3 = 1;
    public static final int VASPECT_21_9 = 2;
    public static final int VASPECT_1_1 = 3;

    public static final int VRES_4K = 0;
    public static final int VRES_1080P = 1;

    public static final int VCODEC_HEVC = 0;
    public static final int VCODEC_AVC = 1;

    public static final int VBITRATE_STD = 0;
    public static final int VBITRATE_HIGH = 1;
    public static final int VBITRATE_ULTRA = 2;

    public static final int VSAMPLE_NATIVE = 0;
    public static final int VSAMPLE_4K_16_9 = 1;
    public static final int VSAMPLE_8K_16_9 = 2;

    public static final int EDGE_OFF = 0;
    public static final int EDGE_FAST = 1;
    public static final int EDGE_HQ = 2;
    public static final int EDGE_AUTO = 3;

    public static final int NR_MINIMAL = 0;
    public static final int NR_OFF = 1;
    public static final int NR_FAST = 2;
    public static final int NR_HQ = 3;
    public static final int NR_AUTO = 4;

    public static final int COLOR_NATIVE = 0;
    public static final int COLOR_MASTER_SOFT = 1;
    public static final int COLOR_CUSTOM_LUT = 2;

    public static final int VSTAB_OFF = 0;
    public static final int VSTAB_ON = 1;
    public static final int VSTAB_PREVIEW = 2;

    public static final int[] ISO_STOPS = {
            100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250,
            1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800, 16000
    };

    public static final long[] SHUTTER_NS_STOPS = {
            125_000L,       // 1/8000s
            156_250L,       // 1/6400s
            200_000L,       // 1/5000s
            250_000L,       // 1/4000s
            312_500L,       // 1/3200s
            400_000L,       // 1/2500s
            500_000L,       // 1/2000s
            625_000L,       // 1/1600s
            800_000L,       // 1/1250s
            1_000_000L,     // 1/1000s
            1_250_000L,     // 1/800s
            1_562_500L,     // 1/640s
            2_000_000L,     // 1/500s
            2_500_000L,     // 1/400s
            3_125_000L,     // 1/320s
            4_000_000L,     // 1/250s
            5_000_000L,     // 1/200s
            6_250_000L,     // 1/160s
            8_000_000L,     // 1/125s
            10_000_000L,    // 1/100s
            12_500_000L,    // 1/80s
            16_666_667L,    // 1/60s
            20_000_000L,    // 1/50s
            25_000_000L,    // 1/40s
            33_333_333L,    // 1/30s
            40_000_000L,    // 1/25s
            50_000_000L,    // 1/20s
            66_666_667L,    // 1/15s
            100_000_000L,   // 1/10s
            125_000_000L,   // 1/8s
            250_000_000L,   // 1/4s
            500_000_000L,   // 0.5s
            1_000_000_000L  // 1.0s
    };

    public static final int EV_THIRD_MIN = -9;
    public static final int EV_THIRD_MAX = 9;
    public static final int EV_STOP_COUNT = EV_THIRD_MAX - EV_THIRD_MIN + 1;

    public final LensCatalog.DeviceProfile deviceProfile;
    public final int captureMode;
    public final int activeSlot;
    private final int[] slotAccessModes;
    private final String[] slotPhysicalIds;
    private final float[] slotPhysicalZooms;
    private final float[] slotLogicalZooms;
    private final float[] slotEquivFocals;

    // Photo settings
    public final int photoAspect;
    public final int photoResW;
    public final int photoResH;
    public final int photoFormat;
    public final int photoCropSaveMode;
    public final int photoStackMode;
    public final int photoStackFrames;
    public final boolean zslRingEnabled;
    public final int zslWarmTimeoutSec;
    public final boolean superRes25Mp;
    public final boolean fastGpuPipeline;
    public final int rawQueueLimit;
    public final int photoMfEngine;

    // Video settings
    public final int videoAspect;
    public final int videoRes;
    public final int videoFps;
    public final int videoCodec;
    public final int videoBitrateTier;
    public final boolean videoHlg10Input;
    public final int videoOversample;

    // Quality & Color
    public final int edgeMode;
    public final int nrMode;
    public final boolean tonemapSoft;
    public final int colorProfile;
    public final String lutFilePath;
    public final String lutDisplayName;
    public final float lutStrength;
    public final boolean applyLutToPhoto;

    // Hardware & Preview
    public final int targetFps;
    public final boolean oisEnabled;
    public final int videoStabMode;
    public final int previewRotOverride;

    // Stabilization
    public final float tcFactor;
    public final float cropZ;
    public final int eisMode;
    public final float gainFine;
    public final int compMode;
    public final float timeOffsetMs;
    public final boolean invertX;
    public final boolean invertY;
    public final boolean invertRoll;
    public final boolean rollEnabled;
    public final float rollStrength;
    public final boolean eisDampedBiasEnabled;
    public final boolean eisRsStripsEnabled;
    public final int eisRsStripCount;
    public final boolean eisVisualHybridEnabled;
    public final int eisDampingPreset;
    public final boolean advancedEisEnabled;

    // Exposure & Focus & HUD
    public final boolean isoAuto;
    public final int manualIso;
    public final boolean shutterAuto;
    public final long manualShutterNs;
    public final boolean evAuto;
    public final float evBias;
    public final boolean manualFocus;
    public final float focusDist;
    public final boolean showOverlay;

    // Bird Subject Tracking & Auto-Focus
    public final boolean birdTrackEnabled;
    public final int birdTrackTier;
    public final boolean birdTrackBurnIn;
    public final boolean birdTrackPredictEnabled;
    public final boolean photoPreview720p;
    public final boolean previewSupersampleEnabled;

    public StabParams(
            LensCatalog.DeviceProfile deviceProfile,
            int captureMode,
            int activeSlot,
            int[] slotAccessModes,
            String[] slotPhysicalIds,
            float[] slotPhysicalZooms,
            float[] slotLogicalZooms,
            float[] slotEquivFocals,
            int photoAspect,
            int photoResW,
            int photoResH,
            int photoFormat,
            int photoCropSaveMode,
            int photoStackMode,
            int photoStackFrames,
            boolean zslRingEnabled,
            int zslWarmTimeoutSec,
            boolean superRes25Mp,
            boolean fastGpuPipeline,
            int rawQueueLimit,
            int photoMfEngine,
            int videoAspect,
            int videoRes,
            int videoFps,
            int videoCodec,
            int videoBitrateTier,
            boolean videoHlg10Input,
            int videoOversample,
            int edgeMode,
            int nrMode,
            boolean tonemapSoft,
            int colorProfile,
            String lutFilePath,
            String lutDisplayName,
            float lutStrength,
            boolean applyLutToPhoto,
            int targetFps,
            boolean oisEnabled,
            int videoStabMode,
            int previewRotOverride,
            float tcFactor,
            float cropZ,
            int eisMode,
            float gainFine,
            int compMode,
            float timeOffsetMs,
            boolean invertX,
            boolean invertY,
            boolean invertRoll,
            boolean rollEnabled,
            boolean eisDampedBiasEnabled,
            boolean eisRsStripsEnabled,
            boolean eisVisualHybridEnabled,
            int eisDampingPreset,
            boolean isoAuto,
            int manualIso,
            boolean shutterAuto,
            long manualShutterNs,
            boolean evAuto,
            float evBias,
            boolean manualFocus,
            float focusDist,
            boolean showOverlay,
            boolean birdTrackEnabled,
            int birdTrackTier,
            boolean birdTrackBurnIn,
            int eisRsStripCount,
            float rollStrength,
            boolean birdTrackPredictEnabled,
            boolean photoPreview720p,
            boolean previewSupersampleEnabled) {
        this.deviceProfile = (deviceProfile != null && deviceProfile.slotCount() > 0)
                ? deviceProfile
                : LensCatalog.createFallbackProfile();
        int sc = this.deviceProfile.slotCount();
        this.captureMode = (captureMode == MODE_VIDEO) ? MODE_VIDEO : MODE_PHOTO;
        this.activeSlot = this.deviceProfile.normalizeSlot(activeSlot);
        this.slotAccessModes = copyOrDefaultInt(slotAccessModes, sc, this.deviceProfile);
        this.slotPhysicalIds = copyOrDefaultStr(slotPhysicalIds, sc, this.deviceProfile);
        this.slotPhysicalZooms = copyOrDefaultFloat(slotPhysicalZooms, sc, this.deviceProfile, 0);
        this.slotLogicalZooms = copyOrDefaultFloat(slotLogicalZooms, sc, this.deviceProfile, 1);
        this.slotEquivFocals = copyOrDefaultFloat(slotEquivFocals, sc, this.deviceProfile, 2);

        this.photoAspect = photoAspect;
        this.photoResW = photoResW;
        this.photoResH = photoResH;
        this.photoFormat = photoFormat;
        this.photoCropSaveMode = (photoCropSaveMode == PHOTO_SAVE_CROP_ONLY || photoCropSaveMode == PHOTO_SAVE_BOTH)
                ? photoCropSaveMode
                : PHOTO_SAVE_ORIG_ONLY;
        this.photoStackMode = normalizePhotoStackMode(photoStackMode);
        this.photoStackFrames = normalizeStackFrames(photoStackFrames);
        this.zslRingEnabled = zslRingEnabled;
        this.zslWarmTimeoutSec = normalizeZslWarmTimeoutSec(zslWarmTimeoutSec);
        this.superRes25Mp = superRes25Mp;
        this.fastGpuPipeline = fastGpuPipeline;
        this.rawQueueLimit = normalizeRawQueueLimit(rawQueueLimit);
        this.photoMfEngine = normalizePhotoMfEngine(photoMfEngine);

        this.videoAspect = videoAspect;
        this.videoRes = videoRes;
        this.videoFps = videoFps;
        this.videoCodec = videoCodec;
        this.videoBitrateTier = videoBitrateTier;
        this.videoHlg10Input = videoHlg10Input;
        this.videoOversample = videoOversample;

        this.edgeMode = edgeMode;
        this.nrMode = nrMode;
        this.tonemapSoft = tonemapSoft;
        this.colorProfile = colorProfile;
        this.lutFilePath = lutFilePath != null ? lutFilePath : "";
        this.lutDisplayName = lutDisplayName != null ? lutDisplayName : "";
        this.lutStrength = StabMath.clamp(lutStrength, 0f, 1f);
        this.applyLutToPhoto = applyLutToPhoto;

        this.targetFps = targetFps;
        this.oisEnabled = oisEnabled;
        this.videoStabMode = videoStabMode;
        this.previewRotOverride = previewRotOverride;

        this.tcFactor = normalizeTcFactor(tcFactor);
        this.cropZ = cropZ;
        this.eisMode = eisMode;
        this.gainFine = gainFine;
        this.compMode = compMode;
        this.timeOffsetMs = timeOffsetMs;
        this.invertX = invertX;
        this.invertY = invertY;
        this.invertRoll = invertRoll;
        this.rollEnabled = rollEnabled;
        this.rollStrength = normalizeRollStrength(rollStrength);
        this.eisDampedBiasEnabled = eisDampedBiasEnabled;
        this.eisRsStripsEnabled = eisRsStripsEnabled;
        this.eisRsStripCount = normalizeEisRsStripCount(eisRsStripCount);
        this.eisVisualHybridEnabled = eisVisualHybridEnabled;
        this.eisDampingPreset = normalizeEisDampingPreset(eisDampingPreset);
        this.advancedEisEnabled = eisDampedBiasEnabled || eisRsStripsEnabled || eisVisualHybridEnabled;

        this.isoAuto = isoAuto;
        this.manualIso = Math.max(25, manualIso);
        this.shutterAuto = shutterAuto;
        this.manualShutterNs = Math.max(10_000L, manualShutterNs);
        this.evAuto = evAuto;
        this.evBias = snapEvToThirdStop(evBias);
        this.manualFocus = manualFocus;
        this.focusDist = focusDist;
        this.showOverlay = showOverlay;
        this.birdTrackEnabled = birdTrackEnabled;
        this.birdTrackTier = normalizeBirdTrackTier(birdTrackTier);
        this.birdTrackBurnIn = birdTrackBurnIn;
        this.birdTrackPredictEnabled = birdTrackPredictEnabled;
        this.photoPreview720p = photoPreview720p;
        this.previewSupersampleEnabled = previewSupersampleEnabled;
    }

    private static int[] copyOrDefaultInt(int[] src, int n, LensCatalog.DeviceProfile prof) {
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            out[i] = (src != null && i < src.length) ? src[i] : prof.getSlot(i).defaultAccessMode;
        }
        return out;
    }

    private static String[] copyOrDefaultStr(String[] src, int n, LensCatalog.DeviceProfile prof) {
        String[] out = new String[n];
        for (int i = 0; i < n; i++) {
            String v = (src != null && i < src.length) ? src[i] : prof.getSlot(i).defaultPhysicalId;
            out[i] = v != null ? v : "";
        }
        return out;
    }

    private static float[] copyOrDefaultFloat(float[] src, int n, LensCatalog.DeviceProfile prof, int which) {
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            if (src != null && i < src.length && Float.isFinite(src[i]) && src[i] > 0f) {
                out[i] = src[i];
            } else {
                LensCatalog.SlotSpec s = prof.getSlot(i);
                out[i] = (which == 0) ? s.defaultPhysicalZoom
                        : ((which == 1) ? s.defaultLogicalZoom : s.equivFocalMm);
            }
        }
        return out;
    }

    public int lensCount() {
        return deviceProfile.lensCount();
    }

    public int slotCount() {
        return deviceProfile.slotCount();
    }

    public String logicalBackCameraId() {
        return deviceProfile.logicalBackCameraId;
    }

    public int activeLens() {
        return deviceProfile.lensForSlot(activeSlot);
    }

    public int[] slotsForLens(int lens) {
        return deviceProfile.slotsForLens(lens);
    }

    public int nextSlotForLens(int lens, int currentSlot) {
        return deviceProfile.nextSlotForLens(lens, currentSlot);
    }

    public float nativeLogicalZoomForLens(int lens) {
        return deviceProfile.nativeLogicalZoomForLens(lens);
    }

    public boolean currentLensHasHardwareOis() {
        LensCatalog.LensSpec l = deviceProfile.getLens(activeLens());
        return l != null && l.hasOis;
    }

    public int currentAccessMode() {
        return slotAccessModes[activeSlot];
    }

    public String currentPhysicalId() {
        String s = slotPhysicalIds[activeSlot];
        return s != null ? s : "";
    }

    public float currentPhysicalZoomRatio() {
        return slotPhysicalZooms[activeSlot];
    }

    public float currentLogicalZoomRatio() {
        return slotLogicalZooms[activeSlot];
    }

    public float currentTargetZoomRatio() {
        return currentAccessMode() == ACCESS_PHYSICAL_ID
                ? slotPhysicalZooms[activeSlot]
                : slotLogicalZooms[activeSlot];
    }

    public float currentEquivFocalMm() {
        return slotEquivFocals[activeSlot];
    }

    public float slotEquivFocalMm(int slot) {
        return slotEquivFocals[deviceProfile.normalizeSlot(slot)];
    }

    public String physicalIdForSlot(int slot) {
        String s = slotPhysicalIds[deviceProfile.normalizeSlot(slot)];
        return s != null ? s : "";
    }

    public String activeLensLabel() {
        LensCatalog.LensSpec l = deviceProfile.getLens(activeLens());
        return (l != null ? l.shortLabel : "1X") + " 鏡頭";
    }

    public String currentSlotLabel() {
        return String.format(Locale.US, "%.0fmm", currentEquivFocalMm());
    }

    public String slotButtonLabel(int slot) {
        int s = deviceProfile.normalizeSlot(slot);
        float f = slotEquivFocals[s];
        float baseLogical = Math.max(0.1f, deviceProfile.nativeLogicalZoomForLens(deviceProfile.lensForSlot(s)));
        float z = slotAccessModes[s] == ACCESS_PHYSICAL_ID
                ? slotPhysicalZooms[s]
                : (slotLogicalZooms[s] / baseLogical);
        String zStr = Math.abs(z - Math.round(z)) < 0.05f
                ? String.format(Locale.US, "%dx", Math.round(z))
                : String.format(Locale.US, "%.1fx", z);
        return String.format(Locale.US, "%.0fmm (%s)", f, zStr);
    }

    public String lensButtonLabel(int lens, int slot, boolean isActive) {
        LensCatalog.LensSpec l = deviceProfile.getLens(lens);
        String prefix = (l != null) ? l.shortLabel : "1X";
        float f = slotEquivFocalMm(slot);
        return String.format(Locale.US, "%s\n%.0fmm", prefix, f);
    }

    public static int normalizeRawQueueLimit(int limit) {
        return Math.max(MIN_RAW_QUEUE_LIMIT, Math.min(MAX_RAW_QUEUE_LIMIT, limit));
    }

    public boolean isEffectiveOisEnabled() {
        return oisEnabled;
    }

    public String videoStabLabel() {
        switch (videoStabMode) {
            case VSTAB_ON: return "影片防抖 (1)";
            case VSTAB_PREVIEW: return "預覽防抖 (2)";
            case VSTAB_OFF:
            default: return "關閉 (0)";
        }
    }

    public int effectiveEisMode() {
        return eisMode;
    }

    public static float normalizeTcFactor(float tc) {
        if (!Float.isFinite(tc)) {
            return 1.0f;
        }
        return StabMath.clamp(tc, MIN_TC_FACTOR, MAX_TC_FACTOR);
    }

    public static String formatTcFactor(float tc) {
        float norm = normalizeTcFactor(tc);
        if (norm >= 10.0f) {
            if (Math.abs(norm - Math.round(norm)) < 0.05f) {
                return String.format(Locale.US, "%d", Math.round(norm));
            }
            return String.format(Locale.US, "%.1f", norm);
        }
        return String.format(Locale.US, "%.2g", norm);
    }

    public static int normalizeEisDampingPreset(int preset) {
        if (preset == EIS_DAMPING_RESPONSIVE || preset == EIS_DAMPING_CINEMATIC) {
            return preset;
        }
        return EIS_DAMPING_BALANCED;
    }

    public String eisDampingPresetLabel() {
        switch (eisDampingPreset) {
            case EIS_DAMPING_RESPONSIVE: return "靈敏";
            case EIS_DAMPING_CINEMATIC: return "柔順";
            case EIS_DAMPING_BALANCED:
            default: return "均衡";
        }
    }

    public static int normalizeEisRsStripCount(int count) {
        if (count == EIS_RS_STRIPS_32 || count == EIS_RS_STRIPS_64) {
            return count;
        }
        return DEFAULT_EIS_RS_STRIP_COUNT;
    }

    public static float normalizeRollStrength(float strength) {
        if (!Float.isFinite(strength)) {
            return DEFAULT_ROLL_STRENGTH;
        }
        if (Math.abs(strength - ROLL_STRENGTH_LOW) < 0.05f) {
            return ROLL_STRENGTH_LOW;
        }
        if (Math.abs(strength - ROLL_STRENGTH_MID) < 0.05f) {
            return ROLL_STRENGTH_MID;
        }
        if (Math.abs(strength - ROLL_STRENGTH_HIGH) < 0.05f) {
            return ROLL_STRENGTH_HIGH;
        }
        return DEFAULT_ROLL_STRENGTH;
    }

    public static int normalizeBirdTrackTier(int tier) {
        if (tier == BIRD_TIER_ECO || tier == BIRD_TIER_PERFORMANCE) {
            return tier;
        }
        return BIRD_TIER_BALANCED;
    }

    public String birdTrackTierLabel() {
        switch (birdTrackTier) {
            case BIRD_TIER_ECO: return "省電";
            case BIRD_TIER_PERFORMANCE: return "高速";
            case BIRD_TIER_BALANCED:
            default: return "均衡";
        }
    }

    public static int resolveLinkedVideoStabMode(int prevEisMode, int nextEisMode, int currentVideoStabMode) {
        if (nextEisMode == EIS_OFF) {
            return VSTAB_PREVIEW;
        }
        if (prevEisMode == EIS_OFF) {
            return VSTAB_OFF;
        }
        return currentVideoStabMode;
    }

    /**
     * Hardware Camera2 video/preview stabilization introduces a large sensor FOV crop (~1.2x-1.35x)
     * in HAL. It must only be enabled for live video mode, never in photo mode or still captures.
     */
    public boolean shouldApplyHardwareVideoStab(boolean forStill) {
        return !forStill && captureMode == MODE_VIDEO;
    }

    public static float[] parseTcPresetsCsv(String csv) {
        java.util.List<Float> vals = new java.util.ArrayList<>();
        if (csv != null && !csv.trim().isEmpty()) {
            String[] tokens = csv.split("[,，;；\\s/]+");
            for (String tok : tokens) {
                String s = tok.trim().replace("x", "").replace("X", "");
                if (s.isEmpty()) continue;
                try {
                    float v = Float.parseFloat(s);
                    if (Float.isNaN(v) || Float.isInfinite(v)) continue;
                    v = normalizeTcFactor(v);
                    boolean dup = false;
                    for (int i = 0; i < vals.size(); i++) {
                        if (Math.abs(vals.get(i) - v) < 0.015f) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        vals.add(v);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (vals.isEmpty()) {
            return DEFAULT_TC_PRESETS.clone();
        }
        boolean hasOne = false;
        for (int i = 0; i < vals.size(); i++) {
            if (Math.abs(vals.get(i) - 1.0f) < 0.015f) {
                hasOne = true;
                break;
            }
        }
        if (!hasOne) {
            vals.add(1.0f);
        }
        java.util.Collections.sort(vals);
        int count = Math.min(10, vals.size());
        float[] out = new float[count];
        for (int i = 0; i < count; i++) {
            out[i] = vals.get(i);
        }
        return out;
    }

    public static String formatTcPresetsCsv(float[] presets) {
        float[] src = (presets != null && presets.length > 0) ? presets : DEFAULT_TC_PRESETS;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < src.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(formatTcFactor(src[i]));
        }
        return sb.toString();
    }

    public static String formatTcPresetsDisplay(float[] presets) {
        float[] src = (presets != null && presets.length > 0) ? presets : DEFAULT_TC_PRESETS;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < src.length; i++) {
            if (i > 0) sb.append(" / ");
            sb.append(formatTcFactor(src[i])).append('x');
        }
        return sb.toString();
    }

    public float effectiveCropZ() {
        if (eisMode == EIS_OFF) return 1.0f;
        return eisMode == EIS_LOCKED ? Math.max(cropZ, 1.18f) : cropZ;
    }

    private static int normalizeStackFrames(int f) {
        if (f <= 2) return 2;
        if (f == 3) return 3;
        if (f >= 5) return 6;
        return 4;
    }

    public static int normalizePhotoStackMode(int mode) {
        if (mode == STACK_SINGLE || mode == STACK_RAW_SINGLE
                || mode == STACK_RAW_MFNR || mode == STACK_RAW_HDR_GCAM) {
            return mode;
        }
        if (mode == 1) {
            return STACK_RAW_MFNR;
        }
        if (mode == 2 || mode == 3) {
            return STACK_RAW_HDR_GCAM;
        }
        return STACK_SINGLE;
    }

    public static boolean isRawMode(int mode) {
        return mode == STACK_RAW_SINGLE || mode == STACK_RAW_MFNR || mode == STACK_RAW_HDR_GCAM;
    }

    public boolean isRawPipelineMode() {
        return isRawMode(photoStackMode);
    }

    public int effectiveStackFrames() {
        if (photoStackMode == STACK_SINGLE || photoStackMode == STACK_RAW_SINGLE) return 1;
        return photoStackFrames;
    }

    public double tauSeconds() {
        return effectiveEisMode() == EIS_LOCKED ? 4.0 : 0.5;
    }

    public boolean usesManualSensorExposure() {
        return !isoAuto || !shutterAuto;
    }

    public boolean isFullManualExposure() {
        return !isoAuto && !shutterAuto;
    }

    public float effectiveEvBias() {
        return evAuto ? 0.0f : evBias;
    }

    public static float evFromThirdIndex(int index) {
        int idx = Math.max(0, Math.min(EV_STOP_COUNT - 1, index));
        return (idx + EV_THIRD_MIN) / 3.0f;
    }

    public static int nearestEvThirdIndex(float ev) {
        float clamped = StabMath.clamp(ev, EV_THIRD_MIN / 3.0f, EV_THIRD_MAX / 3.0f);
        int thirds = Math.round(clamped * 3.0f);
        return Math.max(0, Math.min(EV_STOP_COUNT - 1, thirds - EV_THIRD_MIN));
    }

    public static float snapEvToThirdStop(float ev) {
        return evFromThirdIndex(nearestEvThirdIndex(ev));
    }

    public static String formatEvThirdStop(float ev) {
        float snapped = snapEvToThirdStop(ev);
        if (Math.abs(snapped) < 0.05f) return "0.0";
        return String.format(Locale.US, "%+.1f", snapped);
    }

    public static float focusDioptersToNormalized(float diopters, float minFocusDistance) {
        if (minFocusDistance <= 1e-5f) return 1.0f;
        float clamped = StabMath.clamp(diopters, 0f, minFocusDistance);
        return StabMath.clamp(1.0f - (clamped / minFocusDistance), 0.0f, 1.0f);
    }

    public static float focusNormalizedToDiopters(float normalized, float minFocusDistance) {
        if (minFocusDistance <= 1e-5f) return 0f;
        float clamped = StabMath.clamp(normalized, 0.0f, 1.0f);
        return (1.0f - clamped) * minFocusDistance;
    }

    public String exposureModeShortLabel() {
        if (!isoAuto && !shutterAuto) return "M";
        if (!shutterAuto) return "S";
        if (!isoAuto) return "ISO";
        return "AE";
    }

    public static String formatShutterNs(long ns) {
        if (ns <= 0L) return "-";
        if (ns >= 450_000_000L) {
            return String.format(Locale.US, "%.1fs", ns / 1_000_000_000.0);
        }
        long denom = Math.max(1L, Math.round(1_000_000_000.0 / ns));
        return "1/" + denom + "s";
    }

    public static String formatShutterCompactNs(long ns) {
        if (ns <= 0L) return "--";
        if (ns >= 450_000_000L) {
            return String.format(Locale.US, "%.1fs", ns / 1_000_000_000.0);
        }
        long denom = Math.max(1L, Math.round(1_000_000_000.0 / ns));
        return "1/" + denom;
    }

    public boolean photoOutputsOriginal() {
        return photoCropSaveMode != PHOTO_SAVE_CROP_ONLY;
    }

    public boolean photoOutputsCropped() {
        return photoCropSaveMode != PHOTO_SAVE_ORIG_ONLY;
    }

    public static boolean isZslSupportedStackMode(int mode) {
        return mode == STACK_RAW_MFNR;
    }

    public boolean isZslSupportedForCurrentMode() {
        return captureMode == MODE_PHOTO
                && isZslSupportedStackMode(photoStackMode)
                && effectiveMultiFrameEngine() != MF_ENGINE_HYBRID
                && !isIszZoomSlot();
    }

    public boolean isEffectiveZslEnabled() {
        return isZslSupportedForCurrentMode() && zslRingEnabled;
    }

    public static int normalizeZslWarmTimeoutSec(int sec) {
        if (sec <= 0) return ZSL_WARM_ALWAYS_ON;
        return Math.min(MAX_ZSL_WARM_TIMEOUT_SEC, Math.max(1, sec));
    }

    public boolean isSmartZslMode() {
        return isEffectiveZslEnabled() && zslWarmTimeoutSec > 0;
    }

    public String zslWarmTimeoutLabel() {
        return (zslWarmTimeoutSec <= 0) ? "常開" : (zslWarmTimeoutSec + " 秒");
    }

    public static int normalizePhotoMfEngine(int engine) {
        if (engine == MF_ENGINE_YUV || engine == MF_ENGINE_HYBRID) return engine;
        return MF_ENGINE_RAW;
    }

    public float currentSensorCropZoom() {
        float baseLogical = Math.max(0.1f, nativeLogicalZoomForLens(activeLens()));
        return (currentAccessMode() == ACCESS_PHYSICAL_ID)
                ? Math.max(1.0f, currentPhysicalZoomRatio())
                : Math.max(1.0f, currentLogicalZoomRatio() / baseLogical);
    }

    public boolean isIszZoomSlot() {
        return currentSensorCropZoom() > 1.01f;
    }

    public boolean isMultiFrameMode() {
        return photoStackMode == STACK_RAW_MFNR || photoStackMode == STACK_RAW_HDR_GCAM;
    }

    public int effectiveMultiFrameEngine() {
        if (!isMultiFrameMode()) return MF_ENGINE_RAW;
        if (isIszZoomSlot()) return MF_ENGINE_YUV;
        return photoMfEngine;
    }

    public String photoEngineButtonLabel() {
        if (isIszZoomSlot()) return "ISZ:YUV";
        switch (photoMfEngine) {
            case MF_ENGINE_YUV: return "1x:YUV";
            case MF_ENGINE_HYBRID: return "1x:混合";
            case MF_ENGINE_RAW:
            default: return "1x:RAW";
        }
    }

    public static String buildPhotoTechSuffix(int stackMode, int actualFrames, boolean usedZsl, boolean superRes25Mp) {
        return buildPhotoTechSuffix(stackMode, actualFrames, usedZsl, superRes25Mp, MF_ENGINE_RAW, false);
    }

    public static String buildPhotoTechSuffix(
            int stackMode,
            int actualFrames,
            boolean usedZsl,
            boolean superRes25Mp,
            int mfEngine,
            boolean isIsz) {
        int frames = Math.max(1, actualFrames);
        StringBuilder sb = new StringBuilder();
        switch (stackMode) {
            case STACK_RAW_SINGLE:
                sb.append("RAWSINGLE");
                break;
            case STACK_RAW_MFNR:
                if (mfEngine == MF_ENGINE_YUV) {
                    sb.append(isIsz ? "ISZYUVMFNR" : "YUVMFNR").append(frames).append('F');
                } else if (mfEngine == MF_ENGINE_HYBRID) {
                    sb.append("HYBMFNR").append(frames).append('F');
                } else {
                    sb.append("RAWMFNR").append(frames).append('F');
                }
                break;
            case STACK_RAW_HDR_GCAM:
                if (mfEngine == MF_ENGINE_YUV) {
                    sb.append(isIsz ? "ISZYUVHDRp" : "YUVHDRp").append(frames).append('F');
                } else if (mfEngine == MF_ENGINE_HYBRID) {
                    sb.append("HYBHDRp").append(frames).append('F');
                } else {
                    sb.append("RAWHDRp").append(frames).append('F');
                }
                break;
            case STACK_SINGLE:
            default:
                sb.append("SINGLE");
                break;
        }
        if (isZslSupportedStackMode(stackMode) && usedZsl && mfEngine != MF_ENGINE_HYBRID) {
            sb.append("_ZSL");
        }
        if (stackMode != STACK_SINGLE && stackMode != STACK_RAW_SINGLE && superRes25Mp) {
            sb.append("_SR25MP");
        }
        return sb.toString();
    }

    public static String buildVideoFileSuffix(
            StabParams p,
            int actualStreamW,
            int actualStreamH,
            boolean hlgActive,
            String codecTag) {
        if (p == null) {
            return codecTag != null ? codecTag : "HEVC";
        }
        String resTag = (p.videoRes == VRES_4K ? "4K" : "1080p") + p.videoFps;
        String sampleTag;
        if (p.videoOversample == VSAMPLE_8K_16_9) {
            sampleTag = (actualStreamW >= 7000) ? "8KOS"
                    : ((actualStreamW >= 4000 && actualStreamH >= 3000) ? "12MPOS" : "8KOS_cap4K");
        } else if (p.videoOversample == VSAMPLE_4K_16_9) {
            sampleTag = "4KOS";
        } else {
            sampleTag = "STD";
        }
        String eisTag = (p.eisMode == EIS_OFF)
                ? "EISoff"
                : (p.eisMode == EIS_LOCKED ? "EISlock" : "EISstd");
        StringBuilder sb = new StringBuilder();
        sb.append(p.currentSlotLabel()).append('_').append(resTag).append('_').append(sampleTag).append('_').append(eisTag);
        if (hlgActive) {
            sb.append("_HLG10");
        }
        sb.append('_').append(codecTag != null && !codecTag.isEmpty() ? codecTag : p.videoCodecLabel());
        return sb.toString();
    }

    public String videoOversampleLabel() {
        switch (videoOversample) {
            case VSAMPLE_8K_16_9: return "8K超採";
            case VSAMPLE_4K_16_9: return "4K超採";
            case VSAMPLE_NATIVE:
            default: return "標準採樣";
        }
    }

    public int effectiveSessionTargetFps() {
        int rawFps = (captureMode == MODE_VIDEO) ? videoFps : targetFps;
        if (isIszZoomSlot() && rawFps < 120) return Math.min(30, rawFps);
        return rawFps;
    }

    public boolean photoIncludesRaw() {
        return photoFormat == FMT_RAW_JPG || photoFormat == FMT_RAW_HEIC;
    }

    public boolean photoUsesHeic() {
        return photoFormat == FMT_HEIC || photoFormat == FMT_RAW_HEIC;
    }

    public float currentLongOverShortAspect() {
        if (captureMode == MODE_VIDEO) {
            switch (videoAspect) {
                case VASPECT_4_3: return 4.0f / 3.0f;
                case VASPECT_21_9: return 21.0f / 9.0f;
                case VASPECT_1_1: return 1.0f;
                case VASPECT_16_9:
                default: return 16.0f / 9.0f;
            }
        } else {
            switch (photoAspect) {
                case ASPECT_3_2: return 1.5f;
                case ASPECT_16_9: return 16.0f / 9.0f;
                case ASPECT_1_1: return 1.0f;
                case ASPECT_4_3:
                default: return 4.0f / 3.0f;
            }
        }
    }

    public String photoAspectLabel() {
        switch (photoAspect) {
            case ASPECT_3_2: return "3:2";
            case ASPECT_16_9: return "16:9";
            case ASPECT_1_1: return "1:1";
            case ASPECT_4_3:
            default: return "4:3";
        }
    }

    public String videoAspectLabel() {
        switch (videoAspect) {
            case VASPECT_4_3: return "4:3";
            case VASPECT_21_9: return "21:9";
            case VASPECT_1_1: return "1:1";
            case VASPECT_16_9:
            default: return "16:9";
        }
    }

    public String photoFormatLabel() {
        switch (photoFormat) {
            case FMT_HEIC: return "HEIC";
            case FMT_RAW_JPG: return "RAW+JPG";
            case FMT_RAW_HEIC: return "RAW+HEIC";
            case FMT_JPG:
            default: return "JPG";
        }
    }

    public String photoStackLabel() {
        int f = effectiveStackFrames();
        int eng = effectiveMultiFrameEngine();
        boolean isz = isIszZoomSlot();
        switch (photoStackMode) {
            case STACK_RAW_SINGLE:
                return "RAW單張";
            case STACK_RAW_MFNR:
                if (eng == MF_ENGINE_YUV) {
                    return (isz ? "ISZ降噪" : "YUV降噪") + f + "幀";
                }
                if (eng == MF_ENGINE_HYBRID) {
                    return "混合降噪" + f + "幀";
                }
                return "RAW降噪" + f + "幀";
            case STACK_RAW_HDR_GCAM:
                if (eng == MF_ENGINE_YUV) {
                    return (isz ? "ISZ+" : "YUV+") + f + "幀";
                }
                if (eng == MF_ENGINE_HYBRID) {
                    return "混合+" + f + "幀";
                }
                return "RAW+" + f + "幀";
            case STACK_SINGLE:
            default:
                return "單張";
        }
    }

    public String photoStackShortTag() {
        int f = effectiveStackFrames();
        int eng = effectiveMultiFrameEngine();
        boolean isz = isIszZoomSlot();
        switch (photoStackMode) {
            case STACK_RAW_SINGLE:
                return "RAWS";
            case STACK_RAW_MFNR:
                if (eng == MF_ENGINE_YUV) {
                    return (isz ? "ISZYUV" : "YMFNR") + f;
                }
                if (eng == MF_ENGINE_HYBRID) {
                    return "HMFNR" + f;
                }
                return "RMFNR" + f;
            case STACK_RAW_HDR_GCAM:
                if (eng == MF_ENGINE_YUV) {
                    return (isz ? "ISZHDR+" : "YHDR+") + f;
                }
                if (eng == MF_ENGINE_HYBRID) {
                    return "HHDR+" + f;
                }
                return "RHDR+" + f;
            case STACK_SINGLE:
            default:
                return "SINGLE";
        }
    }

    public String videoResLabel() {
        return videoRes == VRES_4K ? "4K" : "1080p";
    }

    public String videoCodecLabel() {
        return videoCodec == VCODEC_AVC ? "H.264" : "H.265";
    }

    public String edgeModeLabel() {
        switch (edgeMode) {
            case EDGE_OFF: return "銳化:關";
            case EDGE_FAST: return "銳化:低";
            case EDGE_HQ: return "銳化:高";
            case EDGE_AUTO:
            default: return "銳化:預設";
        }
    }

    public String nrModeLabel() {
        switch (nrMode) {
            case NR_MINIMAL: return "降噪:極低";
            case NR_OFF: return "降噪:關";
            case NR_FAST: return "降噪:快";
            case NR_HQ: return "降噪:高";
            case NR_AUTO:
            default: return "降噪:預設";
        }
    }

    public String colorProfileLabel() {
        switch (colorProfile) {
            case COLOR_MASTER_SOFT: return "柔和影調";
            case COLOR_CUSTOM_LUT:
                return lutDisplayName.isEmpty() ? "自訂LUT(未載入)" : "LUT:" + lutDisplayName;
            case COLOR_NATIVE:
            default: return "原生色彩";
        }
    }
}

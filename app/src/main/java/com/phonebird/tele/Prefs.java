package com.phonebird.tele;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

/**
 * SharedPreferences store for PhoneBird Tele Universal.
 * Dynamically adapts lens slots to the hardware profile discovered by {@link LensCatalog}.
 */
public final class Prefs {
    private static final String PREF_NAME = "phonebird_tele_universal_prefs_v1";

    private static final String K_CAPTURE_MODE = "capture_mode";
    private static final String K_ACTIVE_SLOT = "active_slot";
    private static final String K_LAST_SLOT_PREFIX = "last_slot_lens_";

    private static final String K_SLOT_ACCESS_PREFIX = "slot_access_";
    private static final String K_SLOT_PHYS_ID_PREFIX = "slot_phys_id_";
    private static final String K_SLOT_PHYS_ZOOM_PREFIX = "slot_phys_zoom_";
    private static final String K_SLOT_LOGIC_ZOOM_PREFIX = "slot_logic_zoom_";
    private static final String K_SLOT_FOCAL_PREFIX = "slot_focal_";

    private static final String K_PHOTO_ASPECT = "photo_aspect";
    private static final String K_PHOTO_RES_W = "photo_res_w";
    private static final String K_PHOTO_RES_H = "photo_res_h";
    private static final String K_PHOTO_FORMAT = "photo_format";
    private static final String K_PHOTO_CROP_SAVE_MODE = "photo_crop_save_mode";
    private static final String K_PHOTO_STACK_MODE = "photo_stack_mode";
    private static final String K_PHOTO_STACK_FRAMES = "photo_stack_frames";
    private static final String K_ZSL_RING = "zsl_ring_enabled";
    private static final String K_ZSL_WARM_TIMEOUT_SEC = "zsl_warm_timeout_sec";
    private static final String K_SUPER_RES_25MP = "super_res_25mp";
    private static final String K_FAST_GPU_PIPELINE = "fast_gpu_pipeline";
    private static final String K_RAW_QUEUE_LIMIT = "raw_queue_limit";
    private static final String K_PHOTO_MF_ENGINE = "photo_mf_engine";

    private static final String K_VIDEO_ASPECT = "video_aspect";
    private static final String K_VIDEO_RES = "video_res";
    private static final String K_VIDEO_FPS = "video_fps";
    private static final String K_VIDEO_CODEC = "video_codec";
    private static final String K_VIDEO_BITRATE = "video_bitrate_tier";
    private static final String K_VIDEO_HLG10 = "video_hlg10";
    private static final String K_VIDEO_OVERSAMPLE = "video_oversample";

    private static final String K_EDGE_MODE = "edge_mode";
    private static final String K_NR_MODE = "nr_mode";
    private static final String K_TONEMAP_SOFT = "tonemap_soft";
    private static final String K_COLOR_PROFILE = "color_profile";
    private static final String K_LUT_PATH = "lut_path";
    private static final String K_LUT_NAME = "lut_name";
    private static final String K_LUT_STRENGTH = "lut_strength";
    private static final String K_APPLY_LUT_PHOTO = "apply_lut_photo";

    private static final String K_TARGET_FPS = "target_fps";
    private static final String K_OIS_ENABLED = "ois_enabled";
    private static final String K_VIDEO_STAB_MODE = "video_stab_mode";
    private static final String K_PREVIEW_ROT_OVERRIDE = "preview_rot_override";

    private static final String K_TC_FACTOR = "tc_factor";
    private static final String K_TC_PRESETS = "tc_presets_csv";
    private static final String K_CROP_Z = "crop_z";
    private static final String K_EIS_MODE = "eis_mode";
    private static final String K_GAIN_FINE = "gain_fine";
    private static final String K_COMP_MODE = "comp_mode";
    private static final String K_TIME_OFFSET_MS = "time_offset_ms";
    private static final String K_INVERT_X = "invert_x";
    private static final String K_INVERT_Y = "invert_y";
    private static final String K_INVERT_ROLL = "invert_roll";
    private static final String K_ROLL_ENABLED = "roll_enabled";
    private static final String K_ROLL_STRENGTH = "roll_strength";
    private static final String K_EIS_DAMPED_BIAS = "eis_damped_bias_enabled";
    private static final String K_EIS_RS_STRIPS = "eis_rs_strips_enabled";
    private static final String K_EIS_RS_STRIP_COUNT = "eis_rs_strip_count";
    private static final String K_EIS_VISUAL_HYBRID = "eis_visual_hybrid_enabled";
    private static final String K_EIS_DAMPING_PRESET = "eis_damping_preset";

    private static final String K_ISO_AUTO = "iso_auto";
    private static final String K_MANUAL_ISO = "manual_iso";
    private static final String K_SHUTTER_AUTO = "shutter_auto";
    private static final String K_MANUAL_SHUTTER_NS = "manual_shutter_ns";
    private static final String K_EV_AUTO = "ev_auto";
    private static final String K_EV_BIAS = "ev_bias";
    private static final String K_MANUAL_FOCUS = "manual_focus";
    private static final String K_FOCUS_DIST = "focus_dist";
    private static final String K_SHOW_OVERLAY = "show_overlay";
    private static final String K_BIRD_TRACK_ENABLED = "bird_track_enabled";
    private static final String K_BIRD_TRACK_TIER = "bird_track_tier";
    private static final String K_BIRD_TRACK_BURN_IN = "bird_track_burn_in";
    private static final String K_BIRD_TRACK_PREDICT = "bird_track_predict_enabled";
    private static final String K_BIRD_FLIGHT_PREDICT = "bird_flight_predict_enabled";
    private static final String K_BIRD_INPUT_RES = "bird_input_res";
    private static final String K_BIRD_CLASS_MODE = "bird_class_mode";
    private static final String K_BIRD_EYE_POSE = "bird_eye_pose_enabled";
    private static final String K_BIRD_MIN_SCORE = "bird_min_score";
    private static final String K_PHOTO_PREVIEW_720P = "photo_preview_720p";
    private static final String K_PREVIEW_SUPERSAMPLE = "preview_supersample_enabled";

    private final SharedPreferences sp;
    private volatile LensCatalog.DeviceProfile deviceProfile;

    public Prefs(Context context) {
        this.sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        this.deviceProfile = LensCatalog.discover(context);
    }

    public LensCatalog.DeviceProfile getDeviceProfile() {
        return deviceProfile;
    }

    /**
     * Re-scans the device's Camera2 rear lenses. When {@code force} is true, resets per-slot
     * overrides back to the newly discovered hardware defaults.
     */
    public boolean ensureAutoConfigured(Context context, boolean force) {
        if (context == null
                || context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        boolean wasHardware = (deviceProfile != null && deviceProfile.discoveredFromHardware);
        if (!force && wasHardware) {
            return false;
        }
        LensCatalog.DeviceProfile discovered = LensCatalog.discover(context);
        this.deviceProfile = discovered;
        if (!discovered.discoveredFromHardware) {
            return false;
        }
        if (force) {
            SharedPreferences.Editor ed = sp.edit();
            for (int i = 0; i < Math.max(20, discovered.slotCount()); i++) {
                ed.remove(K_SLOT_ACCESS_PREFIX + i);
                ed.remove(K_SLOT_PHYS_ID_PREFIX + i);
                ed.remove(K_SLOT_PHYS_ZOOM_PREFIX + i);
                ed.remove(K_SLOT_LOGIC_ZOOM_PREFIX + i);
                ed.remove(K_SLOT_FOCAL_PREFIX + i);
            }
            for (int l = 0; l < Math.max(10, discovered.lensCount()); l++) {
                ed.remove(K_LAST_SLOT_PREFIX + l);
            }
            ed.putInt(K_ACTIVE_SLOT, discovered.defaultSlotIndex);
            ed.apply();
        }
        return true;
    }

    public StabParams loadSnapshot() {
        LensCatalog.DeviceProfile prof = this.deviceProfile;
        if (prof == null || prof.slotCount() == 0) {
            prof = LensCatalog.createFallbackProfile();
            this.deviceProfile = prof;
        }
        int sc = prof.slotCount();
        int[] accessModes = new int[sc];
        String[] physIds = new String[sc];
        float[] physZooms = new float[sc];
        float[] logicZooms = new float[sc];
        float[] equivFocals = new float[sc];
        for (int i = 0; i < sc; i++) {
            LensCatalog.SlotSpec s = prof.getSlot(i);
            accessModes[i] = sp.getInt(K_SLOT_ACCESS_PREFIX + i, s.defaultAccessMode);
            physIds[i] = sp.getString(K_SLOT_PHYS_ID_PREFIX + i, s.defaultPhysicalId);
            physZooms[i] = sp.getFloat(K_SLOT_PHYS_ZOOM_PREFIX + i, s.defaultPhysicalZoom);
            logicZooms[i] = sp.getFloat(K_SLOT_LOGIC_ZOOM_PREFIX + i, s.defaultLogicalZoom);
            equivFocals[i] = sp.getFloat(K_SLOT_FOCAL_PREFIX + i, s.equivFocalMm);
        }

        int captureMode = sp.getInt(K_CAPTURE_MODE, StabParams.MODE_PHOTO);
        int activeSlot = prof.normalizeSlot(sp.getInt(K_ACTIVE_SLOT, prof.defaultSlotIndex));
        int photoStackMode = StabParams.normalizePhotoStackMode(sp.getInt(K_PHOTO_STACK_MODE, StabParams.STACK_RAW_MFNR));
        int rawSave = sp.getInt(K_PHOTO_CROP_SAVE_MODE, StabParams.PHOTO_SAVE_CROP_ONLY);
        int photoCropSaveMode = (rawSave == StabParams.PHOTO_SAVE_ORIG_ONLY || rawSave == StabParams.PHOTO_SAVE_BOTH)
                ? rawSave
                : StabParams.PHOTO_SAVE_CROP_ONLY;
        boolean zslSupportedMode = StabParams.isZslSupportedStackMode(photoStackMode);
        boolean zslEnabled = zslSupportedMode && sp.getBoolean(K_ZSL_RING, true);

        int vStabMode = sp.getInt(K_VIDEO_STAB_MODE, StabParams.VSTAB_OFF);
        int rawRes = sp.getInt(K_VIDEO_RES, StabParams.VRES_1080P);
        int videoRes = (rawRes == StabParams.VRES_4K) ? StabParams.VRES_4K : StabParams.VRES_1080P;
        int rawOversample = sp.getInt(K_VIDEO_OVERSAMPLE, StabParams.VSAMPLE_NATIVE);
        int videoOversample = (rawOversample == StabParams.VSAMPLE_4K_16_9 || rawOversample == StabParams.VSAMPLE_8K_16_9)
                ? rawOversample
                : StabParams.VSAMPLE_NATIVE;
        int videoFps = Math.min(60, Math.max(24, sp.getInt(K_VIDEO_FPS, 30)));
        if (videoOversample == StabParams.VSAMPLE_4K_16_9) {
            videoRes = StabParams.VRES_1080P;
        } else if (videoOversample == StabParams.VSAMPLE_8K_16_9) {
            videoRes = StabParams.VRES_4K;
            videoFps = 30;
        }

        int rawQueueLimit = StabParams.normalizeRawQueueLimit(
                sp.getInt(K_RAW_QUEUE_LIMIT, StabParams.DEFAULT_RAW_QUEUE_LIMIT));
        int photoMfEngine = StabParams.normalizePhotoMfEngine(
                sp.getInt(K_PHOTO_MF_ENGINE, StabParams.MF_ENGINE_YUV));

        int zslWarmTimeoutSec = StabParams.normalizeZslWarmTimeoutSec(
                sp.getInt(K_ZSL_WARM_TIMEOUT_SEC, 5));
        boolean eisDampedBias = sp.getBoolean(K_EIS_DAMPED_BIAS, true);
        boolean eisRsStrips = sp.getBoolean(K_EIS_RS_STRIPS, true);
        int eisRsStripCount = StabParams.normalizeEisRsStripCount(
                sp.getInt(K_EIS_RS_STRIP_COUNT, StabParams.EIS_RS_STRIPS_16));
        float rollStrength = StabParams.normalizeRollStrength(
                sp.getFloat(K_ROLL_STRENGTH, StabParams.DEFAULT_ROLL_STRENGTH));
        boolean eisVisualHybrid = sp.getBoolean(K_EIS_VISUAL_HYBRID, false);
        int eisDampingPreset = StabParams.normalizeEisDampingPreset(
                sp.getInt(K_EIS_DAMPING_PRESET, StabParams.EIS_DAMPING_CINEMATIC));
        boolean birdTrackPredict = sp.getBoolean(
                K_BIRD_TRACK_PREDICT, StabParams.DEFAULT_BIRD_TRACK_PREDICT_ENABLED);

        return new StabParams(
                prof,
                captureMode,
                activeSlot,
                accessModes,
                physIds,
                physZooms,
                logicZooms,
                equivFocals,
                sp.getInt(K_PHOTO_ASPECT, StabParams.ASPECT_4_3),
                sp.getInt(K_PHOTO_RES_W, 0),
                sp.getInt(K_PHOTO_RES_H, 0),
                sp.getInt(K_PHOTO_FORMAT, StabParams.FMT_JPG),
                photoCropSaveMode,
                photoStackMode,
                sp.getInt(K_PHOTO_STACK_FRAMES, 6),
                zslEnabled,
                zslWarmTimeoutSec,
                sp.getBoolean(K_SUPER_RES_25MP, false),
                sp.getBoolean(K_FAST_GPU_PIPELINE, true),
                rawQueueLimit,
                photoMfEngine,
                sp.getInt(K_VIDEO_ASPECT, StabParams.VASPECT_16_9),
                videoRes,
                videoFps,
                sp.getInt(K_VIDEO_CODEC, StabParams.VCODEC_HEVC),
                sp.getInt(K_VIDEO_BITRATE, StabParams.VBITRATE_HIGH),
                sp.getBoolean(K_VIDEO_HLG10, false),
                videoOversample,
                sp.getInt(K_EDGE_MODE, StabParams.EDGE_FAST),
                sp.getInt(K_NR_MODE, StabParams.NR_MINIMAL),
                sp.getBoolean(K_TONEMAP_SOFT, false),
                sp.getInt(K_COLOR_PROFILE, StabParams.COLOR_NATIVE),
                sp.getString(K_LUT_PATH, ""),
                sp.getString(K_LUT_NAME, ""),
                sp.getFloat(K_LUT_STRENGTH, 1.0f),
                sp.getBoolean(K_APPLY_LUT_PHOTO, true),
                sp.getInt(K_TARGET_FPS, 30),
                sp.getBoolean(K_OIS_ENABLED, true),
                vStabMode,
                sp.getInt(K_PREVIEW_ROT_OVERRIDE, -1),
                StabParams.normalizeTcFactor(sp.getFloat(K_TC_FACTOR, 1.0f)),
                sp.getFloat(K_CROP_Z, 1.12f),
                sp.getInt(K_EIS_MODE, StabParams.EIS_STANDARD),
                sp.getFloat(K_GAIN_FINE, 1.0f),
                sp.getInt(K_COMP_MODE, StabParams.COMP_RESIDUAL),
                sp.getFloat(K_TIME_OFFSET_MS, 0.0f),
                sp.getBoolean(K_INVERT_X, false),
                sp.getBoolean(K_INVERT_Y, false),
                sp.getBoolean(K_INVERT_ROLL, false),
                sp.getBoolean(K_ROLL_ENABLED, true),
                eisDampedBias,
                eisRsStrips,
                eisVisualHybrid,
                eisDampingPreset,
                sp.getBoolean(K_ISO_AUTO, true),
                sp.getInt(K_MANUAL_ISO, 400),
                sp.getBoolean(K_SHUTTER_AUTO, true),
                sp.getLong(K_MANUAL_SHUTTER_NS, 1_000_000L),
                sp.getBoolean(K_EV_AUTO, true),
                sp.getFloat(K_EV_BIAS, 0.0f),
                sp.getBoolean(K_MANUAL_FOCUS, false),
                sp.getFloat(K_FOCUS_DIST, 0.0f),
                sp.getBoolean(K_SHOW_OVERLAY, true),
                sp.getBoolean(K_BIRD_TRACK_ENABLED, false),
                StabParams.normalizeBirdTrackTier(sp.getInt(K_BIRD_TRACK_TIER, StabParams.DEFAULT_BIRD_TRACK_TIER)),
                sp.getBoolean(K_BIRD_TRACK_BURN_IN, false),
                eisRsStripCount,
                rollStrength,
                birdTrackPredict,
                sp.getBoolean(K_PHOTO_PREVIEW_720P, true),
                sp.getBoolean(K_PREVIEW_SUPERSAMPLE, StabParams.DEFAULT_PREVIEW_SUPERSAMPLE_ENABLED)
        );
    }

    public static float defaultCropForTc(float tc) {
        if (tc >= 3.0f) return 1.36f;
        if (tc > 1.05f) return 1.24f;
        return 1.12f;
    }

    public float[] getTcPresets() {
        return StabParams.parseTcPresetsCsv(sp.getString(K_TC_PRESETS, null));
    }

    public void setTcPresets(float[] presets) {
        float[] clean = StabParams.parseTcPresetsCsv(StabParams.formatTcPresetsCsv(presets));
        sp.edit().putString(K_TC_PRESETS, StabParams.formatTcPresetsCsv(clean)).apply();
    }

    public void resetTcPresets() {
        sp.edit().remove(K_TC_PRESETS).apply();
    }

    public void setCaptureMode(int mode) { sp.edit().putInt(K_CAPTURE_MODE, mode).apply(); }

    public void setActiveSlot(int slot) {
        LensCatalog.DeviceProfile prof = this.deviceProfile;
        int normSlot = prof.normalizeSlot(slot);
        int lens = prof.lensForSlot(normSlot);
        sp.edit()
                .putInt(K_ACTIVE_SLOT, normSlot)
                .putInt(K_LAST_SLOT_PREFIX + lens, normSlot)
                .apply();
    }

    public int getLastSlotForLens(int lens) {
        LensCatalog.DeviceProfile prof = this.deviceProfile;
        int normLens = prof.normalizeLens(lens);
        int defSlot = prof.defaultSlotForLens(normLens);
        int s = prof.normalizeSlot(sp.getInt(K_LAST_SLOT_PREFIX + normLens, defSlot));
        return (prof.lensForSlot(s) == normLens) ? s : defSlot;
    }

    public void switchLens(int lens) {
        setActiveSlot(getLastSlotForLens(lens));
    }

    public void tapLensCycleOrSwitch(int lens, int currentActiveSlot) {
        LensCatalog.DeviceProfile prof = this.deviceProfile;
        int normLens = prof.normalizeLens(lens);
        if (prof.lensForSlot(currentActiveSlot) == normLens) {
            setActiveSlot(prof.nextSlotForLens(normLens, currentActiveSlot));
        } else {
            switchLens(normLens);
        }
    }

    public void setLensPhysicalId(int lens, String id) {
        LensCatalog.DeviceProfile prof = this.deviceProfile;
        SharedPreferences.Editor ed = sp.edit();
        for (int s : prof.slotsForLens(lens)) {
            ed.putString(K_SLOT_PHYS_ID_PREFIX + s, id != null ? id : "");
        }
        ed.apply();
    }

    public void setSlotAccessMode(int slot, int mode) {
        sp.edit().putInt(K_SLOT_ACCESS_PREFIX + slot, mode).apply();
    }

    public void setSlotPhysicalId(int slot, String id) {
        sp.edit().putString(K_SLOT_PHYS_ID_PREFIX + slot, id != null ? id : "").apply();
    }

    public void setSlotZoomRatio(int slot, int accessMode, float zoom) {
        String key = (accessMode == StabParams.ACCESS_PHYSICAL_ID ? K_SLOT_PHYS_ZOOM_PREFIX : K_SLOT_LOGIC_ZOOM_PREFIX) + slot;
        sp.edit().putFloat(key, zoom).apply();
    }

    public void setSlotEquivFocal(int slot, float mm) {
        sp.edit().putFloat(K_SLOT_FOCAL_PREFIX + slot, mm).apply();
    }

    public void setPhotoAspect(int aspect) { sp.edit().putInt(K_PHOTO_ASPECT, aspect).apply(); }
    public void setPhotoResolution(int w, int h) { sp.edit().putInt(K_PHOTO_RES_W, w).putInt(K_PHOTO_RES_H, h).apply(); }
    public void setPhotoFormat(int fmt) { sp.edit().putInt(K_PHOTO_FORMAT, fmt).apply(); }
    public void setPhotoCropSaveMode(int mode) {
        int norm = (mode == StabParams.PHOTO_SAVE_CROP_ONLY || mode == StabParams.PHOTO_SAVE_BOTH)
                ? mode
                : StabParams.PHOTO_SAVE_ORIG_ONLY;
        sp.edit().putInt(K_PHOTO_CROP_SAVE_MODE, norm).apply();
    }
    public void setPhotoStackMode(int mode) {
        sp.edit().putInt(K_PHOTO_STACK_MODE, StabParams.normalizePhotoStackMode(mode)).apply();
    }
    public void setPhotoStackFrames(int frames) { sp.edit().putInt(K_PHOTO_STACK_FRAMES, frames).apply(); }
    public void setPhotoStack(int mode, int frames, int previousMode) {
        int normMode = StabParams.normalizePhotoStackMode(mode);
        int normPrev = StabParams.normalizePhotoStackMode(previousMode);
        SharedPreferences.Editor ed = sp.edit()
                .putInt(K_PHOTO_STACK_MODE, normMode)
                .putInt(K_PHOTO_STACK_FRAMES, frames);
        boolean nextSupportsZsl = StabParams.isZslSupportedStackMode(normMode);
        boolean prevSupportedZsl = StabParams.isZslSupportedStackMode(normPrev);
        if (!nextSupportsZsl) {
            ed.putBoolean(K_ZSL_RING, false);
        } else if (!prevSupportedZsl) {
            ed.putBoolean(K_ZSL_RING, true);
        }
        ed.apply();
    }
    public void setZslRingEnabled(boolean v) { sp.edit().putBoolean(K_ZSL_RING, v).apply(); }
    public void setZslWarmTimeoutSec(int sec) {
        sp.edit().putInt(K_ZSL_WARM_TIMEOUT_SEC, StabParams.normalizeZslWarmTimeoutSec(sec)).apply();
    }
    public void setSuperRes25Mp(boolean v) { sp.edit().putBoolean(K_SUPER_RES_25MP, v).apply(); }
    public void setFastGpuPipeline(boolean v) { sp.edit().putBoolean(K_FAST_GPU_PIPELINE, v).apply(); }
    public void setRawQueueLimit(int limit) {
        sp.edit().putInt(K_RAW_QUEUE_LIMIT, StabParams.normalizeRawQueueLimit(limit)).apply();
    }
    public void setPhotoMfEngine(int engine) {
        sp.edit().putInt(K_PHOTO_MF_ENGINE, StabParams.normalizePhotoMfEngine(engine)).apply();
    }

    public void setVideoAspect(int aspect) { sp.edit().putInt(K_VIDEO_ASPECT, aspect).apply(); }
    public void setVideoRes(int res) { sp.edit().putInt(K_VIDEO_RES, res).apply(); }
    public void setVideoResSynced(int res, int currentOversample) {
        int normRes = (res == StabParams.VRES_4K) ? StabParams.VRES_4K : StabParams.VRES_1080P;
        SharedPreferences.Editor ed = sp.edit().putInt(K_VIDEO_RES, normRes);
        if (normRes == StabParams.VRES_4K && currentOversample == StabParams.VSAMPLE_4K_16_9) {
            ed.putInt(K_VIDEO_OVERSAMPLE, StabParams.VSAMPLE_NATIVE);
        } else if (normRes == StabParams.VRES_1080P && currentOversample == StabParams.VSAMPLE_8K_16_9) {
            ed.putInt(K_VIDEO_OVERSAMPLE, StabParams.VSAMPLE_NATIVE);
        }
        ed.apply();
    }
    public void setVideoFps(int fps) { sp.edit().putInt(K_VIDEO_FPS, fps).apply(); }
    public void setVideoFpsSynced(int fps, int currentOversample) {
        int normFps = Math.min(60, Math.max(24, fps));
        SharedPreferences.Editor ed = sp.edit().putInt(K_VIDEO_FPS, normFps);
        if (normFps != 30 && currentOversample == StabParams.VSAMPLE_8K_16_9) {
            ed.putInt(K_VIDEO_OVERSAMPLE, StabParams.VSAMPLE_NATIVE);
        }
        ed.apply();
    }
    public void setVideoCodec(int codec) { sp.edit().putInt(K_VIDEO_CODEC, codec).apply(); }
    public void setVideoBitrateTier(int tier) { sp.edit().putInt(K_VIDEO_BITRATE, tier).apply(); }
    public void setVideoHlg10Input(boolean v) { sp.edit().putBoolean(K_VIDEO_HLG10, v).apply(); }
    public void setVideoOversample(int mode) { sp.edit().putInt(K_VIDEO_OVERSAMPLE, mode).apply(); }
    public void setVideoOversampleSynced(int sampleMode) {
        SharedPreferences.Editor ed = sp.edit().putInt(K_VIDEO_OVERSAMPLE, sampleMode);
        if (sampleMode == StabParams.VSAMPLE_4K_16_9) {
            ed.putInt(K_VIDEO_RES, StabParams.VRES_1080P);
        } else if (sampleMode == StabParams.VSAMPLE_8K_16_9) {
            ed.putInt(K_VIDEO_RES, StabParams.VRES_4K);
            ed.putInt(K_VIDEO_FPS, 30);
        }
        ed.apply();
    }

    public void setEdgeMode(int mode) { sp.edit().putInt(K_EDGE_MODE, mode).apply(); }
    public void setNrMode(int mode) { sp.edit().putInt(K_NR_MODE, mode).apply(); }
    public void setTonemapSoft(boolean v) { sp.edit().putBoolean(K_TONEMAP_SOFT, v).apply(); }
    public void setColorProfile(int profile) { sp.edit().putInt(K_COLOR_PROFILE, profile).apply(); }
    public void setLutFile(String path, String name) {
        sp.edit().putString(K_LUT_PATH, path).putString(K_LUT_NAME, name).apply();
    }
    public void setLutStrength(float s) { sp.edit().putFloat(K_LUT_STRENGTH, s).apply(); }
    public void setApplyLutToPhoto(boolean v) { sp.edit().putBoolean(K_APPLY_LUT_PHOTO, v).apply(); }

    public void setTargetFps(int fps) { sp.edit().putInt(K_TARGET_FPS, fps).apply(); }
    public void setOisEnabled(boolean enabled) { sp.edit().putBoolean(K_OIS_ENABLED, enabled).apply(); }
    public void setVideoStabMode(int mode) { sp.edit().putInt(K_VIDEO_STAB_MODE, mode).apply(); }
    public void setPreviewRotOverride(int rot) { sp.edit().putInt(K_PREVIEW_ROT_OVERRIDE, rot).apply(); }

    public void setTcPreset(float tc) {
        float norm = StabParams.normalizeTcFactor(tc);
        sp.edit().putFloat(K_TC_FACTOR, norm).putFloat(K_CROP_Z, defaultCropForTc(norm)).apply();
    }
    public void setTcCustom(float tc) {
        sp.edit().putFloat(K_TC_FACTOR, StabParams.normalizeTcFactor(tc)).apply();
    }
    public void setCropZ(float z) { sp.edit().putFloat(K_CROP_Z, z).apply(); }
    public void setEisMode(int mode) { sp.edit().putInt(K_EIS_MODE, mode).apply(); }
    public void setEisModeWithLinkedVstab(int eisMode, int videoStabMode) {
        sp.edit().putInt(K_EIS_MODE, eisMode).putInt(K_VIDEO_STAB_MODE, videoStabMode).apply();
    }
    public void setGainFine(float gain) { sp.edit().putFloat(K_GAIN_FINE, gain).apply(); }
    public void setCompMode(int mode) { sp.edit().putInt(K_COMP_MODE, mode).apply(); }
    public void setTimeOffsetMs(float ms) { sp.edit().putFloat(K_TIME_OFFSET_MS, ms).apply(); }
    public void setInvertX(boolean v) { sp.edit().putBoolean(K_INVERT_X, v).apply(); }
    public void setInvertY(boolean v) { sp.edit().putBoolean(K_INVERT_Y, v).apply(); }
    public void setInvertRoll(boolean v) { sp.edit().putBoolean(K_INVERT_ROLL, v).apply(); }
    public void setRollEnabled(boolean v) { sp.edit().putBoolean(K_ROLL_ENABLED, v).apply(); }
    public void setRollStrength(float strength) {
        sp.edit().putFloat(K_ROLL_STRENGTH, StabParams.normalizeRollStrength(strength)).apply();
    }
    public void setEisDampedBiasEnabled(boolean v) { sp.edit().putBoolean(K_EIS_DAMPED_BIAS, v).apply(); }
    public void setEisRsStripsEnabled(boolean v) { sp.edit().putBoolean(K_EIS_RS_STRIPS, v).apply(); }
    public void setEisRsStripCount(int count) {
        sp.edit().putInt(K_EIS_RS_STRIP_COUNT, StabParams.normalizeEisRsStripCount(count)).apply();
    }
    public void setEisVisualHybridEnabled(boolean v) { sp.edit().putBoolean(K_EIS_VISUAL_HYBRID, v).apply(); }
    public void setEisDampingPreset(int preset) {
        sp.edit().putInt(K_EIS_DAMPING_PRESET, StabParams.normalizeEisDampingPreset(preset)).apply();
    }

    public void setIsoAuto(boolean v) { sp.edit().putBoolean(K_ISO_AUTO, v).apply(); }
    public void setManualIso(int iso) { sp.edit().putInt(K_MANUAL_ISO, iso).apply(); }
    public void setShutterAuto(boolean v) { sp.edit().putBoolean(K_SHUTTER_AUTO, v).apply(); }
    public void setManualShutterNs(long ns) { sp.edit().putLong(K_MANUAL_SHUTTER_NS, ns).apply(); }

    public void setEvAuto(boolean auto) {
        SharedPreferences.Editor ed = sp.edit().putBoolean(K_EV_AUTO, auto);
        if (auto) {
            ed.putFloat(K_EV_BIAS, 0.0f);
        }
        ed.apply();
    }

    public void setEvBias(float ev) {
        sp.edit().putBoolean(K_EV_AUTO, false).putFloat(K_EV_BIAS, StabParams.snapEvToThirdStop(ev)).apply();
    }
    public void setManualFocus(boolean v) { sp.edit().putBoolean(K_MANUAL_FOCUS, v).apply(); }
    public void setFocusDist(float dist) { sp.edit().putFloat(K_FOCUS_DIST, dist).apply(); }
    public void setShowOverlay(boolean v) { sp.edit().putBoolean(K_SHOW_OVERLAY, v).apply(); }
    public void setBirdTrackEnabled(boolean v) { sp.edit().putBoolean(K_BIRD_TRACK_ENABLED, v).apply(); }
    public void setBirdTrackTier(int tier) {
        sp.edit().putInt(K_BIRD_TRACK_TIER, StabParams.normalizeBirdTrackTier(tier)).apply();
    }
    public void setBirdTrackBurnIn(boolean v) { sp.edit().putBoolean(K_BIRD_TRACK_BURN_IN, v).apply(); }
    public void setBirdTrackPredictEnabled(boolean v) { sp.edit().putBoolean(K_BIRD_TRACK_PREDICT, v).apply(); }
    public boolean isBirdFlightPredictEnabled() {
        return sp.getBoolean(K_BIRD_FLIGHT_PREDICT, false);
    }
    public void setBirdFlightPredictEnabled(boolean v) {
        sp.edit().putBoolean(K_BIRD_FLIGHT_PREDICT, v).apply();
    }
    public int getBirdInputRes() {
        return BirdTrackCore.normalizeInputRes(sp.getInt(K_BIRD_INPUT_RES, BirdTrackCore.RES_AUTO));
    }
    public void setBirdInputRes(int res) {
        sp.edit().putInt(K_BIRD_INPUT_RES, BirdTrackCore.normalizeInputRes(res)).apply();
    }
    public int getBirdClassMode() {
        return BirdTrackCore.normalizeClassMode(sp.getInt(K_BIRD_CLASS_MODE, BirdTrackCore.CLASS_MODE_AUTO));
    }
    public void setBirdClassMode(int mode) {
        sp.edit().putInt(K_BIRD_CLASS_MODE, BirdTrackCore.normalizeClassMode(mode)).apply();
    }
    public boolean isBirdEyePoseEnabled() {
        return sp.getBoolean(K_BIRD_EYE_POSE, false);
    }
    public void setBirdEyePoseEnabled(boolean v) {
        sp.edit().putBoolean(K_BIRD_EYE_POSE, v).apply();
    }
    public float getBirdMinScore() {
        return BirdTrackCore.normalizeMinScore(sp.getFloat(K_BIRD_MIN_SCORE, BirdTrackCore.MIN_SCORE));
    }
    public void setBirdMinScore(float score) {
        sp.edit().putFloat(K_BIRD_MIN_SCORE, BirdTrackCore.normalizeMinScore(score)).apply();
    }
    public void setPhotoPreview720p(boolean v) { sp.edit().putBoolean(K_PHOTO_PREVIEW_720P, v).apply(); }
    public void setPreviewSupersampleEnabled(boolean v) { sp.edit().putBoolean(K_PREVIEW_SUPERSAMPLE, v).apply(); }
}

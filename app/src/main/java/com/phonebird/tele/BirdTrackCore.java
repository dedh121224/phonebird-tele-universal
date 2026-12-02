package com.phonebird.tele;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java bird tracking state machine, power-tier config, AF gating, and coordinate transforms.
 */
public final class BirdTrackCore {
    private BirdTrackCore() {}

    public static final float MIN_SCORE = 0.35f;
    /** Lower hysteresis threshold used ONLY to hold an already-locked bird through branch occlusion. */
    public static final float TRACK_HOLD_MIN_SCORE = 0.18f;
    public static final float IOU_MATCH_THRESHOLD = 0.20f;
    public static final float LOW_SCORE_IOU_THRESHOLD = 0.14f;
    public static final float CENTER_FALLBACK_MAX_DIST = 0.18f;
    public static final float FAST_FALLBACK_MAX_DIST = 0.42f;
    public static final float FAST_MOTION_SPEED_THRESH = 0.25f;
    public static final float FAST_MOTION_EXIT_SPEED_THRESH = 0.14f;
    public static final float FAST_MOTION_STEP_THRESH = 0.06f;
    public static final float FAST_MOTION_EXIT_STEP_THRESH = 0.03f;
    public static final float FAST_MOTION_ENTER_MIN_SCORE = 0.45f;
    /** Cosine of max allowed angle (~60 deg) between consecutive fast-motion steps to reject tremor. */
    public static final float FAST_MOTION_DIR_COS_MIN = 0.50f;
    public static final long FAST_MOTION_HOLD_MS = 260L;
    public static final float AF_LEAD_TIME_SEC = 0.060f;
    public static final float AF_MAX_LEAD_NORM = 0.085f;
    public static final int COCO_BIRD_CLASS_INDEX = 14;
    public static final float YOLO_NMS_IOU_THRESHOLD = 0.45f;
    public static final int YOLO_MAX_RESULTS = 8;

    public static final int MODEL_YOLO11N = 1;
    /** Legacy constant kept for preference migration; eye-pose runs as Stage-2 ROI cascade. */
    public static final int MODEL_EYE_POSE = 2;
    public static final String EYE_POSE_MODEL_ASSET_PATH = "bird_detector_eye_pose.tflite";
    public static final float EYE_POSE_STAGE2_MIN_SCORE = 0.25f;

    public static float normalizeMinScore(float score) {
        if (Float.isNaN(score) || Float.isInfinite(score)) {
            return MIN_SCORE;
        }
        return clamp(score, 0.15f, 0.90f);
    }

    public static float computeHoldMinScore(float acquireMinScore) {
        float acq = normalizeMinScore(acquireMinScore);
        return Math.min(acq, Math.max(TRACK_HOLD_MIN_SCORE, acq * 0.55f));
    }

    public static final int RES_AUTO = 0;
    public static final int RES_320 = 320;
    public static final int RES_416 = 416;
    public static final int RES_640 = 640;

    public static final int CLASS_MODE_AUTO = 0;
    public static final int CLASS_MODE_COCO = 1;
    public static final int CLASS_MODE_SINGLE = 2;
    public static final int CLASS_MODE_BIRD_HEAD = 3;
    public static final int CLASS_MODE_EYE_POSE = 4;

    /** Minimum keypoint confidence for bird-eye / head-keypoint AF override (eye-pose-v0). */
    public static final float POSE_KPT_MIN_CONF = 0.35f;

    public static int normalizeModelType(int modelType) {
        return MODEL_YOLO11N;
    }

    public static String modelAssetPath(int modelType) {
        return "bird_detector_yolo11n.tflite";
    }

    public static String modelShortLabel(int modelType) {
        return "YOLO11n";
    }

    public static int normalizeInputRes(int res) {
        if (res == RES_320 || res == RES_416 || res == RES_640) {
            return res;
        }
        return RES_AUTO;
    }

    public static int normalizeClassMode(int mode) {
        if (mode == CLASS_MODE_COCO
                || mode == CLASS_MODE_SINGLE
                || mode == CLASS_MODE_BIRD_HEAD
                || mode == CLASS_MODE_EYE_POSE) {
            return mode;
        }
        return CLASS_MODE_AUTO;
    }

    public static String classModeLabel(int mode) {
        switch (normalizeClassMode(mode)) {
            case CLASS_MODE_COCO: return "COCO 80類";
            case CLASS_MODE_SINGLE: return "單類鳥";
            case CLASS_MODE_BIRD_HEAD: return "雙類(鳥+鳥頭)";
            case CLASS_MODE_EYE_POSE: return "鳥眼關鍵點";
            case CLASS_MODE_AUTO:
            default: return "自動";
        }
    }
    public static final float EMA_POS_ALPHA = 0.42f;
    public static final float EMA_POS_ALPHA_MAX = 0.88f;
    public static final float ADAPTIVE_MOVE_LOW = 0.015f;
    public static final float ADAPTIVE_MOVE_HIGH = 0.10f;
    public static final float EMA_SIZE_ALPHA = 0.32f;
    public static final long SHORT_LOSS_HOLD_MS = 500L;
    public static final long LOSS_CLEAR_TIMEOUT_MS = 1000L;
    public static final long MAX_REPROJECT_AGE_NS = 500_000_000L;
    public static final float TAP_HIT_PADDING = 0.025f;

    public static final class TierConfig {
        public final int tier;
        public final long inferIntervalMs;
        public final long afIntervalMs;
        public final float afDeadzoneNorm;

        private TierConfig(int tier, long inferIntervalMs, long afIntervalMs, float afDeadzoneNorm) {
            this.tier = tier;
            this.inferIntervalMs = inferIntervalMs;
            this.afIntervalMs = afIntervalMs;
            this.afDeadzoneNorm = afDeadzoneNorm;
        }

        public static TierConfig forTier(int tier) {
            int norm = StabParams.normalizeBirdTrackTier(tier);
            if (norm == StabParams.BIRD_TIER_ECO) {
                return new TierConfig(norm, 200L, 330L, 0.050f);
            }
            if (norm == StabParams.BIRD_TIER_PERFORMANCE) {
                return new TierConfig(norm, 55L, 125L, 0.025f);
            }
            return new TierConfig(StabParams.BIRD_TIER_BALANCED, 100L, 200L, 0.035f);
        }
    }

    public static final class DetectionBox {
        public final float left;
        public final float top;
        public final float right;
        public final float bottom;
        public final float score;
        public final boolean hasAiHead;
        public final float aiHeadX;
        public final float aiHeadY;

        public DetectionBox(float left, float top, float right, float bottom, float score) {
            this(left, top, right, bottom, score, false, 0.5f, 0.5f);
        }

        public DetectionBox(
                float left, float top, float right, float bottom, float score,
                boolean hasAiHead, float aiHeadX, float aiHeadY) {
            float l = clamp(Math.min(left, right), 0f, 1f);
            float r = clamp(Math.max(left, right), 0f, 1f);
            float t = clamp(Math.min(top, bottom), 0f, 1f);
            float b = clamp(Math.max(top, bottom), 0f, 1f);
            this.left = l;
            this.top = t;
            this.right = r;
            this.bottom = b;
            this.score = clamp(score, 0f, 1f);
            this.hasAiHead = hasAiHead;
            this.aiHeadX = clamp(aiHeadX, 0f, 1f);
            this.aiHeadY = clamp(aiHeadY, 0f, 1f);
        }

        public float width() { return Math.max(0f, right - left); }
        public float height() { return Math.max(0f, bottom - top); }
        public float centerX() { return 0.5f * (left + right); }
        public float centerY() { return 0.5f * (top + bottom); }
        public float area() { return width() * height(); }
    }

    public static final class TrackSnapshot {
        public static final DetectionBox[] NO_CANDIDATES = new DetectionBox[0];
        public static final TrackSnapshot EMPTY = new TrackSnapshot(
                false, 0f, 0f, 0f, 0f, 0f, 0.5f, 0.5f, false, 0, 0L, NO_CANDIDATES);

        public final boolean hasPrimary;
        public final float left;
        public final float top;
        public final float right;
        public final float bottom;
        public final float score;
        public final float headX;
        public final float headY;
        public final boolean predicting;
        public final int trackId;
        public final long lastSeenMs;
        public final DetectionBox[] candidates;
        public final long captureRealtimeNs;
        public final float capTx;
        public final float capTy;
        public final float capRollDeg;
        public final float capScaleK;
        public final float capDispVw;
        public final float capDispVh;
        public final int capSlotKey;
        public final float velX;
        public final float velY;
        public final boolean fastMotion;
        public final boolean hasAiHead;

        public TrackSnapshot(
                boolean hasPrimary,
                float left,
                float top,
                float right,
                float bottom,
                float score,
                float headX,
                float headY,
                boolean predicting,
                int trackId,
                long lastSeenMs,
                DetectionBox[] candidates) {
            this(hasPrimary, left, top, right, bottom, score, headX, headY, predicting,
                    trackId, lastSeenMs, candidates,
                    0L, 0f, 0f, 0f, 1f, 0f, 0f, 0,
                    0f, 0f, false);
        }

        public TrackSnapshot(
                boolean hasPrimary,
                float left,
                float top,
                float right,
                float bottom,
                float score,
                float headX,
                float headY,
                boolean predicting,
                int trackId,
                long lastSeenMs,
                DetectionBox[] candidates,
                long captureRealtimeNs,
                float capTx,
                float capTy,
                float capRollDeg,
                float capScaleK,
                float capDispVw,
                float capDispVh,
                int capSlotKey) {
            this(hasPrimary, left, top, right, bottom, score, headX, headY, predicting,
                    trackId, lastSeenMs, candidates,
                    captureRealtimeNs, capTx, capTy, capRollDeg, capScaleK, capDispVw, capDispVh, capSlotKey,
                    0f, 0f, false);
        }

        public TrackSnapshot(
                boolean hasPrimary,
                float left,
                float top,
                float right,
                float bottom,
                float score,
                float headX,
                float headY,
                boolean predicting,
                int trackId,
                long lastSeenMs,
                DetectionBox[] candidates,
                long captureRealtimeNs,
                float capTx,
                float capTy,
                float capRollDeg,
                float capScaleK,
                float capDispVw,
                float capDispVh,
                int capSlotKey,
                float velX,
                float velY,
                boolean fastMotion) {
            this(hasPrimary, left, top, right, bottom, score, headX, headY, predicting,
                    trackId, lastSeenMs, candidates,
                    captureRealtimeNs, capTx, capTy, capRollDeg, capScaleK, capDispVw, capDispVh, capSlotKey,
                    velX, velY, fastMotion, false);
        }

        public TrackSnapshot(
                boolean hasPrimary,
                float left,
                float top,
                float right,
                float bottom,
                float score,
                float headX,
                float headY,
                boolean predicting,
                int trackId,
                long lastSeenMs,
                DetectionBox[] candidates,
                long captureRealtimeNs,
                float capTx,
                float capTy,
                float capRollDeg,
                float capScaleK,
                float capDispVw,
                float capDispVh,
                int capSlotKey,
                float velX,
                float velY,
                boolean fastMotion,
                boolean hasAiHead) {
            this.hasPrimary = hasPrimary;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.score = score;
            this.headX = headX;
            this.headY = headY;
            this.predicting = predicting;
            this.trackId = trackId;
            this.lastSeenMs = lastSeenMs;
            this.candidates = (candidates != null) ? candidates : NO_CANDIDATES;
            this.captureRealtimeNs = captureRealtimeNs;
            this.capTx = capTx;
            this.capTy = capTy;
            this.capRollDeg = capRollDeg;
            this.capScaleK = capScaleK;
            this.capDispVw = capDispVw;
            this.capDispVh = capDispVh;
            this.capSlotKey = capSlotKey;
            this.velX = velX;
            this.velY = velY;
            this.fastMotion = fastMotion;
            this.hasAiHead = hasAiHead;
        }

        public TrackSnapshot withCaptureMeta(
                long captureRealtimeNs,
                float capTx,
                float capTy,
                float capRollDeg,
                float capScaleK,
                float capDispVw,
                float capDispVh,
                int capSlotKey) {
            if (!hasPrimary && candidates.length == 0) {
                return EMPTY;
            }
            return new TrackSnapshot(
                    hasPrimary, left, top, right, bottom, score, headX, headY,
                    predicting, trackId, lastSeenMs, candidates,
                    captureRealtimeNs, capTx, capTy, capRollDeg, capScaleK, capDispVw, capDispVh, capSlotKey,
                    velX, velY, fastMotion, hasAiHead);
        }

        public float[] copyPrimaryBoxArray() {
            if (!hasPrimary) {
                return null;
            }
            return new float[]{left, top, right, bottom};
        }
    }

    public static final class UpdateResult {
        public final TrackSnapshot snapshot;
        public final boolean targetTimedOutClear;

        public UpdateResult(TrackSnapshot snapshot, boolean targetTimedOutClear) {
            this.snapshot = snapshot;
            this.targetTimedOutClear = targetTimedOutClear;
        }
    }

    public static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }

    /**
     * Computes head-priority AF point: horizontal center, 35% down from top edge.
     */
    public static void computeHeadPoint(float left, float top, float right, float bottom, float[] outXY) {
        if (outXY == null || outXY.length < 2) {
            return;
        }
        float l = clamp(Math.min(left, right), 0f, 1f);
        float r = clamp(Math.max(left, right), 0f, 1f);
        float t = clamp(Math.min(top, bottom), 0f, 1f);
        float b = clamp(Math.max(top, bottom), 0f, 1f);
        outXY[0] = clamp(0.5f * (l + r), 0f, 1f);
        outXY[1] = clamp(t + 0.35f * (b - t), 0f, 1f);
    }

    /**
     * Computes velocity-lead AF point when the bird is in fast motion (e.g. takeoff/flight),
     * capped to avoid overshooting past the subject.
     */
    public static void computeLeadHeadPoint(TrackSnapshot snap, float leadSec, float[] outXY) {
        if (outXY == null || outXY.length < 2) {
            return;
        }
        if (snap == null || !snap.hasPrimary) {
            outXY[0] = 0.5f;
            outXY[1] = 0.5f;
            return;
        }
        float hx = snap.headX;
        float hy = snap.headY;
        if (snap.fastMotion && leadSec > 0f) {
            float dx = clamp(snap.velX * leadSec, -AF_MAX_LEAD_NORM, AF_MAX_LEAD_NORM);
            float dy = clamp(snap.velY * leadSec, -AF_MAX_LEAD_NORM, AF_MAX_LEAD_NORM);
            hx = clamp(hx + dx, 0f, 1f);
            hy = clamp(hy + dy, 0f, 1f);
        }
        outXY[0] = hx;
        outXY[1] = hy;
    }

    /**
     * Decodes Ultralytics YOLOv8 / YOLO11 TFLite float output into normalized DetectionBoxes with NMS.
     * Supports both channels-first [1, C, N] (standard Ultralytics export) and channels-last [1, N, C].
     * Auto-detects class layout:
     *   - C == 5: single-class custom bird model (channel 4 = bird)
     *   - C == 6: 2-class custom bird + bird_head model (channel 4 = bird)
     *   - C >= 19: COCO 80-class model (channel 4 + 14 = 18 = bird)
     * Auto-detects normalized [0..1] vs pixel [0..inputW/H] box coordinates.
     */
    public static void decodeYoloDetections(
            float[] flatOutput,
            int dim1,
            int dim2,
            int inputW,
            int inputH,
            float minScore,
            float nmsIouThreshold,
            int maxResults,
            List<DetectionBox> outBoxes) {
        decodeYoloDetections(
                flatOutput, dim1, dim2, inputW, inputH,
                CLASS_MODE_AUTO, minScore, nmsIouThreshold, maxResults, outBoxes);
    }

    public static void decodeYoloDetections(
            float[] flatOutput,
            int dim1,
            int dim2,
            int inputW,
            int inputH,
            int classMode,
            float minScore,
            float nmsIouThreshold,
            int maxResults,
            List<DetectionBox> outBoxes) {
        if (outBoxes == null) {
            return;
        }
        outBoxes.clear();
        if (flatOutput == null || dim1 <= 0 || dim2 <= 0 || flatOutput.length < dim1 * dim2) {
            return;
        }
        boolean channelsFirst = (dim1 <= dim2);
        int channels = channelsFirst ? dim1 : dim2;
        int anchors = channelsFirst ? dim2 : dim1;
        if (channels < 5 || anchors <= 0) {
            return;
        }

        int normMode = normalizeClassMode(classMode);
        // Detect YOLO-pose bird-eye model layout: [1, 4 + 1 + 6*3 = 23, N]
        // Keypoints (synthet/eye-pose-v0): 0=beak, 1=left_eye, 2=right_eye, 3=head_top, 4=left_shoulder, 5=right_shoulder
        boolean isPoseLayout = (normMode == CLASS_MODE_EYE_POSE && channels >= 17)
                || (normMode == CLASS_MODE_AUTO && channels == 23);
        if (isPoseLayout) {
            decodeYoloEyePoseDetections(
                    flatOutput, channelsFirst, channels, anchors,
                    inputW, inputH, minScore, nmsIouThreshold, maxResults, outBoxes);
            return;
        }

        int birdChannel;
        int headChannel = -1;
        if (normMode == CLASS_MODE_SINGLE) {
            birdChannel = 4;
        } else if (normMode == CLASS_MODE_BIRD_HEAD) {
            birdChannel = 4;
            if (channels >= 6) {
                headChannel = 5;
            }
        } else if (normMode == CLASS_MODE_COCO) {
            birdChannel = (channels > 4 + COCO_BIRD_CLASS_INDEX) ? (4 + COCO_BIRD_CLASS_INDEX) : 4;
        } else {
            // AUTO
            if (channels == 5) {
                birdChannel = 4;
            } else if (channels == 6) {
                birdChannel = 4;
                headChannel = 5;
            } else if (channels > 4 + COCO_BIRD_CLASS_INDEX) {
                birdChannel = 4 + COCO_BIRD_CLASS_INDEX;
            } else {
                birdChannel = 4;
            }
        }

        List<DetectionBox> rawBirds = new ArrayList<>(16);
        List<DetectionBox> rawHeads = (headChannel >= 0) ? new ArrayList<>(8) : null;
        float invW = (inputW > 0) ? (1.0f / inputW) : 1.0f;
        float invH = (inputH > 0) ? (1.0f / inputH) : 1.0f;

        for (int a = 0; a < anchors; a++) {
            float birdScore = channelsFirst
                    ? flatOutput[birdChannel * anchors + a]
                    : flatOutput[a * channels + birdChannel];
            float headScore = (headChannel >= 0)
                    ? (channelsFirst ? flatOutput[headChannel * anchors + a] : flatOutput[a * channels + headChannel])
                    : -1f;
            boolean keepBird = (!Float.isNaN(birdScore) && birdScore >= minScore);
            boolean keepHead = (rawHeads != null && !Float.isNaN(headScore) && headScore >= minScore);
            if (!keepBird && !keepHead) {
                continue;
            }
            float cx;
            float cy;
            float bw;
            float bh;
            if (channelsFirst) {
                cx = flatOutput[a];
                cy = flatOutput[anchors + a];
                bw = flatOutput[2 * anchors + a];
                bh = flatOutput[3 * anchors + a];
            } else {
                int base = a * channels;
                cx = flatOutput[base];
                cy = flatOutput[base + 1];
                bw = flatOutput[base + 2];
                bh = flatOutput[base + 3];
            }
            if (bw <= 0f || bh <= 0f || Float.isNaN(cx) || Float.isNaN(cy)) {
                continue;
            }
            if (cx > 2.0f || cy > 2.0f || bw > 2.0f || bh > 2.0f) {
                cx *= invW;
                cy *= invH;
                bw *= invW;
                bh *= invH;
            }
            float l = clamp(cx - bw * 0.5f, 0f, 1f);
            float t = clamp(cy - bh * 0.5f, 0f, 1f);
            float r = clamp(cx + bw * 0.5f, 0f, 1f);
            float b = clamp(cy + bh * 0.5f, 0f, 1f);
            if ((r - l) >= 0.01f && (b - t) >= 0.01f) {
                if (keepBird) {
                    rawBirds.add(new DetectionBox(l, t, r, b, clamp(birdScore, 0f, 1f)));
                }
                if (keepHead) {
                    rawHeads.add(new DetectionBox(l, t, r, b, clamp(headScore, 0f, 1f)));
                }
            }
        }
        if (rawBirds.isEmpty()) {
            return;
        }
        List<DetectionBox> nmsBirds = applyGreedyNms(rawBirds, nmsIouThreshold, Math.max(1, maxResults));
        if (rawHeads == null || rawHeads.isEmpty()) {
            outBoxes.addAll(nmsBirds);
            return;
        }
        List<DetectionBox> nmsHeads = applyGreedyNms(rawHeads, nmsIouThreshold, Math.max(1, maxResults));
        for (int i = 0; i < nmsBirds.size(); i++) {
            DetectionBox bird = nmsBirds.get(i);
            DetectionBox bestHead = null;
            float padX = bird.width() * 0.12f;
            float padY = bird.height() * 0.12f;
            for (int h = 0; h < nmsHeads.size(); h++) {
                DetectionBox head = nmsHeads.get(h);
                float hcx = head.centerX();
                float hcy = head.centerY();
                if (hcx >= bird.left - padX && hcx <= bird.right + padX
                        && hcy >= bird.top - padY && hcy <= bird.bottom + padY) {
                    if (bestHead == null || head.score > bestHead.score) {
                        bestHead = head;
                    }
                }
            }
            if (bestHead != null) {
                outBoxes.add(new DetectionBox(
                        bird.left, bird.top, bird.right, bird.bottom, bird.score,
                        true, bestHead.centerX(), bestHead.centerY()));
            } else {
                outBoxes.add(bird);
            }
        }
    }

    private static void decodeYoloEyePoseDetections(
            float[] flatOutput,
            boolean channelsFirst,
            int channels,
            int anchors,
            int inputW,
            int inputH,
            float minScore,
            float nmsIouThreshold,
            int maxResults,
            List<DetectionBox> outBoxes) {
        List<DetectionBox> rawBirds = new ArrayList<>(16);
        float invW = (inputW > 0) ? (1.0f / inputW) : 1.0f;
        float invH = (inputH > 0) ? (1.0f / inputH) : 1.0f;
        int numKpts = Math.max(0, (channels - 5) / 3);

        for (int a = 0; a < anchors; a++) {
            float birdScore = channelsFirst
                    ? flatOutput[4 * anchors + a]
                    : flatOutput[a * channels + 4];
            if (Float.isNaN(birdScore) || birdScore < minScore) {
                continue;
            }
            float cx;
            float cy;
            float bw;
            float bh;
            if (channelsFirst) {
                cx = flatOutput[a];
                cy = flatOutput[anchors + a];
                bw = flatOutput[2 * anchors + a];
                bh = flatOutput[3 * anchors + a];
            } else {
                int base = a * channels;
                cx = flatOutput[base];
                cy = flatOutput[base + 1];
                bw = flatOutput[base + 2];
                bh = flatOutput[base + 3];
            }
            if (bw <= 0f || bh <= 0f || Float.isNaN(cx) || Float.isNaN(cy)) {
                continue;
            }
            boolean pixelCoords = (cx > 2.0f || cy > 2.0f || bw > 2.0f || bh > 2.0f);
            if (pixelCoords) {
                cx *= invW;
                cy *= invH;
                bw *= invW;
                bh *= invH;
            }
            float l = clamp(cx - bw * 0.5f, 0f, 1f);
            float t = clamp(cy - bh * 0.5f, 0f, 1f);
            float r = clamp(cx + bw * 0.5f, 0f, 1f);
            float b = clamp(cy + bh * 0.5f, 0f, 1f);
            if ((r - l) < 0.01f || (b - t) < 0.01f) {
                continue;
            }

            boolean hasEye = false;
            float eyeX = 0.5f;
            float eyeY = 0.5f;
            if (numKpts >= 4) {
                float padX = (r - l) * 0.15f;
                float padY = (b - t) * 0.15f;
                // Keypoints: 0=beak, 1=left_eye, 2=right_eye, 3=head_top
                float leX = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 5 + 1 * 3);
                float leY = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 5 + 1 * 3 + 1);
                float leC = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 5 + 1 * 3 + 2);
                float reX = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 5 + 2 * 3);
                float reY = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 5 + 2 * 3 + 1);
                float reC = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 5 + 2 * 3 + 2);
                if (pixelCoords || leX > 2.0f || leY > 2.0f) {
                    leX *= invW;
                    leY *= invH;
                }
                if (pixelCoords || reX > 2.0f || reY > 2.0f) {
                    reX *= invW;
                    reY *= invH;
                }
                boolean leOk = isValidPosePoint(leX, leY, leC, l - padX, t - padY, r + padX, b + padY);
                boolean reOk = isValidPosePoint(reX, reY, reC, l - padX, t - padY, r + padX, b + padY);
                if (leOk && reOk) {
                    hasEye = true;
                    if (Math.abs(leC - reC) <= 0.05f) {
                        eyeX = 0.5f * (leX + reX);
                        eyeY = 0.5f * (leY + reY);
                    } else if (leC > reC) {
                        eyeX = leX;
                        eyeY = leY;
                    } else {
                        eyeX = reX;
                        eyeY = reY;
                    }
                } else if (leOk) {
                    hasEye = true;
                    eyeX = leX;
                    eyeY = leY;
                } else if (reOk) {
                    hasEye = true;
                    eyeX = reX;
                    eyeY = reY;
                } else {
                    // Fallback to head_top (3) and beak (0) when eyes are occluded or profile-turned
                    float bkX = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 5);
                    float bkY = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 6);
                    float bkC = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 7);
                    float htX = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 5 + 3 * 3);
                    float htY = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 5 + 3 * 3 + 1);
                    float htC = readPoseChannel(flatOutput, channelsFirst, channels, anchors, a, 5 + 3 * 3 + 2);
                    if (pixelCoords || bkX > 2.0f || bkY > 2.0f) {
                        bkX *= invW;
                        bkY *= invH;
                    }
                    if (pixelCoords || htX > 2.0f || htY > 2.0f) {
                        htX *= invW;
                        htY *= invH;
                    }
                    boolean bkOk = isValidPosePoint(bkX, bkY, bkC, l - padX, t - padY, r + padX, b + padY);
                    boolean htOk = isValidPosePoint(htX, htY, htC, l - padX, t - padY, r + padX, b + padY);
                    if (htOk && bkOk) {
                        hasEye = true;
                        eyeX = 0.55f * htX + 0.45f * bkX;
                        eyeY = 0.55f * htY + 0.45f * bkY;
                    } else if (htOk) {
                        hasEye = true;
                        eyeX = htX;
                        eyeY = htY;
                    } else if (bkOk) {
                        hasEye = true;
                        eyeX = bkX;
                        eyeY = bkY;
                    }
                }
            }
            rawBirds.add(new DetectionBox(
                    l, t, r, b, clamp(birdScore, 0f, 1f),
                    hasEye, clamp(eyeX, 0f, 1f), clamp(eyeY, 0f, 1f)));
        }
        if (rawBirds.isEmpty()) {
            return;
        }
        outBoxes.addAll(applyGreedyNms(rawBirds, nmsIouThreshold, Math.max(1, maxResults)));
    }

    private static float readPoseChannel(
            float[] flatOutput, boolean channelsFirst, int channels, int anchors, int anchorIdx, int chIdx) {
        return channelsFirst
                ? flatOutput[chIdx * anchors + anchorIdx]
                : flatOutput[anchorIdx * channels + chIdx];
    }

    private static boolean isValidPosePoint(
            float x, float y, float conf, float minX, float minY, float maxX, float maxY) {
        return !Float.isNaN(x) && !Float.isNaN(y) && !Float.isNaN(conf)
                && conf >= POSE_KPT_MIN_CONF
                && x >= minX && x <= maxX && y >= minY && y <= maxY;
    }

    /**
     * Computes a padded square ROI [roiL, roiT, roiR, roiB] in [0..1] around a Stage-1 bird box
     * so Stage-2 eye-pose sees a close-up bird matching its CUB-200-2011 training distribution.
     */
    public static void computeEyePoseCropRoi(DetectionBox bird, float[] outRoi4) {
        if (outRoi4 == null || outRoi4.length < 4) {
            return;
        }
        if (bird == null) {
            outRoi4[0] = 0f;
            outRoi4[1] = 0f;
            outRoi4[2] = 1f;
            outRoi4[3] = 1f;
            return;
        }
        float side = clamp(Math.max(bird.width(), bird.height()) * 1.45f, 0.18f, 1.0f);
        float half = side * 0.5f;
        float cx = clamp(bird.centerX(), half, Math.max(half, 1f - half));
        float cy = clamp(bird.centerY(), half, Math.max(half, 1f - half));
        outRoi4[0] = clamp(cx - half, 0f, 1f);
        outRoi4[1] = clamp(cy - half, 0f, 1f);
        outRoi4[2] = clamp(cx + half, 0f, 1f);
        outRoi4[3] = clamp(cy + half, 0f, 1f);
    }

    /**
     * Maps Stage-2 eye-pose keypoint detections from ROI [0..1] back into full-frame [0..1]
     * coordinates, gated to lie inside the Stage-1 bird bounding box (with 10% margin).
     */
    public static DetectionBox mapEyePoseRoiResultToFullFrame(
            List<DetectionBox> roiBoxes,
            float roiL,
            float roiT,
            float roiR,
            float roiB,
            DetectionBox stage1Bird) {
        if (stage1Bird == null || roiBoxes == null || roiBoxes.isEmpty()) {
            return stage1Bird;
        }
        float roiW = roiR - roiL;
        float roiH = roiB - roiT;
        if (roiW <= 1e-4f || roiH <= 1e-4f) {
            return stage1Bird;
        }
        float padX = stage1Bird.width() * 0.10f;
        float padY = stage1Bird.height() * 0.10f;
        DetectionBox best = null;
        float bestRank = -1f;
        float bestFullX = 0.5f;
        float bestFullY = 0.5f;
        for (int i = 0; i < roiBoxes.size(); i++) {
            DetectionBox d = roiBoxes.get(i);
            if (d == null || !d.hasAiHead || d.score < EYE_POSE_STAGE2_MIN_SCORE) {
                continue;
            }
            float fx = roiL + d.aiHeadX * roiW;
            float fy = roiT + d.aiHeadY * roiH;
            if (fx < stage1Bird.left - padX || fx > stage1Bird.right + padX
                    || fy < stage1Bird.top - padY || fy > stage1Bird.bottom + padY) {
                continue;
            }
            // Prefer detection whose mapped box overlaps Stage-1 bird strongly and has high confidence
            float bl = roiL + d.left * roiW;
            float bt = roiT + d.top * roiH;
            float br = roiL + d.right * roiW;
            float bb = roiT + d.bottom * roiH;
            float iou = computeIoU(stage1Bird.left, stage1Bird.top, stage1Bird.right, stage1Bird.bottom, bl, bt, br, bb);
            float rank = d.score * (0.35f + 0.65f * iou);
            if (rank > bestRank) {
                bestRank = rank;
                best = d;
                bestFullX = clamp(fx, stage1Bird.left, stage1Bird.right);
                bestFullY = clamp(fy, stage1Bird.top, stage1Bird.bottom);
            }
        }
        if (best == null) {
            return stage1Bird;
        }
        return new DetectionBox(
                stage1Bird.left, stage1Bird.top, stage1Bird.right, stage1Bird.bottom,
                stage1Bird.score, true, bestFullX, bestFullY);
    }

    private static List<DetectionBox> applyGreedyNms(
            List<DetectionBox> raw, float nmsIouThreshold, int cap) {
        raw.sort((b1, b2) -> Float.compare(b2.score, b1.score));
        List<DetectionBox> kept = new ArrayList<>(Math.min(cap, raw.size()));
        for (int i = 0; i < raw.size() && kept.size() < cap; i++) {
            DetectionBox cand = raw.get(i);
            boolean suppressed = false;
            for (int j = 0; j < kept.size(); j++) {
                DetectionBox k = kept.get(j);
                if (computeIoU(cand.left, cand.top, cand.right, cand.bottom,
                        k.left, k.top, k.right, k.bottom) >= nmsIouThreshold) {
                    suppressed = true;
                    break;
                }
            }
            if (!suppressed) {
                kept.add(cand);
            }
        }
        return kept;
    }

    public static boolean isPointInsidePrimary(TrackSnapshot snap, float nx, float ny, float padding) {
        if (snap == null || !snap.hasPrimary) {
            return false;
        }
        float pad = Math.max(0f, padding);
        return nx >= snap.left - pad && nx <= snap.right + pad
                && ny >= snap.top - pad && ny <= snap.bottom + pad;
    }

    public static float computeIoU(
            float l1, float t1, float r1, float b1,
            float l2, float t2, float r2, float b2) {
        float il = Math.max(l1, l2);
        float it = Math.max(t1, t2);
        float ir = Math.min(r1, r2);
        float ib = Math.min(b1, b2);
        float iw = Math.max(0f, ir - il);
        float ih = Math.max(0f, ib - it);
        float inter = iw * ih;
        if (inter <= 0f) {
            return 0f;
        }
        float a1 = Math.max(0f, r1 - l1) * Math.max(0f, b1 - t1);
        float a2 = Math.max(0f, r2 - l2) * Math.max(0f, b2 - t2);
        float union = a1 + a2 - inter;
        return union > 1e-8f ? (inter / union) : 0f;
    }

    public static float computeAdaptivePosAlpha(float moveDist) {
        float t = clamp((moveDist - ADAPTIVE_MOVE_LOW) / (ADAPTIVE_MOVE_HIGH - ADAPTIVE_MOVE_LOW), 0f, 1f);
        return EMA_POS_ALPHA + (EMA_POS_ALPHA_MAX - EMA_POS_ALPHA) * t;
    }

    /**
     * Reprojects a snapshot from its capture frame metadata to the current preview frame using
     * gyro delta + EIS correction delta (translation + aspect-aware center roll) without extrapolating.
     */
    public static TrackSnapshot reprojectSnapshotToFrame(
            TrackSnapshot snapshot,
            long curRealtimeNs,
            float curTx,
            float curTy,
            float curRollDeg,
            float curScaleK,
            float curDispVw,
            float curDispVh,
            int curSlotKey,
            float stepX,
            float stepY,
            float stepRollDeg) {
        if (snapshot == null || (!snapshot.hasPrimary && snapshot.candidates.length == 0)) {
            return snapshot;
        }
        if (snapshot.captureRealtimeNs <= 0L
                || curRealtimeNs <= snapshot.captureRealtimeNs
                || (curRealtimeNs - snapshot.captureRealtimeNs) > MAX_REPROJECT_AGE_NS
                || snapshot.capSlotKey != curSlotKey) {
            return snapshot;
        }
        float dispVw = (curDispVw > 0f) ? curDispVw : snapshot.capDispVw;
        float dispVh = (curDispVh > 0f) ? curDispVh : snapshot.capDispVh;
        float scaleK = (curScaleK > 0f) ? curScaleK : snapshot.capScaleK;
        if (dispVw <= 0f || dispVh <= 0f || scaleK <= 0f) {
            return snapshot;
        }

        float dxGl = scaleK * (stepX + (curTx - snapshot.capTx));
        float dyGl = scaleK * (stepY + (curTy - snapshot.capTy));
        float deltaRollDeg = stepRollDeg + (curRollDeg - snapshot.capRollDeg);
        if (Math.abs(dxGl) < 1e-4f && Math.abs(dyGl) < 1e-4f && Math.abs(deltaRollDeg) < 1e-4f) {
            return snapshot;
        }

        double rad = Math.toRadians(deltaRollDeg);
        float cosR = (float) Math.cos(rad);
        float sinR = (float) Math.sin(rad);
        float invVw = 1.0f / dispVw;
        float invVh = 1.0f / dispVh;

        float nl = snapshot.left;
        float nt = snapshot.top;
        float nr = snapshot.right;
        float nb = snapshot.bottom;
        float nhx = snapshot.headX;
        float nhy = snapshot.headY;
        if (snapshot.hasPrimary) {
            float halfW = 0.5f * Math.max(0f, snapshot.right - snapshot.left);
            float halfH = 0.5f * Math.max(0f, snapshot.bottom - snapshot.top);
            float cx = 0.5f * (snapshot.left + snapshot.right);
            float cy = 0.5f * (snapshot.top + snapshot.bottom);
            float xGl = (cx - 0.5f) * dispVw;
            float yGl = (0.5f - cy) * dispVh;
            float rxGl = xGl * cosR - yGl * sinR;
            float ryGl = xGl * sinR + yGl * cosR;
            float ncx = 0.5f + (rxGl + dxGl) * invVw;
            float ncy = 0.5f - (ryGl + dyGl) * invVh;
            nl = clamp(ncx - halfW, 0f, 1f);
            nr = clamp(ncx + halfW, 0f, 1f);
            nt = clamp(ncy - halfH, 0f, 1f);
            nb = clamp(ncy + halfH, 0f, 1f);

            float hxGl = (snapshot.headX - 0.5f) * dispVw;
            float hyGl = (0.5f - snapshot.headY) * dispVh;
            float hrxGl = hxGl * cosR - hyGl * sinR;
            float hryGl = hxGl * sinR + hyGl * cosR;
            nhx = clamp(0.5f + (hrxGl + dxGl) * invVw, 0f, 1f);
            nhy = clamp(0.5f - (hryGl + dyGl) * invVh, 0f, 1f);
        }

        DetectionBox[] nextCands = TrackSnapshot.NO_CANDIDATES;
        if (snapshot.candidates != null && snapshot.candidates.length > 0) {
            nextCands = new DetectionBox[snapshot.candidates.length];
            for (int i = 0; i < snapshot.candidates.length; i++) {
                DetectionBox c = snapshot.candidates[i];
                float halfW = 0.5f * c.width();
                float halfH = 0.5f * c.height();
                float xGl = (c.centerX() - 0.5f) * dispVw;
                float yGl = (0.5f - c.centerY()) * dispVh;
                float rxGl = xGl * cosR - yGl * sinR;
                float ryGl = xGl * sinR + yGl * cosR;
                float ncx = 0.5f + (rxGl + dxGl) * invVw;
                float ncy = 0.5f - (ryGl + dyGl) * invVh;
                nextCands[i] = new DetectionBox(
                        clamp(ncx - halfW, 0f, 1f),
                        clamp(ncy - halfH, 0f, 1f),
                        clamp(ncx + halfW, 0f, 1f),
                        clamp(ncy + halfH, 0f, 1f),
                        c.score);
            }
        }

        return new TrackSnapshot(
                snapshot.hasPrimary, nl, nt, nr, nb, snapshot.score, nhx, nhy,
                snapshot.predicting, snapshot.trackId, snapshot.lastSeenMs, nextCands,
                snapshot.captureRealtimeNs, snapshot.capTx, snapshot.capTy, snapshot.capRollDeg,
                snapshot.capScaleK, snapshot.capDispVw, snapshot.capDispVh, snapshot.capSlotKey,
                snapshot.velX, snapshot.velY, snapshot.fastMotion, snapshot.hasAiHead);
    }

    /**
     * Maps a preview-normalized box [0..1] (top-left origin) to GL surface pixel rect [glLeft, glBottom, glRight, glTop].
     */
    public static void mapNormalizedBoxToGlSurface(
            float left,
            float top,
            float right,
            float bottom,
            int previewRot,
            int rearEncRot,
            boolean swapRotate90,
            int encW,
            int encH,
            int[] outGlRect) {
        if (outGlRect == null || outGlRect.length < 4 || encW <= 0 || encH <= 0) {
            return;
        }
        float u0 = clamp(Math.min(left, right), 0f, 1f);
        float u1 = clamp(Math.max(left, right), 0f, 1f);
        float v0 = clamp(Math.min(top, bottom), 0f, 1f);
        float v1 = clamp(Math.max(top, bottom), 0f, 1f);

        int totalCcwDeg = (((rearEncRot - previewRot) + (swapRotate90 ? 90 : 0)) % 360 + 360) % 360;
        float gx0;
        float gy0;
        float gx1;
        float gy1;
        switch (totalCcwDeg) {
            case 90:
                gx0 = v0;
                gy0 = u0;
                gx1 = v1;
                gy1 = u1;
                break;
            case 180:
                gx0 = 1f - u1;
                gy0 = v0;
                gx1 = 1f - u0;
                gy1 = v1;
                break;
            case 270:
                gx0 = 1f - v1;
                gy0 = 1f - u1;
                gx1 = 1f - v0;
                gy1 = 1f - u0;
                break;
            case 0:
            default:
                gx0 = u0;
                gy0 = 1f - v1;
                gx1 = u1;
                gy1 = 1f - v0;
                break;
        }
        int px0 = Math.max(0, Math.min(encW, Math.round(gx0 * encW)));
        int py0 = Math.max(0, Math.min(encH, Math.round(gy0 * encH)));
        int px1 = Math.max(0, Math.min(encW, Math.round(gx1 * encW)));
        int py1 = Math.max(0, Math.min(encH, Math.round(gy1 * encH)));
        outGlRect[0] = Math.min(px0, px1);
        outGlRect[1] = Math.min(py0, py1);
        outGlRect[2] = Math.max(px0, px1);
        outGlRect[3] = Math.max(py0, py1);
    }

    /**
     * Rotates a preview-normalized box (top-left origin) from previewRot to upright photoPreviewRot.
     */
    public static void mapNormalizedBoxToPhotoOrientation(
            float left,
            float top,
            float right,
            float bottom,
            int previewRot,
            int photoPreviewRot,
            float[] outNormRect) {
        if (outNormRect == null || outNormRect.length < 4) {
            return;
        }
        float u0 = clamp(Math.min(left, right), 0f, 1f);
        float u1 = clamp(Math.max(left, right), 0f, 1f);
        float v0 = clamp(Math.min(top, bottom), 0f, 1f);
        float v1 = clamp(Math.max(top, bottom), 0f, 1f);
        int deltaCcw = ((photoPreviewRot - previewRot) % 360 + 360) % 360;
        switch (deltaCcw) {
            case 90:
                outNormRect[0] = v0;
                outNormRect[1] = 1f - u1;
                outNormRect[2] = v1;
                outNormRect[3] = 1f - u0;
                break;
            case 180:
                outNormRect[0] = 1f - u1;
                outNormRect[1] = 1f - v1;
                outNormRect[2] = 1f - u0;
                outNormRect[3] = 1f - v0;
                break;
            case 270:
                outNormRect[0] = 1f - v1;
                outNormRect[1] = u0;
                outNormRect[2] = 1f - v0;
                outNormRect[3] = u1;
                break;
            case 0:
            default:
                outNormRect[0] = u0;
                outNormRect[1] = v0;
                outNormRect[2] = u1;
                outNormRect[3] = v1;
                break;
        }
    }

    /**
     * Maps a preview-normalized box (relative to eisRect) into ORIG aspect-cropped photo normalized coords.
     */
    public static void mapPreviewBoxIntoOrigPhoto(
            float[] previewBoxNorm,
            int[] eisRect,
            int[] aspectRect,
            float[] outNormRect) {
        if (previewBoxNorm == null || previewBoxNorm.length < 4
                || eisRect == null || eisRect.length < 4
                || aspectRect == null || aspectRect.length < 4
                || outNormRect == null || outNormRect.length < 4) {
            return;
        }
        float ew = Math.max(1f, (float) (eisRect[2] - eisRect[0]));
        float eh = Math.max(1f, (float) (eisRect[3] - eisRect[1]));
        float aw = Math.max(1f, (float) (aspectRect[2] - aspectRect[0]));
        float ah = Math.max(1f, (float) (aspectRect[3] - aspectRect[1]));

        float fx0 = eisRect[0] + clamp(previewBoxNorm[0], 0f, 1f) * ew;
        float fy0 = eisRect[1] + clamp(previewBoxNorm[1], 0f, 1f) * eh;
        float fx1 = eisRect[0] + clamp(previewBoxNorm[2], 0f, 1f) * ew;
        float fy1 = eisRect[1] + clamp(previewBoxNorm[3], 0f, 1f) * eh;

        outNormRect[0] = clamp((fx0 - aspectRect[0]) / aw, 0f, 1f);
        outNormRect[1] = clamp((fy0 - aspectRect[1]) / ah, 0f, 1f);
        outNormRect[2] = clamp((fx1 - aspectRect[0]) / aw, 0f, 1f);
        outNormRect[3] = clamp((fy1 - aspectRect[1]) / ah, 0f, 1f);
    }

    public static final class TrackerState {
        private boolean hasPrimary = false;
        private float cx = 0.5f;
        private float cy = 0.5f;
        private float w = 0f;
        private float h = 0f;
        private float velX = 0f;
        private float velY = 0f;
        private float score = 0f;
        private boolean predicting = false;
        private boolean fastMotion = false;
        private int fastMotionStreak = 0;
        private float prevWorldStepDx = 0f;
        private float prevWorldStepDy = 0f;
        private long fastMotionHoldUntilMs = 0L;
        private boolean hasAiHead = false;
        private float aiHeadX = 0.5f;
        private float aiHeadY = 0.5f;
        private int trackId = 0;
        private long lastSeenMs = 0L;
        private long lastUpdateMs = 0L;
        private DetectionBox[] lastCandidates = TrackSnapshot.NO_CANDIDATES;

        public void reset() {
            hasPrimary = false;
            cx = 0.5f;
            cy = 0.5f;
            w = 0f;
            h = 0f;
            velX = 0f;
            velY = 0f;
            score = 0f;
            predicting = false;
            fastMotion = false;
            fastMotionStreak = 0;
            prevWorldStepDx = 0f;
            prevWorldStepDy = 0f;
            fastMotionHoldUntilMs = 0L;
            hasAiHead = false;
            aiHeadX = 0.5f;
            aiHeadY = 0.5f;
            lastSeenMs = 0L;
            lastUpdateMs = 0L;
            lastCandidates = TrackSnapshot.NO_CANDIDATES;
        }

        public TrackSnapshot currentSnapshot() {
            if (!hasPrimary) {
                if (lastCandidates.length == 0) {
                    return TrackSnapshot.EMPTY;
                }
                return new TrackSnapshot(
                        false, 0f, 0f, 0f, 0f, 0f, 0.5f, 0.5f, false, trackId, lastSeenMs, lastCandidates);
            }
            float l = clamp(cx - w * 0.5f, 0f, 1f);
            float t = clamp(cy - h * 0.5f, 0f, 1f);
            float r = clamp(cx + w * 0.5f, 0f, 1f);
            float b = clamp(cy + h * 0.5f, 0f, 1f);
            float hx;
            float hy;
            if (hasAiHead) {
                hx = clamp(aiHeadX, l, r);
                hy = clamp(aiHeadY, t, b);
            } else {
                float[] head = new float[2];
                computeHeadPoint(l, t, r, b, head);
                hx = head[0];
                hy = head[1];
            }
            return new TrackSnapshot(
                    true, l, t, r, b, score, hx, hy, predicting, trackId, lastSeenMs, lastCandidates,
                    0L, 0f, 0f, 0f, 1f, 0f, 0f, 0,
                    velX, velY, fastMotion, hasAiHead);
        }

        public UpdateResult updateDetections(List<DetectionBox> rawDetections, long nowMs) {
            return updateDetections(rawDetections, nowMs, true);
        }

        public UpdateResult updateDetections(List<DetectionBox> rawDetections, long nowMs, boolean predictEnabled) {
            return updateDetections(rawDetections, nowMs, predictEnabled, predictEnabled);
        }

        public UpdateResult updateDetections(
                List<DetectionBox> rawDetections,
                long nowMs,
                boolean predictEnabled,
                boolean flightPredictEnabled) {
            return updateDetections(
                    rawDetections, nowMs, predictEnabled, flightPredictEnabled,
                    0f, 0f, 0f, 0f, 0f, false);
        }

        /**
         * Updates tracking state with optional gyro+EIS camera motion compensation
         * (dxGl, dyGl, deltaRollDeg in display GL units with dispVw/dispVh) so hand shake
         * and camera panning are subtracted before estimating world-relative bird velocity
         * and takeoff/flight motion.
         */
        public UpdateResult updateDetections(
                List<DetectionBox> rawDetections,
                long nowMs,
                boolean predictEnabled,
                boolean flightPredictEnabled,
                float camDxGl,
                float camDyGl,
                float camDeltaRollDeg,
                float camDispVw,
                float camDispVh,
                boolean camCompValid) {
            return updateDetections(
                    rawDetections, nowMs, predictEnabled, flightPredictEnabled,
                    camDxGl, camDyGl, camDeltaRollDeg, camDispVw, camDispVh, camCompValid,
                    MIN_SCORE);
        }

        public UpdateResult updateDetections(
                List<DetectionBox> rawDetections,
                long nowMs,
                boolean predictEnabled,
                boolean flightPredictEnabled,
                float camDxGl,
                float camDyGl,
                float camDeltaRollDeg,
                float camDispVw,
                float camDispVh,
                boolean camCompValid,
                float minScore) {
            float acquireMin = normalizeMinScore(minScore);
            float holdMin = computeHoldMinScore(acquireMin);
            List<DetectionBox> valid = new ArrayList<>();
            List<DetectionBox> lowValid = new ArrayList<>();
            if (rawDetections != null) {
                for (int i = 0; i < rawDetections.size(); i++) {
                    DetectionBox d = rawDetections.get(i);
                    if (d == null || d.width() < 0.01f || d.height() < 0.01f) {
                        continue;
                    }
                    if (d.score >= acquireMin) {
                        valid.add(d);
                    } else if (predictEnabled && d.score >= holdMin) {
                        lowValid.add(d);
                    }
                }
            }

            if (hasPrimary) {
                if (!predictEnabled) {
                    velX = 0f;
                    velY = 0f;
                }
                // Project previous locked center forward by camera gyro+EIS motion to isolate world bird motion
                float compCx = cx;
                float compCy = cy;
                if (camCompValid && camDispVw > 0f && camDispVh > 0f
                        && (Math.abs(camDxGl) >= 1e-4f || Math.abs(camDyGl) >= 1e-4f || Math.abs(camDeltaRollDeg) >= 1e-4f)) {
                    double rad = Math.toRadians(camDeltaRollDeg);
                    float cosR = (float) Math.cos(rad);
                    float sinR = (float) Math.sin(rad);
                    float invVw = 1.0f / camDispVw;
                    float invVh = 1.0f / camDispVh;
                    float xGl = (cx - 0.5f) * camDispVw;
                    float yGl = (0.5f - cy) * camDispVh;
                    float rxGl = xGl * cosR - yGl * sinR;
                    float ryGl = xGl * sinR + yGl * cosR;
                    compCx = clamp(0.5f + (rxGl + camDxGl) * invVw, 0f, 1f);
                    compCy = clamp(0.5f - (ryGl + camDyGl) * invVh, 0f, 1f);
                    if (hasAiHead) {
                        float hxGl = (aiHeadX - 0.5f) * camDispVw;
                        float hyGl = (0.5f - aiHeadY) * camDispVh;
                        float hrxGl = hxGl * cosR - hyGl * sinR;
                        float hryGl = hxGl * sinR + hyGl * cosR;
                        aiHeadX = clamp(0.5f + (hrxGl + camDxGl) * invVw, 0f, 1f);
                        aiHeadY = clamp(0.5f - (hryGl + camDyGl) * invVh, 0f, 1f);
                    }
                }
                float halfW = w * 0.5f;
                float halfH = h * 0.5f;
                float predCx = compCx;
                float predCy = compCy;
                float predDt = 0f;
                if (predictEnabled) {
                    predDt = (lastUpdateMs > 0L && nowMs > lastUpdateMs)
                            ? Math.min(0.25f, (nowMs - lastUpdateMs) * 0.001f)
                            : 0f;
                    predCx = clamp(compCx + velX * predDt, halfW, Math.max(halfW, 1f - halfW));
                    predCy = clamp(compCy + velY * predDt, halfH, Math.max(halfH, 1f - halfH));
                }
                float pLeft = clamp(predCx - halfW, 0f, 1f);
                float pTop = clamp(predCy - halfH, 0f, 1f);
                float pRight = clamp(predCx + halfW, 0f, 1f);
                float pBottom = clamp(predCy + halfH, 0f, 1f);
                float primArea = Math.max(1e-5f, (pRight - pLeft) * (pBottom - pTop));
                float curSpeed = (float) Math.hypot(velX, velY);
                float baseFallbackDist = predictEnabled ? 0.26f : CENTER_FALLBACK_MAX_DIST;
                float dynamicFallbackDist = clamp(
                        baseFallbackDist + curSpeed * Math.max(0.10f, predDt) * 1.35f,
                        baseFallbackDist,
                        FAST_FALLBACK_MAX_DIST);

                int bestIdx = -1;
                boolean matchedFromLow = false;
                float bestIou = -1f;
                float bestScore = -1f;
                for (int i = 0; i < valid.size(); i++) {
                    DetectionBox d = valid.get(i);
                    float iou = computeIoU(pLeft, pTop, pRight, pBottom, d.left, d.top, d.right, d.bottom);
                    if (iou >= IOU_MATCH_THRESHOLD && (iou > bestIou + 1e-4f
                            || (Math.abs(iou - bestIou) <= 1e-4f && d.score > bestScore))) {
                        bestIou = iou;
                        bestScore = d.score;
                        bestIdx = i;
                    }
                }

                if (bestIdx < 0) {
                    float bestDist = dynamicFallbackDist;
                    float minAreaRatio = (fastMotion || curSpeed >= FAST_MOTION_SPEED_THRESH) ? 0.18f : 0.25f;
                    float maxAreaRatio = (fastMotion || curSpeed >= FAST_MOTION_SPEED_THRESH) ? 6.0f : 4.8f;
                    for (int i = 0; i < valid.size(); i++) {
                        DetectionBox d = valid.get(i);
                        float areaRatio = d.area() / primArea;
                        if (areaRatio < minAreaRatio || areaRatio > maxAreaRatio) {
                            continue;
                        }
                        float dist = (float) Math.hypot(d.centerX() - predCx, d.centerY() - predCy);
                        if (dist <= bestDist) {
                            bestDist = dist;
                            bestIdx = i;
                        }
                    }
                }

                // Dual-threshold occlusion hold: match lower-confidence bird detections near predicted box
                if (bestIdx < 0 && !lowValid.isEmpty()) {
                    float lowBestIou = -1f;
                    float lowBestScore = -1f;
                    for (int i = 0; i < lowValid.size(); i++) {
                        DetectionBox d = lowValid.get(i);
                        float iou = computeIoU(pLeft, pTop, pRight, pBottom, d.left, d.top, d.right, d.bottom);
                        if (iou >= LOW_SCORE_IOU_THRESHOLD && (iou > lowBestIou + 1e-4f
                                || (Math.abs(iou - lowBestIou) <= 1e-4f && d.score > lowBestScore))) {
                            lowBestIou = iou;
                            lowBestScore = d.score;
                            bestIdx = i;
                            matchedFromLow = true;
                        }
                    }
                    if (bestIdx < 0) {
                        float lowMaxDist = Math.min(0.22f, Math.max(0.12f, Math.max(w, h) * 0.95f));
                        float lowBestDist = lowMaxDist;
                        for (int i = 0; i < lowValid.size(); i++) {
                            DetectionBox d = lowValid.get(i);
                            float areaRatio = d.area() / primArea;
                            if (areaRatio < 0.22f || areaRatio > 3.5f) {
                                continue;
                            }
                            float dist = (float) Math.hypot(d.centerX() - predCx, d.centerY() - predCy);
                            if (dist <= lowBestDist) {
                                lowBestDist = dist;
                                bestIdx = i;
                                matchedFromLow = true;
                            }
                        }
                    }
                }

                if (bestIdx >= 0) {
                    DetectionBox match = matchedFromLow ? lowValid.get(bestIdx) : valid.get(bestIdx);
                    float worldDx = match.centerX() - compCx;
                    float worldDy = match.centerY() - compCy;
                    float stepFromPrev = (float) Math.hypot(worldDx, worldDy);
                    float areaRatio = match.area() / primArea;
                    float instSpeed = 0f;
                    if (predictEnabled) {
                        float dtSec = (lastSeenMs > 0L && nowMs > lastSeenMs)
                                ? clamp((nowMs - lastSeenMs) * 0.001f, 0.01f, 0.5f)
                                : 0.10f;
                        float instVx = worldDx / dtSec;
                        float instVy = worldDy / dtSec;
                        instSpeed = (float) Math.hypot(instVx, instVy);
                        float velDelta = (float) Math.hypot(instVx - velX, instVy - velY);
                        // Accelerate velocity response on sudden takeoff from perch
                        float velBlend = (!matchedFromLow && (instSpeed >= FAST_MOTION_SPEED_THRESH || velDelta >= 0.35f))
                                ? 0.78f
                                : 0.50f;
                        velX = (1f - velBlend) * velX + velBlend * instVx;
                        velY = (1f - velBlend) * velY + velBlend * instVy;
                    } else {
                        velX = 0f;
                        velY = 0f;
                    }

                    float newSpeed = (float) Math.hypot(velX, velY);
                    if (!flightPredictEnabled) {
                        fastMotion = false;
                        fastMotionStreak = 0;
                        fastMotionHoldUntilMs = 0L;
                    } else {
                        float fastMinConf = Math.max(FAST_MOTION_ENTER_MIN_SCORE, acquireMin);
                        boolean highConf = (!matchedFromLow && match.score >= fastMinConf);
                        boolean wingSpreadTakeoff = (highConf && areaRatio >= 1.55f && stepFromPrev >= 0.035f);
                        boolean frameFastCand = highConf && (
                                instSpeed >= FAST_MOTION_SPEED_THRESH
                                        || newSpeed >= FAST_MOTION_SPEED_THRESH
                                        || stepFromPrev >= FAST_MOTION_STEP_THRESH
                                        || wingSpreadTakeoff);
                        if (frameFastCand) {
                            if (fastMotionStreak == 0) {
                                fastMotionStreak = 1;
                            } else {
                                float prevLen = (float) Math.hypot(prevWorldStepDx, prevWorldStepDy);
                                float cosSim = (prevLen > 1e-4f && stepFromPrev > 1e-4f)
                                        ? ((prevWorldStepDx * worldDx + prevWorldStepDy * worldDy) / (prevLen * stepFromPrev))
                                        : 0f;
                                if (cosSim >= FAST_MOTION_DIR_COS_MIN) {
                                    fastMotionStreak++;
                                } else {
                                    // Direction reversed/oscillated (hand tremor): restart confirmation
                                    fastMotionStreak = 1;
                                }
                            }
                        } else {
                            fastMotionStreak = 0;
                        }
                        if (fastMotionStreak >= 2) {
                            fastMotion = true;
                            fastMotionHoldUntilMs = nowMs + FAST_MOTION_HOLD_MS;
                        } else if (fastMotion) {
                            boolean stillMoving = !matchedFromLow && (
                                    newSpeed >= FAST_MOTION_EXIT_SPEED_THRESH
                                            || stepFromPrev >= FAST_MOTION_EXIT_STEP_THRESH);
                            if (stillMoving) {
                                fastMotionHoldUntilMs = Math.max(fastMotionHoldUntilMs, nowMs + FAST_MOTION_HOLD_MS / 2L);
                            } else if (nowMs > fastMotionHoldUntilMs) {
                                fastMotion = false;
                            }
                        }
                    }
                    prevWorldStepDx = worldDx;
                    prevWorldStepDy = worldDy;

                    float baseCx = predictEnabled ? predCx : compCx;
                    float baseCy = predictEnabled ? predCy : compCy;
                    float moveDist = (float) Math.hypot(match.centerX() - baseCx, match.centerY() - baseCy);
                    float posAlpha = computeAdaptivePosAlpha(moveDist);
                    if (matchedFromLow) {
                        // Slightly steadier update during branch occlusion to prevent jitter
                        posAlpha = Math.min(posAlpha, 0.55f);
                    } else if (fastMotion && moveDist >= ADAPTIVE_MOVE_HIGH) {
                        // Snap tightly onto rapidly departing bird without trailing lag
                        posAlpha = 0.96f;
                    }
                    float sizeAlpha = matchedFromLow ? 0.18f : (fastMotion ? 0.52f : EMA_SIZE_ALPHA);
                    cx = clamp(baseCx + posAlpha * (match.centerX() - baseCx), 0f, 1f);
                    cy = clamp(baseCy + posAlpha * (match.centerY() - baseCy), 0f, 1f);
                    w = clamp(w + sizeAlpha * (match.width() - w), 0.01f, 1f);
                    h = clamp(h + sizeAlpha * (match.height() - h), 0.01f, 1f);
                    if (match.hasAiHead) {
                        if (hasAiHead) {
                            aiHeadX = clamp(aiHeadX + posAlpha * (match.aiHeadX - aiHeadX), 0f, 1f);
                            aiHeadY = clamp(aiHeadY + posAlpha * (match.aiHeadY - aiHeadY), 0f, 1f);
                        } else {
                            hasAiHead = true;
                            aiHeadX = match.aiHeadX;
                            aiHeadY = match.aiHeadY;
                        }
                    } else {
                        hasAiHead = false;
                    }
                    score = match.score;
                    predicting = false;
                    lastSeenMs = nowMs;
                    lastUpdateMs = nowMs;
                    lastCandidates = matchedFromLow
                            ? valid.toArray(new DetectionBox[0])
                            : buildRemainingCandidates(valid, bestIdx);
                    return new UpdateResult(currentSnapshot(), false);
                }

                if (!predictEnabled) {
                    reset();
                    if (!valid.isEmpty()) {
                        return acquirePrimaryFromValid(valid, nowMs, true);
                    }
                    return new UpdateResult(TrackSnapshot.EMPTY, true);
                }

                long missingMs = Math.max(0L, nowMs - lastSeenMs);
                if (missingMs >= LOSS_CLEAR_TIMEOUT_MS) {
                    reset();
                    if (!valid.isEmpty()) {
                        return acquirePrimaryFromValid(valid, nowMs, true);
                    }
                    return new UpdateResult(TrackSnapshot.EMPTY, true);
                }

                if (missingMs < SHORT_LOSS_HOLD_MS) {
                    float stepDt = (lastUpdateMs > 0L && nowMs > lastUpdateMs)
                            ? Math.min(0.15f, (nowMs - lastUpdateMs) * 0.001f)
                            : 0f;
                    cx = clamp(cx + velX * stepDt, w * 0.5f, Math.max(w * 0.5f, 1f - w * 0.5f));
                    cy = clamp(cy + velY * stepDt, h * 0.5f, Math.max(h * 0.5f, 1f - h * 0.5f));
                    velX *= 0.85f;
                    velY *= 0.85f;
                } else {
                    velX = 0f;
                    velY = 0f;
                }
                predicting = true;
                lastUpdateMs = nowMs;
                lastCandidates = valid.toArray(new DetectionBox[0]);
                return new UpdateResult(currentSnapshot(), false);
            }

            if (!valid.isEmpty()) {
                return acquirePrimaryFromValid(valid, nowMs, false);
            }
            lastCandidates = TrackSnapshot.NO_CANDIDATES;
            return new UpdateResult(TrackSnapshot.EMPTY, false);
        }

        private UpdateResult acquirePrimaryFromValid(
                List<DetectionBox> valid, long nowMs, boolean priorCleared) {
            int bestIdx = 0;
            float bestRank = -1f;
            for (int i = 0; i < valid.size(); i++) {
                DetectionBox d = valid.get(i);
                float centerDist = (float) (Math.hypot(d.centerX() - 0.5f, d.centerY() - 0.5f) / 0.70710678);
                float rank = d.score * (1f - 0.25f * clamp(centerDist, 0f, 1f));
                if (rank > bestRank) {
                    bestRank = rank;
                    bestIdx = i;
                }
            }
            DetectionBox pick = valid.get(bestIdx);
            hasPrimary = true;
            cx = pick.centerX();
            cy = pick.centerY();
            w = pick.width();
            h = pick.height();
            velX = 0f;
            velY = 0f;
            hasAiHead = pick.hasAiHead;
            aiHeadX = pick.aiHeadX;
            aiHeadY = pick.aiHeadY;
            score = pick.score;
            predicting = false;
            fastMotion = false;
            fastMotionStreak = 0;
            prevWorldStepDx = 0f;
            prevWorldStepDy = 0f;
            fastMotionHoldUntilMs = 0L;
            trackId++;
            lastSeenMs = nowMs;
            lastUpdateMs = nowMs;
            lastCandidates = buildRemainingCandidates(valid, bestIdx);
            return new UpdateResult(currentSnapshot(), priorCleared);
        }

        private static DetectionBox[] buildRemainingCandidates(List<DetectionBox> valid, int excludeIdx) {
            if (valid.size() <= 1) {
                return TrackSnapshot.NO_CANDIDATES;
            }
            DetectionBox[] out = new DetectionBox[valid.size() - 1];
            int p = 0;
            for (int i = 0; i < valid.size(); i++) {
                if (i != excludeIdx) {
                    out[p++] = valid.get(i);
                }
            }
            return out;
        }

        public UpdateResult checkTimeout(long nowMs) {
            if (hasPrimary && (nowMs - lastSeenMs) >= LOSS_CLEAR_TIMEOUT_MS) {
                reset();
                return new UpdateResult(TrackSnapshot.EMPTY, true);
            }
            return null;
        }

        public TrackSnapshot selectCandidateAt(float nx, float ny, long nowMs) {
            if (lastCandidates.length == 0) {
                return null;
            }
            int hitIdx = -1;
            float bestArea = Float.MAX_VALUE;
            float bestDist = Float.MAX_VALUE;
            for (int i = 0; i < lastCandidates.length; i++) {
                DetectionBox c = lastCandidates[i];
                if (nx >= c.left - TAP_HIT_PADDING && nx <= c.right + TAP_HIT_PADDING
                        && ny >= c.top - TAP_HIT_PADDING && ny <= c.bottom + TAP_HIT_PADDING) {
                    float area = c.area();
                    float dist = (float) Math.hypot(c.centerX() - nx, c.centerY() - ny);
                    if (area < bestArea - 1e-4f || (Math.abs(area - bestArea) <= 1e-4f && dist < bestDist)) {
                        bestArea = area;
                        bestDist = dist;
                        hitIdx = i;
                    }
                }
            }
            if (hitIdx < 0) {
                return null;
            }
            DetectionBox chosen = lastCandidates[hitIdx];
            List<DetectionBox> nextCands = new ArrayList<>(lastCandidates.length);
            if (hasPrimary && !predicting && w >= 0.01f && h >= 0.01f) {
                nextCands.add(new DetectionBox(
                        cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f, score));
            }
            for (int i = 0; i < lastCandidates.length; i++) {
                if (i != hitIdx) {
                    nextCands.add(lastCandidates[i]);
                }
            }
            hasPrimary = true;
            cx = chosen.centerX();
            cy = chosen.centerY();
            w = chosen.width();
            h = chosen.height();
            velX = 0f;
            velY = 0f;
            hasAiHead = chosen.hasAiHead;
            aiHeadX = chosen.aiHeadX;
            aiHeadY = chosen.aiHeadY;
            score = chosen.score;
            predicting = false;
            fastMotion = false;
            fastMotionStreak = 0;
            prevWorldStepDx = 0f;
            prevWorldStepDy = 0f;
            fastMotionHoldUntilMs = 0L;
            trackId++;
            lastSeenMs = nowMs;
            lastUpdateMs = nowMs;
            lastCandidates = nextCands.toArray(new DetectionBox[0]);
            return currentSnapshot();
        }
    }

    public static final class BirdAfGate {
        private boolean active = false;
        private float lastHeadX = 0.5f;
        private float lastHeadY = 0.5f;
        private long lastAfMs = 0L;

        public boolean isActive() {
            return active;
        }

        public void reset() {
            active = false;
            lastHeadX = 0.5f;
            lastHeadY = 0.5f;
            lastAfMs = 0L;
        }

        public boolean shouldDispatchAf(float headX, float headY, long nowMs, int tier, boolean forceImmediate) {
            return shouldDispatchAf(headX, headY, nowMs, tier, forceImmediate, false);
        }

        public boolean shouldDispatchAf(
                float headX, float headY, long nowMs, int tier, boolean forceImmediate, boolean fastMotion) {
            if (!active || forceImmediate) {
                return true;
            }
            TierConfig cfg = TierConfig.forTier(tier);
            long minInterval = fastMotion ? Math.max(60L, cfg.afIntervalMs / 2L) : cfg.afIntervalMs;
            float deadzone = fastMotion ? (cfg.afDeadzoneNorm * 0.6f) : cfg.afDeadzoneNorm;
            if ((nowMs - lastAfMs) < minInterval) {
                return false;
            }
            float move = (float) Math.hypot(headX - lastHeadX, headY - lastHeadY);
            return move >= deadzone;
        }

        public void recordAfDispatched(float headX, float headY, long nowMs) {
            active = true;
            lastHeadX = clamp(headX, 0f, 1f);
            lastHeadY = clamp(headY, 0f, 1f);
            lastAfMs = nowMs;
        }
    }
}

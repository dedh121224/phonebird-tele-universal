package com.phonebird.tele;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Build;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Dynamic Camera2 rear-lens discovery and focal-slot catalog for universal Android devices
 * (OPPO, vivo, Samsung, Xiaomi, Pixel, Sony, etc.).
 *
 * Pure-Java profile construction is separated from CameraManager probing so OEM topologies
 * can be unit-tested deterministically on the JVM.
 */
public final class LensCatalog {
    public static final int MAX_LENSES = 5;
    private static final double FULL_FRAME_DIAG_MM = 43.2666;
    private static final float DEFAULT_BASE_1X_MM = 24.0f;
    private static final long MIN_USABLE_SENSOR_PIXELS = 2_000_000L; // Filter out ToF / depth / low-res aux sensors

    private LensCatalog() {}

    public static final class RawLensInfo {
        public final String cameraId;
        public final float equivFocalMm;
        public final boolean canOpenDirectly;
        public final boolean hasOis;
        public final boolean hasMaxResStreams;
        public final float minZoom;
        public final float maxZoom;
        public final long sensorPixels;

        public RawLensInfo(
                String cameraId,
                float equivFocalMm,
                boolean canOpenDirectly,
                boolean hasOis,
                boolean hasMaxResStreams,
                float minZoom,
                float maxZoom,
                long sensorPixels) {
            this.cameraId = cameraId != null ? cameraId : "";
            this.equivFocalMm = equivFocalMm;
            this.canOpenDirectly = canOpenDirectly;
            this.hasOis = hasOis;
            this.hasMaxResStreams = hasMaxResStreams;
            this.minZoom = Math.max(0.2f, minZoom);
            this.maxZoom = Math.max(this.minZoom, maxZoom);
            this.sensorPixels = Math.max(0L, sensorPixels);
        }
    }

    public static final class LensSpec {
        public final int lensIndex;
        public final String shortLabel;
        public final float equivFocalMm;
        public final float nativeLogicalZoom;
        public final String physicalId;
        public final boolean canOpenDirectly;
        public final boolean hasOis;
        public final int nativeSlotIndex;
        public final int[] slotIndices;

        public LensSpec(
                int lensIndex,
                String shortLabel,
                float equivFocalMm,
                float nativeLogicalZoom,
                String physicalId,
                boolean canOpenDirectly,
                boolean hasOis,
                int nativeSlotIndex,
                int[] slotIndices) {
            this.lensIndex = lensIndex;
            this.shortLabel = shortLabel != null ? shortLabel : "1X";
            this.equivFocalMm = equivFocalMm;
            this.nativeLogicalZoom = nativeLogicalZoom;
            this.physicalId = physicalId != null ? physicalId : "";
            this.canOpenDirectly = canOpenDirectly;
            this.hasOis = hasOis;
            this.nativeSlotIndex = nativeSlotIndex;
            this.slotIndices = slotIndices != null ? slotIndices.clone() : new int[]{nativeSlotIndex};
        }
    }

    public static final class SlotSpec {
        public final int slotIndex;
        public final int lensIndex;
        public final String name;
        public final float equivFocalMm;
        public final int defaultAccessMode;
        public final String defaultPhysicalId;
        public final float defaultPhysicalZoom;
        public final float defaultLogicalZoom;
        public final boolean isNative;
        public final boolean hasOis;

        public SlotSpec(
                int slotIndex,
                int lensIndex,
                String name,
                float equivFocalMm,
                int defaultAccessMode,
                String defaultPhysicalId,
                float defaultPhysicalZoom,
                float defaultLogicalZoom,
                boolean isNative,
                boolean hasOis) {
            this.slotIndex = slotIndex;
            this.lensIndex = lensIndex;
            this.name = name != null ? name : String.format(Locale.US, "%.0fmm", equivFocalMm);
            this.equivFocalMm = equivFocalMm;
            this.defaultAccessMode = defaultAccessMode;
            this.defaultPhysicalId = defaultPhysicalId != null ? defaultPhysicalId : "";
            this.defaultPhysicalZoom = Math.max(1.0f, defaultPhysicalZoom);
            this.defaultLogicalZoom = Math.max(0.2f, defaultLogicalZoom);
            this.isNative = isNative;
            this.hasOis = hasOis;
        }
    }

    public static final class DeviceProfile {
        public final String logicalBackCameraId;
        public final float logicalMinZoom;
        public final float logicalMaxZoom;
        public final LensSpec[] lenses;
        public final SlotSpec[] slots;
        public final int defaultSlotIndex;
        public final boolean discoveredFromHardware;

        public DeviceProfile(
                String logicalBackCameraId,
                float logicalMinZoom,
                float logicalMaxZoom,
                LensSpec[] lenses,
                SlotSpec[] slots,
                int defaultSlotIndex,
                boolean discoveredFromHardware) {
            this.logicalBackCameraId = logicalBackCameraId != null ? logicalBackCameraId : "0";
            this.logicalMinZoom = Math.max(0.2f, logicalMinZoom);
            this.logicalMaxZoom = Math.max(this.logicalMinZoom, logicalMaxZoom);
            this.lenses = lenses != null ? lenses.clone() : new LensSpec[0];
            this.slots = slots != null ? slots.clone() : new SlotSpec[0];
            this.defaultSlotIndex = (this.slots.length > 0)
                    ? Math.max(0, Math.min(this.slots.length - 1, defaultSlotIndex))
                    : 0;
            this.discoveredFromHardware = discoveredFromHardware;
        }

        public int lensCount() {
            return lenses.length;
        }

        public int slotCount() {
            return slots.length;
        }

        public LensSpec getLens(int lensIndex) {
            if (lenses.length == 0) return null;
            int idx = Math.max(0, Math.min(lenses.length - 1, lensIndex));
            return lenses[idx];
        }

        public SlotSpec getSlot(int slotIndex) {
            if (slots.length == 0) return null;
            int idx = Math.max(0, Math.min(slots.length - 1, slotIndex));
            return slots[idx];
        }

        public int normalizeSlot(int slotIndex) {
            if (slots.length == 0) return 0;
            if (slotIndex >= 0 && slotIndex < slots.length) return slotIndex;
            return defaultSlotIndex;
        }

        public int normalizeLens(int lensIndex) {
            if (lenses.length == 0) return 0;
            if (lensIndex >= 0 && lensIndex < lenses.length) return lensIndex;
            return getSlot(defaultSlotIndex).lensIndex;
        }

        public int lensForSlot(int slotIndex) {
            SlotSpec s = getSlot(slotIndex);
            return s != null ? s.lensIndex : 0;
        }

        public int[] slotsForLens(int lensIndex) {
            LensSpec l = getLens(lensIndex);
            return l != null ? l.slotIndices.clone() : new int[]{0};
        }

        public int nextSlotForLens(int lensIndex, int currentSlot) {
            int[] arr = slotsForLens(lensIndex);
            for (int i = 0; i < arr.length; i++) {
                if (arr[i] == currentSlot) {
                    return arr[(i + 1) % arr.length];
                }
            }
            return arr.length > 0 ? arr[0] : 0;
        }

        public int defaultSlotForLens(int lensIndex) {
            LensSpec l = getLens(lensIndex);
            return l != null ? l.nativeSlotIndex : 0;
        }

        public float nativeLogicalZoomForLens(int lensIndex) {
            LensSpec l = getLens(lensIndex);
            return l != null ? l.nativeLogicalZoom : 1.0f;
        }

        public String summaryString() {
            StringBuilder sb = new StringBuilder();
            sb.append("logicalBack=").append(logicalBackCameraId)
                    .append(String.format(Locale.US, " [%.1fx..%.1fx]", logicalMinZoom, logicalMaxZoom))
                    .append(" lenses=").append(lenses.length)
                    .append(" slots=").append(slots.length);
            for (LensSpec l : lenses) {
                sb.append("\n  - ").append(l.shortLabel)
                        .append(String.format(Locale.US, " (%.0fmm)", l.equivFocalMm))
                        .append(" id=").append(l.physicalId.isEmpty() ? "logical" : l.physicalId)
                        .append(l.canOpenDirectly ? " [direct]" : " [logical-only]")
                        .append(l.hasOis ? " [OIS]" : "");
            }
            return sb.toString();
        }
    }

    /**
     * Minimal safe fallback profile used before CAMERA permission is granted or if discovery fails.
     */
    public static DeviceProfile createFallbackProfile() {
        List<RawLensInfo> fallback = Collections.singletonList(
                new RawLensInfo("0", DEFAULT_BASE_1X_MM, false, false, false, 1.0f, 10.0f, 12_000_000L));
        return buildProfileFromSpecs("0", 1.0f, 10.0f, fallback, false);
    }

    /**
     * Probes the Android Camera2 subsystem dynamically to discover all usable rear lenses.
     */
    public static DeviceProfile discover(Context context) {
        if (context == null) return createFallbackProfile();
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return createFallbackProfile();
        }
        try {
            CameraManager cm = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) return createFallbackProfile();
            String[] cameraIdList = cm.getCameraIdList();
            if (cameraIdList == null || cameraIdList.length == 0) {
                return createFallbackProfile();
            }

            Set<String> openableIds = new LinkedHashSet<>(Arrays.asList(cameraIdList));
            String logicalBackId = "";
            boolean logicalBestIsMulti = false;
            float logicalMinZoom = 1.0f;
            float logicalMaxZoom = 1.0f;
            boolean logicalHasOis = false;
            float logicalEquivFocal = DEFAULT_BASE_1X_MM;

            LinkedHashSet<String> candidatePhysIds = new LinkedHashSet<>();

            for (String id : cameraIdList) {
                CameraCharacteristics c;
                try {
                    c = cm.getCameraCharacteristics(id);
                } catch (Exception ignored) {
                    continue;
                }
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraCharacteristics.LENS_FACING_BACK) {
                    continue;
                }

                boolean isMulti = isLogicalMultiCamera(c);
                Set<String> subIds = (Build.VERSION.SDK_INT >= 28) ? c.getPhysicalCameraIds() : null;
                boolean hasSubIds = (subIds != null && !subIds.isEmpty());
                if (hasSubIds) {
                    isMulti = true;
                }

                float minZ = 1.0f;
                float maxZ = 10.0f;
                if (Build.VERSION.SDK_INT >= 30) {
                    Range<Float> zr = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                    if (zr != null) {
                        minZ = zr.getLower();
                        maxZ = zr.getUpper();
                    }
                } else {
                    Float maxDigital = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                    if (maxDigital != null && maxDigital > 1.0f) {
                        maxZ = maxDigital;
                    }
                }

                if (logicalBackId.isEmpty()
                        || (isMulti && !logicalBestIsMulti)
                        || (isMulti == logicalBestIsMulti && maxZ > logicalMaxZoom)) {
                    logicalBackId = id;
                    logicalBestIsMulti = isMulti;
                    logicalMinZoom = minZ;
                    logicalMaxZoom = maxZ;
                    logicalHasOis = supportsHardwareOis(c);
                    float ef = computeEquivFocalMm(c);
                    if (ef > 5f) logicalEquivFocal = ef;
                }

                if (hasSubIds) {
                    candidatePhysIds.addAll(subIds);
                } else {
                    candidatePhysIds.add(id);
                }
            }

            if (logicalBackId.isEmpty()) {
                logicalBackId = cameraIdList[0];
            }

            List<RawLensInfo> discovered = new ArrayList<>();
            for (String candId : candidatePhysIds) {
                CameraCharacteristics c;
                try {
                    c = cm.getCameraCharacteristics(candId);
                } catch (Exception ignored) {
                    continue;
                }
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing != CameraCharacteristics.LENS_FACING_BACK) {
                    continue;
                }
                if (isDepthOnlyCamera(c)) {
                    continue;
                }
                long pixels = estimateSensorPixels(c);
                if (pixels > 0 && pixels < MIN_USABLE_SENSOR_PIXELS) {
                    continue;
                }
                float equivMm = computeEquivFocalMm(c);
                if (equivMm < 8.0f || equivMm > 600.0f) {
                    continue;
                }
                boolean canOpen = openableIds.contains(candId) && hasUsableOutputStream(c);
                boolean hasOis = supportsHardwareOis(c);
                boolean maxResOk = supportsPhysicalMaxResStreams(c);
                float minZ = 1.0f;
                float maxZ = 10.0f;
                if (Build.VERSION.SDK_INT >= 30) {
                    Range<Float> zr = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                    if (zr != null) {
                        minZ = zr.getLower();
                        maxZ = zr.getUpper();
                    }
                } else {
                    Float maxDigital = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                    if (maxDigital != null && maxDigital > 1.0f) {
                        maxZ = maxDigital;
                    }
                }
                discovered.add(new RawLensInfo(
                        candId, equivMm, canOpen, hasOis, maxResOk, minZ, maxZ, pixels));
            }

            if (discovered.isEmpty()) {
                discovered.add(new RawLensInfo(
                        logicalBackId, logicalEquivFocal, false, logicalHasOis, false,
                        logicalMinZoom, logicalMaxZoom, 12_000_000L));
            }

            return buildProfileFromSpecs(
                    logicalBackId, logicalMinZoom, logicalMaxZoom, discovered, true);
        } catch (Exception ignored) {
            return createFallbackProfile();
        }
    }

    /**
     * Pure-Java profile builder from discovered raw lens specs.
     * Deduplicates similar focal lengths, computes relative zoom labels, synthesizes logical zoom
     * presets if the OEM hides physical cameras, and generates clean 1x / 2x focal slots.
     */
    public static DeviceProfile buildProfileFromSpecs(
            String logicalBackId,
            float logicalMinZoom,
            float logicalMaxZoom,
            List<RawLensInfo> rawLenses,
            boolean discoveredFromHardware) {
        String safeLogicalId = (logicalBackId != null && !logicalBackId.isEmpty()) ? logicalBackId : "0";
        float safeMinZ = Math.max(0.2f, logicalMinZoom);
        float safeMaxZ = Math.max(safeMinZ, logicalMaxZoom);

        List<RawLensInfo> sorted = new ArrayList<>();
        if (rawLenses != null) {
            for (RawLensInfo r : rawLenses) {
                if (r != null && Float.isFinite(r.equivFocalMm) && r.equivFocalMm >= 8.0f && r.equivFocalMm <= 600.0f) {
                    sorted.add(r);
                }
            }
        }
        if (sorted.isEmpty()) {
            sorted.add(new RawLensInfo(safeLogicalId, DEFAULT_BASE_1X_MM, false, false, false, safeMinZ, safeMaxZ, 12_000_000L));
        }

        Collections.sort(sorted, Comparator.comparingDouble(a -> a.equivFocalMm));

        // Deduplicate lenses whose equivalent focal lengths are within 8% of each other
        List<RawLensInfo> dedup = new ArrayList<>();
        for (RawLensInfo cand : sorted) {
            if (dedup.isEmpty()) {
                dedup.add(cand);
                continue;
            }
            RawLensInfo prev = dedup.get(dedup.size() - 1);
            float ratio = cand.equivFocalMm / Math.max(1f, prev.equivFocalMm);
            if (ratio < 1.08f) {
                // Prefer directly openable lens, then higher sensor resolution
                boolean candBetter = (cand.canOpenDirectly && !prev.canOpenDirectly)
                        || (cand.canOpenDirectly == prev.canOpenDirectly && cand.sensorPixels > prev.sensorPixels);
                if (candBetter) {
                    dedup.set(dedup.size() - 1, cand);
                }
            } else {
                dedup.add(cand);
            }
        }

        // Cap at MAX_LENSES: keep widest, 1x main, and longest telephotos
        while (dedup.size() > MAX_LENSES) {
            // Drop the middle lens with smallest focal-length gap to its neighbors
            int dropIdx = 1;
            float smallestGap = Float.MAX_VALUE;
            for (int i = 1; i < dedup.size() - 1; i++) {
                float gap = dedup.get(i + 1).equivFocalMm / Math.max(1f, dedup.get(i - 1).equivFocalMm);
                if (gap < smallestGap) {
                    smallestGap = gap;
                    dropIdx = i;
                }
            }
            dedup.remove(dropIdx);
        }

        // If only 1 camera is visible (e.g. OEM hides physical IDs) and logical camera supports wide/tele zoom,
        // synthesize logical zoom lenses so users on Samsung/Pixel/etc. still get quick focal buttons.
        if (dedup.size() == 1 && (safeMinZ <= 0.72f || safeMaxZ >= 2.8f)) {
            RawLensInfo only = dedup.get(0);
            float baseMm = (only.equivFocalMm >= 19f && only.equivFocalMm <= 40f)
                    ? only.equivFocalMm : DEFAULT_BASE_1X_MM;
            List<RawLensInfo> synth = new ArrayList<>();
            if (safeMinZ <= 0.72f) {
                float uwZoom = (safeMinZ <= 0.55f) ? 0.5f : 0.6f;
                synth.add(new RawLensInfo("", baseMm * uwZoom, false, false, false, 1.0f, 1.0f, only.sensorPixels));
            }
            synth.add(new RawLensInfo(only.canOpenDirectly ? only.cameraId : "", baseMm,
                    only.canOpenDirectly, only.hasOis, only.hasMaxResStreams, 1.0f, Math.min(only.maxZoom, safeMaxZ), only.sensorPixels));
            if (safeMaxZ >= 3.0f) {
                synth.add(new RawLensInfo("", baseMm * 3.0f, false, only.hasOis, false, 1.0f, 1.0f, only.sensorPixels));
            } else if (safeMaxZ >= 2.0f) {
                synth.add(new RawLensInfo("", baseMm * 2.0f, false, only.hasOis, false, 1.0f, 1.0f, only.sensorPixels));
            }
            if (safeMaxZ >= 5.0f) {
                synth.add(new RawLensInfo("", baseMm * 5.0f, false, only.hasOis, false, 1.0f, 1.0f, only.sensorPixels));
            }
            if (safeMaxZ >= 10.0f) {
                synth.add(new RawLensInfo("", baseMm * 10.0f, false, only.hasOis, false, 1.0f, 1.0f, only.sensorPixels));
            }
            dedup = synth;
        }

        // Determine base 1x focal length (closest lens to 24mm within [19..40mm])
        float base1xMm = DEFAULT_BASE_1X_MM;
        float bestDistTo24 = Float.MAX_VALUE;
        for (RawLensInfo r : dedup) {
            if (r.equivFocalMm >= 19.0f && r.equivFocalMm <= 40.0f) {
                float dist = Math.abs(r.equivFocalMm - 24.0f);
                if (dist < bestDistTo24) {
                    bestDistTo24 = dist;
                    base1xMm = r.equivFocalMm;
                }
            }
        }
        if (bestDistTo24 == Float.MAX_VALUE && !dedup.isEmpty()) {
            base1xMm = dedup.get(0).equivFocalMm;
        }

        List<LensSpec> lensSpecs = new ArrayList<>();
        List<SlotSpec> slotSpecs = new ArrayList<>();

        for (int i = 0; i < dedup.size(); i++) {
            RawLensInfo r = dedup.get(i);
            float rawZoom = r.equivFocalMm / Math.max(1f, base1xMm);
            float snappedZoom = snapZoomLabelValue(rawZoom);
            float nativeLogicalZoom = StabMath.clamp(snappedZoom, safeMinZ, safeMaxZ);
            String shortLabel = formatZoomShortLabel(snappedZoom);

            int nativeSlotIdx = slotSpecs.size();
            List<Integer> lensSlots = new ArrayList<>();

            // Native 1x slot for this lens
            int nativeAccess = (r.canOpenDirectly && !r.cameraId.isEmpty())
                    ? StabParams.ACCESS_PHYSICAL_ID
                    : StabParams.ACCESS_LOGICAL_ZOOM;
            float roundedMm = Math.round(r.equivFocalMm);
            slotSpecs.add(new SlotSpec(
                    nativeSlotIdx,
                    i,
                    formatFocalLabel(roundedMm),
                    roundedMm,
                    nativeAccess,
                    r.cameraId,
                    1.0f,
                    nativeLogicalZoom,
                    true,
                    r.hasOis));
            lensSlots.add(nativeSlotIdx);

            // Optional 2x crop / ISZ slot for main & telephoto lenses (>= 20mm)
            if (roundedMm >= 20f) {
                float twoXLogical = nativeLogicalZoom * 2.0f;
                boolean canLogical2x = twoXLogical <= safeMaxZ + 0.05f;
                boolean canPhys2x = r.canOpenDirectly && r.maxZoom >= 2.0f - 0.05f;
                if (canLogical2x || canPhys2x) {
                    int cropSlotIdx = slotSpecs.size();
                    float cropMm = Math.round(r.equivFocalMm * 2.0f);
                    // Prefer physical if max-res streams exist or logical zoom doesn't reach 2x;
                    // otherwise prefer logical zoom so OEM hardware ISZ activates automatically.
                    int cropAccess;
                    if (r.canOpenDirectly && (r.hasMaxResStreams || !canLogical2x)) {
                        cropAccess = StabParams.ACCESS_PHYSICAL_ID;
                    } else if (canLogical2x) {
                        cropAccess = StabParams.ACCESS_LOGICAL_ZOOM;
                    } else {
                        cropAccess = StabParams.ACCESS_PHYSICAL_ID;
                    }
                    slotSpecs.add(new SlotSpec(
                            cropSlotIdx,
                            i,
                            formatFocalLabel(cropMm),
                            cropMm,
                            cropAccess,
                            r.cameraId,
                            Math.min(2.0f, r.maxZoom),
                            StabMath.clamp(twoXLogical, safeMinZ, safeMaxZ),
                            false,
                            r.hasOis));
                    lensSlots.add(cropSlotIdx);
                }
            }

            int[] slotArr = new int[lensSlots.size()];
            for (int k = 0; k < lensSlots.size(); k++) slotArr[k] = lensSlots.get(k);

            lensSpecs.add(new LensSpec(
                    i,
                    shortLabel,
                    roundedMm,
                    nativeLogicalZoom,
                    r.cameraId,
                    r.canOpenDirectly,
                    r.hasOis,
                    nativeSlotIdx,
                    slotArr));
        }

        // Default to the longest telephoto lens (>= 45mm) for teleconverter / birding use,
        // or the 1x lens if the phone has no telephoto lens.
        int defaultSlot = 0;
        float bestTeleFocal = -1f;
        int main1xSlot = 0;
        float bestMainDiff = Float.MAX_VALUE;
        for (LensSpec l : lensSpecs) {
            float diffTo1x = Math.abs(l.nativeLogicalZoom - 1.0f);
            if (diffTo1x < bestMainDiff) {
                bestMainDiff = diffTo1x;
                main1xSlot = l.nativeSlotIndex;
            }
            if (l.equivFocalMm >= 45.0f && l.equivFocalMm > bestTeleFocal) {
                bestTeleFocal = l.equivFocalMm;
                defaultSlot = l.nativeSlotIndex;
            }
        }
        if (bestTeleFocal < 0f) {
            defaultSlot = main1xSlot;
        }

        return new DeviceProfile(
                safeLogicalId,
                safeMinZ,
                safeMaxZ,
                lensSpecs.toArray(new LensSpec[0]),
                slotSpecs.toArray(new SlotSpec[0]),
                defaultSlot,
                discoveredFromHardware);
    }

    static float snapZoomLabelValue(float rawZoom) {
        if (!Float.isFinite(rawZoom) || rawZoom <= 0.1f) return 1.0f;
        if (Math.abs(rawZoom - 1.0f) < 0.12f) return 1.0f;
        if (rawZoom < 0.85f) {
            return Math.round(rawZoom * 10.0f) / 10.0f;
        }
        float roundedInt = Math.round(rawZoom);
        if (Math.abs(rawZoom - roundedInt) < 0.12f) {
            return roundedInt;
        }
        return Math.round(rawZoom * 10.0f) / 10.0f;
    }

    static String formatZoomShortLabel(float zoom) {
        if (Math.abs(zoom - Math.round(zoom)) < 0.05f) {
            return String.format(Locale.US, "%dX", Math.round(zoom));
        }
        return String.format(Locale.US, "%.1fX", zoom);
    }

    static String formatFocalLabel(float equivMm) {
        return String.format(Locale.US, "%.0fmm", equivMm);
    }

    private static boolean isLogicalMultiCamera(CameraCharacteristics c) {
        int[] caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (caps == null) return false;
        for (int cap : caps) {
            if (cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDepthOnlyCamera(CameraCharacteristics c) {
        int[] caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (caps == null) return false;
        boolean hasDepth = false;
        boolean hasBackwardCompat = false;
        for (int cap : caps) {
            if (cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT) hasDepth = true;
            if (cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE) hasBackwardCompat = true;
        }
        return hasDepth && !hasBackwardCompat;
    }

    private static boolean hasUsableOutputStream(CameraCharacteristics c) {
        StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) return false;
        Size[] yuv = map.getOutputSizes(ImageFormat.YUV_420_888);
        return yuv != null && yuv.length > 0;
    }

    private static long estimateSensorPixels(CameraCharacteristics c) {
        Rect active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (active != null && active.width() > 0 && active.height() > 0) {
            return (long) active.width() * active.height();
        }
        Size pixelArray = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
        if (pixelArray != null && pixelArray.getWidth() > 0 && pixelArray.getHeight() > 0) {
            return (long) pixelArray.getWidth() * pixelArray.getHeight();
        }
        return 0L;
    }

    private static float computeEquivFocalMm(CameraCharacteristics c) {
        float[] focals = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        SizeF phys = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        if (focals == null || focals.length == 0 || phys == null) return 0f;
        double diag = Math.hypot(phys.getWidth(), phys.getHeight());
        if (diag <= 0.1) return 0f;
        return (float) (focals[0] * (FULL_FRAME_DIAG_MM / diag));
    }

    public static boolean supportsHardwareOis(CameraCharacteristics c) {
        if (c == null) return false;
        int[] modes = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
        if (modes == null) return false;
        for (int m : modes) {
            if (m == CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) return true;
        }
        return false;
    }

    private static boolean supportsPhysicalMaxResStreams(CameraCharacteristics c) {
        if (c == null || Build.VERSION.SDK_INT < 31) return false;
        try {
            StreamConfigurationMap maxMap =
                    c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION);
            if (maxMap == null) return false;
            Size[] yuvs = maxMap.getOutputSizes(ImageFormat.YUV_420_888);
            if (yuvs != null) {
                for (Size s : yuvs) {
                    if ((long) s.getWidth() * s.getHeight() > 20_000_000L) return true;
                }
            }
            Size[] raws = maxMap.getOutputSizes(ImageFormat.RAW_SENSOR);
            if (raws != null) {
                for (Size s : raws) {
                    if ((long) s.getWidth() * s.getHeight() > 20_000_000L) return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }
}

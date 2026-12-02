package com.phonebird.tele;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Insets;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.BlackLevelPattern;
import android.hardware.camera2.params.DynamicRangeProfiles;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;
import android.view.Surface;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class DiagActivity extends Activity {
    private TextView diagTextView;
    private TextView statusTextView;
    private String fullReport = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_diag);

        View diagRoot = findViewById(R.id.diag_root);
        if (diagRoot != null) {
            final int basePad = Math.round(12f * getResources().getDisplayMetrics().density);
            diagRoot.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(
                        basePad + safe.left,
                        basePad + safe.top,
                        basePad + safe.right,
                        basePad + safe.bottom);
                return insets;
            });
        }

        diagTextView = findViewById(R.id.diag_text);
        statusTextView = findViewById(R.id.diag_status);
        Button copyBtn = findViewById(R.id.btn_diag_copy);
        Button saveBtn = findViewById(R.id.btn_diag_save);
        Button backBtn = findViewById(R.id.btn_diag_back);

        fullReport = buildDiagnosticReport();
        diagTextView.setText(fullReport);
        saveReportToDownloads(false);

        copyBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("PhoneBird Diag", fullReport));
                Toast.makeText(this, "已複製診斷報告到剪貼簿", Toast.LENGTH_SHORT).show();
            }
        });
        saveBtn.setOnClickListener(v -> saveReportToDownloads(true));
        backBtn.setOnClickListener(v -> finish());
    }

    private String resolveAppVersionName() {
        try {
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (vn != null && !vn.isEmpty()) return vn;
        } catch (Exception ignored) {
        }
        return "2.3.9";
    }

    private String buildDiagnosticReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== PhoneBird Tele v").append(resolveAppVersionName()).append(" 相機與感測器診斷 ===\n");
        if (CameraController.lastDiagnosticNote != null && !CameraController.lastDiagnosticNote.isEmpty()) {
            sb.append("最近相機錯誤記錄: ").append(CameraController.lastDiagnosticNote).append("\n");
        }
        List<String> rawBench = CameraController.getRawBenchmarkLogSnapshot();
        if (!rawBench.isEmpty()) {
            sb.append("--- RAW_SENSOR 實拍測速紀錄 (最新在最前) ---\n");
            for (String line : rawBench) {
                sb.append("  ").append(line).append("\n");
            }
        }
        sb.append("機型: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                .append(" (").append(Build.DEVICE).append(")\n");
        sb.append("Android API: ").append(Build.VERSION.SDK_INT).append(" (")
                .append(Build.VERSION.RELEASE).append(")\n");
        sb.append("顯示旋轉: ").append(rotationLabel(getDisplayRotation())).append("\n\n");

        SensorManager sm = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        Sensor gyro = sm != null ? sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) : null;
        if (gyro != null) {
            int minDelay = gyro.getMinDelay();
            float maxHz = minDelay > 0 ? (1_000_000f / minDelay) : 0f;
            sb.append("--- 陀螺儀 (TYPE_GYROSCOPE) ---\n");
            sb.append("名稱: ").append(gyro.getName()).append("\n");
            sb.append("廠商: ").append(gyro.getVendor()).append("\n");
            sb.append(String.format(Locale.US, "minDelay: %d µs (最高 %.1f Hz)\n\n", minDelay, maxHz));
        } else {
            sb.append("--- 陀螺儀: 無 ---\n\n");
        }

        CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        if (cm == null) {
            sb.append("無法取得 CameraManager\n");
            return sb.toString();
        }

        try {
            String[] listedIds = cm.getCameraIdList();
            sb.append("getCameraIdList(): ").append(Arrays.toString(listedIds)).append("\n");
            Set<Set<String>> concurrentSets = cm.getConcurrentCameraIds();
            sb.append("getConcurrentCameraIds(): ").append(concurrentSets).append("\n\n");

            Set<String> listedSet = new LinkedHashSet<>(Arrays.asList(listedIds));
            List<String> allToCheck = new ArrayList<>(listedSet);
            for (int i = 0; i <= 63; i++) {
                String probe = String.valueOf(i);
                if (!listedSet.contains(probe)) {
                    allToCheck.add(probe);
                }
            }

            for (String id : allToCheck) {
                boolean inList = listedSet.contains(id);
                CameraCharacteristics c;
                try {
                    c = cm.getCameraCharacteristics(id);
                } catch (IllegalArgumentException | SecurityException e) {
                    continue;
                } catch (Exception e) {
                    if (inList) {
                        sb.append("=== Camera ID ").append(id).append(" (無法讀取: ").append(e.getMessage()).append(") ===\n\n");
                    }
                    continue;
                }

                sb.append("=== Camera ID \"").append(id).append("\" [")
                        .append(inList ? "系統清單" : "0-63探測隱藏ID").append("] ===\n");
                appendCharacteristics(sb, cm, c);
                sb.append("\n");
            }
        } catch (Exception e) {
            sb.append("診斷例外: ").append(e.getMessage()).append("\n");
        }
        return sb.toString();
    }

    private void appendCharacteristics(StringBuilder sb, CameraManager cm, CameraCharacteristics c) {
        Integer facing = c.get(CameraCharacteristics.LENS_FACING);
        sb.append("Facing: ").append(facingName(facing)).append("\n");

        Integer hw = c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
        sb.append("Hardware Level: ").append(hwLevelName(hw)).append("\n");

        int[] caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        boolean hasManualSensor = false;
        boolean hasUltraHighRes = false;
        StringBuilder capSb = new StringBuilder();
        if (caps != null) {
            for (int i = 0; i < caps.length; i++) {
                if (i > 0) capSb.append(", ");
                capSb.append(capName(caps[i]));
                if (caps[i] == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) {
                    hasManualSensor = true;
                }
                if (Build.VERSION.SDK_INT >= 31
                        && caps[i] == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR) {
                    hasUltraHighRes = true;
                }
            }
        }
        sb.append("Capabilities: [").append(capSb).append("]\n");
        sb.append("MANUAL_SENSOR: ").append(hasManualSensor ? "支援" : "不支援")
                .append(" | ULTRA_HIGH_RESOLUTION_SENSOR: ").append(hasUltraHighRes ? "支援" : "不支援").append("\n");

        float[] focals = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        float[] apertures = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
        sb.append("焦距 (mm): ").append(Arrays.toString(focals))
                .append(" | 光圈: ").append(Arrays.toString(apertures)).append("\n");

        SizeF physSize = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        sb.append("感光元件實體尺寸 (mm): ").append(physSize).append("\n");

        Size pxArr = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
        Rect actArr = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        sb.append("Pixel Array: ").append(pxArr).append(" | Active Array: ").append(actArr).append("\n");

        Set<String> physIds = c.getPhysicalCameraIds();
        sb.append("getPhysicalCameraIds(): ").append(physIds).append("\n");
        if (physIds != null && !physIds.isEmpty()) {
            for (String pid : physIds) {
                try {
                    CameraCharacteristics pc = cm.getCameraCharacteristics(pid);
                    float[] pf = pc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                    SizeF ps = pc.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
                    sb.append("  -> Physical \"").append(pid).append("\": 焦距=")
                            .append(Arrays.toString(pf)).append("mm, 感光元件=").append(ps).append("\n");
                } catch (Exception e) {
                    sb.append("  -> Physical \"").append(pid).append("\": 無法讀取 (").append(e.getMessage()).append(")\n");
                }
            }
            if (Build.VERSION.SDK_INT >= 28) {
                Integer syncType = c.get(CameraCharacteristics.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE);
                String syncStr = (syncType != null && syncType == CameraMetadata.LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE_CALIBRATED)
                        ? "CALIBRATED"
                        : (syncType != null ? "APPROXIMATE(" + syncType + ")" : "null");
                List<CaptureRequest.Key<?>> physKeys = c.getAvailablePhysicalCameraRequestKeys();
                StringBuilder pkSb = new StringBuilder();
                if (physKeys != null) {
                    for (int i = 0; i < physKeys.size(); i++) {
                        if (i > 0) pkSb.append(", ");
                        pkSb.append(physKeys.get(i).getName());
                    }
                }
                sb.append("Logical SyncType: ").append(syncStr)
                        .append(" | PhysicalRequestKeys(").append(physKeys != null ? physKeys.size() : 0)
                        .append("): [").append(pkSb).append("]\n");
            }
        }

        if (Build.VERSION.SDK_INT >= 30) {
            Range<Float> zr = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
            sb.append("ZOOM_RATIO_RANGE: ").append(zr).append("\n");
        }

        int[] oisModes = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);
        sb.append("OIS 模式: ").append(Arrays.toString(oisModes)).append("\n");

        int[] vsModes = c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
        sb.append("影片防抖模式: ").append(Arrays.toString(vsModes)).append("\n");

        int[] edgeModes = c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES);
        int[] nrModes = c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
        int[] tmModes = c.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES);
        sb.append("EDGE 模式: ").append(Arrays.toString(edgeModes))
                .append(" | NR 模式: ").append(Arrays.toString(nrModes))
                .append(" | TONEMAP 模式: ").append(Arrays.toString(tmModes)).append("\n");

        if (Build.VERSION.SDK_INT >= 33) {
            DynamicRangeProfiles drp = c.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES);
            sb.append("DYNAMIC_RANGE_PROFILES (API33+): ")
                    .append(drp != null ? drp.getSupportedProfiles() : "null").append("\n");
        }

        Range<Integer>[] fpsRanges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        sb.append("AE FPS 範圍: ").append(Arrays.toString(fpsRanges)).append("\n");

        Integer orient = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
        Integer tsSrc = c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE);
        sb.append("SENSOR_ORIENTATION: ").append(orient)
                .append(" | TIMESTAMP_SOURCE: ").append(tsSourceName(tsSrc)).append("\n");

        Float minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        Integer focusCal = c.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION);
        sb.append("MINIMUM_FOCUS_DISTANCE: ").append(minFocus)
                .append(" | FOCUS_CALIBRATION: ").append(focusCalName(focusCal)).append("\n");

        if (Build.VERSION.SDK_INT >= 33) {
            int[] oisData = c.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_OIS_DATA_MODES);
            sb.append("OIS_DATA_MODES (API33+): ").append(Arrays.toString(oisData)).append("\n");
        }

        Range<Long> expRange = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
        Range<Integer> isoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
        sb.append("曝光範圍(ns): ").append(expRange).append(" | ISO範圍: ").append(isoRange).append("\n");

        StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map != null) {
            sb.append("PRIVATE (SurfaceTexture) 前8大: ").append(top8SizesWithFps(map, SurfaceTexture.class)).append("\n");
            sb.append("YUV_420_888 前8大: ").append(top8Sizes(map.getOutputSizes(ImageFormat.YUV_420_888))).append("\n");
            sb.append("JPEG 前8大: ").append(top8Sizes(map.getOutputSizes(ImageFormat.JPEG))).append("\n");
            sb.append("JPEG HighRes: ").append(top8Sizes(map.getHighResolutionOutputSizes(ImageFormat.JPEG))).append("\n");
            sb.append("RAW_SENSOR 前8大: ").append(top8Sizes(map.getOutputSizes(ImageFormat.RAW_SENSOR))).append("\n");
            sb.append("RAW_SENSOR HighRes: ").append(top8Sizes(map.getHighResolutionOutputSizes(ImageFormat.RAW_SENSOR))).append("\n");
            Size[] rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR);
            if (rawSizes != null && rawSizes.length > 0) {
                Size maxRaw = rawSizes[0];
                for (Size rs : rawSizes) {
                    if ((long) rs.getWidth() * rs.getHeight() > (long) maxRaw.getWidth() * maxRaw.getHeight()) {
                        maxRaw = rs;
                    }
                }
                Integer cfa = c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT);
                Integer wl = c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL);
                BlackLevelPattern blp = c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN);
                int[] lscModes = c.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES);
                long rawMinDurNs = map.getOutputMinFrameDuration(ImageFormat.RAW_SENSOR, maxRaw);
                long rawStallNs = map.getOutputStallDuration(ImageFormat.RAW_SENSOR, maxRaw);
                String blStr = "null";
                if (blp != null) {
                    blStr = "[" + blp.getOffsetForIndex(0, 0) + "," + blp.getOffsetForIndex(1, 0)
                            + "," + blp.getOffsetForIndex(0, 1) + "," + blp.getOffsetForIndex(1, 1) + "]";
                }
                boolean hasFm1 = (c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1) != null);
                boolean hasCt1 = (c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1) != null);
                double rawMaxFps = rawMinDurNs > 0L ? (1_000_000_000.0 / rawMinDurNs) : 0.0;
                sb.append(String.format(Locale.US,
                        "RAW_SENSOR 詳細 (%dx%d): CFA=%s | WhiteLevel=%s | BlackLevel=%s | LSC=%s | minDur=%.2fms (理論%.1ffps) | stall=%.2fms | FM1=%s CT1=%s\n",
                        maxRaw.getWidth(), maxRaw.getHeight(),
                        cfa != null ? RawProcessor.cfaName(cfa) : "null",
                        wl != null ? String.valueOf(wl) : "null",
                        blStr,
                        Arrays.toString(lscModes),
                        rawMinDurNs / 1_000_000.0,
                        rawMaxFps,
                        rawStallNs / 1_000_000.0,
                        hasFm1 ? "Y" : "N",
                        hasCt1 ? "Y" : "N"));
            }
            sb.append("HEIC 前8大: ").append(top8Sizes(map.getOutputSizes(ImageFormat.HEIC))).append("\n");

            Size[] hsSizes = map.getHighSpeedVideoSizes();
            if (hsSizes != null && hsSizes.length > 0) {
                StringBuilder hsSb = new StringBuilder();
                for (Size hs : hsSizes) {
                    Range<Integer>[] ranges = map.getHighSpeedVideoFpsRangesFor(hs);
                    hsSb.append(hs).append("->").append(Arrays.toString(ranges)).append("; ");
                }
                sb.append("HIGH_SPEED_VIDEO: ").append(hsSb).append("\n");
            } else {
                sb.append("HIGH_SPEED_VIDEO: []\n");
            }
        }

        if (Build.VERSION.SDK_INT >= 31) {
            Size maxPx = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION);
            Rect maxAct = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION);
            sb.append("MAX_RES Pixel Array: ").append(maxPx).append(" | Active Array: ").append(maxAct).append("\n");
            StreamConfigurationMap maxMap = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION);
            if (maxMap != null) {
                sb.append("MAX_RES SurfaceTexture: ").append(top8SizesWithFps(maxMap, SurfaceTexture.class)).append("\n");
                sb.append("MAX_RES YUV_420_888: ").append(top8Sizes(maxMap.getOutputSizes(ImageFormat.YUV_420_888))).append("\n");
                sb.append("MAX_RES JPEG: ").append(top8Sizes(maxMap.getOutputSizes(ImageFormat.JPEG))).append("\n");
                sb.append("MAX_RES RAW_SENSOR: ").append(top8Sizes(maxMap.getOutputSizes(ImageFormat.RAW_SENSOR))).append("\n");
            } else {
                sb.append("MAX_RES Map: null (系統未對第三方開放高像素模式)\n");
            }
        }
    }

    private void saveReportToDownloads(boolean showToast) {
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String name = "phonebird_diag_" + ts + ".txt";
        ContentResolver resolver = getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, name);
        values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.Downloads.IS_PENDING, 1);

        try {
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IllegalStateException("MediaStore URI null");
            try (OutputStream os = resolver.openOutputStream(uri)) {
                if (os == null) throw new IllegalStateException("OutputStream null");
                os.write(fullReport.getBytes(StandardCharsets.UTF_8));
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            statusTextView.setText("已儲存至 Downloads/" + name);
            if (showToast) {
                Toast.makeText(this, "已儲存 Downloads/" + name, Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            statusTextView.setText("自動儲存失敗: " + e.getMessage());
            if (showToast) {
                Toast.makeText(this, "儲存失敗: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        }
    }

    private int getDisplayRotation() {
        if (getDisplay() != null) {
            return getDisplay().getRotation();
        }
        return Surface.ROTATION_90;
    }

    private static String rotationLabel(int r) {
        switch (r) {
            case Surface.ROTATION_0: return "ROTATION_0 (0°)";
            case Surface.ROTATION_90: return "ROTATION_90 (90°)";
            case Surface.ROTATION_180: return "ROTATION_180 (180°)";
            case Surface.ROTATION_270: return "ROTATION_270 (270°)";
            default: return String.valueOf(r);
        }
    }

    private static String top8SizesWithFps(StreamConfigurationMap map, Class<?> klass) {
        Size[] sizes = map.getOutputSizes(klass);
        if (sizes == null || sizes.length == 0) return "[]";
        List<Size> list = new ArrayList<>(Arrays.asList(sizes));
        Collections.sort(list, Comparator.comparingLong((Size s) -> (long) s.getWidth() * s.getHeight()).reversed());
        int n = Math.min(8, list.size());
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(", ");
            Size s = list.get(i);
            long minDur = map.getOutputMinFrameDuration(klass, s);
            sb.append(s);
            if (minDur > 0L) {
                long fps = Math.round(1_000_000_000.0 / minDur);
                sb.append("@").append(fps).append("fps");
            }
        }
        sb.append("]");
        return sb.toString();
    }

    private static String top8Sizes(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return "[]";
        List<Size> list = new ArrayList<>(Arrays.asList(sizes));
        Collections.sort(list, Comparator.comparingLong((Size s) -> (long) s.getWidth() * s.getHeight()).reversed());
        int n = Math.min(8, list.size());
        return list.subList(0, n).toString();
    }

    private static String facingName(Integer v) {
        if (v == null) return "null";
        switch (v) {
            case CameraCharacteristics.LENS_FACING_FRONT: return "FRONT";
            case CameraCharacteristics.LENS_FACING_BACK: return "BACK";
            case CameraCharacteristics.LENS_FACING_EXTERNAL: return "EXTERNAL";
            default: return "UNKNOWN(" + v + ")";
        }
    }

    private static String hwLevelName(Integer v) {
        if (v == null) return "null";
        switch (v) {
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED: return "LIMITED";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL: return "FULL";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY: return "LEGACY";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3: return "LEVEL_3";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL: return "EXTERNAL";
            default: return "UNKNOWN(" + v + ")";
        }
    }

    private static String capName(int cap) {
        switch (cap) {
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE: return "BACKWARD_COMPATIBLE";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR: return "MANUAL_SENSOR";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING: return "MANUAL_POST_PROCESSING";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW: return "RAW";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_READ_SENSOR_SETTINGS: return "READ_SENSOR_SETTINGS";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE: return "BURST_CAPTURE";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING: return "PRIVATE_REPROCESSING";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING: return "YUV_REPROCESSING";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT: return "DEPTH_OUTPUT";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO: return "HIGH_SPEED_VIDEO";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA: return "LOGICAL_MULTI_CAMERA";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME: return "MONOCHROME";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_SECURE_IMAGE_DATA: return "SECURE_IMAGE_DATA";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_SYSTEM_CAMERA: return "SYSTEM_CAMERA";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_OFFLINE_PROCESSING: return "OFFLINE_PROCESSING";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR: return "ULTRA_HIGH_RES";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_REMOSAIC_REPROCESSING: return "REMOSAIC";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT: return "10BIT_HDR";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_STREAM_USE_CASE: return "STREAM_USE_CASE";
            default: return "CAP_" + cap;
        }
    }

    private static String tsSourceName(Integer v) {
        if (v == null) return "null";
        if (v == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) return "REALTIME";
        if (v == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN) return "UNKNOWN";
        return String.valueOf(v);
    }

    private static String focusCalName(Integer v) {
        if (v == null) return "null";
        switch (v) {
            case CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED: return "UNCALIBRATED";
            case CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE: return "APPROXIMATE";
            case CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED: return "CALIBRATED";
            default: return String.valueOf(v);
        }
    }
}

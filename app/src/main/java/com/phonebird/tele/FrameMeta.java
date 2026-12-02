package com.phonebird.tele;

import android.hardware.camera2.CameraCharacteristics;
import android.os.SystemClock;

public final class FrameMeta {
    public volatile long exposureTimeNs = 1_000_000L;
    public volatile long rollingShutterSkewNs = 0L;
    public volatile int iso = 100;
    public volatile float focalLengthMm = 0f;
    public volatile float aperture = 2.0f;
    public volatile String activePhysicalId = "";
    public volatile float zoomRatio = 1.0f;
    public volatile long frameDurationNs = 16_666_667L;
    public volatile int timestampSource = CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN;

    public volatile int lastAeIso = 100;
    public volatile long lastAeExposureNs = 10_000_000L;
    public volatile float measuredFps = 0f;

    public volatile String openCameraId = "";
    public volatile boolean hasManualSensor = false;
    public volatile boolean rawSupported = false;
    public volatile boolean hlg10Supported = false;
    public volatile boolean isHighSpeedActive = false;
    public volatile boolean isHighSpeedRecording = false;
    public volatile int streamW = 1920;
    public volatile int streamH = 1080;
    public volatile int activeEdgeMode = -1;
    public volatile int activeNrMode = -1;
    public volatile int activeOisMode = -1;
    public volatile int activeVideoStabMode = -1;
    public volatile float minFocusDistance = 0f;
    public volatile float focusDistance = -1f;
    public volatile int sensorOrientation = 90;
    public volatile float shaderExtraZoom = 1.0f;
    public volatile boolean mainOisSupported = true;
    public volatile boolean zslRuntimeWarm = false;
    public volatile int afState = -1;

    public long toRealtimeNs(long sensorTimestampNs) {
        return toRealtimeNs(sensorTimestampNs, timestampSource);
    }

    public static long toRealtimeNs(long sensorTimestampNs, int source) {
        return StabMath.normalizeTimestampToRealtimeNs(
                sensorTimestampNs, source, SystemClock.elapsedRealtimeNanos(), System.nanoTime());
    }

    public String timestampSourceLabel() {
        if (timestampSource == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) {
            return "REALTIME";
        }
        return "UNKNOWN(轉換)";
    }
}

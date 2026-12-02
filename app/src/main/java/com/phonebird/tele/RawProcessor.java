package com.phonebird.tele;

import android.graphics.Bitmap;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.BlackLevelPattern;
import android.hardware.camera2.params.ColorSpaceTransform;
import android.hardware.camera2.params.LensShadingMap;
import android.hardware.camera2.params.RggbChannelVector;
import android.media.Image;
import android.util.Pair;
import android.util.Rational;

import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;

/**
 * Pure-Java computational RAW pipeline:
 * - Fast ImageFormat.RAW_SENSOR snapshot extraction
 * - DNG ForwardMatrix / ColorTransform + NeutralColorPoint + LSC extraction
 * - Multi-threaded Bayer-phase-preserving 16x12 local tile alignment & Poisson-Gaussian linear merge
 * - CPU 5x5 Malvar-He-Cutler demosaic + highlight-safe WB + CCM + filmic shoulder + sRGB OETF
 *   (serves as both GPU fallback and JVM unit-test reference)
 */
public final class RawProcessor {
    public static final int CFA_RGGB = 0;
    public static final int CFA_GRBG = 1;
    public static final int CFA_GBRG = 2;
    public static final int CFA_BGGR = 3;

    private static final int WORKER_THREADS = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
    private static final ExecutorService MERGE_POOL = Executors.newFixedThreadPool(WORKER_THREADS, new ThreadFactory() {
        private int idx = 0;

        @Override
        public synchronized Thread newThread(Runnable r) {
            Thread t = new Thread(r, "RawMerge-" + (++idx));
            t.setDaemon(true);
            return t;
        }
    });

    // Bradford XYZ_D50 -> Linear sRGB (D65)
    private static final float[] XYZ_D50_TO_LINEAR_SRGB = {
            3.1338561f, -1.6168667f, -0.4906146f,
            -0.9787684f, 1.9161415f, 0.0334540f,
            0.0719453f, -0.2289914f, 1.4052427f
    };

    // Bradford XYZ -> Cone LMS
    private static final float[] BRADFORD_XYZ_TO_LMS = {
            0.8951000f, 0.2664000f, -0.1614000f,
            -0.7502000f, 1.7135000f, 0.0367000f,
            0.0389000f, -0.0685000f, 1.0296000f
    };

    // Inverse Bradford Cone LMS -> XYZ
    private static final float[] BRADFORD_LMS_TO_XYZ = {
            0.9869929f, -0.1470543f, 0.1599627f,
            0.4323053f, 0.5183603f, 0.0492912f,
            -0.0085287f, 0.0400428f, 0.9684867f
    };

    private static final float[] D50_WHITE_XYZ = {0.96422f, 1.00000f, 0.82491f};

    static final float[] HANN8 = new float[8];
    private static final float[][] DCT8 = new float[8][8];

    static {
        for (int u = 0; u < 8; u++) {
            double alpha = (u == 0) ? Math.sqrt(1.0 / 8.0) : Math.sqrt(2.0 / 8.0);
            for (int x = 0; x < 8; x++) {
                DCT8[u][x] = (float) (alpha * Math.cos(Math.PI * (2 * x + 1) * u / 16.0));
            }
        }
        for (int i = 0; i < 8; i++) {
            HANN8[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * (i + 0.5) / 8.0));
        }
    }

    private RawProcessor() {}

    public static final class RawFrameSnapshot {
        public final byte[] data;
        public final int width;
        public final int height;
        public final long timestampNs;
        public final long exposureTimeNs;
        public final int iso;

        public RawFrameSnapshot(byte[] data, int width, int height, long timestampNs, long exposureTimeNs, int iso) {
            this.data = data;
            this.width = width;
            this.height = height;
            this.timestampNs = timestampNs;
            this.exposureTimeNs = exposureTimeNs;
            this.iso = iso;
        }

        public static RawFrameSnapshot fromImageFast(Image img, long exposureTimeNs, int iso, boolean closeImage) {
            try {
                int w = img.getWidth();
                int h = img.getHeight();
                long ts = img.getTimestamp();
                Image.Plane plane = img.getPlanes()[0];
                ByteBuffer buf = plane.getBuffer();
                buf.rewind();
                int rowStride = plane.getRowStride();
                int tightRowBytes = w * 2;
                byte[] out = new byte[tightRowBytes * h];
                if (rowStride == tightRowBytes && buf.remaining() >= out.length) {
                    buf.get(out, 0, out.length);
                } else {
                    byte[] rowTmp = new byte[Math.max(tightRowBytes, rowStride)];
                    for (int y = 0; y < h; y++) {
                        int avail = Math.min(rowStride, buf.remaining());
                        if (avail <= 0) break;
                        buf.get(rowTmp, 0, avail);
                        System.arraycopy(rowTmp, 0, out, y * tightRowBytes, Math.min(tightRowBytes, avail));
                    }
                }
                return new RawFrameSnapshot(out, w, h, ts, exposureTimeNs, iso);
            } finally {
                if (closeImage) {
                    img.close();
                }
            }
        }
    }

    public static final class RawMetadata {
        public final int cfaPattern;
        public final int whiteLevel;
        public final float[] blackLevel4;
        public final float[] wbGains3;
        public final float[] camToLinearSrgb9;
        public final float[] lscMap;
        public final int lscCols;
        public final int lscRows;
        public final double noiseScale;
        public final double noiseOffset;
        public final float expLiftEv;
        public final float postRawGain;
        public final int iso;
        public final float linearChromaBoost;
        public final String ccmSource;
        public final String wbSource;

        public RawMetadata(
                int cfaPattern,
                int whiteLevel,
                float[] blackLevel4,
                float[] wbGains3,
                float[] camToLinearSrgb9,
                float[] lscMap,
                int lscCols,
                int lscRows,
                double noiseScale,
                double noiseOffset,
                float expLiftEv) {
            this(cfaPattern, whiteLevel, blackLevel4, wbGains3, camToLinearSrgb9,
                    lscMap, lscCols, lscRows, noiseScale, noiseOffset, expLiftEv, 1.0f, 400);
        }

        public RawMetadata(
                int cfaPattern,
                int whiteLevel,
                float[] blackLevel4,
                float[] wbGains3,
                float[] camToLinearSrgb9,
                float[] lscMap,
                int lscCols,
                int lscRows,
                double noiseScale,
                double noiseOffset,
                float expLiftEv,
                float postRawGain,
                int iso) {
            this(cfaPattern, whiteLevel, blackLevel4, wbGains3, camToLinearSrgb9,
                    lscMap, lscCols, lscRows, noiseScale, noiseOffset, expLiftEv,
                    postRawGain, iso,
                    computeLinearChromaBoost(camToLinearSrgb9, "FM"), "FM", "NCP");
        }

        public RawMetadata(
                int cfaPattern,
                int whiteLevel,
                float[] blackLevel4,
                float[] wbGains3,
                float[] camToLinearSrgb9,
                float[] lscMap,
                int lscCols,
                int lscRows,
                double noiseScale,
                double noiseOffset,
                float expLiftEv,
                float postRawGain,
                int iso,
                float linearChromaBoost,
                String ccmSource,
                String wbSource) {
            this.cfaPattern = (cfaPattern >= 0 && cfaPattern <= 3) ? cfaPattern : CFA_RGGB;
            this.whiteLevel = Math.max(255, whiteLevel);
            this.blackLevel4 = (blackLevel4 != null && blackLevel4.length >= 4)
                    ? blackLevel4.clone()
                    : new float[]{64f, 64f, 64f, 64f};
            this.wbGains3 = (wbGains3 != null && wbGains3.length >= 3)
                    ? wbGains3.clone()
                    : new float[]{1.9f, 1.0f, 1.6f};
            this.camToLinearSrgb9 = (camToLinearSrgb9 != null && camToLinearSrgb9.length >= 9)
                    ? camToLinearSrgb9.clone()
                    : new float[]{1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};
            this.lscMap = (lscMap != null && lscCols > 0 && lscRows > 0 && lscMap.length >= lscCols * lscRows * 4)
                    ? lscMap
                    : null;
            this.lscCols = this.lscMap != null ? lscCols : 0;
            this.lscRows = this.lscMap != null ? lscRows : 0;
            this.noiseScale = noiseScale > 0.0 ? noiseScale : 2e-5;
            this.noiseOffset = noiseOffset > 0.0 ? noiseOffset : 2.5e-7;
            this.expLiftEv = expLiftEv;
            this.postRawGain = Math.max(0.5f, Math.min(8.0f, postRawGain));
            this.iso = Math.max(50, iso);
            this.linearChromaBoost = Math.max(1.0f, Math.min(1.25f, linearChromaBoost));
            this.ccmSource = (ccmSource != null && !ccmSource.isEmpty()) ? ccmSource : "ID";
            this.wbSource = (wbSource != null && !wbSource.isEmpty()) ? wbSource : "DEF";
        }

        public String summaryTag() {
            return String.format(Locale.US,
                    "CFA=%s WL=%d BL=%.0f LSC=%dx%d Boost=%.0f%% ISO=%d CCM=%s(%.2f,%.2f,%.2f) WB=%s(%.2f,%.2f,%.2f)",
                    cfaName(cfaPattern), whiteLevel, blackLevel4[0], lscCols, lscRows,
                    postRawGain * 100f, iso,
                    ccmSource, camToLinearSrgb9[0], camToLinearSrgb9[4], camToLinearSrgb9[8],
                    wbSource, wbGains3[0], wbGains3[1], wbGains3[2]);
        }

        public static RawMetadata extract(
                CameraCharacteristics chars,
                TotalCaptureResult result,
                float expLiftEv,
                int fallbackIso) {
            int cfa = CFA_RGGB;
            int whiteLevel = 1023;
            float[] bl = new float[]{64f, 64f, 64f, 64f};

            float[] fm1 = null, fm2 = null, ct1 = null, ct2 = null;
            if (chars != null) {
                Integer cfaObj = chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT);
                if (cfaObj != null && cfaObj >= 0 && cfaObj <= 3) {
                    cfa = cfaObj;
                }
                Integer wlObj = chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL);
                if (wlObj != null && wlObj > 64) {
                    whiteLevel = wlObj;
                }
                BlackLevelPattern blp = chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN);
                if (blp != null) {
                    for (int i = 0; i < 4; i++) {
                        bl[i] = blp.getOffsetForIndex(i % 2, i / 2);
                    }
                }
                fm1 = transformToMatrix9(chars.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1));
                fm2 = transformToMatrix9(chars.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2));
                ct1 = transformToMatrix9(chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1));
                ct2 = transformToMatrix9(chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2));
            }

            float[] neutralNcp = null;
            float[] wbFromNcp = null;
            float[] neutralCcg = null;
            float[] wbFromCcg = null;
            float[] fallbackCct = null;
            float[] lscFactors = null;
            int lscCols = 0, lscRows = 0;
            int effIso = Math.max(50, fallbackIso);
            float postRawGain = 1.0f;

            if (result != null) {
                float[] dynBl = result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL);
                if (dynBl != null && dynBl.length >= 4) {
                    bl = dynBl.clone();
                }
                Integer resIso = result.get(CaptureResult.SENSOR_SENSITIVITY);
                if (resIso != null && resIso > 0) {
                    effIso = resIso;
                }
                Integer boost = result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST);
                if (boost != null && boost > 0) {
                    postRawGain = Math.max(0.5f, Math.min(8.0f, boost / 100.0f));
                }
                Rational[] ncp = result.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT);
                if (ncp != null && ncp.length >= 3) {
                    float nr = ncp[0] != null ? ncp[0].floatValue() : 0f;
                    float ng = ncp[1] != null ? ncp[1].floatValue() : 0f;
                    float nb = ncp[2] != null ? ncp[2].floatValue() : 0f;
                    if (nr > 0.01f && ng > 0.01f && nb > 0.01f) {
                        neutralNcp = new float[]{nr, ng, nb};
                        wbFromNcp = computeWbGainsFromNeutral(nr, ng, nb);
                    }
                }
                RggbChannelVector ccg = result.get(CaptureResult.COLOR_CORRECTION_GAINS);
                if (ccg != null) {
                    float r = ccg.getRed();
                    float g = 0.5f * (ccg.getGreenEven() + ccg.getGreenOdd());
                    float b = ccg.getBlue();
                    if (r > 0.01f && g > 0.01f && b > 0.01f) {
                        float minG = Math.min(r, Math.min(g, b));
                        wbFromCcg = new float[]{r / minG, g / minG, b / minG};
                        neutralCcg = new float[]{1f / r, 1f / g, 1f / b};
                    }
                }
                fallbackCct = transformToMatrix9(result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM));

                LensShadingMap lsm = result.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP);
                if (lsm != null && lsm.getColumnCount() > 0 && lsm.getRowCount() > 0) {
                    lscCols = lsm.getColumnCount();
                    lscRows = lsm.getRowCount();
                    lscFactors = new float[lsm.getGainFactorCount()];
                    lsm.copyGainFactors(lscFactors, 0);
                }
            }

            boolean useIspCct = isValidNonIdentityCcm(fallbackCct);
            float[] wbGains;
            String wbSource;
            if (useIspCct) {
                if (wbFromCcg != null) {
                    wbGains = wbFromCcg;
                    wbSource = "CCG";
                } else if (wbFromNcp != null) {
                    wbGains = wbFromNcp;
                    wbSource = "NCP";
                } else {
                    wbGains = new float[]{1.9f, 1.0f, 1.6f};
                    wbSource = "DEF";
                }
            } else {
                if (wbFromNcp != null) {
                    wbGains = wbFromNcp;
                    wbSource = "NCP";
                } else if (wbFromCcg != null) {
                    wbGains = wbFromCcg;
                    wbSource = "CCG";
                } else {
                    wbGains = new float[]{1.9f, 1.0f, 1.6f};
                    wbSource = "DEF";
                }
            }
            float[] neutral = (neutralNcp != null) ? neutralNcp
                    : ((neutralCcg != null) ? neutralCcg : new float[]{1f / wbGains[0], 1f / wbGains[1], 1f / wbGains[2]});

            String[] ccmSrcOut = new String[1];
            float[] ccm = computeCamToLinearSrgbMatrix(fm1, fm2, ct1, ct2, neutral, fallbackCct, ccmSrcOut);
            float linearChromaBoost = computeLinearChromaBoost(ccm, ccmSrcOut[0]);

            double noiseS = 0.0;
            double noiseO = 0.0;
            if (result != null) {
                @SuppressWarnings("unchecked")
                Pair<Double, Double>[] profiles = result.get(CaptureResult.SENSOR_NOISE_PROFILE);
                if (profiles != null && profiles.length > 0) {
                    int cnt = 0;
                    for (Pair<Double, Double> p : profiles) {
                        if (p != null && p.first != null && p.second != null && p.first >= 0.0 && p.second >= 0.0) {
                            noiseS += p.first;
                            noiseO += p.second;
                            cnt++;
                        }
                    }
                    if (cnt > 0) {
                        noiseS /= cnt;
                        noiseO /= cnt;
                    }
                }
            }
            if (noiseS <= 0.0) {
                double isoRatio = effIso / 100.0;
                noiseS = 2.0e-5 * isoRatio;
                noiseO = 2.5e-7 * isoRatio * isoRatio;
            }

            return new RawMetadata(cfa, whiteLevel, bl, wbGains, ccm,
                    lscFactors, lscCols, lscRows, noiseS, noiseO, expLiftEv,
                    postRawGain, effIso, linearChromaBoost, ccmSrcOut[0], wbSource);
        }
    }

    public static final class RawTimingStats {
        public final String cameraId;
        public final String lensSlot;
        public final String modeLabel;
        public final int requestedFrames;
        public final int receivedFrames;
        public final int width;
        public final int height;
        public final long captureWallMs;
        public final long[] sensorTimestampsNs;
        public final String metaSummary;
        public double avgIntervalMs = 0.0;
        public double minIntervalMs = 0.0;
        public double maxIntervalMs = 0.0;
        public String intervalListMs = "-";
        public long mergeMs = 0L;
        public long developMs = 0L;
        public boolean usedGpu = false;
        public boolean usedGpuCompute = false;
        public boolean usedZsl = false;

        public RawTimingStats(
                String cameraId,
                String lensSlot,
                String modeLabel,
                int requestedFrames,
                int receivedFrames,
                int width,
                int height,
                long captureWallMs,
                long[] sensorTimestampsNs,
                String metaSummary) {
            this.cameraId = cameraId != null ? cameraId : "";
            this.lensSlot = lensSlot != null ? lensSlot : "";
            this.modeLabel = modeLabel != null ? modeLabel : "";
            this.requestedFrames = requestedFrames;
            this.receivedFrames = receivedFrames;
            this.width = width;
            this.height = height;
            this.captureWallMs = Math.max(0L, captureWallMs);
            this.sensorTimestampsNs = sensorTimestampsNs != null ? sensorTimestampsNs.clone() : new long[0];
            this.metaSummary = metaSummary != null ? metaSummary : "";
            computeIntervals();
        }

        public void computeIntervals() {
            List<Long> valid = new ArrayList<>(sensorTimestampsNs.length);
            for (long ts : sensorTimestampsNs) {
                if (ts > 0L) valid.add(ts);
            }
            if (valid.size() < 2) {
                avgIntervalMs = 0.0;
                minIntervalMs = 0.0;
                maxIntervalMs = 0.0;
                intervalListMs = valid.size() == 1 ? "[single]" : "-";
                return;
            }
            long[] sorted = new long[valid.size()];
            for (int i = 0; i < valid.size(); i++) sorted[i] = valid.get(i);
            Arrays.sort(sorted);
            double sum = 0.0;
            double minD = Double.MAX_VALUE;
            double maxD = 0.0;
            StringBuilder sb = new StringBuilder("[");
            for (int i = 1; i < sorted.length; i++) {
                double ms = (sorted[i] - sorted[i - 1]) / 1_000_000.0;
                sum += ms;
                if (ms < minD) minD = ms;
                if (ms > maxD) maxD = ms;
                if (i > 1) sb.append(", ");
                sb.append(String.format(Locale.US, "%.1f", ms));
            }
            sb.append(']');
            int count = sorted.length - 1;
            avgIntervalMs = sum / count;
            minIntervalMs = minD;
            maxIntervalMs = maxD;
            intervalListMs = sb.toString();
        }

        public String toCompactToastTag() {
            String mergeTag = usedGpuCompute ? "GPU頻併" : "CPU頻併";
            String devTag = usedGpu ? "顯影" : "CPU顯影";
            String zslTag = usedZsl ? "ZSL" : "";
            if (receivedFrames <= 1) {
                return String.format(Locale.US, "RAW1幀[抓%dms 併%dms %s%dms] ",
                        captureWallMs, mergeMs, devTag, developMs);
            }
            return String.format(Locale.US, "RAW%d幀%s[抓%dms/均%.0fms %s%dms %s%dms] ",
                    receivedFrames, zslTag, captureWallMs, avgIntervalMs, mergeTag, mergeMs, devTag, developMs);
        }

        public String toDiagLine() {
            String now = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
            String zslFlag = usedZsl ? " [ZSL]" : "";
            return String.format(Locale.US,
                    "[%s] Cam=%s (%s) %s%s %d/%d幀 %dx%d | 牆鐘=%dms, 間隔均=%.1fms (%.1f~%.1f) deltas=%s | %s=%dms, %s顯影=%dms | %s",
                    now, cameraId, lensSlot, modeLabel, zslFlag, receivedFrames, requestedFrames, width, height,
                    captureWallMs, avgIntervalMs, minIntervalMs, maxIntervalMs, intervalListMs,
                    usedGpuCompute ? "GPU頻併" : "CPU頻併", mergeMs, usedGpu ? "GPU" : "CPU", developMs, metaSummary);
        }
    }

    public static String cfaName(int cfa) {
        switch (cfa) {
            case CFA_RGGB: return "RGGB";
            case CFA_GRBG: return "GRBG";
            case CFA_GBRG: return "GBRG";
            case CFA_BGGR: return "BGGR";
            default: return "CFA(" + cfa + ")";
        }
    }

    public static void cfaRedOffset(int cfaPattern, int[] outRxRy) {
        switch (cfaPattern) {
            case CFA_GRBG:
                outRxRy[0] = 1; outRxRy[1] = 0; break;
            case CFA_GBRG:
                outRxRy[0] = 0; outRxRy[1] = 1; break;
            case CFA_BGGR:
                outRxRy[0] = 1; outRxRy[1] = 1; break;
            case CFA_RGGB:
            default:
                outRxRy[0] = 0; outRxRy[1] = 0; break;
        }
    }

    public static float[] computeWbGainsFromNeutral(float nr, float ng, float nb) {
        if (nr <= 0.005f || ng <= 0.005f || nb <= 0.005f
                || Float.isNaN(nr) || Float.isNaN(ng) || Float.isNaN(nb)) {
            return new float[]{1.9f, 1.0f, 1.6f};
        }
        float gR = 1.0f / nr;
        float gG = 1.0f / ng;
        float gB = 1.0f / nb;
        float minG = Math.min(gR, Math.min(gG, gB));
        if (minG <= 1e-6f) return new float[]{1.9f, 1.0f, 1.6f};
        return new float[]{gR / minG, gG / minG, gB / minG};
    }

    public static boolean isValidNonIdentityCcm(float[] m) {
        if (m == null || m.length < 9) return false;
        for (int i = 0; i < 9; i++) {
            float v = m[i];
            if (Float.isNaN(v) || Float.isInfinite(v) || Math.abs(v) > 6.0f) {
                return false;
            }
        }
        if (m[0] <= 0.55f || m[4] <= 0.55f || m[8] <= 0.55f) {
            return false;
        }
        for (int r = 0; r < 3; r++) {
            float rs = m[r * 3] + m[r * 3 + 1] + m[r * 3 + 2];
            if (rs < 0.55f || rs > 1.60f) {
                return false;
            }
        }
        float offDiagL1 = Math.abs(m[1]) + Math.abs(m[2])
                + Math.abs(m[3]) + Math.abs(m[5])
                + Math.abs(m[6]) + Math.abs(m[7]);
        if (offDiagL1 <= 0.25f) {
            return false;
        }
        float det = m[0] * (m[4] * m[8] - m[5] * m[7])
                - m[1] * (m[3] * m[8] - m[5] * m[6])
                + m[2] * (m[3] * m[7] - m[4] * m[6]);
        return det >= 0.25f && det <= 6.0f;
    }

    public static float computeLinearChromaBoost(float[] ccm, String ccmSource) {
        if (ccm == null || ccm.length < 9) return 1.08f;
        float avgDiag = (ccm[0] + ccm[4] + ccm[8]) / 3.0f;
        if ("CCT".equals(ccmSource) && avgDiag >= 1.45f) {
            return 1.04f;
        }
        if (avgDiag <= 1.35f) {
            return 1.18f;
        }
        float t = (avgDiag - 1.35f) / (1.60f - 1.35f);
        float boost = 1.18f + (1.04f - 1.18f) * t;
        return Math.max(1.00f, Math.min(1.20f, boost));
    }

    public static float[] computeCamToLinearSrgbMatrix(
            float[] fm1,
            float[] fm2,
            float[] ct1,
            float[] ct2,
            float[] neutralRgb,
            float[] fallbackCct) {
        return computeCamToLinearSrgbMatrix(fm1, fm2, ct1, ct2, neutralRgb, fallbackCct, null);
    }

    public static float[] computeCamToLinearSrgbMatrix(
            float[] fm1,
            float[] fm2,
            float[] ct1,
            float[] ct2,
            float[] neutralRgb,
            float[] fallbackCct,
            String[] outSource) {
        if (isValidNonIdentityCcm(fallbackCct)) {
            if (outSource != null && outSource.length > 0) outSource[0] = "CCT";
            return normalizeMatrixRows(fallbackCct.clone());
        }

        float[] n = (neutralRgb != null && neutralRgb.length >= 3)
                ? neutralRgb
                : new float[]{0.53f, 1.0f, 0.62f};

        float alpha = computeIlluminantWeight(ct1, ct2, n);

        if (fm1 != null && fm1.length >= 9) {
            float[] fm = (fm2 != null && fm2.length >= 9)
                    ? lerpMat3(fm1, fm2, alpha)
                    : fm1;
            float[] srgb = mulMat3(XYZ_D50_TO_LINEAR_SRGB, fm);
            if (outSource != null && outSource.length > 0) outSource[0] = "FM";
            return normalizeMatrixRows(srgb);
        }

        if (ct1 != null && ct1.length >= 9) {
            float[] ct = (ct2 != null && ct2.length >= 9)
                    ? lerpMat3(ct1, ct2, alpha)
                    : ct1;
            float[] invCt = invertMat3(ct);
            if (invCt != null) {
                float[] rawToXyz = mulMat3DiagRight(invCt, n);
                float[] xyzScene = {
                        rawToXyz[0] + rawToXyz[1] + rawToXyz[2],
                        rawToXyz[3] + rawToXyz[4] + rawToXyz[5],
                        rawToXyz[6] + rawToXyz[7] + rawToXyz[8]
                };
                float[] adapt = bradfordAdaptMatrix(xyzScene, D50_WHITE_XYZ);
                float[] camToD50 = mulMat3(adapt, rawToXyz);
                float[] srgb = mulMat3(XYZ_D50_TO_LINEAR_SRGB, camToD50);
                if (outSource != null && outSource.length > 0) outSource[0] = "CT";
                return normalizeMatrixRows(srgb);
            }
        }

        if (fallbackCct != null && fallbackCct.length >= 9) {
            if (outSource != null && outSource.length > 0) outSource[0] = "CCT_RAW";
            return normalizeMatrixRows(fallbackCct.clone());
        }

        if (outSource != null && outSource.length > 0) outSource[0] = "ID";
        return new float[]{1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};
    }

    private static float computeIlluminantWeight(float[] ct1, float[] ct2, float[] neutralRgb) {
        if (ct1 == null || ct2 == null || ct1.length < 9 || ct2.length < 9) return 0.5f;
        float[] n1 = mulMat3Vec3(ct1, D50_WHITE_XYZ);
        float[] n2 = mulMat3Vec3(ct2, D50_WHITE_XYZ);
        if (Math.abs(n1[1]) < 1e-4f || Math.abs(n2[1]) < 1e-4f || Math.abs(neutralRgb[1]) < 1e-4f) {
            return 0.5f;
        }
        float x1 = n1[0] / n1[1], y1 = n1[2] / n1[1];
        float x2 = n2[0] / n2[1], y2 = n2[2] / n2[1];
        float xp = neutralRgb[0] / neutralRgb[1], yp = neutralRgb[2] / neutralRgb[1];
        float dx = x2 - x1;
        float dy = y2 - y1;
        float denom = dx * dx + dy * dy;
        if (denom < 1e-6f) return 0.5f;
        float t = ((xp - x1) * dx + (yp - y1) * dy) / denom;
        return Math.max(0f, Math.min(1f, t));
    }

    private static float[] transformToMatrix9(ColorSpaceTransform cst) {
        if (cst == null) return null;
        float[] m = new float[9];
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                Rational r = cst.getElement(col, row);
                m[row * 3 + col] = (r != null && r.getDenominator() != 0) ? r.floatValue() : (row == col ? 1f : 0f);
            }
        }
        return m;
    }

    static boolean isGreenPhase(int cfaPattern, int phase) {
        int[] rxRy = new int[2];
        cfaRedOffset(cfaPattern, rxRy);
        int redPhase = (rxRy[1] << 1) | rxRy[0];
        int bluePhase = ((rxRy[1] ^ 1) << 1) | (rxRy[0] ^ 1);
        return phase != redPhase && phase != bluePhase;
    }

    static void dct2d8x8(float[] in, float[] out, float[] tmp) {
        for (int r = 0; r < 8; r++) {
            int rowOff = r * 8;
            for (int u = 0; u < 8; u++) {
                float[] rowBasis = DCT8[u];
                float s = 0f;
                for (int c = 0; c < 8; c++) {
                    s += rowBasis[c] * in[rowOff + c];
                }
                tmp[rowOff + u] = s;
            }
        }
        for (int c = 0; c < 8; c++) {
            for (int v = 0; v < 8; v++) {
                float[] colBasis = DCT8[v];
                float s = 0f;
                for (int r = 0; r < 8; r++) {
                    s += colBasis[r] * tmp[r * 8 + c];
                }
                out[v * 8 + c] = s;
            }
        }
    }

    static void idct2d8x8(float[] coef, float[] out, float[] tmp) {
        for (int r = 0; r < 8; r++) {
            int rowOff = r * 8;
            for (int x = 0; x < 8; x++) {
                float s = 0f;
                for (int u = 0; u < 8; u++) {
                    s += DCT8[u][x] * coef[rowOff + u];
                }
                tmp[rowOff + x] = s;
            }
        }
        for (int c = 0; c < 8; c++) {
            for (int y = 0; y < 8; y++) {
                float s = 0f;
                for (int v = 0; v < 8; v++) {
                    s += DCT8[v][y] * tmp[v * 8 + c];
                }
                out[y * 8 + c] = s;
            }
        }
    }

    static void dct2d8x8(float[] in, float[] out) {
        dct2d8x8(in, out, new float[64]);
    }

    static void idct2d8x8(float[] coef, float[] out) {
        idct2d8x8(coef, out, new float[64]);
    }

    /**
     * Fast coarse alignment estimation used by P2 GPU Compute pipeline (~5ms on 12.6MP):
     * returns [refIdx, gdx_0, gdy_0, ..., gdx_{N-1}, gdy_{N-1}] in half-res (hw x hh) units.
     */
    static int[] estimateCoarseGlobalAlignment(List<RawFrameSnapshot> frames, RawMetadata meta) {
        int n = frames.size();
        int[] out = new int[1 + n * 2];
        if (n <= 1) return out;

        int w = frames.get(0).width;
        int h = frames.get(0).height;
        int hw = w / 2;
        int hh = h / 2;
        int ds = Math.max(1, Math.min(4, hw / 128));
        int cw = Math.max(16, hw / ds);
        int ch = Math.max(12, hh / ds);

        float[] invRange = new float[4];
        for (int p = 0; p < 4; p++) {
            invRange[p] = 1.0f / Math.max(1f, meta.whiteLevel - meta.blackLevel4[p]);
        }
        final boolean gAt00And11 = (meta.cfaPattern == CFA_GRBG || meta.cfaPattern == CFA_GBRG);
        short[][] coarse = new short[n][cw * ch];
        for (int k = 0; k < n; k++) {
            final byte[] src = frames.get(k).data;
            final short[] dst = coarse[k];
            runParallelBands(ch, (cyStart, cyEnd) -> {
                for (int cy = cyStart; cy < cyEnd; cy++) {
                    int y0 = (cy * ds) * 2;
                    int row0 = y0 * w;
                    int row1 = row0 + w;
                    int dRow = cy * cw;
                    for (int cx = 0; cx < cw; cx++) {
                        int x0 = (cx * ds) * 2;
                        float g;
                        if (gAt00And11) {
                            float g0 = readNormPixel(src, row0 + x0, meta.blackLevel4[0], invRange[0]);
                            float g1 = readNormPixel(src, row1 + x0 + 1, meta.blackLevel4[3], invRange[3]);
                            g = 0.5f * (g0 + g1);
                        } else {
                            float g0 = readNormPixel(src, row0 + x0 + 1, meta.blackLevel4[1], invRange[1]);
                            float g1 = readNormPixel(src, row1 + x0, meta.blackLevel4[2], invRange[2]);
                            g = 0.5f * (g0 + g1);
                        }
                        dst[dRow + cx] = (short) Math.round(Math.max(0f, Math.min(1f, g)) * 16383f);
                    }
                }
            });
        }

        int refIdx = selectSharpestHalfResFrame(coarse, cw, ch, frames);
        out[0] = refIdx;
        RawFrameSnapshot refCoarseSnap = frames.get(refIdx);
        double refCoarseProd = Math.max(1.0, (double) Math.max(1000L, refCoarseSnap.exposureTimeNs) * Math.max(50, refCoarseSnap.iso));
        short[] refC = coarse[refIdx];
        for (int k = 0; k < n; k++) {
            if (k == refIdx) continue;
            RawFrameSnapshot fk = frames.get(k);
            boolean maskClippedRef = false;
            if (refCoarseSnap.exposureTimeNs > 0L && refCoarseSnap.iso > 0 && fk.exposureTimeNs > 0L && fk.iso > 0) {
                double prodK = (double) fk.exposureTimeNs * fk.iso;
                float alignGain = (float) Math.max(0.25, Math.min(4.0, refCoarseProd / prodK));
                if (alignGain > 1.35f) {
                    scaleShortPlaneInPlace(coarse[k], alignGain);
                    maskClippedRef = true;
                }
            }
            int[] s = estimateGlobalShiftPyramid(refC, coarse[k], cw, ch, maskClippedRef);
            out[1 + k * 2] = s[0] * ds;
            out[1 + k * 2 + 1] = s[1] * ds;
        }
        return out;
    }

    /**
     * Merges 1 or more RAW_SENSOR frames in linear Bayer domain with even-only (phase-preserving)
     * 16x12 local tile alignment and 50%-overlapping 8x8 DCT-II frequency-domain Wiener filtering.
     * Returns unsigned 16-bit black-subtracted normalized linear Bayer [0..65535].
     */
    public static short[] mergeRawFrames(List<RawFrameSnapshot> frames, RawMetadata meta) {
        if (frames == null || frames.isEmpty()) {
            throw new IllegalArgumentException("mergeRawFrames requires at least 1 frame");
        }
        RawFrameSnapshot first = frames.get(0);
        int w = first.width;
        int h = first.height;
        int nFrames = frames.size();

        float[] invRange = new float[4];
        for (int p = 0; p < 4; p++) {
            float denom = Math.max(1f, meta.whiteLevel - meta.blackLevel4[p]);
            invRange[p] = 1.0f / denom;
        }

        if (nFrames == 1) {
            return unpackSingleFrame16(first, w, h, meta.blackLevel4, invRange);
        }

        int hw = w / 2;
        int hh = h / 2;
        short[][] halfPlanes = new short[nFrames][hw * hh];
        for (int k = 0; k < nFrames; k++) {
            buildHalfResGreenPlaneParallel(frames.get(k), w, h, hw, hh, meta.cfaPattern, meta.blackLevel4, invRange, halfPlanes[k]);
        }

        int refIdx = selectSharpestHalfResFrame(halfPlanes, hw, hh, frames);
        RawFrameSnapshot refSnap = frames.get(refIdx);
        short[] refHalf = halfPlanes[refIdx];

        final int gridX = 16;
        final int gridY = 12;
        final int[] alignFrameIdx = new int[nFrames - 1];
        final float[] altExpScales = new float[nFrames - 1];
        final int[][] tileDx = new int[nFrames - 1][gridX * gridY];
        final int[][] tileDy = new int[nFrames - 1][gridX * gridY];

        double refProd = Math.max(1.0, (double) Math.max(1000L, refSnap.exposureTimeNs) * Math.max(50, refSnap.iso));
        int ai = 0;
        for (int k = 0; k < nFrames; k++) {
            if (k == refIdx) continue;
            alignFrameIdx[ai] = k;
            RawFrameSnapshot fk = frames.get(k);
            if (refSnap.exposureTimeNs > 0L && refSnap.iso > 0 && fk.exposureTimeNs > 0L && fk.iso > 0) {
                double prodK = (double) fk.exposureTimeNs * fk.iso;
                altExpScales[ai] = (float) Math.max(0.25, Math.min(8.0, refProd / prodK));
            } else {
                altExpScales[ai] = 1.0f;
            }
            if (altExpScales[ai] > 1.35f) {
                scaleShortPlaneInPlace(halfPlanes[k], Math.min(4.0f, altExpScales[ai]));
            }
            alignFrameTiledHalfRes(refHalf, halfPlanes[k], hw, hh, gridX, gridY,
                    tileDx[ai], tileDy[ai], altExpScales[ai] > 1.35f);
            ai++;
        }

        for (int k = 0; k < nFrames; k++) {
            halfPlanes[k] = null;
        }

        if (hw < 8 || hh < 8) {
            return unpackSingleFrame16(refSnap, w, h, meta.blackLevel4, invRange);
        }

        final int numAlt = alignFrameIdx.length;
        final byte[][] altDatas = new byte[numAlt][];
        for (int m = 0; m < numAlt; m++) {
            altDatas[m] = frames.get(alignFrameIdx[m]).data;
        }

        final float[] valAcc = new float[w * h];
        final float[] wAcc = new float[w * h];
        final double normScale = meta.noiseScale;
        final double normOffset = meta.noiseOffset;

        final List<Integer> tyList = buildOverlapTileStarts(hh);
        final List<Integer> txList = buildOverlapTileStarts(hw);
        final boolean hasClampedTailY = tyList.size() >= 2
                && (tyList.get(tyList.size() - 1) - tyList.get(tyList.size() - 2) < 4);
        final int parallelTyCount = hasClampedTailY ? tyList.size() - 1 : tyList.size();

        final float[] cWienerTable = new float[64];
        for (int v = 0; v < 8; v++) {
            for (int u = 0; u < 8; u++) {
                int manh = u + v;
                cWienerTable[v * 8 + u] = (manh == 0) ? 3.5f : ((manh <= 3) ? 5.5f : 8.5f);
            }
        }
        final float[] shrinkAlpha = new float[4];
        for (int c = 0; c < 4; c++) {
            shrinkAlpha[c] = isGreenPhase(meta.cfaPattern, c) ? 1.1f : 2.2f;
        }

        // Run even-indexed tile rows then odd-indexed tile rows so threads never share any output pixel
        for (int parity = 0; parity < 2; parity++) {
            final int pVal = parity;
            final int rowJobs = (parallelTyCount - parity + 1) / 2;
            if (rowJobs <= 0) continue;
            runParallelBands(rowJobs, (jStart, jEnd) -> {
                FreqWorkBuf work = new FreqWorkBuf(numAlt);
                for (int j = jStart; j < jEnd; j++) {
                    int ty = tyList.get(j * 2 + pVal);
                    processFrequencyTileRow(
                            ty, txList, w, hw, hh, gridX, gridY,
                            refSnap.data, altDatas, altExpScales, tileDx, tileDy,
                            meta.blackLevel4, invRange, normScale, normOffset,
                            cWienerTable, shrinkAlpha, valAcc, wAcc, work);
                }
            });
        }
        if (hasClampedTailY) {
            FreqWorkBuf work = new FreqWorkBuf(numAlt);
            processFrequencyTileRow(
                    tyList.get(tyList.size() - 1), txList, w, hw, hh, gridX, gridY,
                    refSnap.data, altDatas, altExpScales, tileDx, tileDy,
                    meta.blackLevel4, invRange, normScale, normOffset,
                    cWienerTable, shrinkAlpha, valAcc, wAcc, work);
        }

        final short[] out16 = new short[w * h];
        runParallelBands(h, (yStart, yEnd) -> {
            for (int y = yStart; y < yEnd; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    int idx = row + x;
                    float ws = wAcc[idx];
                    float v = (ws > 1e-5f) ? (valAcc[idx] / ws) : 0f;
                    out16[idx] = floatToU16(v);
                }
            }
        });
        return out16;
    }

    private static List<Integer> buildOverlapTileStarts(int halfDim) {
        List<Integer> list = new ArrayList<>();
        int t = 0;
        while (t + 8 <= halfDim) {
            list.add(t);
            t += 4;
        }
        int lastStart = Math.max(0, halfDim - 8);
        if (list.isEmpty() || list.get(list.size() - 1) != lastStart) {
            list.add(lastStart);
        }
        return list;
    }

    private static final class FreqWorkBuf {
        final float[] refTile = new float[64];
        final float[] altTile = new float[64];
        final float[] refDct = new float[64];
        final float[] altDct = new float[64];
        final float[] accDct = new float[64];
        final float[] wSumDct = new float[64];
        final float[] outTile = new float[64];
        final float[] tmp = new float[64];
        final int[] shiftX;
        final int[] shiftY;
        final boolean[] shiftValid;

        FreqWorkBuf(int numAlt) {
            this.shiftX = new int[numAlt];
            this.shiftY = new int[numAlt];
            this.shiftValid = new boolean[numAlt];
        }
    }

    private static void processFrequencyTileRow(
            int ty,
            List<Integer> txList,
            int w,
            int hw,
            int hh,
            int gridX,
            int gridY,
            byte[] refData,
            byte[][] altDatas,
            float[] altExpScales,
            int[][] tileDx,
            int[][] tileDy,
            float[] bl4,
            float[] invRange4,
            double normScale,
            double normOffset,
            float[] cWienerTable,
            float[] shrinkAlpha,
            float[] valAcc,
            float[] wAcc,
            FreqWorkBuf work) {
        int numAlt = altDatas.length;
        float gPosY = ((ty + 4.0f) / Math.max(1, hh)) * gridY - 0.5f;
        int gy0 = clampInt((int) Math.floor(gPosY), 0, gridY - 1);
        int gy1 = clampInt(gy0 + 1, 0, gridY - 1);
        float wy = Math.max(0f, Math.min(1f, gPosY - gy0));

        for (int ti = 0; ti < txList.size(); ti++) {
            int tx = txList.get(ti);
            float gPosX = ((tx + 4.0f) / Math.max(1, hw)) * gridX - 0.5f;
            int gx0 = clampInt((int) Math.floor(gPosX), 0, gridX - 1);
            int gx1 = clampInt(gx0 + 1, 0, gridX - 1);
            float wx = Math.max(0f, Math.min(1f, gPosX - gx0));

            int t00 = gy0 * gridX + gx0;
            int t10 = gy0 * gridX + gx1;
            int t01 = gy1 * gridX + gx0;
            int t11 = gy1 * gridX + gx1;

            for (int m = 0; m < numAlt; m++) {
                int[] dxs = tileDx[m];
                int[] dys = tileDy[m];
                float fdx = (1f - wy) * ((1f - wx) * dxs[t00] + wx * dxs[t10])
                        + wy * ((1f - wx) * dxs[t01] + wx * dxs[t11]);
                float fdy = (1f - wy) * ((1f - wx) * dys[t00] + wx * dys[t10])
                        + wy * ((1f - wx) * dys[t01] + wx * dys[t11]);
                int dx = Math.round(fdx);
                int dy = Math.round(fdy);
                int ax0 = tx + dx;
                int ay0 = ty + dy;
                boolean valid = (ax0 >= 0 && ax0 + 8 <= hw && ay0 >= 0 && ay0 + 8 <= hh);
                work.shiftX[m] = dx;
                work.shiftY[m] = dy;
                work.shiftValid[m] = valid;
            }

            for (int c = 0; c < 4; c++) {
                int ox = c & 1;
                int oy = (c >>> 1) & 1;
                float bl = bl4[c];
                float invR = invRange4[c];

                double sumTile = 0.0;
                for (int ly = 0; ly < 8; ly++) {
                    int fy = (ty + ly) * 2 + oy;
                    int rRow = fy * w + ox;
                    int tRow = ly * 8;
                    for (int lx = 0; lx < 8; lx++) {
                        int idx = rRow + (tx + lx) * 2;
                        float v = readSignedNormPixel(refData, idx, bl, invR);
                        if (v > 0.72f) {
                            float hlAcc = 0f;
                            float hlW = 0f;
                            for (int m = 0; m < numAlt; m++) {
                                if (!work.shiftValid[m] || altExpScales[m] <= 1.35f) continue;
                                int aIdx = ((ty + work.shiftY[m] + ly) * 2 + oy) * w + ox
                                        + (tx + work.shiftX[m] + lx) * 2;
                                float altV = readSignedNormPixel(altDatas[m], aIdx, bl, invR);
                                if (altV > 0.02f) {
                                    float linAlt = altV * altExpScales[m];
                                    float compAlt = (linAlt <= 0.68f)
                                            ? linAlt
                                            : (0.68f + 0.32f * ((linAlt - 0.68f) / ((linAlt - 0.68f) + 0.42f)));
                                    hlAcc += compAlt;
                                    hlW += 1.0f;
                                }
                            }
                            if (hlW > 0f) {
                                v = v + ((hlAcc / hlW) - v) * smoothstep(0.72f, 0.94f, v) * 0.92f;
                            }
                        }
                        work.refTile[tRow + lx] = v;
                        sumTile += v;
                    }
                }
                double meanI = sumTile / 64.0;
                float sigma2 = (float) Math.max(1e-7, normScale * Math.max(0.0, meanI) + normOffset);

                dct2d8x8(work.refTile, work.refDct, work.tmp);
                System.arraycopy(work.refDct, 0, work.accDct, 0, 64);
                Arrays.fill(work.wSumDct, 1.0f);

                for (int m = 0; m < numAlt; m++) {
                    if (!work.shiftValid[m] || altExpScales[m] > 1.35f) continue;
                    byte[] altData = altDatas[m];
                    float altScale = altExpScales[m];
                    int sTx = tx + work.shiftX[m];
                    int sTy = ty + work.shiftY[m];
                    for (int ly = 0; ly < 8; ly++) {
                        int fy = (sTy + ly) * 2 + oy;
                        int aRow = fy * w + ox;
                        int tRow = ly * 8;
                        for (int lx = 0; lx < 8; lx++) {
                            int idx = aRow + (sTx + lx) * 2;
                            float av = readSignedNormPixel(altData, idx, bl, invR);
                            work.altTile[tRow + lx] = (Math.abs(altScale - 1.0f) > 0.10f)
                                    ? Math.min(1.0f, av * altScale)
                                    : av;
                        }
                    }
                    dct2d8x8(work.altTile, work.altDct, work.tmp);
                    for (int k = 0; k < 64; k++) {
                        float diff = work.altDct[k] - work.refDct[k];
                        float noiseTerm = cWienerTable[k] * sigma2;
                        float wi = noiseTerm / (diff * diff + noiseTerm);
                        work.accDct[k] += wi * work.altDct[k];
                        work.wSumDct[k] += wi;
                    }
                }

                float alpha = shrinkAlpha[c];
                work.accDct[0] = work.accDct[0] / work.wSumDct[0];
                for (int k = 1; k < 64; k++) {
                    float ws = Math.max(1.0f, work.wSumDct[k]);
                    float mk = work.accDct[k] / ws;
                    float resVar = sigma2 / ws;
                    float m2 = mk * mk;
                    work.accDct[k] = mk * (m2 / (m2 + alpha * resVar + 1e-12f));
                }

                idct2d8x8(work.accDct, work.outTile, work.tmp);

                for (int ly = 0; ly < 8; ly++) {
                    float wyH = HANN8[ly];
                    int fy = (ty + ly) * 2 + oy;
                    int rRow = fy * w + ox;
                    int tRow = ly * 8;
                    for (int lx = 0; lx < 8; lx++) {
                        float win = wyH * HANN8[lx];
                        int outIdx = rRow + (tx + lx) * 2;
                        float val = Math.max(-0.05f, Math.min(1f, work.outTile[tRow + lx]));
                        valAcc[outIdx] += win * val;
                        wAcc[outIdx] += win;
                    }
                }
            }
        }
    }

    private static short[] unpackSingleFrame16(
            RawFrameSnapshot snap,
            int w,
            int h,
            float[] bl,
            float[] invRange) {
        short[] out16 = new short[w * h];
        byte[] src = snap.data;
        runParallelBands(h, (yStart, yEnd) -> {
            for (int y = yStart; y < yEnd; y++) {
                int blRow = (y & 1) << 1;
                float b0 = bl[blRow];
                float b1 = bl[blRow + 1];
                float s0 = invRange[blRow];
                float s1 = invRange[blRow + 1];
                int rowOff = y * w;
                for (int x = 0; x < w; x++) {
                    int idx = rowOff + x;
                    boolean oddX = (x & 1) != 0;
                    float v = readNormPixel(src, idx, oddX ? b1 : b0, oddX ? s1 : s0);
                    out16[idx] = floatToU16(v);
                }
            }
        });
        return out16;
    }

    private static void buildHalfResGreenPlaneParallel(
            RawFrameSnapshot snap,
            int w,
            int h,
            int hw,
            int hh,
            int cfa,
            float[] bl,
            float[] invRange,
            short[] outHalf) {
        final boolean gAt00And11 = (cfa == CFA_GRBG || cfa == CFA_GBRG);
        final byte[] src = snap.data;
        runParallelBands(hh, (hyStart, hyEnd) -> {
            for (int hy = hyStart; hy < hyEnd; hy++) {
                int y0 = hy * 2;
                int row0 = y0 * w;
                int row1 = row0 + w;
                int outRow = hy * hw;
                for (int hx = 0; hx < hw; hx++) {
                    int x0 = hx * 2;
                    float g;
                    if (gAt00And11) {
                        float g0 = readNormPixel(src, row0 + x0, bl[0], invRange[0]);
                        float g1 = readNormPixel(src, row1 + x0 + 1, bl[3], invRange[3]);
                        g = 0.5f * (g0 + g1);
                    } else {
                        float g0 = readNormPixel(src, row0 + x0 + 1, bl[1], invRange[1]);
                        float g1 = readNormPixel(src, row1 + x0, bl[2], invRange[2]);
                        g = 0.5f * (g0 + g1);
                    }
                    int val = Math.round(Math.max(0f, Math.min(1f, g)) * 16383f);
                    outHalf[outRow + hx] = (short) val;
                }
            }
        });
    }

    private static void scaleShortPlaneInPlace(short[] plane, float gain) {
        if (plane == null || gain <= 1.01f) return;
        for (int i = 0; i < plane.length; i++) {
            int scaled = Math.round((plane[i] & 0xFFFF) * gain);
            plane[i] = (short) Math.min(16383, scaled);
        }
    }

    private static int selectSharpestHalfResFrame(short[][] halfPlanes, int hw, int hh) {
        return selectSharpestHalfResFrame(halfPlanes, hw, hh, null);
    }

    private static int selectSharpestHalfResFrame(
            short[][] halfPlanes,
            int hw,
            int hh,
            List<RawFrameSnapshot> frames) {
        int n = halfPlanes.length;
        if (n <= 1) return 0;

        boolean[] eligible = new boolean[n];
        double maxProd = 0.0;
        if (frames != null && frames.size() == n) {
            for (int k = 0; k < n; k++) {
                RawFrameSnapshot fk = frames.get(k);
                double p = Math.max(1.0, (double) Math.max(1000L, fk.exposureTimeNs) * Math.max(50, fk.iso));
                if (p > maxProd) maxProd = p;
            }
            for (int k = 0; k < n; k++) {
                RawFrameSnapshot fk = frames.get(k);
                double p = Math.max(1.0, (double) Math.max(1000L, fk.exposureTimeNs) * Math.max(50, fk.iso));
                eligible[k] = (maxProd <= 0.0) || (p >= maxProd * 0.65);
            }
        } else {
            Arrays.fill(eligible, true);
        }

        final int grid = 4;
        final int blocks = grid * grid;
        final int step = Math.max(1, Math.min(4, hw / 128));
        double[][] blockEnergies = new double[n][blocks];

        for (int k = 0; k < n; k++) {
            short[] p = halfPlanes[k];
            for (int by = 0; by < grid; by++) {
                int y0 = Math.max(2, (by * hh) / grid);
                int y1 = Math.min(hh - 2, ((by + 1) * hh) / grid);
                for (int bx = 0; bx < grid; bx++) {
                    int x0 = Math.max(2, (bx * hw) / grid);
                    int x1 = Math.min(hw - 2, ((bx + 1) * hw) / grid);
                    double energy = 0.0;
                    int samples = 0;
                    for (int y = y0; y < y1; y += step) {
                        int row = y * hw;
                        for (int x = x0; x < x1; x += step) {
                            int idx = row + x;
                            int lap = 4 * (p[idx] & 0xFFFF)
                                    - (p[idx - 1] & 0xFFFF) - (p[idx + 1] & 0xFFFF)
                                    - (p[idx - hw] & 0xFFFF) - (p[idx + hw] & 0xFFFF);
                            energy += Math.abs(lap);
                            samples++;
                        }
                    }
                    blockEnergies[k][by * grid + bx] = samples > 0 ? (energy / samples) : 0.0;
                }
            }
        }

        int baseIdx = 0;
        while (baseIdx < n - 1 && !eligible[baseIdx]) {
            baseIdx++;
        }
        int bestIdx = baseIdx;
        double bestRatio = 1.25;
        double[] ratios = new double[blocks];
        for (int k = baseIdx + 1; k < n; k++) {
            if (!eligible[k]) continue;
            for (int b = 0; b < blocks; b++) {
                ratios[b] = blockEnergies[k][b] / Math.max(1.0, blockEnergies[baseIdx][b]);
            }
            Arrays.sort(ratios);
            double medRatio = ratios[blocks / 2 - 1];
            if (medRatio > bestRatio) {
                bestRatio = medRatio;
                bestIdx = k;
            }
        }
        return bestIdx;
    }

    private static void alignFrameTiledHalfRes(
            short[] refHalf,
            short[] altHalf,
            int hw,
            int hh,
            int gridX,
            int gridY,
            int[] outDx,
            int[] outDy,
            boolean protectSaturatedTiles) {
        int[] globalShift = estimateGlobalShiftPyramid(refHalf, altHalf, hw, hh, protectSaturatedTiles);
        final int gdx = globalShift[0];
        final int gdy = globalShift[1];

        int[] rawDx = new int[gridX * gridY];
        int[] rawDy = new int[gridX * gridY];

        runParallelBands(gridY, (tyStart, tyEnd) -> {
            int tileW = Math.max(8, hw / gridX);
            int tileH = Math.max(8, hh / gridY);
            for (int ty = tyStart; ty < tyEnd; ty++) {
                int ry0 = ty * tileH;
                int ry1 = (ty == gridY - 1) ? hh : Math.min(hh, ry0 + tileH);
                int sy0 = Math.max(8, ry0);
                int sy1 = Math.min(hh - 8, ry1);
                for (int tx = 0; tx < gridX; tx++) {
                    int rx0 = tx * tileW;
                    int rx1 = (tx == gridX - 1) ? hw : Math.min(hw, rx0 + tileW);
                    int sx0 = Math.max(8, rx0);
                    int sx1 = Math.min(hw - 8, rx1);

                    int tIdx = ty * gridX + tx;
                    if (sx1 <= sx0 || sy1 <= sy0) {
                        rawDx[tIdx] = gdx;
                        rawDy[tIdx] = gdy;
                        continue;
                    }
                    if (protectSaturatedTiles) {
                        int refSat = 0;
                        int refTot = 0;
                        for (int y = sy0; y < sy1; y += 2) {
                            int rRow = y * hw;
                            for (int x = sx0; x < sx1; x += 2) {
                                if ((refHalf[rRow + x] & 0xFFFF) > 14417) {
                                    refSat++;
                                }
                                refTot++;
                            }
                        }
                        if (refTot > 0 && refSat * 4 > refTot) {
                            rawDx[tIdx] = gdx;
                            rawDy[tIdx] = gdy;
                            continue;
                        }
                    }

                    int bestDx = gdx;
                    int bestDy = gdy;
                    long bestCost = tileSad(refHalf, altHalf, hw, hh, sx0, sy0, sx1, sy1, 3, gdx, gdy, protectSaturatedTiles);

                    // Coarse step-2 search +/-6 half-res px around global shift
                    for (int dy = -6; dy <= 6; dy += 2) {
                        for (int dx = -6; dx <= 6; dx += 2) {
                            long c = tileSad(refHalf, altHalf, hw, hh, sx0, sy0, sx1, sy1, 3, gdx + dx, gdy + dy, protectSaturatedTiles);
                            if (c < bestCost) {
                                bestCost = c;
                                bestDx = gdx + dx;
                                bestDy = gdy + dy;
                            }
                        }
                    }

                    // Fine +/-1 search around coarse best
                    int cx = bestDx;
                    int cy = bestDy;
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            if (dx == 0 && dy == 0) continue;
                            long c = tileSad(refHalf, altHalf, hw, hh, sx0, sy0, sx1, sy1, 2, cx + dx, cy + dy, protectSaturatedTiles);
                            if (c < bestCost) {
                                bestCost = c;
                                bestDx = cx + dx;
                                bestDy = cy + dy;
                            }
                        }
                    }

                    rawDx[tIdx] = bestDx;
                    rawDy[tIdx] = bestDy;
                }
            }
        });

        // 3x3 spatial median filter to eliminate outlier tiles on uniform regions or moving foreground
        int[] winX = new int[9];
        int[] winY = new int[9];
        for (int ty = 0; ty < gridY; ty++) {
            for (int tx = 0; tx < gridX; tx++) {
                int cnt = 0;
                for (int ky = -1; ky <= 1; ky++) {
                    int ny = clampInt(ty + ky, 0, gridY - 1);
                    for (int kx = -1; kx <= 1; kx++) {
                        int nx = clampInt(tx + kx, 0, gridX - 1);
                        int ni = ny * gridX + nx;
                        winX[cnt] = rawDx[ni];
                        winY[cnt] = rawDy[ni];
                        cnt++;
                    }
                }
                Arrays.sort(winX, 0, cnt);
                Arrays.sort(winY, 0, cnt);
                outDx[ty * gridX + tx] = winX[cnt / 2];
                outDy[ty * gridX + tx] = winY[cnt / 2];
            }
        }
    }

    private static int[] estimateGlobalShiftPyramid(
            short[] refHalf,
            short[] altHalf,
            int hw,
            int hh,
            boolean maskClippedRef) {
        final int levels = 4;
        short[][] refPyr = new short[levels][];
        short[][] altPyr = new short[levels][];
        int[] widths = new int[levels];
        int[] heights = new int[levels];

        refPyr[0] = refHalf;
        altPyr[0] = altHalf;
        widths[0] = hw;
        heights[0] = hh;

        int activeLevels = 1;
        for (int l = 1; l < levels; l++) {
            int pw = widths[l - 1] / 2;
            int ph = heights[l - 1] / 2;
            if (pw < 32 || ph < 24) break;
            widths[l] = pw;
            heights[l] = ph;
            refPyr[l] = downsample2x(refPyr[l - 1], widths[l - 1], pw, ph);
            altPyr[l] = downsample2x(altPyr[l - 1], widths[l - 1], pw, ph);
            activeLevels++;
        }

        int dx = 0;
        int dy = 0;
        for (int l = activeLevels - 1; l >= 0; l--) {
            dx *= 2;
            dy *= 2;
            int pw = widths[l];
            int ph = heights[l];
            int marginX = Math.max(4, pw / 10);
            int marginY = Math.max(4, ph / 10);
            int radius = (l == activeLevels - 1) ? 10 : 2;
            int step = (l == 0) ? 4 : ((l == 1) ? 2 : 1);

            int bestDx = dx;
            int bestDy = dy;
            long bestCost = tileSad(refPyr[l], altPyr[l], pw, ph,
                    marginX, marginY, pw - marginX, ph - marginY, step, dx, dy, maskClippedRef);
            for (int sy = -radius; sy <= radius; sy++) {
                for (int sx = -radius; sx <= radius; sx++) {
                    long c = tileSad(refPyr[l], altPyr[l], pw, ph,
                            marginX, marginY, pw - marginX, ph - marginY, step, dx + sx, dy + sy, maskClippedRef);
                    if (c < bestCost) {
                        bestCost = c;
                        bestDx = dx + sx;
                        bestDy = dy + sy;
                    }
                }
            }
            dx = bestDx;
            dy = bestDy;
        }
        return new int[]{dx, dy};
    }

    private static short[] downsample2x(short[] src, int sw, int dw, int dh) {
        short[] dst = new short[dw * dh];
        for (int y = 0; y < dh; y++) {
            int r0 = (y * 2) * sw;
            int r1 = r0 + sw;
            int dRow = y * dw;
            for (int x = 0; x < dw; x++) {
                int sx = x * 2;
                int s = (src[r0 + sx] & 0xFFFF) + (src[r0 + sx + 1] & 0xFFFF)
                        + (src[r1 + sx] & 0xFFFF) + (src[r1 + sx + 1] & 0xFFFF);
                dst[dRow + x] = (short) ((s + 2) >>> 2);
            }
        }
        return dst;
    }

    private static long tileSad(
            short[] ref,
            short[] alt,
            int w,
            int h,
            int x0,
            int y0,
            int x1,
            int y1,
            int step,
            int dx,
            int dy,
            boolean maskClippedRef) {
        long sad = 0L;
        int samples = 0;
        for (int y = y0; y < y1; y += step) {
            int ay = y + dy;
            if (ay < 0 || ay >= h) continue;
            int rRow = y * w;
            int aRow = ay * w;
            for (int x = x0; x < x1; x += step) {
                int ax = x + dx;
                if (ax < 0 || ax >= w) continue;
                int rVal = ref[rRow + x] & 0xFFFF;
                if (maskClippedRef && rVal > 14745) continue;
                int diff = rVal - (alt[aRow + ax] & 0xFFFF);
                sad += diff >= 0 ? diff : -diff;
                samples++;
            }
        }
        int minSamples = maskClippedRef ? 8 : 16;
        if (samples < minSamples) return Long.MAX_VALUE / 4L;
        return (sad * 1024L) / samples;
    }

    /**
     * CPU reference / GPU-fallback RAW develop pipeline:
     * 5x5 Malvar-He-Cutler demosaic -> bilinear LSC -> highlight-safe WB -> 3x3 CCM
     * -> exposure lift + HDR shadow recovery -> C1 filmic highlight rolloff -> IEC sRGB OETF -> upright rotation.
     */
    public static int[] developToArgbPixelsCpu(
            short[] bayer16,
            int rawW,
            int rawH,
            int roiX,
            int roiY,
            int roiW,
            int roiH,
            RawMetadata meta,
            int rotateDeg) {
        int normRot = ((rotateDeg % 360) + 360) % 360;
        boolean swap = (normRot == 90 || normRot == 270);
        int outW = swap ? roiH : roiW;
        int outH = swap ? roiW : roiH;
        int[] argb = new int[outW * outH];

        int[] rxRy = new int[2];
        cfaRedOffset(meta.cfaPattern, rxRy);
        final int rx = rxRy[0];
        final int ry = rxRy[1];

        final float wbR = meta.wbGains3[0];
        final float wbG = meta.wbGains3[1];
        final float wbB = meta.wbGains3[2];
        final float[] ccm = meta.camToLinearSrgb9;
        final float expLift = (float) Math.pow(2.0, meta.expLiftEv);
        final float shadowToe = GpuRawProcessor.computeRawDevelopTuning(meta.iso, 4)[0];

        final float u0 = roiX / (float) rawW;
        final float u1 = (roiX + roiW) / (float) rawW;
        final float v0 = roiY / (float) rawH;
        final float v1 = (roiY + roiH) / (float) rawH;

        runParallelBands(outH, (oyStart, oyEnd) -> {
            float[] sensorUv = new float[2];
            for (int oy = oyStart; oy < oyEnd; oy++) {
                float t = (oy + 0.5f) / outH;
                int outRow = oy * outW;
                for (int ox = 0; ox < outW; ox++) {
                    float s = (ox + 0.5f) / outW;
                    GpuPhotoProcessor.mapOutputUvToSensorUv(s, t, u0, u1, v0, v1, normRot, sensorUv);
                    float su = Math.max(0f, Math.min(1f, sensorUv[0]));
                    float sv = Math.max(0f, Math.min(1f, sensorUv[1]));
                    int px = clampInt((int) Math.floor(su * rawW), 0, rawW - 1);
                    int py = clampInt((int) Math.floor(sv * rawH), 0, rawH - 1);

                    // 5x5 Malvar-He-Cutler demosaic with parity-preserving border reflection
                    float c = readBayer16(bayer16, px, py, rawW, rawH);
                    float n1 = readBayer16(bayer16, px, py - 1, rawW, rawH);
                    float s1 = readBayer16(bayer16, px, py + 1, rawW, rawH);
                    float w1 = readBayer16(bayer16, px - 1, py, rawW, rawH);
                    float e1 = readBayer16(bayer16, px + 1, py, rawW, rawH);
                    float n2 = readBayer16(bayer16, px, py - 2, rawW, rawH);
                    float s2 = readBayer16(bayer16, px, py + 2, rawW, rawH);
                    float w2 = readBayer16(bayer16, px - 2, py, rawW, rawH);
                    float e2 = readBayer16(bayer16, px + 2, py, rawW, rawH);
                    float nw = readBayer16(bayer16, px - 1, py - 1, rawW, rawH);
                    float ne = readBayer16(bayer16, px + 1, py - 1, rawW, rawH);
                    float sw = readBayer16(bayer16, px - 1, py + 1, rawW, rawH);
                    float se = readBayer16(bayer16, px + 1, py + 1, rawW, rawH);

                    boolean isRedX = (px & 1) == rx;
                    boolean isRedY = (py & 1) == ry;
                    float r, g, b;

                    if (isRedX && isRedY) {
                        r = c;
                        g = (4f * c + 2f * (n1 + s1 + w1 + e1) - (n2 + s2 + w2 + e2)) * 0.125f;
                        b = (6f * c + 2f * (nw + ne + sw + se) - 1.5f * (n2 + s2 + w2 + e2)) * 0.125f;
                    } else if (!isRedX && !isRedY) {
                        b = c;
                        g = (4f * c + 2f * (n1 + s1 + w1 + e1) - (n2 + s2 + w2 + e2)) * 0.125f;
                        r = (6f * c + 2f * (nw + ne + sw + se) - 1.5f * (n2 + s2 + w2 + e2)) * 0.125f;
                    } else if (!isRedX) {
                        // G on R row, B col
                        g = c;
                        r = (5f * c + 4f * (w1 + e1) - (w2 + e2 + nw + ne + sw + se) + 0.5f * (n2 + s2)) * 0.125f;
                        b = (5f * c + 4f * (n1 + s1) - (n2 + s2 + nw + ne + sw + se) + 0.5f * (w2 + e2)) * 0.125f;
                    } else {
                        // G on B row, R col
                        g = c;
                        b = (5f * c + 4f * (w1 + e1) - (w2 + e2 + nw + ne + sw + se) + 0.5f * (n2 + s2)) * 0.125f;
                        r = (5f * c + 4f * (n1 + s1) - (n2 + s2 + nw + ne + sw + se) + 0.5f * (w2 + e2)) * 0.125f;
                    }
                    r = Math.max(0f, r);
                    g = Math.max(0f, g);
                    b = Math.max(0f, b);

                    // Lens Shading Map bilinear compensation
                    if (meta.lscMap != null) {
                        float gx = su * (meta.lscCols - 1);
                        float gy = sv * (meta.lscRows - 1);
                        int lx0 = clampInt((int) Math.floor(gx), 0, meta.lscCols - 1);
                        int ly0 = clampInt((int) Math.floor(gy), 0, meta.lscRows - 1);
                        int lx1 = Math.min(meta.lscCols - 1, lx0 + 1);
                        int ly1 = Math.min(meta.lscRows - 1, ly0 + 1);
                        float fx = gx - lx0;
                        float fy = gy - ly0;
                        int i00 = (ly0 * meta.lscCols + lx0) * 4;
                        int i10 = (ly0 * meta.lscCols + lx1) * 4;
                        int i01 = (ly1 * meta.lscCols + lx0) * 4;
                        int i11 = (ly1 * meta.lscCols + lx1) * 4;

                        float lscR = bilerp(meta.lscMap[i00], meta.lscMap[i10], meta.lscMap[i01], meta.lscMap[i11], fx, fy);
                        float lscGe = bilerp(meta.lscMap[i00 + 1], meta.lscMap[i10 + 1], meta.lscMap[i01 + 1], meta.lscMap[i11 + 1], fx, fy);
                        float lscGo = bilerp(meta.lscMap[i00 + 2], meta.lscMap[i10 + 2], meta.lscMap[i01 + 2], meta.lscMap[i11 + 2], fx, fy);
                        float lscB = bilerp(meta.lscMap[i00 + 3], meta.lscMap[i10 + 3], meta.lscMap[i01 + 3], meta.lscMap[i11 + 3], fx, fy);
                        r *= lscR;
                        g *= 0.5f * (lscGe + lscGo);
                        b *= lscB;
                    }

                    // Neutral-only highlight protection (prevents magenta casts on clipped whites while preserving single-channel neon LED colors)
                    float maxRaw = Math.max(c, Math.max(r, Math.max(g, b)));
                    float minRaw = Math.min(r, Math.min(g, b));
                    float rW = r * wbR;
                    float gW = g * wbG;
                    float bW = b * wbB;
                    if (maxRaw > 0.975f) {
                        float tNeutral = smoothstep(0.38f, 0.68f, minRaw / Math.max(1e-4f, maxRaw));
                        float tClip = smoothstep(0.975f, 0.999f, maxRaw) * tNeutral;
                        if (tClip > 1e-4f) {
                            float whiteRef = Math.max(maxRaw, gW);
                            rW = rW + (whiteRef - rW) * tClip;
                            gW = gW + (whiteRef - gW) * tClip;
                            bW = bW + (whiteRef - bW) * tClip;
                        }
                    }

                    // 3x3 Camera -> Linear sRGB CCM + post-RAW sensitivity boost
                    float postGain = meta.postRawGain;
                    float lr = Math.max(0f, ccm[0] * rW + ccm[1] * gW + ccm[2] * bW) * postGain;
                    float lg = Math.max(0f, ccm[3] * rW + ccm[4] * gW + ccm[5] * bW) * postGain;
                    float lb = Math.max(0f, ccm[6] * rW + ccm[7] * gW + ccm[8] * bW) * postGain;

                    if (meta.linearChromaBoost > 1.001f) {
                        float y0 = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb;
                        lr = Math.max(0f, y0 + (lr - y0) * meta.linearChromaBoost);
                        lg = Math.max(0f, y0 + (lg - y0) * meta.linearChromaBoost);
                        lb = Math.max(0f, y0 + (lb - y0) * meta.linearChromaBoost);
                    }

                    // HDR+ underexposed lift (gentler shadow floor)
                    if (expLift > 1.05f) {
                        float y = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb;
                        float gLift = expLift * (1.0f + 0.28f * (float) Math.exp(-y * 12.0));
                        lr *= gLift;
                        lg *= gLift;
                        lb *= gLift;
                    } else if (Math.abs(expLift - 1.0f) > 0.01f) {
                        lr *= expLift;
                        lg *= expLift;
                        lb *= expLift;
                    }

                    // Hybrid Filmic Naka-Rushton tone curve (35% per-channel + 65% luminance-preserving for saturated highlights)
                    if (shadowToe > 1e-5f) {
                        lr = Math.max(0f, lr - shadowToe) / (1f - shadowToe);
                        lg = Math.max(0f, lg - shadowToe) / (1f - shadowToe);
                        lb = Math.max(0f, lb - shadowToe) / (1f - shadowToe);
                    }
                    float whiteScale = (expLift > 1.05f) ? 1.04f : 1.10f;
                    float lumIn = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb;
                    float lumOut = filmicToneVal(lumIn, whiteScale);
                    float lumScale = (lumIn > 1e-6f) ? (lumOut / lumIn) : 0f;
                    lr = 0.65f * Math.min(1f, lr * lumScale) + 0.35f * filmicToneVal(lr, whiteScale);
                    lg = 0.65f * Math.min(1f, lg * lumScale) + 0.35f * filmicToneVal(lg, whiteScale);
                    lb = 0.65f * Math.min(1f, lb * lumScale) + 0.35f * filmicToneVal(lb, whiteScale);

                    // Exact IEC 61966-2-1 sRGB OETF + luma-gated adaptive perceptual vibrance
                    float sr = linearToSrgb(lr);
                    float sg = linearToSrgb(lg);
                    float sb = linearToSrgb(lb);
                    float mxS = Math.max(sr, Math.max(sg, sb));
                    float mnS = Math.min(sr, Math.min(sg, sb));
                    float satS = (mxS > 1e-4f) ? ((mxS - mnS) / mxS) : 0f;
                    float sLuma = 0.2126f * sr + 0.7152f * sg + 0.0722f * sb;
                    float darkGate = smoothstep(0.06f, 0.22f, sLuma);
                    float vib = 1.0f + 0.18f * darkGate * (1.0f - 0.65f * satS);
                    sr = Math.max(0f, Math.min(1f, sLuma + (sr - sLuma) * vib));
                    sg = Math.max(0f, Math.min(1f, sLuma + (sg - sLuma) * vib));
                    sb = Math.max(0f, Math.min(1f, sLuma + (sb - sLuma) * vib));

                    int ir = clampInt(Math.round(sr * 255f), 0, 255);
                    int ig = clampInt(Math.round(sg * 255f), 0, 255);
                    int ib = clampInt(Math.round(sb * 255f), 0, 255);
                    argb[outRow + ox] = 0xFF000000 | (ir << 16) | (ig << 8) | ib;
                }
            }
        });
        return argb;
    }

    public static Bitmap developToBitmapCpu(
            short[] bayer16,
            int rawW,
            int rawH,
            int roiX,
            int roiY,
            int roiW,
            int roiH,
            RawMetadata meta,
            int rotateDeg) {
        int normRot = ((rotateDeg % 360) + 360) % 360;
        boolean swap = (normRot == 90 || normRot == 270);
        int outW = swap ? roiH : roiW;
        int outH = swap ? roiW : roiH;
        int[] argb = developToArgbPixelsCpu(bayer16, rawW, rawH, roiX, roiY, roiW, roiH, meta, normRot);
        Bitmap bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        bmp.setPixels(argb, 0, outW, 0, 0, outW, outH);
        return bmp;
    }

    // --- Helper routines ---

    interface BandTask {
        void run(int yStart, int yEnd);
    }

    static void runParallelBands(int totalRows, BandTask task) {
        if (totalRows <= 64 || WORKER_THREADS <= 1) {
            task.run(0, totalRows);
            return;
        }
        runParallelChunks(totalRows, task);
    }

    static void runParallelItems(int totalItems, BandTask task) {
        if (totalItems <= 2 || WORKER_THREADS <= 1) {
            task.run(0, totalItems);
            return;
        }
        runParallelChunks(totalItems, task);
    }

    private static void runParallelChunks(int totalCount, BandTask task) {
        int bands = Math.min(WORKER_THREADS, totalCount);
        List<Callable<Void>> callables = new ArrayList<>(bands);
        for (int b = 0; b < bands; b++) {
            final int start = (b * totalCount) / bands;
            final int end = ((b + 1) * totalCount) / bands;
            if (start >= end) continue;
            callables.add(() -> {
                task.run(start, end);
                return null;
            });
        }
        try {
            List<Future<Void>> futures = MERGE_POOL.invokeAll(callables);
            for (Future<Void> f : futures) {
                f.get();
            }
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            task.run(0, totalCount);
        }
    }

    private static float readNormPixel(byte[] le16Data, int idx, float bl, float invRange) {
        int byteOff = idx * 2;
        int raw = (le16Data[byteOff] & 0xFF) | ((le16Data[byteOff + 1] & 0xFF) << 8);
        return Math.max(0f, (raw - bl) * invRange);
    }

    private static float readSignedNormPixel(byte[] le16Data, int idx, float bl, float invRange) {
        int byteOff = idx * 2;
        int raw = (le16Data[byteOff] & 0xFF) | ((le16Data[byteOff + 1] & 0xFF) << 8);
        return Math.max(-0.12f, Math.min(1f, (raw - bl) * invRange));
    }

    private static short floatToU16(float v) {
        int q = Math.round(Math.max(0f, Math.min(1f, v)) * 65535f);
        return (short) (q & 0xFFFF);
    }

    private static float readBayer16(short[] bayer16, int x, int y, int w, int h) {
        // Reflect by +-2 at borders to strictly preserve Bayer CFA color parity!
        int cx = (x < 0) ? (x + 2) : ((x >= w) ? (x - 2) : x);
        int cy = (y < 0) ? (y + 2) : ((y >= h) ? (y - 2) : y);
        cx = clampInt(cx, 0, w - 1);
        cy = clampInt(cy, 0, h - 1);
        return (bayer16[cy * w + cx] & 0xFFFF) * (1.0f / 65535.0f);
    }

    private static float averageBlack(float[] bl) {
        return 0.25f * (bl[0] + bl[1] + bl[2] + bl[3]);
    }

    private static float bilerp(float c00, float c10, float c01, float c11, float fx, float fy) {
        float top = c00 + (c10 - c00) * fx;
        float bot = c01 + (c11 - c01) * fx;
        return top + (bot - top) * fy;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Math.max(0f, Math.min(1f, (x - edge0) / (edge1 - edge0)));
        return t * t * (3f - 2f * t);
    }

    static float filmicToneVal(float x, float whiteScale) {
        if (x <= 0f) return 0f;
        double u = Math.pow(x * 1.38, 1.48);
        double v = (u / (u + 0.26)) * whiteScale;
        return (float) Math.max(0.0, Math.min(1.0, v));
    }

    private static float linearToSrgb(float c) {
        if (c <= 0f) return 0f;
        if (c >= 1f) return 1f;
        if (c <= 0.0031308f) return 12.92f * c;
        return (float) (1.055 * Math.pow(c, 1.0 / 2.4) - 0.055);
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static float[] lerpMat3(float[] a, float[] b, float t) {
        float[] out = new float[9];
        float u = 1f - t;
        for (int i = 0; i < 9; i++) {
            out[i] = u * a[i] + t * b[i];
        }
        return out;
    }

    private static float[] mulMat3(float[] a, float[] b) {
        float[] c = new float[9];
        for (int r = 0; r < 3; r++) {
            for (int k = 0; k < 3; k++) {
                float s = 0f;
                for (int i = 0; i < 3; i++) {
                    s += a[r * 3 + i] * b[i * 3 + k];
                }
                c[r * 3 + k] = s;
            }
        }
        return c;
    }

    private static float[] mulMat3DiagRight(float[] m, float[] d3) {
        float[] c = new float[9];
        for (int r = 0; r < 3; r++) {
            c[r * 3] = m[r * 3] * d3[0];
            c[r * 3 + 1] = m[r * 3 + 1] * d3[1];
            c[r * 3 + 2] = m[r * 3 + 2] * d3[2];
        }
        return c;
    }

    private static float[] mulMat3Vec3(float[] m, float[] v) {
        return new float[]{
                m[0] * v[0] + m[1] * v[1] + m[2] * v[2],
                m[3] * v[0] + m[4] * v[1] + m[5] * v[2],
                m[6] * v[0] + m[7] * v[1] + m[8] * v[2]
        };
    }

    private static float[] invertMat3(float[] m) {
        float a = m[0], b = m[1], c = m[2];
        float d = m[3], e = m[4], f = m[5];
        float g = m[6], h = m[7], i = m[8];
        float A = e * i - f * h;
        float B = -(d * i - f * g);
        float C = d * h - e * g;
        float det = a * A + b * B + c * C;
        if (Math.abs(det) < 1e-7f) return null;
        float invDet = 1.0f / det;
        return new float[]{
                A * invDet, -(b * i - c * h) * invDet, (b * f - c * e) * invDet,
                B * invDet, (a * i - c * g) * invDet, -(a * f - c * d) * invDet,
                C * invDet, -(a * h - b * g) * invDet, (a * e - b * d) * invDet
        };
    }

    private static float[] bradfordAdaptMatrix(float[] srcWhiteXyz, float[] dstWhiteXyz) {
        float[] srcLms = mulMat3Vec3(BRADFORD_XYZ_TO_LMS, srcWhiteXyz);
        float[] dstLms = mulMat3Vec3(BRADFORD_XYZ_TO_LMS, dstWhiteXyz);
        if (Math.abs(srcLms[0]) < 1e-5f || Math.abs(srcLms[1]) < 1e-5f || Math.abs(srcLms[2]) < 1e-5f) {
            return new float[]{1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};
        }
        float[] scale = {
                dstLms[0] / srcLms[0],
                dstLms[1] / srcLms[1],
                dstLms[2] / srcLms[2]
        };
        float[] scaled = mulMat3DiagRight(BRADFORD_LMS_TO_XYZ, scale);
        return mulMat3(scaled, BRADFORD_XYZ_TO_LMS);
    }

    private static float[] normalizeMatrixRows(float[] m) {
        for (int r = 0; r < 3; r++) {
            float sum = m[r * 3] + m[r * 3 + 1] + m[r * 3 + 2];
            if (Math.abs(sum) > 1e-4f) {
                float inv = 1.0f / sum;
                m[r * 3] *= inv;
                m[r * 3 + 1] *= inv;
                m[r * 3 + 2] *= inv;
            }
        }
        return m;
    }
}

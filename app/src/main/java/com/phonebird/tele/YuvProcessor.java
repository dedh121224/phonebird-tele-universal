package com.phonebird.tele;

import android.graphics.Bitmap;
import android.media.Image;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java computational YUV_420_888 pipeline and RAW+YUV hybrid fusion math:
 * - Fast ImageFormat.YUV_420_888 snapshot extraction (normalized to tight Y + interleaved UV)
 * - Coarse-to-fine global luma alignment (supports sharpness-best or preferred timestamp lock)
 * - Multi-frame CPU temporal merge + BT.601 full-range RGB conversion (GPU fallback & JVM test ref)
 * - Multi-band RAW + YUV blend (RAW crisp micro-detail & highlight headroom + OPPO YUV color & midtone)
 */
public final class YuvProcessor {
    private static final int COARSE_STEP = 8;

    private YuvProcessor() {}

    public static final class YuvFrameSnapshot {
        public final byte[] yPlane;
        public final byte[] uvPlane; // tightly packed interleaved [U, V, U, V, ...] at (width/2) * (height/2) * 2
        public final int width;
        public final int height;
        public final long timestampNs;
        public final long exposureTimeNs;
        public final int iso;
        public final int uPixelStride;
        public final int vPixelStride;
        public final int uRowStride;
        public final int vRowStride;
        public final int uByteLength;
        public final int vByteLength;

        public YuvFrameSnapshot(
                byte[] yPlane,
                byte[] uvPlane,
                int width,
                int height,
                long timestampNs,
                long exposureTimeNs,
                int iso) {
            this(yPlane, uvPlane, width, height, timestampNs, exposureTimeNs, iso, 0, 0, 0, 0, 0, 0);
        }

        public YuvFrameSnapshot(
                byte[] yPlane,
                byte[] uvPlane,
                int width,
                int height,
                long timestampNs,
                long exposureTimeNs,
                int iso,
                int uPixelStride,
                int vPixelStride,
                int uRowStride,
                int vRowStride,
                int uByteLength,
                int vByteLength) {
            this.yPlane = yPlane;
            this.uvPlane = uvPlane;
            this.width = width;
            this.height = height;
            this.timestampNs = timestampNs;
            this.exposureTimeNs = exposureTimeNs;
            this.iso = iso;
            this.uPixelStride = uPixelStride;
            this.vPixelStride = vPixelStride;
            this.uRowStride = uRowStride;
            this.vRowStride = vRowStride;
            this.uByteLength = uByteLength;
            this.vByteLength = vByteLength;
        }

        public static YuvFrameSnapshot fromImageFast(Image img, long exposureTimeNs, int iso, boolean closeImage) {
            try {
                int w = img.getWidth();
                int h = img.getHeight();
                long ts = img.getTimestamp();
                Image.Plane[] planes = img.getPlanes();
                if (planes == null || planes.length < 3) {
                    throw new IllegalStateException("YUV image has fewer than 3 planes");
                }

                // Plane 0: Y (luma)
                Image.Plane py = planes[0];
                ByteBuffer yBuf = py.getBuffer();
                yBuf.rewind();
                int yRowStride = py.getRowStride();
                int yPixStride = py.getPixelStride();
                byte[] yOut = new byte[w * h];
                if (yRowStride == w && yPixStride == 1 && yBuf.remaining() >= yOut.length) {
                    yBuf.get(yOut, 0, yOut.length);
                } else if (yPixStride == 1) {
                    int yLim = yBuf.limit();
                    for (int r = 0; r < h; r++) {
                        int rowPos = r * yRowStride;
                        if (rowPos >= yLim) break;
                        int copyLen = Math.min(w, yLim - rowPos);
                        yBuf.position(rowPos);
                        yBuf.get(yOut, r * w, copyLen);
                    }
                } else {
                    byte[] yAll = new byte[yBuf.remaining()];
                    yBuf.get(yAll);
                    for (int r = 0; r < h; r++) {
                        int srcRow = r * yRowStride;
                        int dstBase = r * w;
                        int safeCols = (srcRow < yAll.length)
                                ? Math.min(w, (yAll.length - srcRow + yPixStride - 1) / yPixStride)
                                : 0;
                        int sOff = srcRow;
                        for (int c = 0; c < safeCols; c++) {
                            yOut[dstBase + c] = yAll[sOff];
                            sOff += yPixStride;
                        }
                    }
                }

                // Planes 1 (U/Cb) and 2 (V/Cr) -> tight interleaved [U, V, ...] via single bulk JNI copy
                int uvW = Math.max(1, w / 2);
                int uvH = Math.max(1, h / 2);
                byte[] uvOut = new byte[uvW * uvH * 2];

                Image.Plane pu = planes[1];
                Image.Plane pv = planes[2];
                ByteBuffer uBuf = pu.getBuffer();
                ByteBuffer vBuf = pv.getBuffer();
                uBuf.rewind();
                vBuf.rewind();
                int uRowStride = pu.getRowStride();
                int uPixStride = pu.getPixelStride();
                int vRowStride = pv.getRowStride();
                int vPixStride = pv.getPixelStride();
                byte[] uAll = new byte[uBuf.remaining()];
                byte[] vAll = new byte[vBuf.remaining()];
                uBuf.get(uAll);
                vBuf.get(vAll);
                int uLen = uAll.length;
                int vLen = vAll.length;

                for (int r = 0; r < uvH; r++) {
                    int uRowOff = r * uRowStride;
                    int vRowOff = r * vRowStride;
                    int dstRow = r * uvW * 2;
                    int uSafe = (uRowOff < uLen) ? Math.min(uvW, (uLen - uRowOff + uPixStride - 1) / uPixStride) : 0;
                    int vSafe = (vRowOff < vLen) ? Math.min(uvW, (vLen - vRowOff + vPixStride - 1) / vPixStride) : 0;
                    int fastCols = Math.min(uSafe, vSafe);
                    int d = dstRow;
                    int uo = uRowOff;
                    int vo = vRowOff;
                    for (int c = 0; c < fastCols; c++) {
                        uvOut[d] = uAll[uo];
                        uvOut[d + 1] = vAll[vo];
                        d += 2;
                        uo += uPixStride;
                        vo += vPixStride;
                    }
                    for (int c = fastCols; c < uvW; c++) {
                        int uIdx = uRowOff + c * uPixStride;
                        int vIdx = vRowOff + c * vPixStride;
                        uvOut[dstRow + c * 2] = (uIdx >= 0 && uIdx < uLen) ? uAll[uIdx] : (byte) 128;
                        uvOut[dstRow + c * 2 + 1] = (vIdx >= 0 && vIdx < vLen) ? vAll[vIdx] : (byte) 128;
                    }
                }

                return new YuvFrameSnapshot(
                        yOut, uvOut, w, h, ts, exposureTimeNs, iso,
                        uPixStride, vPixStride, uRowStride, vRowStride, uLen, vLen);
            } finally {
                if (closeImage) {
                    img.close();
                }
            }
        }

        /**
         * Reads only the even-aligned center ROI (width/cropZoom x height/cropZoom) from an ultra-high-res
         * YUV_420_888 Image (e.g. 50MP/200MP MaxRes ISZ) so 1:1 unbinned crop fits in 12MP RAM with zero upscale.
         */
        public static YuvFrameSnapshot fromImageCenterCropFast(
                Image img,
                float cropZoom,
                long exposureTimeNs,
                int iso,
                boolean closeImage) {
            if (cropZoom <= 1.05f) {
                return fromImageFast(img, exposureTimeNs, iso, closeImage);
            }
            try {
                int srcW = img.getWidth();
                int srcH = img.getHeight();
                long ts = img.getTimestamp();
                Image.Plane[] planes = img.getPlanes();
                if (planes == null || planes.length < 3) {
                    throw new IllegalStateException("YUV image has fewer than 3 planes");
                }
                int roiW = Math.max(64, Math.min(srcW, Math.round(srcW / cropZoom) & ~1));
                int roiH = Math.max(64, Math.min(srcH, Math.round(srcH / cropZoom) & ~1));
                int roiX = Math.max(0, ((srcW - roiW) / 2) & ~1);
                int roiY = Math.max(0, ((srcH - roiH) / 2) & ~1);

                Image.Plane py = planes[0];
                ByteBuffer yBuf = py.getBuffer();
                int yRowStride = py.getRowStride();
                int yPixStride = py.getPixelStride();
                int yLimit = yBuf.limit();
                byte[] yOut = new byte[roiW * roiH];
                if (yPixStride == 1 && yBuf.hasArray() == false) {
                    byte[] rowTmp = new byte[roiW];
                    for (int r = 0; r < roiH; r++) {
                        int pos = (roiY + r) * yRowStride + roiX;
                        if (pos + roiW <= yLimit) {
                            yBuf.position(pos);
                            yBuf.get(rowTmp, 0, roiW);
                            System.arraycopy(rowTmp, 0, yOut, r * roiW, roiW);
                        }
                    }
                } else {
                    for (int r = 0; r < roiH; r++) {
                        int rowBase = (roiY + r) * yRowStride + roiX * yPixStride;
                        int dstBase = r * roiW;
                        for (int c = 0; c < roiW; c++) {
                            int idx = rowBase + c * yPixStride;
                            yOut[dstBase + c] = (idx >= 0 && idx < yLimit) ? yBuf.get(idx) : 0;
                        }
                    }
                }

                int uvW = Math.max(1, roiW / 2);
                int uvH = Math.max(1, roiH / 2);
                int uvRoiX = roiX / 2;
                int uvRoiY = roiY / 2;
                byte[] uvOut = new byte[uvW * uvH * 2];

                Image.Plane pu = planes[1];
                Image.Plane pv = planes[2];
                ByteBuffer uBuf = pu.getBuffer();
                ByteBuffer vBuf = pv.getBuffer();
                int uRowStride = pu.getRowStride();
                int uPixStride = pu.getPixelStride();
                int vRowStride = pv.getRowStride();
                int vPixStride = pv.getPixelStride();
                uBuf.rewind();
                vBuf.rewind();
                byte[] uAll = new byte[uBuf.remaining()];
                byte[] vAll = new byte[vBuf.remaining()];
                uBuf.get(uAll);
                vBuf.get(vAll);
                int uLen = uAll.length;
                int vLen = vAll.length;

                for (int r = 0; r < uvH; r++) {
                    int uRowBase = (uvRoiY + r) * uRowStride + uvRoiX * uPixStride;
                    int vRowBase = (uvRoiY + r) * vRowStride + uvRoiX * vPixStride;
                    int dstRow = r * uvW * 2;
                    for (int c = 0; c < uvW; c++) {
                        int uIdx = uRowBase + c * uPixStride;
                        int vIdx = vRowBase + c * vPixStride;
                        uvOut[dstRow + c * 2] = (uIdx >= 0 && uIdx < uLen) ? uAll[uIdx] : (byte) 128;
                        uvOut[dstRow + c * 2 + 1] = (vIdx >= 0 && vIdx < vLen) ? vAll[vIdx] : (byte) 128;
                    }
                }
                return new YuvFrameSnapshot(
                        yOut, uvOut, roiW, roiH, ts, exposureTimeNs, iso,
                        uPixStride, vPixStride, uRowStride, vRowStride, uLen, vLen);
            } finally {
                if (closeImage) {
                    img.close();
                }
            }
        }
    }

    /**
     * Compact 12x12 BT.601 color signature captured from the native live preview surface
     * right at shutter trigger, used to verify YUV_420_888 Cb/Cr plane polarity.
     */
    public static final class PreviewColorRef {
        public static final int GRID = 12;
        public final float[] y;
        public final float[] cb;
        public final float[] cr;

        public PreviewColorRef(float[] y, float[] cb, float[] cr) {
            this.y = y;
            this.cb = cb;
            this.cr = cr;
        }

        public static PreviewColorRef fromRgbaBuffer(ByteBuffer rgbaBuf, int width, int height) {
            if (rgbaBuf == null || width <= 0 || height <= 0) return null;
            int needed = width * height * 4;
            ByteBuffer dup = rgbaBuf.duplicate();
            dup.position(0);
            if (dup.remaining() < needed) return null;
            byte[] bytes = new byte[needed];
            dup.get(bytes);
            return fromRgbaBytes(bytes, width, height);
        }

        public static PreviewColorRef fromRgbaBytes(byte[] rgba, int width, int height) {
            if (rgba == null || width <= 0 || height <= 0 || rgba.length < width * height * 4) {
                return null;
            }
            int cells = GRID * GRID;
            float[] yOut = new float[cells];
            float[] cbOut = new float[cells];
            float[] crOut = new float[cells];
            for (int gy = 0; gy < GRID; gy++) {
                int y0 = (gy * height) / GRID;
                int y1 = Math.max(y0 + 1, Math.min(height, ((gy + 1) * height) / GRID));
                for (int gx = 0; gx < GRID; gx++) {
                    int x0 = (gx * width) / GRID;
                    int x1 = Math.max(x0 + 1, Math.min(width, ((gx + 1) * width) / GRID));
                    double sumY = 0.0;
                    double sumCb = 0.0;
                    double sumCr = 0.0;
                    int cnt = 0;
                    for (int py = y0; py < y1; py++) {
                        int rowOff = py * width * 4;
                        for (int px = x0; px < x1; px++) {
                            int idx = rowOff + px * 4;
                            float r = (rgba[idx] & 0xFF) / 255.0f;
                            float g = (rgba[idx + 1] & 0xFF) / 255.0f;
                            float b = (rgba[idx + 2] & 0xFF) / 255.0f;
                            sumY += 0.299f * r + 0.587f * g + 0.114f * b;
                            sumCb += -0.168736f * r - 0.331264f * g + 0.5f * b;
                            sumCr += 0.5f * r - 0.418688f * g - 0.081312f * b;
                            cnt++;
                        }
                    }
                    int cell = gy * GRID + gx;
                    float inv = 1.0f / Math.max(1, cnt);
                    yOut[cell] = (float) sumY * inv;
                    cbOut[cell] = (float) sumCb * inv;
                    crOut[cell] = (float) sumCr * inv;
                }
            }
            return new PreviewColorRef(yOut, cbOut, crOut);
        }
    }

    public static final class UvSwapCheck {
        public final int decision; // +1 normal, -1 swapped, 0 inconclusive
        public final float lumaCorr;
        public final float swapAxisCos;
        public final float rmsPreviewAxis;
        public final float rmsYuvAxis;
        public final float errNormal;
        public final float errSwapped;

        public UvSwapCheck(
                int decision,
                float lumaCorr,
                float swapAxisCos,
                float rmsPreviewAxis,
                float rmsYuvAxis,
                float errNormal,
                float errSwapped) {
            this.decision = decision;
            this.lumaCorr = lumaCorr;
            this.swapAxisCos = swapAxisCos;
            this.rmsPreviewAxis = rmsPreviewAxis;
            this.rmsYuvAxis = rmsYuvAxis;
            this.errNormal = errNormal;
            this.errSwapped = errSwapped;
        }
    }

    public static final class UvSwapFixResult {
        public final int totalFrames;
        public final int swappedFrames;
        public final int confirmedSwapped;
        public final int confirmedNormal;
        public final float sampleCos;
        public final float sampleLumaCorr;

        public UvSwapFixResult(
                int totalFrames,
                int swappedFrames,
                int confirmedSwapped,
                int confirmedNormal,
                float sampleCos,
                float sampleLumaCorr) {
            this.totalFrames = totalFrames;
            this.swappedFrames = swappedFrames;
            this.confirmedSwapped = confirmedSwapped;
            this.confirmedNormal = confirmedNormal;
            this.sampleCos = sampleCos;
            this.sampleLumaCorr = sampleLumaCorr;
        }

        public String toDiagToken() {
            if (swappedFrames > 0) {
                return String.format(Locale.US, "uvFix=%d/%d(cos=%.2f)", swappedFrames, totalFrames, sampleCos);
            }
            if (confirmedNormal > 0) {
                return String.format(Locale.US, "uvOk(cos=%.2f)", sampleCos);
            }
            return "uvSkip";
        }
    }

    /**
     * Selects reference frame (nearest to preferredRefTimestampNs if > 0, else sharpest center)
     * and computes full-resolution integer (dx, dy) coarse global alignment per frame.
     * Returns int[1 + 2 * n]: [refIdx, dx0, dy0, dx1, dy1, ...].
     */
    public static int[] estimateCoarseGlobalAlignment(List<YuvFrameSnapshot> frames, long preferredRefTimestampNs) {
        int n = (frames != null) ? frames.size() : 0;
        if (n <= 0) return new int[]{0};
        int[] out = new int[1 + n * 2];
        if (n == 1) {
            out[0] = 0;
            return out;
        }

        int refIdx = 0;
        if (preferredRefTimestampNs > 0L) {
            long bestDiff = Long.MAX_VALUE;
            for (int i = 0; i < n; i++) {
                long ts = frames.get(i).timestampNs;
                long diff = Math.abs(ts - preferredRefTimestampNs);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    refIdx = i;
                }
            }
        } else {
            // Exclude deep-short HDR anchor frames (<65% max exposure product) from becoming reference frame
            double maxProd = 0.0;
            for (int i = 0; i < n; i++) {
                YuvFrameSnapshot f = frames.get(i);
                double prod = Math.max(1.0, (double) Math.max(1000L, f.exposureTimeNs) * Math.max(50, f.iso));
                if (prod > maxProd) maxProd = prod;
            }
            double bestSharp = -1.0;
            for (int i = 0; i < n; i++) {
                YuvFrameSnapshot f = frames.get(i);
                double prod = Math.max(1.0, (double) Math.max(1000L, f.exposureTimeNs) * Math.max(50, f.iso));
                if (maxProd > 0.0 && prod < maxProd * 0.65) continue;
                double s = computeCenterSharpness(f);
                if (s > bestSharp) {
                    bestSharp = s;
                    refIdx = i;
                }
            }
        }
        out[0] = refIdx;

        YuvFrameSnapshot ref = frames.get(refIdx);
        int w = ref.width;
        int h = ref.height;
        int dsW = Math.max(8, w / COARSE_STEP);
        int dsH = Math.max(8, h / COARSE_STEP);

        float[] refDs = downsampleLuma(ref, dsW, dsH);
        int mx0 = Math.max(1, dsW / 6);
        int mx1 = Math.max(mx0 + 2, dsW - mx0);
        int my0 = Math.max(1, dsH / 6);
        int my1 = Math.max(my0 + 2, dsH - my0);
        int maxRange = Math.min(8, Math.max(2, Math.min(dsW, dsH) / 8));

        final int chosenRefIdx = refIdx;
        final double refProd = Math.max(1.0, (double) Math.max(1000L, ref.exposureTimeNs) * Math.max(50, ref.iso));
        RawProcessor.runParallelItems(n, (kStart, kEnd) -> {
            for (int k = kStart; k < kEnd; k++) {
                if (k == chosenRefIdx) continue;
                YuvFrameSnapshot fk = frames.get(k);
                float alignScale = 1.0f;
                if (ref.exposureTimeNs > 0L && ref.iso > 0 && fk.exposureTimeNs > 0L && fk.iso > 0) {
                    double prodK = (double) fk.exposureTimeNs * fk.iso;
                    double ratio = refProd / Math.max(1.0, prodK);
                    if (ratio > 1.35) {
                        alignScale = (float) Math.min(4.0, ratio);
                    }
                }
                float[] altDs = downsampleLuma(fk, dsW, dsH);
                if (alignScale > 1.01f) {
                    for (int i = 0; i < altDs.length; i++) {
                        altDs[i] = Math.min(1.0f, altDs[i] * alignScale);
                    }
                }
                int bestDsDx = 0;
                int bestDsDy = 0;
                double bestSad = Double.MAX_VALUE;
                for (int dy = -maxRange; dy <= maxRange; dy++) {
                    for (int dx = -maxRange; dx <= maxRange; dx++) {
                        double sad = 0.0;
                        int cnt = 0;
                        for (int y = my0; y < my1; y++) {
                            int ay = y + dy;
                            if (ay < 0 || ay >= dsH) continue;
                            int refRow = y * dsW;
                            int altRow = ay * dsW;
                            for (int x = mx0; x < mx1; x++) {
                                int ax = x + dx;
                                if (ax < 0 || ax >= dsW) continue;
                                float refV = refDs[refRow + x];
                                if (alignScale > 1.01f && refV > 0.92f) continue;
                                sad += Math.abs(refV - altDs[altRow + ax]);
                                cnt++;
                            }
                        }
                        if (cnt >= (alignScale > 1.01f ? 8 : 16)) {
                            double mean = sad / cnt;
                            if (mean < bestSad) {
                                bestSad = mean;
                                bestDsDx = dx;
                                bestDsDy = dy;
                            }
                        }
                    }
                }

                // Full-resolution refinement around coarse shift
                int baseDx = bestDsDx * COARSE_STEP;
                int baseDy = bestDsDy * COARSE_STEP;
                int[] refined = refineFullResShift(ref, fk, baseDx, baseDy, alignScale);
                out[1 + k * 2] = refined[0];
                out[1 + k * 2 + 1] = refined[1];
            }
        });
        return out;
    }

    public static double computeCenterSharpness(YuvFrameSnapshot f) {
        int w = f.width;
        int h = f.height;
        byte[] y = f.yPlane;
        int x0 = Math.max(4, w / 4);
        int x1 = Math.min(w - 4, (w * 3) / 4);
        int y0 = Math.max(4, h / 4);
        int y1 = Math.min(h - 4, (h * 3) / 4);
        int stepX = Math.max(4, (x1 - x0) / 48);
        int stepY = Math.max(4, (y1 - y0) / 48);
        double energy = 0.0;
        int cnt = 0;
        for (int py = y0; py < y1; py += stepY) {
            int row = py * w;
            for (int px = x0; px < x1; px += stepX) {
                int c = y[row + px] & 0xFF;
                int rx = y[row + px + 2] & 0xFF;
                int dy = y[row + w * 2 + px] & 0xFF;
                int dx = c - rx;
                int dyy = c - dy;
                energy += dx * dx + dyy * dyy;
                cnt++;
            }
        }
        return cnt > 0 ? (energy / cnt) : 0.0;
    }

    private static float[] downsampleLuma(YuvFrameSnapshot f, int dsW, int dsH) {
        float[] ds = new float[dsW * dsH];
        int w = f.width;
        int h = f.height;
        byte[] y = f.yPlane;
        for (int dy = 0; dy < dsH; dy++) {
            int sy0 = Math.min(h - 1, dy * COARSE_STEP);
            int sy1 = Math.min(h - 1, sy0 + COARSE_STEP / 2);
            for (int dx = 0; dx < dsW; dx++) {
                int sx0 = Math.min(w - 1, dx * COARSE_STEP);
                int sx1 = Math.min(w - 1, sx0 + COARSE_STEP / 2);
                int sum = (y[sy0 * w + sx0] & 0xFF)
                        + (y[sy0 * w + sx1] & 0xFF)
                        + (y[sy1 * w + sx0] & 0xFF)
                        + (y[sy1 * w + sx1] & 0xFF);
                ds[dy * dsW + dx] = sum * (0.25f / 255.0f);
            }
        }
        return ds;
    }

    private static int[] refineFullResShift(YuvFrameSnapshot ref, YuvFrameSnapshot alt, int baseDx, int baseDy, float altScale) {
        int w = ref.width;
        int h = ref.height;
        int x0 = Math.max(16, w / 6);
        int x1 = Math.min(w - 16, (w * 5) / 6);
        int y0 = Math.max(16, h / 6);
        int y1 = Math.min(h - 16, (h * 5) / 6);
        int step = Math.max(4, Math.min(x1 - x0, y1 - y0) / 36);

        int bestDx = baseDx;
        int bestDy = baseDy;
        double bestSad = evalFullSad(ref.yPlane, alt.yPlane, w, h, x0, y0, x1, y1, step, baseDx, baseDy, altScale);

        for (int passRadius : new int[]{6, 2}) {
            int stepShift = (passRadius == 6) ? 2 : 1;
            int cx = bestDx;
            int cy = bestDy;
            for (int dy = -passRadius; dy <= passRadius; dy += stepShift) {
                for (int dx = -passRadius; dx <= passRadius; dx += stepShift) {
                    if (dx == 0 && dy == 0) continue;
                    double s = evalFullSad(ref.yPlane, alt.yPlane, w, h, x0, y0, x1, y1, step, cx + dx, cy + dy, altScale);
                    if (s < bestSad) {
                        bestSad = s;
                        bestDx = cx + dx;
                        bestDy = cy + dy;
                    }
                }
            }
        }
        return new int[]{bestDx, bestDy};
    }

    private static double evalFullSad(
            byte[] refY, byte[] altY, int w, int h,
            int x0, int y0, int x1, int y1, int step, int dx, int dy, float altScale) {
        long sad = 0L;
        int cnt = 0;
        boolean scaleAlt = altScale > 1.01f;
        for (int y = y0; y < y1; y += step) {
            int ay = y + dy;
            if (ay < 0 || ay >= h) continue;
            int rRow = y * w;
            int aRow = ay * w;
            for (int x = x0; x < x1; x += step) {
                int ax = x + dx;
                if (ax < 0 || ax >= w) continue;
                int rv = refY[rRow + x] & 0xFF;
                if (scaleAlt && rv > 235) continue;
                int av = altY[aRow + ax] & 0xFF;
                if (scaleAlt) {
                    av = Math.min(255, Math.round(av * altScale));
                }
                sad += Math.abs(rv - av);
                cnt++;
            }
        }
        return cnt >= (scaleAlt ? 8 : 16) ? (sad / (double) cnt) : Double.MAX_VALUE;
    }

    public static Bitmap mergeAndDevelopYuvCpu(
            List<YuvFrameSnapshot> frames,
            float expLiftEv,
            int rotateDeg,
            long preferredRefTimestampNs) {
        if (frames == null || frames.isEmpty()) return null;
        YuvFrameSnapshot first = frames.get(0);
        int w = first.width;
        int h = first.height;
        int normRot = ((rotateDeg % 360) + 360) % 360;
        boolean swapDims = (normRot == 90 || normRot == 270);
        int outW = swapDims ? h : w;
        int outH = swapDims ? w : h;
        int[] argb = mergeAndDevelopYuvPixelsCpu(frames, expLiftEv, normRot, preferredRefTimestampNs);
        Bitmap bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        bmp.setPixels(argb, 0, outW, 0, 0, outW, outH);
        return bmp;
    }

    /**
     * Pure-Java YUV multi-frame alignment + temporal ghost-rejecting merge + full-range BT.601 RGB + rotation.
     */
    public static int[] mergeAndDevelopYuvPixelsCpu(
            List<YuvFrameSnapshot> frames,
            float expLiftEv,
            int rotateDeg,
            long preferredRefTimestampNs) {
        YuvFrameSnapshot first = frames.get(0);
        int w = first.width;
        int h = first.height;
        int uvW = Math.max(1, w / 2);
        int uvH = Math.max(1, h / 2);
        int n = frames.size();

        int[] align = estimateCoarseGlobalAlignment(frames, preferredRefTimestampNs);
        int refIdx = align[0];
        YuvFrameSnapshot ref = frames.get(refIdx);

        float[] mergedY = new float[w * h];
        float[] mergedU = new float[uvW * uvH];
        float[] mergedV = new float[uvW * uvH];

        if (n == 1) {
            for (int i = 0; i < w * h; i++) {
                mergedY[i] = (ref.yPlane[i] & 0xFF) / 255.0f;
            }
            for (int i = 0; i < uvW * uvH; i++) {
                mergedU[i] = (ref.uvPlane[i * 2] & 0xFF) / 255.0f;
                mergedV[i] = (ref.uvPlane[i * 2 + 1] & 0xFF) / 255.0f;
            }
        } else {
            double refProd = Math.max(1.0, (double) Math.max(1000L, ref.exposureTimeNs) * Math.max(50, ref.iso));
            float[] expScale = new float[n];
            for (int k = 0; k < n; k++) {
                YuvFrameSnapshot fk = frames.get(k);
                if (ref.exposureTimeNs > 0L && ref.iso > 0 && fk.exposureTimeNs > 0L && fk.iso > 0) {
                    double prodK = (double) fk.exposureTimeNs * fk.iso;
                    expScale[k] = (float) Math.max(0.25, Math.min(8.0, refProd / prodK));
                } else {
                    expScale[k] = 1.0f;
                }
            }

            final float yNoiseTerm = 3.0f * (0.028f * 0.028f);
            final float uvNoiseTerm = 3.0f * (0.024f * 0.024f);
            for (int y = 0; y < h; y++) {
                int rOff = y * w;
                int ym1 = Math.max(0, y - 1) * w;
                int yp1 = Math.min(h - 1, y + 1) * w;
                for (int x = 0; x < w; x++) {
                    float ry = (ref.yPlane[rOff + x] & 0xFF) / 255.0f;
                    float rL = (ref.yPlane[rOff + Math.max(0, x - 1)] & 0xFF) / 255.0f;
                    float rR = (ref.yPlane[rOff + Math.min(w - 1, x + 1)] & 0xFF) / 255.0f;
                    float rU = (ref.yPlane[ym1 + x] & 0xFF) / 255.0f;
                    float rD = (ref.yPlane[yp1 + x] & 0xFF) / 255.0f;
                    float sumY = ry;
                    float sumW = 1.0f;
                    float shortHlY = 0f;
                    float shortHlW = 0f;
                    for (int k = 0; k < n; k++) {
                        if (k == refIdx) continue;
                        int ax = x + align[1 + k * 2];
                        int ay = y + align[1 + k * 2 + 1];
                        if (ax < 0 || ax >= w || ay < 0 || ay >= h) continue;
                        byte[] aPlane = frames.get(k).yPlane;
                        float altRawY = (aPlane[ay * w + ax] & 0xFF) / 255.0f;
                        float sc = expScale[k];
                        if (sc > 1.45f) {
                            if (ry > 0.76f && altRawY > 0.12f) {
                                float linAlt = (float) Math.pow(Math.max(1e-5, altRawY), 2.2) * sc;
                                float compLin = (linAlt <= 0.65f)
                                        ? linAlt
                                        : (0.65f + 0.35f * ((linAlt - 0.65f) / ((linAlt - 0.65f) + 0.50f)));
                                shortHlY += (float) Math.pow(Math.max(0f, Math.min(1f, compLin)), 1.0 / 2.2);
                                shortHlW += 1.0f;
                            }
                            continue;
                        }
                        int aRow = ay * w;
                        int aYm1 = Math.max(0, ay - 1) * w;
                        int aYp1 = Math.min(h - 1, ay + 1) * w;
                        float aL = (aPlane[aRow + Math.max(0, ax - 1)] & 0xFF) / 255.0f;
                        float aR = (aPlane[aRow + Math.min(w - 1, ax + 1)] & 0xFF) / 255.0f;
                        float aU = (aPlane[aYm1 + ax] & 0xFF) / 255.0f;
                        float aD = (aPlane[aYp1 + ax] & 0xFF) / 255.0f;
                        float altY = altRawY;
                        if (Math.abs(sc - 1.0f) > 0.12f) {
                            altY = clamp01((float) Math.pow(Math.pow(Math.max(1e-5, altRawY), 2.2) * sc, 1.0 / 2.2));
                            aL = clamp01((float) Math.pow(Math.pow(Math.max(1e-5, aL), 2.2) * sc, 1.0 / 2.2));
                            aR = clamp01((float) Math.pow(Math.pow(Math.max(1e-5, aR), 2.2) * sc, 1.0 / 2.2));
                            aU = clamp01((float) Math.pow(Math.pow(Math.max(1e-5, aU), 2.2) * sc, 1.0 / 2.2));
                            aD = clamp01((float) Math.pow(Math.pow(Math.max(1e-5, aD), 2.2) * sc, 1.0 / 2.2));
                        }
                        float dC = Math.abs(altY - ry);
                        float patchSad = (2.0f * dC + Math.abs(aL - rL) + Math.abs(aR - rR)
                                + Math.abs(aU - rU) + Math.abs(aD - rD)) / 6.0f;
                        float effDiff2 = 0.45f * (dC * dC) + 0.55f * (patchSad * patchSad);
                        float wi = yNoiseTerm / (effDiff2 + yNoiseTerm);
                        sumY += wi * altY;
                        sumW += wi;
                    }
                    float baseMerged = sumY / sumW;
                    if (shortHlW > 0f) {
                        float hlMask = smoothstep(0.76f, 0.94f, ry);
                        mergedY[rOff + x] = lerp(baseMerged, shortHlY / shortHlW, hlMask * 0.90f);
                    } else {
                        mergedY[rOff + x] = baseMerged;
                    }
                }
            }

            for (int y = 0; y < uvH; y++) {
                int rOff = y * uvW;
                for (int x = 0; x < uvW; x++) {
                    float ru = (ref.uvPlane[(rOff + x) * 2] & 0xFF) / 255.0f;
                    float rv = (ref.uvPlane[(rOff + x) * 2 + 1] & 0xFF) / 255.0f;
                    int yPix = Math.min(h - 1, y * 2) * w + Math.min(w - 1, x * 2);
                    float refYAtUv = (ref.yPlane[yPix] & 0xFF) / 255.0f;
                    float sumU = ru;
                    float sumV = rv;
                    float sumW = 1.0f;
                    float shortU = 0f, shortV = 0f, shortUvW = 0f;
                    for (int k = 0; k < n; k++) {
                        if (k == refIdx) continue;
                        int ax = x + Math.round(align[1 + k * 2] * 0.5f);
                        int ay = y + Math.round(align[1 + k * 2 + 1] * 0.5f);
                        if (ax < 0 || ax >= uvW || ay < 0 || ay >= uvH) continue;
                        int aIdx = (ay * uvW + ax) * 2;
                        float au = (frames.get(k).uvPlane[aIdx] & 0xFF) / 255.0f;
                        float av = (frames.get(k).uvPlane[aIdx + 1] & 0xFF) / 255.0f;
                        if (expScale[k] > 1.45f) {
                            if (refYAtUv > 0.78f) {
                                shortU += au;
                                shortV += av;
                                shortUvW += 1.0f;
                            }
                            continue;
                        }
                        float du = au - ru;
                        float dv = av - rv;
                        float d2 = du * du + dv * dv;
                        float wi = uvNoiseTerm / (d2 + uvNoiseTerm);
                        sumU += wi * au;
                        sumV += wi * av;
                        sumW += wi;
                    }
                    float mU = sumU / sumW;
                    float mV = sumV / sumW;
                    if (shortUvW > 0f) {
                        float hlMask = smoothstep(0.78f, 0.94f, refYAtUv);
                        mU = lerp(mU, shortU / shortUvW, hlMask * 0.85f);
                        mV = lerp(mV, shortV / shortUvW, hlMask * 0.85f);
                    }
                    mergedU[rOff + x] = mU;
                    mergedV[rOff + x] = mV;
                }
            }
        }

        int normRot = ((rotateDeg % 360) + 360) % 360;
        boolean swapDims = (normRot == 90 || normRot == 270);
        int outW = swapDims ? h : w;
        int outH = swapDims ? w : h;
        int[] outArgb = new int[outW * outH];
        float lift = (expLiftEv > 0.01f) ? (float) Math.pow(2.0, expLiftEv) : 1.0f;

        for (int oy = 0; oy < outH; oy++) {
            for (int ox = 0; ox < outW; ox++) {
                int sx, sy;
                switch (normRot) {
                    case 90:
                        sx = oy;
                        sy = h - 1 - ox;
                        break;
                    case 180:
                        sx = w - 1 - ox;
                        sy = h - 1 - oy;
                        break;
                    case 270:
                        sx = w - 1 - oy;
                        sy = ox;
                        break;
                    case 0:
                    default:
                        sx = ox;
                        sy = oy;
                        break;
                }
                float yVal = mergedY[sy * w + sx];
                int cx = Math.min(uvW - 1, sx / 2);
                int cy = Math.min(uvH - 1, sy / 2);
                int cIdx = cy * uvW + cx;
                float cb = mergedU[cIdx] - 0.5f;
                float cr = mergedV[cIdx] - 0.5f;

                float r = clamp01(yVal + 1.402f * cr);
                float g = clamp01(yVal - 0.344136f * cb - 0.714136f * cr);
                float b = clamp01(yVal + 1.772f * cb);

                if (lift > 1.005f) {
                    float rL = srgbToLinear(r);
                    float gL = srgbToLinear(g);
                    float bL = srgbToLinear(b);
                    float lum = 0.2126f * rL + 0.7152f * gL + 0.0722f * bL;
                    if (lum > 1e-5f) {
                        float shadowBoost = 1.0f + 0.25f * Math.min(1.0f, lift - 1.0f) * (float) Math.exp(-lum * 8.0);
                        float lifted = lum * lift * shadowBoost;
                        float lumOut = (lifted <= 0.65f)
                                ? lifted
                                : (0.65f + 0.35f * ((lifted - 0.65f) / ((lifted - 0.65f) + 0.35f)));
                        float scale = lumOut / lum;
                        r = linearToSrgb(clamp01(rL * scale));
                        g = linearToSrgb(clamp01(gL * scale));
                        b = linearToSrgb(clamp01(bL * scale));
                    }
                }

                int ri = Math.max(0, Math.min(255, Math.round(r * 255.0f)));
                int gi = Math.max(0, Math.min(255, Math.round(g * 255.0f)));
                int bi = Math.max(0, Math.min(255, Math.round(b * 255.0f)));
                outArgb[oy * outW + ox] = 0xFF000000 | (ri << 16) | (gi << 8) | bi;
            }
        }
        return outArgb;
    }

    /**
     * Multi-band RAW + YUV blend for a single pixel:
     * - Midtones favor OPPO YUV calibrated color & tonal base;
     * - Highlights smoothly shift toward 10-bit RAW to recover clipped sky/highlights;
     * - Micro-detail blends 75% crisp RAW detail + 25% YUV detail.
     */
    public static int blendRawAndYuvPixel(
            int rawArgb,
            int yuvArgb,
            float rawLocalBaseY,
            float yuvLocalBaseY) {
        float rr = ((rawArgb >> 16) & 0xFF) / 255.0f;
        float rg = ((rawArgb >> 8) & 0xFF) / 255.0f;
        float rb = (rawArgb & 0xFF) / 255.0f;

        float yr = ((yuvArgb >> 16) & 0xFF) / 255.0f;
        float yg = ((yuvArgb >> 8) & 0xFF) / 255.0f;
        float yb = (yuvArgb & 0xFF) / 255.0f;

        float yRaw = 0.299f * rr + 0.587f * rg + 0.114f * rb;
        float cbRaw = -0.168736f * rr - 0.331264f * rg + 0.5f * rb;
        float crRaw = 0.5f * rr - 0.418688f * rg - 0.081312f * rb;

        float yYuv = 0.299f * yr + 0.587f * yg + 0.114f * yb;
        float cbYuv = -0.168736f * yr - 0.331264f * yg + 0.5f * yb;
        float crYuv = 0.5f * yr - 0.418688f * yg - 0.081312f * yb;

        float hlMask = smoothstep(0.76f, 0.95f, yYuv);
        float baseRawW = lerp(0.42f, 0.92f, hlMask);
        float baseY = lerp(yuvLocalBaseY, rawLocalBaseY, baseRawW);

        float detailRaw = yRaw - rawLocalBaseY;
        float detailYuv = yYuv - yuvLocalBaseY;
        float yOut = clamp01(baseY + lerp(detailRaw, detailYuv, 0.25f));

        float chromaRawW = lerp(0.35f, 0.85f, hlMask);
        float cbOut = lerp(cbYuv, cbRaw, chromaRawW);
        float crOut = lerp(crYuv, crRaw, chromaRawW);

        float or = clamp01(yOut + 1.402f * crOut);
        float og = clamp01(yOut - 0.344136f * cbOut - 0.714136f * crOut);
        float ob = clamp01(yOut + 1.772f * cbOut);

        int ri = Math.max(0, Math.min(255, Math.round(or * 255.0f)));
        int gi = Math.max(0, Math.min(255, Math.round(og * 255.0f)));
        int bi = Math.max(0, Math.min(255, Math.round(ob * 255.0f)));
        return 0xFF000000 | (ri << 16) | (gi << 8) | bi;
    }

    public static Bitmap blendRawAndYuvCpu(Bitmap rawBmp, Bitmap yuvBmp) {
        if (rawBmp == null || yuvBmp == null) return null;
        int w = rawBmp.getWidth();
        int h = rawBmp.getHeight();
        if (w <= 0 || h <= 0 || w != yuvBmp.getWidth() || h != yuvBmp.getHeight()) return null;

        int[] rawPx = new int[w * h];
        int[] yuvPx = new int[w * h];
        rawBmp.getPixels(rawPx, 0, w, 0, 0, w, h);
        yuvBmp.getPixels(yuvPx, 0, w, 0, 0, w, h);

        float[] rawY = extractLuma(rawPx);
        float[] yuvY = extractLuma(yuvPx);
        float[] rawBase = boxBlur5Sep(rawY, w, h);
        float[] yuvBase = boxBlur5Sep(yuvY, w, h);

        int[] outPx = new int[w * h];
        for (int i = 0; i < outPx.length; i++) {
            outPx[i] = blendRawAndYuvPixel(rawPx[i], yuvPx[i], rawBase[i], yuvBase[i]);
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(outPx, 0, w, 0, 0, w, h);
        return out;
    }

    private static float[] extractLuma(int[] argb) {
        float[] y = new float[argb.length];
        for (int i = 0; i < argb.length; i++) {
            int p = argb[i];
            float r = ((p >> 16) & 0xFF) / 255.0f;
            float g = ((p >> 8) & 0xFF) / 255.0f;
            float b = (p & 0xFF) / 255.0f;
            y[i] = 0.299f * r + 0.587f * g + 0.114f * b;
        }
        return y;
    }

    private static float[] boxBlur5Sep(float[] src, int w, int h) {
        float[] tmp = new float[w * h];
        float[] dst = new float[w * h];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                float acc = 0f;
                for (int dx = -2; dx <= 2; dx++) {
                    int nx = Math.max(0, Math.min(w - 1, x + dx));
                    acc += src[row + nx];
                }
                tmp[row + x] = acc * 0.2f;
            }
        }
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                float acc = 0f;
                for (int dy = -2; dy <= 2; dy++) {
                    int ny = Math.max(0, Math.min(h - 1, y + dy));
                    acc += tmp[ny * w + x];
                }
                dst[row + x] = acc * 0.2f;
            }
        }
        return dst;
    }

    private static float srgbToLinear(float c) {
        return (c <= 0.04045f) ? (c / 12.92f) : (float) Math.pow((c + 0.055f) / 1.055f, 2.4);
    }

    private static float linearToSrgb(float c) {
        if (c <= 0.0031308f) return c * 12.92f;
        return 1.055f * (float) Math.pow(c, 1.0 / 2.4) - 0.055f;
    }

    private static float smoothstep(float e0, float e1, float x) {
        float t = clamp01((x - e0) / Math.max(1e-6f, e1 - e0));
        return t * t * (3.0f - 2.0f * t);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    public static void swapUvPlaneInPlace(YuvFrameSnapshot snap) {
        if (snap == null || snap.uvPlane == null) return;
        byte[] uv = snap.uvPlane;
        for (int i = 0; i + 1 < uv.length; i += 2) {
            byte tmp = uv[i];
            uv[i] = uv[i + 1];
            uv[i + 1] = tmp;
        }
    }

    public static UvSwapCheck evaluateUvSwapAgainstPreview(YuvFrameSnapshot snap, PreviewColorRef previewRef) {
        if (snap == null || previewRef == null || snap.yPlane == null || snap.uvPlane == null
                || snap.width < 2 || snap.height < 2) {
            return new UvSwapCheck(0, 0f, 0f, 0f, 0f, 0f, 0f);
        }
        int g = PreviewColorRef.GRID;
        int cells = g * g;
        if (previewRef.y == null || previewRef.cb == null || previewRef.cr == null
                || previewRef.y.length < cells || previewRef.cb.length < cells || previewRef.cr.length < cells) {
            return new UvSwapCheck(0, 0f, 0f, 0f, 0f, 0f, 0f);
        }

        int w = snap.width;
        int h = snap.height;
        int uvW = Math.max(1, w / 2);
        float[] yYuv = new float[cells];
        float[] cbYuv = new float[cells];
        float[] crYuv = new float[cells];
        for (int gy = 0; gy < g; gy++) {
            int y0 = (gy * h) / g;
            int y1 = Math.max(y0 + 1, Math.min(h, ((gy + 1) * h) / g));
            for (int gx = 0; gx < g; gx++) {
                int x0 = (gx * w) / g;
                int x1 = Math.max(x0 + 1, Math.min(w, ((gx + 1) * w) / g));
                double sumY = 0.0;
                double sumCb = 0.0;
                double sumCr = 0.0;
                int cnt = 0;
                for (int iy = 0; iy < 4; iy++) {
                    int sy = Math.min(h - 1, y0 + ((iy * 2 + 1) * (y1 - y0)) / 8);
                    int yRow = sy * w;
                    int uvRow = (sy >> 1) * uvW;
                    for (int ix = 0; ix < 4; ix++) {
                        int sx = Math.min(w - 1, x0 + ((ix * 2 + 1) * (x1 - x0)) / 8);
                        int yIdx = yRow + sx;
                        int uvIdx = (uvRow + (sx >> 1)) * 2;
                        if (yIdx < snap.yPlane.length && uvIdx + 1 < snap.uvPlane.length) {
                            sumY += (snap.yPlane[yIdx] & 0xFF) / 255.0f;
                            sumCb += ((snap.uvPlane[uvIdx] & 0xFF) / 255.0f) - 0.5f;
                            sumCr += ((snap.uvPlane[uvIdx + 1] & 0xFF) / 255.0f) - 0.5f;
                            cnt++;
                        }
                    }
                }
                int cell = gy * g + gx;
                float inv = 1.0f / Math.max(1, cnt);
                yYuv[cell] = (float) sumY * inv;
                cbYuv[cell] = (float) sumCb * inv;
                crYuv[cell] = (float) sumCr * inv;
            }
        }

        double meanYY = 0.0;
        for (int i = 0; i < cells; i++) {
            meanYY += yYuv[i];
        }
        meanYY /= cells;
        double varYY = 0.0;
        for (int i = 0; i < cells; i++) {
            double d = yYuv[i] - meanYY;
            varYY += d * d;
        }

        float bestCorrY = -2.0f;
        int bestRot = 0;
        boolean bestFlip = false;
        for (int rot = 0; rot < 4; rot++) {
            for (int f = 0; f < 2; f++) {
                boolean flipX = (f == 1);
                double meanYP = 0.0;
                for (int gy = 0; gy < g; gy++) {
                    for (int gx = 0; gx < g; gx++) {
                        meanYP += previewRef.y[mapDihedralIndex(gx, gy, g, rot, flipX)];
                    }
                }
                meanYP /= cells;
                double varYP = 0.0;
                double cov = 0.0;
                for (int gy = 0; gy < g; gy++) {
                    for (int gx = 0; gx < g; gx++) {
                        int pIdx = mapDihedralIndex(gx, gy, g, rot, flipX);
                        double dp = previewRef.y[pIdx] - meanYP;
                        double dy = yYuv[gy * g + gx] - meanYY;
                        varYP += dp * dp;
                        cov += dp * dy;
                    }
                }
                float corr = (varYP > 1e-6 && varYY > 1e-6)
                        ? (float) (cov / Math.sqrt(varYP * varYY))
                        : 0.0f;
                if (corr > bestCorrY) {
                    bestCorrY = corr;
                    bestRot = rot;
                    bestFlip = flipX;
                }
            }
        }

        int validCnt = 0;
        double errNormal = 0.0;
        double errSwapped = 0.0;
        double ep = 0.0;
        double ey = 0.0;
        double cross = 0.0;
        double sumCbP = 0.0, sumCrP = 0.0, sumCbY = 0.0, sumCrY = 0.0;

        for (int gy = 0; gy < g; gy++) {
            for (int gx = 0; gx < g; gx++) {
                int yIdx = gy * g + gx;
                int pIdx = mapDihedralIndex(gx, gy, g, bestRot, bestFlip);
                float yy = yYuv[yIdx];
                float yp = previewRef.y[pIdx];
                if (yy < 0.04f || yy > 0.97f || yp < 0.04f || yp > 0.97f) {
                    continue;
                }
                float cbp = previewRef.cb[pIdx];
                float crp = previewRef.cr[pIdx];
                float cby = cbYuv[yIdx];
                float cry = crYuv[yIdx];

                double dN0 = cby - cbp;
                double dN1 = cry - crp;
                double dS0 = cry - cbp;
                double dS1 = cby - crp;
                errNormal += dN0 * dN0 + dN1 * dN1;
                errSwapped += dS0 * dS0 + dS1 * dS1;

                double dP = crp - cbp;
                double dY = cry - cby;
                ep += dP * dP;
                ey += dY * dY;
                cross += dP * dY;

                sumCbP += cbp;
                sumCrP += crp;
                sumCbY += cby;
                sumCrY += cry;
                validCnt++;
            }
        }

        if (validCnt < 16) {
            return new UvSwapCheck(0, bestCorrY, 0f, 0f, 0f, (float) errNormal, (float) errSwapped);
        }

        if (bestCorrY >= 0.50f) {
            float rmsDP = (float) Math.sqrt(ep / validCnt);
            float rmsDY = (float) Math.sqrt(ey / validCnt);
            float cos = (ep > 1e-8 && ey > 1e-8) ? (float) (cross / Math.sqrt(ep * ey)) : 0f;
            int decision = 0;
            if (rmsDP >= 0.022f && rmsDY >= 0.022f) {
                if (cos <= -0.55f && errSwapped < errNormal * 0.55) {
                    decision = -1;
                } else if (cos >= 0.55f && errNormal < errSwapped * 0.55) {
                    decision = 1;
                }
            }
            return new UvSwapCheck(decision, bestCorrY, cos, rmsDP, rmsDY, (float) errNormal, (float) errSwapped);
        }

        // Case B: flat scene or rapid pan fallback using global chroma means
        float meanCbP = (float) (sumCbP / validCnt);
        float meanCrP = (float) (sumCrP / validCnt);
        float meanCbY = (float) (sumCbY / validCnt);
        float meanCrY = (float) (sumCrY / validCnt);
        float meanDP = meanCrP - meanCbP;
        float meanDY = meanCrY - meanCbY;
        float errGN = (meanCbY - meanCbP) * (meanCbY - meanCbP) + (meanCrY - meanCrP) * (meanCrY - meanCrP);
        float errGS = (meanCrY - meanCbP) * (meanCrY - meanCbP) + (meanCbY - meanCrP) * (meanCbY - meanCrP);
        float absP = Math.abs(meanDP);
        float absY = Math.abs(meanDY);
        float ratioMag = Math.min(absP, absY) / Math.max(1e-6f, Math.max(absP, absY));
        int decision = 0;
        float cos = 0f;
        if (absP >= 0.030f && absY >= 0.030f && ratioMag >= 0.45f) {
            if (meanDP * meanDY < 0f && errGS < errGN * 0.40f) {
                decision = -1;
                cos = -1f;
            } else if (meanDP * meanDY > 0f && errGN < errGS * 0.40f) {
                decision = 1;
                cos = 1f;
            }
        }
        return new UvSwapCheck(decision, bestCorrY, cos, absP, absY, errGN, errGS);
    }

    public static UvSwapFixResult fixUvSwapAgainstPreview(List<YuvFrameSnapshot> frames, PreviewColorRef previewRef) {
        if (frames == null || frames.isEmpty() || previewRef == null) {
            return new UvSwapFixResult(frames != null ? frames.size() : 0, 0, 0, 0, 0f, 0f);
        }
        int n = frames.size();
        UvSwapCheck[] checks = new UvSwapCheck[n];
        int confirmedSwapped = 0;
        int confirmedNormal = 0;
        float bestConfidence = -1f;
        float sampleCos = 0f;
        float sampleLumaCorr = 0f;

        for (int i = 0; i < n; i++) {
            UvSwapCheck c = evaluateUvSwapAgainstPreview(frames.get(i), previewRef);
            checks[i] = c;
            if (c.decision == -1) {
                confirmedSwapped++;
            } else if (c.decision == 1) {
                confirmedNormal++;
            }
            float conf = (c.decision != 0 ? 10f : 0f) + Math.abs(c.swapAxisCos) * Math.min(c.rmsPreviewAxis, c.rmsYuvAxis);
            if (conf > bestConfidence) {
                bestConfidence = conf;
                sampleCos = c.swapAxisCos;
                sampleLumaCorr = c.lumaCorr;
            }
        }

        int swappedFrames = 0;
        for (int i = 0; i < n; i++) {
            boolean swapThis = (checks[i].decision == -1)
                    || (checks[i].decision == 0 && confirmedSwapped > 0 && confirmedNormal == 0);
            if (swapThis) {
                swapUvPlaneInPlace(frames.get(i));
                swappedFrames++;
            }
        }
        return new UvSwapFixResult(n, swappedFrames, confirmedSwapped, confirmedNormal, sampleCos, sampleLumaCorr);
    }

    private static int mapDihedralIndex(int x, int y, int g, int rot, boolean flipX) {
        int sx = flipX ? (g - 1 - x) : x;
        int sy = y;
        int rx;
        int ry;
        switch (rot & 3) {
            case 1:
                rx = sy;
                ry = g - 1 - sx;
                break;
            case 2:
                rx = g - 1 - sx;
                ry = g - 1 - sy;
                break;
            case 3:
                rx = g - 1 - sy;
                ry = sx;
                break;
            default:
                rx = sx;
                ry = sy;
                break;
        }
        return ry * g + rx;
    }

    private static float clamp01(float v) {
        return Math.max(0.0f, Math.min(1.0f, v));
    }
}

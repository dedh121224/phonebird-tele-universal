package com.phonebird.tele;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RawPipelineTest {

    private static short[] buildSolidColorBayer16(int w, int h, int cfa, float rVal, float gVal, float bVal) {
        short[] out = new short[w * h];
        int[] rxRy = new int[2];
        RawProcessor.cfaRedOffset(cfa, rxRy);
        int rx = rxRy[0];
        int ry = rxRy[1];
        for (int y = 0; y < h; y++) {
            boolean isRedY = (y & 1) == ry;
            for (int x = 0; x < w; x++) {
                boolean isRedX = (x & 1) == rx;
                float v;
                if (isRedX && isRedY) {
                    v = rVal;
                } else if (!isRedX && !isRedY) {
                    v = bVal;
                } else {
                    v = gVal;
                }
                int q = Math.round(Math.max(0f, Math.min(1f, v)) * 65535f);
                out[y * w + x] = (short) (q & 0xFFFF);
            }
        }
        return out;
    }

    @Test
    public void malvarDemosaicRecoversNeutralAndPrimaryColorsAcrossAllFourCfaPatterns() {
        int w = 32;
        int h = 32;
        float[] idWb = {1f, 1f, 1f};
        float[] idCcm = {1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};
        float[] bl = {0f, 0f, 0f, 0f};

        int[] cfas = {
                RawProcessor.CFA_RGGB,
                RawProcessor.CFA_GRBG,
                RawProcessor.CFA_GBRG,
                RawProcessor.CFA_BGGR
        };

        for (int cfa : cfas) {
            RawProcessor.RawMetadata meta = new RawProcessor.RawMetadata(
                    cfa, 65535, bl, idWb, idCcm, null, 0, 0, 2e-5, 2.5e-7, 0f);

            // 1. Neutral gray must stay pure neutral with zero color cast
            short[] grayBayer = buildSolidColorBayer16(w, h, cfa, 0.25f, 0.25f, 0.25f);
            int[] grayPx = RawProcessor.developToArgbPixelsCpu(grayBayer, w, h, 0, 0, w, h, meta, 0);
            for (int y = 2; y < h - 2; y++) {
                for (int x = 2; x < w - 2; x++) {
                    int argb = grayPx[y * w + x];
                    int r = (argb >> 16) & 0xFF;
                    int g = (argb >> 8) & 0xFF;
                    int b = argb & 0xFF;
                    assertEquals(0xFF, (argb >>> 24) & 0xFF);
                    assertTrue("CFA=" + cfa + " gray mismatch r=" + r + " g=" + g + " b=" + b,
                            Math.abs(r - g) <= 2 && Math.abs(b - g) <= 2 && r > 140 && r < 205);
                }
            }

            // 2. Pure Red, Green, Blue solids across all 4 CFA patterns + 90 deg rotation
            short[] redBayer = buildSolidColorBayer16(w, h, cfa, 0.35f, 0f, 0f);
            int[] redPx = RawProcessor.developToArgbPixelsCpu(redBayer, w, h, 0, 0, w, h, meta, 90);
            int centerRed = redPx[(h / 2) * w + (w / 2)];
            assertTrue("CFA=" + cfa + " red R=" + ((centerRed >> 16) & 0xFF),
                    ((centerRed >> 16) & 0xFF) > 140 && ((centerRed >> 8) & 0xFF) < 5 && (centerRed & 0xFF) < 5);

            short[] greenBayer = buildSolidColorBayer16(w, h, cfa, 0f, 0.35f, 0f);
            int[] greenPx = RawProcessor.developToArgbPixelsCpu(greenBayer, w, h, 0, 0, w, h, meta, 0);
            int centerGreen = greenPx[(h / 2) * w + (w / 2)];
            assertTrue("CFA=" + cfa + " green G=" + ((centerGreen >> 8) & 0xFF),
                    ((centerGreen >> 8) & 0xFF) > 140 && ((centerGreen >> 16) & 0xFF) < 5 && (centerGreen & 0xFF) < 5);

            short[] blueBayer = buildSolidColorBayer16(w, h, cfa, 0f, 0f, 0.35f);
            int[] bluePx = RawProcessor.developToArgbPixelsCpu(blueBayer, w, h, 0, 0, w, h, meta, 270);
            int centerBlue = bluePx[(h / 2) * w + (w / 2)];
            assertTrue("CFA=" + cfa + " blue B=" + (centerBlue & 0xFF),
                    (centerBlue & 0xFF) > 140 && ((centerBlue >> 16) & 0xFF) < 5 && ((centerBlue >> 8) & 0xFF) < 5);
        }
    }

    @Test
    public void wbAndDngForwardMatrixMapNeutralToWhiteAndPreventMagentaClip() {
        float[] wb = RawProcessor.computeWbGainsFromNeutral(0.52f, 1.0f, 0.62f);
        assertEquals(1.0f, wb[1], 1e-5f);
        assertEquals(1.0f / 0.52f, wb[0], 1e-4f);
        assertEquals(1.0f / 0.62f, wb[2], 1e-4f);

        // Realistic D50 ForwardMatrix whose rows match D50 XYZ white point
        float[] fmD50 = {
                0.70f, 0.20f, 0.06422f,
                0.22f, 0.72f, 0.06000f,
                0.02f, 0.12f, 0.68491f
        };
        float[] ccm = RawProcessor.computeCamToLinearSrgbMatrix(
                fmD50, null, null, null, new float[]{0.52f, 1.0f, 0.62f}, null);

        float rSum = ccm[0] + ccm[1] + ccm[2];
        float gSum = ccm[3] + ccm[4] + ccm[5];
        float bSum = ccm[6] + ccm[7] + ccm[8];
        assertEquals(1.0f, rSum, 1e-4f);
        assertEquals(1.0f, gSum, 1e-4f);
        assertEquals(1.0f, bSum, 1e-4f);

        // Sensor clipped highlight where G saturated at 0.999 while R=0.72, B=0.78 -> without highlight-safe WB,
        // R_wb=1.38 and B_wb=1.26 while G_wb=0.999, causing severe magenta highlight cast.
        int w = 24;
        int h = 24;
        short[] clipBayer = buildSolidColorBayer16(w, h, RawProcessor.CFA_RGGB, 0.72f, 0.999f, 0.78f);
        RawProcessor.RawMetadata meta = new RawProcessor.RawMetadata(
                RawProcessor.CFA_RGGB, 65535, new float[]{0f, 0f, 0f, 0f}, wb, ccm, null, 0, 0, 2e-5, 2.5e-7, 0f);
        int[] outPx = RawProcessor.developToArgbPixelsCpu(clipBayer, w, h, 0, 0, w, h, meta, 0);
        int center = outPx[(h / 2) * w + (w / 2)];
        int r = (center >> 16) & 0xFF;
        int g = (center >> 8) & 0xFF;
        int b = center & 0xFF;
        assertTrue("Clipped highlight must stay near pure white without magenta: R=" + r + " G=" + g + " B=" + b,
                r >= 245 && g >= 245 && b >= 245 && Math.abs(r - g) <= 3 && Math.abs(b - g) <= 3);

        // Check HDR+ underexposed +1EV shadow lift increases dark midtone brightness over 0EV
        short[] darkBayer = buildSolidColorBayer16(w, h, RawProcessor.CFA_RGGB, 0.08f * 0.52f, 0.08f, 0.08f * 0.62f);
        RawProcessor.RawMetadata metaNoLift = new RawProcessor.RawMetadata(
                RawProcessor.CFA_RGGB, 65535, new float[]{0f, 0f, 0f, 0f}, wb, ccm, null, 0, 0, 2e-5, 2.5e-7, 0f);
        RawProcessor.RawMetadata metaHdrLift = new RawProcessor.RawMetadata(
                RawProcessor.CFA_RGGB, 65535, new float[]{0f, 0f, 0f, 0f}, wb, ccm, null, 0, 0, 2e-5, 2.5e-7, 1.0f);
        int dark0 = RawProcessor.developToArgbPixelsCpu(darkBayer, w, h, 0, 0, w, h, metaNoLift, 0)[(h / 2) * w + (w / 2)];
        int dark1 = RawProcessor.developToArgbPixelsCpu(darkBayer, w, h, 0, 0, w, h, metaHdrLift, 0)[(h / 2) * w + (w / 2)];
        assertTrue("HDR+ +1EV lift should brighten linear shadows", ((dark1 >> 8) & 0xFF) > ((dark0 >> 8) & 0xFF) + 15);
    }

    @Test
    public void multiFrameRawMergeAlignsEvenShiftsReducesNoiseAndRejectsGhost() {
        final int w = 160;
        final int h = 120;
        final int whiteLevel = 1023;
        final float[] bl = {64f, 64f, 64f, 64f};
        final int[][] shiftsBayer = {
                {0, 0},
                {4, 2},
                {-2, 4},
                {2, -2}
        };

        // Base clean synthetic linear Bayer image:
        // Left x < 80 has textured high-contrast stripes for reliable local alignment + flat upper region y < 36
        // Right/center-right x >= 90 has a uniform patch where frame 2 injects a moving bright ghost
        Random rng = new Random(12345L);
        List<RawProcessor.RawFrameSnapshot> snaps = new ArrayList<>(4);
        for (int k = 0; k < 4; k++) {
            byte[] le16 = new byte[w * h * 2];
            int sx = shiftsBayer[k][0];
            int sy = shiftsBayer[k][1];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int rx = x + sx;
                    int ry = y + sy;
                    // Base signal in 10-bit normalized [0..1]
                    double sig;
                    if (ry >= 44 && ry < 104 && rx >= 12 && rx < 76) {
                        // Textured checkerboard pattern (even block size 8 so all frames have strong alignment feature)
                        boolean checker = (((rx / 8) + (ry / 8)) & 1) == 0;
                        sig = checker ? 0.55 : 0.15;
                    } else {
                        sig = 0.22;
                    }
                    // Inject bright moving ghost object ONLY in frame 2 on reference coords (104..136, 48..80)
                    if (k == 2 && y >= 48 && y < 80 && x >= 104 && x < 136) {
                        sig = 0.85;
                    }
                    double noise = rng.nextGaussian() * 0.025; // ~24 DN std on 10-bit span
                    double rawDn = 64.0 + Math.max(0.0, Math.min(1.0, sig + noise)) * (whiteLevel - 64);
                    int code = Math.max(0, Math.min(whiteLevel, (int) Math.round(rawDn)));
                    int off = (y * w + x) * 2;
                    le16[off] = (byte) (code & 0xFF);
                    le16[off + 1] = (byte) ((code >>> 8) & 0xFF);
                }
            }
            snaps.add(new RawProcessor.RawFrameSnapshot(le16, w, h, (k + 1) * 33_000_000L, 10_000_000L, 800));
        }

        RawProcessor.RawMetadata meta = new RawProcessor.RawMetadata(
                RawProcessor.CFA_RGGB, whiteLevel, bl,
                new float[]{1f, 1f, 1f},
                new float[]{1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f},
                null, 0, 0, 3e-4, 2.5e-4, 0f);

        short[] single = RawProcessor.mergeRawFrames(snaps.subList(0, 1), meta);
        short[] merged = RawProcessor.mergeRawFrames(snaps, meta);

        // 1. Check noise variance drops markedly via P1 8x8 DCT-II frequency Wiener filtering
        double singleVar = computeRegionVarianceNorm(single, w, 16, 6, 72, 34);
        double mergedVar = computeRegionVarianceNorm(merged, w, 16, 6, 72, 34);
        assertTrue("Expected multi-frame noise variance (" + mergedVar + ") <= 45% of single-frame (" + singleVar + ")",
                mergedVar <= singleVar * 0.45);

        // 2. Check moving ghost in frame 2 was rejected (mean at ghost center stays near 0.22, NOT 0.38!)
        double ghostMean = computeRegionMeanNorm(merged, w, 110, 54, 130, 74);
        assertEquals(0.22, ghostMean, 0.03);
    }

    @Test
    public void dct8x8RoundTripAndRaisedCosinePartitionOfUnity() {
        Random rng = new Random(99L);
        float[] spatial = new float[64];
        double energyIn = 0.0;
        for (int i = 0; i < 64; i++) {
            spatial[i] = 0.05f + rng.nextFloat() * 0.9f;
            energyIn += spatial[i] * spatial[i];
        }
        float[] freq = new float[64];
        float[] recon = new float[64];
        RawProcessor.dct2d8x8(spatial, freq);
        RawProcessor.idct2d8x8(freq, recon);

        double energyFreq = 0.0;
        for (int i = 0; i < 64; i++) {
            assertEquals(spatial[i], recon[i], 1e-4f);
            energyFreq += freq[i] * freq[i];
        }
        assertEquals(energyIn, energyFreq, 1e-3);

        for (int i = 0; i < 4; i++) {
            assertEquals(1.0f, RawProcessor.HANN8[i] + RawProcessor.HANN8[i + 4], 1e-5f);
        }
    }

    @Test
    public void postRawBoostAndHdrLiftRestoreFullMidtoneBrightness() {
        int w = 24;
        int h = 24;
        float[] idWb = {1f, 1f, 1f};
        float[] idCcm = {1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};
        float[] bl = {0f, 0f, 0f, 0f};

        // 0 EV neutral midtone (linear 0.22) vs -1 EV underexposed (linear 0.11 with expLiftEv = 1.0)
        short[] bayer0Ev = buildSolidColorBayer16(w, h, RawProcessor.CFA_BGGR, 0.22f, 0.22f, 0.22f);
        short[] bayerUnder1Ev = buildSolidColorBayer16(w, h, RawProcessor.CFA_BGGR, 0.11f, 0.11f, 0.11f);
        short[] bayerLowBoost = buildSolidColorBayer16(w, h, RawProcessor.CFA_BGGR, 0.15f, 0.15f, 0.15f);

        RawProcessor.RawMetadata meta0 = new RawProcessor.RawMetadata(
                RawProcessor.CFA_BGGR, 65535, bl, idWb, idCcm, null, 0, 0, 2e-5, 2.5e-7, 0f, 1.0f, 400);
        RawProcessor.RawMetadata metaHdr = new RawProcessor.RawMetadata(
                RawProcessor.CFA_BGGR, 65535, bl, idWb, idCcm, null, 0, 0, 2e-5, 2.5e-7, 1.0f, 1.0f, 400);
        RawProcessor.RawMetadata metaBoost = new RawProcessor.RawMetadata(
                RawProcessor.CFA_BGGR, 65535, bl, idWb, idCcm, null, 0, 0, 2e-5, 2.5e-7, 0f, 1.6f, 800);

        int px0 = RawProcessor.developToArgbPixelsCpu(bayer0Ev, w, h, 0, 0, w, h, meta0, 0)[(h / 2) * w + (w / 2)];
        int pxHdr = RawProcessor.developToArgbPixelsCpu(bayerUnder1Ev, w, h, 0, 0, w, h, metaHdr, 0)[(h / 2) * w + (w / 2)];
        int y0 = (px0 >> 8) & 0xFF;
        int yHdr = (pxHdr >> 8) & 0xFF;
        assertTrue("HDR+ -1EV should restore >=95% of 0EV midtone: y0=" + y0 + " yHdr=" + yHdr,
                yHdr >= Math.floor(y0 * 0.95));

        int pxBase = RawProcessor.developToArgbPixelsCpu(bayerLowBoost, w, h, 0, 0, w, h, meta0, 0)[(h / 2) * w + (w / 2)];
        int pxBoost = RawProcessor.developToArgbPixelsCpu(bayerLowBoost, w, h, 0, 0, w, h, metaBoost, 0)[(h / 2) * w + (w / 2)];
        assertTrue("postRawGain=1.6 should noticeably lift exposure", ((pxBoost >> 8) & 0xFF) > ((pxBase >> 8) & 0xFF) + 15);
    }

    private static double computeRegionMeanNorm(short[] img16, int w, int x0, int y0, int x1, int y1) {
        double sum = 0.0;
        int n = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                sum += (img16[y * w + x] & 0xFFFF) / 65535.0;
                n++;
            }
        }
        return sum / Math.max(1, n);
    }

    private static double computeRegionVarianceNorm(short[] img16, int w, int x0, int y0, int x1, int y1) {
        double mean = computeRegionMeanNorm(img16, w, x0, y0, x1, y1);
        double var = 0.0;
        int n = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                double d = ((img16[y * w + x] & 0xFFFF) / 65535.0) - mean;
                var += d * d;
                n++;
            }
        }
        return var / Math.max(1, n);
    }

    @Test
    public void ispCctTakesPriorityOverStaticForwardMatrixAndSignedNoiseCancelsNearBlack() {
        float[] validCct = {
                1.65f, -0.45f, -0.20f,
                -0.20f, 1.45f, -0.25f,
                -0.10f, -0.35f, 1.45f
        };
        float[] fm1 = {
                0.70f, 0.20f, 0.06422f,
                0.22f, 0.72f, 0.06000f,
                0.02f, 0.12f, 0.68491f
        };
        float[] idCct = {1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};
        String[] srcOut = new String[1];

        float[] chosenCct = RawProcessor.computeCamToLinearSrgbMatrix(
                fm1, null, null, null, new float[]{0.5f, 1f, 0.5f}, validCct, srcOut);
        assertEquals("CCT", srcOut[0]);
        assertEquals(1.65f, chosenCct[0], 1e-4f);

        RawProcessor.computeCamToLinearSrgbMatrix(
                fm1, null, null, null, new float[]{0.5f, 1f, 0.5f}, idCct, srcOut);
        assertEquals("FM", srcOut[0]);

        // Signed pre-merge must cancel zero-mean Gaussian noise at black level (64 DN) rather than rectifying it
        int w = 64;
        int h = 64;
        int wl = 1023;
        float[] bl = {64f, 64f, 64f, 64f};
        Random rng = new Random(777L);
        List<RawProcessor.RawFrameSnapshot> blackFrames = new ArrayList<>(4);
        for (int k = 0; k < 4; k++) {
            byte[] le16 = new byte[w * h * 2];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int code = Math.max(0, Math.min(wl, (int) Math.round(64.0 + rng.nextGaussian() * 10.0)));
                    int off = (y * w + x) * 2;
                    le16[off] = (byte) (code & 0xFF);
                    le16[off + 1] = (byte) ((code >>> 8) & 0xFF);
                }
            }
            blackFrames.add(new RawProcessor.RawFrameSnapshot(le16, w, h, (k + 1) * 33_000_000L, 10_000_000L, 3200));
        }

        RawProcessor.RawMetadata meta = new RawProcessor.RawMetadata(
                RawProcessor.CFA_BGGR, wl, bl,
                new float[]{1f, 1f, 1f}, idCct,
                null, 0, 0, 2e-4, 2e-4, 0f, 1f, 3200);
        short[] mergedBlack = RawProcessor.mergeRawFrames(blackFrames, meta);
        double residualMean = computeRegionMeanNorm(mergedBlack, w, 8, 8, w - 8, h - 8);
        assertTrue("Expected signed merge near black < 0.004, got " + residualMean, residualMean < 0.004);

        // Verify photographic filmic black toe vs midtone lift
        int tw = 16;
        int th = 16;
        short[] darkBayer = buildSolidColorBayer16(tw, th, RawProcessor.CFA_BGGR, 0.012f, 0.012f, 0.012f);
        int darkPx = RawProcessor.developToArgbPixelsCpu(darkBayer, tw, th, 0, 0, tw, th, meta, 0)[(th / 2) * tw + (tw / 2)];
        int darkG = (darkPx >> 8) & 0xFF;
        assertTrue("Expected deep toe < 30 for linear 0.012, got " + darkG, darkG < 30);

        short[] midBayer = buildSolidColorBayer16(tw, th, RawProcessor.CFA_BGGR, 0.15f, 0.15f, 0.15f);
        int midPx = RawProcessor.developToArgbPixelsCpu(midBayer, tw, th, 0, 0, tw, th, meta, 0)[(th / 2) * tw + (tw / 2)];
        int midG = (midPx >> 8) & 0xFF;
        assertTrue("Expected midtone > 135 for linear 0.15, got " + midG, midG > 135);
    }

    @Test
    public void gpuRotationUvMappingMatchesAllFourOrientations() {
        float[] uv = new float[2];
        GpuPhotoProcessor.mapOutputUvToSensorUv(0f, 0f, 0.2f, 0.8f, 0.1f, 0.9f, 0, uv);
        assertEquals(0.2f, uv[0], 1e-5f);
        assertEquals(0.1f, uv[1], 1e-5f);

        GpuPhotoProcessor.mapOutputUvToSensorUv(0f, 0f, 0.2f, 0.8f, 0.1f, 0.9f, 90, uv);
        assertEquals(0.2f, uv[0], 1e-5f);
        assertEquals(0.9f, uv[1], 1e-5f);

        GpuPhotoProcessor.mapOutputUvToSensorUv(0f, 0f, 0.2f, 0.8f, 0.1f, 0.9f, 180, uv);
        assertEquals(0.8f, uv[0], 1e-5f);
        assertEquals(0.9f, uv[1], 1e-5f);

        GpuPhotoProcessor.mapOutputUvToSensorUv(0f, 0f, 0.2f, 0.8f, 0.1f, 0.9f, 270, uv);
        assertEquals(0.8f, uv[0], 1e-5f);
        assertEquals(0.1f, uv[1], 1e-5f);
    }

    @Test
    public void gpuRawShaderSelectorSplitsLutAndNoLutPrograms() {
        String noLut = GpuRawProcessor.selectFinishFragmentShader(false);
        assertFalse(noLut.contains("sampler3D"));
        assertFalse(noLut.contains("vTexCoord"));
        assertTrue(noLut.contains("sampler2D uStage1Tex"));
        assertTrue(noLut.contains("uStage1Bounds"));
        assertTrue(noLut.contains("clamp("));
        assertTrue(noLut.contains("uChromaStrength"));
        assertTrue(noLut.contains("uSharpenAmount"));

        String withLut = GpuRawProcessor.selectFinishFragmentShader(true);
        assertTrue(withLut.contains("sampler3D"));
        assertFalse(withLut.contains("vTexCoord"));
        assertTrue(withLut.contains("uLutTex"));
        assertTrue(withLut.contains("uStage1Bounds"));
        assertTrue(withLut.contains("clamp("));
        assertTrue(withLut.contains("sampler2D uStage1Tex"));

        String vs2 = GpuRawProcessor.getPass2VertexShaderSource();
        assertTrue(vs2.contains("aPosition"));
        assertFalse(vs2.contains("aTexCoord"));

        String cs = GpuRawProcessor.getComputeMergeShaderSource();
        assertTrue(cs.contains("#version 310 es"));
        assertTrue(cs.contains("std430"));
        assertTrue(cs.contains("AccumValBuf"));
        assertTrue(cs.contains("AccumWeightBuf"));
        assertTrue(cs.contains("usampler2DArray"));
        assertTrue(cs.contains("-0.12"));
        assertFalse(cs.contains("imageLoad("));
        assertFalse(cs.contains("layout(rgba16f"));
        assertFalse(cs.contains("layout(r32f"));
        assertFalse(cs.contains("layout(r16f"));
        assertFalse(cs.contains("layout(r16ui"));

        String csNorm = GpuRawProcessor.getNormalizeAccumShaderSource();
        assertTrue(csNorm.contains("#version 310 es"));
        assertTrue(csNorm.contains("layout(rgba16f, binding = 0) writeonly"));
        assertTrue(csNorm.contains("AccumValBuf"));
    }

    @Test
    public void gpuYuvAndHybridShadersComplyWithCoreGles31() {
        String csY = GpuYuvProcessor.getYuvFreqMergeShaderSource();
        assertTrue(csY.contains("#version 310 es"));
        assertTrue(csY.contains("precision highp sampler2DArray;"));
        assertTrue(csY.contains("std430"));
        assertTrue(csY.contains("layout(r32f, binding = 0) writeonly"));
        assertFalse(csY.contains("imageLoad("));
        assertFalse(csY.contains("1.05 * resVar"));

        String devNoLut = GpuYuvProcessor.getYuvDevelopShaderSource(false);
        assertFalse(devNoLut.contains("sampler3D"));
        assertFalse(devNoLut.contains("regionY > 0.62"));
        assertTrue(devNoLut.contains("uSharpenAmount"));
        assertTrue(devNoLut.contains("uDehaloStrength"));
        assertTrue(devNoLut.contains("uFlatCleanStrength"));

        String texEs3 = TexProgram.getEs3FragmentShaderSource();
        assertTrue(texEs3.contains("precision highp float;"));
        assertTrue(texEs3.contains("uSupersampleActive"));

        String devLut = GpuYuvProcessor.getYuvDevelopShaderSource(true);
        assertTrue(devLut.contains("sampler3D"));
        assertTrue(devLut.contains("uLutTex"));
        assertFalse(devLut.contains("regionY > 0.62"));

        String csUv = GpuYuvProcessor.getYuvMergeUvShaderSource();
        assertTrue(csUv.contains("#version 310 es"));
        assertTrue(csUv.contains("precision highp sampler2DArray;"));
        assertTrue(csUv.contains("layout(rgba8, binding = 0) writeonly"));
        assertFalse(csUv.contains("imageLoad("));
        assertFalse(csUv.contains("rg8"));

        String hybNoLut = GpuYuvProcessor.getHybridBlendShaderSource(false);
        assertFalse(hybNoLut.contains("sampler3D"));
        assertTrue(hybNoLut.contains("precision highp int;"));
        assertTrue(hybNoLut.contains("uRawTex"));
        assertTrue(hybNoLut.contains("uYuvTex"));

        String hybLut = GpuYuvProcessor.getHybridBlendShaderSource(true);
        assertTrue(hybLut.contains("sampler3D"));
        assertTrue(hybLut.contains("precision highp int;"));
        assertTrue(hybLut.contains("uLutTex"));
    }

    @Test
    public void yuvMultiFrameAlignsReducesNoiseRejectsGhostAndHybridBlendProtectsHighlights() {
        // 1. Coarse-to-fine alignment & preferred reference timestamp lock
        int w = 160;
        int h = 120;
        int uvW = w / 2;
        int uvH = h / 2;
        byte[] refY = new byte[w * h];
        byte[] shiftY = new byte[w * h];
        byte[] uvNeutral = new byte[uvW * uvH * 2];
        for (int i = 0; i < uvW * uvH; i++) {
            uvNeutral[i * 2] = (byte) 128;
            uvNeutral[i * 2 + 1] = (byte) 128;
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                refY[y * w + x] = (byte) synthPatternLuma(x, y);
                shiftY[y * w + x] = (byte) synthPatternLuma(x - 3, y + 2);
            }
        }
        List<YuvProcessor.YuvFrameSnapshot> alignList = new ArrayList<>();
        alignList.add(new YuvProcessor.YuvFrameSnapshot(refY, uvNeutral, w, h, 1000L, 10_000_000L, 200));
        alignList.add(new YuvProcessor.YuvFrameSnapshot(shiftY, uvNeutral, w, h, 2000L, 10_000_000L, 200));
        int[] locked0 = YuvProcessor.estimateCoarseGlobalAlignment(alignList, 1000L);
        assertEquals(0, locked0[0]);
        assertEquals(3, locked0[3]);
        assertEquals(-2, locked0[4]);
        int[] locked1 = YuvProcessor.estimateCoarseGlobalAlignment(alignList, 2000L);
        assertEquals(1, locked1[0]);

        // 2. Multi-frame noise reduction and ghost outlier rejection
        Random rng = new Random(42L);
        List<YuvProcessor.YuvFrameSnapshot> burst = new ArrayList<>();
        for (int k = 0; k < 4; k++) {
            byte[] yBuf = new byte[w * h];
            byte[] uvBuf = uvNeutral.clone();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int base = (x >= 50 && x <= 100 && y >= 35 && y <= 85)
                            ? synthPatternLuma(x, y)
                            : 128;
                    if (k == 2 && x >= 12 && x < 28 && y >= 12 && y < 28) {
                        base = 245; // Moving ghost bright object in frame 2 only
                    }
                    int noisy = base + (int) Math.round(rng.nextGaussian() * 12.0);
                    yBuf[y * w + x] = (byte) Math.max(0, Math.min(255, noisy));
                }
            }
            burst.add(new YuvProcessor.YuvFrameSnapshot(yBuf, uvBuf, w, h, 10_000L + k, 10_000_000L, 400));
        }

        List<YuvProcessor.YuvFrameSnapshot> single = new ArrayList<>();
        single.add(burst.get(0));
        int[] singlePx = YuvProcessor.mergeAndDevelopYuvPixelsCpu(single, 0f, 0, burst.get(0).timestampNs);
        int[] mergedPx = YuvProcessor.mergeAndDevelopYuvPixelsCpu(burst, 0f, 0, burst.get(0).timestampNs);

        double singleVar = 0.0;
        double mergedVar = 0.0;
        int flatCnt = 0;
        for (int y = 20; y < 100; y++) {
            for (int x = 115; x < 145; x++) {
                double ls = (singlePx[y * w + x] & 0xFF) - 128.0;
                double lm = (mergedPx[y * w + x] & 0xFF) - 128.0;
                singleVar += ls * ls;
                mergedVar += lm * lm;
                flatCnt++;
            }
        }
        singleVar /= flatCnt;
        mergedVar /= flatCnt;
        assertTrue("Multi-frame YUV merge variance (" + mergedVar + ") should be well below single-frame (" + singleVar + ")",
                mergedVar < singleVar * 0.65);

        int ghostSum = 0;
        int ghostCnt = 0;
        for (int y = 14; y < 26; y++) {
            for (int x = 14; x < 26; x++) {
                ghostSum += (mergedPx[y * w + x] >> 8) & 0xFF;
                ghostCnt++;
            }
        }
        double ghostMean = ghostSum / (double) ghostCnt;
        assertTrue("Ghost region mean (" + ghostMean + ") should stay near 128 instead of ~157",
                Math.abs(ghostMean - 128.0) < 15.0);

        // 3. Hybrid blend highlight recovery + midtone chroma preservation
        int rawClipRecover = 0xFFD2B478; // RGB (210, 180, 120) warm sunset highlight in RAW
        int yuvClipped = 0xFFFCFCFC;     // RGB (252, 252, 252) clipped near white in YUV
        int hlOut = YuvProcessor.blendRawAndYuvPixel(rawClipRecover, yuvClipped, 0.72f, 0.99f);
        int hlR = (hlOut >> 16) & 0xFF;
        int hlB = hlOut & 0xFF;
        assertTrue("Hybrid highlight recovery should keep RAW warm headroom (R=" + hlR + " > B=" + hlB + ")",
                hlR - hlB >= 45 && hlR < 245);

        int rawMid = 0xFF8C8C8C; // RGB (140, 140, 140) sharp local spike over base 0.45 (~115)
        int yuvMid = 0xFF8E7A5A; // RGB (142, 122, 90) rich YUV midtone color over base 0.47
        int midOut = YuvProcessor.blendRawAndYuvPixel(rawMid, yuvMid, 0.45f, 0.47f);
        int midR = (midOut >> 16) & 0xFF;
        int midB = midOut & 0xFF;
        assertTrue("Hybrid midtone should keep YUV color bias (R=" + midR + " > B=" + midB + ") + RAW micro-contrast",
                midR - midB >= 20 && ((midOut >> 8) & 0xFF) > 125);
    }

    private static int synthPatternLuma(int x, int y) {
        double g1 = 90.0 * Math.exp(-(((x - 62.0) * (x - 62.0)) + ((y - 48.0) * (y - 48.0))) / 180.0);
        double g2 = -70.0 * Math.exp(-(((x - 102.0) * (x - 102.0)) + ((y - 74.0) * (y - 74.0))) / 220.0);
        double g3 = 65.0 * Math.exp(-(((x - 76.0) * (x - 76.0)) + ((y - 86.0) * (y - 86.0))) / 140.0);
        double v = 110.0 + 0.18 * x + 0.12 * y + g1 + g2 + g3;
        return Math.max(0, Math.min(255, (int) Math.round(v)));
    }

    @Test
    public void rawTimingStatsComputesExactIntervalsAndFormatting() {
        long[] timestamps = {220_000_000L, 100_000_000L, 185_000_000L, 145_000_000L};
        RawProcessor.RawTimingStats stats = new RawProcessor.RawTimingStats(
                "4", "70mm", "RMFNR4", 4, 4, 4096, 3072, 24L, timestamps,
                "CFA=BGGR WL=1023 BL=64 LSC=17x13 Boost=150% ISO=800");
        stats.mergeMs = 45L;
        stats.developMs = 95L;
        stats.usedGpu = true;
        stats.usedGpuCompute = true;
        stats.usedZsl = true;

        assertEquals(40.0, stats.avgIntervalMs, 1e-4);
        assertEquals(35.0, stats.minIntervalMs, 1e-4);
        assertEquals(45.0, stats.maxIntervalMs, 1e-4);
        assertEquals("[45.0, 40.0, 35.0]", stats.intervalListMs);

        String toastTag = stats.toCompactToastTag();
        assertTrue(toastTag.contains("RAW4幀ZSL"));
        assertTrue(toastTag.contains("抓24ms"));
        assertTrue(toastTag.contains("GPU頻併45ms"));
        assertTrue(toastTag.contains("顯影95ms"));

        String diag = stats.toDiagLine();
        assertTrue(diag.contains("Cam=4"));
        assertTrue(diag.contains("[ZSL]"));
        assertTrue(diag.contains("deltas=[45.0, 40.0, 35.0]"));
        assertTrue(diag.contains("GPU頻併=45ms"));
        assertTrue(diag.contains("GPU顯影=95ms"));
    }

    @Test
    public void highIsoIszYuvAndRawNoiseModelsScaleBeyondIso1600AndProtectMidtones() {
        float[] yuv1x1600 = GpuYuvProcessor.computeYuvNoiseParams(1600, false, 6);
        assertEquals(0.00142f, yuv1x1600[0], 1e-5f);

        float[] yuvIsz10k = GpuYuvProcessor.computeYuvNoiseParams(10369, true, 6);
        assertTrue("460mm ISZ at ISO 10369 should scale yNoiseVar well beyond ISO 1600 cap (" + yuvIsz10k[0] + ")",
                yuvIsz10k[0] > yuv1x1600[0] * 5.0f);
        assertTrue("460mm ISZ high ISO chroma denoise should increase", yuvIsz10k[2] > 0.70f);
        assertTrue("460mm ISZ high ISO sharpening should soften", yuvIsz10k[3] < yuv1x1600[3]);
        assertTrue("460mm ISZ high ISO sharpen gate should rise", yuvIsz10k[4] > yuv1x1600[4] * 1.5f);

        float[] raw400 = GpuRawProcessor.computeRawDevelopTuning(400, 4);
        float[] raw800 = GpuRawProcessor.computeRawDevelopTuning(800, 4);
        assertEquals(0f, raw400[0], 1e-6f);
        assertEquals(0f, raw800[0], 1e-6f);

        float[] raw16k = GpuRawProcessor.computeRawDevelopTuning(16000, 4);
        assertTrue("ISO 16000 RAW shadowToe should anchor black floor: " + raw16k[0], raw16k[0] > 0.005f);
        assertTrue("ISO 16000 RAW chromaStrength should reach >=0.90: " + raw16k[1], raw16k[1] > 0.90f);
        assertTrue("ISO 16000 RAW RB shrink should scale up: " + raw16k[4], raw16k[4] > 3.2f);

        String finish = GpuRawProcessor.selectFinishFragmentShader(false);
        assertTrue(finish.contains("0.095"));
        assertTrue(finish.contains("ivec2( 4,  0)"));

        // YUV C1 piecewise HDR+ lift: boosts midtones meaningfully while keeping bright highlights unclipped
        int w = 64, h = 48;
        byte[] yPlane = new byte[w * h];
        byte[] uvPlane = new byte[(w / 2) * (h / 2) * 2];
        for (int i = 0; i < uvPlane.length; i++) uvPlane[i] = (byte) 128;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                yPlane[y * w + x] = (x < w / 2) ? ((y < h / 2) ? (byte) 45 : (byte) 80) : (byte) 235;
            }
        }
        List<YuvProcessor.YuvFrameSnapshot> frame = new ArrayList<>();
        frame.add(new YuvProcessor.YuvFrameSnapshot(yPlane, uvPlane, w, h, 1000L, 10_000_000L, 800));
        int[] basePx = YuvProcessor.mergeAndDevelopYuvPixelsCpu(frame, 0f, 0, 1000L);
        int[] liftPx = YuvProcessor.mergeAndDevelopYuvPixelsCpu(frame, 1.05f, 0, 1000L);
        int shBase = (basePx[(h / 4) * w + (w / 4)] >> 8) & 0xFF;
        int shLift = (liftPx[(h / 4) * w + (w / 4)] >> 8) & 0xFF;
        int midBase = (basePx[(h * 3 / 4) * w + (w / 4)] >> 8) & 0xFF;
        int midLift = (liftPx[(h * 3 / 4) * w + (w / 4)] >> 8) & 0xFF;
        int hiLift = (liftPx[(h / 2) * w + (w * 3 / 4)] >> 8) & 0xFF;
        assertTrue("Shadow-aware C1 lift should raise deep shadow from " + shBase + " to >= 64, got " + shLift,
                shLift >= 64);
        assertTrue("C1 lift should raise midtone from " + midBase + " to > " + (midBase + 25) + ", got " + midLift,
                midLift > midBase + 25);
        assertTrue("C1 shoulder should keep highlight < 252, got " + hiLift, hiLift < 252 && hiLift >= 235);
    }

    @Test
    public void warmSaturatedHighlightPreservesWarmHueWithoutCyanInversion() {
        int w = 24, h = 24;
        short[] warmBayer = buildSolidColorBayer16(w, h, RawProcessor.CFA_RGGB, 0.992f, 0.72f, 0.28f);
        float[] wb = {1.8f, 1.0f, 1.6f};
        float[] idCcm = {1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};
        RawProcessor.RawMetadata meta = new RawProcessor.RawMetadata(
                RawProcessor.CFA_RGGB, 65535, new float[]{0f, 0f, 0f, 0f}, wb, idCcm, null, 0, 0, 2e-5, 2.5e-7, 0f);
        int[] px = RawProcessor.developToArgbPixelsCpu(warmBayer, w, h, 0, 0, w, h, meta, 0);
        int center = px[(h / 2) * w + (w / 2)];
        int r = (center >> 16) & 0xFF;
        int g = (center >> 8) & 0xFF;
        int b = center & 0xFF;
        assertTrue("Warm highlight must retain warm R > G > B without cyan shift: R=" + r + " G=" + g + " B=" + b,
                r >= 220 && r > g + 15 && g > b + 35);
    }

    @Test
    public void dualExposureHdrMergePreservesFloodlightTierSeparation() {
        final int w = 160;
        final int h = 120;
        final int whiteLevel = 1023;
        final float[] bl = {64f, 64f, 64f, 64f};

        List<RawProcessor.RawFrameSnapshot> snaps = new ArrayList<>(4);
        for (int k = 0; k < 4; k++) {
            boolean isShortAnchor = (k == 3);
            long expNs = isShortAnchor ? 3_180_000L : 10_000_000L;
            byte[] le16 = new byte[w * h * 2];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    double sig;
                    if (y >= 40 && y < 70 && x >= 40 && x < 120) {
                        boolean isGap = (y >= 51 && y < 59);
                        if (isShortAnchor) {
                            sig = isGap ? 0.16 : 0.78;
                        } else {
                            // Base -0.85EV frames completely saturate across bars + gap flare
                            sig = 1.0;
                        }
                    } else if (y >= 78 && y < 110 && x >= 16 && x < 144) {
                        boolean checker = (((x / 8) + (y / 8)) & 1) == 0;
                        sig = isShortAnchor ? (checker ? 0.22 : 0.06) : (checker ? 0.68 : 0.18);
                    } else {
                        sig = isShortAnchor ? 0.06 : 0.18;
                    }
                    double rawDn = 64.0 + Math.max(0.0, Math.min(1.0, sig)) * (whiteLevel - 64);
                    int code = Math.max(0, Math.min(whiteLevel, (int) Math.round(rawDn)));
                    int off = (y * w + x) * 2;
                    le16[off] = (byte) (code & 0xFF);
                    le16[off + 1] = (byte) ((code >>> 8) & 0xFF);
                }
            }
            snaps.add(new RawProcessor.RawFrameSnapshot(le16, w, h, (k + 1) * 33_000_000L, expNs, 800));
        }

        RawProcessor.RawMetadata meta = new RawProcessor.RawMetadata(
                RawProcessor.CFA_RGGB, whiteLevel, bl,
                new float[]{1f, 1f, 1f},
                new float[]{1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f},
                null, 0, 0, 3e-4, 2.5e-4, 0.85f);

        short[] merged = RawProcessor.mergeRawFrames(snaps, meta);
        int bar1 = merged[46 * w + 80] & 0xFFFF;
        int gap = merged[55 * w + 80] & 0xFFFF;
        int bar2 = merged[64 * w + 80] & 0xFFFF;
        assertTrue("Short -2.5EV anchor frame must recover gap contrast between floodlight tiers: bar1="
                + bar1 + ", gap=" + gap + ", bar2=" + bar2,
                bar1 > gap + 12000 && bar2 > gap + 12000);
    }

    @Test
    public void gpuAlignShadersDeclareAllReferencedUniforms() {
        String yuvAlign = GpuYuvProcessor.getYuvAlignShaderSource();
        String[] requiredUniforms = {
                "uniform ivec2 uSize;",
                "uniform int uRefIdx;",
                "uniform int uAltIdx;",
                "uniform ivec2 uGlobalShift;",
                "uniform float uAltExpScale;"
        };
        for (String decl : requiredUniforms) {
            assertTrue("Missing YUV align uniform declaration: " + decl, yuvAlign.contains(decl));
        }
        int declIdx = yuvAlign.indexOf("uniform float uAltExpScale;");
        int useIdx = yuvAlign.indexOf("if (uAltExpScale");
        assertTrue("uAltExpScale must be declared before use in CS_YUV_ALIGN_LOCAL", declIdx >= 0 && useIdx > declIdx);

        String rawAlign = GpuRawProcessor.getAlignShaderSource();
        assertTrue("RAW align shader must declare uAltExpScale", rawAlign.contains("uniform float uAltExpScale;"));
        assertTrue("YUV align shader must use anti-aliased 2x2 sampling and sub-pixel vec2 output",
                yuvAlign.contains("sampleBox2x2") && yuvAlign.contains("sZeroCost") && yuvAlign.contains("vec2 outShifts[];"));

        String yuvMergeY = GpuYuvProcessor.getYuvFreqMergeShaderSource();
        assertTrue("YUV Y merge shader must support sub-pixel Catmull-Rom drizzle and sharpness weighting",
                yuvMergeY.contains("uniform ivec2 uOutSize;")
                        && yuvMergeY.contains("uniform float uFrameWeight[8];")
                        && yuvMergeY.contains("sampleCatmullRomY"));

        String yuvMergeUv = GpuYuvProcessor.getYuvMergeUvShaderSource();
        assertTrue("YUV UV merge shader must declare uInUvSize and uFrameWeight",
                yuvMergeUv.contains("uniform ivec2 uInUvSize;") && yuvMergeUv.contains("uniform float uFrameWeight[8];"));

        // Non-ISZ preserves 100% native ISP chroma sharpness <= ISO 800;
        // ISZ activates gentle bilateral chroma cleaning from base ISO plus step-edge dehalo & 5x5 flat smoothing.
        float[] iszIso400 = GpuYuvProcessor.computeYuvNoiseParams(400, true, 4);
        float[] iszIso800 = GpuYuvProcessor.computeYuvNoiseParams(800, true, 4);
        float[] nonIsz400 = GpuYuvProcessor.computeYuvNoiseParams(400, false, 4);
        assertEquals(0.0f, nonIsz400[2], 1e-6f);
        assertTrue("ISZ must activate base-ISO bilateral chroma cleaning", iszIso400[2] > 0.40f && iszIso800[2] > 0.40f);
        assertTrue("ISZ sharpenAmount must be gentler than 1x to prevent double sharpening", iszIso400[3] < nonIsz400[3]);
        assertTrue("ISZ must activate flat-area grain cleanup and step-edge dehalo", iszIso400[5] > 0.50f && iszIso400[7] > 0.80f);
        assertEquals(0.0f, nonIsz400[5], 1e-6f);
        assertEquals(0.0f, nonIsz400[7], 1e-6f);
    }

    @Test
    public void yuvPatchMergePreservesSinglePixelIszDetailWhileReducingFlatNoise() {
        int w = 96;
        int h = 72;
        byte[] uvNeutral = new byte[(w / 2) * (h / 2) * 2];
        java.util.Arrays.fill(uvNeutral, (byte) 128);
        Random rng = new Random(2026L);
        List<YuvProcessor.YuvFrameSnapshot> frames = new ArrayList<>();
        for (int k = 0; k < 4; k++) {
            byte[] yBuf = new byte[w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int base;
                    if (x >= 24 && x < 72 && y >= 20 && y < 52) {
                        // Fine 1-pixel ISZ remosaic micro-stripes (subtle 14-level contrast)
                        base = ((x + y) & 1) == 0 ? 135 : 121;
                    } else {
                        base = 128;
                    }
                    int n = (k == 0 && x >= 24 && x < 72 && y >= 20 && y < 52)
                            ? 0
                            : (int) Math.round(rng.nextGaussian() * 4.5);
                    yBuf[y * w + x] = (byte) Math.max(0, Math.min(255, base + n));
                }
            }
            frames.add(new YuvProcessor.YuvFrameSnapshot(yBuf, uvNeutral.clone(), w, h, 1000L + k, 8_000_000L, 400));
        }
        int[] merged = YuvProcessor.mergeAndDevelopYuvPixelsCpu(frames, 0f, 0, 1000L);
        double hiSum = 0.0, loSum = 0.0;
        int hiCnt = 0, loCnt = 0;
        for (int y = 24; y < 48; y++) {
            for (int x = 28; x < 68; x++) {
                int lum = (merged[y * w + x] >> 8) & 0xFF;
                if (((x + y) & 1) == 0) {
                    hiSum += lum;
                    hiCnt++;
                } else {
                    loSum += lum;
                    loCnt++;
                }
            }
        }
        double contrast = (hiSum / hiCnt) - (loSum / loCnt);
        assertTrue("1px ISZ micro-detail contrast must stay >= 12.0 levels (no spatial wipeout), got " + contrast,
                contrast >= 12.0);
    }

    @Test
    public void uvSwapDetectorFixesSwappedRedYellowSceneAcrossOrientationsWithoutFalsePositives() {
        int w = 96;
        int h = 72;
        int refW = 36;
        int refH = 36;

        // 1. Bottle scene: red bottle + yellow banner + green leaf + neutral white background
        byte[] previewRgba = buildTestSceneRgba(refW, refH, false);
        YuvProcessor.PreviewColorRef previewRef = YuvProcessor.PreviewColorRef.fromRgbaBytes(previewRgba, refW, refH);
        assertTrue(previewRef != null);

        byte[] previewRgbaRot = rotate90AndFlipRgba(previewRgba, refW, refH);
        YuvProcessor.PreviewColorRef previewRefRot = YuvProcessor.PreviewColorRef.fromRgbaBytes(previewRgbaRot, refH, refW);

        // Swapped burst (including one dim frame)
        List<YuvProcessor.YuvFrameSnapshot> swappedBurst = new ArrayList<>();
        swappedBurst.add(buildSceneYuvSnapshot(w, h, true, 1.0f, 1000L));
        swappedBurst.add(buildSceneYuvSnapshot(w, h, true, 1.0f, 2000L));
        swappedBurst.add(buildSceneYuvSnapshot(w, h, true, 0.05f, 3000L)); // very dark frame

        YuvProcessor.UvSwapFixResult fixRes = YuvProcessor.fixUvSwapAgainstPreview(swappedBurst, previewRefRot);
        assertEquals(3, fixRes.totalFrames);
        assertEquals(3, fixRes.swappedFrames);
        assertTrue("Expected negative swap-axis cosine, got " + fixRes.sampleCos, fixRes.sampleCos < -0.70f);

        int[] fixedRgb = YuvProcessor.mergeAndDevelopYuvPixelsCpu(swappedBurst.subList(0, 2), 0f, 0, 1000L);
        int redPx = fixedRgb[(h / 4) * w + (w / 4)]; // red region
        int rRed = (redPx >> 16) & 0xFF;
        int bRed = redPx & 0xFF;
        assertTrue("Red region must recover R >> B after fix, R=" + rRed + " B=" + bRed, rRed > bRed + 70);
        int yelPx = fixedRgb[(h / 4) * w + (w * 3 / 4)]; // yellow region
        int rYel = (yelPx >> 16) & 0xFF;
        int gYel = (yelPx >> 8) & 0xFF;
        int bYel = yelPx & 0xFF;
        assertTrue("Yellow region must recover R,G >> B after fix", rYel > 150 && gYel > 140 && bYel < 100);

        // 2. Normal unswapped burst must NOT be modified
        List<YuvProcessor.YuvFrameSnapshot> normalBurst = new ArrayList<>();
        normalBurst.add(buildSceneYuvSnapshot(w, h, false, 1.0f, 1000L));
        normalBurst.add(buildSceneYuvSnapshot(w, h, false, 1.0f, 2000L));
        YuvProcessor.UvSwapFixResult okRes = YuvProcessor.fixUvSwapAgainstPreview(normalBurst, previewRefRot);
        assertEquals(0, okRes.swappedFrames);
        assertEquals(2, okRes.confirmedNormal);
        assertTrue("Expected positive swap-axis cosine, got " + okRes.sampleCos, okRes.sampleCos > 0.70f);

        // 3. Neutral grey / green-only scene must have zero false positives
        byte[] greenRgba = buildTestSceneRgba(refW, refH, true);
        YuvProcessor.PreviewColorRef greenRef = YuvProcessor.PreviewColorRef.fromRgbaBytes(greenRgba, refW, refH);
        List<YuvProcessor.YuvFrameSnapshot> greenBurst = new ArrayList<>();
        greenBurst.add(buildGreenNeutralYuvSnapshot(w, h, 1000L));
        YuvProcessor.UvSwapFixResult greenRes = YuvProcessor.fixUvSwapAgainstPreview(greenBurst, greenRef);
        assertEquals(0, greenRes.swappedFrames);

        // 4. Equal-area 50% red / 50% blue scene (global mean Cr-Cb == 0) must still detect via luma lock
        byte[] splitRgba = buildHalfRedHalfBlueRgba(refW, refH);
        YuvProcessor.PreviewColorRef splitRef = YuvProcessor.PreviewColorRef.fromRgbaBytes(splitRgba, refW, refH);
        List<YuvProcessor.YuvFrameSnapshot> splitSwapped = new ArrayList<>();
        splitSwapped.add(buildHalfRedHalfBlueYuvSnapshot(w, h, true, 1000L));
        YuvProcessor.UvSwapFixResult splitRes = YuvProcessor.fixUvSwapAgainstPreview(splitSwapped, splitRef);
        assertEquals(1, splitRes.swappedFrames);
        assertTrue("Luma-locked split scene must detect swap", splitRes.sampleCos < -0.70f);
    }

    private static byte[] buildTestSceneRgba(int w, int h, boolean greenOnly) {
        byte[] out = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r, g, b;
                if (greenOnly) {
                    boolean isLeaf = x < w / 2;
                    r = isLeaf ? 60 : 190;
                    g = isLeaf ? 160 : 190;
                    b = isLeaf ? 60 : 190;
                } else if (y < h / 2 && x < w / 2) {
                    r = 195; g = 65; b = 65; // bright red label (Y ~ 0.41)
                } else if (y < h / 2 && x >= w / 2) {
                    r = 225; g = 205; b = 30; // bright yellow banner (Y ~ 0.77)
                } else if (y >= h / 2 && x < w / 2) {
                    r = 65; g = 155; b = 65; // green leaf (Y ~ 0.47)
                } else {
                    r = 210; g = 210; b = 210; // white bottle (Y ~ 0.82)
                }
                int idx = (y * w + x) * 4;
                out[idx] = (byte) r;
                out[idx + 1] = (byte) g;
                out[idx + 2] = (byte) b;
                out[idx + 3] = (byte) 255;
            }
        }
        return out;
    }

    private static byte[] rotate90AndFlipRgba(byte[] src, int w, int h) {
        byte[] dst = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int dx = y;
                int dy = x;
                int sIdx = (y * w + x) * 4;
                int dIdx = (dy * h + dx) * 4;
                dst[dIdx] = src[sIdx];
                dst[dIdx + 1] = src[sIdx + 1];
                dst[dIdx + 2] = src[sIdx + 2];
                dst[dIdx + 3] = src[sIdx + 3];
            }
        }
        return dst;
    }

    private static YuvProcessor.YuvFrameSnapshot buildSceneYuvSnapshot(int w, int h, boolean swapUv, float scale, long tsNs) {
        byte[] yPlane = new byte[w * h];
        byte[] uvPlane = new byte[(w / 2) * (h / 2) * 2];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r, g, b;
                if (y < h / 2 && x < w / 2) {
                    r = 195; g = 65; b = 65;
                } else if (y < h / 2 && x >= w / 2) {
                    r = 225; g = 205; b = 30;
                } else if (y >= h / 2 && x < w / 2) {
                    r = 65; g = 155; b = 65;
                } else {
                    r = 210; g = 210; b = 210;
                }
                float rf = (r / 255.0f) * scale;
                float gf = (g / 255.0f) * scale;
                float bf = (b / 255.0f) * scale;
                float yv = 0.299f * rf + 0.587f * gf + 0.114f * bf;
                yPlane[y * w + x] = (byte) Math.max(0, Math.min(255, Math.round(yv * 255.0f)));
                if ((x & 1) == 0 && (y & 1) == 0) {
                    float cb = -0.168736f * rf - 0.331264f * gf + 0.5f * bf + 0.5f;
                    float cr = 0.5f * rf - 0.418688f * gf - 0.081312f * bf + 0.5f;
                    int cbB = Math.max(0, Math.min(255, Math.round(cb * 255.0f)));
                    int crB = Math.max(0, Math.min(255, Math.round(cr * 255.0f)));
                    int uvIdx = ((y / 2) * (w / 2) + (x / 2)) * 2;
                    uvPlane[uvIdx] = (byte) (swapUv ? crB : cbB);
                    uvPlane[uvIdx + 1] = (byte) (swapUv ? cbB : crB);
                }
            }
        }
        return new YuvProcessor.YuvFrameSnapshot(yPlane, uvPlane, w, h, tsNs, 8_000_000L, 400);
    }

    private static YuvProcessor.YuvFrameSnapshot buildGreenNeutralYuvSnapshot(int w, int h, long tsNs) {
        byte[] yPlane = new byte[w * h];
        byte[] uvPlane = new byte[(w / 2) * (h / 2) * 2];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean isLeaf = x < w / 2;
                float rf = (isLeaf ? 60 : 190) / 255.0f;
                float gf = (isLeaf ? 160 : 190) / 255.0f;
                float bf = (isLeaf ? 60 : 190) / 255.0f;
                yPlane[y * w + x] = (byte) Math.round((0.299f * rf + 0.587f * gf + 0.114f * bf) * 255.0f);
                if ((x & 1) == 0 && (y & 1) == 0) {
                    int cbB = Math.round((-0.168736f * rf - 0.331264f * gf + 0.5f * bf + 0.5f) * 255.0f);
                    int crB = Math.round((0.5f * rf - 0.418688f * gf - 0.081312f * bf + 0.5f) * 255.0f);
                    int uvIdx = ((y / 2) * (w / 2) + (x / 2)) * 2;
                    uvPlane[uvIdx] = (byte) cbB;
                    uvPlane[uvIdx + 1] = (byte) crB;
                }
            }
        }
        return new YuvProcessor.YuvFrameSnapshot(yPlane, uvPlane, w, h, tsNs, 8_000_000L, 400);
    }

    private static byte[] buildHalfRedHalfBlueRgba(int w, int h) {
        byte[] out = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean isRed = x < w / 2;
                int idx = (y * w + x) * 4;
                out[idx] = (byte) (isRed ? 220 : 40);
                out[idx + 1] = (byte) 70;
                out[idx + 2] = (byte) (isRed ? 40 : 220);
                out[idx + 3] = (byte) 255;
            }
        }
        return out;
    }

    private static YuvProcessor.YuvFrameSnapshot buildHalfRedHalfBlueYuvSnapshot(int w, int h, boolean swapUv, long tsNs) {
        byte[] yPlane = new byte[w * h];
        byte[] uvPlane = new byte[(w / 2) * (h / 2) * 2];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean isRed = x < w / 2;
                float rf = (isRed ? 220 : 40) / 255.0f;
                float gf = 70 / 255.0f;
                float bf = (isRed ? 40 : 220) / 255.0f;
                yPlane[y * w + x] = (byte) Math.round((0.299f * rf + 0.587f * gf + 0.114f * bf) * 255.0f);
                if ((x & 1) == 0 && (y & 1) == 0) {
                    int cbB = Math.round((-0.168736f * rf - 0.331264f * gf + 0.5f * bf + 0.5f) * 255.0f);
                    int crB = Math.round((0.5f * rf - 0.418688f * gf - 0.081312f * bf + 0.5f) * 255.0f);
                    int uvIdx = ((y / 2) * (w / 2) + (x / 2)) * 2;
                    uvPlane[uvIdx] = (byte) (swapUv ? crB : cbB);
                    uvPlane[uvIdx + 1] = (byte) (swapUv ? cbB : crB);
                }
            }
        }
        return new YuvProcessor.YuvFrameSnapshot(yPlane, uvPlane, w, h, tsNs, 8_000_000L, 400);
    }
}

package com.phonebird.tele;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class StabMathTest {

    @Test
    public void focalPxMatches230mmFormulaAndPortraitUsesMaxEdge() {
        float fPx = StabMath.computeFocalPx(1920f, 230f);
        assertEquals(12763.006f, fPx, 1.0f);

        float fPxPortrait = StabMath.computeFocalPx(1080f, 1920f, 230f);
        assertEquals(12763.006f, fPxPortrait, 1.0f);
    }

    @Test
    public void viewportRectFitsAspectsInPortraitAndLandscape() {
        int[] r = new int[4];

        // Portrait 1080x2400 with 4:3 -> 1080x1440 centered
        StabMath.computeViewportRect(1080, 2400, 4f / 3f, true, r);
        assertEquals(0, r[0]);
        assertEquals(480, r[1]);
        assertEquals(1080, r[2]);
        assertEquals(1440, r[3]);

        // Landscape 2400x1080 with 4:3 -> 1440x1080 centered
        StabMath.computeViewportRect(2400, 1080, 4f / 3f, false, r);
        assertEquals(480, r[0]);
        assertEquals(0, r[1]);
        assertEquals(1440, r[2]);
        assertEquals(1080, r[3]);

        // Portrait 1080x2400 with 1:1 -> 1080x1080 centered
        StabMath.computeViewportRect(1080, 2400, 1.0f, true, r);
        assertEquals(0, r[0]);
        assertEquals(660, r[1]);
        assertEquals(1080, r[2]);
        assertEquals(1080, r[3]);

        // Landscape 2400x1080 with 21:9 -> height constrained or width constrained even dims
        StabMath.computeViewportRect(2400, 1080, 21f / 9f, false, r);
        assertTrue(r[2] <= 2400 && r[3] <= 1080);
        assertEquals(0, r[2] % 2);
        assertEquals(0, r[3] % 2);
        assertEquals(21f / 9f, (float) r[2] / (float) r[3], 0.02f);
    }

    @Test
    public void extractApp1ExifBlockParsesValidJpegSegment() {
        byte[] exifPayload = "Exif\0\0II*\0\b\0\0\0".getBytes(StandardCharsets.US_ASCII);
        int segLen = exifPayload.length + 2;
        byte[] fakeJpeg = new byte[2 + 2 + 2 + exifPayload.length + 2];
        fakeJpeg[0] = (byte) 0xFF;
        fakeJpeg[1] = (byte) 0xD8; // SOI
        fakeJpeg[2] = (byte) 0xFF;
        fakeJpeg[3] = (byte) 0xE1; // APP1
        fakeJpeg[4] = (byte) ((segLen >>> 8) & 0xFF);
        fakeJpeg[5] = (byte) (segLen & 0xFF);
        System.arraycopy(exifPayload, 0, fakeJpeg, 6, exifPayload.length);
        fakeJpeg[fakeJpeg.length - 2] = (byte) 0xFF;
        fakeJpeg[fakeJpeg.length - 1] = (byte) 0xD9; // EOI

        byte[] extracted = ExifHelper.extractApp1ExifBlock(fakeJpeg);
        assertNotNull(extracted);
        assertArrayEquals(exifPayload, extracted);

        assertNull(ExifHelper.extractApp1ExifBlock(new byte[]{0, 1, 2, 3}));
    }

    @Test
    public void ringBufferInterpolationAndBounds() {
        int cap = 8;
        long[] ts = new long[cap];
        double[] th0 = new double[cap];
        double[] th1 = new double[cap];
        double[] th2 = new double[cap];
        double[] s0 = new double[cap];
        double[] s1 = new double[cap];
        double[] s2 = new double[cap];

        int writePos = 0;
        int count = 0;
        for (int i = 0; i < 10; i++) {
            ts[writePos] = (i + 1) * 1000L;
            th0[writePos] = i * 0.01;
            th1[writePos] = -i * 0.02;
            th2[writePos] = i * 0.005;
            s0[writePos] = 0.0;
            s1[writePos] = 0.0;
            s2[writePos] = 0.0;
            writePos = (writePos + 1) % cap;
            if (count < cap) count++;
        }
        double[] out = new double[3];
        assertTrue(StabMath.interpolateShake(ts, th0, th1, th2, s0, s1, s2, writePos, count, cap, 3500L, out));
        assertEquals(0.025, out[0], 1e-6);
        assertEquals(-0.050, out[1], 1e-6);
        assertEquals(0.0125, out[2], 1e-6);

        assertTrue(StabMath.interpolateShake(ts, th0, th1, th2, s0, s1, s2, writePos, count, cap, 25000L, out));
        assertEquals(0.09, out[0], 1e-6);

        assertTrue(StabMath.interpolateShake(ts, th0, th1, th2, s0, s1, s2, writePos, count, cap, 100L, out));
        assertEquals(0.02, out[0], 1e-6);

        assertFalse(StabMath.interpolateShake(ts, th0, th1, th2, s0, s1, s2, 0, 0, cap, 100L, out));
        assertEquals(0.0, out[0], 1e-9);
    }

    @Test
    public void correctionHardClampsToMarginsAndRespectsEisOff() {
        float[] margins = new float[2];
        StabMath.computeMargins(1920f, 1080f, 2400f, 1080f, 1.6f, margins);
        float mx = margins[0];
        float my = margins[1];
        assertTrue(mx > 0f && my > 0f);

        float[] corr = new float[3];
        StabMath.computeCorrection(0.5, -0.5, 0.01, 12763f, 3.5f, 1.0f, mx, my, false, false, false, false, corr);
        assertEquals(mx, corr[0], 1e-3f);
        assertEquals(my, corr[1], 1e-3f);

        StabMath.computeCorrection(0.5, -0.5, 0.01, 12763f, 3.5f, 1.0f, mx, my, true, false, false, false, corr);
        assertEquals(0f, corr[0], 1e-6f);
        assertEquals(0f, corr[1], 1e-6f);
        assertEquals(0f, corr[2], 1e-6f);
    }

    @Test
    public void landscapeRot90PanRightProducesPositiveTx() {
        float[] mapped = new float[3];
        StabMath.mapGyroToScreen(-0.1f, 0f, 0f, 90, mapped);
        assertTrue("Expected omega_sy < 0 when panning right in ROT_90", mapped[1] < 0f);

        double[] theta = new double[3];
        double[] s = new double[3];
        float[] prev = new float[]{mapped[0], mapped[1], mapped[2]};
        StabMath.stepIntegrator(theta, s, prev, mapped, 0.02, 0.5, 12763f, 3.5f, 400f, 300f);
        double shakeSy = theta[1] - s[1];
        assertTrue(shakeSy < 0.0);

        float[] corr = new float[3];
        StabMath.computeCorrection(theta[0] - s[0], shakeSy, theta[2] - s[2],
                12763f, 3.5f, 1.0f, 400f, 300f, false, false, false, false, corr);
        assertTrue("Expected positive tx correction to counter leftward image shift", corr[0] > 0f);
    }

    @Test
    public void softClampTracksDuringSustainedPan() {
        double[] theta = new double[3];
        double[] s = new double[3];
        float[] prev = new float[]{0f, -1.0f, 0f};
        float[] curr = new float[]{0f, -1.0f, 0f};
        float fPx = 12763f;
        float gain = 3.5f;
        float mx = 300f;
        for (int i = 0; i < 50; i++) {
            StabMath.stepIntegrator(theta, s, prev, curr, 0.01, 4.0, fPx, gain, mx, 300f);
        }
        double limX = 0.85 * mx / (fPx * gain);
        assertEquals(limX, Math.abs(theta[1] - s[1]), 1e-6);
    }

    @Test
    public void jpegCropRectMatchesCenterAndClampsInsideImage() {
        int[] rect = new int[4];
        StabMath.computeJpegCropRect(4000, 3000, 1920f, 1080f, 2400f, 1080f, 1.6f, 100f, 50f, rect);
        float k = 1.6f * (2400f / 1920f);
        float s = 4000f / 1920f;
        int expectedW = Math.round((2400f / k) * s) & ~1;
        int expectedH = Math.round((1080f / k) * s) & ~1;
        assertEquals(expectedW, rect[2] - rect[0]);
        assertEquals(expectedH, rect[3] - rect[1]);
        float expectedCx = (960f - 100f) * s;
        float expectedCy = 1500f + 50f * s;
        assertEquals(expectedCx, (rect[0] + rect[2]) * 0.5f, 2.0f);
        assertEquals(expectedCy, (rect[1] + rect[3]) * 0.5f, 2.0f);
        assertTrue(rect[0] >= 0 && rect[1] >= 0 && rect[2] <= 4000 && rect[3] <= 3000);
    }

    @Test
    public void tapToSensorNormalizedRoundTripsOrientation() {
        float[] norm = new float[2];
        StabMath.screenTapToSensorNormalized(1200f, 540f, 2400f, 1080f, 1920f, 1080f, 1.6f, 0f, 0f, 90, 90, norm);
        assertEquals(0.5f, norm[0], 1e-4f);
        assertEquals(0.5f, norm[1], 1e-4f);

        StabMath.screenTapToSensorNormalized(2000f, 100f, 2400f, 1080f, 1920f, 1080f, 1.6f, 0f, 0f, 90, 90, norm);
        assertTrue(norm[0] > 0.5f);
        assertTrue(norm[1] < 0.5f);
    }

    @Test
    public void jpegAspectCropPreservesFull43AndCropsOtherAspects() {
        int[] rect = new int[4];

        // Landscape 4096x3072 (4:3) -> full 12.58MP preserved
        StabMath.computeJpegAspectCropRect(4096, 3072, 4f / 3f, rect);
        assertArrayEquals(new int[]{0, 0, 4096, 3072}, rect);

        // Portrait 3072x4096 (4:3) -> full 12.58MP preserved
        StabMath.computeJpegAspectCropRect(3072, 4096, 4f / 3f, rect);
        assertArrayEquals(new int[]{0, 0, 3072, 4096}, rect);

        // Landscape 4096x3072 with 16:9 -> 4096x2304 centered
        StabMath.computeJpegAspectCropRect(4096, 3072, 16f / 9f, rect);
        assertEquals(4096, rect[2] - rect[0]);
        assertEquals(2304, rect[3] - rect[1]);
        assertEquals(0, rect[0]);
        assertEquals((3072 - 2304) / 2, rect[1]);

        // Landscape 4096x3072 with 3:2 -> width=4096, height=round(4096/1.5)&~1=2730
        StabMath.computeJpegAspectCropRect(4096, 3072, 1.5f, rect);
        assertEquals(4096, rect[2] - rect[0]);
        assertEquals(2730, rect[3] - rect[1]);

        // Portrait 3072x4096 with 1:1 -> 3072x3072 centered
        StabMath.computeJpegAspectCropRect(3072, 4096, 1.0f, rect);
        assertEquals(3072, rect[2] - rect[0]);
        assertEquals(3072, rect[3] - rect[1]);
        assertEquals(0, rect[0]);
        assertEquals((4096 - 3072) / 2, rect[1]);
    }


    @Test
    public void zoomedTapNormalizesIntoCenterSubregion() {
        float[] out = new float[2];
        // 1x leaves normalized coords unchanged
        StabMath.applyZoomToSensorNormalized(0.25f, 0.75f, 1.0f, out);
        assertEquals(0.25f, out[0], 1e-5f);
        assertEquals(0.75f, out[1], 1e-5f);

        // 2x maps [0..1] into [0.25..0.75]
        StabMath.applyZoomToSensorNormalized(1.0f, 0.0f, 2.0f, out);
        assertEquals(0.75f, out[0], 1e-5f);
        assertEquals(0.25f, out[1], 1e-5f);

        // 4x maps [0..1] into [0.375..0.625]
        StabMath.applyZoomToSensorNormalized(0.0f, 1.0f, 4.0f, out);
        assertEquals(0.375f, out[0], 1e-5f);
        assertEquals(0.625f, out[1], 1e-5f);
    }

    @Test
    public void fourByThreeStreamGivesFreeVerticalMarginFor16By9Video() {
        float[] margins = new float[2];
        // 4096x3072 stream recorded into 1920x1080 (16:9) at cropZ=1.0 -> 384px free vertical margin
        StabMath.computeMargins(4096f, 3072f, 1920f, 1080f, 1.0f, margins);
        assertEquals(0f, margins[0], 1e-3f);
        assertEquals(384f, margins[1], 1e-2f);
    }



    @Test
    public void shutterStopsAscendingEvThirdStopsAndOppoFocusScale() {
        long[] shStops = StabParams.SHUTTER_NS_STOPS;
        assertEquals(125_000L, shStops[0]);
        assertEquals(1_000_000_000L, shStops[shStops.length - 1]);
        for (int i = 1; i < shStops.length; i++) {
            assertTrue("Shutter stops must ascend at index " + i, shStops[i] > shStops[i - 1]);
        }

        assertEquals(19, StabParams.EV_STOP_COUNT);
        for (int i = 0; i < StabParams.EV_STOP_COUNT; i++) {
            float ev = StabParams.evFromThirdIndex(i);
            assertEquals(i, StabParams.nearestEvThirdIndex(ev));
            String formatted = StabParams.formatEvThirdStop(ev);
            assertTrue("Unexpected EV format: " + formatted,
                    formatted.endsWith(".0") || formatted.endsWith(".3") || formatted.endsWith(".7"));
            assertFalse(formatted.endsWith(".2") || formatted.endsWith(".5") || formatted.endsWith(".8"));
        }
        assertEquals("+0.3", StabParams.formatEvThirdStop(0.2f));
        assertEquals("+0.7", StabParams.formatEvThirdStop(0.5f));
        assertEquals("-0.7", StabParams.formatEvThirdStop(-0.8f));
        assertEquals("0.0", StabParams.formatEvThirdStop(0.04f));

        float minFocus = 0.8333333f;
        assertEquals(0.0f, StabParams.focusDioptersToNormalized(minFocus, minFocus), 1e-5f);
        assertEquals(1.0f, StabParams.focusDioptersToNormalized(0.0f, minFocus), 1e-5f);
        assertEquals(0.08f, StabParams.focusDioptersToNormalized(0.92f * minFocus, minFocus), 1e-4f);
        assertEquals(1.0f, StabParams.focusDioptersToNormalized(-1.0f, minFocus), 1e-5f);
        assertEquals(0.0f, StabParams.focusDioptersToNormalized(minFocus + 2.0f, minFocus), 1e-5f);
        float rtDist = StabParams.focusNormalizedToDiopters(0.37f, minFocus);
        assertEquals(0.37f, StabParams.focusDioptersToNormalized(rtDist, minFocus), 1e-4f);
        assertEquals(1.0f, StabParams.focusDioptersToNormalized(0.5f, 0f), 1e-5f);
        assertEquals(0.0f, StabParams.focusNormalizedToDiopters(0.5f, 0f), 1e-5f);
    }

    @Test
    public void hdrBracketComputesEvStepsAndHandheldCap() {
        int[] iso = new int[3];
        long[] exp = new long[3];
        StabMath.computeHdrBracketExposure(
                400, 10_000_000L,
                50, 6400,
                100_000L, 1_000_000_000L,
                iso, exp);

        assertEquals(400, iso[1]);
        assertEquals(10_000_000L, exp[1]);

        double midProd = iso[1] * (double) exp[1];
        double shortRatio = (iso[0] * (double) exp[0]) / midProd;
        double longRatio = (iso[2] * (double) exp[2]) / midProd;
        assertEquals(400, iso[0]);
        assertEquals(400, iso[2]);
        assertTrue("Short ratio should be ~0.308, got " + shortRatio, shortRatio > 0.29 && shortRatio < 0.32);
        assertTrue("Long ratio should be ~2.46, got " + longRatio, longRatio > 2.40 && longRatio < 2.52);

        // Slow base shutter 30ms: +1.3EV (73.8ms) caps handheld shutter at 40ms and boosts ISO
        StabMath.computeHdrBracketExposure(
                200, 30_000_000L,
                50, 6400,
                100_000L, 1_000_000_000L,
                iso, exp);
        assertEquals(40_000_000L, exp[2]);
        assertTrue("Expected ISO overflow > 340, got " + iso[2], iso[2] >= 350 && iso[2] <= 385);
    }

    @Test
    public void evShiftedExposureShiftsIsoFirstAndCapsCleanly() {
        int[] iso = new int[1];
        long[] exp = new long[1];

        StabMath.computeEvShiftedExposure(
                400, 10_000_000L, +1.0f,
                50, 1600, 100_000L, 500_000_000L, 40_000_000L,
                iso, exp);
        assertEquals(800, iso[0]);
        assertEquals(10_000_000L, exp[0]);

        StabMath.computeEvShiftedExposure(
                400, 10_000_000L, -1.0f,
                50, 1600, 100_000L, 500_000_000L, 40_000_000L,
                iso, exp);
        assertEquals(200, iso[0]);
        assertEquals(10_000_000L, exp[0]);

        // +3.0 EV (8x): ISO caps at 1600 (4x), shutter doubles to 20ms
        StabMath.computeEvShiftedExposure(
                400, 10_000_000L, +3.0f,
                50, 1600, 100_000L, 500_000_000L, 40_000_000L,
                iso, exp);
        assertEquals(1600, iso[0]);
        assertEquals(20_000_000L, exp[0]);

        // Extreme +6.0 EV clamps cleanly to maxIso & maxShCap
        StabMath.computeEvShiftedExposure(
                400, 10_000_000L, +6.0f,
                50, 1600, 100_000L, 500_000_000L, 40_000_000L,
                iso, exp);
        assertEquals(1600, iso[0]);
        assertEquals(40_000_000L, exp[0]);
    }

    @Test
    public void pickFpsRangePrefersVariableForPhotoAndFixedForVideo() {
        int[] lowers = {10, 15, 10, 10, 24, 10, 30, 10, 60};
        int[] uppers = {10, 15, 22, 24, 24, 30, 30, 60, 60};

        int photo60 = StabMath.pickFpsRangeIndex(lowers, uppers, 60, true);
        assertEquals(10, lowers[photo60]);
        assertEquals(60, uppers[photo60]);

        int photo30Zsl = StabMath.pickFpsRangeIndex(lowers, uppers, 30, true);
        assertEquals(10, lowers[photo30Zsl]);
        assertEquals(30, uppers[photo30Zsl]);

        int video60 = StabMath.pickFpsRangeIndex(lowers, uppers, 60, false);
        assertEquals(60, lowers[video60]);
        assertEquals(60, uppers[video60]);

        int video30 = StabMath.pickFpsRangeIndex(lowers, uppers, 30, false);
        assertEquals(30, lowers[video30]);
        assertEquals(30, uppers[video30]);
    }

    @Test
    public void aeLockForYuvBurstPolicyRespectsModeAndManualState() {
        assertTrue(StabMath.shouldUseAeLockForYuvBurst(StabParams.STACK_RAW_MFNR, false, false));
        assertFalse(StabMath.shouldUseAeLockForYuvBurst(StabParams.STACK_RAW_MFNR, true, false));
        assertFalse(StabMath.shouldUseAeLockForYuvBurst(StabParams.STACK_RAW_MFNR, false, true));
        assertFalse(StabMath.shouldUseAeLockForYuvBurst(StabParams.STACK_RAW_HDR_GCAM, false, false));
    }

    @Test
    public void fourWayCaptureOrientationProducesCorrectLandscapeAndPortraitOutput() {
        int sensorOrient = 90;
        // Portrait (displayRot=0 -> captureDevOrient=0)
        assertEquals(90, (sensorOrient + 0) % 360);
        // Landscape-Left (displayRot=90 -> captureDevOrient=270 -> jpegOrient=0, upright landscape)
        assertEquals(0, (sensorOrient + 270) % 360);
        // Reverse Portrait (displayRot=180 -> captureDevOrient=180 -> jpegOrient=270)
        assertEquals(270, (sensorOrient + 180) % 360);
        // Landscape-Right (displayRot=270 -> captureDevOrient=90 -> jpegOrient=180, upright landscape)
        assertEquals(180, (sensorOrient + 90) % 360);

        // Video encoder rotation decouples from previewRot: (360 - devOrient) % 360
        for (int devOrient : new int[]{0, 90, 180, 270}) {
            int encRot = (360 - devOrient) % 360;
            boolean wantPortrait = (devOrient == 0 || devOrient == 180);
            assertEquals(wantPortrait, (encRot % 180) == 0);
        }
    }


    @Test
    public void autoHighlightMeteringProtectsNightLightsAndStaysNeutralInDaylight() {
        float ev = 0f;
        for (int i = 0; i < 6; i++) {
            ev = LumaMeter.evaluateAutoHighlightEvStep(ev, 55.0, 0.006, 0.012);
        }
        assertTrue("Night floodlight scene should converge to <= -1.0 EV, got " + ev, ev <= -1.0f);

        float dayEv = 0f;
        for (int i = 0; i < 4; i++) {
            dayEv = LumaMeter.evaluateAutoHighlightEvStep(dayEv, 118.0, 0.002, 0.005);
        }
        assertEquals(0.0f, dayEv, 1e-5f);
    }




    @Test
    public void spliceExifApp1PreservesJfifApp0ReplacesOldExifAndKeepsScanBytes() {
        byte[] app0Payload = new byte[]{'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0, 1, 0, 0};
        byte[] oldExif = "Exif\0\0OLD_EXIF".getBytes(StandardCharsets.US_ASCII);
        byte[] newExif = "Exif\0\0NEW_EXIF_231".getBytes(StandardCharsets.US_ASCII);
        byte[] sosAndScan = new byte[]{
                (byte) 0xFF, (byte) 0xDA, 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00,
                0x12, 0x34, 0x56, 0x78, (byte) 0xFF, (byte) 0xD9
        };

        int app0Len = app0Payload.length + 2;
        int oldExifLen = oldExif.length + 2;
        java.io.ByteArrayOutputStream rawBuilder = new java.io.ByteArrayOutputStream();
        rawBuilder.write(0xFF);
        rawBuilder.write(0xD8);
        rawBuilder.write(0xFF);
        rawBuilder.write(0xE0);
        rawBuilder.write((app0Len >>> 8) & 0xFF);
        rawBuilder.write(app0Len & 0xFF);
        rawBuilder.write(app0Payload, 0, app0Payload.length);
        rawBuilder.write(0xFF);
        rawBuilder.write(0xE1);
        rawBuilder.write((oldExifLen >>> 8) & 0xFF);
        rawBuilder.write(oldExifLen & 0xFF);
        rawBuilder.write(oldExif, 0, oldExif.length);
        rawBuilder.write(sosAndScan, 0, sosAndScan.length);

        byte[] spliced = ExifHelper.spliceExifApp1IntoJpeg(rawBuilder.toByteArray(), newExif);
        assertArrayEquals(newExif, ExifHelper.extractApp1ExifBlock(spliced));
        // APP0 must still immediately follow SOI
        assertEquals(0xFF, spliced[2] & 0xFF);
        assertEquals(0xE0, spliced[3] & 0xFF);
        // Trailing scan + EOI must remain byte-for-byte identical
        byte[] tail = new byte[sosAndScan.length];
        System.arraycopy(spliced, spliced.length - sosAndScan.length, tail, 0, sosAndScan.length);
        assertArrayEquals(sosAndScan, tail);
    }

    @Test
    public void sliceStripBufferWritesContiguousRgbaStrips() {
        int outW = 4;
        int outH = 5;
        java.nio.ByteBuffer full = java.nio.ByteBuffer.allocateDirect(outW * outH * 4);
        int[] heights = {2, 2, 1};
        int y = 0;
        for (int stripH : heights) {
            java.nio.ByteBuffer slice = GpuPhotoProcessor.sliceStripBuffer(full, outW, y, stripH);
            assertEquals(outW * stripH * 4, slice.remaining());
            for (int i = 0; i < slice.capacity(); i++) {
                slice.put(i, (byte) (y + 1));
            }
            y += stripH;
        }
        full.limit(outW * outH * 4);
        full.position(0);
        assertEquals(1, full.get(0));
        assertEquals(1, full.get(outW * 2 * 4 - 1));
        assertEquals(3, full.get(outW * 2 * 4));
        assertEquals(5, full.get(outW * 4 * 4));
    }


    @Test
    public void timestampNormalizationAndTremorFilterAvoidRunawayOrBounce() {
        long nowMono = 10_000_000_000L;
        long sleepGap = 500_000_000_000L;
        long nowRealtime = nowMono + sleepGap;

        // Already on CLOCK_BOOTTIME (declared UNKNOWN) -> must NOT double-add sleepGap
        long bootFrameTs = nowRealtime - 16_000_000L;
        assertEquals(bootFrameTs, StabMath.normalizeTimestampToRealtimeNs(bootFrameTs, 0, nowRealtime, nowMono));

        // On CLOCK_MONOTONIC / uptimeMillis (declared UNKNOWN) -> shifts cleanly onto realtime
        long monoFrameTs = nowMono - 16_000_000L;
        assertEquals(monoFrameTs + sleepGap, StabMath.normalizeTimestampToRealtimeNs(monoFrameTs, 0, nowRealtime, nowMono));

        // Declared REALTIME (1) with a small 25ms suspend gap must NOT misclassify as MONOTONIC
        long smallGap = 25_000_000L;
        long smallRt = nowMono + smallGap;
        long rtFrameSmallGap = smallRt - 35_000_000L;
        assertEquals(rtFrameSmallGap, StabMath.normalizeTimestampToRealtimeNs(rtFrameSmallGap, 1, smallRt, nowMono));

        // Soft margin clamp stays linear inside 72% knee and asymptotically bounds within [-limit, limit]
        assertEquals(50.0f, StabMath.softClampMargin(50.0f, 100.0f), 1e-4f);
        float nearEdge = StabMath.softClampMargin(90.0f, 100.0f);
        float wayOver = StabMath.softClampMargin(300.0f, 100.0f);
        assertTrue(nearEdge > 72.0f && nearEdge < 100.0f);
        assertTrue(wayOver >= nearEdge && wayOver <= 100.0f);

        // Oscillating hand tremor (+/- 0.45 rad/s at ~25Hz) must not collapse high-pass tauEff via velocity filter
        double[] theta = new double[]{0.0, 0.0, 0.0};
        double[] sMean = new double[]{0.0, 0.0, 0.0};
        double[] omegaMean = new double[]{0.0, 0.0, 0.0};
        for (int i = 0; i < 40; i++) {
            float dir = (i % 2 == 0) ? 0.45f : -0.45f;
            float[] omega = new float[]{0f, dir, 0f};
            theta[1] = 0.015; // steady slight shake offset to track
            StabMath.stepSmoothingOnly(theta, sMean, omegaMean, omega, 0.02, 2.0, 5000f, 1.0f, 150f, 150f);
        }
        assertTrue("Oscillating tremor must keep mean pan velocity below pan threshold",
                Math.hypot(omegaMean[0], omegaMean[1]) < 0.25);
        assertTrue("High-pass smoothed reference must not snap rapidly during pure tremor",
                sMean[1] < 0.006);
    }


    @Test
    public void visualConfidenceDropDoesNotCauseJumpInStandardMode() {
        VisualStabTracker tracker = new VisualStabTracker();
        ByteBuffer baseTex = makeTestLumaRgba(0f, 0f, false);
        ByteBuffer shiftTex = makeTestLumaRgba(2.0f, 0f, false);
        ByteBuffer flatTex = makeTestLumaRgba(0f, 0f, true);
        float[] out = new float[3];

        tracker.updateFromRgbaBuffer(baseTex, 1_000_000_000L, 1280f, 960f, 140f, 110f, StabParams.EIS_STANDARD, 1.0f, 1, out);
        assertEquals(0f, out[0], 1e-4f);
        assertEquals(0f, out[1], 1e-4f);
        assertEquals(0f, out[2], 1e-4f);

        tracker.updateFromRgbaBuffer(shiftTex, 1_033_000_000L, 1280f, 960f, 140f, 110f, StabParams.EIS_STANDARD, 1.0f, 1, out);
        float tx2 = out[0];
        assertTrue("Expected confident textured shift, got conf=" + out[2], out[2] > 0.4f);
        assertTrue("Expected significant compensation on shift, got tx2=" + tx2, Math.abs(tx2) > 5.0f);

        tracker.updateFromRgbaBuffer(flatTex, 1_066_000_000L, 1280f, 960f, 140f, 110f, StabParams.EIS_STANDARD, 1.0f, 1, out);
        float tx3 = out[0];
        assertEquals("Flat frame must report zero confidence", 0f, out[2], 1e-4f);
        assertTrue("Confidence drop must not jump: tx2=" + tx2 + " tx3=" + tx3,
                Math.abs(tx3 - tx2) < 0.15f * Math.abs(tx2));

        tracker.reset();
        ByteBuffer shift4Tex = makeTestLumaRgba(4.0f, 0f, false);
        tracker.updateHybrid(baseTex, 1_000_000_000L, 1280f, 960f, 140f, 110f,
                StabParams.EIS_STANDARD, 1.0f, 1, 0f, 0f, true, 1280f, out);
        tracker.updateHybrid(shift4Tex, 1_033_000_000L, 1280f, 960f, 140f, 110f,
                StabParams.EIS_STANDARD, 1.0f, 1, 40f, 0f, true, 1280f, out);
        float hTx2 = out[0];
        assertTrue("Hybrid step should respond to textured shift, got hTx2=" + hTx2, Math.abs(hTx2) > 5.0f);
        tracker.updateHybrid(flatTex, 1_066_000_000L, 1280f, 960f, 140f, 110f,
                StabParams.EIS_STANDARD, 1.0f, 1, 0f, 0f, true, 1280f, out);
        float hTx3 = out[0];
        assertEquals("Hybrid flat frame must report zero confidence", 0f, out[2], 1e-4f);
        assertTrue("Hybrid confidence drop must not jump: hTx2=" + hTx2 + " hTx3=" + hTx3,
                Math.abs(hTx3 - hTx2) < 0.15f * Math.abs(hTx2));
    }

    @Test
    public void hybridVisualGateRejectsUnbackedJumpAndAcceptsGyroBackedShift() {
        VisualStabTracker tracker = new VisualStabTracker();
        ByteBuffer baseTex = makeTestLumaRgba(0f, 0f, false);
        ByteBuffer jumpTex = makeTestLumaRgba(4.0f, 0f, false);
        float[] out = new float[3];

        tracker.updateHybrid(baseTex, 1_000_000_000L, 1280f, 960f, 60f, 60f,
                StabParams.EIS_STANDARD, 1.0f, 1, 0f, 0f, true, 1280f, out);
        tracker.updateHybrid(jumpTex, 1_033_000_000L, 1280f, 960f, 60f, 60f,
                StabParams.EIS_STANDARD, 1.0f, 1, 0f, 0f, true, 1280f, out);
        assertEquals("Unbacked 4-thumb-px jump vs gyro=0 must be gated out", 0f, out[2], 1e-4f);
        assertTrue("Gated frame with gyro=0 must hold near zero, got tx=" + out[0], Math.abs(out[0]) < 2.0f);

        tracker.reset();
        tracker.updateHybrid(baseTex, 1_000_000_000L, 1280f, 960f, 60f, 60f,
                StabParams.EIS_STANDARD, 1.0f, 1, 0f, 0f, true, 1280f, out);
        tracker.updateHybrid(jumpTex, 1_033_000_000L, 1280f, 960f, 60f, 60f,
                StabParams.EIS_STANDARD, 1.0f, 1, 40f, 0f, true, 1280f, out);
        assertTrue("Gyro-backed 4-thumb-px shift must pass gate, got conf=" + out[2], out[2] > 0.4f);
        assertTrue("Gyro-backed shift must produce large compensation, got tx=" + out[0], Math.abs(out[0]) > 25.0f);
    }

    @Test
    public void computeImageStepFromGyroMatchesNegatedComputeCorrection() {
        double dTheta0 = 0.015;
        double dTheta1 = -0.022;
        float fPx = 2500f;
        float gain = 1.7f;
        float[] step = new float[2];
        float[] corr = new float[3];

        boolean[] flags = new boolean[]{false, true};
        for (boolean invX : flags) {
            for (boolean invY : flags) {
                StabMath.computeImageStepFromGyro(dTheta0, dTheta1, fPx, gain, invX, invY, step);
                StabMath.computeCorrection(
                        dTheta0, dTheta1, 0.0,
                        fPx, gain, 0f,
                        1e9f, 1e9f,
                        false,
                        invX, invY, false,
                        corr);
                assertEquals(-corr[0], step[0], 1e-4f);
                assertEquals(-corr[1], step[1], 1e-4f);
            }
        }

        StabMath.computeImageStepFromGyro(dTheta0, dTheta1, fPx, 0f, false, false, step);
        assertEquals(0f, step[0], 1e-6f);
        assertEquals(0f, step[1], 1e-6f);
    }


    @Test
    public void criticallyDampedSmoothingAttenuatesTremorWithoutOvershoot() {
        double[] theta = {0.05, 0.0, 0.0};
        double[] s2 = {0.0, 0.0, 0.0};
        double[] v2 = {0.0, 0.0, 0.0};
        float[] zeroOmega = {0f, 0f, 0f};
        for (int i = 0; i < 1000; i++) {
            StabMath.stepCriticallyDampedSmoothing(
                    theta, s2, v2, null, zeroOmega,
                    0.0025, 0.5, 2000f, 1.0f, 200f, 200f);
            assertTrue("Step response must not overshoot: s2=" + s2[0], s2[0] <= 0.0505 && s2[0] >= -1e-6);
        }
        assertTrue("Step response should converge close to target: s2=" + s2[0], s2[0] > 0.045);

        // Compare 8Hz sinusoidal tremor attenuation vs 1st-order smoother
        double[] thOsc = new double[3];
        double[] s1 = new double[3];
        double[] s2Osc = new double[3];
        double[] v2Osc = new double[3];
        double[] om1 = new double[3];
        float[] curOm = new float[3];
        double sumSq1 = 0.0;
        double sumSq2 = 0.0;
        int nMeasure = 0;
        double dt = 0.0025;
        for (int k = 0; k < 800; k++) {
            double t = k * dt;
            double w = 2.0 * Math.PI * 8.0;
            thOsc[0] = 0.01 * Math.sin(w * t);
            curOm[0] = (float) (0.01 * w * Math.cos(w * t));
            StabMath.stepSmoothingOnly(thOsc, s1, om1, curOm, dt, 0.5, 2000f, 1.0f, 200f, 200f);
            StabMath.stepCriticallyDampedSmoothing(thOsc, s2Osc, v2Osc, om1, curOm, dt, 0.5, 2000f, 1.0f, 200f, 200f);
            if (k >= 400) {
                sumSq1 += s1[0] * s1[0];
                sumSq2 += s2Osc[0] * s2Osc[0];
                nMeasure++;
            }
        }
        double rms1 = Math.sqrt(sumSq1 / nMeasure);
        double rms2 = Math.sqrt(sumSq2 / nMeasure);
        assertTrue("2nd-order critically damped smoother should attenuate 8Hz tremor more strongly: rms2=" + rms2 + " rms1=" + rms1,
                rms2 < rms1);

        // Margin clamp test
        double[] bigTheta = {0.5, 0.0, 0.0};
        double[] sClamp = {0.0, 0.0, 0.0};
        double[] vClamp = {0.0, 0.0, 0.0};
        StabMath.stepCriticallyDampedSmoothing(
                bigTheta, sClamp, vClamp, null, zeroOmega,
                0.01, 0.5, 2000f, 1.0f, 100f, 100f);
        double hardLim = 0.88 * 100.0 / 2000.0;
        assertTrue(Math.abs(bigTheta[0] - sClamp[0]) <= hardLim + 1e-6);
    }

    @Test
    public void rollingShutterStripVertexMatchesRigidMatrix() {
        float lx = 100f;
        float ly = -50f;
        float scaleK = 1.25f;
        float tx = 12f;
        float ty = -8f;
        float rollDeg = 2.5f;
        int[] rots = {0, 90, 180, 270};
        boolean[] bools = {false, true};
        float[] out = new float[2];
        for (int rot : rots) {
            for (boolean flipH : bools) {
                for (boolean swap90 : bools) {
                    StabMath.transformStripVertex(lx, ly, rot, flipH, scaleK, tx, ty, rollDeg, swap90, out);
                    double rad = Math.toRadians(rot);
                    double rx = lx * Math.cos(rad) - ly * Math.sin(rad);
                    double ry = lx * Math.sin(rad) + ly * Math.cos(rad);
                    if (flipH) rx = -rx;
                    double sx = rx * scaleK;
                    double sy = ry * scaleK;
                    double rRad = Math.toRadians(rollDeg);
                    double px = sx * Math.cos(rRad) - sy * Math.sin(rRad);
                    double py = sx * Math.sin(rRad) + sy * Math.cos(rRad);
                    double qx = px + tx * scaleK;
                    double qy = py + ty * scaleK;
                    double ex = swap90 ? -qy : qx;
                    double ey = swap90 ? qx : qy;
                    assertEquals((float) ex, out[0], 1e-3f);
                    assertEquals((float) ey, out[1], 1e-3f);
                }
            }
        }
    }


    @Test
    public void onlineGyroBiasConvergesWhenStillAndIgnoresSustainedPan() {
        double dt = 0.0025;
        double[] bias = new double[3];
        double[] state = new double[StabMath.GYRO_BIAS_STATE_SIZE];
        double trueBiasX = 0.012;
        double trueBiasY = -0.008;
        double trueBiasZ = 0.005;

        // Before 0.40s dwell, bias must not prematurely update
        for (int i = 0; i < 100; i++) {
            double t = i * dt;
            float rx = (float) (trueBiasX + 0.0015 * Math.sin(2.0 * Math.PI * 19.0 * t));
            float ry = (float) (trueBiasY + 0.0015 * Math.cos(2.0 * Math.PI * 17.0 * t));
            float rz = (float) (trueBiasZ + 0.0015 * Math.sin(2.0 * Math.PI * 13.0 * t));
            StabMath.updateGyroBiasEstimate(rx, ry, rz, dt, bias, state);
        }
        assertEquals(0.0, bias[0], 1e-9);
        assertEquals(0.0, bias[1], 1e-9);
        assertEquals(0.0, bias[2], 1e-9);

        // Continue stationary up to 7.0s total: bias should converge closely on all 3 axes
        for (int i = 100; i < 2800; i++) {
            double t = i * dt;
            float rx = (float) (trueBiasX + 0.0015 * Math.sin(2.0 * Math.PI * 19.0 * t));
            float ry = (float) (trueBiasY + 0.0015 * Math.cos(2.0 * Math.PI * 17.0 * t));
            float rz = (float) (trueBiasZ + 0.0015 * Math.sin(2.0 * Math.PI * 13.0 * t));
            StabMath.updateGyroBiasEstimate(rx, ry, rz, dt, bias, state);
        }
        assertEquals(trueBiasX, bias[0], 0.0015);
        assertEquals(trueBiasY, bias[1], 0.0015);
        assertEquals(trueBiasZ, bias[2], 0.0015);

        // Once converged, sustained panning must freeze bias and not eat pan velocity
        double savedX = bias[0];
        double savedY = bias[1];
        double savedZ = bias[2];
        for (int i = 0; i < 1200; i++) {
            boolean updated = StabMath.updateGyroBiasEstimate(0.15f, -0.05f, 0.02f, dt, bias, state);
            assertFalse(updated);
        }
        assertEquals(savedX, bias[0], 1e-9);
        assertEquals(savedY, bias[1], 1e-9);
        assertEquals(savedZ, bias[2], 1e-9);

        // Sustained slow pan (above raw threshold) must not accumulate into bias from zero
        double[] panBias = new double[3];
        double[] panState = new double[StabMath.GYRO_BIAS_STATE_SIZE];
        for (int i = 0; i < 2000; i++) {
            StabMath.updateGyroBiasEstimate(0.06f, 0f, 0f, dt, panBias, panState);
        }
        assertEquals(0.0, panBias[0], 1e-9);

        // Handheld tremor (high jitter) must be rejected even with zero mean
        double[] tremorBias = new double[3];
        double[] tremorState = new double[StabMath.GYRO_BIAS_STATE_SIZE];
        for (int i = 0; i < 2000; i++) {
            double t = i * dt;
            float rx = (float) (0.010 + 0.025 * Math.sin(2.0 * Math.PI * 7.0 * t));
            StabMath.updateGyroBiasEstimate(rx, 0f, 0f, dt, tremorBias, tremorState);
        }
        assertEquals(0.0, tremorBias[0], 1e-9);

        // Bias estimate must clamp at GYRO_BIAS_MAX_RAD_S
        double[] capBias = new double[3];
        double[] capState = new double[StabMath.GYRO_BIAS_STATE_SIZE];
        for (int i = 0; i < 2400; i++) {
            StabMath.updateGyroBiasEstimate(0.024f, 0f, 0f, dt, capBias, capState);
        }
        for (int i = 0; i < 2400; i++) {
            StabMath.updateGyroBiasEstimate(0.030f, 0f, 0f, dt, capBias, capState);
        }
        assertTrue(capBias[0] <= StabMath.GYRO_BIAS_MAX_RAD_S + 1e-9);
        assertTrue(capBias[0] >= 0.020);
    }


    private static ByteBuffer makeTestLumaRgba(float shiftX, float shiftY, boolean flat) {
        int w = VisualStabTracker.THUMB_W;
        int h = VisualStabTracker.THUMB_H;
        ByteBuffer buf = ByteBuffer.allocateDirect(w * h * 4);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int v;
                if (flat) {
                    v = 128;
                } else {
                    float sx = x - shiftX;
                    float sy = y - shiftY;
                    double p = 128.0
                            + 55.0 * Math.sin(sx * 0.42) * Math.cos(sy * 0.37)
                            + 35.0 * Math.cos((sx + sy) * 0.23);
                    v = Math.max(0, Math.min(255, (int) Math.round(p)));
                }
                buf.put((byte) v).put((byte) v).put((byte) v).put((byte) 255);
            }
        }
        buf.position(0);
        return buf;
    }




    @Test
    public void smartZslTimeoutNormalizationAndLabelsWorkAsExpected() {
        assertEquals(0, StabParams.normalizeZslWarmTimeoutSec(-5));
        assertEquals(0, StabParams.normalizeZslWarmTimeoutSec(0));
        assertEquals(5, StabParams.normalizeZslWarmTimeoutSec(5));
        assertEquals(10, StabParams.normalizeZslWarmTimeoutSec(10));
        assertEquals(20, StabParams.normalizeZslWarmTimeoutSec(20));
        assertEquals(30, StabParams.normalizeZslWarmTimeoutSec(30));
        assertEquals(60, StabParams.normalizeZslWarmTimeoutSec(120));

        StabParams smart10 = makeEisZslTestParams(10, true, false, false, false);
        assertEquals(10, smart10.zslWarmTimeoutSec);
        assertTrue(smart10.isSmartZslMode());
        assertEquals("10 秒", smart10.zslWarmTimeoutLabel());

        StabParams alwaysOn = makeEisZslTestParams(0, true, false, false, false);
        assertEquals(0, alwaysOn.zslWarmTimeoutSec);
        assertFalse(alwaysOn.isSmartZslMode());
        assertEquals("常開", alwaysOn.zslWarmTimeoutLabel());

        StabParams disabled = makeEisZslTestParams(10, false, false, false, false);
        assertFalse(disabled.isSmartZslMode());
    }


    @Test
    public void eisModeAndHardwareVstabLinkageFollowsTransitionRules() {
        assertEquals(StabParams.VSTAB_PREVIEW,
                StabParams.resolveLinkedVideoStabMode(StabParams.EIS_STANDARD, StabParams.EIS_OFF, StabParams.VSTAB_OFF));
        assertEquals(StabParams.VSTAB_PREVIEW,
                StabParams.resolveLinkedVideoStabMode(StabParams.EIS_LOCKED, StabParams.EIS_OFF, StabParams.VSTAB_ON));
        assertEquals(StabParams.VSTAB_OFF,
                StabParams.resolveLinkedVideoStabMode(StabParams.EIS_OFF, StabParams.EIS_STANDARD, StabParams.VSTAB_PREVIEW));
        assertEquals(StabParams.VSTAB_OFF,
                StabParams.resolveLinkedVideoStabMode(StabParams.EIS_OFF, StabParams.EIS_LOCKED, StabParams.VSTAB_ON));

        // Switching between STANDARD and LOCKED preserves user's manual videoStabMode
        assertEquals(StabParams.VSTAB_OFF,
                StabParams.resolveLinkedVideoStabMode(StabParams.EIS_STANDARD, StabParams.EIS_LOCKED, StabParams.VSTAB_OFF));
        assertEquals(StabParams.VSTAB_ON,
                StabParams.resolveLinkedVideoStabMode(StabParams.EIS_STANDARD, StabParams.EIS_LOCKED, StabParams.VSTAB_ON));
        assertEquals(StabParams.VSTAB_PREVIEW,
                StabParams.resolveLinkedVideoStabMode(StabParams.EIS_LOCKED, StabParams.EIS_STANDARD, StabParams.VSTAB_PREVIEW));
    }

    @Test
    public void dampingPresetsDifferInResponseMarginProtectionAndTelephotoPanThreshold() {
        assertEquals(StabParams.EIS_DAMPING_RESPONSIVE,
                StabParams.normalizeEisDampingPreset(StabParams.EIS_DAMPING_RESPONSIVE));
        assertEquals(StabParams.EIS_DAMPING_BALANCED,
                StabParams.normalizeEisDampingPreset(StabParams.EIS_DAMPING_BALANCED));
        assertEquals(StabParams.EIS_DAMPING_CINEMATIC,
                StabParams.normalizeEisDampingPreset(StabParams.EIS_DAMPING_CINEMATIC));
        assertEquals(StabParams.EIS_DAMPING_BALANCED, StabParams.normalizeEisDampingPreset(99));

        StabParams defParams = makeEisZslTestParams(10, true, true, false, false);
        assertEquals(StabParams.EIS_DAMPING_BALANCED, defParams.eisDampingPreset);
        assertEquals("均衡", defParams.eisDampingPresetLabel());

        // 1. Standard mode step response ordering & zero overshoot across presets
        double[] th = {0.02, 0.0, 0.0};
        double[] sResp = new double[3], vResp = new double[3];
        double[] sBal = new double[3], vBal = new double[3];
        double[] sLegacy = new double[3], vLegacy = new double[3];
        double[] sCine = new double[3], vCine = new double[3];
        float[] zeroOm = {0f, 0f, 0f};
        for (int i = 0; i < 200; i++) {
            StabMath.stepCriticallyDampedSmoothing(th, sResp, vResp, null, zeroOm,
                    0.0025, 0.5, 2000f, 1.0f, 500f, 500f, StabParams.EIS_DAMPING_RESPONSIVE);
            StabMath.stepCriticallyDampedSmoothing(th, sBal, vBal, null, zeroOm,
                    0.0025, 0.5, 2000f, 1.0f, 500f, 500f, StabParams.EIS_DAMPING_BALANCED);
            StabMath.stepCriticallyDampedSmoothing(th, sLegacy, vLegacy, null, zeroOm,
                    0.0025, 0.5, 2000f, 1.0f, 500f, 500f);
            StabMath.stepCriticallyDampedSmoothing(th, sCine, vCine, null, zeroOm,
                    0.0025, 0.5, 2000f, 1.0f, 500f, 500f, StabParams.EIS_DAMPING_CINEMATIC);
            assertTrue(sResp[0] <= 0.0201 && sResp[0] >= -1e-6);
            assertTrue(sBal[0] <= 0.0201 && sBal[0] >= -1e-6);
            assertTrue(sCine[0] <= 0.0201 && sCine[0] >= -1e-6);
            assertEquals(sBal[0], sLegacy[0], 1e-12);
        }
        assertTrue("Preset ordering at 0.5s: resp=" + sResp[0] + " bal=" + sBal[0] + " cine=" + sCine[0],
                sResp[0] > sBal[0] && sBal[0] > sCine[0]);

        // Locked mode step response ordering
        double[] lResp = new double[3], lvResp = new double[3];
        double[] lBal = new double[3], lvBal = new double[3];
        double[] lCine = new double[3], lvCine = new double[3];
        for (int i = 0; i < 400; i++) {
            StabMath.stepCriticallyDampedSmoothing(th, lResp, lvResp, null, zeroOm,
                    0.005, 4.0, 2000f, 1.0f, 500f, 500f, StabParams.EIS_DAMPING_RESPONSIVE);
            StabMath.stepCriticallyDampedSmoothing(th, lBal, lvBal, null, zeroOm,
                    0.005, 4.0, 2000f, 1.0f, 500f, 500f, StabParams.EIS_DAMPING_BALANCED);
            StabMath.stepCriticallyDampedSmoothing(th, lCine, lvCine, null, zeroOm,
                    0.005, 4.0, 2000f, 1.0f, 500f, 500f, StabParams.EIS_DAMPING_CINEMATIC);
            assertTrue(lCine[0] <= 0.0201);
        }
        assertTrue(lResp[0] > lBal[0] && lBal[0] > lCine[0]);

        // 2. Margin-aware progressive damping (55%-85% margin zone converges faster & damps velocity)
        float fPxMargin = 2000f;
        float marginVal = 100f; // full margin = 0.05 rad
        double[] thNear = {0.0375, 0.0, 0.0}; // 75% of margin
        double[] sNear = {0.0, 0.0, 0.0};
        double[] vNear = {0.0, 0.0, 0.0};
        double[] thFar = {0.0375, 0.0, 0.0}; // same error, huge margin (< 15% of margin)
        double[] sFar = {0.0, 0.0, 0.0};
        double[] vFar = {0.0, 0.0, 0.0};
        for (int i = 0; i < 40; i++) {
            StabMath.stepCriticallyDampedSmoothing(thNear, sNear, vNear, null, zeroOm,
                    0.0025, 0.5, fPxMargin, 1.0f, marginVal, marginVal, StabParams.EIS_DAMPING_CINEMATIC);
            StabMath.stepCriticallyDampedSmoothing(thFar, sFar, vFar, null, zeroOm,
                    0.0025, 0.5, fPxMargin, 1.0f, 1000f, 1000f, StabParams.EIS_DAMPING_CINEMATIC);
        }
        assertTrue("Margin-aware zone must pull tracking stiffer: near=" + sNear[0] + " far=" + sFar[0],
                sNear[0] > sFar[0]);
        assertTrue("Margin-aware zone must not overshoot: sNear=" + sNear[0], sNear[0] <= thNear[0] + 1e-6);

        // Zero-margin safety guard (no NaN / Inf when mx <= 0 or my <= 0)
        double[] sZero = new double[3];
        double[] vZero = new double[3];
        float[] slowOm = {0.05f, 0.05f, 0f};
        double[] omZero = {0.05, 0.05, 0.0};
        StabMath.stepCriticallyDampedSmoothing(
                new double[]{0.01, 0.01, 0.0}, sZero, vZero, omZero, slowOm,
                0.01, 0.5, 20000f, 10.0f, 0f, -5f, StabParams.EIS_DAMPING_BALANCED);
        assertTrue(Double.isFinite(sZero[0]) && Double.isFinite(vZero[0]));
        assertTrue(Double.isFinite(sZero[1]) && Double.isFinite(vZero[1]));

        // 3. Focal/screen-velocity adaptive pan threshold (460mm / high TC vs wide angle)
        double lowOmega = 0.015; // well below 0.24 rad/s angular threshold
        double[] omPan = {lowOmega, 0.0, 0.0};
        float[] curPan = {(float) lowOmega, 0f, 0f};
        double[] thWide = new double[3], sWide = new double[3], vWide = new double[3];
        double[] thTele = new double[3], sTele = new double[3], vTele = new double[3];
        double dt = 0.005;
        for (int i = 0; i < 80; i++) {
            thWide[0] += lowOmega * dt;
            thTele[0] += lowOmega * dt;
            StabMath.stepCriticallyDampedSmoothing(thWide, sWide, vWide, omPan, curPan,
                    dt, 4.0, 1000f, 1.0f, 120f, 120f, StabParams.EIS_DAMPING_BALANCED);
            StabMath.stepCriticallyDampedSmoothing(thTele, sTele, vTele, omPan, curPan,
                    dt, 4.0, 20000f, 2.0f, 120f, 120f, StabParams.EIS_DAMPING_BALANCED);
        }
        double wideFollowRatio = sWide[0] / thWide[0];
        double teleFollowRatio = sTele[0] / thTele[0];
        assertTrue("High-focal slow pan must trigger faster follow: tele=" + teleFollowRatio + " wide=" + wideFollowRatio,
                teleFollowRatio > wideFollowRatio + 0.25);
    }

    @Test
    public void visualHybridThrottlingPboSlotPairingAndZeroPhaseLagResidualFusion() {
        // 1. Sampling throttle (~12-15 Hz at 66ms min interval)
        long lastSample = 0L;
        int sampled60Hz = 0;
        for (int i = 0; i < 60; i++) {
            long frameNs = 1_000_000_000L + i * 16_666_667L;
            if (StabMath.shouldTriggerVisualSample(lastSample, frameNs, StabMath.VISUAL_SAMPLE_MIN_INTERVAL_NS)) {
                lastSample = frameNs;
                sampled60Hz++;
            }
        }
        assertTrue("Expected 12-15 Hz sampling over 1s at 60fps, got " + sampled60Hz,
                sampled60Hz >= 12 && sampled60Hz <= 16);

        // 2. PBO double-buffer slot alternation, exact timestamp pairing, and reset cleanup
        StabMath.VisualPboSlotRing ring = new StabMath.VisualPboSlotRing();
        assertEquals(0, ring.currentWriteSlot());
        assertFalse(ring.isReadSlotReady(101, StabParams.EIS_STANDARD));

        long t0 = 2_000_000_000L;
        ring.recordWriteSlot(t0, 101, StabParams.EIS_STANDARD, 1920f, 1080f, 1920f, 1080f, 120f, 68f, 1.0f, true);
        assertEquals(1, ring.currentWriteSlot());
        assertEquals(0, ring.currentReadSlot());
        assertTrue(ring.isReadSlotReady(101, StabParams.EIS_STANDARD));
        assertFalse(ring.isReadSlotReady(102, StabParams.EIS_STANDARD));
        assertFalse(ring.isReadSlotReady(101, StabParams.EIS_LOCKED));
        assertEquals(t0, ring.getFrameTsNs(0));
        assertEquals(120f, ring.getMx(0), 1e-6f);

        ring.markSlotConsumed(0);
        assertFalse(ring.isReadSlotReady(101, StabParams.EIS_STANDARD));

        long t1 = t0 + 67_000_000L;
        ring.recordWriteSlot(t1, 101, StabParams.EIS_STANDARD, 1920f, 1080f, 1920f, 1080f, 120f, 68f, 1.0f, true);
        assertEquals(0, ring.currentWriteSlot());
        assertEquals(1, ring.currentReadSlot());
        assertTrue(ring.isReadSlotReady(101, StabParams.EIS_STANDARD));
        assertEquals(t1, ring.getFrameTsNs(1));

        ring.reset();
        assertEquals(0, ring.currentWriteSlot());
        assertFalse(ring.isReadSlotReady(101, StabParams.EIS_STANDARD));

        // 3. Zero-phase-lag residual fusion
        float[] residual = new float[2];
        // When visual(t_pbo) == gyro(t_pbo) (even during fast motion), residual stays 0 -> zero lag at t_now
        StabMath.updateVisualDriftResidual(residual, 45f, -20f, 45f, -20f, true, 0.9f, 0.067, 120f, 68f);
        assertEquals(0f, residual[0], 1e-6f);
        assertEquals(0f, residual[1], 1e-6f);
        float[] liveCorr = {60f, -30f, 0f};
        StabMath.applyVisualResidualToCorrection(liveCorr, residual[0], residual[1], 1.0f, 120f, 68f);
        assertEquals(60f, liveCorr[0], 1e-6f);
        assertEquals(-30f, liveCorr[1], 1e-6f);

        // When low-frequency drift exists at t_pbo, residual converges and adds onto live gyro dispCorr(t_now)
        for (int i = 0; i < 12; i++) {
            StabMath.updateVisualDriftResidual(residual, 55f, -15f, 45f, -20f, true, 0.9f, 0.067, 120f, 68f);
        }
        assertEquals(10f, residual[0], 0.25f);
        assertEquals(5f, residual[1], 0.25f);

        float[] liveWithDrift = {60f, -30f, 0f};
        StabMath.applyVisualResidualToCorrection(liveWithDrift, residual[0], residual[1], 0.8f, 120f, 68f);
        assertEquals(60f + 0.8f * residual[0], liveWithDrift[0], 1e-4f);
        assertEquals(-30f + 0.8f * residual[1], liveWithDrift[1], 1e-4f);

        // Clamp guard and loss/stall decay
        float[] edgeCorr = {118f, -66f, 0f};
        StabMath.applyVisualResidualToCorrection(edgeCorr, 20f, -20f, 1.0f, 120f, 68f);
        assertEquals(120f, edgeCorr[0], 1e-6f);
        assertEquals(-68f, edgeCorr[1], 1e-6f);

        float beforeLoss = residual[0];
        StabMath.updateVisualDriftResidual(residual, 0f, 0f, 0f, 0f, false, 0f, 0.067, 120f, 68f);
        assertTrue(residual[0] > 0f && residual[0] < beforeLoss);

        StabMath.updateVisualDriftResidual(residual, 10f, 10f, 0f, 0f, true, 0.9f, 0.5, 120f, 68f);
        assertEquals(0f, residual[0], 1e-6f);
        assertEquals(0f, residual[1], 1e-6f);
    }


    @Test
    public void birdTrackTierConfigAndAfGateIntervalsAndDeadzones() {
        BirdTrackCore.TierConfig eco = BirdTrackCore.TierConfig.forTier(StabParams.BIRD_TIER_ECO);
        assertEquals(200L, eco.inferIntervalMs);
        assertEquals(330L, eco.afIntervalMs);
        assertEquals(0.050f, eco.afDeadzoneNorm, 1e-6f);

        BirdTrackCore.TierConfig bal = BirdTrackCore.TierConfig.forTier(StabParams.BIRD_TIER_BALANCED);
        assertEquals(100L, bal.inferIntervalMs);
        assertEquals(200L, bal.afIntervalMs);
        assertEquals(0.035f, bal.afDeadzoneNorm, 1e-6f);

        BirdTrackCore.TierConfig perf = BirdTrackCore.TierConfig.forTier(StabParams.BIRD_TIER_PERFORMANCE);
        assertEquals(55L, perf.inferIntervalMs);
        assertEquals(125L, perf.afIntervalMs);
        assertEquals(0.025f, perf.afDeadzoneNorm, 1e-6f);

        BirdTrackCore.BirdAfGate gate = new BirdTrackCore.BirdAfGate();
        assertTrue(gate.shouldDispatchAf(0.50f, 0.50f, 1000L, StabParams.BIRD_TIER_BALANCED, false));
        gate.recordAfDispatched(0.50f, 0.50f, 1000L);

        // Throttled inside 200ms even with large movement
        assertFalse(gate.shouldDispatchAf(0.80f, 0.80f, 1150L, StabParams.BIRD_TIER_BALANCED, false));
        // Inside 3.5% deadzone after 200ms -> blocked
        assertFalse(gate.shouldDispatchAf(0.52f, 0.51f, 1250L, StabParams.BIRD_TIER_BALANCED, false));
        // Outside 3.5% deadzone after 200ms -> allowed
        assertTrue(gate.shouldDispatchAf(0.54f, 0.50f, 1250L, StabParams.BIRD_TIER_BALANCED, false));
        // Force immediate (candidate tap) bypasses throttle & deadzone
        assertTrue(gate.shouldDispatchAf(0.50f, 0.50f, 1010L, StabParams.BIRD_TIER_ECO, true));
    }

    @Test
    public void birdTrackerIoUAssociationEmaAndCandidateTapSwitch() {
        float[] head = new float[2];
        BirdTrackCore.computeHeadPoint(0.20f, 0.10f, 0.60f, 0.50f, head);
        assertEquals(0.40f, head[0], 1e-6f);
        assertEquals(0.24f, head[1], 1e-6f);

        BirdTrackCore.TrackerState state = new BirdTrackCore.TrackerState();
        // Below 0.35 score filtered out
        java.util.List<BirdTrackCore.DetectionBox> low = java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(0.1f, 0.1f, 0.3f, 0.3f, 0.34f));
        assertFalse(state.updateDetections(low, 1000L).snapshot.hasPrimary);

        // Initial lock with two birds (center-weighted bird A + side bird B)
        java.util.List<BirdTrackCore.DetectionBox> two = java.util.Arrays.asList(
                new BirdTrackCore.DetectionBox(0.40f, 0.30f, 0.60f, 0.50f, 0.82f),
                new BirdTrackCore.DetectionBox(0.05f, 0.10f, 0.25f, 0.30f, 0.80f));
        BirdTrackCore.TrackSnapshot s1 = state.updateDetections(two, 1100L).snapshot;
        assertTrue(s1.hasPrimary);
        assertEquals(1, s1.trackId);
        assertEquals(1, s1.candidates.length);
        assertEquals(0.50f, s1.headX, 1e-5f);
        assertEquals(0.30f + 0.35f * 0.20f, s1.headY, 1e-5f);

        // Next frame moves slightly -> IoU matches trackId=1 and adaptive EMA smooths center
        java.util.List<BirdTrackCore.DetectionBox> moved = java.util.Arrays.asList(
                new BirdTrackCore.DetectionBox(0.44f, 0.30f, 0.64f, 0.50f, 0.86f),
                new BirdTrackCore.DetectionBox(0.05f, 0.10f, 0.25f, 0.30f, 0.81f));
        BirdTrackCore.TrackSnapshot s2 = state.updateDetections(moved, 1200L).snapshot;
        assertTrue(s2.hasPrimary);
        assertEquals(1, s2.trackId);
        assertFalse(s2.predicting);
        // Smoothed center X between 0.50 and 0.54 using adaptive alpha for moveDist=0.04
        float cx2 = 0.5f * (s2.left + s2.right);
        float expectedAlpha = BirdTrackCore.computeAdaptivePosAlpha(0.04f);
        assertEquals(0.50f + expectedAlpha * 0.04f, cx2, 1e-4f);

        // Tap inside candidate B -> immediate primary switch with trackId increment
        BirdTrackCore.TrackSnapshot switched = state.selectCandidateAt(0.15f, 0.20f, 1220L);
        assertNotNull(switched);
        assertTrue(switched.hasPrimary);
        assertEquals(2, switched.trackId);
        assertEquals(0.15f, switched.headX, 1e-5f);
        assertEquals(1, switched.candidates.length);
    }

    @Test
    public void birdTrackerShortLossHoldAndTimeoutClear() {
        BirdTrackCore.TrackerState state = new BirdTrackCore.TrackerState();
        java.util.List<BirdTrackCore.DetectionBox> b1 = java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(0.30f, 0.30f, 0.50f, 0.50f, 0.85f));
        state.updateDetections(b1, 1000L);
        java.util.List<BirdTrackCore.DetectionBox> b2 = java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(0.34f, 0.30f, 0.54f, 0.50f, 0.85f));
        state.updateDetections(b2, 1100L);

        // Miss < 500ms -> keeps primary in predicting state
        BirdTrackCore.UpdateResult missShort = state.updateDetections(java.util.Collections.emptyList(), 1350L);
        assertTrue(missShort.snapshot.hasPrimary);
        assertTrue(missShort.snapshot.predicting);
        assertFalse(missShort.targetTimedOutClear);

        // Timeout >= 1000ms -> clears target and reports timeout clear
        BirdTrackCore.UpdateResult timeout = state.checkTimeout(2150L);
        assertNotNull(timeout);
        assertFalse(timeout.snapshot.hasPrimary);
        assertTrue(timeout.targetTimedOutClear);
    }

    @Test
    public void birdTrackCoordinateMappingsForVideoAndPhoto() {
        int[] glRect = new int[4];
        // 0 deg: preview [0.2, 0.1, 0.6, 0.5] -> GL [0.2, 0.5, 0.6, 0.9] on 1000x1000
        BirdTrackCore.mapNormalizedBoxToGlSurface(0.2f, 0.1f, 0.6f, 0.5f, 90, 90, false, 1000, 1000, glRect);
        assertArrayEquals(new int[]{200, 500, 600, 900}, glRect);

        // 90 deg CCW (e.g. previewRot=90, encRot=90, swapRotate90=true)
        BirdTrackCore.mapNormalizedBoxToGlSurface(0.2f, 0.1f, 0.6f, 0.5f, 90, 90, true, 1000, 1000, glRect);
        assertArrayEquals(new int[]{100, 200, 500, 600}, glRect);

        // 180 deg
        BirdTrackCore.mapNormalizedBoxToGlSurface(0.2f, 0.1f, 0.6f, 0.5f, 0, 180, false, 1000, 1000, glRect);
        assertArrayEquals(new int[]{400, 100, 800, 500}, glRect);

        // 270 deg CCW
        BirdTrackCore.mapNormalizedBoxToGlSurface(0.2f, 0.1f, 0.6f, 0.5f, 90, 0, false, 1000, 1000, glRect);
        assertArrayEquals(new int[]{500, 400, 900, 800}, glRect);

        // Photo orientation mapping 90 deg CCW
        float[] photoRotBox = new float[4];
        BirdTrackCore.mapNormalizedBoxToPhotoOrientation(0.2f, 0.1f, 0.6f, 0.5f, 0, 90, photoRotBox);
        assertEquals(0.1f, photoRotBox[0], 1e-5f);
        assertEquals(0.4f, photoRotBox[1], 1e-5f);
        assertEquals(0.5f, photoRotBox[2], 1e-5f);
        assertEquals(0.8f, photoRotBox[3], 1e-5f);

        // Preview-in-EIS -> ORIG aspect photo mapping (center 50% crop)
        float[] origBox = new float[4];
        BirdTrackCore.mapPreviewBoxIntoOrigPhoto(
                new float[]{0.0f, 0.0f, 1.0f, 1.0f},
                new int[]{250, 250, 750, 750},
                new int[]{0, 0, 1000, 1000},
                origBox);
        assertEquals(0.25f, origBox[0], 1e-5f);
        assertEquals(0.25f, origBox[1], 1e-5f);
        assertEquals(0.75f, origBox[2], 1e-5f);
        assertEquals(0.75f, origBox[3], 1e-5f);
    }


    @Test
    public void rollStrengthNormalizationAndScaling() {
        assertEquals(0.4f, StabParams.normalizeRollStrength(0.4f), 1e-6f);
        assertEquals(0.7f, StabParams.normalizeRollStrength(0.7f), 1e-6f);
        assertEquals(1.0f, StabParams.normalizeRollStrength(1.0f), 1e-6f);
        assertEquals(1.0f, StabParams.normalizeRollStrength(Float.NaN), 1e-6f);
        assertEquals(1.0f, StabParams.normalizeRollStrength(0.2f), 1e-6f);
        assertEquals(1.0f, StabParams.normalizeRollStrength(2.5f), 1e-6f);

        float[] corrFull = new float[3];
        float[] corrMid = new float[3];
        float[] corrLow = new float[3];
        float[] corrOff = new float[3];
        float gainFine = 1.1f;
        StabMath.computeCorrection(0.01, -0.005, 0.04, 5000f, gainFine, gainFine * 1.0f,
                100f, 80f, false, false, false, false, corrFull);
        StabMath.computeCorrection(0.01, -0.005, 0.04, 5000f, gainFine, gainFine * 0.7f,
                100f, 80f, false, false, false, false, corrMid);
        StabMath.computeCorrection(0.01, -0.005, 0.04, 5000f, gainFine, gainFine * 0.4f,
                100f, 80f, false, false, false, false, corrLow);
        StabMath.computeCorrection(0.01, -0.005, 0.04, 5000f, gainFine, 0f,
                100f, 80f, false, false, false, false, corrOff);

        assertEquals(corrFull[0], corrMid[0], 1e-5f);
        assertEquals(corrFull[1], corrMid[1], 1e-5f);
        assertEquals(corrFull[0], corrLow[0], 1e-5f);
        assertEquals(corrFull[1], corrLow[1], 1e-5f);
        assertEquals(corrFull[2] * 0.7f, corrMid[2], 1e-4f);
        assertEquals(corrFull[2] * 0.4f, corrLow[2], 1e-4f);
        assertEquals(0f, corrOff[2], 1e-6f);
    }

    @Test
    public void birdTrackerPredictEnabledPriorMatchVsDisabledImmediateClear() {
        // predictEnabled = true: builds velocity, survives short occlusion, and prior box re-locks beyond 0.18
        BirdTrackCore.TrackerState predState = new BirdTrackCore.TrackerState();
        predState.updateDetections(java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(0.10f, 0.40f, 0.20f, 0.50f, 0.85f)), 1000L, true);
        predState.updateDetections(java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(0.20f, 0.40f, 0.30f, 0.50f, 0.85f)), 1100L, true);
        predState.updateDetections(java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(0.30f, 0.40f, 0.40f, 0.50f, 0.85f)), 1200L, true);

        // Short occlusion (100ms): remains primary, predicting=true, drifts rightward
        BirdTrackCore.TrackSnapshot beforeOcc = predState.currentSnapshot();
        float beforeCx = 0.5f * (beforeOcc.left + beforeOcc.right);
        BirdTrackCore.UpdateResult occ = predState.updateDetections(java.util.Collections.emptyList(), 1300L, true);
        assertTrue(occ.snapshot.hasPrimary);
        assertTrue(occ.snapshot.predicting);
        assertFalse(occ.targetTimedOutClear);
        float occCx = 0.5f * (occ.snapshot.left + occ.snapshot.right);
        assertTrue(occCx > beforeCx);

        // Reappears 200ms later > 0.18 from occCx, but within prior-predicted window -> keeps same trackId=1
        float reappearCx = occCx + 0.21f;
        BirdTrackCore.UpdateResult relock = predState.updateDetections(java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(reappearCx - 0.05f, 0.40f, reappearCx + 0.05f, 0.50f, 0.88f)),
                1500L, true);
        assertTrue(relock.snapshot.hasPrimary);
        assertFalse(relock.snapshot.predicting);
        assertFalse(relock.targetTimedOutClear);
        assertEquals(1, relock.snapshot.trackId);

        // predictEnabled = false: immediate clear without drift on single missed frame
        BirdTrackCore.TrackerState rawState = new BirdTrackCore.TrackerState();
        BirdTrackCore.UpdateResult lock1 = rawState.updateDetections(java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(0.20f, 0.30f, 0.32f, 0.44f, 0.85f)), 1000L, false);
        assertTrue(lock1.snapshot.hasPrimary);
        assertEquals(1, lock1.snapshot.trackId);

        BirdTrackCore.UpdateResult missImmediate = rawState.updateDetections(
                java.util.Collections.emptyList(), 1050L, false);
        assertFalse(missImmediate.snapshot.hasPrimary);
        assertFalse(missImmediate.snapshot.predicting);
        assertTrue(missImmediate.targetTimedOutClear);

        // predictEnabled = false: when primary vanishes and another bird exists, resets and locks new bird
        rawState.updateDetections(java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(0.10f, 0.10f, 0.22f, 0.22f, 0.85f)), 2000L, false);
        BirdTrackCore.UpdateResult switchOther = rawState.updateDetections(java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(0.70f, 0.70f, 0.82f, 0.82f, 0.90f)), 2050L, false);
        assertTrue(switchOther.targetTimedOutClear);
        assertTrue(switchOther.snapshot.hasPrimary);
        assertFalse(switchOther.snapshot.predicting);
        assertEquals(3, switchOther.snapshot.trackId);
        assertEquals(0.76f, switchOther.snapshot.headX, 1e-4f);
    }

    @Test
    public void birdTrackReprojectTranslationRollCancellationAndGuards() {
        BirdTrackCore.DetectionBox cand = new BirdTrackCore.DetectionBox(0.10f, 0.20f, 0.20f, 0.30f, 0.72f);
        BirdTrackCore.TrackSnapshot base = new BirdTrackCore.TrackSnapshot(
                true, 0.40f, 0.40f, 0.60f, 0.60f, 0.90f, 0.50f, 0.47f, false, 1, 1000L,
                new BirdTrackCore.DetectionBox[]{cand},
                1_000_000_000L, 10f, -5f, 2.0f, 2.0f, 1000f, 1000f, 42);

        // 1. Pure translation: dxGl = 2.0 * (50 + (10 - 10)) = +100 -> +0.10 u; dyGl = 2.0 * (-25) = -50 -> +0.05 v
        BirdTrackCore.TrackSnapshot shifted = BirdTrackCore.reprojectSnapshotToFrame(
                base, 1_100_000_000L, 10f, -5f, 2.0f, 2.0f, 1000f, 1000f, 42,
                50f, -25f, 0f);
        assertEquals(0.50f, shifted.left, 1e-5f);
        assertEquals(0.45f, shifted.top, 1e-5f);
        assertEquals(0.70f, shifted.right, 1e-5f);
        assertEquals(0.65f, shifted.bottom, 1e-5f);
        assertEquals(0.60f, shifted.headX, 1e-5f);
        assertEquals(0.52f, shifted.headY, 1e-5f);
        assertEquals(1, shifted.candidates.length);
        assertEquals(0.20f, shifted.candidates[0].left, 1e-5f);
        assertEquals(0.25f, shifted.candidates[0].top, 1e-5f);
        assertEquals(1_000_000_000L, shifted.captureRealtimeNs);

        // 2. EIS translation + roll cancel out gyro step -> zero net change
        BirdTrackCore.TrackSnapshot canceled = BirdTrackCore.reprojectSnapshotToFrame(
                base, 1_100_000_000L, 10f + 50f, -5f - 25f, 2.0f + 3.5f, 2.0f, 1000f, 1000f, 42,
                -50f, 25f, -3.5f);
        assertEquals(base.left, canceled.left, 1e-5f);
        assertEquals(base.top, canceled.top, 1e-5f);
        assertEquals(base.headX, canceled.headX, 1e-5f);
        assertEquals(base.headY, canceled.headY, 1e-5f);

        // 3. Aspect-aware 90-deg CCW roll around center on 16:9 (1600x900)
        // Point (0.75, 0.50) -> xGl = +400, yGl = 0 -> rot +90deg -> rxGl = 0, ryGl = +400 -> ncx = 0.5, ncy = 0.5 - 400/900
        BirdTrackCore.TrackSnapshot wide = new BirdTrackCore.TrackSnapshot(
                true, 0.70f, 0.45f, 0.80f, 0.55f, 0.88f, 0.75f, 0.50f, false, 1, 1000L,
                BirdTrackCore.TrackSnapshot.NO_CANDIDATES,
                1_000_000_000L, 0f, 0f, 0f, 1.0f, 1600f, 900f, 7);
        BirdTrackCore.TrackSnapshot rolled = BirdTrackCore.reprojectSnapshotToFrame(
                wide, 1_050_000_000L, 0f, 0f, 0f, 1.0f, 1600f, 900f, 7,
                0f, 0f, 90f);
        assertEquals(0.50f, rolled.headX, 1e-4f);
        assertEquals(0.50f - 400f / 900f, rolled.headY, 1e-4f);

        // 4. Guards: captureRealtimeNs <= 0, cur <= cap, age > 500ms, slotKey mismatch, legacy 12-arg
        assertSame(base, BirdTrackCore.reprojectSnapshotToFrame(
                base, 1_000_000_000L, 20f, 20f, 5f, 2f, 1000f, 1000f, 42, 40f, 40f, 5f));
        assertSame(base, BirdTrackCore.reprojectSnapshotToFrame(
                base, 1_500_000_001L, 20f, 20f, 5f, 2f, 1000f, 1000f, 42, 40f, 40f, 5f));
        assertSame(base, BirdTrackCore.reprojectSnapshotToFrame(
                base, 1_100_000_000L, 20f, 20f, 5f, 2f, 1000f, 1000f, 99, 40f, 40f, 5f));
        BirdTrackCore.TrackSnapshot legacy = new BirdTrackCore.TrackSnapshot(
                true, 0.4f, 0.4f, 0.6f, 0.6f, 0.9f, 0.5f, 0.47f, false, 1, 1000L, null);
        assertSame(legacy, BirdTrackCore.reprojectSnapshotToFrame(
                legacy, 1_100_000_000L, 20f, 20f, 5f, 2f, 1000f, 1000f, 0, 40f, 40f, 5f));
    }

    @Test
    public void birdTrackerPriorBasedConvergenceAndAdaptiveSmoothing() {
        assertEquals(BirdTrackCore.EMA_POS_ALPHA, BirdTrackCore.computeAdaptivePosAlpha(0.005f), 1e-6f);
        assertEquals(BirdTrackCore.EMA_POS_ALPHA, BirdTrackCore.computeAdaptivePosAlpha(0.015f), 1e-6f);
        assertEquals(BirdTrackCore.EMA_POS_ALPHA_MAX, BirdTrackCore.computeAdaptivePosAlpha(0.15f), 1e-6f);

        // Constant velocity target moving +0.10 per 100ms: prior prediction equals measurement -> zero drag-back
        BirdTrackCore.TrackerState state = new BirdTrackCore.TrackerState();
        state.updateDetections(java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(0.10f, 0.40f, 0.20f, 0.50f, 0.90f)), 1000L, true);
        state.updateDetections(java.util.Collections.singletonList(
                new BirdTrackCore.DetectionBox(0.20f, 0.40f, 0.30f, 0.50f, 0.90f)), 1100L, true);
        // Step several steady cycles and verify tracking does not lag behind steady motion
        float prevError = Float.MAX_VALUE;
        for (int k = 2; k <= 6; k++) {
            float targetLeft = 0.10f + k * 0.08f;
            BirdTrackCore.TrackSnapshot snap = state.updateDetections(java.util.Collections.singletonList(
                    new BirdTrackCore.DetectionBox(targetLeft, 0.40f, targetLeft + 0.10f, 0.50f, 0.90f)),
                    1000L + k * 100L, true).snapshot;
            float snapCx = 0.5f * (snap.left + snap.right);
            float targetCx = targetLeft + 0.05f;
            prevError = Math.abs(targetCx - snapCx);
        }
        assertTrue("Expected steady-velocity convergence within 0.015, got " + prevError, prevError < 0.015f);
    }


    @Test
    public void birdTrackerDualThresholdOcclusionHoldWithoutFalseAcquire() {
        BirdTrackCore.TrackerState state = new BirdTrackCore.TrackerState();
        // Low-score detection (0.22) must NOT trigger new target acquisition
        BirdTrackCore.UpdateResult initLow = state.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.30f, 0.30f, 0.50f, 0.50f, 0.22f)),
                1000L, true);
        assertFalse(initLow.snapshot.hasPrimary);
        assertEquals(0, initLow.snapshot.candidates.length);

        // High-score detection locks trackId=1
        BirdTrackCore.UpdateResult locked = state.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.30f, 0.30f, 0.50f, 0.50f, 0.80f)),
                1100L, true);
        assertTrue(locked.snapshot.hasPrimary);
        assertEquals(1, locked.snapshot.trackId);

        // Branch occlusion drops score to 0.22 near locked box -> must hold lock without resetting
        BirdTrackCore.UpdateResult occluded = state.updateDetections(
                java.util.Arrays.asList(
                        new BirdTrackCore.DetectionBox(0.32f, 0.31f, 0.51f, 0.49f, 0.22f),
                        new BirdTrackCore.DetectionBox(0.75f, 0.75f, 0.85f, 0.85f, 0.21f)),
                1200L, true);
        assertTrue(occluded.snapshot.hasPrimary);
        assertEquals(1, occluded.snapshot.trackId);
        assertFalse(occluded.snapshot.predicting);
        // Unrelated low-score box must not pollute candidates
        assertEquals(0, occluded.snapshot.candidates.length);
    }

    @Test
    public void birdTrackerTakeoffFastMotionLeadAndAfGateBoost() {
        BirdTrackCore.TrackerState state = new BirdTrackCore.TrackerState();
        state.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.20f, 0.40f, 0.30f, 0.50f, 0.85f)),
                1000L, true);
        // First fast frame should NOT immediately trigger fastMotion (anti-jitter 2-frame confirmation)
        BirdTrackCore.UpdateResult takeoff1 = state.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.34f, 0.35f, 0.52f, 0.53f, 0.82f)),
                1100L, true);
        assertTrue(takeoff1.snapshot.hasPrimary);
        assertEquals(1, takeoff1.snapshot.trackId);
        assertFalse(takeoff1.snapshot.fastMotion);
        // Second consecutive rightward frame confirms real takeoff
        BirdTrackCore.UpdateResult takeoff = state.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.50f, 0.32f, 0.70f, 0.52f, 0.84f)),
                1200L, true);
        assertTrue(takeoff.snapshot.hasPrimary);
        assertEquals(1, takeoff.snapshot.trackId);
        assertTrue(takeoff.snapshot.fastMotion);
        assertTrue(takeoff.snapshot.velX > 0.5f);

        float[] lead = new float[2];
        BirdTrackCore.computeLeadHeadPoint(takeoff.snapshot, BirdTrackCore.AF_LEAD_TIME_SEC, lead);
        assertTrue(lead[0] > takeoff.snapshot.headX);
        assertTrue((lead[0] - takeoff.snapshot.headX) <= BirdTrackCore.AF_MAX_LEAD_NORM + 1e-5f);

        // BirdAfGate dispatches faster during fastMotion (100ms vs 200ms in BALANCED)
        BirdTrackCore.BirdAfGate gate = new BirdTrackCore.BirdAfGate();
        gate.recordAfDispatched(0.50f, 0.50f, 1000L);
        assertFalse(gate.shouldDispatchAf(0.60f, 0.50f, 1110L, StabParams.BIRD_TIER_BALANCED, false, false));
        assertTrue(gate.shouldDispatchAf(0.60f, 0.50f, 1110L, StabParams.BIRD_TIER_BALANCED, false, true));

        // Primary hit test for tap-to-EV
        assertTrue(BirdTrackCore.isPointInsidePrimary(takeoff.snapshot, takeoff.snapshot.headX, takeoff.snapshot.headY, 0.025f));
        assertFalse(BirdTrackCore.isPointInsidePrimary(takeoff.snapshot, 0.02f, 0.02f, 0.025f));
    }

    @Test
    public void birdTrackYoloDecoderCocoSingleClassAndNms() {
        // 1) Standard Ultralytics COCO [1, 84, 3] normalized output with two overlapping birds + one non-bird
        int C = 84;
        int N = 100;
        float[] coco = new float[C * N];
        // Anchor 0: bird (class 14 -> channel 18) score 0.85 at center (0.5, 0.5), size (0.2, 0.2)
        coco[0 * N + 0] = 0.50f;
        coco[1 * N + 0] = 0.50f;
        coco[2 * N + 0] = 0.20f;
        coco[3 * N + 0] = 0.20f;
        coco[(4 + BirdTrackCore.COCO_BIRD_CLASS_INDEX) * N + 0] = 0.85f;
        // Anchor 1: overlapping duplicate bird score 0.62 -> should be suppressed by NMS
        coco[0 * N + 1] = 0.51f;
        coco[1 * N + 1] = 0.50f;
        coco[2 * N + 1] = 0.20f;
        coco[3 * N + 1] = 0.20f;
        coco[(4 + BirdTrackCore.COCO_BIRD_CLASS_INDEX) * N + 1] = 0.62f;
        // Anchor 2: person (class 0 -> channel 4) score 0.95, bird score 0.05 -> ignored
        coco[0 * N + 2] = 0.20f;
        coco[1 * N + 2] = 0.20f;
        coco[2 * N + 2] = 0.15f;
        coco[3 * N + 2] = 0.30f;
        coco[4 * N + 2] = 0.95f;
        coco[(4 + BirdTrackCore.COCO_BIRD_CLASS_INDEX) * N + 2] = 0.05f;

        java.util.List<BirdTrackCore.DetectionBox> out = new java.util.ArrayList<>();
        BirdTrackCore.decodeYoloDetections(
                coco, C, N, 640, 640,
                BirdTrackCore.TRACK_HOLD_MIN_SCORE, BirdTrackCore.YOLO_NMS_IOU_THRESHOLD,
                BirdTrackCore.YOLO_MAX_RESULTS, out);
        assertEquals(1, out.size());
        assertEquals(0.40f, out.get(0).left, 1e-4f);
        assertEquals(0.40f, out.get(0).top, 1e-4f);
        assertEquals(0.60f, out.get(0).right, 1e-4f);
        assertEquals(0.60f, out.get(0).bottom, 1e-4f);
        assertEquals(0.85f, out.get(0).score, 1e-4f);

        // 2) Single-class custom bird model [1, 5, 2] with pixel-space coordinates on 640x640
        int N2 = 20;
        float[] single = new float[5 * N2];
        single[0 * N2 + 0] = 320f;
        single[1 * N2 + 0] = 160f;
        single[2 * N2 + 0] = 128f;
        single[3 * N2 + 0] = 128f;
        single[4 * N2 + 0] = 0.24f; // Occluded bird above 0.18 hold threshold
        BirdTrackCore.decodeYoloDetections(
                single, 5, N2, 640, 640,
                BirdTrackCore.TRACK_HOLD_MIN_SCORE, BirdTrackCore.YOLO_NMS_IOU_THRESHOLD,
                BirdTrackCore.YOLO_MAX_RESULTS, out);
        assertEquals(1, out.size());
        assertEquals(0.40f, out.get(0).left, 1e-4f);
        assertEquals(0.15f, out.get(0).top, 1e-4f);
        assertEquals(0.60f, out.get(0).right, 1e-4f);
        assertEquals(0.35f, out.get(0).bottom, 1e-4f);
    }


    @Test
    public void birdTrackTwoClassBirdAndHeadOverridesGeometricHeadPoint() {
        int N = 20;
        float[] out2 = new float[6 * N];
        out2[0 * N + 0] = 0.40f;
        out2[1 * N + 0] = 0.40f;
        out2[2 * N + 0] = 0.40f;
        out2[3 * N + 0] = 0.40f;
        out2[4 * N + 0] = 0.90f;
        out2[0 * N + 1] = 0.52f;
        out2[1 * N + 1] = 0.50f;
        out2[2 * N + 1] = 0.08f;
        out2[3 * N + 1] = 0.08f;
        out2[5 * N + 1] = 0.88f;

        java.util.List<BirdTrackCore.DetectionBox> boxes = new java.util.ArrayList<>();
        BirdTrackCore.decodeYoloDetections(
                out2, 6, N, 320, 320,
                BirdTrackCore.CLASS_MODE_BIRD_HEAD,
                BirdTrackCore.TRACK_HOLD_MIN_SCORE, BirdTrackCore.YOLO_NMS_IOU_THRESHOLD,
                BirdTrackCore.YOLO_MAX_RESULTS, boxes);
        assertEquals(1, boxes.size());
        assertTrue(boxes.get(0).hasAiHead);
        assertEquals(0.52f, boxes.get(0).aiHeadX, 1e-4f);
        assertEquals(0.50f, boxes.get(0).aiHeadY, 1e-4f);

        BirdTrackCore.TrackerState state = new BirdTrackCore.TrackerState();
        BirdTrackCore.TrackSnapshot snap = state.updateDetections(boxes, 1000L, true).snapshot;
        assertTrue(snap.hasPrimary);
        assertEquals(0.52f, snap.headX, 1e-4f);
        assertEquals(0.50f, snap.headY, 1e-4f);

        assertEquals("bird_detector_yolo11n.tflite", BirdTrackCore.modelAssetPath(BirdTrackCore.MODEL_YOLO11N));
        assertEquals(BirdTrackCore.RES_416, BirdTrackCore.normalizeInputRes(416));
        assertEquals(BirdTrackCore.RES_AUTO, BirdTrackCore.normalizeInputRes(999));
        assertEquals("雙類(鳥+鳥頭)", BirdTrackCore.classModeLabel(BirdTrackCore.CLASS_MODE_BIRD_HEAD));
    }

    @Test
    public void gpuPhotoRotatedCropUvBoundsAndBirdFloatLut() {
        float[] uv = new float[4];
        // 0 deg: center 50% crop on 4000x3000 -> [0.25, 0.75, 0.25, 0.75]
        GpuPhotoProcessor.computeRotatedCropUvBounds(4000, 3000, 0, 1000, 750, 3000, 2250, uv);
        assertArrayEquals(new float[]{0.25f, 0.75f, 0.25f, 0.75f}, uv, 1e-5f);

        // 90 deg CW: rotated size is 3000x4000; top-half crop [0..3000, 0..2000] maps to src u=[0..0.5], v=[0..1]
        GpuPhotoProcessor.computeRotatedCropUvBounds(4000, 3000, 90, 0, 0, 3000, 2000, uv);
        assertArrayEquals(new float[]{0.0f, 0.5f, 0.0f, 1.0f}, uv, 1e-5f);

        // 270 deg CW: rotated size is 3000x4000; top-half crop [0..3000, 0..2000] maps to src u=[0.5..1.0], v=[0..1]
        GpuPhotoProcessor.computeRotatedCropUvBounds(4000, 3000, 270, 0, 0, 3000, 2000, uv);
        assertArrayEquals(new float[]{0.5f, 1.0f, 0.0f, 1.0f}, uv, 1e-5f);

        // BirdTracker float LUT endpoints and midpoint
        assertEquals(0.0f, BirdTracker.BYTE_TO_UNIT_FLOAT[0], 1e-6f);
        assertEquals(1.0f, BirdTracker.BYTE_TO_UNIT_FLOAT[255], 1e-6f);
        assertEquals(128 / 255.0f, BirdTracker.BYTE_TO_UNIT_FLOAT[128], 1e-6f);
    }

    @Test
    public void birdTrackerIndependentFlightPredictToggle() {
        BirdTrackCore.TrackerState state = new BirdTrackCore.TrackerState();
        state.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.20f, 0.40f, 0.30f, 0.50f, 0.85f)),
                1000L, true, false);
        BirdTrackCore.UpdateResult moveNoFlight = state.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.34f, 0.35f, 0.52f, 0.53f, 0.82f)),
                1100L, true, false);
        assertTrue(moveNoFlight.snapshot.hasPrimary);
        assertFalse(moveNoFlight.snapshot.fastMotion);
        BirdTrackCore.UpdateResult occHold = state.updateDetections(
                java.util.Collections.emptyList(), 1250L, true, false);
        assertTrue(occHold.snapshot.hasPrimary);
        assertTrue(occHold.snapshot.predicting);

        BirdTrackCore.TrackerState state2 = new BirdTrackCore.TrackerState();
        state2.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.20f, 0.40f, 0.30f, 0.50f, 0.85f)),
                1000L, true, true);
        BirdTrackCore.UpdateResult lowScoreJump = state2.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.28f, 0.40f, 0.38f, 0.50f, 0.22f)),
                1100L, true, true);
        assertTrue(lowScoreJump.snapshot.hasPrimary);
        assertFalse(lowScoreJump.snapshot.fastMotion);
    }

    @Test
    public void birdTrackTakeoffAntiJitterGyroCompensationAndDirectionCheck() {
        // 1) Camera hand-shake compensated by gyro+EIS: raw box shifts +0.10 right across 2 frames,
        //    but camera shifted +0.10 right too -> world-relative motion ~ 0 -> must NOT trigger fastMotion.
        BirdTrackCore.TrackerState gyroState = new BirdTrackCore.TrackerState();
        gyroState.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.30f, 0.40f, 0.40f, 0.50f, 0.88f)),
                1000L, true, true);
        // dispVw=1000, camDxGl=+100 => +0.10 normalized X shift from camera shake
        BirdTrackCore.UpdateResult shake1 = gyroState.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.40f, 0.40f, 0.50f, 0.50f, 0.88f)),
                1100L, true, true,
                100f, 0f, 0f, 1000f, 1000f, true);
        BirdTrackCore.UpdateResult shake2 = gyroState.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.50f, 0.40f, 0.60f, 0.50f, 0.88f)),
                1200L, true, true,
                100f, 0f, 0f, 1000f, 1000f, true);
        assertTrue(shake1.snapshot.hasPrimary);
        assertTrue(shake2.snapshot.hasPrimary);
        assertFalse(shake1.snapshot.fastMotion);
        assertFalse(shake2.snapshot.fastMotion);
        assertEquals(0f, shake2.snapshot.velX, 0.05f);

        // 2) Back-and-forth tremor (right then left) must NOT trigger fastMotion
        BirdTrackCore.TrackerState tremorState = new BirdTrackCore.TrackerState();
        tremorState.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.40f, 0.40f, 0.50f, 0.50f, 0.85f)),
                1000L, true, true);
        BirdTrackCore.UpdateResult t1 = tremorState.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.49f, 0.40f, 0.59f, 0.50f, 0.85f)),
                1100L, true, true);
        BirdTrackCore.UpdateResult t2 = tremorState.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.40f, 0.40f, 0.50f, 0.50f, 0.85f)),
                1200L, true, true);
        assertFalse(t1.snapshot.fastMotion);
        assertFalse(t2.snapshot.fastMotion);

        // 3) Hysteresis: once triggered by 2 consistent frames, stays active during hold window
        BirdTrackCore.TrackerState hystState = new BirdTrackCore.TrackerState();
        hystState.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.20f, 0.40f, 0.30f, 0.50f, 0.85f)),
                1000L, true, true);
        hystState.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.30f, 0.40f, 0.40f, 0.50f, 0.85f)),
                1100L, true, true);
        BirdTrackCore.UpdateResult entered = hystState.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.40f, 0.40f, 0.50f, 0.50f, 0.85f)),
                1200L, true, true);
        assertTrue(entered.snapshot.fastMotion);
        // Brief pause 100ms later within FAST_MOTION_HOLD_MS keeps fastMotion without flicker
        BirdTrackCore.UpdateResult held = hystState.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.41f, 0.40f, 0.51f, 0.50f, 0.85f)),
                1300L, true, true);
        assertTrue(held.snapshot.fastMotion);
    }

    @Test
    public void birdTrackYoloEyePoseKeypointDecoder() {
        // Legacy MODEL_EYE_POSE migrates to YOLO11N for Stage-1; eye-pose asset is dedicated Stage-2
        assertEquals(BirdTrackCore.MODEL_YOLO11N, BirdTrackCore.normalizeModelType(BirdTrackCore.MODEL_EYE_POSE));
        assertEquals("bird_detector_eye_pose.tflite", BirdTrackCore.EYE_POSE_MODEL_ASSET_PATH);
        assertEquals(BirdTrackCore.CLASS_MODE_EYE_POSE, BirdTrackCore.normalizeClassMode(BirdTrackCore.CLASS_MODE_EYE_POSE));

        // Synthetic [1, 23, 30] channels-first YOLO11n-pose output (640x640 pixel coords, anchors > channels)
        int channels = 23;
        int anchors = 30;
        float[] flat = new float[channels * anchors];
        // Anchor 0: bird box centered at (320, 320), size (200, 200), score 0.90, right_eye (kpt 2) at (360, 260) conf 0.92
        flat[0 * anchors + 0] = 320f;
        flat[1 * anchors + 0] = 320f;
        flat[2 * anchors + 0] = 200f;
        flat[3 * anchors + 0] = 200f;
        flat[4 * anchors + 0] = 0.90f;
        // kpt 1 left_eye low conf
        flat[(5 + 3) * anchors + 0] = 280f;
        flat[(5 + 4) * anchors + 0] = 260f;
        flat[(5 + 5) * anchors + 0] = 0.10f;
        // kpt 2 right_eye high conf
        flat[(5 + 6) * anchors + 0] = 360f;
        flat[(5 + 7) * anchors + 0] = 260f;
        flat[(5 + 8) * anchors + 0] = 0.92f;

        // Anchor 1: second bird with both eyes occluded, head_top (kpt 3) + beak (kpt 0) visible
        flat[0 * anchors + 1] = 100f;
        flat[1 * anchors + 1] = 100f;
        flat[2 * anchors + 1] = 120f;
        flat[3 * anchors + 1] = 120f;
        flat[4 * anchors + 1] = 0.80f;
        // kpt 0 beak at (140, 80) conf 0.85
        flat[5 * anchors + 1] = 140f;
        flat[6 * anchors + 1] = 80f;
        flat[7 * anchors + 1] = 0.85f;
        // kpt 3 head_top at (100, 60) conf 0.90
        flat[(5 + 9) * anchors + 1] = 100f;
        flat[(5 + 10) * anchors + 1] = 60f;
        flat[(5 + 11) * anchors + 1] = 0.90f;

        java.util.List<BirdTrackCore.DetectionBox> out = new java.util.ArrayList<>();
        BirdTrackCore.decodeYoloDetections(
                flat, channels, anchors, 640, 640,
                BirdTrackCore.CLASS_MODE_AUTO, 0.35f, 0.45f, 8, out);
        assertEquals(2, out.size());
        // Anchor 0 (highest score) locked onto right_eye (360/640 = 0.5625, 260/640 = 0.40625)
        BirdTrackCore.DetectionBox b0 = out.get(0);
        assertTrue(b0.hasAiHead);
        assertEquals(360f / 640f, b0.aiHeadX, 1e-4f);
        assertEquals(260f / 640f, b0.aiHeadY, 1e-4f);
        // Anchor 1 fell back to 0.55 * head_top + 0.45 * beak
        BirdTrackCore.DetectionBox b1 = out.get(1);
        assertTrue(b1.hasAiHead);
        assertEquals((0.55f * 100f + 0.45f * 140f) / 640f, b1.aiHeadX, 1e-4f);
        assertEquals((0.55f * 60f + 0.45f * 80f) / 640f, b1.aiHeadY, 1e-4f);

        // Propagates hasAiHead through TrackerState into TrackSnapshot
        BirdTrackCore.TrackerState st = new BirdTrackCore.TrackerState();
        BirdTrackCore.UpdateResult res = st.updateDetections(java.util.Collections.singletonList(b0), 1000L, true, true);
        assertTrue(res.snapshot.hasPrimary);
        assertTrue(res.snapshot.hasAiHead);
        assertEquals(360f / 640f, res.snapshot.headX, 1e-4f);
        assertEquals(260f / 640f, res.snapshot.headY, 1e-4f);
    }

    @Test
    public void birdTrackTwoStageEyePoseRoiCropAndMinScoreThreshold() {
        // 1) Stage-2 ROI crop around a small distant bird zooms in squarely around the bird
        BirdTrackCore.DetectionBox smallBird = new BirdTrackCore.DetectionBox(0.45f, 0.45f, 0.55f, 0.55f, 0.80f);
        float[] roi = new float[4];
        BirdTrackCore.computeEyePoseCropRoi(smallBird, roi);
        assertEquals(roi[2] - roi[0], roi[3] - roi[1], 1e-4f);
        assertTrue(roi[0] <= smallBird.left && roi[2] >= smallBird.right);
        assertTrue(roi[1] <= smallBird.top && roi[3] >= smallBird.bottom);

        // Eye detected at ROI center-top (0.60, 0.35) maps back inside Stage-1 bird box
        BirdTrackCore.DetectionBox roiEyeDet = new BirdTrackCore.DetectionBox(
                0.20f, 0.20f, 0.80f, 0.80f, 0.78f, true, 0.60f, 0.35f);
        BirdTrackCore.DetectionBox mapped = BirdTrackCore.mapEyePoseRoiResultToFullFrame(
                java.util.Collections.singletonList(roiEyeDet), roi[0], roi[1], roi[2], roi[3], smallBird);
        assertTrue(mapped.hasAiHead);
        float expectedX = roi[0] + 0.60f * (roi[2] - roi[0]);
        float expectedY = roi[1] + 0.35f * (roi[3] - roi[1]);
        assertEquals(expectedX, mapped.aiHeadX, 1e-4f);
        assertEquals(expectedY, mapped.aiHeadY, 1e-4f);

        // False positive eye outside Stage-1 bird box is rejected -> falls back to Stage-1 bird without AI head
        BirdTrackCore.DetectionBox badRoiDet = new BirdTrackCore.DetectionBox(
                0.0f, 0.0f, 0.15f, 0.15f, 0.90f, true, 0.02f, 0.02f);
        BirdTrackCore.DetectionBox rejected = BirdTrackCore.mapEyePoseRoiResultToFullFrame(
                java.util.Collections.singletonList(badRoiDet), roi[0], roi[1], roi[2], roi[3], smallBird);
        assertFalse(rejected.hasAiHead);

        // 2) Configurable minScore threshold: 0.52 detection ignored when threshold is 0.60, acquired when 0.50
        BirdTrackCore.TrackerState stHigh = new BirdTrackCore.TrackerState();
        BirdTrackCore.UpdateResult rReject = stHigh.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.30f, 0.30f, 0.50f, 0.50f, 0.52f)),
                1000L, true, false, 0f, 0f, 0f, 0f, 0f, false, 0.60f);
        assertFalse(rReject.snapshot.hasPrimary);
        assertEquals(0, rReject.snapshot.candidates.length);

        BirdTrackCore.UpdateResult rAccept = stHigh.updateDetections(
                java.util.Collections.singletonList(
                        new BirdTrackCore.DetectionBox(0.30f, 0.30f, 0.50f, 0.50f, 0.52f)),
                1100L, true, false, 0f, 0f, 0f, 0f, 0f, false, 0.50f);
        assertTrue(rAccept.snapshot.hasPrimary);
    }

    private static StabParams makeEisZslTestParams(
            int zslWarmTimeoutSec,
            boolean zslEnabled,
            boolean dampedBias,
            boolean rsStrips,
            boolean visualHybrid) {
        LensCatalog.DeviceProfile prof = LensCatalog.createFallbackProfile();
        return new StabParams(
                prof,
                StabParams.MODE_PHOTO,
                prof.defaultSlotIndex,
                null, null, null, null, null,
                StabParams.ASPECT_4_3, 0, 0, StabParams.FMT_JPG, StabParams.PHOTO_SAVE_ORIG_ONLY,
                StabParams.STACK_RAW_MFNR, 4, zslEnabled, zslWarmTimeoutSec,
                false, true, 3, StabParams.MF_ENGINE_RAW,
                StabParams.VASPECT_16_9, StabParams.VRES_1080P, 30, StabParams.VCODEC_HEVC, StabParams.VBITRATE_HIGH,
                false, StabParams.VSAMPLE_NATIVE,
                StabParams.EDGE_FAST, StabParams.NR_MINIMAL, false, StabParams.COLOR_NATIVE,
                "", "", 1.0f, true,
                30, true, StabParams.VSTAB_OFF, -1,
                1.0f, 1.25f, StabParams.EIS_STANDARD, 1.0f, StabParams.COMP_RESIDUAL, 0f,
                false, false, false, true,
                dampedBias, rsStrips, visualHybrid, StabParams.DEFAULT_EIS_DAMPING_PRESET,
                true, 400, true, 1_000_000L, true, 0f, false, 0f, true,
                false, StabParams.DEFAULT_BIRD_TRACK_TIER, false,
                StabParams.DEFAULT_EIS_RS_STRIP_COUNT, StabParams.DEFAULT_ROLL_STRENGTH,
                true, false, true);
    }
}

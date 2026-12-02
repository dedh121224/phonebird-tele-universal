package com.phonebird.tele;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class CubeLutTest {

    @Test
    public void parseAndSampleIdentityAndScaledCube() throws Exception {
        String cube =
                "# Comment line\n" +
                "TITLE \"Test 709\"\n" +
                "LUT_3D_SIZE 2\n" +
                "DOMAIN_MIN 0.0 0.0 0.0\n" +
                "DOMAIN_MAX 1.0 1.0 1.0\n" +
                "0.0 0.0 0.0\n" +
                "1.0 0.0 0.0\n" +
                "0.0 1.0 0.0\n" +
                "1.0 1.0 0.0\n" +
                "0.0 0.0 1.0\n" +
                "1.0 0.0 1.0\n" +
                "0.0 1.0 1.0\n" +
                "0.8 0.9 1.0\n";

        CubeLut lut = CubeLut.parse(new ByteArrayInputStream(cube.getBytes(StandardCharsets.UTF_8)));
        assertEquals("Test 709", lut.title);
        assertEquals(2, lut.size);

        float[] out = new float[3];
        lut.sample(0.25f, 0.5f, 0.0f, out);
        assertEquals(0.25f, out[0], 1e-4f);
        assertEquals(0.50f, out[1], 1e-4f);
        assertEquals(0.00f, out[2], 1e-4f);

        lut.sample(1.0f, 1.0f, 1.0f, out);
        assertEquals(0.8f, out[0], 1e-4f);
        assertEquals(0.9f, out[1], 1e-4f);
        assertEquals(1.0f, out[2], 1e-4f);

        byte[] rgba = lut.toRgba8Bytes();
        assertEquals(8 * 4, rgba.length);
        assertEquals((byte) 255, rgba[3]);
    }

    @Test
    public void rejects1DLutAndWrongLineCount() {
        String lut1d = "LUT_1D_SIZE 4\n0 0 0\n1 1 1\n";
        try {
            CubeLut.parse(new ByteArrayInputStream(lut1d.getBytes(StandardCharsets.UTF_8)));
            fail("Expected IllegalArgumentException for 1D LUT");
        } catch (IllegalArgumentException expected) {
            // ok
        } catch (Exception e) {
            fail("Unexpected exception: " + e);
        }

        String badCount = "LUT_3D_SIZE 2\n0 0 0\n1 1 1\n";
        try {
            CubeLut.parse(new ByteArrayInputStream(badCount.getBytes(StandardCharsets.UTF_8)));
            fail("Expected IllegalArgumentException for mismatched entry count");
        } catch (IllegalArgumentException expected) {
            // ok
        } catch (Exception e) {
            fail("Unexpected exception: " + e);
        }
    }
}

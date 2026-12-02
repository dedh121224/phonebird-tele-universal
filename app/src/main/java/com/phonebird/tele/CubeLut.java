package com.phonebird.tele;

import android.graphics.Bitmap;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class CubeLut {
    public final String title;
    public final int size;
    public final float[] domainMin;
    public final float[] domainMax;
    public final float[] rgb;

    private CubeLut(String title, int size, float[] domainMin, float[] domainMax, float[] rgb) {
        this.title = title;
        this.size = size;
        this.domainMin = domainMin;
        this.domainMax = domainMax;
        this.rgb = rgb;
    }

    public static CubeLut parseFile(File file) throws IOException {
        try (FileInputStream fis = new FileInputStream(file)) {
            return parse(fis);
        }
    }

    public static CubeLut parse(InputStream in) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String title = "";
        int size = -1;
        float[] dMin = {0f, 0f, 0f};
        float[] dMax = {1f, 1f, 1f};
        List<Float> values = new ArrayList<>(33 * 33 * 33 * 3);

        String line;
        while ((line = reader.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;

            if (line.startsWith("TITLE")) {
                int q1 = line.indexOf('"');
                int q2 = line.lastIndexOf('"');
                if (q1 >= 0 && q2 > q1) {
                    title = line.substring(q1 + 1, q2);
                } else {
                    title = line.substring(5).trim();
                }
                continue;
            }
            if (line.startsWith("LUT_1D_SIZE")) {
                throw new IllegalArgumentException("不支援 1D LUT，請匯入 3D .cube LUT");
            }
            if (line.startsWith("LUT_3D_SIZE")) {
                String[] parts = line.split("\\s+");
                if (parts.length < 2) throw new IllegalArgumentException("LUT_3D_SIZE 格式錯誤");
                size = Integer.parseInt(parts[1]);
                if (size < 2 || size > 65) {
                    throw new IllegalArgumentException("LUT_3D_SIZE 超出範圍 (2..65): " + size);
                }
                continue;
            }
            if (line.startsWith("DOMAIN_MIN")) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 4) {
                    dMin[0] = Float.parseFloat(parts[1]);
                    dMin[1] = Float.parseFloat(parts[2]);
                    dMin[2] = Float.parseFloat(parts[3]);
                }
                continue;
            }
            if (line.startsWith("DOMAIN_MAX")) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 4) {
                    dMax[0] = Float.parseFloat(parts[1]);
                    dMax[1] = Float.parseFloat(parts[2]);
                    dMax[2] = Float.parseFloat(parts[3]);
                }
                continue;
            }
            if (Character.isLetter(line.charAt(0))) {
                continue;
            }
            String[] nums = line.split("\\s+");
            if (nums.length >= 3) {
                values.add(Float.parseFloat(nums[0]));
                values.add(Float.parseFloat(nums[1]));
                values.add(Float.parseFloat(nums[2]));
            }
        }

        if (size < 2) {
            throw new IllegalArgumentException("找不到有效的 LUT_3D_SIZE");
        }
        int expectedFloats = size * size * size * 3;
        if (values.size() != expectedFloats) {
            throw new IllegalArgumentException("LUT 資料筆數不符: 預期 " + (expectedFloats / 3)
                    + " 筆，實際 " + (values.size() / 3) + " 筆");
        }
        float[] rgbArr = new float[expectedFloats];
        for (int i = 0; i < expectedFloats; i++) {
            rgbArr[i] = values.get(i);
        }
        return new CubeLut(title, size, dMin, dMax, rgbArr);
    }

    public byte[] toRgba8Bytes() {
        int texels = size * size * size;
        byte[] out = new byte[texels * 4];
        for (int i = 0; i < texels; i++) {
            float r = clamp01(rgb[i * 3]);
            float g = clamp01(rgb[i * 3 + 1]);
            float b = clamp01(rgb[i * 3 + 2]);
            out[i * 4] = (byte) Math.round(r * 255f);
            out[i * 4 + 1] = (byte) Math.round(g * 255f);
            out[i * 4 + 2] = (byte) Math.round(b * 255f);
            out[i * 4 + 3] = (byte) 255;
        }
        return out;
    }

    public void sample(float rIn, float gIn, float bIn, float[] outRgb) {
        float nr = normalizeChannel(rIn, domainMin[0], domainMax[0]);
        float ng = normalizeChannel(gIn, domainMin[1], domainMax[1]);
        float nb = normalizeChannel(bIn, domainMin[2], domainMax[2]);

        float maxIdx = size - 1;
        float fr = nr * maxIdx;
        float fg = ng * maxIdx;
        float fb = nb * maxIdx;

        int r0 = Math.min(size - 2, Math.max(0, (int) Math.floor(fr)));
        int g0 = Math.min(size - 2, Math.max(0, (int) Math.floor(fg)));
        int b0 = Math.min(size - 2, Math.max(0, (int) Math.floor(fb)));
        int r1 = r0 + 1;
        int g1 = g0 + 1;
        int b1 = b0 + 1;

        float dr = fr - r0;
        float dg = fg - g0;
        float db = fb - b0;

        for (int ch = 0; ch < 3; ch++) {
            float c000 = val(r0, g0, b0, ch);
            float c100 = val(r1, g0, b0, ch);
            float c010 = val(r0, g1, b0, ch);
            float c110 = val(r1, g1, b0, ch);
            float c001 = val(r0, g0, b1, ch);
            float c101 = val(r1, g0, b1, ch);
            float c011 = val(r0, g1, b1, ch);
            float c111 = val(r1, g1, b1, ch);

            float c00 = c000 + (c100 - c000) * dr;
            float c10 = c010 + (c110 - c010) * dr;
            float c01 = c001 + (c101 - c001) * dr;
            float c11 = c011 + (c111 - c011) * dr;

            float c0 = c00 + (c10 - c00) * dg;
            float c1 = c01 + (c11 - c01) * dg;

            outRgb[ch] = clamp01(c0 + (c1 - c0) * db);
        }
    }

    private float val(int r, int g, int b, int ch) {
        return rgb[((b * size + g) * size + r) * 3 + ch];
    }

    public Bitmap applyToBitmap(Bitmap src, float strength) {
        int w = src.getWidth();
        int h = src.getHeight();
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        int[] row = new int[w];
        float[] tmp = new float[3];
        float st = clamp01(strength);
        for (int y = 0; y < h; y++) {
            src.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int p = row[x];
                int a = (p >>> 24) & 0xFF;
                float r = ((p >>> 16) & 0xFF) / 255f;
                float g = ((p >>> 8) & 0xFF) / 255f;
                float b = (p & 0xFF) / 255f;
                sample(r, g, b, tmp);
                float rr = r + (tmp[0] - r) * st;
                float gg = g + (tmp[1] - g) * st;
                float bb = b + (tmp[2] - b) * st;
                int ir = Math.min(255, Math.max(0, Math.round(rr * 255f)));
                int ig = Math.min(255, Math.max(0, Math.round(gg * 255f)));
                int ib = Math.min(255, Math.max(0, Math.round(bb * 255f)));
                row[x] = (a << 24) | (ir << 16) | (ig << 8) | ib;
            }
            out.setPixels(row, 0, w, 0, y, w, 1);
        }
        return out;
    }

    public static Bitmap applyMasterSoftToBitmap(Bitmap src, float strength) {
        int w = src.getWidth();
        int h = src.getHeight();
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        int[] row = new int[w];
        float st = clamp01(strength);
        for (int y = 0; y < h; y++) {
            src.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int p = row[x];
                int a = (p >>> 24) & 0xFF;
                float r = ((p >>> 16) & 0xFF) / 255f;
                float g = ((p >>> 8) & 0xFF) / 255f;
                float b = (p & 0xFF) / 255f;

                // Soft highlight roll-off + gentle natural contrast + slight desat
                float rSoft = softCurve(r);
                float gSoft = softCurve(g);
                float bSoft = softCurve(b);
                float luma = 0.2126f * rSoft + 0.7152f * gSoft + 0.0722f * bSoft;
                float sat = 0.92f;
                rSoft = clamp01((luma + (rSoft - luma) * sat) * 1.01f);
                gSoft = clamp01(luma + (gSoft - luma) * sat);
                bSoft = clamp01((luma + (bSoft - luma) * sat) * 0.985f);

                float rr = r + (rSoft - r) * st;
                float gg = g + (gSoft - g) * st;
                float bb = b + (bSoft - b) * st;
                int ir = Math.min(255, Math.max(0, Math.round(rr * 255f)));
                int ig = Math.min(255, Math.max(0, Math.round(gg * 255f)));
                int ib = Math.min(255, Math.max(0, Math.round(bb * 255f)));
                row[x] = (a << 24) | (ir << 16) | (ig << 8) | ib;
            }
            out.setPixels(row, 0, w, 0, y, w, 1);
        }
        return out;
    }

    private static float softCurve(float x) {
        // Lift shadows slightly, roll off highlights softly
        float lifted = x * 0.94f + 0.025f * (1f - x);
        float rolled = (lifted * (1.16f)) / (1f + 0.16f * lifted * lifted);
        return clamp01(rolled);
    }

    private static float normalizeChannel(float v, float min, float max) {
        float span = max - min;
        if (Math.abs(span) < 1e-6f) return clamp01(v);
        return clamp01((v - min) / span);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }
}

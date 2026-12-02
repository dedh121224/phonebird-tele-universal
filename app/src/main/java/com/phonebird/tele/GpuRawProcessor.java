package com.phonebird.tele;

import android.graphics.Bitmap;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLES31;
import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.List;

/**
 * Offscreen GLES 3.0+ / 3.1 GPU RAW Computational Pipeline:
 * - P2 GLES 3.1 Compute: direct RAW_SENSOR upload -> GPU 16x12 local tile alignment
 *   -> 4-phase race-free 8x8 DCT-II frequency-domain Wiener merge (GL_RGBA16F quad + GL_R32F weight)
 * - Two-pass tiled GPU develop:
 *   Pass 1: 5x5 Malvar-He-Cutler demosaic -> 17x13 LSC -> highlight-safe WB -> CCM
 *           -> post-RAW sensitivity boost -> HDR+ midtone lift -> C1 filmic shoulder -> sRGB -> S-curve/vibrance
 *   Pass 2: edge-aware YCbCr chroma bilateral denoise + non-haloing Y micro-contrast + MasterSoft / 3D .cube LUT -> BGRA
 */
public final class GpuRawProcessor {
    private static final String TAG = "GpuRawProcessor";
    static final int FINISH_PAD = 8;
    static final int GRID_X = 16;
    static final int GRID_Y = 12;

    static final String VS_ES3 =
            "#version 300 es\n" +
            "in vec4 aPosition;\n" +
            "in vec2 aTexCoord;\n" +
            "out vec2 vTexCoord;\n" +
            "void main() {\n" +
            "    gl_Position = aPosition;\n" +
            "    vTexCoord = aTexCoord;\n" +
            "}\n";

    static final String VS_PASS2_ES3 =
            "#version 300 es\n" +
            "in vec4 aPosition;\n" +
            "void main() {\n" +
            "    gl_Position = aPosition;\n" +
            "}\n";

    // --- Compute Shader 1: Single-frame direct RAW16 -> linear quad GL_RGBA16F (saves ~400ms CPU unpack) ---
    private static final String CS_UNPACK_SINGLE =
            "#version 310 es\n" +
            "layout(local_size_x = 16, local_size_y = 16) in;\n" +
            "precision highp float;\n" +
            "precision highp usampler2D;\n" +
            "uniform usampler2D uRawTex;\n" +
            "layout(rgba16f, binding = 0) writeonly uniform highp image2D uQuadOut;\n" +
            "uniform ivec2 uHalfSize;\n" +
            "uniform vec4 uBlack4;\n" +
            "uniform vec4 uInvRange4;\n" +
            "void main() {\n" +
            "    ivec2 h = ivec2(gl_GlobalInvocationID.xy);\n" +
            "    if (h.x >= uHalfSize.x || h.y >= uHalfSize.y) return;\n" +
            "    ivec2 p0 = h * 2;\n" +
            "    float r00 = float(texelFetch(uRawTex, p0, 0).r);\n" +
            "    float r10 = float(texelFetch(uRawTex, p0 + ivec2(1, 0), 0).r);\n" +
            "    float r01 = float(texelFetch(uRawTex, p0 + ivec2(0, 1), 0).r);\n" +
            "    float r11 = float(texelFetch(uRawTex, p0 + ivec2(1, 1), 0).r);\n" +
            "    vec4 norm = clamp((vec4(r00, r10, r01, r11) - uBlack4) * uInvRange4, 0.0, 1.0);\n" +
            "    imageStore(uQuadOut, h, norm);\n" +
            "}\n";

    // --- Compute Shader 2: GPU 16x12 local tile alignment on usampler2DArray ---
    private static final String CS_ALIGN_LOCAL =
            "#version 310 es\n" +
            "layout(local_size_x = 8, local_size_y = 8) in;\n" +
            "precision highp float;\n" +
            "precision highp usampler2DArray;\n" +
            "uniform usampler2DArray uRawArray;\n" +
            "layout(std430, binding = 2) writeonly buffer ShiftOutBuf {\n" +
            "    ivec2 outShifts[];\n" +
            "};\n" +
            "uniform ivec2 uHalfSize;\n" +
            "uniform int uRefIdx;\n" +
            "uniform int uAltIdx;\n" +
            "uniform ivec2 uGlobalShift;\n" +
            "uniform ivec2 uRedOffset;\n" +
            "uniform float uAltExpScale;\n" +
            "uniform vec4 uBlack4;\n" +
            "uniform vec4 uInvRange4;\n" +
            "shared float sBestCost[64];\n" +
            "shared int sBestDx[64];\n" +
            "shared int sBestDy[64];\n" +
            "shared int sTileSatLock;\n" +
            "float readHalfGreen(int layer, ivec2 h) {\n" +
            "    ivec2 p0 = h * 2;\n" +
            "    ivec2 g0 = ivec2(1 - uRedOffset.x, uRedOffset.y);\n" +
            "    ivec2 g1 = ivec2(uRedOffset.x, 1 - uRedOffset.y);\n" +
            "    int i0 = g0.y * 2 + g0.x;\n" +
            "    int i1 = g1.y * 2 + g1.x;\n" +
            "    float v0 = (float(texelFetch(uRawArray, ivec3(p0 + g0, layer), 0).r) - uBlack4[i0]) * uInvRange4[i0];\n" +
            "    float v1 = (float(texelFetch(uRawArray, ivec3(p0 + g1, layer), 0).r) - uBlack4[i1]) * uInvRange4[i1];\n" +
            "    return clamp(0.5 * (max(0.0, v0) + max(0.0, v1)), 0.0, 1.0);\n" +
            "}\n" +
            "void main() {\n" +
            "    int tx = int(gl_WorkGroupID.x);\n" +
            "    int ty = int(gl_WorkGroupID.y);\n" +
            "    int tid = int(gl_LocalInvocationIndex);\n" +
            "    int tileW = max(8, uHalfSize.x / 16);\n" +
            "    int tileH = max(8, uHalfSize.y / 12);\n" +
            "    int sx0 = max(8, tx * tileW);\n" +
            "    int sx1 = min(uHalfSize.x - 8, (tx == 15) ? uHalfSize.x : (tx + 1) * tileW);\n" +
            "    int sy0 = max(8, ty * tileH);\n" +
            "    int sy1 = min(uHalfSize.y - 8, (ty == 11) ? uHalfSize.y : (ty + 1) * tileH);\n" +
            "    int stepY = max(2, (sy1 - sy0) / 14);\n" +
            "    int stepX = max(2, (sx1 - sx0) / 14);\n" +
            "    if (tid == 0) {\n" +
            "        int satLock = 0;\n" +
            "        if (uAltExpScale > 1.35 && sx1 > sx0 && sy1 > sy0) {\n" +
            "            int refSat = 0;\n" +
            "            int refTot = 0;\n" +
            "            for (int y = sy0; y < sy1; y += stepY) {\n" +
            "                for (int x = sx0; x < sx1; x += stepX) {\n" +
            "                    if (readHalfGreen(uRefIdx, ivec2(x, y)) > 0.88) refSat++;\n" +
            "                    refTot++;\n" +
            "                }\n" +
            "            }\n" +
            "            if (refTot > 0 && refSat * 4 > refTot) satLock = 1;\n" +
            "        }\n" +
            "        sTileSatLock = satLock;\n" +
            "    }\n" +
            "    barrier();\n" +
            "    float bestC = 1e9;\n" +
            "    int bDx = uGlobalShift.x;\n" +
            "    int bDy = uGlobalShift.y;\n" +
            "    if (sTileSatLock == 0 && sx1 > sx0 && sy1 > sy0) {\n" +
            "        for (int cand = tid; cand < 169; cand += 64) {\n" +
            "            int dx = uGlobalShift.x + (cand % 13) - 6;\n" +
            "            int dy = uGlobalShift.y + (cand / 13) - 6;\n" +
            "            float sad = 0.0;\n" +
            "            int cnt = 0;\n" +
            "            for (int y = sy0; y < sy1; y += stepY) {\n" +
            "                int ay = y + dy;\n" +
            "                if (ay < 0 || ay >= uHalfSize.y) continue;\n" +
            "                for (int x = sx0; x < sx1; x += stepX) {\n" +
            "                    int ax = x + dx;\n" +
            "                    if (ax < 0 || ax >= uHalfSize.x) continue;\n" +
            "                    float refG = readHalfGreen(uRefIdx, ivec2(x, y));\n" +
            "                    if (uAltExpScale > 1.35 && refG > 0.90) continue;\n" +
            "                    float altG = min(1.0, readHalfGreen(uAltIdx, ivec2(ax, ay)) * uAltExpScale);\n" +
            "                    sad += abs(refG - altG);\n" +
            "                    cnt++;\n" +
            "                }\n" +
            "            }\n" +
            "            if (cnt >= ((uAltExpScale > 1.35) ? 8 : 16)) {\n" +
            "                float meanSad = sad / float(cnt);\n" +
            "                if (meanSad < bestC) {\n" +
            "                    bestC = meanSad;\n" +
            "                    bDx = dx;\n" +
            "                    bDy = dy;\n" +
            "                }\n" +
            "            }\n" +
            "        }\n" +
            "    }\n" +
            "    sBestCost[tid] = bestC;\n" +
            "    sBestDx[tid] = bDx;\n" +
            "    sBestDy[tid] = bDy;\n" +
            "    barrier();\n" +
            "    for (int stride = 32; stride > 0; stride >>= 1) {\n" +
            "        if (tid < stride && sBestCost[tid + stride] < sBestCost[tid]) {\n" +
            "            sBestCost[tid] = sBestCost[tid + stride];\n" +
            "            sBestDx[tid] = sBestDx[tid + stride];\n" +
            "            sBestDy[tid] = sBestDy[tid + stride];\n" +
            "        }\n" +
            "        barrier();\n" +
            "    }\n" +
            "    if (tid == 0) {\n" +
            "        outShifts[ty * 16 + tx] = ivec2(sBestDx[0], sBestDy[0]);\n" +
            "    }\n" +
            "}\n";

    // --- Compute Shader 3: Clear & Normalize SSBO accumulators (100% core GLES 3.1, no read/write image2D) ---
    private static final String CS_CLEAR_ACCUM =
            "#version 310 es\n" +
            "layout(local_size_x = 16, local_size_y = 16) in;\n" +
            "precision highp float;\n" +
            "layout(std430, binding = 0) writeonly buffer AccumValBuf {\n" +
            "    vec4 accumVal[];\n" +
            "};\n" +
            "layout(std430, binding = 1) writeonly buffer AccumWeightBuf {\n" +
            "    float accumWeight[];\n" +
            "};\n" +
            "uniform ivec2 uHalfSize;\n" +
            "void main() {\n" +
            "    ivec2 h = ivec2(gl_GlobalInvocationID.xy);\n" +
            "    if (h.x >= uHalfSize.x || h.y >= uHalfSize.y) return;\n" +
            "    int idx = h.y * uHalfSize.x + h.x;\n" +
            "    accumVal[idx] = vec4(0.0);\n" +
            "    accumWeight[idx] = 0.0;\n" +
            "}\n";

    private static final String CS_NORMALIZE_ACCUM =
            "#version 310 es\n" +
            "layout(local_size_x = 16, local_size_y = 16) in;\n" +
            "precision highp float;\n" +
            "layout(std430, binding = 0) readonly buffer AccumValBuf {\n" +
            "    vec4 accumVal[];\n" +
            "};\n" +
            "layout(std430, binding = 1) readonly buffer AccumWeightBuf {\n" +
            "    float accumWeight[];\n" +
            "};\n" +
            "layout(rgba16f, binding = 0) writeonly uniform highp image2D uQuadOut;\n" +
            "uniform ivec2 uHalfSize;\n" +
            "void main() {\n" +
            "    ivec2 h = ivec2(gl_GlobalInvocationID.xy);\n" +
            "    if (h.x >= uHalfSize.x || h.y >= uHalfSize.y) return;\n" +
            "    int idx = h.y * uHalfSize.x + h.x;\n" +
            "    vec4 val = accumVal[idx];\n" +
            "    float w = accumWeight[idx];\n" +
            "    imageStore(uQuadOut, h, (w > 1e-5) ? clamp(val / w, 0.0, 1.0) : vec4(0.0));\n" +
            "}\n";

    // --- Compute Shader 4 (P1 + P2): 8x8 2D DCT-II Frequency-Domain Wiener Merge in 4 disjoint phases ---
    private static final String CS_FREQ_WIENER_MERGE =
            "#version 310 es\n" +
            "layout(local_size_x = 8, local_size_y = 8) in;\n" +
            "precision highp float;\n" +
            "precision highp usampler2DArray;\n" +
            "layout(std430, binding = 0) buffer AccumValBuf {\n" +
            "    vec4 accumVal[];\n" +
            "};\n" +
            "layout(std430, binding = 1) buffer AccumWeightBuf {\n" +
            "    float accumWeight[];\n" +
            "};\n" +
            "uniform usampler2DArray uRawArray;\n" +
            "layout(std430, binding = 2) readonly buffer SmoothedShiftBuf {\n" +
            "    ivec2 shifts[];\n" +
            "};\n" +
            "uniform ivec2 uHalfSize;\n" +
            "uniform int uNumFrames;\n" +
            "uniform int uRefIdx;\n" +
            "uniform ivec2 uTileStrideOffset;\n" +
            "uniform ivec2 uMaxTileCoord;\n" +
            "uniform int uOnlySingleX;\n" +
            "uniform int uOnlySingleY;\n" +
            "uniform vec4 uBlack4;\n" +
            "uniform vec4 uInvRange4;\n" +
            "uniform vec4 uShrinkAlpha;\n" +
            "uniform float uNormScale;\n" +
            "uniform float uNormOffset;\n" +
            "uniform float uExpScale[8];\n" +
            "\n" +
            "const float DCT8[64] = float[64](\n" +
            "     0.35355339,  0.35355339,  0.35355339,  0.35355339,  0.35355339,  0.35355339,  0.35355339,  0.35355339,\n" +
            "     0.49039264,  0.41573481,  0.27778512,  0.09754516, -0.09754516, -0.27778512, -0.41573481, -0.49039264,\n" +
            "     0.46193977,  0.19134172, -0.19134172, -0.46193977, -0.46193977, -0.19134172,  0.19134172,  0.46193977,\n" +
            "     0.41573481, -0.09754516, -0.49039264, -0.27778512,  0.27778512,  0.49039264,  0.09754516, -0.41573481,\n" +
            "     0.35355339, -0.35355339, -0.35355339,  0.35355339,  0.35355339, -0.35355339, -0.35355339,  0.35355339,\n" +
            "     0.27778512, -0.49039264,  0.09754516,  0.41573481, -0.41573481, -0.09754516,  0.49039264, -0.27778512,\n" +
            "     0.19134172, -0.46193977,  0.46193977, -0.19134172, -0.19134172,  0.46193977, -0.46193977,  0.19134172,\n" +
            "     0.09754516, -0.27778512,  0.41573481, -0.49039264,  0.49039264, -0.41573481,  0.27778512, -0.09754516\n" +
            ");\n" +
            "const float HANN8[8] = float[8](\n" +
            "    0.03806023, 0.30865828, 0.69134172, 0.96193977, 0.96193977, 0.69134172, 0.30865828, 0.03806023\n" +
            ");\n" +
            "\n" +
            "shared float sTile[8][8];\n" +
            "shared float sTmp[8][8];\n" +
            "\n" +
            "ivec2 getTileShift(int altSlot, int cx, int cy) {\n" +
            "    float fxGrid = (float(cx) / max(1.0, float(uHalfSize.x))) * 16.0 - 0.5;\n" +
            "    float fyGrid = (float(cy) / max(1.0, float(uHalfSize.y))) * 12.0 - 0.5;\n" +
            "    int gx0 = clamp(int(floor(fxGrid)), 0, 15);\n" +
            "    int gy0 = clamp(int(floor(fyGrid)), 0, 11);\n" +
            "    int gx1 = min(15, gx0 + 1);\n" +
            "    int gy1 = min(11, gy0 + 1);\n" +
            "    float wx = clamp(fxGrid - float(gx0), 0.0, 1.0);\n" +
            "    float wy = clamp(fyGrid - float(gy0), 0.0, 1.0);\n" +
            "    int base = altSlot * 192;\n" +
            "    vec2 s00 = vec2(shifts[base + gy0 * 16 + gx0]);\n" +
            "    vec2 s10 = vec2(shifts[base + gy0 * 16 + gx1]);\n" +
            "    vec2 s01 = vec2(shifts[base + gy1 * 16 + gx0]);\n" +
            "    vec2 s11 = vec2(shifts[base + gy1 * 16 + gx1]);\n" +
            "    vec2 interp = mix(mix(s00, s10, wx), mix(s01, s11, wx), wy);\n" +
            "    return ivec2(int(round(interp.x)), int(round(interp.y)));\n" +
            "}\n" +
            "\n" +
            "void main() {\n" +
            "    int lx = int(gl_LocalInvocationID.x);\n" +
            "    int ly = int(gl_LocalInvocationID.y);\n" +
            "    int tx = (uOnlySingleX >= 0) ? uOnlySingleX : ((int(gl_WorkGroupID.x) * 2 + uTileStrideOffset.x) * 4);\n" +
            "    int ty = (uOnlySingleY >= 0) ? uOnlySingleY : ((int(gl_WorkGroupID.y) * 2 + uTileStrideOffset.y) * 4);\n" +
            "    if (tx > uMaxTileCoord.x || ty > uMaxTileCoord.y) return;\n" +
            "\n" +
            "    int manh = lx + ly;\n" +
            "    float cWiener = (manh == 0) ? 3.5 : ((manh <= 3) ? 5.5 : 8.5);\n" +
            "    vec4 outQuad = vec4(0.0);\n" +
            "\n" +
            "    for (int c = 0; c < 4; c++) {\n" +
            "        int ox = c & 1;\n" +
            "        int oy = (c >> 1) & 1;\n" +
            "        ivec2 pOff = ivec2(ox, oy);\n" +
            "        float bl = uBlack4[c];\n" +
            "        float invR = uInvRange4[c];\n" +
            "\n" +
            "        ivec2 rp = ivec2((tx + lx) * 2, (ty + ly) * 2) + pOff;\n" +
            "        float refRaw = (float(texelFetch(uRawArray, ivec3(rp, uRefIdx), 0).r) - bl) * invR;\n" +
            "        if (refRaw > 0.72) {\n" +
            "            float hlAcc = 0.0;\n" +
            "            float hlW = 0.0;\n" +
            "            int sSlot = 0;\n" +
            "            for (int sf = 0; sf < uNumFrames; sf++) {\n" +
            "                if (sf == uRefIdx) continue;\n" +
            "                ivec2 sd = getTileShift(sSlot, tx + 4, ty + 4);\n" +
            "                sSlot++;\n" +
            "                if (sf >= 8 || uExpScale[sf] <= 1.35) continue;\n" +
            "                int sx0 = tx + sd.x;\n" +
            "                int sy0 = ty + sd.y;\n" +
            "                if (sx0 < 0 || sx0 + 8 > uHalfSize.x || sy0 < 0 || sy0 + 8 > uHalfSize.y) continue;\n" +
            "                ivec2 sp = ivec2((sx0 + lx) * 2, (sy0 + ly) * 2) + pOff;\n" +
            "                float sAlt = (float(texelFetch(uRawArray, ivec3(sp, sf), 0).r) - bl) * invR;\n" +
            "                if (sAlt > 0.02) {\n" +
            "                    float linAlt = sAlt * uExpScale[sf];\n" +
            "                    float compAlt = (linAlt <= 0.68) ? linAlt : (0.68 + 0.32 * ((linAlt - 0.68) / ((linAlt - 0.68) + 0.42)));\n" +
            "                    hlAcc += compAlt;\n" +
            "                    hlW += 1.0;\n" +
            "                }\n" +
            "            }\n" +
            "            if (hlW > 0.0) {\n" +
            "                refRaw = mix(refRaw, hlAcc / hlW, smoothstep(0.72, 0.94, refRaw) * 0.92);\n" +
            "            }\n" +
            "        }\n" +
            "        sTile[ly][lx] = clamp(refRaw, -0.12, 1.0);\n" +
            "        barrier();\n" +
            "\n" +
            "        // Forward 2D DCT-II on reference block\n" +
            "        float rSum = 0.0;\n" +
            "        int uOff = lx * 8;\n" +
            "        for (int k = 0; k < 8; k++) {\n" +
            "            rSum += DCT8[uOff + k] * sTile[ly][k];\n" +
            "        }\n" +
            "        sTmp[ly][lx] = rSum;\n" +
            "        barrier();\n" +
            "\n" +
            "        float refDct = 0.0;\n" +
            "        int vOff = ly * 8;\n" +
            "        for (int k = 0; k < 8; k++) {\n" +
            "            refDct += DCT8[vOff + k] * sTmp[k][lx];\n" +
            "        }\n" +
            "        float meanI = sTmp[0][0] * 0.125;\n" +
            "        if (lx == 0 && ly == 0) meanI = refDct * 0.125;\n" +
            "        // Broadcast exact DC from (0,0) across workgroup so all 64 threads agree on sigma2\n" +
            "        barrier();\n" +
            "        if (lx == 0 && ly == 0) sTile[0][0] = refDct * 0.125;\n" +
            "        barrier();\n" +
            "        meanI = sTile[0][0];\n" +
            "        barrier();\n" +
            "\n" +
            "        float sigma2 = max(1e-7, uNormScale * max(0.0, meanI) + uNormOffset);\n" +
            "        float accDct = refDct;\n" +
            "        float wSum = 1.0;\n" +
            "\n" +
            "        int altSlot = 0;\n" +
            "        for (int f = 0; f < uNumFrames; f++) {\n" +
            "            if (f == uRefIdx) continue;\n" +
            "            ivec2 dShift = getTileShift(altSlot, tx + 4, ty + 4);\n" +
            "            altSlot++;\n" +
            "            float sc = (f < 8) ? uExpScale[f] : 1.0;\n" +
            "            if (sc > 1.35) continue;\n" +
            "            int ax0 = tx + dShift.x;\n" +
            "            int ay0 = ty + dShift.y;\n" +
            "            if (ax0 < 0 || ax0 + 8 > uHalfSize.x || ay0 < 0 || ay0 + 8 > uHalfSize.y) {\n" +
            "                continue;\n" +
            "            }\n" +
            "            ivec2 ap = ivec2((ax0 + lx) * 2, (ay0 + ly) * 2) + pOff;\n" +
            "            float altRaw = (float(texelFetch(uRawArray, ivec3(ap, f), 0).r) - bl) * invR;\n" +
            "            if (abs(sc - 1.0) > 0.10) altRaw *= sc;\n" +
            "            sTile[ly][lx] = clamp(altRaw, -0.12, 1.0);\n" +
            "            barrier();\n" +
            "\n" +
            "            float aRow = 0.0;\n" +
            "            for (int k = 0; k < 8; k++) {\n" +
            "                aRow += DCT8[uOff + k] * sTile[ly][k];\n" +
            "            }\n" +
            "            sTmp[ly][lx] = aRow;\n" +
            "            barrier();\n" +
            "\n" +
            "            float altDct = 0.0;\n" +
            "            for (int k = 0; k < 8; k++) {\n" +
            "                altDct += DCT8[vOff + k] * sTmp[k][lx];\n" +
            "            }\n" +
            "            barrier();\n" +
            "\n" +
            "            float diff = altDct - refDct;\n" +
            "            float nTerm = cWiener * sigma2;\n" +
            "            float wi = nTerm / (diff * diff + nTerm);\n" +
            "            accDct += wi * altDct;\n" +
            "            wSum += wi;\n" +
            "        }\n" +
            "\n" +
            "        float mergedCoef = accDct / max(1.0, wSum);\n" +
            "        if (manh > 0) {\n" +
            "            float resVar = sigma2 / max(1.0, wSum);\n" +
            "            float m2 = mergedCoef * mergedCoef;\n" +
            "            mergedCoef *= m2 / (m2 + uShrinkAlpha[c] * resVar + 1e-12);\n" +
            "        }\n" +
            "        sTile[ly][lx] = mergedCoef;\n" +
            "        barrier();\n" +
            "\n" +
            "        // Inverse 2D DCT-II\n" +
            "        float iRow = 0.0;\n" +
            "        for (int k = 0; k < 8; k++) {\n" +
            "            iRow += DCT8[k * 8 + lx] * sTile[ly][k];\n" +
            "        }\n" +
            "        sTmp[ly][lx] = iRow;\n" +
            "        barrier();\n" +
            "\n" +
            "        float outVal = 0.0;\n" +
            "        for (int k = 0; k < 8; k++) {\n" +
            "            outVal += DCT8[k * 8 + ly] * sTmp[k][lx];\n" +
            "        }\n" +
            "        barrier();\n" +
            "        outVal = clamp(outVal, -0.05, 1.0);\n" +
            "        if (c == 0) outQuad.x = outVal;\n" +
            "        else if (c == 1) outQuad.y = outVal;\n" +
            "        else if (c == 2) outQuad.z = outVal;\n" +
            "        else outQuad.w = outVal;\n" +
            "    }\n" +
            "\n" +
            "    int idx = (ty + ly) * uHalfSize.x + (tx + lx);\n" +
            "    float win = HANN8[ly] * HANN8[lx];\n" +
            "    accumVal[idx] += win * outQuad;\n" +
            "    accumWeight[idx] += win;\n" +
            "}\n";

    // --- Fragment Pass 1 (Shared Core): Demosaic + LSC + WB + CCM + Boost + Chroma Balance + HDR+ Lift + Hybrid Filmic + sRGB + Vibrance ---
    private static final String GLSL_STAGE1_BODY =
            "float filmicToneVal(float x, float whiteScale) {\n" +
            "    if (x <= 0.0) return 0.0;\n" +
            "    float u = pow(max(x, 1e-6) * 1.38, 1.48);\n" +
            "    float v = (u / (u + 0.26)) * whiteScale;\n" +
            "    return clamp(v, 0.0, 1.0);\n" +
            "}\n" +
            "\n" +
            "vec3 linearToSrgbVec(vec3 c) {\n" +
            "    vec3 cl = clamp(c, 0.0, 1.0);\n" +
            "    vec3 lo = cl * 12.92;\n" +
            "    vec3 hi = 1.055 * pow(max(cl, vec3(0.0031308)), vec3(1.0 / 2.4)) - 0.055;\n" +
            "    return mix(lo, hi, step(vec3(0.0031308), cl));\n" +
            "}\n" +
            "\n" +
            "void main() {\n" +
            "    vec2 uv = clamp(vTexCoord, vec2(0.0), vec2(1.0));\n" +
            "    ivec2 p = clamp(ivec2(floor(uv * vec2(uRawSize))), ivec2(0), uRawSize - ivec2(1));\n" +
            "    float c  = sRaw(p);\n" +
            "    float n1 = sRaw(p + ivec2( 0, -1));\n" +
            "    float s1 = sRaw(p + ivec2( 0,  1));\n" +
            "    float w1 = sRaw(p + ivec2(-1,  0));\n" +
            "    float e1 = sRaw(p + ivec2( 1,  0));\n" +
            "    float n2 = sRaw(p + ivec2( 0, -2));\n" +
            "    float s2 = sRaw(p + ivec2( 0,  2));\n" +
            "    float w2 = sRaw(p + ivec2(-2,  0));\n" +
            "    float e2 = sRaw(p + ivec2( 2,  0));\n" +
            "    float nw = sRaw(p + ivec2(-1, -1));\n" +
            "    float ne = sRaw(p + ivec2( 1, -1));\n" +
            "    float sw = sRaw(p + ivec2(-1,  1));\n" +
            "    float se = sRaw(p + ivec2( 1,  1));\n" +
            "    bool isRedX = ((p.x & 1) == uRx);\n" +
            "    bool isRedY = ((p.y & 1) == uRy);\n" +
            "    float r, g, b;\n" +
            "    if (isRedX && isRedY) {\n" +
            "        r = c;\n" +
            "        g = (4.0 * c + 2.0 * (n1 + s1 + w1 + e1) - (n2 + s2 + w2 + e2)) * 0.125;\n" +
            "        b = (6.0 * c + 2.0 * (nw + ne + sw + se) - 1.5 * (n2 + s2 + w2 + e2)) * 0.125;\n" +
            "    } else if (!isRedX && !isRedY) {\n" +
            "        b = c;\n" +
            "        g = (4.0 * c + 2.0 * (n1 + s1 + w1 + e1) - (n2 + s2 + w2 + e2)) * 0.125;\n" +
            "        r = (6.0 * c + 2.0 * (nw + ne + sw + se) - 1.5 * (n2 + s2 + w2 + e2)) * 0.125;\n" +
            "    } else if (!isRedX) {\n" +
            "        g = c;\n" +
            "        r = (5.0 * c + 4.0 * (w1 + e1) - (w2 + e2 + nw + ne + sw + se) + 0.5 * (n2 + s2)) * 0.125;\n" +
            "        b = (5.0 * c + 4.0 * (n1 + s1) - (n2 + s2 + nw + ne + sw + se) + 0.5 * (w2 + e2)) * 0.125;\n" +
            "    } else {\n" +
            "        g = c;\n" +
            "        b = (5.0 * c + 4.0 * (w1 + e1) - (w2 + e2 + nw + ne + sw + se) + 0.5 * (n2 + s2)) * 0.125;\n" +
            "        r = (5.0 * c + 4.0 * (n1 + s1) - (n2 + s2 + nw + ne + sw + se) + 0.5 * (w2 + e2)) * 0.125;\n" +
            "    }\n" +
            "    vec3 rgb = max(vec3(r, g, b), vec3(0.0));\n" +
            "    vec4 lsc = texture(uLscTex, uv);\n" +
            "    rgb *= vec3(lsc.r, 0.5 * (lsc.g + lsc.b), lsc.a);\n" +
            "    float maxRaw = max(c, max(rgb.r, max(rgb.g, rgb.b)));\n" +
            "    float minRaw = min(rgb.r, min(rgb.g, rgb.b));\n" +
            "    vec3 wbRgb = rgb * uWb;\n" +
            "    float tNeutral = smoothstep(0.38, 0.68, minRaw / max(1e-4, maxRaw));\n" +
            "    float tClip = smoothstep(0.975, 0.999, maxRaw) * tNeutral;\n" +
            "    float whiteRef = max(maxRaw, wbRgb.g);\n" +
            "    wbRgb = mix(wbRgb, vec3(whiteRef), tClip);\n" +
            "    vec3 lin = max(uCcm * wbRgb, vec3(0.0)) * uPostRawGain;\n" +
            "    if (uLinearChromaBoost > 1.001) {\n" +
            "        float y0 = dot(lin, vec3(0.2126, 0.7152, 0.0722));\n" +
            "        lin = max(vec3(y0) + (lin - vec3(y0)) * uLinearChromaBoost, vec3(0.0));\n" +
            "    }\n" +
            "    if (uExpLift > 1.05) {\n" +
            "        float y = dot(lin, vec3(0.2126, 0.7152, 0.0722));\n" +
            "        float gLift = uExpLift * (1.0 + 0.28 * exp(-y * 12.0));\n" +
            "        lin *= gLift;\n" +
            "    } else {\n" +
            "        lin *= uExpLift;\n" +
            "    }\n" +
            "    if (uShadowToe > 1e-5) {\n" +
            "        lin = max(lin - vec3(uShadowToe), vec3(0.0)) / (1.0 - uShadowToe);\n" +
            "    }\n" +
            "    float whiteScale = (uExpLift > 1.05) ? 1.04 : 1.10;\n" +
            "    float lumIn = dot(lin, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    float lumOut = filmicToneVal(lumIn, whiteScale);\n" +
            "    float lumScale = (lumIn > 1e-6) ? (lumOut / lumIn) : 0.0;\n" +
            "    vec3 lumaMapped = min(lin * lumScale, vec3(1.0));\n" +
            "    vec3 chanMapped = vec3(\n" +
            "        filmicToneVal(lin.r, whiteScale),\n" +
            "        filmicToneVal(lin.g, whiteScale),\n" +
            "        filmicToneVal(lin.b, whiteScale));\n" +
            "    lin = 0.65 * lumaMapped + 0.35 * chanMapped;\n" +
            "    vec3 srgb = linearToSrgbVec(lin);\n" +
            "    float mxS = max(srgb.r, max(srgb.g, srgb.b));\n" +
            "    float mnS = min(srgb.r, min(srgb.g, srgb.b));\n" +
            "    float satS = (mxS > 1e-4) ? ((mxS - mnS) / mxS) : 0.0;\n" +
            "    float sl = dot(srgb, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    float darkGate = smoothstep(0.06, 0.22, sl);\n" +
            "    float vib = 1.0 + 0.18 * darkGate * (1.0 - 0.65 * satS);\n" +
            "    srgb = clamp(mix(vec3(sl), srgb, vib), 0.0, 1.0);\n" +
            "    fragColor = vec4(srgb, 1.0);\n" +
            "}\n";

    // Stage 1 from GL_RGBA16F quad buffer (P2 Compute path)
    private static final String FS_RAW_STAGE1_QUAD =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "in vec2 vTexCoord;\n" +
            "uniform sampler2D uQuadTex;\n" +
            "uniform sampler2D uLscTex;\n" +
            "uniform ivec2 uRawSize;\n" +
            "uniform int uRx;\n" +
            "uniform int uRy;\n" +
            "uniform vec3 uWb;\n" +
            "uniform mat3 uCcm;\n" +
            "uniform float uPostRawGain;\n" +
            "uniform float uLinearChromaBoost;\n" +
            "uniform float uExpLift;\n" +
            "uniform float uShadowToe;\n" +
            "out vec4 fragColor;\n" +
            "float sRaw(ivec2 coord) {\n" +
            "    int cx = coord.x;\n" +
            "    int cy = coord.y;\n" +
            "    if (cx < 0) cx = (cx & 1);\n" +
            "    else if (cx >= uRawSize.x) cx = max(0, uRawSize.x - 2 + (cx & 1));\n" +
            "    if (cy < 0) cy = (cy & 1);\n" +
            "    else if (cy >= uRawSize.y) cy = max(0, uRawSize.y - 2 + (cy & 1));\n" +
            "    vec4 q = texelFetch(uQuadTex, ivec2(cx >> 1, cy >> 1), 0);\n" +
            "    int phase = ((cy & 1) << 1) | (cx & 1);\n" +
            "    return (phase == 0) ? q.x : ((phase == 1) ? q.y : ((phase == 2) ? q.z : q.w));\n" +
            "}\n" +
            GLSL_STAGE1_BODY;

    // Stage 1 from GL_R16UI Bayer buffer (GLES 3.0 fallback path)
    private static final String FS_RAW_STAGE1_U16 =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "precision highp usampler2D;\n" +
            "in vec2 vTexCoord;\n" +
            "uniform usampler2D uRawTex;\n" +
            "uniform sampler2D uLscTex;\n" +
            "uniform ivec2 uRawSize;\n" +
            "uniform int uRx;\n" +
            "uniform int uRy;\n" +
            "uniform vec3 uWb;\n" +
            "uniform mat3 uCcm;\n" +
            "uniform float uPostRawGain;\n" +
            "uniform float uLinearChromaBoost;\n" +
            "uniform float uExpLift;\n" +
            "uniform float uShadowToe;\n" +
            "out vec4 fragColor;\n" +
            "float sRaw(ivec2 coord) {\n" +
            "    int cx = coord.x;\n" +
            "    int cy = coord.y;\n" +
            "    if (cx < 0) cx = (cx & 1);\n" +
            "    else if (cx >= uRawSize.x) cx = max(0, uRawSize.x - 2 + (cx & 1));\n" +
            "    if (cy < 0) cy = (cy & 1);\n" +
            "    else if (cy >= uRawSize.y) cy = max(0, uRawSize.y - 2 + (cy & 1));\n" +
            "    uint v = texelFetch(uRawTex, ivec2(cx, cy), 0).r;\n" +
            "    return float(v) * (1.0 / 65535.0);\n" +
            "}\n" +
            GLSL_STAGE1_BODY;

    // --- Fragment Pass 2 Core: Edge-aware bilateral chroma denoise + Y micro-contrast + color profile ---
    static final String GLSL_FINISH_CORE =
            "vec3 applyMasterSoft(vec3 c) {\n" +
            "    vec3 lifted = c * 0.94 + vec3(0.025) * (1.0 - c);\n" +
            "    vec3 rolled = clamp((lifted * 1.16) / (1.0 + 0.16 * lifted * lifted), 0.0, 1.0);\n" +
            "    float luma = dot(rolled, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    vec3 sat = mix(vec3(luma), rolled, 0.92);\n" +
            "    sat *= vec3(1.01, 1.0, 0.985);\n" +
            "    return clamp(mix(c, sat, uLutStrength), 0.0, 1.0);\n" +
            "}\n" +
            "\n" +
            "void accumChromaTap(ivec2 p, ivec2 d, float cY, float ySig, float scale, float radialK, inout vec2 cAcc, inout float wAcc) {\n" +
            "    ivec2 np = clamp(p + d, ivec2(0), uStage1Bounds);\n" +
            "    vec3 nRgb = texelFetch(uStage1Tex, np, 0).rgb;\n" +
            "    float nY = 0.299 * nRgb.r + 0.587 * nRgb.g + 0.114 * nRgb.b;\n" +
            "    float yd = (nY - cY) / ySig;\n" +
            "    float r2 = float(d.x * d.x + d.y * d.y);\n" +
            "    float w = exp(-radialK * r2 - 0.5 * yd * yd) * scale;\n" +
            "    float nCb = -0.168736 * nRgb.r - 0.331264 * nRgb.g + 0.5 * nRgb.b;\n" +
            "    float nCr = 0.5 * nRgb.r - 0.418688 * nRgb.g - 0.081312 * nRgb.b;\n" +
            "    cAcc += w * vec2(nCb, nCr);\n" +
            "    wAcc += w;\n" +
            "}\n" +
            "\n" +
            "vec3 finishPixel(ivec2 p) {\n" +
            "    ivec2 pC = clamp(p, ivec2(0), uStage1Bounds);\n" +
            "    vec3 cRgb = texelFetch(uStage1Tex, pC, 0).rgb;\n" +
            "    float cY = 0.299 * cRgb.r + 0.587 * cRgb.g + 0.114 * cRgb.b;\n" +
            "    float cCb = -0.168736 * cRgb.r - 0.331264 * cRgb.g + 0.5 * cRgb.b;\n" +
            "    float cCr = 0.5 * cRgb.r - 0.418688 * cRgb.g - 0.081312 * cRgb.b;\n" +
            "\n" +
            "    if (uChromaStrength > 0.01) {\n" +
            "        vec2 cAcc = vec2(cCb, cCr);\n" +
            "        float wAcc = 1.0;\n" +
            "        float ySig = mix(0.048, 0.095, smoothstep(0.65, 1.0, uChromaStrength));\n" +
            "        for (int dy = -2; dy <= 2; dy++) {\n" +
            "            for (int dx = -2; dx <= 2; dx++) {\n" +
            "                if (dx == 0 && dy == 0) continue;\n" +
            "                accumChromaTap(p, ivec2(dx, dy), cY, ySig, 1.0, 0.18, cAcc, wAcc);\n" +
            "            }\n" +
            "        }\n" +
            "        if (uChromaStrength > 0.75) {\n" +
            "            float outerG = smoothstep(0.75, 0.92, uChromaStrength);\n" +
            "            accumChromaTap(p, ivec2( 4,  0), cY, ySig, outerG, 0.045, cAcc, wAcc);\n" +
            "            accumChromaTap(p, ivec2(-4,  0), cY, ySig, outerG, 0.045, cAcc, wAcc);\n" +
            "            accumChromaTap(p, ivec2( 0,  4), cY, ySig, outerG, 0.045, cAcc, wAcc);\n" +
            "            accumChromaTap(p, ivec2( 0, -4), cY, ySig, outerG, 0.045, cAcc, wAcc);\n" +
            "            accumChromaTap(p, ivec2( 3,  3), cY, ySig, outerG, 0.045, cAcc, wAcc);\n" +
            "            accumChromaTap(p, ivec2(-3,  3), cY, ySig, outerG, 0.045, cAcc, wAcc);\n" +
            "            accumChromaTap(p, ivec2( 3, -3), cY, ySig, outerG, 0.045, cAcc, wAcc);\n" +
            "            accumChromaTap(p, ivec2(-3, -3), cY, ySig, outerG, 0.045, cAcc, wAcc);\n" +
            "        }\n" +
            "        vec2 cleanC = cAcc / wAcc;\n" +
            "        cCb = mix(cCb, cleanC.x, uChromaStrength);\n" +
            "        cCr = mix(cCr, cleanC.y, uChromaStrength);\n" +
            "    }\n" +
            "\n" +
            "    float yN  = dot(texelFetch(uStage1Tex, clamp(p + ivec2( 0, -1), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float yS  = dot(texelFetch(uStage1Tex, clamp(p + ivec2( 0,  1), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float yW  = dot(texelFetch(uStage1Tex, clamp(p + ivec2(-1,  0), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float yE  = dot(texelFetch(uStage1Tex, clamp(p + ivec2( 1,  0), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float yNW = dot(texelFetch(uStage1Tex, clamp(p + ivec2(-1, -1), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float yNE = dot(texelFetch(uStage1Tex, clamp(p + ivec2( 1, -1), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float ySW = dot(texelFetch(uStage1Tex, clamp(p + ivec2(-1,  1), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float ySE = dot(texelFetch(uStage1Tex, clamp(p + ivec2( 1,  1), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float yBlur = (4.0 * cY + 2.0 * (yN + yS + yW + yE) + yNW + yNE + ySW + ySE) * 0.0625;\n" +
            "    float detail = cY - yBlur;\n" +
            "    float rY0 = dot(texelFetch(uStage1Tex, clamp(p + ivec2( 6,  0), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float rY1 = dot(texelFetch(uStage1Tex, clamp(p + ivec2(-6,  0), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float rY2 = dot(texelFetch(uStage1Tex, clamp(p + ivec2( 0,  6), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float rY3 = dot(texelFetch(uStage1Tex, clamp(p + ivec2( 0, -6), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float rY4 = dot(texelFetch(uStage1Tex, clamp(p + ivec2( 4,  4), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float rY5 = dot(texelFetch(uStage1Tex, clamp(p + ivec2(-4,  4), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float rY6 = dot(texelFetch(uStage1Tex, clamp(p + ivec2( 4, -4), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float rY7 = dot(texelFetch(uStage1Tex, clamp(p + ivec2(-4, -4), ivec2(0), uStage1Bounds), 0).rgb, vec3(0.299, 0.587, 0.114));\n" +
            "    float regionY = (2.0 * yBlur + 0.75 * (rY0 + rY1 + rY2 + rY3 + rY4 + rY5 + rY6 + rY7)) * 0.125;\n" +
            "    float baseLtmY = cY;\n" +
            "    if (regionY > 0.62) {\n" +
            "        float ex = regionY - 0.62;\n" +
            "        float compReg = 0.62 + 0.38 * (ex / (ex * 1.45 + 0.38));\n" +
            "        baseLtmY = clamp(compReg + (cY - regionY) * 1.15, 0.0, 1.0);\n" +
            "        float chrKeep = (cY > 1e-4) ? min(1.0, (baseLtmY + 0.06) / (cY + 0.06)) : 1.0;\n" +
            "        cCb *= chrKeep;\n" +
            "        cCr *= chrKeep;\n" +
            "    }\n" +
            "    float gate = smoothstep(uSharpenNoiseGate * 0.5, uSharpenNoiseGate * 2.0, abs(detail));\n" +
            "    float yOut = clamp(baseLtmY + clamp(detail * uSharpenAmount * gate, -0.075, 0.075), 0.0, 1.0);\n" +
            "\n" +
            "    vec3 outRgb = clamp(vec3(\n" +
            "        yOut + 1.402 * cCr,\n" +
            "        yOut - 0.344136 * cCb - 0.714136 * cCr,\n" +
            "        yOut + 1.772 * cCb), 0.0, 1.0);\n" +
            "    return outRgb;\n" +
            "}\n";

    // Strict OpenGL ES 3.0 §7.10 split: NO sampler3D in NO_LUT shader
    private static final String FS_FINISH_ES3_NO_LUT =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "uniform sampler2D uStage1Tex;\n" +
            "uniform ivec2 uStage1Bounds;\n" +
            "uniform int uPad;\n" +
            "uniform float uChromaStrength;\n" +
            "uniform float uSharpenAmount;\n" +
            "uniform float uSharpenNoiseGate;\n" +
            "uniform int uColorMode;\n" +
            "uniform float uLutStrength;\n" +
            "uniform int uPackBgra;\n" +
            "out vec4 fragColor;\n" +
            GLSL_FINISH_CORE +
            "void main() {\n" +
            "    ivec2 p = ivec2(int(gl_FragCoord.x), int(gl_FragCoord.y) + uPad);\n" +
            "    vec3 rgb = finishPixel(p);\n" +
            "    if (uColorMode == 1) {\n" +
            "        rgb = applyMasterSoft(rgb);\n" +
            "    }\n" +
            "    fragColor = (uPackBgra == 1) ? vec4(rgb.b, rgb.g, rgb.r, 1.0) : vec4(rgb, 1.0);\n" +
            "}\n";

    private static final String FS_FINISH_ES3_LUT =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "precision mediump sampler3D;\n" +
            "uniform sampler2D uStage1Tex;\n" +
            "uniform sampler3D uLutTex;\n" +
            "uniform ivec2 uStage1Bounds;\n" +
            "uniform int uPad;\n" +
            "uniform float uChromaStrength;\n" +
            "uniform float uSharpenAmount;\n" +
            "uniform float uSharpenNoiseGate;\n" +
            "uniform int uColorMode;\n" +
            "uniform float uLutSize;\n" +
            "uniform float uLutStrength;\n" +
            "uniform int uPackBgra;\n" +
            "out vec4 fragColor;\n" +
            GLSL_FINISH_CORE +
            "void main() {\n" +
            "    ivec2 p = ivec2(int(gl_FragCoord.x), int(gl_FragCoord.y) + uPad);\n" +
            "    vec3 rgb = finishPixel(p);\n" +
            "    if (uColorMode == 1) {\n" +
            "        rgb = applyMasterSoft(rgb);\n" +
            "    } else if (uColorMode == 2 && uLutSize > 1.5) {\n" +
            "        vec3 coord = (rgb * (uLutSize - 1.0) + 0.5) / uLutSize;\n" +
            "        vec3 lutColor = texture(uLutTex, coord).rgb;\n" +
            "        rgb = clamp(mix(rgb, lutColor, uLutStrength), 0.0, 1.0);\n" +
            "    }\n" +
            "    fragColor = (uPackBgra == 1) ? vec4(rgb.b, rgb.g, rgb.r, 1.0) : vec4(rgb, 1.0);\n" +
            "}\n";

    static final float[] QUAD_POS = {
            -1.0f, -1.0f,
             1.0f, -1.0f,
            -1.0f,  1.0f,
             1.0f,  1.0f
    };

    private GpuRawProcessor() {}

    static String selectFragmentShader(boolean hasLut) {
        return selectFinishFragmentShader(hasLut);
    }

    static String selectFinishFragmentShader(boolean hasLut) {
        return hasLut ? FS_FINISH_ES3_LUT : FS_FINISH_ES3_NO_LUT;
    }

    static String getUnpackSingleShaderSource() {
        return CS_UNPACK_SINGLE;
    }

    static String getAlignShaderSource() {
        return CS_ALIGN_LOCAL;
    }

    static String getClearAccumShaderSource() {
        return CS_CLEAR_ACCUM;
    }

    static String getComputeMergeShaderSource() {
        return CS_FREQ_WIENER_MERGE;
    }

    static String getNormalizeAccumShaderSource() {
        return CS_NORMALIZE_ACCUM;
    }

    static String getStage1QuadShaderSource() {
        return FS_RAW_STAGE1_QUAD;
    }

    static String getPass2VertexShaderSource() {
        return VS_PASS2_ES3;
    }

    static float[] computeRawDevelopTuning(int iso, int frameCount) {
        float clampedIso = Math.max(100, iso);
        float ultraIsoNorm = (float) Math.max(0.0, Math.min(1.0,
                Math.log(clampedIso / 100.0) / Math.log(160.0)));
        float highIsoT = (float) Math.max(0.0, Math.min(1.0,
                Math.log(Math.max(800.0, clampedIso) / 800.0) / Math.log(20.0)));
        float shadowToe = 0.0085f * highIsoT * highIsoT;
        float chromaStrength = Math.min(0.98f,
                ultraIsoNorm * (frameCount >= 3 ? 0.94f : 1.0f));
        float sharpenAmount = 0.28f * (1.0f - 0.60f * ultraIsoNorm);
        float sharpenGate = 0.010f + 0.032f * ultraIsoNorm;
        float rbShrink = 2.2f + 1.4f * highIsoT;
        float gShrink = 1.1f + 0.35f * highIsoT;
        return new float[]{shadowToe, chromaStrength, sharpenAmount, sharpenGate, rbShrink, gShrink};
    }

    public static Bitmap mergeAndDevelopRawGpu(
            List<RawProcessor.RawFrameSnapshot> snapshots,
            RawProcessor.RawMetadata meta,
            RawProcessor.RawTimingStats timingStats,
            int roiX,
            int roiY,
            int roiW,
            int roiH,
            int rotateDeg,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength) {
        return mergeAndDevelopRawGpu(
                snapshots, meta, timingStats, roiX, roiY, roiW, roiH,
                rotateDeg, colorProfile, activeLut, lutStrength, null);
    }

    /**
     * P2 End-to-End GLES 3.1 Compute + Two-Pass GPU Develop entry point.
     * Supports both single-frame zero-CPU-unpack and multi-frame 8x8 DCT-II frequency Wiener merge.
     * Updates timingStats.mergeMs, timingStats.developMs, timingStats.usedGpuCompute on success.
     * Returns null on any GPU/GLES3.1/EGL failure so callers can transparently fall back to CPU P1 merge + GLES3.0.
     */
    public static Bitmap mergeAndDevelopRawGpu(
            List<RawProcessor.RawFrameSnapshot> snapshots,
            RawProcessor.RawMetadata meta,
            RawProcessor.RawTimingStats timingStats,
            int roiX,
            int roiY,
            int roiW,
            int roiH,
            int rotateDeg,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength,
            int[] outRefIdx) {
        if (snapshots == null || snapshots.isEmpty() || meta == null || roiW <= 0 || roiH <= 0) {
            return null;
        }
        synchronized (GpuPhotoProcessor.GPU_LOCK) {
            return mergeAndDevelopRawGpuLocked(
                    snapshots, meta, timingStats, roiX, roiY, roiW, roiH,
                    rotateDeg, colorProfile, activeLut, lutStrength, outRefIdx);
        }
    }

    private static Bitmap mergeAndDevelopRawGpuLocked(
            List<RawProcessor.RawFrameSnapshot> snapshots,
            RawProcessor.RawMetadata meta,
            RawProcessor.RawTimingStats timingStats,
            int roiX,
            int roiY,
            int roiW,
            int roiH,
            int rotateDeg,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength,
            int[] outRefIdx) {
        int nFrames = snapshots.size();
        int rawW = snapshots.get(0).width;
        int rawH = snapshots.get(0).height;
        int hw = rawW / 2;
        int hh = rawH / 2;

        // Precompute coarse global alignment on CPU (~5ms) before grabbing GPU lock/context work
        int[] coarseAlign = (nFrames >= 2) ? RawProcessor.estimateCoarseGlobalAlignment(snapshots, meta) : new int[]{0};
        if (outRefIdx != null && outRefIdx.length > 0) {
            outRefIdx[0] = coarseAlign[0];
        }

        int csUnpackProg, csAlignProg, csClearProg, csMergeProg, csNormProg;
        int stage1Prog, stage2Prog;
        int texQuadAccum = 0, texRawSingle = 0, texRawArray = 0;
        int texLsc = 0, texLut = 0;
        int ssboAlignOut = 0, ssboSmoothedShifts = 0, ssboAccumVal = 0, ssboAccumWeight = 0;
        Bitmap outBmp = null;

        try {
            if (!GpuPhotoProcessor.acquireGlSessionLocked()) {
                return null;
            }
            if (!GpuPhotoProcessor.isEs31Locked()) {
                CameraController.lastDiagnosticNote = "GLES 3.1 not available ("
                        + GpuPhotoProcessor.glMajorLocked() + "." + GpuPhotoProcessor.glMinorLocked() + "), fallback CPU P1";
                return null;
            }
            int maxTex = GpuPhotoProcessor.maxTextureSizeLocked();
            if (maxTex > 0 && (rawW > maxTex || rawH > maxTex)) {
                return null;
            }

            while (GLES20.glGetError() != GLES20.GL_NO_ERROR) {}
            long tMergeStart = SystemClock.elapsedRealtime();

            float[] invRange4 = new float[4];
            for (int p = 0; p < 4; p++) {
                invRange4[p] = 1.0f / Math.max(1f, meta.whiteLevel - meta.blackLevel4[p]);
            }

            // Immutable quad output texture (GL_RGBA16F is core GLES 3.1 image2D + GL_NEAREST sampler2D)
            texQuadAccum = createImmutable2dTexture(hw, hh, GLES30.GL_RGBA16F, GLES20.GL_NEAREST);

            if (nFrames == 1) {
                texRawSingle = createImmutable2dTexture(rawW, rawH, GLES30.GL_R16UI, GLES20.GL_NEAREST);
                byte[] bytes = snapshots.get(0).data;
                ByteBuffer buf = ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder());
                buf.put(bytes).position(0);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texRawSingle);
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 2);
                GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, rawW, rawH,
                        GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_SHORT, buf);

                csUnpackProg = GpuPhotoProcessor.getComputeProgramLocked(CS_UNPACK_SINGLE);
                if (csUnpackProg == 0 || !checkGlOk("CS_UNPACK_SINGLE setup")) return null;

                GLES20.glUseProgram(csUnpackProg);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texRawSingle);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csUnpackProg, "uRawTex"), 0);
                GLES31.glBindImageTexture(0, texQuadAccum, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F);
                GLES20.glUniform2i(GLES20.glGetUniformLocation(csUnpackProg, "uHalfSize"), hw, hh);
                GLES20.glUniform4fv(GLES20.glGetUniformLocation(csUnpackProg, "uBlack4"), 1, meta.blackLevel4, 0);
                GLES20.glUniform4fv(GLES20.glGetUniformLocation(csUnpackProg, "uInvRange4"), 1, invRange4, 0);

                GLES31.glDispatchCompute((hw + 15) / 16, (hh + 15) / 16, 1);
                GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT | GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
                GLES20.glDeleteTextures(1, new int[]{texRawSingle}, 0);
                texRawSingle = 0;
            } else {
                // Upload all raw frames into GL_TEXTURE_2D_ARRAY (reusing one direct ByteBuffer)
                int[] arrTex = new int[1];
                GLES20.glGenTextures(1, arrTex, 0);
                texRawArray = arrTex[0];
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, texRawArray);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLES30.glTexStorage3D(GLES30.GL_TEXTURE_2D_ARRAY, 1, GLES30.GL_R16UI, rawW, rawH, nFrames);

                ByteBuffer uploadBuf = ByteBuffer.allocateDirect(rawW * rawH * 2).order(ByteOrder.nativeOrder());
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 2);
                for (int k = 0; k < nFrames; k++) {
                    byte[] bytes = snapshots.get(k).data;
                    uploadBuf.clear();
                    uploadBuf.put(bytes, 0, Math.min(bytes.length, rawW * rawH * 2)).position(0);
                    GLES30.glTexSubImage3D(GLES30.GL_TEXTURE_2D_ARRAY, 0, 0, 0, k, rawW, rawH, 1,
                            GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_SHORT, uploadBuf);
                }

                // Compile compute kernels
                csAlignProg = GpuPhotoProcessor.getComputeProgramLocked(CS_ALIGN_LOCAL);
                csClearProg = GpuPhotoProcessor.getComputeProgramLocked(CS_CLEAR_ACCUM);
                csMergeProg = GpuPhotoProcessor.getComputeProgramLocked(CS_FREQ_WIENER_MERGE);
                csNormProg = GpuPhotoProcessor.getComputeProgramLocked(CS_NORMALIZE_ACCUM);
                if (csAlignProg == 0 || csClearProg == 0 || csMergeProg == 0 || csNormProg == 0
                        || !checkGlOk("Compute shader compile/setup")) {
                    return null;
                }

                int refIdx = coarseAlign[0];
                int numAlt = nFrames - 1;
                int tileCount = GRID_X * GRID_Y; // 192

                // GPU local 16x12 alignment per alt frame + fast 3x3 CPU median cleanup
                int[] bufIds = new int[4];
                GLES20.glGenBuffers(4, bufIds, 0);
                ssboAlignOut = bufIds[0];
                ssboSmoothedShifts = bufIds[1];
                ssboAccumVal = bufIds[2];
                ssboAccumWeight = bufIds[3];

                GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ssboAlignOut);
                GLES20.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, tileCount * 8, null, GLES30.GL_DYNAMIC_READ);
                GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ssboAccumVal);
                GLES20.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, hw * hh * 16, null, GLES30.GL_DYNAMIC_COPY);
                GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ssboAccumWeight);
                GLES20.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, hw * hh * 4, null, GLES30.GL_DYNAMIC_COPY);

                int[] allSmoothed = new int[numAlt * tileCount * 2];
                int[] rawShiftTmp = new int[tileCount * 2];
                int[] rxRy = new int[2];
                RawProcessor.cfaRedOffset(meta.cfaPattern, rxRy);

                float[] expScale = new float[8];
                Arrays.fill(expScale, 1.0f);
                RawProcessor.RawFrameSnapshot refSnapRaw = snapshots.get(refIdx);
                double refProdRaw = (double) Math.max(1000L, refSnapRaw.exposureTimeNs) * Math.max(50, refSnapRaw.iso);
                for (int f = 0; f < Math.min(8, nFrames); f++) {
                    RawProcessor.RawFrameSnapshot fk = snapshots.get(f);
                    if (refSnapRaw.exposureTimeNs > 0L && refSnapRaw.iso > 0 && fk.exposureTimeNs > 0L && fk.iso > 0) {
                        double pk = (double) fk.exposureTimeNs * fk.iso;
                        expScale[f] = (float) Math.max(0.25, Math.min(8.0, refProdRaw / pk));
                    }
                }

                GLES20.glUseProgram(csAlignProg);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, texRawArray);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csAlignProg, "uRawArray"), 0);
                GLES20.glUniform2i(GLES20.glGetUniformLocation(csAlignProg, "uHalfSize"), hw, hh);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csAlignProg, "uRefIdx"), refIdx);
                GLES20.glUniform2i(GLES20.glGetUniformLocation(csAlignProg, "uRedOffset"), rxRy[0], rxRy[1]);
                GLES20.glUniform4fv(GLES20.glGetUniformLocation(csAlignProg, "uBlack4"), 1, meta.blackLevel4, 0);
                GLES20.glUniform4fv(GLES20.glGetUniformLocation(csAlignProg, "uInvRange4"), 1, invRange4, 0);
                GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 2, ssboAlignOut);

                int locAlignAltScale = GLES20.glGetUniformLocation(csAlignProg, "uAltExpScale");
                int altSlot = 0;
                for (int k = 0; k < nFrames; k++) {
                    if (k == refIdx) continue;
                    int gdx = coarseAlign[1 + k * 2];
                    int gdy = coarseAlign[1 + k * 2 + 1];
                    float alignScale = (k < expScale.length && expScale[k] > 1.35f) ? Math.min(4.0f, expScale[k]) : 1.0f;
                    GLES20.glUniform1i(GLES20.glGetUniformLocation(csAlignProg, "uAltIdx"), k);
                    GLES20.glUniform2i(GLES20.glGetUniformLocation(csAlignProg, "uGlobalShift"), gdx, gdy);
                    GLES20.glUniform1f(locAlignAltScale, alignScale);
                    GLES31.glDispatchCompute(GRID_X, GRID_Y, 1);
                    GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT | GLES31.GL_SHADER_STORAGE_BARRIER_BIT);

                    GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ssboAlignOut);
                    ByteBuffer mapBuf = (ByteBuffer) GLES30.glMapBufferRange(
                            GLES31.GL_SHADER_STORAGE_BUFFER, 0, tileCount * 8, GLES30.GL_MAP_READ_BIT);
                    if (mapBuf == null) {
                        CameraController.lastDiagnosticNote = "glMapBufferRange returned null, fallback CPU";
                        return null;
                    }
                    mapBuf.order(ByteOrder.nativeOrder()).asIntBuffer().get(rawShiftTmp);
                    GLES30.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER);

                    smoothShiftFieldMedian3x3(rawShiftTmp, allSmoothed, altSlot * tileCount * 2);
                    altSlot++;
                }

                // Upload smoothed shifts to SSBO binding = 2
                ByteBuffer shiftUpload = ByteBuffer.allocateDirect(allSmoothed.length * 4).order(ByteOrder.nativeOrder());
                shiftUpload.asIntBuffer().put(allSmoothed);
                shiftUpload.position(0);
                GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ssboSmoothedShifts);
                GLES20.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, allSmoothed.length * 4, shiftUpload, GLES20.GL_STATIC_DRAW);

                // Clear SSBO accumulators
                GLES20.glUseProgram(csClearProg);
                GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, ssboAccumVal);
                GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, ssboAccumWeight);
                GLES20.glUniform2i(GLES20.glGetUniformLocation(csClearProg, "uHalfSize"), hw, hh);
                GLES31.glDispatchCompute((hw + 15) / 16, (hh + 15) / 16, 1);
                GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT);

                // 4 disjoint overlap phases of P1 8x8 DCT-II Frequency-Domain Wiener Merge
                if (hw >= 8 && hh >= 8) {
                    float[] rawTuning = computeRawDevelopTuning(meta.iso, nFrames);
                    float[] shrink4 = new float[4];
                    for (int c = 0; c < 4; c++) {
                        shrink4[c] = RawProcessor.isGreenPhase(meta.cfaPattern, c) ? rawTuning[5] : rawTuning[4];
                    }
                    GLES20.glUseProgram(csMergeProg);
                    GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, ssboAccumVal);
                    GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, ssboAccumWeight);
                    GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 2, ssboSmoothedShifts);
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                    GLES20.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, texRawArray);
                    GLES20.glUniform1i(GLES20.glGetUniformLocation(csMergeProg, "uRawArray"), 0);

                    GLES20.glUniform2i(GLES20.glGetUniformLocation(csMergeProg, "uHalfSize"), hw, hh);
                    GLES20.glUniform1i(GLES20.glGetUniformLocation(csMergeProg, "uNumFrames"), nFrames);
                    GLES20.glUniform1i(GLES20.glGetUniformLocation(csMergeProg, "uRefIdx"), refIdx);

                    GLES20.glUniform2i(GLES20.glGetUniformLocation(csMergeProg, "uMaxTileCoord"), hw - 8, hh - 8);
                    GLES20.glUniform4fv(GLES20.glGetUniformLocation(csMergeProg, "uBlack4"), 1, meta.blackLevel4, 0);
                    GLES20.glUniform4fv(GLES20.glGetUniformLocation(csMergeProg, "uInvRange4"), 1, invRange4, 0);
                    GLES20.glUniform4fv(GLES20.glGetUniformLocation(csMergeProg, "uShrinkAlpha"), 1, shrink4, 0);
                    GLES20.glUniform1f(GLES20.glGetUniformLocation(csMergeProg, "uNormScale"), (float) meta.noiseScale);
                    GLES20.glUniform1f(GLES20.glGetUniformLocation(csMergeProg, "uNormOffset"), (float) meta.noiseOffset);
                    GLES20.glUniform1fv(GLES20.glGetUniformLocation(csMergeProg, "uExpScale"), 8, expScale, 0);

                    int tilesXTotal = ((hw - 8) / 4) + 1;
                    int tilesYTotal = ((hh - 8) / 4) + 1;
                    int locStrideOff = GLES20.glGetUniformLocation(csMergeProg, "uTileStrideOffset");
                    int locSingleX = GLES20.glGetUniformLocation(csMergeProg, "uOnlySingleX");
                    int locSingleY = GLES20.glGetUniformLocation(csMergeProg, "uOnlySingleY");

                    GLES20.glUniform1i(locSingleX, -1);
                    GLES20.glUniform1i(locSingleY, -1);
                    for (int py = 0; py < 2; py++) {
                        int wgY = (tilesYTotal - py + 1) / 2;
                        if (wgY <= 0) continue;
                        for (int px = 0; px < 2; px++) {
                            int wgX = (tilesXTotal - px + 1) / 2;
                            if (wgX <= 0) continue;
                            GLES20.glUniform2i(locStrideOff, px, py);
                            GLES31.glDispatchCompute(wgX, wgY, 1);
                            GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT);
                        }
                    }
                    // Trailing clamped edge strips if hw or hh is not a multiple of 4 quads
                    if ((hw - 8) % 4 != 0) {
                        GLES20.glUniform1i(locSingleX, hw - 8);
                        GLES20.glUniform1i(locSingleY, -1);
                        for (int py = 0; py < 2; py++) {
                            int wgY = (tilesYTotal - py + 1) / 2;
                            if (wgY <= 0) continue;
                            GLES20.glUniform2i(locStrideOff, 0, py);
                            GLES31.glDispatchCompute(1, wgY, 1);
                            GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT);
                        }
                    }
                    if ((hh - 8) % 4 != 0) {
                        GLES20.glUniform1i(locSingleX, -1);
                        GLES20.glUniform1i(locSingleY, hh - 8);
                        for (int px = 0; px < 2; px++) {
                            int wgX = (tilesXTotal - px + 1) / 2;
                            if (wgX <= 0) continue;
                            GLES20.glUniform2i(locStrideOff, px, 0);
                            GLES31.glDispatchCompute(wgX, 1, 1);
                            GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT);
                        }
                        if ((hw - 8) % 4 != 0) {
                            GLES20.glUniform1i(locSingleX, hw - 8);
                            GLES20.glUniform1i(locSingleY, hh - 8);
                            GLES31.glDispatchCompute(1, 1, 1);
                            GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT);
                        }
                    }

                    // Normalize SSBO accumulators into writeonly rgba16f texture
                    GLES20.glUseProgram(csNormProg);
                    GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, ssboAccumVal);
                    GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, ssboAccumWeight);
                    GLES31.glBindImageTexture(0, texQuadAccum, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F);
                    GLES20.glUniform2i(GLES20.glGetUniformLocation(csNormProg, "uHalfSize"), hw, hh);
                    GLES31.glDispatchCompute((hw + 15) / 16, (hh + 15) / 16, 1);
                    GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT | GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
                }

                // Release large raw array + SSBOs before fragment develop
                GLES20.glDeleteTextures(1, new int[]{texRawArray}, 0);
                texRawArray = 0;
                GLES20.glDeleteBuffers(4, new int[]{ssboAccumVal, ssboAccumWeight, ssboAlignOut, ssboSmoothedShifts}, 0);
                ssboAccumVal = 0;
                ssboAccumWeight = 0;
                ssboAlignOut = 0;
                ssboSmoothedShifts = 0;
            }

            GLES20.glFinish();
            if (!checkGlOk("Compute merge")) return null;
            long tMergeEnd = SystemClock.elapsedRealtime();
            if (timingStats != null) {
                timingStats.mergeMs = tMergeEnd - tMergeStart;
                timingStats.usedGpuCompute = true;
            }

            long tDevStart = tMergeEnd;
            texLsc = uploadLscTexture(meta.lscMap, meta.lscCols, meta.lscRows, GLES20.GL_TEXTURE1);
            boolean useLutShader = false;
            int lSize = 0;
            if (colorProfile == StabParams.COLOR_CUSTOM_LUT && activeLut != null) {
                texLut = uploadLut3d(activeLut, GLES20.GL_TEXTURE1);
                useLutShader = (texLut != 0);
                lSize = activeLut.size;
            }

            stage1Prog = GpuPhotoProcessor.getRenderProgramLocked(VS_ES3, FS_RAW_STAGE1_QUAD);
            stage2Prog = GpuPhotoProcessor.getRenderProgramLocked(VS_PASS2_ES3, selectFinishFragmentShader(useLutShader));
            if (stage1Prog == 0 || stage2Prog == 0 || !checkGlOk("Develop shader compile")) {
                return null;
            }

            outBmp = runTwoPassDevelopLocked(
                    stage1Prog, stage2Prog,
                    texQuadAccum, texLsc, texLut, useLutShader, lSize,
                    rawW, rawH, roiX, roiY, roiW, roiH, meta,
                    rotateDeg, colorProfile, lutStrength, nFrames);
            if (outBmp == null) return null;

            if (CameraController.lastDiagnosticNote != null
                    && (CameraController.lastDiagnosticNote.startsWith("GPU ")
                    || CameraController.lastDiagnosticNote.startsWith("Shader ")
                    || CameraController.lastDiagnosticNote.startsWith("Compute "))) {
                CameraController.lastDiagnosticNote = "";
            }
            long tDevEnd = SystemClock.elapsedRealtime();
            if (timingStats != null) {
                timingStats.developMs = tDevEnd - tDevStart;
                timingStats.usedGpu = true;
            }
            Bitmap result = outBmp;
            outBmp = null;
            return result;
        } catch (Throwable t) {
            Log.w(TAG, "mergeAndDevelopRawGpu failed, fallback to CPU", t);
            CameraController.lastDiagnosticNote = "GPU compute exception: " + t.getMessage();
            if (outBmp != null) {
                outBmp.recycle();
                outBmp = null;
            }
            GpuPhotoProcessor.invalidateGlSessionLocked();
            return null;
        } finally {
            if (texQuadAccum != 0) GLES20.glDeleteTextures(1, new int[]{texQuadAccum}, 0);
            if (texRawSingle != 0) GLES20.glDeleteTextures(1, new int[]{texRawSingle}, 0);
            if (texRawArray != 0) GLES20.glDeleteTextures(1, new int[]{texRawArray}, 0);
            if (texLsc != 0) GLES20.glDeleteTextures(1, new int[]{texLsc}, 0);
            if (texLut != 0) GLES20.glDeleteTextures(1, new int[]{texLut}, 0);
            if (ssboAlignOut != 0) GLES20.glDeleteBuffers(1, new int[]{ssboAlignOut}, 0);
            if (ssboSmoothedShifts != 0) GLES20.glDeleteBuffers(1, new int[]{ssboSmoothedShifts}, 0);
            if (ssboAccumVal != 0) GLES20.glDeleteBuffers(1, new int[]{ssboAccumVal}, 0);
            if (ssboAccumWeight != 0) GLES20.glDeleteBuffers(1, new int[]{ssboAccumWeight}, 0);
            GpuPhotoProcessor.endGlSessionLocked();
        }
    }

    /**
     * Offscreen tiled GLES 3.0+ RAW Bayer develop fallback (from pre-merged CPU short[] bayer16).
     * Runs the exact same Two-Pass Stage 1 + Stage 2 (chroma bilateral denoise + Y micro-contrast + LUT).
     */
    public static Bitmap renderRawToBitmapGpu(
            short[] bayer16,
            int rawW,
            int rawH,
            int roiX,
            int roiY,
            int roiW,
            int roiH,
            RawProcessor.RawMetadata meta,
            int rotateDeg,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength) {
        if (bayer16 == null || meta == null || rawW <= 0 || rawH <= 0 || roiW <= 0 || roiH <= 0) {
            return null;
        }
        synchronized (GpuPhotoProcessor.GPU_LOCK) {
            return renderRawToBitmapGpuLocked(
                    bayer16, rawW, rawH, roiX, roiY, roiW, roiH, meta,
                    rotateDeg, colorProfile, activeLut, lutStrength);
        }
    }

    private static Bitmap renderRawToBitmapGpuLocked(
            short[] bayer16,
            int rawW,
            int rawH,
            int roiX,
            int roiY,
            int roiW,
            int roiH,
            RawProcessor.RawMetadata meta,
            int rotateDeg,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength) {
        int stage1Prog, stage2Prog;
        int texRaw = 0, texLsc = 0, texLut = 0;
        Bitmap outBmp = null;

        try {
            if (!GpuPhotoProcessor.acquireGlSessionLocked()) {
                return null;
            }
            if (GpuPhotoProcessor.glVersionLocked() < 3) {
                CameraController.lastDiagnosticNote = "GPU RAW requires GLES3, fallback CPU";
                return null;
            }
            int maxTex = GpuPhotoProcessor.maxTextureSizeLocked();
            if (maxTex > 0 && (rawW > maxTex || rawH > maxTex)) {
                return null;
            }

            while (GLES20.glGetError() != GLES20.GL_NO_ERROR) {}

            texRaw = uploadRaw16Texture(bayer16, rawW, rawH);
            texLsc = uploadLscTexture(meta.lscMap, meta.lscCols, meta.lscRows, GLES20.GL_TEXTURE1);

            boolean useLutShader = false;
            int lSize = 0;
            if (colorProfile == StabParams.COLOR_CUSTOM_LUT && activeLut != null) {
                texLut = uploadLut3d(activeLut, GLES20.GL_TEXTURE1);
                useLutShader = (texLut != 0);
                lSize = activeLut.size;
            }

            if (!checkGlOk("GPU RAW setup")) return null;

            stage1Prog = GpuPhotoProcessor.getRenderProgramLocked(VS_ES3, FS_RAW_STAGE1_U16);
            stage2Prog = GpuPhotoProcessor.getRenderProgramLocked(VS_PASS2_ES3, selectFinishFragmentShader(useLutShader));
            if (stage1Prog == 0 || stage2Prog == 0) {
                CameraController.lastDiagnosticNote = "GPU RAW shader compile/link failed, fallback CPU";
                return null;
            }

            outBmp = runTwoPassDevelopLocked(
                    stage1Prog, stage2Prog,
                    texRaw, texLsc, texLut, useLutShader, lSize,
                    rawW, rawH, roiX, roiY, roiW, roiH, meta,
                    rotateDeg, colorProfile, lutStrength, 4);
            if (outBmp != null && CameraController.lastDiagnosticNote != null
                    && CameraController.lastDiagnosticNote.startsWith("GPU ")) {
                CameraController.lastDiagnosticNote = "";
            }
            Bitmap res = outBmp;
            outBmp = null;
            return res;
        } catch (Throwable t) {
            Log.w(TAG, "renderRawToBitmapGpu failed, fallback to CPU", t);
            CameraController.lastDiagnosticNote = "GPU RAW render exception: " + t.getMessage();
            if (outBmp != null) {
                outBmp.recycle();
                outBmp = null;
            }
            GpuPhotoProcessor.invalidateGlSessionLocked();
            return null;
        } finally {
            if (texRaw != 0) GLES20.glDeleteTextures(1, new int[]{texRaw}, 0);
            if (texLsc != 0) GLES20.glDeleteTextures(1, new int[]{texLsc}, 0);
            if (texLut != 0) GLES20.glDeleteTextures(1, new int[]{texLut}, 0);
            GpuPhotoProcessor.endGlSessionLocked();
        }
    }

    private static Bitmap runTwoPassDevelopLocked(
            int stage1Prog,
            int stage2Prog,
            int primaryTexId,
            int texLsc,
            int texLut,
            boolean useLutShader,
            int lutSize,
            int rawW,
            int rawH,
            int roiX,
            int roiY,
            int roiW,
            int roiH,
            RawProcessor.RawMetadata meta,
            int rotateDeg,
            int colorProfile,
            float lutStrength,
            int effectiveFramesHint) {
        int normRot = ((rotateDeg % 360) + 360) % 360;
        boolean swapDims = (normRot == 90 || normRot == 270);
        int outW = swapDims ? roiH : roiW;
        int outH = swapDims ? roiW : roiH;
        int tileH = Math.min(512, outH);
        int paddedTileH = tileH + 2 * FINISH_PAD;

        int fboA = 0, texFboA = 0, fboB = 0, texFboB = 0;
        Bitmap outBmp = null;
        try {
            int[] fboIds = new int[2];
            int[] texIds = new int[2];
            GLES20.glGenFramebuffers(2, fboIds, 0);
            GLES20.glGenTextures(2, texIds, 0);
            fboA = fboIds[0];
            fboB = fboIds[1];
            texFboA = texIds[0];
            texFboB = texIds[1];

            GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texFboA);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, outW, paddedTileH, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboA);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, texFboA, 0);
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                CameraController.lastDiagnosticNote = "GPU RAW FBO_A incomplete";
                return null;
            }

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texFboB);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, outW, tileH, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboB);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, texFboB, 0);
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                CameraController.lastDiagnosticNote = "GPU RAW FBO_B incomplete";
                return null;
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);

            FloatBuffer posBuf = ByteBuffer.allocateDirect(QUAD_POS.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            posBuf.put(QUAD_POS).position(0);
            FloatBuffer texBuf1 = ByteBuffer.allocateDirect(8 * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();

            ByteBuffer fullRgba = ByteBuffer.allocateDirect(outW * outH * 4);
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4);

            // Stage 1 invariant uniforms
            GLES20.glUseProgram(stage1Prog);
            int locQuad = GLES20.glGetUniformLocation(stage1Prog, "uQuadTex");
            int locRaw = GLES20.glGetUniformLocation(stage1Prog, "uRawTex");
            if (locQuad >= 0) GLES20.glUniform1i(locQuad, 0);
            if (locRaw >= 0) GLES20.glUniform1i(locRaw, 0);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(stage1Prog, "uLscTex"), 1);
            GLES20.glUniform2i(GLES20.glGetUniformLocation(stage1Prog, "uRawSize"), rawW, rawH);

            int[] rxRy = new int[2];
            RawProcessor.cfaRedOffset(meta.cfaPattern, rxRy);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(stage1Prog, "uRx"), rxRy[0]);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(stage1Prog, "uRy"), rxRy[1]);
            GLES20.glUniform3f(GLES20.glGetUniformLocation(stage1Prog, "uWb"),
                    meta.wbGains3[0], meta.wbGains3[1], meta.wbGains3[2]);
            float[] m = meta.camToLinearSrgb9;
            float[] colMajorCcm = {
                    m[0], m[3], m[6],
                    m[1], m[4], m[7],
                    m[2], m[5], m[8]
            };
            GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(stage1Prog, "uCcm"), 1, false, colMajorCcm, 0);
            float[] rawTuning = computeRawDevelopTuning(meta.iso, effectiveFramesHint);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(stage1Prog, "uPostRawGain"), meta.postRawGain);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(stage1Prog, "uLinearChromaBoost"), meta.linearChromaBoost);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(stage1Prog, "uExpLift"), (float) Math.pow(2.0, meta.expLiftEv));
            int locShadowToe = GLES20.glGetUniformLocation(stage1Prog, "uShadowToe");
            if (locShadowToe >= 0) GLES20.glUniform1f(locShadowToe, rawTuning[0]);

            // Stage 2 invariant uniforms (ISO-adaptive chroma denoise + non-haloing micro-contrast sharpening)
            GLES20.glUseProgram(stage2Prog);
            float chromaStrength = rawTuning[1];
            float sharpenAmount = rawTuning[2];
            float sharpenGate = rawTuning[3];
            boolean littleEndian = (ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN);

            GLES20.glUniform1i(GLES20.glGetUniformLocation(stage2Prog, "uStage1Tex"), 0);
            int locStage1Bounds = GLES20.glGetUniformLocation(stage2Prog, "uStage1Bounds");
            GLES20.glUniform1i(GLES20.glGetUniformLocation(stage2Prog, "uPad"), FINISH_PAD);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(stage2Prog, "uChromaStrength"), chromaStrength);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(stage2Prog, "uSharpenAmount"), sharpenAmount);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(stage2Prog, "uSharpenNoiseGate"), sharpenGate);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(stage2Prog, "uColorMode"), colorProfile);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(stage2Prog, "uLutStrength"), lutStrength);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(stage2Prog, "uPackBgra"), 0);
            if (useLutShader) {
                GLES20.glUniform1i(GLES20.glGetUniformLocation(stage2Prog, "uLutTex"), 1);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(stage2Prog, "uLutSize"), lutSize);
            }

            int aPos1 = GLES20.glGetAttribLocation(stage1Prog, "aPosition");
            int aTex1 = GLES20.glGetAttribLocation(stage1Prog, "aTexCoord");
            int aPos2 = GLES20.glGetAttribLocation(stage2Prog, "aPosition");

            float u0 = roiX / (float) rawW;
            float u1 = (roiX + roiW) / (float) rawW;
            float v0 = roiY / (float) rawH;
            float v1 = (roiY + roiH) / (float) rawH;
            float[] tc = new float[8];
            float[] uvTmp = new float[2];

            for (int tileY = 0; tileY < outH; tileY += tileH) {
                int stripH = Math.min(tileH, outH - tileY);
                int pass1H = stripH + 2 * FINISH_PAD;
                float t0 = (tileY - FINISH_PAD) / (float) outH;
                float t1 = (tileY + stripH + FINISH_PAD) / (float) outH;

                GpuPhotoProcessor.mapOutputUvToSensorUv(0f, t0, u0, u1, v0, v1, normRot, uvTmp);
                tc[0] = uvTmp[0]; tc[1] = uvTmp[1];
                GpuPhotoProcessor.mapOutputUvToSensorUv(1f, t0, u0, u1, v0, v1, normRot, uvTmp);
                tc[2] = uvTmp[0]; tc[3] = uvTmp[1];
                GpuPhotoProcessor.mapOutputUvToSensorUv(0f, t1, u0, u1, v0, v1, normRot, uvTmp);
                tc[4] = uvTmp[0]; tc[5] = uvTmp[1];
                GpuPhotoProcessor.mapOutputUvToSensorUv(1f, t1, u0, u1, v0, v1, normRot, uvTmp);
                tc[6] = uvTmp[0]; tc[7] = uvTmp[1];
                texBuf1.clear();
                texBuf1.put(tc).position(0);

                // Pass 1 -> FBO_A
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboA);
                GLES20.glViewport(0, 0, outW, pass1H);
                GLES20.glUseProgram(stage1Prog);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, primaryTexId);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texLsc);
                if (aPos1 >= 0) {
                    GLES20.glEnableVertexAttribArray(aPos1);
                    GLES20.glVertexAttribPointer(aPos1, 2, GLES20.GL_FLOAT, false, 0, posBuf);
                }
                if (aTex1 >= 0) {
                    GLES20.glEnableVertexAttribArray(aTex1);
                    GLES20.glVertexAttribPointer(aTex1, 2, GLES20.GL_FLOAT, false, 0, texBuf1);
                }
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                if (aPos1 >= 0) GLES20.glDisableVertexAttribArray(aPos1);
                if (aTex1 >= 0) GLES20.glDisableVertexAttribArray(aTex1);

                // Pass 2 -> FBO_B
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboB);
                GLES20.glViewport(0, 0, outW, stripH);
                GLES20.glUseProgram(stage2Prog);
                if (locStage1Bounds >= 0) {
                    GLES20.glUniform2i(locStage1Bounds, outW - 1, pass1H - 1);
                }
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texFboA);
                if (useLutShader) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                    GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, texLut);
                }
                if (aPos2 >= 0) {
                    GLES20.glEnableVertexAttribArray(aPos2);
                    GLES20.glVertexAttribPointer(aPos2, 2, GLES20.GL_FLOAT, false, 0, posBuf);
                }
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                if (aPos2 >= 0) GLES20.glDisableVertexAttribArray(aPos2);

                ByteBuffer stripSlice = GpuPhotoProcessor.sliceStripBuffer(fullRgba, outW, tileY, stripH);
                GLES20.glReadPixels(0, 0, outW, stripH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, stripSlice);

                int err = GLES20.glGetError();
                if (err != GLES20.GL_NO_ERROR) {
                    Log.w(TAG, "GPU RAW two-pass draw/read GL error 0x" + Integer.toHexString(err));
                    CameraController.lastDiagnosticNote = "GPU RAW two-pass error 0x" + Integer.toHexString(err);
                    return null;
                }

                int pxCount = outW * stripH;
                if (tileY == 0 && pxCount > 0) {
                    if (stripSlice.get(3) != (byte) 0xFF
                            || stripSlice.get((pxCount / 2) * 4 + 3) != (byte) 0xFF) {
                        CameraController.lastDiagnosticNote = "GPU RAW finish alpha=0, fallback CPU";
                        return null;
                    }
                }
            }

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            fullRgba.limit(outW * outH * 4);
            fullRgba.position(0);
            outBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
            outBmp.copyPixelsFromBuffer(fullRgba);
            Bitmap res = outBmp;
            outBmp = null;
            return res;
        } finally {
            if (fboA != 0) GLES20.glDeleteFramebuffers(1, new int[]{fboA}, 0);
            if (texFboA != 0) GLES20.glDeleteTextures(1, new int[]{texFboA}, 0);
            if (fboB != 0) GLES20.glDeleteFramebuffers(1, new int[]{fboB}, 0);
            if (texFboB != 0) GLES20.glDeleteTextures(1, new int[]{texFboB}, 0);
            if (outBmp != null) outBmp.recycle();
        }
    }

    static void smoothShiftFieldMedian3x3(int[] rawIn, int[] outDest, int outOffset) {
        int[] winX = new int[9];
        int[] winY = new int[9];
        for (int ty = 0; ty < GRID_Y; ty++) {
            for (int tx = 0; tx < GRID_X; tx++) {
                int cnt = 0;
                for (int ky = -1; ky <= 1; ky++) {
                    int ny = Math.max(0, Math.min(GRID_Y - 1, ty + ky));
                    for (int kx = -1; kx <= 1; kx++) {
                        int nx = Math.max(0, Math.min(GRID_X - 1, tx + kx));
                        int srcIdx = (ny * GRID_X + nx) * 2;
                        winX[cnt] = rawIn[srcIdx];
                        winY[cnt] = rawIn[srcIdx + 1];
                        cnt++;
                    }
                }
                Arrays.sort(winX, 0, cnt);
                Arrays.sort(winY, 0, cnt);
                int dstIdx = outOffset + (ty * GRID_X + tx) * 2;
                outDest[dstIdx] = winX[cnt / 2];
                outDest[dstIdx + 1] = winY[cnt / 2];
            }
        }
    }

    static int createImmutable2dTexture(int w, int h, int internalFormat, int filter) {
        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, internalFormat, w, h);
        return tex[0];
    }

    private static int uploadRaw16Texture(short[] bayer16, int w, int h) {
        int tex = createImmutable2dTexture(w, h, GLES30.GL_R16UI, GLES20.GL_NEAREST);
        ByteBuffer buf = ByteBuffer.allocateDirect(bayer16.length * 2).order(ByteOrder.nativeOrder());
        buf.asShortBuffer().put(bayer16);
        buf.position(0);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 2);
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h,
                GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_SHORT, buf);
        return tex;
    }

    private static int uploadLscTexture(float[] lscMap, int cols, int rows, int texUnit) {
        int[] tex = new int[1];
        GLES20.glActiveTexture(texUnit);
        GLES20.glGenTextures(1, tex, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        float[] data;
        int w;
        int h;
        if (lscMap != null && cols > 0 && rows > 0 && lscMap.length >= cols * rows * 4) {
            data = lscMap;
            w = cols;
            h = rows;
        } else {
            data = new float[]{1f, 1f, 1f, 1f};
            w = 1;
            h = 1;
        }
        ByteBuffer buf = ByteBuffer.allocateDirect(w * h * 4 * 4).order(ByteOrder.nativeOrder());
        buf.asFloatBuffer().put(data, 0, w * h * 4);
        buf.position(0);
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4);
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_FLOAT, buf);
        return tex[0];
    }

    static int uploadLut3d(CubeLut lut, int texUnit) {
        int s = lut.size;
        byte[] rgba = lut.toRgba8Bytes();
        ByteBuffer buf = ByteBuffer.allocateDirect(rgba.length);
        buf.put(rgba).position(0);
        int[] tex = new int[1];
        GLES20.glActiveTexture(texUnit);
        GLES20.glGenTextures(1, tex, 0);
        GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, tex[0]);
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1);
        GLES30.glTexImage3D(GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8, s, s, s, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf);
        return tex[0];
    }

    static boolean checkGlOk(String stage) {
        int err = GLES20.glGetError();
        if (err != GLES20.GL_NO_ERROR) {
            String msg = stage + " GL error 0x" + Integer.toHexString(err);
            Log.w(TAG, msg);
            CameraController.lastDiagnosticNote = msg;
            return false;
        }
        return true;
    }

    static int compileComputeProgram(String csSrc) {
        int cs = loadShader(GLES31.GL_COMPUTE_SHADER, csSrc);
        if (cs == 0) return 0;
        int prog = GLES20.glCreateProgram();
        GLES20.glAttachShader(prog, cs);
        GLES20.glLinkProgram(prog);
        int[] status = new int[1];
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0);
        GLES20.glDeleteShader(cs);
        if (status[0] != GLES20.GL_TRUE) {
            String log = GLES20.glGetProgramInfoLog(prog);
            Log.w(TAG, "Compute link error: " + log);
            CameraController.lastDiagnosticNote = "Compute link error: " + log;
            GLES20.glDeleteProgram(prog);
            return 0;
        }
        return prog;
    }

    static int compileProgram(String vsSrc, String fsSrc) {
        int vs = loadShader(GLES20.GL_VERTEX_SHADER, vsSrc);
        if (vs == 0) return 0;
        int fs = loadShader(GLES20.GL_FRAGMENT_SHADER, fsSrc);
        if (fs == 0) {
            GLES20.glDeleteShader(vs);
            return 0;
        }
        int prog = GLES20.glCreateProgram();
        GLES20.glAttachShader(prog, vs);
        GLES20.glAttachShader(prog, fs);
        GLES20.glLinkProgram(prog);
        int[] status = new int[1];
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        if (status[0] != GLES20.GL_TRUE) {
            String log = GLES20.glGetProgramInfoLog(prog);
            Log.w(TAG, "Program link error: " + log);
            CameraController.lastDiagnosticNote = "Program link error: " + log;
            GLES20.glDeleteProgram(prog);
            return 0;
        }
        return prog;
    }

    static int loadShader(int type, String src) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, src);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] != GLES20.GL_TRUE) {
            String log = GLES20.glGetShaderInfoLog(shader);
            Log.w(TAG, "Shader compile error: " + log);
            CameraController.lastDiagnosticNote = "Shader compile error: " + log;
            GLES20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }
}

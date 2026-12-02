package com.phonebird.tele;

import android.graphics.Bitmap;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLES31;
import android.opengl.GLUtils;
import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.List;

/**
 * Offscreen GLES 3.0+ / 3.1 GPU YUV Multi-Frame & RAW+YUV Hybrid Fusion Pipeline:
 * - P2 Compute: direct Y/UV upload -> anti-aliased confidence-gated 16x12 local tile alignment
 *   -> single-pass 5-tap patch-verified Cauchy temporal Y merge (zero spatial DCT blur -> GL_R32F)
 *   -> Cauchy ghost-rejecting temporal UV merge (SSBO shifts -> GL_RGBA8 writeonly)
 * - Dedicated single-pass YUV GPU develop (preserves native OPPO ISP tonality & ISZ Remosaic detail)
 * - Multi-band GPU RAW+YUV hybrid blend (RAW detail & highlight headroom + OPPO YUV color & midtones)
 */
public final class GpuYuvProcessor {
    private static final String TAG = "GpuYuvProcessor";
    private static final int GRID_X = GpuRawProcessor.GRID_X;
    private static final int GRID_Y = GpuRawProcessor.GRID_Y;

    // --- Compute Shader 1: Anti-aliased, flatness/confidence-gated 16x12 local tile alignment ---
    private static final String CS_YUV_ALIGN_LOCAL =
            "#version 310 es\n" +
            "layout(local_size_x = 8, local_size_y = 8) in;\n" +
            "precision highp float;\n" +
            "precision highp sampler2DArray;\n" +
            "uniform sampler2DArray uYArray;\n" +
            "layout(std430, binding = 2) writeonly buffer ShiftOutBuf {\n" +
            "    vec2 outShifts[];\n" +
            "};\n" +
            "uniform ivec2 uSize;\n" +
            "uniform int uRefIdx;\n" +
            "uniform int uAltIdx;\n" +
            "uniform ivec2 uGlobalShift;\n" +
            "uniform float uAltExpScale;\n" +
            "shared float sBestCost[64];\n" +
            "shared int sBestDx[64];\n" +
            "shared int sBestDy[64];\n" +
            "shared int sTileLock;\n" +
            "shared float sZeroCost;\n" +
            "shared int sFinalDx;\n" +
            "shared int sFinalDy;\n" +
            "shared int sUseSubpix;\n" +
            "shared float sSubCost[9];\n" +
            "float sampleBox2x2(int x, int y, int layer) {\n" +
            "    int x1 = min(x + 1, uSize.x - 1);\n" +
            "    int y1 = min(y + 1, uSize.y - 1);\n" +
            "    return 0.25 * (\n" +
            "        texelFetch(uYArray, ivec3(x,  y,  layer), 0).r +\n" +
            "        texelFetch(uYArray, ivec3(x1, y,  layer), 0).r +\n" +
            "        texelFetch(uYArray, ivec3(x,  y1, layer), 0).r +\n" +
            "        texelFetch(uYArray, ivec3(x1, y1, layer), 0).r);\n" +
            "}\n" +
            "void main() {\n" +
            "    int tx = int(gl_WorkGroupID.x);\n" +
            "    int ty = int(gl_WorkGroupID.y);\n" +
            "    int tid = int(gl_LocalInvocationIndex);\n" +
            "    int tileW = max(16, uSize.x / 16);\n" +
            "    int tileH = max(16, uSize.y / 12);\n" +
            "    int t0x = tx * tileW;\n" +
            "    int t1x = (tx == 15) ? uSize.x : (tx + 1) * tileW;\n" +
            "    int t0y = ty * tileH;\n" +
            "    int t1y = (ty == 11) ? uSize.y : (ty + 1) * tileH;\n" +
            "    int cx = (t0x + t1x) / 2;\n" +
            "    int cy = (t0y + t1y) / 2;\n" +
            "    int halfW = min(56, (t1x - t0x) / 2);\n" +
            "    int halfH = min(56, (t1y - t0y) / 2);\n" +
            "    int sx0 = max(10, cx - halfW);\n" +
            "    int sx1 = min(uSize.x - 12, cx + halfW);\n" +
            "    int sy0 = max(10, cy - halfH);\n" +
            "    int sy1 = min(uSize.y - 12, cy + halfH);\n" +
            "    int stepX = max(4, (sx1 - sx0) / 20);\n" +
            "    int stepY = max(4, (sy1 - sy0) / 20);\n" +
            "    if (tid == 0) {\n" +
            "        int lockTile = 0;\n" +
            "        float zeroSad = 1e9;\n" +
            "        if (sx1 <= sx0 || sy1 <= sy0) {\n" +
            "            lockTile = 1;\n" +
            "        } else {\n" +
            "            int refSat = 0;\n" +
            "            int refTot = 0;\n" +
            "            float gradSum = 0.0;\n" +
            "            float zSad = 0.0;\n" +
            "            int zCnt = 0;\n" +
            "            for (int y = sy0; y < sy1; y += stepY) {\n" +
            "                int ay0 = y + uGlobalShift.y;\n" +
            "                for (int x = sx0; x < sx1; x += stepX) {\n" +
            "                    float ry = sampleBox2x2(x, y, uRefIdx);\n" +
            "                    float rx2 = sampleBox2x2(min(x + 2, uSize.x - 2), y, uRefIdx);\n" +
            "                    float ry2 = sampleBox2x2(x, min(y + 2, uSize.y - 2), uRefIdx);\n" +
            "                    gradSum += abs(rx2 - ry) + abs(ry2 - ry);\n" +
            "                    if (ry > 0.90) refSat++;\n" +
            "                    refTot++;\n" +
            "                    int ax0 = x + uGlobalShift.x;\n" +
            "                    if (ax0 >= 0 && ax0 < uSize.x - 1 && ay0 >= 0 && ay0 < uSize.y - 1) {\n" +
            "                        if (!(uAltExpScale > 1.35 && ry > 0.92)) {\n" +
            "                            float ayv0 = min(1.0, sampleBox2x2(ax0, ay0, uAltIdx) * uAltExpScale);\n" +
            "                            zSad += abs(ry - ayv0);\n" +
            "                            zCnt++;\n" +
            "                        }\n" +
            "                    }\n" +
            "                }\n" +
            "            }\n" +
            "            if (refTot < 16 || (gradSum / float(refTot)) < 0.012) lockTile = 1;\n" +
            "            if (uAltExpScale > 1.35 && refTot > 0 && refSat * 4 > refTot) lockTile = 1;\n" +
            "            if (zCnt >= ((uAltExpScale > 1.35) ? 8 : 16)) zeroSad = zSad / float(zCnt);\n" +
            "        }\n" +
            "        sTileLock = lockTile;\n" +
            "        sZeroCost = zeroSad;\n" +
            "    }\n" +
            "    barrier();\n" +
            "    float bestC = 1e9;\n" +
            "    int bDx = uGlobalShift.x;\n" +
            "    int bDy = uGlobalShift.y;\n" +
            "    if (sTileLock == 0) {\n" +
            "        for (int cand = tid; cand < 81; cand += 64) {\n" +
            "            int ddx = (cand % 9) - 4;\n" +
            "            int ddy = (cand / 9) - 4;\n" +
            "            int dx = uGlobalShift.x + ddx;\n" +
            "            int dy = uGlobalShift.y + ddy;\n" +
            "            float sad = 0.0;\n" +
            "            int cnt = 0;\n" +
            "            for (int y = sy0; y < sy1; y += stepY) {\n" +
            "                int ay = y + dy;\n" +
            "                if (ay < 0 || ay >= uSize.y - 1) continue;\n" +
            "                for (int x = sx0; x < sx1; x += stepX) {\n" +
            "                    int ax = x + dx;\n" +
            "                    if (ax < 0 || ax >= uSize.x - 1) continue;\n" +
            "                    float ry = sampleBox2x2(x, y, uRefIdx);\n" +
            "                    if (uAltExpScale > 1.35 && ry > 0.92) continue;\n" +
            "                    float ayv = min(1.0, sampleBox2x2(ax, ay, uAltIdx) * uAltExpScale);\n" +
            "                    sad += abs(ry - ayv);\n" +
            "                    cnt++;\n" +
            "                }\n" +
            "            }\n" +
            "            if (cnt >= ((uAltExpScale > 1.35) ? 8 : 16)) {\n" +
            "                float meanSad = (sad / float(cnt)) + 0.00025 * float(ddx * ddx + ddy * ddy);\n" +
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
            "        int finalDx = uGlobalShift.x;\n" +
            "        int finalDy = uGlobalShift.y;\n" +
            "        int subpixOk = 0;\n" +
            "        if (sTileLock == 0) {\n" +
            "            if (sBestCost[0] < sZeroCost - max(0.0020, sZeroCost * 0.07)) {\n" +
            "                finalDx = sBestDx[0];\n" +
            "                finalDy = sBestDy[0];\n" +
            "                subpixOk = 1;\n" +
            "            } else if (sZeroCost < 1e8 && sBestDx[0] == uGlobalShift.x && sBestDy[0] == uGlobalShift.y) {\n" +
            "                subpixOk = 1;\n" +
            "            }\n" +
            "        }\n" +
            "        sFinalDx = finalDx;\n" +
            "        sFinalDy = finalDy;\n" +
            "        sUseSubpix = subpixOk;\n" +
            "    }\n" +
            "    barrier();\n" +
            "    if (sUseSubpix == 1 && tid < 9) {\n" +
            "        int sdx = (tid % 3) - 1;\n" +
            "        int sdy = (tid / 3) - 1;\n" +
            "        int dx = sFinalDx + sdx;\n" +
            "        int dy = sFinalDy + sdy;\n" +
            "        float sad = 0.0;\n" +
            "        int cnt = 0;\n" +
            "        for (int y = sy0; y < sy1; y += stepY) {\n" +
            "            int ay = y + dy;\n" +
            "            if (ay < 0 || ay >= uSize.y - 1) continue;\n" +
            "            for (int x = sx0; x < sx1; x += stepX) {\n" +
            "                int ax = x + dx;\n" +
            "                if (ax < 0 || ax >= uSize.x - 1) continue;\n" +
            "                float ry = sampleBox2x2(x, y, uRefIdx);\n" +
            "                if (uAltExpScale > 1.35 && ry > 0.92) continue;\n" +
            "                float ayv = min(1.0, sampleBox2x2(ax, ay, uAltIdx) * uAltExpScale);\n" +
            "                sad += abs(ry - ayv);\n" +
            "                cnt++;\n" +
            "            }\n" +
            "        }\n" +
            "        sSubCost[tid] = (cnt >= ((uAltExpScale > 1.35) ? 8 : 16)) ? (sad / float(cnt)) : 1e9;\n" +
            "    }\n" +
            "    barrier();\n" +
            "    if (tid == 0) {\n" +
            "        float subX = 0.0;\n" +
            "        float subY = 0.0;\n" +
            "        if (sUseSubpix == 1) {\n" +
            "            float cL = sSubCost[3], cC = sSubCost[4], cR = sSubCost[5];\n" +
            "            float cU = sSubCost[1], cD = sSubCost[7];\n" +
            "            if (cL < 1e8 && cC < 1e8 && cR < 1e8) {\n" +
            "                float denomX = 2.0 * (cL + cR - 2.0 * cC);\n" +
            "                if (denomX > 1e-5) subX = clamp((cL - cR) / denomX, -0.49, 0.49);\n" +
            "            }\n" +
            "            if (cU < 1e8 && cC < 1e8 && cD < 1e8) {\n" +
            "                float denomY = 2.0 * (cU + cD - 2.0 * cC);\n" +
            "                if (denomY > 1e-5) subY = clamp((cU - cD) / denomY, -0.49, 0.49);\n" +
            "            }\n" +
            "        }\n" +
            "        outShifts[ty * 16 + tx] = vec2(float(sFinalDx) + subX, float(sFinalDy) + subY);\n" +
            "    }\n" +
            "}\n";

    // --- Compute Shader 2: Sub-pixel Catmull-Rom drizzle + 5-tap patch-verified Cauchy Y merge ---
    private static final String CS_YUV_MERGE_Y =
            "#version 310 es\n" +
            "layout(local_size_x = 16, local_size_y = 16) in;\n" +
            "precision highp float;\n" +
            "precision highp sampler2DArray;\n" +
            "uniform sampler2DArray uYArray;\n" +
            "layout(r32f, binding = 0) writeonly uniform highp image2D uYOut;\n" +
            "layout(std430, binding = 2) readonly buffer SmoothedShiftBuf {\n" +
            "    vec2 shifts[];\n" +
            "};\n" +
            "uniform ivec2 uSize;\n" +
            "uniform ivec2 uOutSize;\n" +
            "uniform int uNumFrames;\n" +
            "uniform int uRefIdx;\n" +
            "uniform float uNoiseVar;\n" +
            "uniform float uExpScale[8];\n" +
            "uniform float uFrameWeight[8];\n" +
            "\n" +
            "vec2 getTileShiftSubpix(int altSlot, float cx, float cy) {\n" +
            "    float fxGrid = (cx / max(1.0, float(uSize.x))) * 16.0 - 0.5;\n" +
            "    float fyGrid = (cy / max(1.0, float(uSize.y))) * 12.0 - 0.5;\n" +
            "    int gx0 = clamp(int(floor(fxGrid)), 0, 15);\n" +
            "    int gy0 = clamp(int(floor(fyGrid)), 0, 11);\n" +
            "    int gx1 = min(15, gx0 + 1);\n" +
            "    int gy1 = min(11, gy0 + 1);\n" +
            "    float wx = clamp(fxGrid - float(gx0), 0.0, 1.0);\n" +
            "    float wy = clamp(fyGrid - float(gy0), 0.0, 1.0);\n" +
            "    int base = altSlot * 192;\n" +
            "    vec2 s00 = shifts[base + gy0 * 16 + gx0];\n" +
            "    vec2 s10 = shifts[base + gy0 * 16 + gx1];\n" +
            "    vec2 s01 = shifts[base + gy1 * 16 + gx0];\n" +
            "    vec2 s11 = shifts[base + gy1 * 16 + gx1];\n" +
            "    return mix(mix(s00, s10, wx), mix(s01, s11, wx), wy);\n" +
            "}\n" +
            "\n" +
            "float crWeightY(float x) {\n" +
            "    float ax = abs(x);\n" +
            "    if (ax <= 1.0) return 1.5 * ax * ax * ax - 2.5 * ax * ax + 1.0;\n" +
            "    if (ax < 2.0) return -0.5 * ax * ax * ax + 2.5 * ax * ax - 4.0 * ax + 2.0;\n" +
            "    return 0.0;\n" +
            "}\n" +
            "\n" +
            "float sampleBilinearY(vec2 pos, int layer, ivec2 maxP) {\n" +
            "    vec2 cp = clamp(pos, vec2(0.0), vec2(maxP));\n" +
            "    ivec2 ip = ivec2(floor(cp));\n" +
            "    vec2 f = cp - vec2(ip);\n" +
            "    ivec2 p1 = min(ip + ivec2(1), maxP);\n" +
            "    float y00 = texelFetch(uYArray, ivec3(ip.x, ip.y, layer), 0).r;\n" +
            "    float y10 = texelFetch(uYArray, ivec3(p1.x, ip.y, layer), 0).r;\n" +
            "    float y01 = texelFetch(uYArray, ivec3(ip.x, p1.y, layer), 0).r;\n" +
            "    float y11 = texelFetch(uYArray, ivec3(p1.x, p1.y, layer), 0).r;\n" +
            "    return mix(mix(y00, y10, f.x), mix(y01, y11, f.x), f.y);\n" +
            "}\n" +
            "\n" +
            "float sampleCatmullRomY(vec2 pos, int layer, ivec2 maxP) {\n" +
            "    vec2 cp = clamp(pos, vec2(0.0), vec2(maxP));\n" +
            "    ivec2 ip = ivec2(floor(cp));\n" +
            "    vec2 f = cp - vec2(ip);\n" +
            "    if (abs(f.x) < 0.015 && abs(f.y) < 0.015) {\n" +
            "        return texelFetch(uYArray, ivec3(ip, layer), 0).r;\n" +
            "    }\n" +
            "    float sum = 0.0;\n" +
            "    float wSum = 0.0;\n" +
            "    float nMin = 1.0;\n" +
            "    float nMax = 0.0;\n" +
            "    for (int dy = -1; dy <= 2; dy++) {\n" +
            "        float wy = crWeightY(float(dy) - f.y);\n" +
            "        int sy = clamp(ip.y + dy, 0, maxP.y);\n" +
            "        for (int dx = -1; dx <= 2; dx++) {\n" +
            "            float wx = crWeightY(float(dx) - f.x);\n" +
            "            float w = wx * wy;\n" +
            "            int sx = clamp(ip.x + dx, 0, maxP.x);\n" +
            "            float yv = texelFetch(uYArray, ivec3(sx, sy, layer), 0).r;\n" +
            "            if (dx >= 0 && dx <= 1 && dy >= 0 && dy <= 1) {\n" +
            "                nMin = min(nMin, yv);\n" +
            "                nMax = max(nMax, yv);\n" +
            "            }\n" +
            "            sum += yv * w;\n" +
            "            wSum += w;\n" +
            "        }\n" +
            "    }\n" +
            "    float v = (wSum > 1e-4) ? (sum / wSum) : texelFetch(uYArray, ivec3(ip, layer), 0).r;\n" +
            "    return clamp(clamp(v, nMin - 0.025, nMax + 0.025), 0.0, 1.0);\n" +
            "}\n" +
            "\n" +
            "void main() {\n" +
            "    ivec2 p = ivec2(gl_GlobalInvocationID.xy);\n" +
            "    if (p.x >= uOutSize.x || p.y >= uOutSize.y) return;\n" +
            "    ivec2 maxP = uSize - ivec2(1);\n" +
            "    bool srActive = (uOutSize.x != uSize.x || uOutSize.y != uSize.y);\n" +
            "    vec2 refPos = srActive\n" +
            "            ? ((vec2(p) + 0.5) * (vec2(uSize) / vec2(uOutSize)) - 0.5)\n" +
            "            : vec2(p);\n" +
            "    float refC = srActive\n" +
            "            ? sampleCatmullRomY(refPos, uRefIdx, maxP)\n" +
            "            : texelFetch(uYArray, ivec3(p, uRefIdx), 0).r;\n" +
            "    float refL = sampleBilinearY(refPos + vec2(-1.0, 0.0), uRefIdx, maxP);\n" +
            "    float refR = sampleBilinearY(refPos + vec2( 1.0, 0.0), uRefIdx, maxP);\n" +
            "    float refU = sampleBilinearY(refPos + vec2( 0.0,-1.0), uRefIdx, maxP);\n" +
            "    float refD = sampleBilinearY(refPos + vec2( 0.0, 1.0), uRefIdx, maxP);\n" +
            "\n" +
            "    float refW = (uRefIdx < 8) ? max(0.35, uFrameWeight[uRefIdx]) : 1.0;\n" +
            "    float sumY = refC * refW;\n" +
            "    float sumW = refW;\n" +
            "    float hlAcc = 0.0;\n" +
            "    float hlW = 0.0;\n" +
            "    float nTerm = max(1e-5, uNoiseVar);\n" +
            "\n" +
            "    int altSlot = 0;\n" +
            "    for (int f = 0; f < uNumFrames; f++) {\n" +
            "        if (f == uRefIdx) continue;\n" +
            "        vec2 dShift = getTileShiftSubpix(altSlot, refPos.x, refPos.y);\n" +
            "        altSlot++;\n" +
            "        vec2 ap = refPos + dShift;\n" +
            "        if (ap.x < 0.0 || ap.x > float(maxP.x) || ap.y < 0.0 || ap.y > float(maxP.y)) continue;\n" +
            "        float rawAltC = sampleCatmullRomY(ap, f, maxP);\n" +
            "        float sc = (f < 8) ? uExpScale[f] : 1.0;\n" +
            "        if (sc > 1.45) {\n" +
            "            if (refC > 0.76 && rawAltC > 0.12) {\n" +
            "                float linAlt = pow(max(rawAltC, 1e-5), 2.2) * sc;\n" +
            "                float compLin = (linAlt <= 0.65)\n" +
            "                        ? linAlt\n" +
            "                        : (0.65 + 0.35 * ((linAlt - 0.65) / ((linAlt - 0.65) + 0.50)));\n" +
            "                hlAcc += pow(clamp(compLin, 0.0, 1.0), 1.0 / 2.2);\n" +
            "                hlW += 1.0;\n" +
            "            }\n" +
            "            continue;\n" +
            "        }\n" +
            "        float altL = sampleBilinearY(ap + vec2(-1.0, 0.0), f, maxP);\n" +
            "        float altR = sampleBilinearY(ap + vec2( 1.0, 0.0), f, maxP);\n" +
            "        float altU = sampleBilinearY(ap + vec2( 0.0,-1.0), f, maxP);\n" +
            "        float altD = sampleBilinearY(ap + vec2( 0.0, 1.0), f, maxP);\n" +
            "        float altC = rawAltC;\n" +
            "        if (abs(sc - 1.0) > 0.12) {\n" +
            "            altC = clamp(pow(pow(max(rawAltC, 1e-5), 2.2) * sc, 1.0 / 2.2), 0.0, 1.0);\n" +
            "            altL = clamp(pow(pow(max(altL, 1e-5), 2.2) * sc, 1.0 / 2.2), 0.0, 1.0);\n" +
            "            altR = clamp(pow(pow(max(altR, 1e-5), 2.2) * sc, 1.0 / 2.2), 0.0, 1.0);\n" +
            "            altU = clamp(pow(pow(max(altU, 1e-5), 2.2) * sc, 1.0 / 2.2), 0.0, 1.0);\n" +
            "            altD = clamp(pow(pow(max(altD, 1e-5), 2.2) * sc, 1.0 / 2.2), 0.0, 1.0);\n" +
            "        }\n" +
            "        float dC = abs(altC - refC);\n" +
            "        float patchSad = (2.0 * dC + abs(altL - refL) + abs(altR - refR)\n" +
            "                        + abs(altU - refU) + abs(altD - refD)) * (1.0 / 6.0);\n" +
            "        float effDiff2 = 0.45 * (dC * dC) + 0.55 * (patchSad * patchSad);\n" +
            "        float fW = (f < 8) ? max(0.35, uFrameWeight[f]) : 1.0;\n" +
            "        float wi = (nTerm / (effDiff2 + nTerm)) * fW;\n" +
            "        sumY += wi * altC;\n" +
            "        sumW += wi;\n" +
            "    }\n" +
            "\n" +
            "    float yOut = sumY / max(0.35, sumW);\n" +
            "    if (hlW > 0.0) {\n" +
            "        float mHl = smoothstep(0.76, 0.94, refC);\n" +
            "        yOut = mix(yOut, hlAcc / hlW, mHl * 0.90);\n" +
            "    }\n" +
            "    imageStore(uYOut, p, vec4(clamp(yOut, 0.0, 1.0), 0.0, 0.0, 1.0));\n" +
            "}\n";

    // --- Compute Shader 3: Sub-pixel temporal UV merge -> writeonly GL_RGBA8 image2D ---
    private static final String CS_YUV_MERGE_UV =
            "#version 310 es\n" +
            "layout(local_size_x = 16, local_size_y = 16) in;\n" +
            "precision highp float;\n" +
            "precision highp sampler2DArray;\n" +
            "uniform sampler2DArray uUvArray;\n" +
            "layout(rgba8, binding = 0) writeonly uniform highp image2D uUvOut;\n" +
            "layout(std430, binding = 2) readonly buffer SmoothedShiftBuf {\n" +
            "    vec2 shifts[];\n" +
            "};\n" +
            "uniform ivec2 uInUvSize;\n" +
            "uniform ivec2 uUvSize;\n" +
            "uniform int uNumFrames;\n" +
            "uniform int uRefIdx;\n" +
            "uniform float uChromaNoiseTerm;\n" +
            "uniform sampler2D uYOutTex;\n" +
            "uniform float uExpScale[8];\n" +
            "uniform float uFrameWeight[8];\n" +
            "\n" +
            "vec2 getUvShiftSubpix(int altSlot, float cx, float cy) {\n" +
            "    float fxGrid = (cx / max(1.0, float(uInUvSize.x))) * 16.0 - 0.5;\n" +
            "    float fyGrid = (cy / max(1.0, float(uInUvSize.y))) * 12.0 - 0.5;\n" +
            "    int gx0 = clamp(int(floor(fxGrid)), 0, 15);\n" +
            "    int gy0 = clamp(int(floor(fyGrid)), 0, 11);\n" +
            "    int gx1 = min(15, gx0 + 1);\n" +
            "    int gy1 = min(11, gy0 + 1);\n" +
            "    float wx = clamp(fxGrid - float(gx0), 0.0, 1.0);\n" +
            "    float wy = clamp(fyGrid - float(gy0), 0.0, 1.0);\n" +
            "    int base = altSlot * 192;\n" +
            "    vec2 s00 = shifts[base + gy0 * 16 + gx0];\n" +
            "    vec2 s10 = shifts[base + gy0 * 16 + gx1];\n" +
            "    vec2 s01 = shifts[base + gy1 * 16 + gx0];\n" +
            "    vec2 s11 = shifts[base + gy1 * 16 + gx1];\n" +
            "    return mix(mix(s00, s10, wx), mix(s01, s11, wx), wy) * 0.5;\n" +
            "}\n" +
            "\n" +
            "vec2 sampleBilinearUv(vec2 pos, int layer, ivec2 maxUvP) {\n" +
            "    vec2 cp = clamp(pos, vec2(0.0), vec2(maxUvP));\n" +
            "    ivec2 ip = ivec2(floor(cp));\n" +
            "    vec2 f = cp - vec2(ip);\n" +
            "    ivec2 p1 = min(ip + ivec2(1), maxUvP);\n" +
            "    vec2 c00 = texelFetch(uUvArray, ivec3(ip.x, ip.y, layer), 0).rg;\n" +
            "    vec2 c10 = texelFetch(uUvArray, ivec3(p1.x, ip.y, layer), 0).rg;\n" +
            "    vec2 c01 = texelFetch(uUvArray, ivec3(ip.x, p1.y, layer), 0).rg;\n" +
            "    vec2 c11 = texelFetch(uUvArray, ivec3(p1.x, p1.y, layer), 0).rg;\n" +
            "    return mix(mix(c00, c10, f.x), mix(c01, c11, f.x), f.y);\n" +
            "}\n" +
            "\n" +
            "void main() {\n" +
            "    ivec2 cp = ivec2(gl_GlobalInvocationID.xy);\n" +
            "    if (cp.x >= uUvSize.x || cp.y >= uUvSize.y) return;\n" +
            "    ivec2 maxUvP = uInUvSize - ivec2(1);\n" +
            "    bool srActive = (uUvSize.x != uInUvSize.x || uUvSize.y != uInUvSize.y);\n" +
            "    vec2 refPos = srActive\n" +
            "            ? ((vec2(cp) + 0.5) * (vec2(uInUvSize) / vec2(uUvSize)) - 0.5)\n" +
            "            : vec2(cp);\n" +
            "    vec2 refUv = srActive\n" +
            "            ? sampleBilinearUv(refPos, uRefIdx, maxUvP)\n" +
            "            : texelFetch(uUvArray, ivec3(cp, uRefIdx), 0).rg;\n" +
            "    float refY = texelFetch(uYOutTex, cp * 2, 0).r;\n" +
            "    float refW = (uRefIdx < 8) ? max(0.35, uFrameWeight[uRefIdx]) : 1.0;\n" +
            "    vec2 acc = refUv * refW;\n" +
            "    float wSum = refW;\n" +
            "    vec2 shortAcc = vec2(0.0);\n" +
            "    float shortW = 0.0;\n" +
            "    float nTerm = max(1e-5, uChromaNoiseTerm);\n" +
            "    int altSlot = 0;\n" +
            "    for (int f = 0; f < uNumFrames; f++) {\n" +
            "        if (f == uRefIdx) continue;\n" +
            "        vec2 ds = getUvShiftSubpix(altSlot, refPos.x, refPos.y);\n" +
            "        altSlot++;\n" +
            "        vec2 ap = refPos + ds;\n" +
            "        if (ap.x < 0.0 || ap.x > float(maxUvP.x) || ap.y < 0.0 || ap.y > float(maxUvP.y)) continue;\n" +
            "        vec2 altUv = sampleBilinearUv(ap, f, maxUvP);\n" +
            "        if (f < 8 && uExpScale[f] > 1.45) {\n" +
            "            if (refY > 0.78) {\n" +
            "                shortAcc += altUv;\n" +
            "                shortW += 1.0;\n" +
            "            }\n" +
            "            continue;\n" +
            "        }\n" +
            "        vec2 d = altUv - refUv;\n" +
            "        float fW = (f < 8) ? max(0.35, uFrameWeight[f]) : 1.0;\n" +
            "        float wi = (nTerm / (dot(d, d) + nTerm)) * fW;\n" +
            "        acc += wi * altUv;\n" +
            "        wSum += wi;\n" +
            "    }\n" +
            "    vec2 mergedUv = acc / max(0.35, wSum);\n" +
            "    if (shortW > 0.0) {\n" +
            "        mergedUv = mix(mergedUv, shortAcc / shortW, smoothstep(0.78, 0.94, refY) * 0.85);\n" +
            "    }\n" +
            "    imageStore(uUvOut, cp, vec4(clamp(mergedUv, 0.0, 1.0), 0.0, 1.0));\n" +
            "}\n";

    // --- Dedicated Single-Pass YUV Develop Core (strictly preserves OPPO ISP tone curve, no RAW LTM crush) ---
    private static final String GLSL_YUV_DEVELOP_CORE =
            "vec3 srgbToLin(vec3 c) {\n" +
            "    vec3 lo = c / 12.92;\n" +
            "    vec3 hi = pow(max((c + 0.055) / 1.055, vec3(1e-6)), vec3(2.4));\n" +
            "    return mix(lo, hi, step(vec3(0.04045), c));\n" +
            "}\n" +
            "vec3 linToSrgb(vec3 c) {\n" +
            "    vec3 cl = clamp(c, 0.0, 1.0);\n" +
            "    vec3 lo = cl * 12.92;\n" +
            "    vec3 hi = 1.055 * pow(max(cl, vec3(0.0031308)), vec3(1.0 / 2.4)) - 0.055;\n" +
            "    return mix(lo, hi, step(vec3(0.0031308), cl));\n" +
            "}\n" +
            "vec3 applyMasterSoftYuv(vec3 c) {\n" +
            "    vec3 lifted = c * 0.94 + vec3(0.025) * (1.0 - c);\n" +
            "    vec3 rolled = clamp((lifted * 1.16) / (1.0 + 0.16 * lifted * lifted), 0.0, 1.0);\n" +
            "    float luma = dot(rolled, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    vec3 sat = mix(vec3(luma), rolled, 0.92) * vec3(1.01, 1.0, 0.985);\n" +
            "    return clamp(mix(c, sat, uLutStrength), 0.0, 1.0);\n" +
            "}\n" +
            "vec3 developYuvPixel(vec2 uvCoord) {\n" +
            "    vec2 uv = clamp(uvCoord, vec2(0.0), vec2(1.0));\n" +
            "    ivec2 p = clamp(ivec2(floor(uv * vec2(uYBounds + ivec2(1)))), ivec2(0), uYBounds);\n" +
            "    float cY = texelFetch(uYTex, p, 0).r;\n" +
            "    int xL = max(p.x - 1, 0), xR = min(p.x + 1, uYBounds.x);\n" +
            "    int yU = max(p.y - 1, 0), yD = min(p.y + 1, uYBounds.y);\n" +
            "    float yN = texelFetch(uYTex, ivec2(p.x, yU), 0).r;\n" +
            "    float yS = texelFetch(uYTex, ivec2(p.x, yD), 0).r;\n" +
            "    float yW = texelFetch(uYTex, ivec2(xL, p.y), 0).r;\n" +
            "    float yE = texelFetch(uYTex, ivec2(xR, p.y), 0).r;\n" +
            "    float yNW = texelFetch(uYTex, ivec2(xL, yU), 0).r;\n" +
            "    float yNE = texelFetch(uYTex, ivec2(xR, yU), 0).r;\n" +
            "    float ySW = texelFetch(uYTex, ivec2(xL, yD), 0).r;\n" +
            "    float ySE = texelFetch(uYTex, ivec2(xR, yD), 0).r;\n" +
            "    if (uDehaloStrength > 0.01) {\n" +
            "        int xL2 = max(p.x - 2, 0), xR2 = min(p.x + 2, uYBounds.x);\n" +
            "        int yU2 = max(p.y - 2, 0), yD2 = min(p.y + 2, uYBounds.y);\n" +
            "        float hA = texelFetch(uYTex, ivec2(xL2, p.y), 0).r, hB = texelFetch(uYTex, ivec2(xR2, p.y), 0).r;\n" +
            "        float vA = texelFetch(uYTex, ivec2(p.x, yU2), 0).r, vB = texelFetch(uYTex, ivec2(p.x, yD2), 0).r;\n" +
            "        float d1A = texelFetch(uYTex, ivec2(xL2, yU2), 0).r, d1B = texelFetch(uYTex, ivec2(xR2, yD2), 0).r;\n" +
            "        float d2A = texelFetch(uYTex, ivec2(xR2, yU2), 0).r, d2B = texelFetch(uYTex, ivec2(xL2, yD2), 0).r;\n" +
            "        float a = hA, b = hB, bestStep = abs(hB - hA);\n" +
            "        float stV = abs(vB - vA);\n" +
            "        if (stV > bestStep) { a = vA; b = vB; bestStep = stV; }\n" +
            "        float stD1 = abs(d1B - d1A);\n" +
            "        if (stD1 > bestStep) { a = d1A; b = d1B; bestStep = stD1; }\n" +
            "        float stD2 = abs(d2B - d2A);\n" +
            "        if (stD2 > bestStep) { a = d2A; b = d2B; bestStep = stD2; }\n" +
            "        float dehaloGate = smoothstep(0.065, 0.145, bestStep);\n" +
            "        float margin = 0.018 * bestStep;\n" +
            "        float clampedEdge = clamp(cY, min(a, b) - margin, max(a, b) + margin);\n" +
            "        cY = mix(cY, clampedEdge, uDehaloStrength * dehaloGate);\n" +
            "    }\n" +
            "    float minCard = min(min(yN, yS), min(yW, yE));\n" +
            "    float maxCard = max(max(yN, yS), max(yW, yE));\n" +
            "    float minRing = min(minCard, min(min(yNW, yNE), min(ySW, ySE)));\n" +
            "    float maxRing = max(maxCard, max(max(yNW, yNE), max(ySW, ySE)));\n" +
            "    float ringSpan = maxRing - minRing;\n" +
            "    float ringMean = 0.1666667 * (yN + yS + yW + yE) + 0.0833333 * (yNW + yNE + ySW + ySE);\n" +
            "    if (uFlatCleanStrength > 0.01) {\n" +
            "        int fxL2 = max(p.x - 2, 0), fxR2 = min(p.x + 2, uYBounds.x);\n" +
            "        int fyU2 = max(p.y - 2, 0), fyD2 = min(p.y + 2, uYBounds.y);\n" +
            "        float oN = texelFetch(uYTex, ivec2(p.x, fyU2), 0).r;\n" +
            "        float oS = texelFetch(uYTex, ivec2(p.x, fyD2), 0).r;\n" +
            "        float oW = texelFetch(uYTex, ivec2(fxL2, p.y), 0).r;\n" +
            "        float oE = texelFetch(uYTex, ivec2(fxR2, p.y), 0).r;\n" +
            "        float outerSpan = max(maxRing, max(max(oN, oS), max(oW, oE))) - min(minRing, min(min(oN, oS), min(oW, oE)));\n" +
            "        float flatMask = (1.0 - smoothstep(uFlatSpanThresh * 0.40, uFlatSpanThresh, max(ringSpan, outerSpan * 0.85))) * uFlatCleanStrength;\n" +
            "        float flatMean = mix(ringMean, 0.25 * (oN + oS + oW + oE), 0.30);\n" +
            "        cY = mix(cY, flatMean, flatMask);\n" +
            "    }\n" +
            "    float yVal = cY;\n" +
            "    if (uSharpenAmount > 0.001) {\n" +
            "        float lap = cY - 0.25 * (yN + yS + yW + yE);\n" +
            "        float gate = smoothstep(uSharpenNoiseGate, uSharpenNoiseGate * 2.4, abs(lap))\n" +
            "                   * (1.0 - smoothstep(0.82, 0.96, cY));\n" +
            "        float casSharp = cY + clamp(lap * uSharpenAmount * gate, -0.022, 0.022);\n" +
            "        yVal = clamp(clamp(casSharp, minRing - 0.004, maxRing + 0.004), 0.0, 1.0);\n" +
            "    }\n" +
            "    vec2 ch = texture(uUvTex, uv).rg - vec2(0.5);\n" +
            "    if (uChromaStrength > 0.02) {\n" +
            "        vec2 uvStep = 1.0 / max(vec2(1.0), vec2(uUvSize));\n" +
            "        vec2 cAcc = ch;\n" +
            "        float wAcc = 1.0;\n" +
            "        vec2 offs[4] = vec2[4](\n" +
            "            vec2( uvStep.x, 0.0), vec2(-uvStep.x, 0.0),\n" +
            "            vec2(0.0,  uvStep.y), vec2(0.0, -uvStep.y)\n" +
            "        );\n" +
            "        ivec2 yOffs[4] = ivec2[4](ivec2(2, 0), ivec2(-2, 0), ivec2(0, 2), ivec2(0, -2));\n" +
            "        for (int i = 0; i < 4; i++) {\n" +
            "            float nY = texelFetch(uYTex, clamp(p + yOffs[i], ivec2(0), uYBounds), 0).r;\n" +
            "            float yd = (nY - cY) / 0.055;\n" +
            "            float w = exp(-0.5 * yd * yd);\n" +
            "            cAcc += w * (texture(uUvTex, clamp(uv + offs[i], vec2(0.0), vec2(1.0))).rg - vec2(0.5));\n" +
            "            wAcc += w;\n" +
            "        }\n" +
            "        ch = mix(ch, cAcc / wAcc, uChromaStrength);\n" +
            "    }\n" +
            "    vec3 rgb = clamp(vec3(\n" +
            "        yVal + 1.402 * ch.y,\n" +
            "        yVal - 0.344136 * ch.x - 0.714136 * ch.y,\n" +
            "        yVal + 1.772 * ch.x), 0.0, 1.0);\n" +
            "    if (uExpLift > 1.005) {\n" +
            "        vec3 lin = srgbToLin(rgb);\n" +
            "        float lum = dot(lin, vec3(0.2126, 0.7152, 0.0722));\n" +
            "        if (lum > 1e-5) {\n" +
            "            float shadowBoost = 1.0 + 0.25 * min(1.0, uExpLift - 1.0) * exp(-lum * 8.0);\n" +
            "            float lifted = lum * uExpLift * shadowBoost;\n" +
            "            float lumOut = (lifted <= 0.65)\n" +
            "                    ? lifted\n" +
            "                    : (0.65 + 0.35 * ((lifted - 0.65) / ((lifted - 0.65) + 0.35)));\n" +
            "            rgb = linToSrgb(clamp(lin * (lumOut / lum), 0.0, 1.0));\n" +
            "        }\n" +
            "    }\n" +
            "    return rgb;\n" +
            "}\n";

    private static final String FS_YUV_DEVELOP_NO_LUT =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "precision highp int;\n" +
            "in vec2 vTexCoord;\n" +
            "uniform sampler2D uYTex;\n" +
            "uniform sampler2D uUvTex;\n" +
            "uniform ivec2 uYBounds;\n" +
            "uniform ivec2 uUvSize;\n" +
            "uniform float uExpLift;\n" +
            "uniform float uChromaStrength;\n" +
            "uniform float uSharpenAmount;\n" +
            "uniform float uSharpenNoiseGate;\n" +
            "uniform float uFlatCleanStrength;\n" +
            "uniform float uFlatSpanThresh;\n" +
            "uniform float uDehaloStrength;\n" +
            "uniform int uColorMode;\n" +
            "uniform float uLutStrength;\n" +
            "uniform int uPackBgra;\n" +
            "out vec4 fragColor;\n" +
            GLSL_YUV_DEVELOP_CORE +
            "void main() {\n" +
            "    vec3 rgb = developYuvPixel(vTexCoord);\n" +
            "    if (uColorMode == 1) rgb = applyMasterSoftYuv(rgb);\n" +
            "    fragColor = (uPackBgra == 1) ? vec4(rgb.b, rgb.g, rgb.r, 1.0) : vec4(rgb, 1.0);\n" +
            "}\n";

    private static final String FS_YUV_DEVELOP_LUT =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "precision highp int;\n" +
            "precision mediump sampler3D;\n" +
            "in vec2 vTexCoord;\n" +
            "uniform sampler2D uYTex;\n" +
            "uniform sampler2D uUvTex;\n" +
            "uniform sampler3D uLutTex;\n" +
            "uniform ivec2 uYBounds;\n" +
            "uniform ivec2 uUvSize;\n" +
            "uniform float uExpLift;\n" +
            "uniform float uChromaStrength;\n" +
            "uniform float uSharpenAmount;\n" +
            "uniform float uSharpenNoiseGate;\n" +
            "uniform float uFlatCleanStrength;\n" +
            "uniform float uFlatSpanThresh;\n" +
            "uniform float uDehaloStrength;\n" +
            "uniform int uColorMode;\n" +
            "uniform float uLutSize;\n" +
            "uniform float uLutStrength;\n" +
            "uniform int uPackBgra;\n" +
            "out vec4 fragColor;\n" +
            GLSL_YUV_DEVELOP_CORE +
            "void main() {\n" +
            "    vec3 rgb = developYuvPixel(vTexCoord);\n" +
            "    if (uColorMode == 1) {\n" +
            "        rgb = applyMasterSoftYuv(rgb);\n" +
            "    } else if (uColorMode == 2 && uLutSize > 1.5) {\n" +
            "        vec3 coord = (rgb * (uLutSize - 1.0) + 0.5) / uLutSize;\n" +
            "        rgb = clamp(mix(rgb, texture(uLutTex, coord).rgb, uLutStrength), 0.0, 1.0);\n" +
            "    }\n" +
            "    fragColor = (uPackBgra == 1) ? vec4(rgb.b, rgb.g, rgb.r, 1.0) : vec4(rgb, 1.0);\n" +
            "}\n";

    // --- Fragment Shaders for RAW + YUV Hybrid Multi-Band Blend (strict ES 3.0 §7.10 LUT/no-LUT split) ---
    private static final String GLSL_HYBRID_CORE =
            "float rgbY(vec3 c) {\n" +
            "    return 0.299 * c.r + 0.587 * c.g + 0.114 * c.b;\n" +
            "}\n" +
            "vec3 hybridBlendPixel(ivec2 p) {\n" +
            "    vec3 rawC = texelFetch(uRawTex, clamp(p, ivec2(0), uBounds), 0).rgb;\n" +
            "    vec3 yuvC = texelFetch(uYuvTex, clamp(p, ivec2(0), uBounds), 0).rgb;\n" +
            "    float rawBaseY = 0.0;\n" +
            "    float yuvBaseY = 0.0;\n" +
            "    for (int dy = -2; dy <= 2; dy++) {\n" +
            "        for (int dx = -2; dx <= 2; dx++) {\n" +
            "            ivec2 q = clamp(p + ivec2(dx, dy), ivec2(0), uBounds);\n" +
            "            rawBaseY += rgbY(texelFetch(uRawTex, q, 0).rgb);\n" +
            "            yuvBaseY += rgbY(texelFetch(uYuvTex, q, 0).rgb);\n" +
            "        }\n" +
            "    }\n" +
            "    rawBaseY *= 0.04;\n" +
            "    yuvBaseY *= 0.04;\n" +
            "\n" +
            "    float yRaw = rgbY(rawC);\n" +
            "    float cbRaw = -0.168736 * rawC.r - 0.331264 * rawC.g + 0.5 * rawC.b;\n" +
            "    float crRaw = 0.5 * rawC.r - 0.418688 * rawC.g - 0.081312 * rawC.b;\n" +
            "\n" +
            "    float yYuv = rgbY(yuvC);\n" +
            "    float cbYuv = -0.168736 * yuvC.r - 0.331264 * yuvC.g + 0.5 * yuvC.b;\n" +
            "    float crYuv = 0.5 * yuvC.r - 0.418688 * yuvC.g - 0.081312 * yuvC.b;\n" +
            "\n" +
            "    float hlMask = smoothstep(0.76, 0.95, yYuv);\n" +
            "    float baseY = mix(yuvBaseY, rawBaseY, mix(0.42, 0.92, hlMask));\n" +
            "    float yOut = clamp(baseY + mix(yRaw - rawBaseY, yYuv - yuvBaseY, 0.25), 0.0, 1.0);\n" +
            "    float chromaRawW = mix(0.35, 0.85, hlMask);\n" +
            "    float cbOut = mix(cbYuv, cbRaw, chromaRawW);\n" +
            "    float crOut = mix(crYuv, crRaw, chromaRawW);\n" +
            "    return clamp(vec3(\n" +
            "        yOut + 1.402 * crOut,\n" +
            "        yOut - 0.344136 * cbOut - 0.714136 * crOut,\n" +
            "        yOut + 1.772 * cbOut), 0.0, 1.0);\n" +
            "}\n" +
            "vec3 applyMasterSoft(vec3 c) {\n" +
            "    vec3 lifted = c * 0.94 + vec3(0.025) * (1.0 - c);\n" +
            "    vec3 rolled = clamp((lifted * 1.16) / (1.0 + 0.16 * lifted * lifted), 0.0, 1.0);\n" +
            "    float luma = dot(rolled, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    vec3 sat = mix(vec3(luma), rolled, 0.92) * vec3(1.01, 1.0, 0.985);\n" +
            "    return clamp(mix(c, sat, uLutStrength), 0.0, 1.0);\n" +
            "}\n";

    private static final String FS_HYBRID_BLEND_NO_LUT =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "precision highp int;\n" +
            "uniform sampler2D uRawTex;\n" +
            "uniform sampler2D uYuvTex;\n" +
            "uniform ivec2 uBounds;\n" +
            "uniform int uTileY;\n" +
            "uniform int uColorMode;\n" +
            "uniform float uLutStrength;\n" +
            "uniform int uPackBgra;\n" +
            "out vec4 fragColor;\n" +
            GLSL_HYBRID_CORE +
            "void main() {\n" +
            "    ivec2 p = ivec2(int(gl_FragCoord.x), uTileY + int(gl_FragCoord.y));\n" +
            "    vec3 rgb = hybridBlendPixel(p);\n" +
            "    if (uColorMode == 1) rgb = applyMasterSoft(rgb);\n" +
            "    fragColor = (uPackBgra == 1) ? vec4(rgb.b, rgb.g, rgb.r, 1.0) : vec4(rgb, 1.0);\n" +
            "}\n";

    private static final String FS_HYBRID_BLEND_LUT =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "precision highp int;\n" +
            "precision mediump sampler3D;\n" +
            "uniform sampler2D uRawTex;\n" +
            "uniform sampler2D uYuvTex;\n" +
            "uniform sampler3D uLutTex;\n" +
            "uniform ivec2 uBounds;\n" +
            "uniform int uTileY;\n" +
            "uniform int uColorMode;\n" +
            "uniform float uLutSize;\n" +
            "uniform float uLutStrength;\n" +
            "uniform int uPackBgra;\n" +
            "out vec4 fragColor;\n" +
            GLSL_HYBRID_CORE +
            "void main() {\n" +
            "    ivec2 p = ivec2(int(gl_FragCoord.x), uTileY + int(gl_FragCoord.y));\n" +
            "    vec3 rgb = hybridBlendPixel(p);\n" +
            "    if (uColorMode == 1) {\n" +
            "        rgb = applyMasterSoft(rgb);\n" +
            "    } else if (uColorMode == 2 && uLutSize > 1.5) {\n" +
            "        vec3 coord = (rgb * (uLutSize - 1.0) + 0.5) / uLutSize;\n" +
            "        rgb = clamp(mix(rgb, texture(uLutTex, coord).rgb, uLutStrength), 0.0, 1.0);\n" +
            "    }\n" +
            "    fragColor = (uPackBgra == 1) ? vec4(rgb.b, rgb.g, rgb.r, 1.0) : vec4(rgb, 1.0);\n" +
            "}\n";

    private GpuYuvProcessor() {}

    static String getYuvAlignShaderSource() {
        return CS_YUV_ALIGN_LOCAL;
    }

    static String getYuvFreqMergeShaderSource() {
        return CS_YUV_MERGE_Y;
    }

    static String getYuvDevelopShaderSource(boolean hasLut) {
        return hasLut ? FS_YUV_DEVELOP_LUT : FS_YUV_DEVELOP_NO_LUT;
    }

    static String getYuvMergeUvShaderSource() {
        return CS_YUV_MERGE_UV;
    }

    static String getHybridBlendShaderSource(boolean hasLut) {
        return hasLut ? FS_HYBRID_BLEND_LUT : FS_HYBRID_BLEND_NO_LUT;
    }

    static float[] computeYuvNoiseParams(int iso, boolean isIsz, int frameCount) {
        float clampedIso = Math.max(100, iso);
        float iso1600Norm = (float) Math.max(0.0, Math.min(1.0,
                Math.log(clampedIso / 100.0) / Math.log(16.0)));
        float ultraIsoNorm = (float) Math.max(0.0, Math.min(1.0,
                Math.log(clampedIso / 100.0) / Math.log(160.0)));
        float highIsoRatio = Math.max(1.0f, clampedIso / 1600.0f);
        float highIsoScale = 1.0f + 0.55f * (float) Math.pow(highIsoRatio - 1.0f, 0.85);
        float iszYFactor = isIsz ? 2.35f : 1.0f;
        float iszUvFactor = isIsz ? 1.65f : 1.0f;

        // Temporal Cauchy threshold only (zero 8x8 DCT spatial AC shrinkage!)
        float yNoiseVar = (0.00022f + 0.0012f * iso1600Norm) * highIsoScale * iszYFactor;
        float uvNoiseTerm = (0.00045f + 0.0018f * iso1600Norm)
                * (1.0f + 0.35f * (highIsoScale - 1.0f)) * iszUvFactor;

        // Non-ISZ preserves 100% native ISP chroma sharpness <= ISO 800;
        // ISZ activates gentle bilateral chroma cleanup from base ISO to match OEM chromatic noise floor.
        float highChromaT = (float) Math.max(0.0, Math.min(1.0,
                Math.log(Math.max(800.0, clampedIso) / 800.0) / Math.log(20.0)));
        float chromaCap = frameCount >= 3 ? (isIsz ? 0.88f : 0.52f) : 0.78f;
        float iszBaseChroma = isIsz ? (0.48f + 0.24f * iso1600Norm) : 0.0f;
        float chromaStrength = Math.max(
                Math.min(0.92f, highChromaT * chromaCap),
                Math.min(chromaCap, iszBaseChroma));

        // CAS local-extrema clamped micro-detail + stronger step-edge dehalo & 5x5 flat grain smoothing on ISZ
        float sharpenBase = isIsz ? 0.052f : 0.075f;
        float sharpenAmount = sharpenBase * (1.0f - 0.80f * ultraIsoNorm);
        float sharpenGate = (0.010f + 0.022f * ultraIsoNorm) * (isIsz ? 1.55f : 1.0f);
        float flatCleanStrength = isIsz ? (0.56f + 0.24f * iso1600Norm) : 0.0f;
        float flatSpanThresh = 0.022f + 0.018f * iso1600Norm;
        float dehaloStrength = isIsz ? 0.85f : 0.0f;
        return new float[]{
                yNoiseVar, uvNoiseTerm, chromaStrength, sharpenAmount, sharpenGate,
                flatCleanStrength, flatSpanThresh, dehaloStrength
        };
    }

    private static void smoothShiftFieldMedian3x3Float(float[] rawShifts, float[] dstSmoothed, int dstOffset) {
        final int gx = GRID_X;
        final int gy = GRID_Y;
        float[] wx = new float[9];
        float[] wy = new float[9];
        for (int ty = 0; ty < gy; ty++) {
            for (int tx = 0; tx < gx; tx++) {
                int cnt = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int sy = Math.max(0, Math.min(gy - 1, ty + dy));
                    for (int dx = -1; dx <= 1; dx++) {
                        int sx = Math.max(0, Math.min(gx - 1, tx + dx));
                        int idx = (sy * gx + sx) * 2;
                        wx[cnt] = rawShifts[idx];
                        wy[cnt] = rawShifts[idx + 1];
                        cnt++;
                    }
                }
                java.util.Arrays.sort(wx, 0, cnt);
                java.util.Arrays.sort(wy, 0, cnt);
                int outIdx = dstOffset + (ty * gx + tx) * 2;
                dstSmoothed[outIdx] = wx[cnt / 2];
                dstSmoothed[outIdx + 1] = wy[cnt / 2];
            }
        }
    }

    public static Bitmap mergeAndDevelopYuvGpu(
            List<YuvProcessor.YuvFrameSnapshot> snapshots,
            RawProcessor.RawTimingStats timingStats,
            float expLiftEv,
            int iso,
            int rotateDeg,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength,
            long preferredRefTimestampNs) {
        return mergeAndDevelopYuvGpu(
                snapshots, timingStats, expLiftEv, iso, rotateDeg,
                colorProfile, activeLut, lutStrength, preferredRefTimestampNs, false, false);
    }

    public static Bitmap mergeAndDevelopYuvGpu(
            List<YuvProcessor.YuvFrameSnapshot> snapshots,
            RawProcessor.RawTimingStats timingStats,
            float expLiftEv,
            int iso,
            int rotateDeg,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength,
            long preferredRefTimestampNs,
            boolean isIsz) {
        return mergeAndDevelopYuvGpu(
                snapshots, timingStats, expLiftEv, iso, rotateDeg,
                colorProfile, activeLut, lutStrength, preferredRefTimestampNs, isIsz, false);
    }

    public static Bitmap mergeAndDevelopYuvGpu(
            List<YuvProcessor.YuvFrameSnapshot> snapshots,
            RawProcessor.RawTimingStats timingStats,
            float expLiftEv,
            int iso,
            int rotateDeg,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength,
            long preferredRefTimestampNs,
            boolean isIsz,
            boolean superRes25Mp) {
        if (snapshots == null || snapshots.isEmpty()) {
            return null;
        }
        synchronized (GpuPhotoProcessor.GPU_LOCK) {
            return mergeAndDevelopYuvGpuLocked(
                    snapshots, timingStats, expLiftEv, iso, rotateDeg,
                    colorProfile, activeLut, lutStrength, preferredRefTimestampNs, isIsz, superRes25Mp);
        }
    }

    private static Bitmap mergeAndDevelopYuvGpuLocked(
            List<YuvProcessor.YuvFrameSnapshot> snapshots,
            RawProcessor.RawTimingStats timingStats,
            float expLiftEv,
            int iso,
            int rotateDeg,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength,
            long preferredRefTimestampNs,
            boolean isIsz,
            boolean superRes25Mp) {
        int nFrames = snapshots.size();
        int w = snapshots.get(0).width;
        int h = snapshots.get(0).height;
        int uvW = Math.max(1, w / 2);
        int uvH = Math.max(1, h / 2);
        boolean doDirectSr = superRes25Mp && nFrames >= 2 && Math.max(w, h) < 5000;
        int outSrcW = doDirectSr ? (Math.round(w * 1.41421356f) & ~1) : w;
        int outSrcH = doDirectSr ? (Math.round(h * 1.41421356f) & ~1) : h;
        int outUvW = Math.max(1, outSrcW / 2);
        int outUvH = Math.max(1, outSrcH / 2);

        int[] coarseAlign = YuvProcessor.estimateCoarseGlobalAlignment(snapshots, preferredRefTimestampNs);
        int refIdx = coarseAlign[0];

        int csAlignProg, csMergeYProg, csMergeUvProg;
        int devProg;
        int texYArray = 0, texUvArray = 0, texYOut = 0, texUvOut = 0, texLut = 0;
        int ssboAlignOut = 0, ssboSmoothedShifts = 0;
        Bitmap outBmp = null;

        try {
            if (!GpuPhotoProcessor.acquireGlSessionLocked()) {
                return null;
            }
            if (nFrames > 1 && !GpuPhotoProcessor.isEs31Locked()) {
                CameraController.lastDiagnosticNote = "GPU YUV multi-frame requires GLES 3.1, fallback CPU";
                return null;
            }
            if (GpuPhotoProcessor.glVersionLocked() < 3) {
                return null;
            }
            int maxTex = GpuPhotoProcessor.maxTextureSizeLocked();
            if (maxTex > 0 && (w > maxTex || h > maxTex)) {
                return null;
            }
            if (doDirectSr && maxTex > 0 && (outSrcW > maxTex || outSrcH > maxTex)) {
                doDirectSr = false;
                outSrcW = w;
                outSrcH = h;
                outUvW = uvW;
                outUvH = uvH;
            }

            while (GLES20.glGetError() != GLES20.GL_NO_ERROR) {}
            long tMergeStart = SystemClock.elapsedRealtime();

            if (nFrames == 1) {
                outSrcW = w;
                outSrcH = h;
                outUvW = uvW;
                outUvH = uvH;
                YuvProcessor.YuvFrameSnapshot ref = snapshots.get(0);
                texYOut = GpuRawProcessor.createImmutable2dTexture(w, h, GLES30.GL_R8, GLES20.GL_NEAREST);
                ByteBuffer yBuf = ByteBuffer.allocateDirect(w * h);
                yBuf.put(ref.yPlane, 0, Math.min(ref.yPlane.length, w * h)).position(0);
                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texYOut);
                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                        GLES30.GL_RED, GLES20.GL_UNSIGNED_BYTE, yBuf);

                texUvOut = GpuRawProcessor.createImmutable2dTexture(uvW, uvH, GLES30.GL_RG8, GLES20.GL_LINEAR);
                ByteBuffer uvBuf = ByteBuffer.allocateDirect(uvW * uvH * 2);
                uvBuf.put(ref.uvPlane, 0, Math.min(ref.uvPlane.length, uvW * uvH * 2)).position(0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texUvOut);
                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, uvW, uvH,
                        GLES30.GL_RG, GLES20.GL_UNSIGNED_BYTE, uvBuf);
            } else {
                texYOut = GpuRawProcessor.createImmutable2dTexture(outSrcW, outSrcH, GLES30.GL_R32F, GLES20.GL_NEAREST);
                texUvOut = GpuRawProcessor.createImmutable2dTexture(outUvW, outUvH, GLES30.GL_RGBA8, GLES20.GL_LINEAR);

                int[] arrTex = new int[2];
                GLES20.glGenTextures(2, arrTex, 0);
                texYArray = arrTex[0];
                texUvArray = arrTex[1];

                GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
                GLES20.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, texYArray);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLES30.glTexStorage3D(GLES30.GL_TEXTURE_2D_ARRAY, 1, GLES30.GL_R8, w, h, nFrames);

                ByteBuffer yUpload = ByteBuffer.allocateDirect(w * h);
                for (int k = 0; k < nFrames; k++) {
                    byte[] yb = snapshots.get(k).yPlane;
                    yUpload.clear();
                    yUpload.put(yb, 0, Math.min(yb.length, w * h)).position(0);
                    GLES30.glTexSubImage3D(GLES30.GL_TEXTURE_2D_ARRAY, 0, 0, 0, k, w, h, 1,
                            GLES30.GL_RED, GLES20.GL_UNSIGNED_BYTE, yUpload);
                }

                GLES20.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, texUvArray);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLES30.glTexStorage3D(GLES30.GL_TEXTURE_2D_ARRAY, 1, GLES30.GL_RG8, uvW, uvH, nFrames);

                ByteBuffer uvUpload = ByteBuffer.allocateDirect(uvW * uvH * 2);
                for (int k = 0; k < nFrames; k++) {
                    byte[] uvb = snapshots.get(k).uvPlane;
                    uvUpload.clear();
                    uvUpload.put(uvb, 0, Math.min(uvb.length, uvW * uvH * 2)).position(0);
                    GLES30.glTexSubImage3D(GLES30.GL_TEXTURE_2D_ARRAY, 0, 0, 0, k, uvW, uvH, 1,
                            GLES30.GL_RG, GLES20.GL_UNSIGNED_BYTE, uvUpload);
                }

                csAlignProg = GpuPhotoProcessor.getComputeProgramLocked(CS_YUV_ALIGN_LOCAL);
                csMergeYProg = GpuPhotoProcessor.getComputeProgramLocked(CS_YUV_MERGE_Y);
                csMergeUvProg = GpuPhotoProcessor.getComputeProgramLocked(CS_YUV_MERGE_UV);
                if (csAlignProg == 0 || csMergeYProg == 0 || csMergeUvProg == 0
                        || !GpuRawProcessor.checkGlOk("YUV compute compile/setup")) {
                    return null;
                }

                int numAlt = nFrames - 1;
                int tileCount = GRID_X * GRID_Y;
                int[] bufIds = new int[2];
                GLES20.glGenBuffers(2, bufIds, 0);
                ssboAlignOut = bufIds[0];
                ssboSmoothedShifts = bufIds[1];

                GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ssboAlignOut);
                GLES20.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, tileCount * 8, null, GLES30.GL_DYNAMIC_READ);

                float[] allSmoothed = new float[numAlt * tileCount * 2];
                float[] rawShiftTmp = new float[tileCount * 2];

                float[] expScale = new float[8];
                java.util.Arrays.fill(expScale, 1.0f);
                float[] frameWeight = new float[8];
                java.util.Arrays.fill(frameWeight, 1.0f);
                YuvProcessor.YuvFrameSnapshot refSnapYuv = snapshots.get(refIdx);
                double refProdYuv = (double) Math.max(1000L, refSnapYuv.exposureTimeNs) * Math.max(50, refSnapYuv.iso);
                double refSharpYuv = Math.max(1e-3, YuvProcessor.computeCenterSharpness(refSnapYuv));
                for (int f = 0; f < Math.min(8, nFrames); f++) {
                    YuvProcessor.YuvFrameSnapshot fk = snapshots.get(f);
                    if (refSnapYuv.exposureTimeNs > 0L && refSnapYuv.iso > 0 && fk.exposureTimeNs > 0L && fk.iso > 0) {
                        double pk = (double) fk.exposureTimeNs * fk.iso;
                        expScale[f] = (float) Math.max(0.25, Math.min(8.0, refProdYuv / pk));
                    }
                    if (f != refIdx && expScale[f] <= 1.35f) {
                        double sharpRatio = YuvProcessor.computeCenterSharpness(fk) / refSharpYuv;
                        frameWeight[f] = (float) Math.max(0.35, Math.min(1.0, sharpRatio * 1.10));
                    }
                }

                GLES20.glUseProgram(csAlignProg);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, texYArray);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csAlignProg, "uYArray"), 0);
                GLES20.glUniform2i(GLES20.glGetUniformLocation(csAlignProg, "uSize"), w, h);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csAlignProg, "uRefIdx"), refIdx);
                GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 2, ssboAlignOut);

                int locAlignAltScale = GLES20.glGetUniformLocation(csAlignProg, "uAltExpScale");
                int altSlot = 0;
                for (int k = 0; k < nFrames; k++) {
                    if (k == refIdx) continue;
                    float alignScale = (k < expScale.length && expScale[k] > 1.35f) ? Math.min(4.0f, expScale[k]) : 1.0f;
                    GLES20.glUniform1i(GLES20.glGetUniformLocation(csAlignProg, "uAltIdx"), k);
                    GLES20.glUniform2i(GLES20.glGetUniformLocation(csAlignProg, "uGlobalShift"),
                            coarseAlign[1 + k * 2], coarseAlign[1 + k * 2 + 1]);
                    GLES20.glUniform1f(locAlignAltScale, alignScale);
                    GLES31.glDispatchCompute(GRID_X, GRID_Y, 1);
                    GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT | GLES31.GL_SHADER_STORAGE_BARRIER_BIT);

                    GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ssboAlignOut);
                    ByteBuffer mapBuf = (ByteBuffer) GLES30.glMapBufferRange(
                            GLES31.GL_SHADER_STORAGE_BUFFER, 0, tileCount * 8, GLES30.GL_MAP_READ_BIT);
                    if (mapBuf == null) {
                        CameraController.lastDiagnosticNote = "GPU YUV glMapBufferRange null, fallback CPU";
                        return null;
                    }
                    mapBuf.order(ByteOrder.nativeOrder()).asFloatBuffer().get(rawShiftTmp);
                    GLES30.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER);

                    smoothShiftFieldMedian3x3Float(rawShiftTmp, allSmoothed, altSlot * tileCount * 2);
                    altSlot++;
                }

                ByteBuffer shiftUpload = ByteBuffer.allocateDirect(allSmoothed.length * 4).order(ByteOrder.nativeOrder());
                shiftUpload.asFloatBuffer().put(allSmoothed);
                shiftUpload.position(0);
                GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ssboSmoothedShifts);
                GLES20.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, allSmoothed.length * 4, shiftUpload, GLES20.GL_STATIC_DRAW);

                float[] noiseParams = computeYuvNoiseParams(iso, isIsz, nFrames);
                float yNoiseVar = noiseParams[0];
                float uvNoiseTerm = noiseParams[1];

                // Single-pass 5-tap patch-verified temporal Cauchy Y merge -> writeonly GL_R32F image2D
                GLES20.glUseProgram(csMergeYProg);
                GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 2, ssboSmoothedShifts);
                GLES31.glBindImageTexture(0, texYOut, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_R32F);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, texYArray);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csMergeYProg, "uYArray"), 0);
                GLES20.glUniform2i(GLES20.glGetUniformLocation(csMergeYProg, "uSize"), w, h);
                GLES20.glUniform2i(GLES20.glGetUniformLocation(csMergeYProg, "uOutSize"), outSrcW, outSrcH);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csMergeYProg, "uNumFrames"), nFrames);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csMergeYProg, "uRefIdx"), refIdx);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(csMergeYProg, "uNoiseVar"), yNoiseVar);
                GLES20.glUniform1fv(GLES20.glGetUniformLocation(csMergeYProg, "uExpScale"), 8, expScale, 0);
                GLES20.glUniform1fv(GLES20.glGetUniformLocation(csMergeYProg, "uFrameWeight"), 8, frameWeight, 0);
                GLES31.glDispatchCompute((outSrcW + 15) / 16, (outSrcH + 15) / 16, 1);
                GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT | GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);

                // Merge UV -> writeonly GL_RGBA8 image2D
                GLES20.glUseProgram(csMergeUvProg);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, texUvArray);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csMergeUvProg, "uUvArray"), 0);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texYOut);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csMergeUvProg, "uYOutTex"), 1);
                GLES31.glBindImageTexture(0, texUvOut, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA8);
                GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 2, ssboSmoothedShifts);
                GLES20.glUniform2i(GLES20.glGetUniformLocation(csMergeUvProg, "uInUvSize"), uvW, uvH);
                GLES20.glUniform2i(GLES20.glGetUniformLocation(csMergeUvProg, "uUvSize"), outUvW, outUvH);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csMergeUvProg, "uNumFrames"), nFrames);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(csMergeUvProg, "uRefIdx"), refIdx);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(csMergeUvProg, "uChromaNoiseTerm"), uvNoiseTerm);
                GLES20.glUniform1fv(GLES20.glGetUniformLocation(csMergeUvProg, "uExpScale"), 8, expScale, 0);
                GLES20.glUniform1fv(GLES20.glGetUniformLocation(csMergeUvProg, "uFrameWeight"), 8, frameWeight, 0);
                GLES31.glDispatchCompute((outUvW + 15) / 16, (outUvH + 15) / 16, 1);
                GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT | GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);

                // Release stack textures + SSBOs before fragment pass
                GLES20.glDeleteTextures(2, new int[]{texYArray, texUvArray}, 0);
                texYArray = 0;
                texUvArray = 0;
                GLES20.glDeleteBuffers(2, new int[]{ssboAlignOut, ssboSmoothedShifts}, 0);
                ssboAlignOut = 0;
                ssboSmoothedShifts = 0;
            }

            GLES20.glFinish();
            if (!GpuRawProcessor.checkGlOk("YUV compute merge")) return null;
            long tMergeEnd = SystemClock.elapsedRealtime();
            if (timingStats != null) {
                timingStats.mergeMs = tMergeEnd - tMergeStart;
                timingStats.usedGpuCompute = true;
            }

            long tDevStart = tMergeEnd;
            boolean useLutShader = false;
            int lSize = 0;
            if (colorProfile == StabParams.COLOR_CUSTOM_LUT && activeLut != null) {
                texLut = GpuRawProcessor.uploadLut3d(activeLut, GLES20.GL_TEXTURE2);
                useLutShader = (texLut != 0);
                lSize = activeLut.size;
            }

            devProg = GpuPhotoProcessor.getRenderProgramLocked(
                    GpuRawProcessor.VS_ES3,
                    getYuvDevelopShaderSource(useLutShader));
            if (devProg == 0 || !GpuRawProcessor.checkGlOk("YUV develop shader compile")) {
                return null;
            }

            outBmp = runSinglePassYuvDevelopLocked(
                    devProg, texYOut, texUvOut, texLut, useLutShader, lSize,
                    outSrcW, outSrcH, outUvW, outUvH, expLiftEv, iso, rotateDeg, colorProfile, lutStrength, nFrames, isIsz);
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
            Log.w(TAG, "mergeAndDevelopYuvGpu failed, fallback to CPU", t);
            CameraController.lastDiagnosticNote = "GPU YUV exception: " + t.getMessage();
            if (outBmp != null) {
                outBmp.recycle();
                outBmp = null;
            }
            GpuPhotoProcessor.invalidateGlSessionLocked();
            return null;
        } finally {
            if (texYArray != 0) GLES20.glDeleteTextures(1, new int[]{texYArray}, 0);
            if (texUvArray != 0) GLES20.glDeleteTextures(1, new int[]{texUvArray}, 0);
            if (texYOut != 0) GLES20.glDeleteTextures(1, new int[]{texYOut}, 0);
            if (texUvOut != 0) GLES20.glDeleteTextures(1, new int[]{texUvOut}, 0);
            if (texLut != 0) GLES20.glDeleteTextures(1, new int[]{texLut}, 0);
            if (ssboAlignOut != 0) GLES20.glDeleteBuffers(1, new int[]{ssboAlignOut}, 0);
            if (ssboSmoothedShifts != 0) GLES20.glDeleteBuffers(1, new int[]{ssboSmoothedShifts}, 0);
            GpuPhotoProcessor.endGlSessionLocked();
        }
    }

    private static Bitmap runSinglePassYuvDevelopLocked(
            int devProg,
            int texY,
            int texUv,
            int texLut,
            boolean useLutShader,
            int lutSize,
            int srcW,
            int srcH,
            int uvW,
            int uvH,
            float expLiftEv,
            int iso,
            int rotateDeg,
            int colorProfile,
            float lutStrength,
            int effectiveFramesHint,
            boolean isIsz) {
        int normRot = ((rotateDeg % 360) + 360) % 360;
        boolean swapDims = (normRot == 90 || normRot == 270);
        int outW = swapDims ? srcH : srcW;
        int outH = swapDims ? srcW : srcH;
        int tileH = Math.min(512, outH);

        int fbo = 0, texFbo = 0;
        Bitmap outBmp = null;
        try {
            int[] fboIds = new int[1];
            int[] texIds = new int[1];
            GLES20.glGenFramebuffers(1, fboIds, 0);
            GLES20.glGenTextures(1, texIds, 0);
            fbo = fboIds[0];
            texFbo = texIds[0];

            GLES20.glActiveTexture(GLES20.GL_TEXTURE3);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texFbo);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, outW, tileH, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, texFbo, 0);
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                return null;
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);

            FloatBuffer posBuf = ByteBuffer.allocateDirect(GpuRawProcessor.QUAD_POS.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            posBuf.put(GpuRawProcessor.QUAD_POS).position(0);
            FloatBuffer texBuf = ByteBuffer.allocateDirect(8 * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();

            ByteBuffer fullRgba = ByteBuffer.allocateDirect(outW * outH * 4);
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4);

            float[] np2 = computeYuvNoiseParams(iso, isIsz, effectiveFramesHint);
            float chromaStrength = np2[2];
            float sharpenAmount = np2[3];
            float sharpenGate = np2[4];
            float flatCleanStrength = np2[5];
            float flatSpanThresh = np2[6];
            float dehaloStrength = np2[7];
            boolean littleEndian = (ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN);

            GLES20.glUseProgram(devProg);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(devProg, "uYTex"), 0);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(devProg, "uUvTex"), 1);
            GLES20.glUniform2i(GLES20.glGetUniformLocation(devProg, "uYBounds"), srcW - 1, srcH - 1);
            GLES20.glUniform2i(GLES20.glGetUniformLocation(devProg, "uUvSize"), uvW, uvH);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(devProg, "uExpLift"),
                    (expLiftEv > 0.01f) ? (float) Math.pow(2.0, expLiftEv) : 1.0f);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(devProg, "uChromaStrength"), chromaStrength);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(devProg, "uSharpenAmount"), sharpenAmount);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(devProg, "uSharpenNoiseGate"), sharpenGate);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(devProg, "uFlatCleanStrength"), flatCleanStrength);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(devProg, "uFlatSpanThresh"), flatSpanThresh);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(devProg, "uDehaloStrength"), dehaloStrength);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(devProg, "uColorMode"), colorProfile);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(devProg, "uLutStrength"), lutStrength);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(devProg, "uPackBgra"), 0);
            if (useLutShader) {
                GLES20.glUniform1i(GLES20.glGetUniformLocation(devProg, "uLutTex"), 2);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(devProg, "uLutSize"), lutSize);
            }

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texY);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texUv);
            if (useLutShader) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
                GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, texLut);
            }

            int aPos = GLES20.glGetAttribLocation(devProg, "aPosition");
            int aTex = GLES20.glGetAttribLocation(devProg, "aTexCoord");

            float[] tc = new float[8];
            float[] uvTmp = new float[2];

            for (int tileY = 0; tileY < outH; tileY += tileH) {
                int stripH = Math.min(tileH, outH - tileY);
                float t0 = tileY / (float) outH;
                float t1 = (tileY + stripH) / (float) outH;

                GpuPhotoProcessor.mapOutputUvToSensorUv(0f, t0, 0f, 1f, 0f, 1f, normRot, uvTmp);
                tc[0] = uvTmp[0]; tc[1] = uvTmp[1];
                GpuPhotoProcessor.mapOutputUvToSensorUv(1f, t0, 0f, 1f, 0f, 1f, normRot, uvTmp);
                tc[2] = uvTmp[0]; tc[3] = uvTmp[1];
                GpuPhotoProcessor.mapOutputUvToSensorUv(0f, t1, 0f, 1f, 0f, 1f, normRot, uvTmp);
                tc[4] = uvTmp[0]; tc[5] = uvTmp[1];
                GpuPhotoProcessor.mapOutputUvToSensorUv(1f, t1, 0f, 1f, 0f, 1f, normRot, uvTmp);
                tc[6] = uvTmp[0]; tc[7] = uvTmp[1];
                texBuf.clear();
                texBuf.put(tc).position(0);

                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
                GLES20.glViewport(0, 0, outW, stripH);
                if (aPos >= 0) {
                    GLES20.glEnableVertexAttribArray(aPos);
                    GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, posBuf);
                }
                if (aTex >= 0) {
                    GLES20.glEnableVertexAttribArray(aTex);
                    GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texBuf);
                }
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                if (aPos >= 0) GLES20.glDisableVertexAttribArray(aPos);
                if (aTex >= 0) GLES20.glDisableVertexAttribArray(aTex);

                ByteBuffer stripSlice = GpuPhotoProcessor.sliceStripBuffer(fullRgba, outW, tileY, stripH);
                GLES20.glReadPixels(0, 0, outW, stripH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, stripSlice);

                int err = GLES20.glGetError();
                if (err != GLES20.GL_NO_ERROR) {
                    CameraController.lastDiagnosticNote = "GPU YUV develop error 0x" + Integer.toHexString(err);
                    return null;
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
            if (fbo != 0) GLES20.glDeleteFramebuffers(1, new int[]{fbo}, 0);
            if (texFbo != 0) GLES20.glDeleteTextures(1, new int[]{texFbo}, 0);
            if (outBmp != null) outBmp.recycle();
        }
    }

    /**
     * Tiled GPU multi-band fusion of already-developed native-color RAW and YUV Bitmaps,
     * applying MasterSoft / 3D LUT once on the fused result.
     */
    public static Bitmap blendRawAndYuvGpu(
            Bitmap rawBmp,
            Bitmap yuvBmp,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength) {
        if (rawBmp == null || yuvBmp == null) return null;
        int w = rawBmp.getWidth();
        int h = rawBmp.getHeight();
        if (w <= 0 || h <= 0 || w != yuvBmp.getWidth() || h != yuvBmp.getHeight()) return null;
        synchronized (GpuPhotoProcessor.GPU_LOCK) {
            return blendRawAndYuvGpuLocked(rawBmp, yuvBmp, w, h, colorProfile, activeLut, lutStrength);
        }
    }

    private static Bitmap blendRawAndYuvGpuLocked(
            Bitmap rawBmp,
            Bitmap yuvBmp,
            int w,
            int h,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength) {
        int prog, texRaw = 0, texYuv = 0, texLut = 0, fbo = 0, texOut = 0;
        Bitmap outBmp = null;
        try {
            if (!GpuPhotoProcessor.acquireGlSessionLocked()) return null;
            if (GpuPhotoProcessor.glVersionLocked() < 3) return null;

            int[] texIds = new int[3];
            GLES20.glGenTextures(3, texIds, 0);
            texRaw = texIds[0];
            texYuv = texIds[1];
            texOut = texIds[2];

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texRaw);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, rawBmp, 0);

            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texYuv);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, yuvBmp, 0);

            boolean useLutShader = false;
            int lSize = 0;
            if (colorProfile == StabParams.COLOR_CUSTOM_LUT && activeLut != null) {
                texLut = GpuRawProcessor.uploadLut3d(activeLut, GLES20.GL_TEXTURE2);
                useLutShader = (texLut != 0);
                lSize = activeLut.size;
            }

            prog = GpuPhotoProcessor.getRenderProgramLocked(
                    GpuRawProcessor.VS_PASS2_ES3,
                    getHybridBlendShaderSource(useLutShader));
            if (prog == 0 || !GpuRawProcessor.checkGlOk("Hybrid blend setup")) return null;

            int tileH = Math.min(512, h);
            int[] fboArr = new int[1];
            GLES20.glGenFramebuffers(1, fboArr, 0);
            fbo = fboArr[0];
            GLES20.glActiveTexture(GLES20.GL_TEXTURE3);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texOut);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, tileH, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, texOut, 0);
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                return null;
            }

            FloatBuffer posBuf = ByteBuffer.allocateDirect(GpuRawProcessor.QUAD_POS.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            posBuf.put(GpuRawProcessor.QUAD_POS).position(0);

            ByteBuffer fullRgba = ByteBuffer.allocateDirect(w * h * 4);
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4);

            GLES20.glUseProgram(prog);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uRawTex"), 0);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uYuvTex"), 1);
            GLES20.glUniform2i(GLES20.glGetUniformLocation(prog, "uBounds"), w - 1, h - 1);
            int locTileY = GLES20.glGetUniformLocation(prog, "uTileY");
            GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uColorMode"), colorProfile);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uLutStrength"), lutStrength);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uPackBgra"), 0);
            if (useLutShader) {
                GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uLutTex"), 2);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uLutSize"), lSize);
            }

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texRaw);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texYuv);
            if (useLutShader) {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
                GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, texLut);
            }

            int aPos = GLES20.glGetAttribLocation(prog, "aPosition");
            for (int tileY = 0; tileY < h; tileY += tileH) {
                int stripH = Math.min(tileH, h - tileY);
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
                GLES20.glViewport(0, 0, w, stripH);
                GLES20.glUniform1i(locTileY, tileY);
                if (aPos >= 0) {
                    GLES20.glEnableVertexAttribArray(aPos);
                    GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, posBuf);
                }
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
                if (aPos >= 0) GLES20.glDisableVertexAttribArray(aPos);

                ByteBuffer stripSlice = GpuPhotoProcessor.sliceStripBuffer(fullRgba, w, tileY, stripH);
                GLES20.glReadPixels(0, 0, w, stripH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, stripSlice);
                if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
                    return null;
                }
            }

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            fullRgba.limit(w * h * 4);
            fullRgba.position(0);
            outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            outBmp.copyPixelsFromBuffer(fullRgba);
            Bitmap res = outBmp;
            outBmp = null;
            return res;
        } catch (Throwable t) {
            Log.w(TAG, "blendRawAndYuvGpu failed, fallback to CPU", t);
            if (outBmp != null) {
                outBmp.recycle();
                outBmp = null;
            }
            GpuPhotoProcessor.invalidateGlSessionLocked();
            return null;
        } finally {
            if (fbo != 0) GLES20.glDeleteFramebuffers(1, new int[]{fbo}, 0);
            if (texOut != 0) GLES20.glDeleteTextures(1, new int[]{texOut}, 0);
            if (texRaw != 0) GLES20.glDeleteTextures(1, new int[]{texRaw}, 0);
            if (texYuv != 0) GLES20.glDeleteTextures(1, new int[]{texYuv}, 0);
            if (texLut != 0) GLES20.glDeleteTextures(1, new int[]{texLut}, 0);
            GpuPhotoProcessor.endGlSessionLocked();
        }
    }
}

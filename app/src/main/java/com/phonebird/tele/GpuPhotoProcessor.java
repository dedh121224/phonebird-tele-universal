package com.phonebird.tele;

import android.graphics.Bitmap;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLUtils;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

public final class GpuPhotoProcessor {
    private static final String TAG = "GpuPhotoProcessor";
    static final Object GPU_LOCK = new Object();

    private static EglCore sEglCore;
    private static EglSurfaceBase sPbuffer;
    private static int sGlMajor;
    private static int sGlMinor;
    private static int sMaxTextureSize;
    private static final Map<String, Integer> sComputeProgs = new HashMap<>();
    private static final Map<String, Integer> sRenderProgs = new HashMap<>();

    private GpuPhotoProcessor() {}

    static boolean acquireGlSessionLocked() {
        if (sEglCore != null && sPbuffer != null) {
            try {
                sPbuffer.makeCurrent();
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "Cached EGL makeCurrent failed, recreating", t);
                invalidateGlSessionLocked();
            }
        }
        try {
            sEglCore = new EglCore(null, EglCore.FLAG_TRY_GLES3 | EglCore.FLAG_PBUFFER);
            sPbuffer = new EglSurfaceBase(sEglCore);
            sPbuffer.createOffscreenSurface(16, 16);
            sPbuffer.makeCurrent();

            int[] glVer = new int[2];
            GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, glVer, 0);
            GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, glVer, 1);
            sGlMajor = glVer[0];
            sGlMinor = glVer[1];

            int[] maxTex = new int[1];
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0);
            sMaxTextureSize = maxTex[0];
            sComputeProgs.clear();
            sRenderProgs.clear();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "acquireGlSessionLocked failed", t);
            invalidateGlSessionLocked();
            return false;
        }
    }

    static void endGlSessionLocked() {
        if (sEglCore == null) return;
        try {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glUseProgram(0);
            sEglCore.makeNothingCurrent();
        } catch (Throwable ignored) {
        }
    }

    static void invalidateGlSessionLocked() {
        if (sEglCore != null && sPbuffer != null) {
            try {
                sPbuffer.makeCurrent();
                for (Integer p : sComputeProgs.values()) {
                    if (p != null && p > 0) GLES20.glDeleteProgram(p);
                }
                for (Integer p : sRenderProgs.values()) {
                    if (p != null && p > 0) GLES20.glDeleteProgram(p);
                }
            } catch (Throwable ignored) {
            }
        }
        sComputeProgs.clear();
        sRenderProgs.clear();
        if (sPbuffer != null) {
            try { sPbuffer.releaseEglSurface(); } catch (Throwable ignored) {}
            sPbuffer = null;
        }
        if (sEglCore != null) {
            try { sEglCore.release(); } catch (Throwable ignored) {}
            sEglCore = null;
        }
        sGlMajor = 0;
        sGlMinor = 0;
        sMaxTextureSize = 0;
    }

    public static void releaseGlSession() {
        synchronized (GPU_LOCK) {
            invalidateGlSessionLocked();
        }
    }

    public static void prewarmShaders() {
        synchronized (GPU_LOCK) {
            if (!acquireGlSessionLocked()) return;
            try {
                if (sEglCore.getGlVersion() >= 3) {
                    getRenderProgramLocked(GpuRawProcessor.VS_ES3, GpuYuvProcessor.getYuvDevelopShaderSource(false));
                    getRenderProgramLocked(GpuRawProcessor.VS_ES3, GpuRawProcessor.getStage1QuadShaderSource());
                    getRenderProgramLocked(GpuRawProcessor.VS_PASS2_ES3, GpuRawProcessor.selectFinishFragmentShader(false));
                    getRenderProgramLocked(GpuRawProcessor.VS_ES3, FS_PHOTO_GRADE_NO_LUT);
                }
                if (isEs31Locked()) {
                    getComputeProgramLocked(GpuYuvProcessor.getYuvAlignShaderSource());
                    getComputeProgramLocked(GpuYuvProcessor.getYuvFreqMergeShaderSource());
                    getComputeProgramLocked(GpuYuvProcessor.getYuvMergeUvShaderSource());
                    getComputeProgramLocked(GpuRawProcessor.getUnpackSingleShaderSource());
                    getComputeProgramLocked(GpuRawProcessor.getAlignShaderSource());
                    getComputeProgramLocked(GpuRawProcessor.getClearAccumShaderSource());
                    getComputeProgramLocked(GpuRawProcessor.getComputeMergeShaderSource());
                    getComputeProgramLocked(GpuRawProcessor.getNormalizeAccumShaderSource());
                }
            } catch (Throwable t) {
                Log.w(TAG, "prewarmShaders error", t);
            } finally {
                endGlSessionLocked();
            }
        }
    }

    static boolean isEs31Locked() {
        return (sGlMajor > 3) || (sGlMajor == 3 && sGlMinor >= 1);
    }

    static int glMajorLocked() { return sGlMajor; }
    static int glMinorLocked() { return sGlMinor; }
    static int glVersionLocked() { return sEglCore != null ? sEglCore.getGlVersion() : 0; }
    static int maxTextureSizeLocked() { return sMaxTextureSize; }

    static int getComputeProgramLocked(String csSrc) {
        Integer cached = sComputeProgs.get(csSrc);
        if (cached != null && cached > 0 && GLES20.glIsProgram(cached)) {
            return cached;
        }
        int prog = GpuRawProcessor.compileComputeProgram(csSrc);
        if (prog > 0) {
            sComputeProgs.put(csSrc, prog);
        }
        return prog;
    }

    static int getRenderProgramLocked(String vsSrc, String fsSrc) {
        String key = vsSrc.length() + ":" + vsSrc.hashCode() + "|" + fsSrc.length() + ":" + fsSrc;
        Integer cached = sRenderProgs.get(key);
        if (cached != null && cached > 0 && GLES20.glIsProgram(cached)) {
            return cached;
        }
        int prog = GpuRawProcessor.compileProgram(vsSrc, fsSrc);
        if (prog > 0) {
            sRenderProgs.put(key, prog);
        }
        return prog;
    }

    static ByteBuffer sliceStripBuffer(ByteBuffer fullRgba, int outW, int tileY, int stripH) {
        int byteOff = tileY * outW * 4;
        int byteLen = stripH * outW * 4;
        fullRgba.limit(byteOff + byteLen);
        fullRgba.position(byteOff);
        return fullRgba.slice();
    }

    static void mapOutputUvToSensorUv(
            float s, float t,
            float u0, float u1,
            float v0, float v1,
            int rotDeg,
            float[] outUv) {
        int r = ((rotDeg % 360) + 360) % 360;
        float du = u1 - u0;
        float dv = v1 - v0;
        switch (r) {
            case 90:
                outUv[0] = u0 + t * du;
                outUv[1] = v1 - s * dv;
                break;
            case 180:
                outUv[0] = u1 - s * du;
                outUv[1] = v1 - t * dv;
                break;
            case 270:
                outUv[0] = u1 - t * du;
                outUv[1] = v0 + s * dv;
                break;
            case 0:
            default:
                outUv[0] = u0 + s * du;
                outUv[1] = v0 + t * dv;
                break;
        }
    }

    private static final String FS_CATMULL_ROM_UPSCALE =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "in vec2 vTexCoord;\n" +
            "uniform sampler2D uSrcTex;\n" +
            "uniform ivec2 uSrcSize;\n" +
            "out vec4 fragColor;\n" +
            "float crWeight(float x) {\n" +
            "    float ax = abs(x);\n" +
            "    if (ax <= 1.0) return 1.5 * ax * ax * ax - 2.5 * ax * ax + 1.0;\n" +
            "    if (ax < 2.0) return -0.5 * ax * ax * ax + 2.5 * ax * ax - 4.0 * ax + 2.0;\n" +
            "    return 0.0;\n" +
            "}\n" +
            "void main() {\n" +
            "    vec2 srcSz = vec2(uSrcSize);\n" +
            "    ivec2 maxP = uSrcSize - ivec2(1);\n" +
            "    vec2 p = clamp(vTexCoord, vec2(0.0), vec2(1.0)) * srcSz - 0.5;\n" +
            "    ivec2 ip = ivec2(floor(p));\n" +
            "    vec2 f = p - vec2(ip);\n" +
            "    vec3 sum = vec3(0.0);\n" +
            "    float wSum = 0.0;\n" +
            "    vec3 nMin = vec3(1.0);\n" +
            "    vec3 nMax = vec3(0.0);\n" +
            "    for (int dy = -1; dy <= 2; dy++) {\n" +
            "        float wy = crWeight(float(dy) - f.y);\n" +
            "        int sy = clamp(ip.y + dy, 0, maxP.y);\n" +
            "        for (int dx = -1; dx <= 2; dx++) {\n" +
            "            float wx = crWeight(float(dx) - f.x);\n" +
            "            float w = wx * wy;\n" +
            "            int sx = clamp(ip.x + dx, 0, maxP.x);\n" +
            "            vec3 c = texelFetch(uSrcTex, ivec2(sx, sy), 0).rgb;\n" +
            "            if (dx >= 0 && dx <= 1 && dy >= 0 && dy <= 1) {\n" +
            "                nMin = min(nMin, c);\n" +
            "                nMax = max(nMax, c);\n" +
            "            }\n" +
            "            sum += c * w;\n" +
            "            wSum += w;\n" +
            "        }\n" +
            "    }\n" +
            "    vec3 res = (wSum > 1e-4) ? (sum / wSum) : texelFetch(uSrcTex, clamp(ip, ivec2(0), maxP), 0).rgb;\n" +
            "    res = clamp(res, nMin - vec3(0.025), nMax + vec3(0.025));\n" +
            "    fragColor = vec4(clamp(res, 0.0, 1.0), 1.0);\n" +
            "}\n";

    /**
     * High-quality 16-tap Catmull-Rom GPU bicubic upscaler with local overshoot clamping.
     * Falls back to null if GLES 3.0 session or texture limits are unavailable.
     */
    public static Bitmap upscaleBitmapCatmullRomGpu(Bitmap srcBmp, int dstW, int dstH) {
        if (srcBmp == null || dstW <= 0 || dstH <= 0) return null;
        int srcW = srcBmp.getWidth();
        int srcH = srcBmp.getHeight();
        if (srcW <= 0 || srcH <= 0) return null;

        synchronized (GPU_LOCK) {
            int texSrc = 0, fbo = 0, texFbo = 0;
            Bitmap outBmp = null;
            try {
                if (!acquireGlSessionLocked() || glVersionLocked() < 3) {
                    return null;
                }
                int maxTex = maxTextureSizeLocked();
                if (maxTex > 0 && (dstW > maxTex || srcW > maxTex || srcH > maxTex)) {
                    return null;
                }
                while (GLES20.glGetError() != GLES20.GL_NO_ERROR) {}

                int prog = getRenderProgramLocked(GpuRawProcessor.VS_ES3, FS_CATMULL_ROM_UPSCALE);
                if (prog == 0) return null;

                int[] tids = new int[2];
                GLES20.glGenTextures(2, tids, 0);
                texSrc = tids[0];
                texFbo = tids[1];
                int[] fids = new int[1];
                GLES20.glGenFramebuffers(1, fids, 0);
                fbo = fids[0];

                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texSrc);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, srcBmp, 0);

                int tileH = Math.min(512, dstH);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texFbo);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, dstW, tileH, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);

                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                        GLES20.GL_TEXTURE_2D, texFbo, 0);
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                    return null;
                }

                java.nio.FloatBuffer posBuf = ByteBuffer.allocateDirect(GpuRawProcessor.QUAD_POS.length * 4)
                        .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
                posBuf.put(GpuRawProcessor.QUAD_POS).position(0);
                java.nio.FloatBuffer texBuf = ByteBuffer.allocateDirect(8 * 4)
                        .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
                ByteBuffer fullRgba = ByteBuffer.allocateDirect(dstW * dstH * 4);
                GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4);

                GLES20.glUseProgram(prog);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texSrc);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uSrcTex"), 0);
                GLES20.glUniform2i(GLES20.glGetUniformLocation(prog, "uSrcSize"), srcW, srcH);

                int aPos = GLES20.glGetAttribLocation(prog, "aPosition");
                int aTex = GLES20.glGetAttribLocation(prog, "aTexCoord");
                float[] tc = new float[8];

                for (int tileY = 0; tileY < dstH; tileY += tileH) {
                    int stripH = Math.min(tileH, dstH - tileY);
                    float t0 = tileY / (float) dstH;
                    float t1 = (tileY + stripH) / (float) dstH;
                    tc[0] = 0f; tc[1] = t0;
                    tc[2] = 1f; tc[3] = t0;
                    tc[4] = 0f; tc[5] = t1;
                    tc[6] = 1f; tc[7] = t1;
                    texBuf.clear();
                    texBuf.put(tc).position(0);

                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
                    GLES20.glViewport(0, 0, dstW, stripH);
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

                    ByteBuffer stripSlice = sliceStripBuffer(fullRgba, dstW, tileY, stripH);
                    GLES20.glReadPixels(0, 0, dstW, stripH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, stripSlice);
                    if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
                        return null;
                    }
                }

                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                fullRgba.limit(dstW * dstH * 4);
                fullRgba.position(0);
                outBmp = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888);
                outBmp.copyPixelsFromBuffer(fullRgba);
                Bitmap res = outBmp;
                outBmp = null;
                return res;
            } catch (Throwable t) {
                Log.w(TAG, "upscaleBitmapCatmullRomGpu fallback", t);
                invalidateGlSessionLocked();
                return null;
            } finally {
                if (outBmp != null) outBmp.recycle();
                if (fbo != 0) GLES20.glDeleteFramebuffers(1, new int[]{fbo}, 0);
                if (texSrc != 0) GLES20.glDeleteTextures(1, new int[]{texSrc}, 0);
                if (texFbo != 0) GLES20.glDeleteTextures(1, new int[]{texFbo}, 0);
                endGlSessionLocked();
            }
        }
    }

    private static final String FS_PHOTO_GRADE_NO_LUT =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "in vec2 vTexCoord;\n" +
            "uniform sampler2D uSrcTex;\n" +
            "uniform int uColorMode;\n" +
            "uniform float uLutStrength;\n" +
            "out vec4 fragColor;\n" +
            "vec3 applyMasterSoft(vec3 c) {\n" +
            "    vec3 lifted = c * 0.94 + vec3(0.025) * (1.0 - c);\n" +
            "    vec3 rolled = clamp((lifted * 1.16) / (1.0 + 0.16 * lifted * lifted), 0.0, 1.0);\n" +
            "    float luma = dot(rolled, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    vec3 sat = mix(vec3(luma), rolled, 0.92);\n" +
            "    sat *= vec3(1.01, 1.0, 0.985);\n" +
            "    return clamp(mix(c, sat, uLutStrength), 0.0, 1.0);\n" +
            "}\n" +
            "void main() {\n" +
            "    vec3 rgb = texture(uSrcTex, clamp(vTexCoord, vec2(0.0), vec2(1.0))).rgb;\n" +
            "    if (uColorMode == 1) {\n" +
            "        rgb = applyMasterSoft(rgb);\n" +
            "    }\n" +
            "    fragColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);\n" +
            "}\n";

    private static final String FS_PHOTO_GRADE_LUT =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "precision mediump sampler3D;\n" +
            "in vec2 vTexCoord;\n" +
            "uniform sampler2D uSrcTex;\n" +
            "uniform sampler3D uLutTex;\n" +
            "uniform int uColorMode;\n" +
            "uniform float uLutSize;\n" +
            "uniform float uLutStrength;\n" +
            "out vec4 fragColor;\n" +
            "vec3 applyMasterSoft(vec3 c) {\n" +
            "    vec3 lifted = c * 0.94 + vec3(0.025) * (1.0 - c);\n" +
            "    vec3 rolled = clamp((lifted * 1.16) / (1.0 + 0.16 * lifted * lifted), 0.0, 1.0);\n" +
            "    float luma = dot(rolled, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    vec3 sat = mix(vec3(luma), rolled, 0.92);\n" +
            "    sat *= vec3(1.01, 1.0, 0.985);\n" +
            "    return clamp(mix(c, sat, uLutStrength), 0.0, 1.0);\n" +
            "}\n" +
            "void main() {\n" +
            "    vec3 rgb = texture(uSrcTex, clamp(vTexCoord, vec2(0.0), vec2(1.0))).rgb;\n" +
            "    if (uColorMode == 1) {\n" +
            "        rgb = applyMasterSoft(rgb);\n" +
            "    } else if (uColorMode == 2 && uLutSize > 1.5) {\n" +
            "        vec3 coord = (rgb * (uLutSize - 1.0) + 0.5) / uLutSize;\n" +
            "        vec3 lutColor = texture(uLutTex, coord).rgb;\n" +
            "        rgb = clamp(mix(rgb, lutColor, uLutStrength), 0.0, 1.0);\n" +
            "    }\n" +
            "    fragColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);\n" +
            "}\n";

    /**
     * Pure-Java helper: maps a crop rectangle defined in rotated-upright coordinates into
     * sensor-space UV bounds [u0, u1, v0, v1] for single-pass GPU rotate+crop rendering.
     */
    static void computeRotatedCropUvBounds(
            int srcW, int srcH,
            int rotCwDeg,
            int cropLeft, int cropTop, int cropRight, int cropBottom,
            float[] outUv4) {
        int r = ((rotCwDeg % 360) + 360) % 360;
        int rotW = (r == 90 || r == 270) ? srcH : srcW;
        int rotH = (r == 90 || r == 270) ? srcW : srcH;
        float s0 = Math.max(0f, Math.min(1f, cropLeft / (float) Math.max(1, rotW)));
        float s1 = Math.max(s0, Math.min(1f, cropRight / (float) Math.max(1, rotW)));
        float t0 = Math.max(0f, Math.min(1f, cropTop / (float) Math.max(1, rotH)));
        float t1 = Math.max(t0, Math.min(1f, cropBottom / (float) Math.max(1, rotH)));
        // Convert rotated-image sub-rect [s0..s1, t0..t1] into source-image UV [u0..u1, v0..v1]
        switch (r) {
            case 90:
                // rot(s, t) comes from src(u = t, v = 1 - s)
                outUv4[0] = t0;
                outUv4[1] = t1;
                outUv4[2] = 1f - s1;
                outUv4[3] = 1f - s0;
                break;
            case 180:
                outUv4[0] = 1f - s1;
                outUv4[1] = 1f - s0;
                outUv4[2] = 1f - t1;
                outUv4[3] = 1f - t0;
                break;
            case 270:
                // rot(s, t) comes from src(u = 1 - t, v = s)
                outUv4[0] = 1f - t1;
                outUv4[1] = 1f - t0;
                outUv4[2] = s0;
                outUv4[3] = s1;
                break;
            case 0:
            default:
                outUv4[0] = s0;
                outUv4[1] = s1;
                outUv4[2] = t0;
                outUv4[3] = t1;
                break;
        }
    }

    /**
     * Applies MasterSoft or 3D LUT color grading on GPU in a single tiled GLES 3.0 pass.
     * Returns null if GPU session or texture limits are unavailable (caller falls back to CPU).
     */
    public static Bitmap applyColorProfileGpu(
            Bitmap srcBmp,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength) {
        if (srcBmp == null) return null;
        return transformAndColorGradeBitmapGpu(
                srcBmp, 0, 0, 0, srcBmp.getWidth(), srcBmp.getHeight(),
                colorProfile, activeLut, lutStrength);
    }

    /**
     * Single-pass GPU photo pipeline: combines CW rotation (0/90/180/270), crop rect in rotated space,
     * and MasterSoft / 3D LUT color grading without intermediate full-size CPU Bitmap copies.
     */
    public static Bitmap transformAndColorGradeBitmapGpu(
            Bitmap srcBmp,
            int rotCwDeg,
            int cropLeft,
            int cropTop,
            int cropRight,
            int cropBottom,
            int colorProfile,
            CubeLut activeLut,
            float lutStrength) {
        if (srcBmp == null) return null;
        int srcW = srcBmp.getWidth();
        int srcH = srcBmp.getHeight();
        if (srcW <= 0 || srcH <= 0) return null;
        int r = ((rotCwDeg % 360) + 360) % 360;
        if (r != 0 && r != 90 && r != 180 && r != 270) {
            return null;
        }
        int rotW = (r == 90 || r == 270) ? srcH : srcW;
        int rotH = (r == 90 || r == 270) ? srcW : srcH;
        int cl = Math.max(0, Math.min(rotW - 1, cropLeft));
        int ct = Math.max(0, Math.min(rotH - 1, cropTop));
        int cr = Math.max(cl + 1, Math.min(rotW, cropRight));
        int cb = Math.max(ct + 1, Math.min(rotH, cropBottom));
        int dstW = cr - cl;
        int dstH = cb - ct;
        if (dstW <= 0 || dstH <= 0) return null;

        boolean useLut = (colorProfile == StabParams.COLOR_CUSTOM_LUT && activeLut != null);
        int glColorMode = (colorProfile == StabParams.COLOR_MASTER_SOFT)
                ? 1
                : (useLut ? 2 : 0);

        synchronized (GPU_LOCK) {
            int texSrc = 0, texLut = 0, fbo = 0, texFbo = 0;
            Bitmap outBmp = null;
            try {
                if (!acquireGlSessionLocked() || glVersionLocked() < 3) {
                    return null;
                }
                int maxTex = maxTextureSizeLocked();
                if (maxTex > 0 && (dstW > maxTex || srcW > maxTex || srcH > maxTex)) {
                    return null;
                }
                while (GLES20.glGetError() != GLES20.GL_NO_ERROR) {}

                int prog = getRenderProgramLocked(
                        GpuRawProcessor.VS_ES3,
                        useLut ? FS_PHOTO_GRADE_LUT : FS_PHOTO_GRADE_NO_LUT);
                if (prog == 0) return null;

                int[] tids = new int[2];
                GLES20.glGenTextures(2, tids, 0);
                texSrc = tids[0];
                texFbo = tids[1];
                int[] fids = new int[1];
                GLES20.glGenFramebuffers(1, fids, 0);
                fbo = fids[0];

                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texSrc);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, srcBmp, 0);

                if (useLut) {
                    texLut = GpuRawProcessor.uploadLut3d(activeLut, GLES20.GL_TEXTURE1);
                    if (texLut == 0) return null;
                }

                int tileH = Math.min(512, dstH);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texFbo);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, dstW, tileH, 0,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);

                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                        GLES20.GL_TEXTURE_2D, texFbo, 0);
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
                    return null;
                }

                java.nio.FloatBuffer posBuf = ByteBuffer.allocateDirect(GpuRawProcessor.QUAD_POS.length * 4)
                        .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
                posBuf.put(GpuRawProcessor.QUAD_POS).position(0);
                java.nio.FloatBuffer texBuf = ByteBuffer.allocateDirect(8 * 4)
                        .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
                ByteBuffer fullRgba = ByteBuffer.allocateDirect(dstW * dstH * 4);
                GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4);

                GLES20.glUseProgram(prog);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texSrc);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uSrcTex"), 0);
                GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uColorMode"), glColorMode);
                GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uLutStrength"),
                        Math.max(0f, Math.min(1f, lutStrength)));
                if (useLut) {
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
                    GLES20.glBindTexture(GLES30.GL_TEXTURE_3D, texLut);
                    GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uLutTex"), 1);
                    GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uLutSize"), (float) activeLut.size);
                }

                int aPos = GLES20.glGetAttribLocation(prog, "aPosition");
                int aTex = GLES20.glGetAttribLocation(prog, "aTexCoord");
                float[] uvBounds = new float[4];
                computeRotatedCropUvBounds(srcW, srcH, r, cl, ct, cr, cb, uvBounds);
                float[] uv = new float[2];
                float[] tc = new float[8];

                for (int tileY = 0; tileY < dstH; tileY += tileH) {
                    int stripH = Math.min(tileH, dstH - tileY);
                    float t0 = tileY / (float) dstH;
                    float t1 = (tileY + stripH) / (float) dstH;
                    mapOutputUvToSensorUv(0f, t0, uvBounds[0], uvBounds[1], uvBounds[2], uvBounds[3], r, uv);
                    tc[0] = uv[0]; tc[1] = uv[1];
                    mapOutputUvToSensorUv(1f, t0, uvBounds[0], uvBounds[1], uvBounds[2], uvBounds[3], r, uv);
                    tc[2] = uv[0]; tc[3] = uv[1];
                    mapOutputUvToSensorUv(0f, t1, uvBounds[0], uvBounds[1], uvBounds[2], uvBounds[3], r, uv);
                    tc[4] = uv[0]; tc[5] = uv[1];
                    mapOutputUvToSensorUv(1f, t1, uvBounds[0], uvBounds[1], uvBounds[2], uvBounds[3], r, uv);
                    tc[6] = uv[0]; tc[7] = uv[1];
                    texBuf.clear();
                    texBuf.put(tc).position(0);

                    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
                    GLES20.glViewport(0, 0, dstW, stripH);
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

                    ByteBuffer stripSlice = sliceStripBuffer(fullRgba, dstW, tileY, stripH);
                    GLES20.glReadPixels(0, 0, dstW, stripH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, stripSlice);
                    if (GLES20.glGetError() != GLES20.GL_NO_ERROR) {
                        return null;
                    }
                }

                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
                fullRgba.limit(dstW * dstH * 4);
                fullRgba.position(0);
                outBmp = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888);
                outBmp.copyPixelsFromBuffer(fullRgba);
                Bitmap res = outBmp;
                outBmp = null;
                return res;
            } catch (Throwable t) {
                Log.w(TAG, "transformAndColorGradeBitmapGpu fallback", t);
                invalidateGlSessionLocked();
                return null;
            } finally {
                if (outBmp != null) outBmp.recycle();
                if (fbo != 0) GLES20.glDeleteFramebuffers(1, new int[]{fbo}, 0);
                if (texSrc != 0) GLES20.glDeleteTextures(1, new int[]{texSrc}, 0);
                if (texLut != 0) GLES20.glDeleteTextures(1, new int[]{texLut}, 0);
                if (texFbo != 0) GLES20.glDeleteTextures(1, new int[]{texFbo}, 0);
                endGlSessionLocked();
            }
        }
    }
}

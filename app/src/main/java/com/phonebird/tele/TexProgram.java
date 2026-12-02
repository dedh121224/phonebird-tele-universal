package com.phonebird.tele;

import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.Matrix;
import android.util.Log;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

public final class TexProgram {
    private static final String TAG = "TexProgram";

    private static final String VS_ES3 =
            "#version 300 es\n" +
            "precision highp float;\n" +
            "uniform mat4 uMVPMatrix;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "in vec4 aPosition;\n" +
            "in vec4 aTextureCoord;\n" +
            "out highp vec2 vTextureCoord;\n" +
            "void main() {\n" +
            "    gl_Position = uMVPMatrix * aPosition;\n" +
            "    vTextureCoord = (uTexMatrix * aTextureCoord).xy;\n" +
            "}\n";

    private static final String FS_ES3 =
            "#version 300 es\n" +
            "#extension GL_OES_EGL_image_external_essl3 : require\n" +
            "precision highp float;\n" +
            "precision mediump sampler3D;\n" +
            "in highp vec2 vTextureCoord;\n" +
            "uniform samplerExternalOES sTexture;\n" +
            "uniform sampler3D uLutTex;\n" +
            "uniform int uInputIsHlg;\n" +
            "uniform int uColorMode;\n" +
            "uniform int uHasLut;\n" +
            "uniform float uLutSize;\n" +
            "uniform float uLutStrength;\n" +
            "uniform int uSupersampleActive;\n" +
            "uniform highp vec2 uSubStepA;\n" +
            "uniform highp vec2 uSubStepB;\n" +
            "uniform float uSupersampleSharpness;\n" +
            "out vec4 fragColor;\n" +
            "\n" +
            "vec3 hlgToLinear(vec3 e) {\n" +
            "    const float a = 0.17883277;\n" +
            "    const float b = 0.28466892;\n" +
            "    const float c = 0.55991073;\n" +
            "    vec3 lo = (e * e) / 3.0;\n" +
            "    vec3 hi = (exp((e - c) / a) + b) / 12.0;\n" +
            "    return mix(lo, hi, step(vec3(0.5), e));\n" +
            "}\n" +
            "\n" +
            "vec3 linearToSrgb709(vec3 x) {\n" +
            "    vec3 mapped = (x * 1.15) / (1.0 + x * 0.45);\n" +
            "    mapped = clamp(mapped, 0.0, 1.0);\n" +
            "    vec3 lo = mapped * 12.92;\n" +
            "    vec3 hi = 1.055 * pow(mapped, vec3(1.0 / 2.4)) - 0.055;\n" +
            "    return mix(lo, hi, step(vec3(0.0031308), mapped));\n" +
            "}\n" +
            "\n" +
            "vec3 applyMasterSoft(vec3 c) {\n" +
            "    vec3 lifted = c * 0.94 + vec3(0.025) * (1.0 - c);\n" +
            "    vec3 rolled = clamp((lifted * 1.16) / (1.0 + 0.16 * lifted * lifted), 0.0, 1.0);\n" +
            "    float luma = dot(rolled, vec3(0.2126, 0.7152, 0.0722));\n" +
            "    vec3 sat = mix(vec3(luma), rolled, 0.92);\n" +
            "    sat *= vec3(1.01, 1.0, 0.985);\n" +
            "    return clamp(mix(c, sat, uLutStrength), 0.0, 1.0);\n" +
            "}\n" +
            "\n" +
            "void main() {\n" +
            "    vec4 raw = texture(sTexture, vTextureCoord);\n" +
            "    vec3 rgb;\n" +
            "    if (uSupersampleActive == 1) {\n" +
            "        vec3 t0 = clamp(texture(sTexture, vTextureCoord + uSubStepA).rgb, 0.0, 1.0);\n" +
            "        vec3 t1 = clamp(texture(sTexture, vTextureCoord - uSubStepA).rgb, 0.0, 1.0);\n" +
            "        vec3 t2 = clamp(texture(sTexture, vTextureCoord + uSubStepB).rgb, 0.0, 1.0);\n" +
            "        vec3 t3 = clamp(texture(sTexture, vTextureCoord - uSubStepB).rgb, 0.0, 1.0);\n" +
            "        vec3 c0 = clamp(raw.rgb, 0.0, 1.0);\n" +
            "        vec3 avg4 = 0.25 * (t0 + t1 + t2 + t3);\n" +
            "        vec3 min4 = min(min(t0, t1), min(t2, t3));\n" +
            "        vec3 max4 = max(max(t0, t1), max(t2, t3));\n" +
            "        rgb = clamp(avg4 + (c0 - avg4) * uSupersampleSharpness, min4, max4);\n" +
            "    } else {\n" +
            "        rgb = clamp(raw.rgb, 0.0, 1.0);\n" +
            "    }\n" +
            "    if (uInputIsHlg == 1) {\n" +
            "        rgb = linearToSrgb709(hlgToLinear(rgb));\n" +
            "    }\n" +
            "    if (uColorMode == 1) {\n" +
            "        rgb = applyMasterSoft(rgb);\n" +
            "    } else if (uColorMode == 2 && uHasLut == 1 && uLutSize > 1.5) {\n" +
            "        vec3 coord = (rgb * (uLutSize - 1.0) + 0.5) / uLutSize;\n" +
            "        vec3 lutColor = texture(uLutTex, coord).rgb;\n" +
            "        rgb = clamp(mix(rgb, lutColor, uLutStrength), 0.0, 1.0);\n" +
            "    }\n" +
            "    fragColor = vec4(rgb, raw.a);\n" +
            "}\n";

    private static final String VS_ES2 =
            "precision highp float;\n" +
            "uniform mat4 uMVPMatrix;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "attribute vec4 aPosition;\n" +
            "attribute vec4 aTextureCoord;\n" +
            "varying highp vec2 vTextureCoord;\n" +
            "void main() {\n" +
            "    gl_Position = uMVPMatrix * aPosition;\n" +
            "    vTextureCoord = (uTexMatrix * aTextureCoord).xy;\n" +
            "}\n";

    private static final String FS_ES2 =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision highp float;\n" +
            "varying highp vec2 vTextureCoord;\n" +
            "uniform samplerExternalOES sTexture;\n" +
            "void main() {\n" +
            "    gl_FragColor = texture2D(sTexture, vTextureCoord);\n" +
            "}\n";

    private static final float[] TEX_COORDS = {
            0.0f, 0.0f,
            1.0f, 0.0f,
            0.0f, 1.0f,
            1.0f, 1.0f
    };

    private int programId;
    private boolean isGles3;
    private int aPositionLoc;
    private int aTextureCoordLoc;
    private int uMVPMatrixLoc;
    private int uTexMatrixLoc;
    private int uTextureLoc;

    // ES3 uniforms
    private int uLutTexLoc = -1;
    private int uInputIsHlgLoc = -1;
    private int uColorModeLoc = -1;
    private int uHasLutLoc = -1;
    private int uLutSizeLoc = -1;
    private int uLutStrengthLoc = -1;
    private int uSupersampleActiveLoc = -1;
    private int uSubStepALoc = -1;
    private int uSubStepBLoc = -1;
    private int uSupersampleSharpnessLoc = -1;

    static String getEs3FragmentShaderSource() {
        return FS_ES3;
    }

    private int lutTexId = 0;
    private int defaultLutTexId = 0;
    private int lutSize = 0;
    private int glErrChecksRemaining = 3;
    private static final int THUMB_CACHE_CAP = 4;
    private final int[] thumbFboIds = new int[THUMB_CACHE_CAP];
    private final int[] thumbTexIds = new int[THUMB_CACHE_CAP];
    private final int[] thumbAllocWs = new int[THUMB_CACHE_CAP];
    private final int[] thumbAllocHs = new int[THUMB_CACHE_CAP];
    private final long[] thumbLastUsed = new long[THUMB_CACHE_CAP];
    private long thumbUseSeq = 0L;

    public static final int THUMB_PBO_SLOTS = 2;
    private final int[] thumbPboIds = new int[THUMB_PBO_SLOTS];
    private int thumbPboW = 0;
    private int thumbPboH = 0;
    private int thumbPboBytes = 0;

    private int birdFboId = 0;
    private int birdTexId = 0;
    private int birdFboW = 0;
    private int birdFboH = 0;
    private final int[] birdPboIds = new int[THUMB_PBO_SLOTS];
    private int birdPboW = 0;
    private int birdPboH = 0;
    private int birdPboBytes = 0;

    public static final int RS_STRIPS = 16;
    public static final int MAX_RS_STRIPS = 64;

    private final FloatBuffer vertexBuf;
    private final FloatBuffer texCoordBuf;
    private final FloatBuffer stripVertexBuf;
    private final FloatBuffer stripTexCoordBuf;
    private final float[] stripVerts = new float[(MAX_RS_STRIPS + 1) * 4];
    private final float[] stripUvs = new float[(MAX_RS_STRIPS + 1) * 4];
    private final float[] tmpStripXY = new float[2];
    private float cachedNatW = -1f;
    private float cachedNatH = -1f;

    private final float[] modelMatrix = new float[16];
    private final float[] projMatrix = new float[16];
    private final float[] mvpMatrix = new float[16];

    public TexProgram() {
        this(true);
    }

    public TexProgram(boolean tryGles3) {
        if (tryGles3) {
            try {
                programId = createProgram(VS_ES3, FS_ES3);
                isGles3 = true;
            } catch (Exception e) {
                Log.w(TAG, "ES3 shader compile failed, falling back to ES2: " + e.getMessage());
                programId = createProgram(VS_ES2, FS_ES2);
                isGles3 = false;
            }
        } else {
            programId = createProgram(VS_ES2, FS_ES2);
            isGles3 = false;
        }

        resolveLocations();
        if (isGles3) {
            defaultLutTexId = createIdentityLut3d();
        }

        vertexBuf = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        texCoordBuf = ByteBuffer.allocateDirect(TEX_COORDS.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        texCoordBuf.put(TEX_COORDS);
        texCoordBuf.position(0);
        stripVertexBuf = ByteBuffer.allocateDirect((MAX_RS_STRIPS + 1) * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        stripTexCoordBuf = ByteBuffer.allocateDirect((MAX_RS_STRIPS + 1) * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    private void resolveLocations() {
        aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition");
        aTextureCoordLoc = GLES20.glGetAttribLocation(programId, "aTextureCoord");
        uMVPMatrixLoc = GLES20.glGetUniformLocation(programId, "uMVPMatrix");
        uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix");
        uTextureLoc = GLES20.glGetUniformLocation(programId, "sTexture");

        if (isGles3) {
            uLutTexLoc = GLES20.glGetUniformLocation(programId, "uLutTex");
            uInputIsHlgLoc = GLES20.glGetUniformLocation(programId, "uInputIsHlg");
            uColorModeLoc = GLES20.glGetUniformLocation(programId, "uColorMode");
            uHasLutLoc = GLES20.glGetUniformLocation(programId, "uHasLut");
            uLutSizeLoc = GLES20.glGetUniformLocation(programId, "uLutSize");
            uLutStrengthLoc = GLES20.glGetUniformLocation(programId, "uLutStrength");
            uSupersampleActiveLoc = GLES20.glGetUniformLocation(programId, "uSupersampleActive");
            uSubStepALoc = GLES20.glGetUniformLocation(programId, "uSubStepA");
            uSubStepBLoc = GLES20.glGetUniformLocation(programId, "uSubStepB");
            uSupersampleSharpnessLoc = GLES20.glGetUniformLocation(programId, "uSupersampleSharpness");
        } else {
            uLutTexLoc = -1;
            uInputIsHlgLoc = -1;
            uColorModeLoc = -1;
            uHasLutLoc = -1;
            uLutSizeLoc = -1;
            uLutStrengthLoc = -1;
            uSupersampleActiveLoc = -1;
            uSubStepALoc = -1;
            uSubStepBLoc = -1;
            uSupersampleSharpnessLoc = -1;
        }
    }

    private void fallbackToEs2Program() {
        releaseThumbPbo();
        deleteLut3d();
        deleteDefaultLut3d();
        if (programId != 0) {
            GLES20.glDeleteProgram(programId);
            programId = 0;
        }
        programId = createProgram(VS_ES2, FS_ES2);
        isGles3 = false;
        resolveLocations();
    }

    private int createIdentityLut3d() {
        int[] textures = new int[1];
        GLES30.glGenTextures(1, textures, 0);
        int texId = textures[0];
        // 2x2x2 RGBA8 identity 3D LUT so uLutTex always binds a valid 3D texture on unit 1
        byte[] rgba = new byte[2 * 2 * 2 * 4];
        int idx = 0;
        for (int b = 0; b < 2; b++) {
            for (int g = 0; g < 2; g++) {
                for (int r = 0; r < 2; r++) {
                    rgba[idx++] = (byte) (r * 255);
                    rgba[idx++] = (byte) (g * 255);
                    rgba[idx++] = (byte) (b * 255);
                    rgba[idx++] = (byte) 255;
                }
            }
        }
        ByteBuffer buf = ByteBuffer.allocateDirect(rgba.length).order(ByteOrder.nativeOrder());
        buf.put(rgba);
        buf.position(0);

        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, texId);
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexImage3D(
                GLES30.GL_TEXTURE_3D,
                0,
                GLES30.GL_RGBA8,
                2,
                2,
                2,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_UNSIGNED_BYTE,
                buf);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0);
        return texId;
    }

    private void deleteDefaultLut3d() {
        if (defaultLutTexId != 0) {
            int[] textures = {defaultLutTexId};
            GLES20.glDeleteTextures(1, textures, 0);
            defaultLutTexId = 0;
        }
    }

    public int createOesTexture() {
        int[] textures = new int[1];
        GLES20.glGenTextures(1, textures, 0);
        int texId = textures[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0);
        return texId;
    }

    public void uploadLut3d(CubeLut lut) {
        if (!isGles3) return;
        deleteLut3d();
        if (lut == null) return;

        int[] textures = new int[1];
        GLES30.glGenTextures(1, textures, 0);
        lutTexId = textures[0];
        lutSize = lut.size;

        byte[] rgba = lut.toRgba8Bytes();
        ByteBuffer buf = ByteBuffer.allocateDirect(rgba.length).order(ByteOrder.nativeOrder());
        buf.put(rgba);
        buf.position(0);

        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexId);
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE);
        GLES30.glTexImage3D(
                GLES30.GL_TEXTURE_3D,
                0,
                GLES30.GL_RGBA8,
                lut.size,
                lut.size,
                lut.size,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_UNSIGNED_BYTE,
                buf);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0);
    }

    public void deleteLut3d() {
        if (lutTexId != 0) {
            int[] textures = {lutTexId};
            GLES20.glDeleteTextures(1, textures, 0);
            lutTexId = 0;
            lutSize = 0;
        }
    }

    public void clearFullSurface() {
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
    }

    public void draw(
            int texId,
            float[] texMatrix,
            float natW,
            float natH,
            float vw,
            float vh,
            float orthoW,
            float orthoH,
            boolean swapRotate90,
            int previewRot,
            float scaleK,
            float tx,
            float ty,
            float rollCorrDeg,
            boolean inputIsHlg,
            int colorMode,
            float lutStrength) {
        draw(texId, texMatrix, natW, natH, vw, vh, orthoW, orthoH, swapRotate90,
                previewRot, scaleK, tx, ty, rollCorrDeg, inputIsHlg, colorMode, lutStrength, false);
    }

    public void draw(
            int texId,
            float[] texMatrix,
            float natW,
            float natH,
            float vw,
            float vh,
            float orthoW,
            float orthoH,
            boolean swapRotate90,
            int previewRot,
            float scaleK,
            float tx,
            float ty,
            float rollCorrDeg,
            boolean inputIsHlg,
            int colorMode,
            float lutStrength,
            boolean flipH) {
        draw(texId, texMatrix, natW, natH, vw, vh, orthoW, orthoH, swapRotate90,
                previewRot, scaleK, tx, ty, rollCorrDeg, inputIsHlg, colorMode, lutStrength, flipH, true);
    }

    public void draw(
            int texId,
            float[] texMatrix,
            float natW,
            float natH,
            float vw,
            float vh,
            float orthoW,
            float orthoH,
            boolean swapRotate90,
            int previewRot,
            float scaleK,
            float tx,
            float ty,
            float rollCorrDeg,
            boolean inputIsHlg,
            int colorMode,
            float lutStrength,
            boolean flipH,
            boolean allowSupersample) {
        if (natW != cachedNatW || natH != cachedNatH) {
            float hw = natW * 0.5f;
            float hh = natH * 0.5f;
            float[] verts = {
                    -hw, -hh,
                     hw, -hh,
                    -hw,  hh,
                     hw,  hh
            };
            vertexBuf.clear();
            vertexBuf.put(verts);
            vertexBuf.position(0);
            cachedNatW = natW;
            cachedNatH = natH;
        }

        Matrix.setIdentityM(modelMatrix, 0);
        if (swapRotate90) {
            Matrix.rotateM(modelMatrix, 0, 90f, 0f, 0f, 1f);
        }
        Matrix.translateM(modelMatrix, 0, tx * scaleK, ty * scaleK, 0f);
        Matrix.rotateM(modelMatrix, 0, rollCorrDeg, 0f, 0f, 1f);
        Matrix.scaleM(modelMatrix, 0, scaleK, scaleK, 1f);
        if (flipH) {
            Matrix.scaleM(modelMatrix, 0, -1f, 1f, 1f);
        }
        Matrix.rotateM(modelMatrix, 0, previewRot, 0f, 0f, 1f);

        Matrix.orthoM(projMatrix, 0, -orthoW * 0.5f, orthoW * 0.5f, -orthoH * 0.5f, orthoH * 0.5f, -1f, 1f);
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, modelMatrix, 0);

        GLES20.glUseProgram(programId);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glUniform1i(uTextureLoc, 0);

        if (isGles3) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexId != 0 ? lutTexId : defaultLutTexId);
            GLES20.glUniform1i(uLutTexLoc, 1);

            GLES20.glUniform1i(uInputIsHlgLoc, inputIsHlg ? 1 : 0);
            GLES20.glUniform1i(uColorModeLoc, colorMode);
            GLES20.glUniform1i(uHasLutLoc, lutTexId != 0 ? 1 : 0);
            GLES20.glUniform1f(uLutSizeLoc, lutSize > 1 ? (float) lutSize : 2.0f);
            GLES20.glUniform1f(uLutStrengthLoc, StabMath.clamp(lutStrength, 0f, 1f));

            boolean ssActive = allowSupersample && (scaleK > 0.05f && scaleK < 0.88f && natW > 16f && natH > 16f);
            GLES20.glUniform1i(uSupersampleActiveLoc, ssActive ? 1 : 0);
            if (ssActive) {
                float span = Math.min(2.6f, 1.0f / Math.max(0.25f, scaleK));
                float duA = (0.125f * span) / natW;
                float dvA = (0.375f * span) / natH;
                float duB = (-0.375f * span) / natW;
                float dvB = (0.125f * span) / natH;
                float stepAx = texMatrix[0] * duA + texMatrix[4] * dvA;
                float stepAy = texMatrix[1] * duA + texMatrix[5] * dvA;
                float stepBx = texMatrix[0] * duB + texMatrix[4] * dvB;
                float stepBy = texMatrix[1] * duB + texMatrix[5] * dvB;
                float ssSharp = 0.22f * StabMath.clamp((span - 1.12f) / 0.88f, 0f, 1f);
                GLES20.glUniform2f(uSubStepALoc, stepAx, stepAy);
                GLES20.glUniform2f(uSubStepBLoc, stepBx, stepBy);
                GLES20.glUniform1f(uSupersampleSharpnessLoc, ssSharp);
            }
        }

        GLES20.glUniformMatrix4fv(uMVPMatrixLoc, 1, false, mvpMatrix, 0);
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0);

        GLES20.glEnableVertexAttribArray(aPositionLoc);
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 8, vertexBuf);

        GLES20.glEnableVertexAttribArray(aTextureCoordLoc);
        GLES20.glVertexAttribPointer(aTextureCoordLoc, 2, GLES20.GL_FLOAT, false, 8, texCoordBuf);

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);

        boolean needFallbackEs2 = false;
        if (isGles3 && glErrChecksRemaining > 0) {
            glErrChecksRemaining--;
            int err = GLES20.glGetError();
            if (err != GLES20.GL_NO_ERROR) {
                Log.e(TAG, "GLES3 draw error 0x" + Integer.toHexString(err) + ", falling back to ES2");
                needFallbackEs2 = true;
            }
        }

        GLES20.glDisableVertexAttribArray(aPositionLoc);
        GLES20.glDisableVertexAttribArray(aTextureCoordLoc);
        if (isGles3) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0);
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0);
        GLES20.glUseProgram(0);

        if (needFallbackEs2) {
            fallbackToEs2Program();
            draw(texId, texMatrix, natW, natH, vw, vh, orthoW, orthoH, swapRotate90,
                    previewRot, scaleK, tx, ty, rollCorrDeg, inputIsHlg, colorMode, lutStrength, flipH, allowSupersample);
        }
    }

    public void drawRollingShutterStrips(
            int texId,
            float[] texMatrix,
            float natW,
            float natH,
            float orthoW,
            float orthoH,
            boolean swapRotate90,
            int previewRot,
            int sensorOrientation,
            boolean swapped,
            float scaleK,
            float[] stripTx,
            float[] stripTy,
            float[] stripRollDeg,
            int stripCount,
            boolean inputIsHlg,
            int colorMode,
            float lutStrength,
            boolean flipH) {
        drawRollingShutterStrips(
                texId, texMatrix, natW, natH, orthoW, orthoH, swapRotate90,
                previewRot, sensorOrientation, swapped, scaleK,
                stripTx, stripTy, stripRollDeg, stripCount,
                inputIsHlg, colorMode, lutStrength, flipH, true);
    }

    public void drawRollingShutterStrips(
            int texId,
            float[] texMatrix,
            float natW,
            float natH,
            float orthoW,
            float orthoH,
            boolean swapRotate90,
            int previewRot,
            int sensorOrientation,
            boolean swapped,
            float scaleK,
            float[] stripTx,
            float[] stripTy,
            float[] stripRollDeg,
            int stripCount,
            boolean inputIsHlg,
            int colorMode,
            float lutStrength,
            boolean flipH,
            boolean allowSupersample) {
        int count = Math.max(1, Math.min(MAX_RS_STRIPS, stripCount));
        if (stripTx == null || stripTy == null || stripRollDeg == null
                || stripTx.length <= count || stripTy.length <= count || stripRollDeg.length <= count) {
            return;
        }
        float hw = natW * 0.5f;
        float hh = natH * 0.5f;
        int sens = ((sensorOrientation % 360) + 360) % 360;
        int vIdx = 0;
        int tIdx = 0;
        if (swapped) {
            float u0 = (sens == 270) ? 0f : 1f;
            float u1 = 1f - u0;
            for (int i = 0; i <= count; i++) {
                float frac = i / (float) count;
                float u = u0 + (u1 - u0) * frac;
                float lx = (u - 0.5f) * natW;
                StabMath.transformStripVertex(lx, -hh, previewRot, flipH, scaleK,
                        stripTx[i], stripTy[i], stripRollDeg[i], swapRotate90, tmpStripXY);
                stripVerts[vIdx++] = tmpStripXY[0];
                stripVerts[vIdx++] = tmpStripXY[1];
                stripUvs[tIdx++] = u;
                stripUvs[tIdx++] = 0f;

                StabMath.transformStripVertex(lx, hh, previewRot, flipH, scaleK,
                        stripTx[i], stripTy[i], stripRollDeg[i], swapRotate90, tmpStripXY);
                stripVerts[vIdx++] = tmpStripXY[0];
                stripVerts[vIdx++] = tmpStripXY[1];
                stripUvs[tIdx++] = u;
                stripUvs[tIdx++] = 1f;
            }
        } else {
            float v0 = (sens == 180) ? 0f : 1f;
            float v1 = 1f - v0;
            for (int i = 0; i <= count; i++) {
                float frac = i / (float) count;
                float v = v0 + (v1 - v0) * frac;
                float ly = (v - 0.5f) * natH;
                StabMath.transformStripVertex(-hw, ly, previewRot, flipH, scaleK,
                        stripTx[i], stripTy[i], stripRollDeg[i], swapRotate90, tmpStripXY);
                stripVerts[vIdx++] = tmpStripXY[0];
                stripVerts[vIdx++] = tmpStripXY[1];
                stripUvs[tIdx++] = 0f;
                stripUvs[tIdx++] = v;

                StabMath.transformStripVertex(hw, ly, previewRot, flipH, scaleK,
                        stripTx[i], stripTy[i], stripRollDeg[i], swapRotate90, tmpStripXY);
                stripVerts[vIdx++] = tmpStripXY[0];
                stripVerts[vIdx++] = tmpStripXY[1];
                stripUvs[tIdx++] = 1f;
                stripUvs[tIdx++] = v;
            }
        }

        stripVertexBuf.clear();
        stripVertexBuf.put(stripVerts, 0, vIdx);
        stripVertexBuf.position(0);
        stripTexCoordBuf.clear();
        stripTexCoordBuf.put(stripUvs, 0, tIdx);
        stripTexCoordBuf.position(0);

        Matrix.orthoM(mvpMatrix, 0, -orthoW * 0.5f, orthoW * 0.5f, -orthoH * 0.5f, orthoH * 0.5f, -1f, 1f);

        GLES20.glUseProgram(programId);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId);
        GLES20.glUniform1i(uTextureLoc, 0);

        if (isGles3) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexId != 0 ? lutTexId : defaultLutTexId);
            GLES20.glUniform1i(uLutTexLoc, 1);

            GLES20.glUniform1i(uInputIsHlgLoc, inputIsHlg ? 1 : 0);
            GLES20.glUniform1i(uColorModeLoc, colorMode);
            GLES20.glUniform1i(uHasLutLoc, lutTexId != 0 ? 1 : 0);
            GLES20.glUniform1f(uLutSizeLoc, lutSize > 1 ? (float) lutSize : 2.0f);
            GLES20.glUniform1f(uLutStrengthLoc, StabMath.clamp(lutStrength, 0f, 1f));

            boolean ssActive = allowSupersample && (scaleK > 0.05f && scaleK < 0.88f && natW > 16f && natH > 16f);
            GLES20.glUniform1i(uSupersampleActiveLoc, ssActive ? 1 : 0);
            if (ssActive) {
                float span = Math.min(2.6f, 1.0f / Math.max(0.25f, scaleK));
                float duA = (0.125f * span) / natW;
                float dvA = (0.375f * span) / natH;
                float duB = (-0.375f * span) / natW;
                float dvB = (0.125f * span) / natH;
                float stepAx = texMatrix[0] * duA + texMatrix[4] * dvA;
                float stepAy = texMatrix[1] * duA + texMatrix[5] * dvA;
                float stepBx = texMatrix[0] * duB + texMatrix[4] * dvB;
                float stepBy = texMatrix[1] * duB + texMatrix[5] * dvB;
                float ssSharp = 0.22f * StabMath.clamp((span - 1.12f) / 0.88f, 0f, 1f);
                GLES20.glUniform2f(uSubStepALoc, stepAx, stepAy);
                GLES20.glUniform2f(uSubStepBLoc, stepBx, stepBy);
                GLES20.glUniform1f(uSupersampleSharpnessLoc, ssSharp);
            }
        }

        GLES20.glUniformMatrix4fv(uMVPMatrixLoc, 1, false, mvpMatrix, 0);
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0);

        GLES20.glEnableVertexAttribArray(aPositionLoc);
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 8, stripVertexBuf);

        GLES20.glEnableVertexAttribArray(aTextureCoordLoc);
        GLES20.glVertexAttribPointer(aTextureCoordLoc, 2, GLES20.GL_FLOAT, false, 8, stripTexCoordBuf);

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, (count + 1) * 2);

        boolean needFallbackEs2 = false;
        if (isGles3 && glErrChecksRemaining > 0) {
            glErrChecksRemaining--;
            int err = GLES20.glGetError();
            if (err != GLES20.GL_NO_ERROR) {
                Log.e(TAG, "GLES3 strip draw error 0x" + Integer.toHexString(err) + ", falling back to ES2");
                needFallbackEs2 = true;
            }
        }

        GLES20.glDisableVertexAttribArray(aPositionLoc);
        GLES20.glDisableVertexAttribArray(aTextureCoordLoc);
        if (isGles3) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0);
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0);
        GLES20.glUseProgram(0);

        if (needFallbackEs2) {
            fallbackToEs2Program();
            drawRollingShutterStrips(texId, texMatrix, natW, natH, orthoW, orthoH, swapRotate90,
                    previewRot, sensorOrientation, swapped, scaleK, stripTx, stripTy, stripRollDeg,
                    count, inputIsHlg, colorMode, lutStrength, flipH, allowSupersample);
        }
    }

    public boolean renderUprightThumbnail(
            int texId,
            float[] texMatrix,
            float natW,
            float natH,
            float wd,
            float hd,
            int uprightRot,
            boolean flipH,
            int tw,
            int th,
            ByteBuffer outRgba) {
        if (programId == 0 || outRgba == null || tw <= 0 || th <= 0 || wd <= 0f || hd <= 0f) {
            return false;
        }
        if (!acquireThumbFbo(tw, th)) {
            return false;
        }
        try {
            GLES20.glViewport(0, 0, tw, th);
            clearFullSurface();
            draw(texId, texMatrix, natW, natH,
                    wd, hd, wd, hd, false,
                    uprightRot, 1.0f, 0f, 0f, 0f,
                    false, StabParams.COLOR_NATIVE, 0f, flipH);
            outRgba.clear();
            if (isGles3) {
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0);
            }
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4);
            GLES20.glReadPixels(0, 0, tw, th, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, outRgba);
            outRgba.position(0);
            outRgba.limit(tw * th * 4);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "renderUprightThumbnail failed", e);
            return false;
        } finally {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        }
    }

    public boolean supportsAsyncThumbPbo() {
        return isGles3;
    }

    public boolean hasThumbPbo() {
        return thumbPboIds[0] != 0 || thumbPboIds[1] != 0;
    }

    private boolean ensureThumbPbos(int tw, int th) {
        if (!isGles3 || tw <= 0 || th <= 0) {
            return false;
        }
        int neededBytes = tw * th * 4;
        if (thumbPboIds[0] != 0 && thumbPboIds[1] != 0
                && thumbPboW == tw && thumbPboH == th && thumbPboBytes == neededBytes) {
            return true;
        }
        releaseThumbPbo();
        GLES20.glGenBuffers(THUMB_PBO_SLOTS, thumbPboIds, 0);
        if (thumbPboIds[0] == 0 || thumbPboIds[1] == 0) {
            releaseThumbPbo();
            return false;
        }
        for (int i = 0; i < THUMB_PBO_SLOTS; i++) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, thumbPboIds[i]);
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, neededBytes, null, GLES30.GL_STREAM_READ);
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0);
        int err = GLES20.glGetError();
        if (err != GLES20.GL_NO_ERROR) {
            Log.w(TAG, "ensureThumbPbos error 0x" + Integer.toHexString(err));
            releaseThumbPbo();
            return false;
        }
        thumbPboW = tw;
        thumbPboH = th;
        thumbPboBytes = neededBytes;
        return true;
    }

    public boolean enqueueUprightThumbnailPbo(
            int slotIndex,
            int texId,
            float[] texMatrix,
            float natW,
            float natH,
            float wd,
            float hd,
            int uprightRot,
            boolean flipH,
            int tw,
            int th) {
        if (programId == 0 || !isGles3 || slotIndex < 0 || slotIndex >= THUMB_PBO_SLOTS
                || tw <= 0 || th <= 0 || wd <= 0f || hd <= 0f) {
            return false;
        }
        if (!acquireThumbFbo(tw, th)) {
            return false;
        }
        try {
            GLES20.glViewport(0, 0, tw, th);
            clearFullSurface();
            draw(texId, texMatrix, natW, natH,
                    wd, hd, wd, hd, false,
                    uprightRot, 1.0f, 0f, 0f, 0f,
                    false, StabParams.COLOR_NATIVE, 0f, flipH);
            if (!isGles3 || !ensureThumbPbos(tw, th)) {
                return false;
            }
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4);
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, thumbPboIds[slotIndex]);
            GLES30.glReadPixels(0, 0, tw, th, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, 0);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "enqueueUprightThumbnailPbo failed", e);
            return false;
        } finally {
            if (isGles3) {
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0);
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        }
    }

    public boolean readBackThumbnailPbo(int slotIndex, int tw, int th, ByteBuffer outRgba) {
        if (!isGles3 || slotIndex < 0 || slotIndex >= THUMB_PBO_SLOTS || outRgba == null
                || thumbPboIds[slotIndex] == 0 || thumbPboW != tw || thumbPboH != th
                || thumbPboBytes <= 0 || outRgba.capacity() < thumbPboBytes) {
            return false;
        }
        Buffer mapped = null;
        try {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, thumbPboIds[slotIndex]);
            mapped = GLES30.glMapBufferRange(
                    GLES30.GL_PIXEL_PACK_BUFFER, 0, thumbPboBytes, GLES30.GL_MAP_READ_BIT);
            if (!(mapped instanceof ByteBuffer)) {
                return false;
            }
            ByteBuffer src = (ByteBuffer) mapped;
            src.position(0);
            src.limit(thumbPboBytes);
            outRgba.clear();
            outRgba.put(src);
            outRgba.flip();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "readBackThumbnailPbo failed", e);
            return false;
        } finally {
            if (mapped != null) {
                try {
                    GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER);
                } catch (Exception ignored) {
                }
            }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0);
        }
    }

    public void releaseThumbPbo() {
        boolean any = false;
        for (int id : thumbPboIds) {
            if (id != 0) {
                any = true;
                break;
            }
        }
        if (any) {
            try {
                GLES20.glDeleteBuffers(THUMB_PBO_SLOTS, thumbPboIds, 0);
            } catch (Exception ignored) {
            }
        }
        for (int i = 0; i < THUMB_PBO_SLOTS; i++) {
            thumbPboIds[i] = 0;
        }
        thumbPboW = 0;
        thumbPboH = 0;
        thumbPboBytes = 0;
    }

    private boolean acquireThumbFbo(int tw, int th) {
        int freeSlot = -1;
        int lruSlot = 0;
        long oldestSeq = Long.MAX_VALUE;
        for (int i = 0; i < THUMB_CACHE_CAP; i++) {
            if (thumbFboIds[i] != 0 && thumbTexIds[i] != 0
                    && thumbAllocWs[i] == tw && thumbAllocHs[i] == th) {
                thumbLastUsed[i] = ++thumbUseSeq;
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, thumbFboIds[i]);
                return true;
            }
            if (thumbFboIds[i] == 0 && thumbTexIds[i] == 0) {
                if (freeSlot < 0) freeSlot = i;
            } else if (thumbLastUsed[i] < oldestSeq) {
                oldestSeq = thumbLastUsed[i];
                lruSlot = i;
            }
        }
        int slot = (freeSlot >= 0) ? freeSlot : lruSlot;
        releaseThumbSlot(slot);

        int[] fboIds = new int[1];
        int[] texIds = new int[1];
        GLES20.glGenFramebuffers(1, fboIds, 0);
        GLES20.glGenTextures(1, texIds, 0);
        thumbFboIds[slot] = fboIds[0];
        thumbTexIds[slot] = texIds[0];
        thumbAllocWs[slot] = tw;
        thumbAllocHs[slot] = th;
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texIds[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tw, th, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboIds[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, texIds[0], 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            releaseThumbSlot(slot);
            return false;
        }
        thumbLastUsed[slot] = ++thumbUseSeq;
        return true;
    }

    private void releaseThumbSlot(int slot) {
        if (thumbFboIds[slot] != 0) {
            GLES20.glDeleteFramebuffers(1, new int[]{thumbFboIds[slot]}, 0);
            thumbFboIds[slot] = 0;
        }
        if (thumbTexIds[slot] != 0) {
            GLES20.glDeleteTextures(1, new int[]{thumbTexIds[slot]}, 0);
            thumbTexIds[slot] = 0;
        }
        thumbAllocWs[slot] = 0;
        thumbAllocHs[slot] = 0;
        thumbLastUsed[slot] = 0L;
    }

    private void releaseThumbTarget() {
        for (int i = 0; i < THUMB_CACHE_CAP; i++) {
            releaseThumbSlot(i);
        }
        thumbUseSeq = 0L;
    }

    public boolean hasBirdResources() {
        return birdFboId != 0 || birdTexId != 0 || birdPboIds[0] != 0 || birdPboIds[1] != 0;
    }

    private boolean acquireBirdFbo(int tw, int th) {
        if (tw <= 0 || th <= 0) {
            return false;
        }
        if (birdFboId != 0 && birdTexId != 0 && birdFboW == tw && birdFboH == th) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, birdFboId);
            return true;
        }
        releaseBirdFboOnly();
        int[] fboIds = new int[1];
        int[] texIds = new int[1];
        GLES20.glGenFramebuffers(1, fboIds, 0);
        GLES20.glGenTextures(1, texIds, 0);
        birdFboId = fboIds[0];
        birdTexId = texIds[0];
        birdFboW = tw;
        birdFboH = th;
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, birdTexId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tw, th, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, birdFboId);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, birdTexId, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            releaseBirdFboOnly();
            return false;
        }
        return true;
    }

    private boolean ensureBirdPbos(int tw, int th) {
        if (!isGles3 || tw <= 0 || th <= 0) {
            return false;
        }
        int neededBytes = tw * th * 4;
        if (birdPboIds[0] != 0 && birdPboIds[1] != 0
                && birdPboW == tw && birdPboH == th && birdPboBytes == neededBytes) {
            return true;
        }
        releaseBirdPboOnly();
        GLES20.glGenBuffers(THUMB_PBO_SLOTS, birdPboIds, 0);
        if (birdPboIds[0] == 0 || birdPboIds[1] == 0) {
            releaseBirdPboOnly();
            return false;
        }
        for (int i = 0; i < THUMB_PBO_SLOTS; i++) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, birdPboIds[i]);
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, neededBytes, null, GLES30.GL_STREAM_READ);
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0);
        int err = GLES20.glGetError();
        if (err != GLES20.GL_NO_ERROR) {
            Log.w(TAG, "ensureBirdPbos error 0x" + Integer.toHexString(err));
            releaseBirdPboOnly();
            return false;
        }
        birdPboW = tw;
        birdPboH = th;
        birdPboBytes = neededBytes;
        return true;
    }

    public boolean enqueueBirdThumbnailPbo(
            int slotIndex,
            int texId,
            float[] texMatrix,
            float natW,
            float natH,
            float dispVw,
            float dispVh,
            int previewRot,
            float scaleK,
            float tx,
            float ty,
            float rollCorrDeg,
            boolean inputIsHlg,
            int tw,
            int th) {
        return enqueueBirdThumbnailPbo(
                slotIndex, texId, texMatrix, natW, natH, dispVw, dispVh,
                previewRot, scaleK, tx, ty, rollCorrDeg, inputIsHlg, tw, th,
                false, 90, false, null, null, null, 0);
    }

    public boolean enqueueBirdThumbnailPbo(
            int slotIndex,
            int texId,
            float[] texMatrix,
            float natW,
            float natH,
            float dispVw,
            float dispVh,
            int previewRot,
            float scaleK,
            float tx,
            float ty,
            float rollCorrDeg,
            boolean inputIsHlg,
            int tw,
            int th,
            boolean useRsStrips,
            int sensorOrientation,
            boolean swapped,
            float[] stripTx,
            float[] stripTy,
            float[] stripRollDeg,
            int stripCount) {
        if (programId == 0 || !isGles3 || slotIndex < 0 || slotIndex >= THUMB_PBO_SLOTS
                || tw <= 0 || th <= 0 || dispVw <= 0f || dispVh <= 0f) {
            return false;
        }
        if (!acquireBirdFbo(tw, th)) {
            return false;
        }
        try {
            GLES20.glViewport(0, 0, tw, th);
            clearFullSurface();
            if (useRsStrips && stripTx != null && stripTy != null && stripRollDeg != null && stripCount > 0) {
                drawRollingShutterStrips(texId, texMatrix, natW, natH,
                        dispVw, dispVh, false,
                        previewRot, sensorOrientation, swapped, scaleK,
                        stripTx, stripTy, stripRollDeg, stripCount,
                        inputIsHlg, StabParams.COLOR_NATIVE, 0f, false);
            } else {
                draw(texId, texMatrix, natW, natH,
                        dispVw, dispVh, dispVw, dispVh, false,
                        previewRot, scaleK, tx, ty, rollCorrDeg,
                        inputIsHlg, StabParams.COLOR_NATIVE, 0f, false);
            }
            if (!isGles3 || !ensureBirdPbos(tw, th)) {
                return false;
            }
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4);
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, birdPboIds[slotIndex]);
            GLES30.glReadPixels(0, 0, tw, th, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, 0);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "enqueueBirdThumbnailPbo failed", e);
            return false;
        } finally {
            if (isGles3) {
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0);
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        }
    }

    public boolean readBackBirdThumbnailPbo(int slotIndex, int tw, int th, ByteBuffer outRgba) {
        if (!isGles3 || slotIndex < 0 || slotIndex >= THUMB_PBO_SLOTS || outRgba == null
                || birdPboIds[slotIndex] == 0 || birdPboW != tw || birdPboH != th
                || birdPboBytes <= 0 || outRgba.capacity() < birdPboBytes) {
            return false;
        }
        Buffer mapped = null;
        try {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, birdPboIds[slotIndex]);
            mapped = GLES30.glMapBufferRange(
                    GLES30.GL_PIXEL_PACK_BUFFER, 0, birdPboBytes, GLES30.GL_MAP_READ_BIT);
            if (!(mapped instanceof ByteBuffer)) {
                return false;
            }
            ByteBuffer src = (ByteBuffer) mapped;
            src.position(0);
            src.limit(birdPboBytes);
            outRgba.clear();
            outRgba.put(src);
            outRgba.flip();
            return true;
        } catch (Exception e) {
            Log.w(TAG, "readBackBirdThumbnailPbo failed", e);
            return false;
        } finally {
            if (mapped != null) {
                try {
                    GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER);
                } catch (Exception ignored) {
                }
            }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0);
        }
    }

    public boolean renderBirdThumbnailSync(
            int texId,
            float[] texMatrix,
            float natW,
            float natH,
            float dispVw,
            float dispVh,
            int previewRot,
            float scaleK,
            float tx,
            float ty,
            float rollCorrDeg,
            boolean inputIsHlg,
            int tw,
            int th,
            ByteBuffer outRgba) {
        return renderBirdThumbnailSync(
                texId, texMatrix, natW, natH, dispVw, dispVh,
                previewRot, scaleK, tx, ty, rollCorrDeg, inputIsHlg, tw, th, outRgba,
                false, 90, false, null, null, null, 0);
    }

    public boolean renderBirdThumbnailSync(
            int texId,
            float[] texMatrix,
            float natW,
            float natH,
            float dispVw,
            float dispVh,
            int previewRot,
            float scaleK,
            float tx,
            float ty,
            float rollCorrDeg,
            boolean inputIsHlg,
            int tw,
            int th,
            ByteBuffer outRgba,
            boolean useRsStrips,
            int sensorOrientation,
            boolean swapped,
            float[] stripTx,
            float[] stripTy,
            float[] stripRollDeg,
            int stripCount) {
        if (programId == 0 || outRgba == null || tw <= 0 || th <= 0 || dispVw <= 0f || dispVh <= 0f) {
            return false;
        }
        if (!acquireBirdFbo(tw, th)) {
            return false;
        }
        try {
            GLES20.glViewport(0, 0, tw, th);
            clearFullSurface();
            if (useRsStrips && stripTx != null && stripTy != null && stripRollDeg != null && stripCount > 0) {
                drawRollingShutterStrips(texId, texMatrix, natW, natH,
                        dispVw, dispVh, false,
                        previewRot, sensorOrientation, swapped, scaleK,
                        stripTx, stripTy, stripRollDeg, stripCount,
                        inputIsHlg, StabParams.COLOR_NATIVE, 0f, false);
            } else {
                draw(texId, texMatrix, natW, natH,
                        dispVw, dispVh, dispVw, dispVh, false,
                        previewRot, scaleK, tx, ty, rollCorrDeg,
                        inputIsHlg, StabParams.COLOR_NATIVE, 0f, false);
            }
            outRgba.clear();
            if (isGles3) {
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0);
            }
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 4);
            GLES20.glReadPixels(0, 0, tw, th, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, outRgba);
            outRgba.position(0);
            outRgba.limit(tw * th * 4);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "renderBirdThumbnailSync failed", e);
            return false;
        } finally {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        }
    }

    private void releaseBirdPboOnly() {
        boolean any = false;
        for (int id : birdPboIds) {
            if (id != 0) {
                any = true;
                break;
            }
        }
        if (any) {
            try {
                GLES20.glDeleteBuffers(THUMB_PBO_SLOTS, birdPboIds, 0);
            } catch (Exception ignored) {
            }
        }
        for (int i = 0; i < THUMB_PBO_SLOTS; i++) {
            birdPboIds[i] = 0;
        }
        birdPboW = 0;
        birdPboH = 0;
        birdPboBytes = 0;
    }

    private void releaseBirdFboOnly() {
        if (birdFboId != 0) {
            try {
                GLES20.glDeleteFramebuffers(1, new int[]{birdFboId}, 0);
            } catch (Exception ignored) {
            }
            birdFboId = 0;
        }
        if (birdTexId != 0) {
            try {
                GLES20.glDeleteTextures(1, new int[]{birdTexId}, 0);
            } catch (Exception ignored) {
            }
            birdTexId = 0;
        }
        birdFboW = 0;
        birdFboH = 0;
    }

    public void releaseBirdResources() {
        releaseBirdPboOnly();
        releaseBirdFboOnly();
    }

    public static void drawRedCornerBracketsScissor(
            int encW,
            int encH,
            int glLeft,
            int glBottom,
            int glRight,
            int glTop) {
        if (encW <= 0 || encH <= 0) {
            return;
        }
        int bw = glRight - glLeft;
        int bh = glTop - glBottom;
        if (bw < 6 || bh < 6) {
            return;
        }
        int stroke = Math.max(3, Math.round(Math.min(encW, encH) * 0.0045f));
        int minDim = Math.min(bw, bh);
        int armX = Math.max(stroke * 2, Math.min(bw / 2, Math.round(minDim * 0.26f)));
        int armY = Math.max(stroke * 2, Math.min(bh / 2, Math.round(minDim * 0.26f)));

        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        GLES20.glClearColor(1.0f, 0.231f, 0.188f, 1.0f);

        // Top-left L
        clearScissorRect(glLeft, glTop - stroke, armX, stroke, encW, encH);
        clearScissorRect(glLeft, glTop - armY, stroke, armY, encW, encH);
        // Top-right L
        clearScissorRect(glRight - armX, glTop - stroke, armX, stroke, encW, encH);
        clearScissorRect(glRight - stroke, glTop - armY, stroke, armY, encW, encH);
        // Bottom-left L
        clearScissorRect(glLeft, glBottom, armX, stroke, encW, encH);
        clearScissorRect(glLeft, glBottom, stroke, armY, encW, encH);
        // Bottom-right L
        clearScissorRect(glRight - armX, glBottom, armX, stroke, encW, encH);
        clearScissorRect(glRight - stroke, glBottom, stroke, armY, encW, encH);

        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
    }

    // 5x7 bitmap font rows (MSB=left, 5 bits wide) for video burn-in confidence tag ("BIRD XX%")
    private static final byte[][] BIRD_FONT_GLYPHS = {
            {0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E}, // 0: B
            {0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E}, // 1: I
            {0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11}, // 2: R
            {0x1C, 0x12, 0x11, 0x11, 0x11, 0x12, 0x1C}, // 3: D
            {0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00}, // 4: space
            {0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E}, // 5: 0
            {0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E}, // 6: 1
            {0x0E, 0x11, 0x01, 0x06, 0x08, 0x10, 0x1F}, // 7: 2
            {0x1F, 0x02, 0x04, 0x06, 0x01, 0x11, 0x0E}, // 8: 3
            {0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02}, // 9: 4
            {0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E}, // 10: 5
            {0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E}, // 11: 6
            {0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08}, // 12: 7
            {0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E}, // 13: 8
            {0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C}, // 14: 9
            {0x19, 0x19, 0x02, 0x04, 0x08, 0x13, 0x13}  // 15: %
    };

    private static int birdFontIndex(char c) {
        if (c == 'B') return 0;
        if (c == 'I') return 1;
        if (c == 'R') return 2;
        if (c == 'D') return 3;
        if (c == ' ') return 4;
        if (c >= '0' && c <= '9') return 5 + (c - '0');
        if (c == '%') return 15;
        return 4;
    }

    /**
     * Burns a crisp "BIRD XX%" confidence pill onto the encoded video surface using pure glScissor
     * (no GLSL shader changes), oriented to match totalCcwDeg from preview to encoder surface.
     */
    public static void drawBirdScoreTagScissor(
            int encW,
            int encH,
            int glLeft,
            int glBottom,
            int glRight,
            int glTop,
            float score,
            int totalCcwDeg) {
        if (encW <= 0 || encH <= 0 || score < 0f) {
            return;
        }
        int pct = Math.max(0, Math.min(100, Math.round(score * 100f)));
        String text = "BIRD " + pct + "%";
        int px = Math.max(2, Math.round(Math.min(encW, encH) * 0.0028f));
        int charAdv = 6 * px;
        int padX = 2 * px;
        int padY = 2 * px;
        int textLocalW = text.length() * charAdv - px;
        int tagLocalW = textLocalW + padX * 2;
        int tagLocalH = 7 * px + padY * 2;
        int gap = Math.max(4, px * 2);

        int rot = ((totalCcwDeg % 360) + 360) % 360;
        // Origin (ox, oy) in GL pixel space (bottom-left origin) for local (lx=0, ly=0) at visual top-left of tag
        int ox;
        int oy;
        int bgX, bgY, bgW, bgH;
        if (rot == 90) {
            // Visual right = +GL_Y, visual down = +GL_X; top edge of box is glLeft
            bgW = tagLocalH;
            bgH = tagLocalW;
            bgX = Math.max(2, Math.min(encW - bgW - 2, glLeft - bgW - gap));
            bgY = Math.max(2, Math.min(encH - bgH - 2, glBottom));
            ox = bgX;
            oy = bgY;
        } else if (rot == 180) {
            // Visual right = -GL_X, visual down = +GL_Y; top edge of box is glBottom
            bgW = tagLocalW;
            bgH = tagLocalH;
            bgX = Math.max(2, Math.min(encW - bgW - 2, glRight - bgW));
            bgY = Math.max(2, Math.min(encH - bgH - 2, glBottom - bgH - gap));
            ox = bgX + bgW;
            oy = bgY;
        } else if (rot == 270) {
            // Visual right = -GL_Y, visual down = -GL_X; top edge of box is glRight
            bgW = tagLocalH;
            bgH = tagLocalW;
            bgX = Math.max(2, Math.min(encW - bgW - 2, glRight + gap));
            bgY = Math.max(2, Math.min(encH - bgH - 2, glTop - bgH));
            ox = bgX + bgW;
            oy = bgY + bgH;
        } else {
            // 0 deg: visual right = +GL_X, visual down = -GL_Y; top edge of box is glTop
            bgW = tagLocalW;
            bgH = tagLocalH;
            bgX = Math.max(2, Math.min(encW - bgW - 2, glLeft));
            bgY = Math.max(2, Math.min(encH - bgH - 2, glTop + gap));
            ox = bgX;
            oy = bgY + bgH;
        }

        GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
        // Dark badge background
        GLES20.glClearColor(0.08f, 0.08f, 0.08f, 1.0f);
        clearScissorRect(bgX, bgY, bgW, bgH, encW, encH);

        // Bright red-orange text matching the red tracking bracket
        GLES20.glClearColor(1.0f, 0.27f, 0.22f, 1.0f);
        for (int ci = 0; ci < text.length(); ci++) {
            byte[] rows = BIRD_FONT_GLYPHS[birdFontIndex(text.charAt(ci))];
            int baseLx = padX + ci * charAdv;
            for (int r = 0; r < 7; r++) {
                int bits = rows[r] & 0x1F;
                if (bits == 0) continue;
                int ly = padY + r * px;
                for (int c = 0; c < 5; c++) {
                    if ((bits & (1 << (4 - c))) == 0) continue;
                    int lx = baseLx + c * px;
                    int gx;
                    int gy;
                    if (rot == 90) {
                        gx = ox + ly;
                        gy = oy + lx;
                    } else if (rot == 180) {
                        gx = ox - lx - px;
                        gy = oy + ly;
                    } else if (rot == 270) {
                        gx = ox - ly - px;
                        gy = oy - lx - px;
                    } else {
                        gx = ox + lx;
                        gy = oy - ly - px;
                    }
                    clearScissorRect(gx, gy, px, px, encW, encH);
                }
            }
        }
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
    }

    private static void clearScissorRect(int x, int y, int w, int h, int maxW, int maxH) {
        int x0 = Math.max(0, x);
        int y0 = Math.max(0, y);
        int x1 = Math.min(maxW, x + w);
        int y1 = Math.min(maxH, y + h);
        if (x1 > x0 && y1 > y0) {
            GLES20.glScissor(x0, y0, x1 - x0, y1 - y0);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        }
    }

    public void release() {
        releaseThumbPbo();
        releaseThumbTarget();
        releaseBirdResources();
        deleteLut3d();
        deleteDefaultLut3d();
        if (programId != 0) {
            GLES20.glDeleteProgram(programId);
            programId = 0;
        }
    }

    private static int loadShader(int type, String src) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, src);
        GLES20.glCompileShader(shader);
        int[] compiled = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new RuntimeException("Could not compile shader " + type + ": " + log);
        }
        return shader;
    }

    private static int createProgram(String vs, String fs) {
        int v = loadShader(GLES20.GL_VERTEX_SHADER, vs);
        int f = loadShader(GLES20.GL_FRAGMENT_SHADER, fs);
        int prog = GLES20.glCreateProgram();
        GLES20.glAttachShader(prog, v);
        GLES20.glAttachShader(prog, f);
        GLES20.glLinkProgram(prog);
        int[] linked = new int[1];
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linked, 0);
        if (linked[0] != GLES20.GL_TRUE) {
            String log = GLES20.glGetProgramInfoLog(prog);
            GLES20.glDeleteProgram(prog);
            throw new RuntimeException("Could not link program: " + log);
        }
        GLES20.glDeleteShader(v);
        GLES20.glDeleteShader(f);
        return prog;
    }
}

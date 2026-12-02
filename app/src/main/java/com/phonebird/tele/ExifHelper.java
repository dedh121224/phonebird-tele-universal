package com.phonebird.tele;

import android.graphics.Bitmap;
import android.media.ExifInterface;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class ExifHelper {
    public static final class ShotExif {
        public final int iso;
        public final long exposureTimeNs;
        public final float aperture;
        public final float focalLengthMm;
        public final float equivFocal35mm;
        public final String cameraId;
        public final String slotLabel;
        public final float tcFactor;
        public final float cropZ;
        public final String eisModeLabel;
        public final String colorLabel;
        public final long timestampMs;
        public final int exifOrientation;

        public ShotExif(
                int iso,
                long exposureTimeNs,
                float aperture,
                float focalLengthMm,
                float equivFocal35mm,
                String cameraId,
                String slotLabel,
                float tcFactor,
                float cropZ,
                String eisModeLabel,
                String colorLabel,
                long timestampMs) {
            this(iso, exposureTimeNs, aperture, focalLengthMm, equivFocal35mm,
                    cameraId, slotLabel, tcFactor, cropZ, eisModeLabel, colorLabel,
                    timestampMs, ExifInterface.ORIENTATION_NORMAL);
        }

        public ShotExif(
                int iso,
                long exposureTimeNs,
                float aperture,
                float focalLengthMm,
                float equivFocal35mm,
                String cameraId,
                String slotLabel,
                float tcFactor,
                float cropZ,
                String eisModeLabel,
                String colorLabel,
                long timestampMs,
                int exifOrientation) {
            this.iso = iso;
            this.exposureTimeNs = exposureTimeNs;
            this.aperture = aperture;
            this.focalLengthMm = focalLengthMm;
            this.equivFocal35mm = equivFocal35mm;
            this.cameraId = cameraId != null ? cameraId : "";
            this.slotLabel = slotLabel != null ? slotLabel : "";
            this.tcFactor = tcFactor;
            this.cropZ = cropZ;
            this.eisModeLabel = eisModeLabel != null ? eisModeLabel : "";
            this.colorLabel = colorLabel != null ? colorLabel : "";
            this.timestampMs = timestampMs;
            this.exifOrientation = exifOrientation;
        }
    }

    public static ShotExif withOrientation(ShotExif src, int exifOrientation) {
        if (src == null) return null;
        return new ShotExif(
                src.iso, src.exposureTimeNs, src.aperture, src.focalLengthMm,
                src.equivFocal35mm, src.cameraId, src.slotLabel, src.tcFactor,
                src.cropZ, src.eisModeLabel, src.colorLabel, src.timestampMs,
                exifOrientation);
    }

    public static ShotExif withCropAndEquiv(ShotExif src, float equivFocal35mm, float cropZ) {
        if (src == null) return null;
        return new ShotExif(
                src.iso, src.exposureTimeNs, src.aperture, src.focalLengthMm,
                equivFocal35mm, src.cameraId, src.slotLabel, src.tcFactor,
                cropZ, src.eisModeLabel, src.colorLabel, src.timestampMs,
                src.exifOrientation);
    }

    private ExifHelper() {}

    public static void writeExifToJpegFile(File jpegFile, ShotExif exif) throws IOException {
        writeExifToJpegFile(jpegFile, exif, 0, 0);
    }

    public static void writeExifToJpegFile(File jpegFile, ShotExif exif, int imgW, int imgH) throws IOException {
        if (jpegFile == null || exif == null) return;
        ExifInterface ei = new ExifInterface(jpegFile.getAbsolutePath());
        ei.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(exif.exifOrientation));
        ei.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER);
        ei.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL);
        ei.setAttribute(ExifInterface.TAG_SOFTWARE, "PhoneBird Tele 2.3.6");
        if (imgW > 0 && imgH > 0) {
            String wStr = String.valueOf(imgW);
            String hStr = String.valueOf(imgH);
            ei.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, wStr);
            ei.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, hStr);
            ei.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, wStr);
            ei.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, hStr);
        }

        String dt = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date(exif.timestampMs));
        ei.setAttribute(ExifInterface.TAG_DATETIME, dt);
        ei.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dt);
        ei.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, dt);

        if (exif.iso > 0) {
            ei.setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, String.valueOf(exif.iso));
        }
        if (exif.exposureTimeNs > 0) {
            ei.setAttribute(ExifInterface.TAG_EXPOSURE_TIME,
                    String.format(Locale.US, "%.8f", exif.exposureTimeNs / 1_000_000_000.0));
        }
        if (exif.aperture > 0f) {
            ei.setAttribute(ExifInterface.TAG_F_NUMBER, String.format(Locale.US, "%.2f", exif.aperture));
        }
        if (exif.focalLengthMm > 0f) {
            int num = Math.max(1, Math.round(exif.focalLengthMm * 100f));
            ei.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, num + "/100");
        }
        if (exif.equivFocal35mm > 0f) {
            ei.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
                    String.valueOf(Math.round(exif.equivFocal35mm)));
        }

        String comment = String.format(Locale.US,
                "Slot=%s CamID=%s TC=%.2fx Crop=%.2fx EIS=%s Color=%s",
                exif.slotLabel, exif.cameraId, exif.tcFactor, exif.cropZ, exif.eisModeLabel, exif.colorLabel);
        ei.setAttribute(ExifInterface.TAG_USER_COMMENT, comment);
        ei.saveAttributes();
    }

    public static byte[] buildExifApp1Block(File cacheDir, ShotExif exif) {
        return buildExifApp1Block(cacheDir, exif, 0, 0);
    }

    public static byte[] buildExifApp1Block(File cacheDir, ShotExif exif, int imgW, int imgH) {
        if (cacheDir == null || exif == null) return null;
        File tmp = null;
        try {
            tmp = File.createTempFile("pb_exif_", ".jpg", cacheDir);
            Bitmap tiny = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                tiny.compress(Bitmap.CompressFormat.JPEG, 50, fos);
            } finally {
                tiny.recycle();
            }
            writeExifToJpegFile(tmp, exif, imgW, imgH);
            byte[] jpegBytes = Files.readAllBytes(tmp.toPath());
            return extractApp1ExifBlock(jpegBytes);
        } catch (Exception e) {
            return null;
        } finally {
            if (tmp != null) {
                tmp.delete();
            }
        }
    }

    public static byte[] extractApp1ExifBlock(byte[] jpegBytes) {
        if (jpegBytes == null || jpegBytes.length < 4) return null;
        if ((jpegBytes[0] & 0xFF) != 0xFF || (jpegBytes[1] & 0xFF) != 0xD8) {
            return null;
        }
        int pos = 2;
        while (pos < jpegBytes.length - 1) {
            if ((jpegBytes[pos] & 0xFF) != 0xFF) {
                pos++;
                continue;
            }
            while (pos < jpegBytes.length && (jpegBytes[pos] & 0xFF) == 0xFF) {
                pos++;
            }
            if (pos >= jpegBytes.length) break;
            int marker = jpegBytes[pos] & 0xFF;
            pos++;
            if (marker == 0xD9 || marker == 0xDA) {
                break; // EOI or SOS
            }
            if (marker == 0x00 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                continue;
            }
            if (pos + 2 > jpegBytes.length) break;
            int segLen = ((jpegBytes[pos] & 0xFF) << 8) | (jpegBytes[pos + 1] & 0xFF);
            pos += 2;
            int payloadLen = segLen - 2;
            if (payloadLen < 0 || pos + payloadLen > jpegBytes.length) break;

            if (marker == 0xE1 && payloadLen >= 6
                    && jpegBytes[pos] == 'E'
                    && jpegBytes[pos + 1] == 'x'
                    && jpegBytes[pos + 2] == 'i'
                    && jpegBytes[pos + 3] == 'f'
                    && jpegBytes[pos + 4] == 0
                    && jpegBytes[pos + 5] == 0) {
                byte[] out = new byte[payloadLen];
                System.arraycopy(jpegBytes, pos, out, 0, payloadLen);
                return out;
            }
            pos += payloadLen;
        }
        return null;
    }

    public static byte[] spliceExifApp1IntoJpeg(byte[] rawJpeg, byte[] app1Payload) {
        if (rawJpeg == null || rawJpeg.length < 4
                || (rawJpeg[0] & 0xFF) != 0xFF || (rawJpeg[1] & 0xFF) != 0xD8) {
            return rawJpeg;
        }
        if (app1Payload == null || app1Payload.length < 6 || app1Payload.length + 2 > 0xFFFF) {
            return rawJpeg;
        }
        int segLen = app1Payload.length + 2;
        ByteArrayOutputStream out = new ByteArrayOutputStream(rawJpeg.length + segLen + 4);
        out.write(0xFF);
        out.write(0xD8);

        int pos = 2;
        boolean inserted = false;
        while (pos < rawJpeg.length - 1) {
            if ((rawJpeg[pos] & 0xFF) != 0xFF) {
                break;
            }
            int markerStart = pos;
            while (pos < rawJpeg.length && (rawJpeg[pos] & 0xFF) == 0xFF) {
                pos++;
            }
            if (pos >= rawJpeg.length) {
                pos = markerStart;
                break;
            }
            int marker = rawJpeg[pos] & 0xFF;
            pos++;
            if (marker == 0xD9 || marker == 0xDA || marker == 0x00 || marker == 0x01
                    || (marker >= 0xD0 && marker <= 0xD7)) {
                pos = markerStart;
                break;
            }
            if (pos + 2 > rawJpeg.length) {
                pos = markerStart;
                break;
            }
            int mLen = ((rawJpeg[pos] & 0xFF) << 8) | (rawJpeg[pos + 1] & 0xFF);
            int pLen = mLen - 2;
            if (pLen < 0 || pos + 2 + pLen > rawJpeg.length) {
                pos = markerStart;
                break;
            }
            int payloadOff = pos + 2;
            int nextPos = payloadOff + pLen;

            if (marker == 0xE0 && !inserted) {
                out.write(rawJpeg, markerStart, nextPos - markerStart);
                out.write(0xFF);
                out.write(0xE1);
                out.write((segLen >>> 8) & 0xFF);
                out.write(segLen & 0xFF);
                out.write(app1Payload, 0, app1Payload.length);
                inserted = true;
                pos = nextPos;
                continue;
            }
            if (marker == 0xE1 && pLen >= 6
                    && rawJpeg[payloadOff] == 'E'
                    && rawJpeg[payloadOff + 1] == 'x'
                    && rawJpeg[payloadOff + 2] == 'i'
                    && rawJpeg[payloadOff + 3] == 'f'
                    && rawJpeg[payloadOff + 4] == 0
                    && rawJpeg[payloadOff + 5] == 0) {
                pos = nextPos;
                continue;
            }
            break;
        }

        if (!inserted) {
            out.write(0xFF);
            out.write(0xE1);
            out.write((segLen >>> 8) & 0xFF);
            out.write(segLen & 0xFF);
            out.write(app1Payload, 0, app1Payload.length);
        }
        if (pos < rawJpeg.length) {
            out.write(rawJpeg, pos, rawJpeg.length - pos);
        }
        return out.toByteArray();
    }

    public static byte[] serializeBitmapJpegWithExif(File cacheDir, Bitmap bmp, int quality, ShotExif exif) throws IOException {
        int initCap = Math.max(256 * 1024, (bmp.getWidth() * bmp.getHeight()) / 2);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(initCap);
        if (!bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)) {
            throw new IOException("JPEG 壓縮失敗");
        }
        byte[] rawJpeg = baos.toByteArray();
        if (exif == null || cacheDir == null) {
            return rawJpeg;
        }
        byte[] app1 = buildExifApp1Block(cacheDir, exif, bmp.getWidth(), bmp.getHeight());
        if (app1 != null && app1.length >= 6 && app1.length + 2 <= 0xFFFF) {
            return spliceExifApp1IntoJpeg(rawJpeg, app1);
        }
        File tmp = File.createTempFile("pb_jpg_", ".jpg", cacheDir);
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(rawJpeg);
            }
            writeExifToJpegFile(tmp, exif, bmp.getWidth(), bmp.getHeight());
            return Files.readAllBytes(tmp.toPath());
        } finally {
            tmp.delete();
        }
    }
}

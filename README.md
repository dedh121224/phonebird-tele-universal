**English** | [繁體中文](README.zh-TW.md)

# PhoneBird Tele Universal

> **A universal electronic image stabilization (EIS) camera app designed for Android smartphones with external teleconverters (add-on telephoto lenses).**  
> Compatibility: Android 12+ (API 31+), supporting **vivo, Samsung, Xiaomi, OPPO, Google Pixel**, and other devices equipped with Camera2 API and a gyroscope.

---

## Core Features

- **Teleconverter-Specific Electronic Image Stabilization (Core Focus)**
  - **400Hz Real-Time Gyro Compensation**: Calculates precise displacement compensation based on live focal length × teleconverter magnification (`TC 0.5x–30x`), significantly suppressing telephoto micro-jitter when using external lenses.
  - **Advanced Stabilization Pipeline**: Supports 2nd-order critically damped path smoothing (Responsive / Balanced / Smooth), 16/32/64-strip line-by-line Rolling Shutter correction, horizon Roll lock, and optical-flow hybrid stabilization.
  - **Custom Teleconverter Presets**: Freely edit frequently used magnification presets (e.g., `1.0x / 1.7x / 3.5x`), with automatic reset when switching back to the wide or main lens.
- **Cross-Brand Dynamic Lens Detection (`LensCatalog`)**
  - Automatically scans rear logical and physical Camera2 lenses on startup, sorting by 35mm equivalent focal length, deduplicating, and dynamically building the bottom focal-length switcher bar.
  - Supports direct physical camera access (`ACCESS_PHYSICAL_ID`) and logical multi-camera zoom (`ACCESS_LOGICAL_ZOOM`). If a vendor ROM blocks third-party access to physical camera IDs, it **automatically falls back to logical multi-camera zoom** to prevent crashes or black screens.
  - Hardware OIS, RAW, HLG10, FPS ranges, and high-frequency gyroscope capabilities are dynamically probed with safe fallback protections.
- **Minimalist & Reliable Architecture (KISS Principle)**
  - Removed secondary/dual-recording camera modules prone to vendor HAL compatibility issues, focusing purely on single-main-camera stabilization reliability.
  - Streamlined bird AI tracking to a lightweight **YOLO11n (320)** Stage-1 detector + optional Stage-2 **Bird-Eye Pose** keypoint precision focus (removed YOLOv8n to reduce APK size and simplify configuration).
- **Pro Shooting & Diagnostic Tools**
  - Manual ISO / Shutter Speed / EV / Focus Peaking & Distance Scale, single-frame & multi-frame denoising / HDR+ (YUV / RAW / GPU-accelerated), and `.cube` 3D LUT loading.
  - Built-in **Camera & Sensor Diagnostics (`DiagActivity`)** to export the locally detected lens catalog and Camera2 capability report with one tap.

---

## Installation

1. Go to the **[Releases](../../releases)** page of this repository and download the latest APK (e.g., `phonebird-tele-universal-v1.0.0.apk`).
2. Open the file on your Android device and allow installation from unknown sources.
3. Grant **Camera permission** on first launch. The app will automatically scan your rear cameras and generate the corresponding focal-length buttons.

> If you want to re-scan your lenses later, go to **Settings → Lens Slot Settings** and tap **Auto-Detect Lenses**.

---

## Building from Source

Requirements: JDK 17, Android SDK (Platform 35 / Build-Tools 35+).

```bash
# Run all JVM unit tests
./gradlew testDebugUnitTest

# Build an installable Release APK (automatically signs with debug key if keystore.properties is absent)
./gradlew assembleRelease
```

The output APK is located at: `app/build/outputs/apk/release/app-release.apk`.

To sign with your own release key, create a `keystore.properties` file in the project root (already ignored by `.gitignore`; do not commit to Git):

```properties
storeFile=path/to/your-release.jks
storePassword=your-store-password
keyAlias=your-key-alias
keyPassword=your-key-password
```

---

## License & Non-Commercial Notice

**This project and its pre-compiled APK releases are strictly for personal, academic research, and non-commercial use only. Any form of commercial use is strictly prohibited.**

| Component | License | Description |
| :--- | :--- | :--- |
| Overall Project & Pre-compiled APKs | **CC BY-NC-SA 4.0 (Non-Commercial)** | See [`LICENSE`](LICENSE) for details |
| Bird-Eye Keypoint Tracking Model (`bird_detector_eye_pose.tflite`) | **Non-Commercial Only** | Strictly prohibited from commercial use, paid software integration, or resale |
| Bird Detection Model (`bird_detector_yolo11n.tflite`) | **Ultralytics AGPL-3.0** | Derivative or commercial use requires AGPL-3.0 compliance or an Ultralytics commercial license |
| TensorFlow Lite / AndroidX HeifWriter | **Apache License 2.0** | Third-party open-source libraries |

Please refer to [`LICENSE`](LICENSE) for full terms.
# PhoneBird Tele Universal — AGENTS.md

## 1. 建置、測試與 APK 指令
- **Linux / macOS**：
  `./gradlew testDebugUnitTest assembleRelease --console=plain`
- **Windows (PowerShell)**：
  `.\gradlew.bat testDebugUnitTest assembleRelease --console=plain`

## 2. 專案定位與設計原則（KISS）
- **通用 Android 增距鏡防抖相機**：支援所有 Android 12+（API 31+）具備 Camera2 與陀螺儀之機型（vivo、Samsung、Xiaomi、OPPO、Pixel 等）。
- **動態鏡頭偵測（`LensCatalog.java`）**：不得硬編碼特定機型的 Camera ID、焦距或 OIS 狀態；全部由 Camera2 `CameraCharacteristics` 動態探測，並在實體 ID 無法直開時自動退回邏輯多攝縮放。
- **極簡範圍**：不維護副鏡頭／雙錄模組；鳥追第一階段僅保留 YOLO11n（`bird_detector_yolo11n.tflite`）與第二階段鳥眼關鍵點模型（`bird_detector_eye_pose.tflite`）。
- **核心防抖保護**：修改任何防抖邏輯時，須確保 `StabMathTest`、`LensCatalogTest`、`RawPipelineTest`、`CubeLutTest` 全部通過。
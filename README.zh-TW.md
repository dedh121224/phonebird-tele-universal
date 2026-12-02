# PhoneBird Tele Universal（通用版長焦增距鏡防抖相機）

> **專為 Android 手機外接增距鏡（Teleconverter / 外掛長焦鏡頭）設計的通用型防抖相機 App**  
> 適用機型：Android 12+（API 31+），支援 **vivo、Samsung、Xiaomi、OPPO、Google Pixel** 等支援 Camera2 API 與陀螺儀之機型。

---

## 核心特色

- **增距鏡專屬電子防抖（Core Focus）**
  - **400Hz 陀螺儀即時補償**：依據實時焦距 × 增距鏡倍率（TC 0.5x–30x）計算精準位移補償，大幅抑制外掛增距鏡後的長焦微震。
  - **高階防抖模組**：支援二階臨界阻尼路徑平滑（靈敏／均衡／柔順）、16/32/64 條帶捲簾快門（Rolling Shutter）逐行補償、水平 Roll 鎖定，以及光流視覺混合防抖。
  - **自訂增距鏡倍率預設**：支援自由編輯常用倍率（如 `1.0x / 1.7x / 3.5x`），切換廣角／主鏡時自動歸位。
- **跨廠牌動態鏡頭偵測（`LensCatalog`）**
  - 啟動時自動掃描裝置 Camera2 後置邏輯與實體鏡頭，依 35mm 等效焦距自動排序、去重並動態建立底部鏡頭切換列。
  - 支援實體直開（`ACCESS_PHYSICAL_ID`）與邏輯多攝縮放（`ACCESS_LOGICAL_ZOOM`）；若特定品牌 ROM 封鎖第三方直開實體鏡頭 ID，將**自動退回邏輯多攝縮放**以防止閃退或黑畫面。
  - 硬體 OIS、RAW、HLG10、FPS 範圍、高頻陀螺儀皆採動態能力偵測與安全退回保護。
- **極簡可靠設計（KISS 原則）**
  - 移除易引發各廠牌 HAL 相容性問題的副鏡頭／雙錄模組，專注單一主鏡頭的防抖穩定度。
  - 鳥類 AI 追蹤精簡為單一輕量 **YOLO11n (320)** 第一階段偵測 ＋ 可選配第二階段 **鳥眼關鍵點精準對焦（Bird-Eye Pose）**（已移除 YOLOv8n 以縮減 APK 體積與簡化設定）。
- **專業拍攝與診斷工具**
  - 手動 ISO / 快門 / EV / 對焦尺規、單張與多幀降噪／HDR+（YUV / RAW / GPU 加速）、`.cube` 3D LUT 載入。
  - 內建「相機與感測器診斷頁（`DiagActivity`）」，一鍵匯出本機動態偵測到的鏡頭目錄與 Camera2 特性報告。

---

## 安裝方式

1. 前往本專案的 **[Releases](../../releases)** 頁面下載最新版 APK（例如 `phonebird-tele-universal-v1.0.0.apk`）。
2. 在 Android 手機上開啟並允許安裝未知來源應用程式。
3. 首次開啟時請授予**相機權限**，App 將自動掃描您手機的後置鏡頭並建立對應焦段按鈕。

> 若您在「設定 → 鏡頭槽位設定」中想重新偵測鏡頭，點擊「自動偵測鏡頭」即可重新掃描。

---

## 從原始碼建置

需求環境：JDK 17、Android SDK（Platform 35 / Build-Tools 35+）。

```bash
# 執行全部 JVM 單元測試
./gradlew testDebugUnitTest

# 建置可安裝 Release APK（若無 keystore.properties 則自動以 debug 金鑰簽章）
./gradlew assembleRelease
```

產出 APK 位於：`app/build/outputs/apk/release/app-release.apk`。

若需使用正式簽章金鑰，請於專案根目錄建立 `keystore.properties`（已被 `.gitignore` 忽略，請勿提交至 Git）：

```properties
storeFile=path/to/your-release.jks
storePassword=your-store-password
keyAlias=your-key-alias
keyPassword=your-key-password
```

---

## 授權條款與禁止商用聲明（License & Non-Commercial Notice）

**本專案與其釋出之預編譯 APK 僅供個人、學術研究與非商業用途使用，嚴格禁止任何形式之商業使用（Non-Commercial Only）。**

| 元件 | 授權條款 | 說明 |
| :--- | :--- | :--- |
| 本專案整體發行（含預編譯 APK） | **CC BY-NC-SA 4.0（禁止商用）** | 詳見 [`LICENSE`](LICENSE) |
| 鳥眼關鍵點追蹤模型（`bird_detector_eye_pose.tflite`） | **禁止商用（Non-Commercial）** | 嚴禁任何商業用途、付費軟體整合或轉售 |
| 鳥類偵測模型（`bird_detector_yolo11n.tflite`） | **Ultralytics AGPL-3.0** | 衍生或商用須遵守 AGPL-3.0 或取得 Ultralytics 商業授權 |
| TensorFlow Lite / AndroidX HeifWriter | **Apache License 2.0** | 第三方開源函式庫 |

詳細條款請參閱 [`LICENSE`](LICENSE)。

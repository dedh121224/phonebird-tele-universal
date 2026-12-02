package com.phonebird.tele;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Insets;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.Size;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.OrientationEventListener;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity implements SurfaceHolder.Callback {
    private static final int REQ_CAMERA = 1001;
    private static final int REQ_PICK_LUT = 1002;

    private static final String STATE_DRAWER_OPEN = "drawer_open";
    private static final String STATE_LAST_URI = "last_uri";
    private static final String STATE_LAST_MIME = "last_mime";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();

    private Prefs prefs;
    private StabParams params;
    private FrameMeta frameMeta;
    private LumaMeter lumaMeter;
    private PhotoSaver photoSaver;
    private GyroStabilizer gyro;
    private RenderThread renderThread;
    private CameraController cameraController;
    private CameraController.CameraCapabilitiesInfo capsInfo;
    private CubeLut loadedLut;

    private DisplayManager displayManager;
    private DisplayManager.DisplayListener displayListener;
    private OrientationEventListener orientationEventListener;
    private volatile int physicalDeviceOrientDeg = 0;
    private volatile boolean physicalOrientObserved = false;

    private SurfaceView surfaceView;
    private OverlayView overlayView;
    private View flashOverlay;
    private LinearLayout permissionPanel;
    private FrameLayout drawerContainer;
    private Button btnCloseDrawer;
    private ScrollView tuningDrawer;

    // Mode-specific & shared top buttons
    private Button btnPhotoAspect;
    private Button btnPhotoRes;
    private Button btnPhotoFormat;
    private Button btnPhotoStack;
    private Button btnPhotoEngine;
    private Button btnPhotoZsl;
    private Button btnVideoAspect;
    private Button btnVideoRes;
    private Button btnVideoSample;
    private Button btnVideoFps;
    private Button btnVideoCodec;
    private Button btnTopNr;

    // Lens cycling controls
    private LinearLayout lensBarContainer;
    private final java.util.List<Button> dynamicLensButtons = new java.util.ArrayList<>();
    private LensCatalog.DeviceProfile lastBuiltProfile = null;

    // Quick controls
    private Button btnTcPicker;
    private Button btnEisMode;
    private Button btnAeLock;
    private Button btnAfLock;
    private Button btnOverlayToggle;
    private Button btnTuningDrawer;
    private Button btnDiag;
    private boolean aeLockedState = false;
    private boolean afLockedState = false;

    // Mode & Primary action & Gallery
    private Button btnModePhoto;
    private Button btnModeVideo;
    private Button btnBirdTrackToggle;
    private Button btnPrimaryAction;
    private ImageButton btnGalleryThumb;
    private TextView tvQueueBadge;
    private TextView tvCropBadge;

    // OPPO Master-Mode Pro Parameter Strip & Ruler Dial
    private static final int PRO_NONE = 0;
    private static final int PRO_ISO = 1;
    private static final int PRO_SHUTTER = 2;
    private static final int PRO_EV = 3;
    private static final int PRO_AF = 4;
    private int activeProPanel = PRO_NONE;
    private Button btnProReset;
    private LinearLayout llProIso;
    private LinearLayout llProShutter;
    private LinearLayout llProEv;
    private LinearLayout llProAf;
    private TextView tvProIsoLabel;
    private TextView tvProIsoVal;
    private TextView tvProShutterLabel;
    private TextView tvProShutterVal;
    private TextView tvProEvLabel;
    private TextView tvProEvVal;
    private TextView tvProAfLabel;
    private TextView tvProAfVal;
    private LinearLayout proDialPanel;
    private View proStripBar;
    private TextView tvDialValue;
    private Button btnDialInput;
    private Button btnDialClose;
    private Button btnDialAuto;
    private ProRulerView proRuler;
    private boolean isAdjustingEvDrag = false;
    private float evDragStartBias = 0f;
    private boolean pendingDismissDialOnUp = false;
    private final int[] tmpLocOnScreen = new int[2];

    // Tuning drawer widgets
    private TextView tvEisDisabledHint;
    private TextView tvCropLabel;
    private SeekBar seekCropZ;
    private TextView tvCompLabel;
    private Button btnCompResidual;
    private Button btnCompFull;
    private TextView tvGainLabel;
    private SeekBar seekGain;
    private TextView tvOffsetLabel;
    private SeekBar seekOffset;
    private CheckBox cbInvertX;
    private CheckBox cbInvertY;
    private CheckBox cbInvertRoll;
    private CheckBox cbRollEnabled;
    private Button btnRollStrengthLow;
    private Button btnRollStrengthMid;
    private Button btnRollStrengthHigh;
    private CheckBox cbEisDampedBias;
    private TextView tvEisDampingLabel;
    private Button btnEisDampingResponsive;
    private Button btnEisDampingBalanced;
    private Button btnEisDampingCinematic;
    private CheckBox cbEisRsStrips;
    private Button btnEisRs16;
    private Button btnEisRs32;
    private Button btnEisRs64;
    private CheckBox cbEisVisualHybrid;
    private TextView tvBirdTrackTierLabel;
    private Button btnBirdTierEco;
    private Button btnBirdTierBalanced;
    private Button btnBirdTierPerf;
    private CheckBox cbBirdEyePose;
    private Button btnBirdConf25;
    private Button btnBirdConf35;
    private Button btnBirdConf50;
    private Button btnBirdConf60;
    private Button btnBirdConf75;
    private Button btnBirdResAuto;
    private Button btnBirdRes320;
    private Button btnBirdRes416;
    private Button btnBirdRes640;
    private Button btnBirdClassMode;
    private TextView tvBirdRuntimeStatus;
    private CheckBox cbBirdTrackPredict;
    private CheckBox cbBirdFlightPredict;
    private CheckBox cbBirdTrackBurnIn;
    private BirdTracker birdTracker;

    // Quality & Color LUT widgets
    private Button btnEdgeMode;
    private Button btnNrMode;
    private Button btnColorNative;
    private Button btnColorMaster;
    private Button btnColorLut;
    private Button btnImportLut;
    private TextView tvLutName;
    private TextView tvLutStrength;
    private SeekBar seekLutStrength;
    private CheckBox cbApplyLutPhoto;
    private CheckBox cbVideoHlg10;

    // Video bitrate tier & secondary camera settings
    private Button btnBitrateStd;
    private Button btnBitrateHigh;
    private Button btnBitrateUltra;

    // Slot config
    private TextView tvSlotConfigTitle;
    private Button btnAccessLogical;
    private Button btnAccessPhysical;
    private EditText etSlotZoom;
    private EditText etSlotFocal;
    private Button btnApplySlot;
    private EditText etSlotPhysId;
    private Button btnPickPhysId;
    private Button btnRescanLenses;
    private Button btnCustomTcPresets;

    // Camera settings
    private Button btnFpsToggle;
    private Button btnRotOverride;
    private CheckBox cbPhotoPreview720p;
    private CheckBox cbPreviewSupersample;
    private CheckBox cbOisEnabled;
    private Button btnVideoStabMode;
    private CheckBox cbSuperRes25Mp;
    private CheckBox cbFastGpuMerge;
    private Button btnRawQueueLimit;
    private Button btnZslWarmTimeout;
    private Button btnSaveOrigOnly;
    private Button btnSaveCropOnly;
    private Button btnSaveBoth;
    private TextView tvEvLabel;
    private SeekBar seekEv;

    private boolean isUpdatingUi = false;
    private boolean isRecording = false;
    private boolean isCapturingRaw = false;
    private boolean drawerPausedPreview = false;
    private int pendingRawJobs = 0;
    private long recStartMs = 0L;
    private boolean hasManualSensor = false;
    private float minFocusDistance = 0f;
    private Object api33BackCallback = null;

    private Uri lastSavedUri = null;
    private String lastSavedMime = "image/jpeg";
    private Bitmap lastThumbBitmap = null;

    private final PhotoSaver.QueueListener photoQueueListener = count -> mainHandler.post(() -> {
        if (isFinishing() || isDestroyed()) return;
        pendingRawJobs = count;
        updateQueueBadgeUi();
        updatePrimaryActionUi();
    });

    private final PhotoSaver.SaveCallback photoSaveResultListener = (success, message, media) -> mainHandler.post(() -> {
        if (isFinishing() || isDestroyed()) return;
        if (media != null) {
            updateGalleryThumb(media.uri, media.mimeType, media.thumbnail);
        }
        if (!success && message != null && !message.isEmpty()) {
            Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
        }
    });

    private final Runnable recTimerTick = new Runnable() {
        @Override
        public void run() {
            if (!isRecording || btnPrimaryAction == null) return;
            long sec = Math.max(0L, (SystemClock.uptimeMillis() - recStartMs) / 1000L);
            btnPrimaryAction.setText(String.format(Locale.US, "■ 停止\n%02d:%02d", sec / 60L, sec % 60L));
            mainHandler.postDelayed(this, 500L);
        }
    };

    private final Runnable liveReadoutTick = new Runnable() {
        @Override
        public void run() {
            refreshLiveProReadouts();
            mainHandler.postDelayed(this, 200L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        View rootContainer = findViewById(R.id.root_container);
        if (rootContainer != null) {
            rootContainer.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.displayCutout() | WindowInsets.Type.systemBars());
                v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }

        prefs = new Prefs(this);
        params = prefs.loadSnapshot();
        frameMeta = new FrameMeta();
        lumaMeter = new LumaMeter();
        photoSaver = PhotoSaver.getInstance(this);

        bindViews();
        setupListeners();
        syncUiFromParams();

        if (savedInstanceState != null) {
            if (savedInstanceState.getBoolean(STATE_DRAWER_OPEN, false)) {
                setDrawerVisible(true);
            }
            String u = savedInstanceState.getString(STATE_LAST_URI);
            String m = savedInstanceState.getString(STATE_LAST_MIME);
            if (u != null && !u.isEmpty()) {
                lastSavedUri = Uri.parse(u);
                lastSavedMime = m != null ? m : "image/jpeg";
                loadThumbForUriAsync(lastSavedUri, lastSavedMime);
            }
        }
        if (lastSavedUri == null) {
            loadLatestGalleryMediaAsync();
        }
        if (!params.lutFilePath.isEmpty()) {
            loadSavedLutAsync(params.lutFilePath);
        }

        displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        displayListener = new DisplayManager.DisplayListener() {
            @Override
            public void onDisplayAdded(int displayId) {}
            @Override
            public void onDisplayRemoved(int displayId) {}
            @Override
            public void onDisplayChanged(int displayId) {
                syncOrientationState();
            }
        };
        orientationEventListener = new OrientationEventListener(this) {
            @Override
            public void onOrientationChanged(int orientation) {
                if (orientation == ORIENTATION_UNKNOWN) return;
                int prev = physicalDeviceOrientDeg;
                int next = snapOrientationWithHysteresis(orientation, prev, physicalOrientObserved);
                if (!physicalOrientObserved || next != prev) {
                    physicalOrientObserved = true;
                    physicalDeviceOrientDeg = next;
                    if (renderThread != null && !isRecording) {
                        syncOrientationState();
                    }
                }
            }
        };

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(
                        new String[]{Manifest.permission.CAMERA, Manifest.permission.POST_NOTIFICATIONS},
                        REQ_CAMERA);
            } else {
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_DRAWER_OPEN, drawerContainer != null && drawerContainer.getVisibility() == View.VISIBLE);
        if (lastSavedUri != null) {
            outState.putString(STATE_LAST_URI, lastSavedUri.toString());
            outState.putString(STATE_LAST_MIME, lastSavedMime);
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (drawerContainer != null && drawerContainer.getVisibility() == View.VISIBLE) {
            setDrawerVisible(false);
            return;
        }
        if (activeProPanel != PRO_NONE) {
            dismissProDialIfOpen();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_CAMERA) {
            if (event != null && event.getRepeatCount() == 0) {
                if (drawerContainer != null && drawerContainer.getVisibility() == View.VISIBLE) {
                    return true;
                }
                performPrimaryAction();
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_CAMERA) {
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private void performPrimaryAction() {
        if (params.captureMode == StabParams.MODE_VIDEO) {
            if (isRecording) {
                stopRecordingInternal();
            } else {
                startRecordingInternal();
            }
        } else {
            if (cameraController != null) {
                boolean needBusyGuard = params.isRawPipelineMode()
;
                if (isCapturingRaw || (params.isRawPipelineMode() && pendingRawJobs >= params.rawQueueLimit)) {
                    return;
                }
                if (needBusyGuard) {
                    isCapturingRaw = true;
                    updatePrimaryActionUi();
                }
                triggerCaptureFlash();
                cameraController.takePhoto();
            }
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (activeProPanel != PRO_NONE) {
                boolean insideDial = isPointInsideView(proDialPanel, ev.getRawX(), ev.getRawY());
                boolean insideStrip = isPointInsideView(proStripBar, ev.getRawX(), ev.getRawY());
                pendingDismissDialOnUp = !(insideDial || insideStrip);
            } else {
                pendingDismissDialOnUp = false;
            }
        }
        boolean handled = super.dispatchTouchEvent(ev);
        if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                && pendingDismissDialOnUp) {
            pendingDismissDialOnUp = false;
            dismissProDialIfOpen();
        }
        return handled;
    }

    private boolean isPointInsideView(View v, float rawX, float rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getHeight() <= 0) {
            return false;
        }
        v.getLocationOnScreen(tmpLocOnScreen);
        int x = tmpLocOnScreen[0];
        int y = tmpLocOnScreen[1];
        return rawX >= x && rawX <= (x + v.getWidth())
                && rawY >= y && rawY <= (y + v.getHeight());
    }

    private void dismissProDialIfOpen() {
        if (activeProPanel != PRO_NONE) {
            activeProPanel = PRO_NONE;
            syncProStripAndDialUi();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        }
    }

    private void hideSystemBars() {
        WindowInsetsController ctrl = getWindow().getInsetsController();
        if (ctrl != null) {
            ctrl.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            ctrl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        if (photoSaver != null) {
            photoSaver.setAppInForeground(true);
            photoSaver.setQueueListener(photoQueueListener);
            photoSaver.setSaveResultListener(photoSaveResultListener);
            pendingRawJobs = photoSaver.getPendingRawJobCount();
            updateQueueBadgeUi();
            updatePrimaryActionUi();
            PhotoSaver.SavedMedia latest = photoSaver.getLatestSavedMedia();
            if (latest != null && latest.uri != null) {
                if (latest.thumbnail != null && !latest.thumbnail.isRecycled()) {
                    updateGalleryThumb(latest.uri, latest.mimeType, latest.thumbnail);
                } else {
                    lastSavedUri = latest.uri;
                    lastSavedMime = latest.mimeType != null ? latest.mimeType : "image/jpeg";
                    loadThumbForUriAsync(lastSavedUri, lastSavedMime);
                }
            }
        }
        if (displayManager != null && displayListener != null) {
            displayManager.registerDisplayListener(displayListener, mainHandler);
        }
        if (orientationEventListener != null && orientationEventListener.canDetectOrientation()) {
            orientationEventListener.enable();
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permissionPanel.setVisibility(View.VISIBLE);
            return;
        }
        permissionPanel.setVisibility(View.GONE);
        startPipeline();
        syncOrientationState();
        if (drawerContainer != null && drawerContainer.getVisibility() == View.VISIBLE) {
            applyDrawerPreviewPauseState(true);
        } else {
            mainHandler.removeCallbacks(liveReadoutTick);
            mainHandler.post(liveReadoutTick);
        }
    }

    @Override
    protected void onPause() {
        mainHandler.removeCallbacks(liveReadoutTick);
        if (photoSaver != null) {
            photoSaver.setQueueListener(null);
            photoSaver.setSaveResultListener(null);
            photoSaver.setAppInForeground(false);
        }
        if (orientationEventListener != null) {
            orientationEventListener.disable();
        }
        if (displayManager != null && displayListener != null) {
            displayManager.unregisterDisplayListener(displayListener);
        }
        stopPipeline();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        unregisterBackCallback();
        bgExecutor.shutdown();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA) {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                permissionPanel.setVisibility(View.GONE);
                prefs.ensureAutoConfigured(this, false);
                params = prefs.loadSnapshot();
                rebuildDynamicLensBar();
                startPipeline();
            } else {
                permissionPanel.setVisibility(View.VISIBLE);
                Toast.makeText(this, "未授權相機權限，無法預覽與拍照", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_LUT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importCubeLutFromUri(data.getData());
        }
    }

    private void startPipeline() {
        if (renderThread != null) return;
        prefs.ensureAutoConfigured(this, false);
        params = prefs.loadSnapshot();
        syncUiFromParams();

        gyro = new GyroStabilizer(this, params);
        gyro.start();

        birdTracker = new BirdTracker(this, new BirdTracker.Listener() {
            @Override
            public void onTrackUpdated(BirdTrackCore.TrackSnapshot snapshot, boolean targetTimedOutClear) {
                OverlayView ov = overlayView;
                RenderThread rt = renderThread;
                boolean hasContent = snapshot != null && (snapshot.hasPrimary || snapshot.candidates.length > 0);
                if (ov != null && (!hasContent || snapshot.captureRealtimeNs <= 0L || rt == null)) {
                    ov.setBirdTrackState(params.birdTrackEnabled, snapshot, frameMeta.afState);
                }
                CameraController cc = cameraController;
                if (cc != null) {
                    if (snapshot != null && snapshot.hasPrimary) {
                        cc.updateBirdTrackingAf(snapshot, false);
                    } else if (targetTimedOutClear) {
                        cc.clearBirdTrackingAf();
                    }
                }
            }

            @Override
            public void onDetectorError(String message) {
                mainHandler.post(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
            }

            @Override
            public void onRuntimeStatusChanged(BirdTracker.RuntimeStatus status) {
                // HUD pulls runtime status lazily only when HUD is visible; Settings updates only on main thread
                mainHandler.post(() -> updateBirdRuntimeStatusUi(status));
            }
        });

        renderThread = new RenderThread(params, gyro, frameMeta, overlayView, new RenderThread.Listener() {
            @Override
            public void onSurfaceTextureReady(SurfaceTexture st) {
                mainHandler.post(() -> {
                    if (cameraController != null) {
                        cameraController.setSurfaceTexture(st);
                    }
                });
            }

            @Override
            public void onRecordingStopped(VideoRecorder.SavedVideoResult result) {
                mainHandler.post(() -> {
                    isRecording = false;
                    mainHandler.removeCallbacks(recTimerTick);
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    updatePrimaryActionUi();
                    showPrimaryVideoSavedToast(result);
                });
            }

            @Override
            public void onRecordingError(String message) {
                mainHandler.post(() -> {
                    isRecording = false;
                    mainHandler.removeCallbacks(recTimerTick);
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                    updatePrimaryActionUi();
                    showPrimaryVideoSavedToast(null);
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                });
            }
        });
        syncOrientationState();
        if (loadedLut != null) {
            renderThread.setLut(loadedLut);
        }
        renderThread.setBirdTracker(birdTracker);
        renderThread.start();

        cameraController = new CameraController(
                this,
                params,
                frameMeta,
                lumaMeter,
                gyro,
                renderThread,
                photoSaver,
                new CameraController.Callback() {
                    @Override
                    public void onToast(String msg) {
                        mainHandler.post(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
                    }

                    @Override
                    public void onFallbackHighSpeedTo60() {
                        mainHandler.post(() -> {
                            prefs.setVideoFps(60);
                            pushParams(false);
                        });
                    }

                    @Override
                    public void onCameraOpenedInfo(CameraController.CameraCapabilitiesInfo info) {
                        mainHandler.post(() -> {
                            capsInfo = info;
                            hasManualSensor = info.hasManualSensor;
                            minFocusDistance = info.minFocusDistance;
                            boolean changed = false;
                            if (!info.hasManualSensor && params.usesManualSensorExposure()) {
                                prefs.setIsoAuto(true);
                                prefs.setShutterAuto(true);
                                changed = true;
                            }
                            if (info.minFocusDistance <= 0f && params.manualFocus) {
                                prefs.setManualFocus(false);
                                changed = true;
                            }
                            if (changed) {
                                pushParams(false);
                            } else {
                                syncUiFromParams();
                            }
                        });
                    }

                    @Override
                    public void onLensRuntimeStatus(String openId, String activePhysicalId, float focalLengthMm, float zoomRatio, boolean isPhysicalDirect) {
                    }

                    @Override
                    public void onCaptureBusyChanged(boolean capturing) {
                        mainHandler.post(() -> {
                            isCapturingRaw = capturing;
                            if (photoSaver != null) {
                                pendingRawJobs = photoSaver.getPendingRawJobCount();
                            }
                            updateQueueBadgeUi();
                            updatePrimaryActionUi();
                        });
                    }

                    @Override
                    public void onPhotoSaved(boolean success, String message, PhotoSaver.SavedMedia media) {
                        mainHandler.post(() -> {
                            if (media != null) {
                                updateGalleryThumb(media.uri, media.mimeType, media.thumbnail);
                            }
                            if (!success && message != null && !message.isEmpty()) {
                                Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                            }
                        });
                    }

                    @Override
                    public void onHighSpeedRecordingStopped(VideoRecorder.SavedVideoResult result) {
                        mainHandler.post(() -> {
                            isRecording = false;
                            mainHandler.removeCallbacks(recTimerTick);
                            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                            updatePrimaryActionUi();
                            if (result != null) {
                                updateGalleryThumb(result.uri, result.mimeType, result.thumbnail);
                                Toast.makeText(MainActivity.this,
                                        "已儲存高速影片 DCIM/Camera/" + result.displayName, Toast.LENGTH_SHORT).show();
                            } else {
                                Toast.makeText(MainActivity.this, "高速錄影結束（無有效影格）", Toast.LENGTH_SHORT).show();
                            }
                        });
                    }

                    @Override
                    public void onHighSpeedRecordingError(String message) {
                        mainHandler.post(() -> {
                            isRecording = false;
                            mainHandler.removeCallbacks(recTimerTick);
                            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                            updatePrimaryActionUi();
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                        });
                    }

                    @Override
                    public void onLockStateChanged(boolean aeLocked, boolean afLocked) {
                        mainHandler.post(() -> {
                            aeLockedState = aeLocked;
                            afLockedState = afLocked;
                            if (overlayView != null) {
                                overlayView.setLockIndicators(aeLocked, afLocked);
                            }
                            syncLockButtonsUi();
                        });
                    }

                    @Override
                    public void onZslRuntimeStateChanged(boolean warm) {
                        mainHandler.post(() -> updateZslButtonUi());
                    }
                });
        if (loadedLut != null) {
            cameraController.setActiveLut(loadedLut);
        }
        if (overlayView != null) {
            overlayView.setBirdTracker(birdTracker);
        }
        cameraController.setBirdTracker(birdTracker);
        birdTracker.configure(
                params.birdTrackEnabled,
                params.birdTrackTier,
                params.birdTrackPredictEnabled,
                prefs.isBirdFlightPredictEnabled(),
                BirdTrackCore.MODEL_YOLO11N,
                prefs.getBirdInputRes(),
                prefs.getBirdClassMode(),
                prefs.isBirdEyePoseEnabled(),
                prefs.getBirdMinScore());
        cameraController.start();

        SurfaceHolder holder = surfaceView.getHolder();
        if (holder.getSurface() != null && holder.getSurface().isValid()) {
            renderThread.setDisplaySurface(holder.getSurface());
            int w = surfaceView.getWidth();
            int h = surfaceView.getHeight();
            if (w > 0 && h > 0) {
                renderThread.setDisplaySize(w, h);
            }
        }
    }

    private void stopPipeline() {
        drawerPausedPreview = false;
        if (isRecording) {
            stopRecordingInternal();
        }
        if (cameraController != null) {
            cameraController.stop();
            cameraController = null;
        }
        isCapturingRaw = false;
        updatePrimaryActionUi();
        aeLockedState = false;
        afLockedState = false;
        if (overlayView != null) {
            overlayView.setLockIndicators(false, false);
            overlayView.setBirdTrackState(false, BirdTrackCore.TrackSnapshot.EMPTY, -1);
        }
        if (renderThread != null) {
            renderThread.setBirdTracker(null);
        }
        if (birdTracker != null) {
            birdTracker.releaseBlocking();
            birdTracker = null;
        }
        if (gyro != null) {
            gyro.stop();
            gyro = null;
        }
        if (renderThread != null) {
            renderThread.releaseBlocking();
            renderThread = null;
        }
    }

    private void bindViews() {
        surfaceView = findViewById(R.id.preview_surface);
        surfaceView.getHolder().addCallback(this);
        overlayView = findViewById(R.id.overlay_view);
        flashOverlay = findViewById(R.id.flash_overlay);
        permissionPanel = findViewById(R.id.permission_panel);
        drawerContainer = findViewById(R.id.drawer_container);
        btnCloseDrawer = findViewById(R.id.btn_close_drawer);
        tuningDrawer = findViewById(R.id.tuning_drawer);

        btnPhotoAspect = findViewById(R.id.btn_photo_aspect);
        btnPhotoRes = findViewById(R.id.btn_photo_res);
        btnPhotoFormat = findViewById(R.id.btn_photo_format);
        btnPhotoStack = findViewById(R.id.btn_photo_stack);
        btnPhotoEngine = findViewById(R.id.btn_photo_engine);
        btnPhotoZsl = findViewById(R.id.btn_photo_zsl);
        btnVideoAspect = findViewById(R.id.btn_video_aspect);
        btnVideoRes = findViewById(R.id.btn_video_res);
        btnVideoSample = findViewById(R.id.btn_video_sample);
        btnVideoFps = findViewById(R.id.btn_video_fps);
        btnVideoCodec = findViewById(R.id.btn_video_codec);
        btnTopNr = findViewById(R.id.btn_top_nr);

        lensBarContainer = findViewById(R.id.lens_bar_container);

        btnTcPicker = findViewById(R.id.btn_tc_picker);
        btnEisMode = findViewById(R.id.btn_eis_mode);
        btnAeLock = findViewById(R.id.btn_ae_lock);
        btnAfLock = findViewById(R.id.btn_af_lock);
        btnOverlayToggle = findViewById(R.id.btn_overlay_toggle);
        btnTuningDrawer = findViewById(R.id.btn_tuning_drawer);
        btnDiag = findViewById(R.id.btn_diag);

        btnModePhoto = findViewById(R.id.btn_mode_photo);
        btnModeVideo = findViewById(R.id.btn_mode_video);
        btnBirdTrackToggle = findViewById(R.id.btn_bird_track_toggle);
        btnPrimaryAction = findViewById(R.id.btn_primary_action);
        btnGalleryThumb = findViewById(R.id.btn_gallery_thumb);
        tvQueueBadge = findViewById(R.id.tv_queue_badge);
        tvCropBadge = findViewById(R.id.tv_crop_badge);

        btnProReset = findViewById(R.id.btn_pro_reset);
        llProIso = findViewById(R.id.ll_pro_iso);
        llProShutter = findViewById(R.id.ll_pro_shutter);
        llProEv = findViewById(R.id.ll_pro_ev);
        llProAf = findViewById(R.id.ll_pro_af);
        tvProIsoLabel = findViewById(R.id.tv_pro_iso_label);
        tvProIsoVal = findViewById(R.id.tv_pro_iso_val);
        tvProShutterLabel = findViewById(R.id.tv_pro_shutter_label);
        tvProShutterVal = findViewById(R.id.tv_pro_shutter_val);
        tvProEvLabel = findViewById(R.id.tv_pro_ev_label);
        tvProEvVal = findViewById(R.id.tv_pro_ev_val);
        tvProAfLabel = findViewById(R.id.tv_pro_af_label);
        tvProAfVal = findViewById(R.id.tv_pro_af_val);
        proStripBar = findViewById(R.id.pro_strip_bar);
        proDialPanel = findViewById(R.id.pro_dial_panel);
        tvDialValue = findViewById(R.id.tv_dial_value);
        btnDialInput = findViewById(R.id.btn_dial_input);
        btnDialClose = findViewById(R.id.btn_dial_close);
        btnDialAuto = findViewById(R.id.btn_dial_auto);
        proRuler = findViewById(R.id.pro_ruler);

        tvEisDisabledHint = findViewById(R.id.tv_eis_disabled_hint);
        tvCropLabel = findViewById(R.id.tv_crop_label);
        seekCropZ = findViewById(R.id.seek_crop_z);
        tvCompLabel = findViewById(R.id.tv_comp_label);
        btnCompResidual = findViewById(R.id.btn_comp_residual);
        btnCompFull = findViewById(R.id.btn_comp_full);
        tvGainLabel = findViewById(R.id.tv_gain_label);
        seekGain = findViewById(R.id.seek_gain);
        tvOffsetLabel = findViewById(R.id.tv_offset_label);
        seekOffset = findViewById(R.id.seek_offset);
        cbInvertX = findViewById(R.id.cb_invert_x);
        cbInvertY = findViewById(R.id.cb_invert_y);
        cbInvertRoll = findViewById(R.id.cb_invert_roll);
        cbRollEnabled = findViewById(R.id.cb_roll_enabled);
        btnRollStrengthLow = findViewById(R.id.btn_roll_strength_low);
        btnRollStrengthMid = findViewById(R.id.btn_roll_strength_mid);
        btnRollStrengthHigh = findViewById(R.id.btn_roll_strength_high);
        cbEisDampedBias = findViewById(R.id.cb_eis_damped_bias);
        tvEisDampingLabel = findViewById(R.id.tv_eis_damping_label);
        btnEisDampingResponsive = findViewById(R.id.btn_eis_damping_responsive);
        btnEisDampingBalanced = findViewById(R.id.btn_eis_damping_balanced);
        btnEisDampingCinematic = findViewById(R.id.btn_eis_damping_cinematic);
        cbEisRsStrips = findViewById(R.id.cb_eis_rs_strips);
        btnEisRs16 = findViewById(R.id.btn_eis_rs_16);
        btnEisRs32 = findViewById(R.id.btn_eis_rs_32);
        btnEisRs64 = findViewById(R.id.btn_eis_rs_64);
        cbEisVisualHybrid = findViewById(R.id.cb_eis_visual_hybrid);
        tvBirdTrackTierLabel = findViewById(R.id.tv_bird_track_tier_label);
        btnBirdTierEco = findViewById(R.id.btn_bird_tier_eco);
        btnBirdTierBalanced = findViewById(R.id.btn_bird_tier_balanced);
        btnBirdTierPerf = findViewById(R.id.btn_bird_tier_perf);
        cbBirdEyePose = findViewById(R.id.cb_bird_eye_pose);
        btnBirdConf25 = findViewById(R.id.btn_bird_conf_25);
        btnBirdConf35 = findViewById(R.id.btn_bird_conf_35);
        btnBirdConf50 = findViewById(R.id.btn_bird_conf_50);
        btnBirdConf60 = findViewById(R.id.btn_bird_conf_60);
        btnBirdConf75 = findViewById(R.id.btn_bird_conf_75);
        btnBirdResAuto = findViewById(R.id.btn_bird_res_auto);
        btnBirdRes320 = findViewById(R.id.btn_bird_res_320);
        btnBirdRes416 = findViewById(R.id.btn_bird_res_416);
        btnBirdRes640 = findViewById(R.id.btn_bird_res_640);
        btnBirdClassMode = findViewById(R.id.btn_bird_class_mode);
        tvBirdRuntimeStatus = findViewById(R.id.tv_bird_runtime_status);
        cbBirdTrackPredict = findViewById(R.id.cb_bird_track_predict);
        cbBirdFlightPredict = findViewById(R.id.cb_bird_flight_predict);
        cbBirdTrackBurnIn = findViewById(R.id.cb_bird_track_burn_in);

        btnEdgeMode = findViewById(R.id.btn_edge_mode);
        btnNrMode = findViewById(R.id.btn_nr_mode);
        btnColorNative = findViewById(R.id.btn_color_native);
        btnColorMaster = findViewById(R.id.btn_color_master);
        btnColorLut = findViewById(R.id.btn_color_lut);
        btnImportLut = findViewById(R.id.btn_import_lut);
        tvLutName = findViewById(R.id.tv_lut_name);
        tvLutStrength = findViewById(R.id.tv_lut_strength);
        seekLutStrength = findViewById(R.id.seek_lut_strength);
        cbApplyLutPhoto = findViewById(R.id.cb_apply_lut_photo);
        cbVideoHlg10 = findViewById(R.id.cb_video_hlg10);

        btnBitrateStd = findViewById(R.id.btn_bitrate_std);
        btnBitrateHigh = findViewById(R.id.btn_bitrate_high);
        btnBitrateUltra = findViewById(R.id.btn_bitrate_ultra);

        tvSlotConfigTitle = findViewById(R.id.tv_slot_config_title);
        btnAccessLogical = findViewById(R.id.btn_access_logical);
        btnAccessPhysical = findViewById(R.id.btn_access_physical);
        etSlotZoom = findViewById(R.id.et_slot_zoom);
        etSlotFocal = findViewById(R.id.et_slot_focal);
        btnApplySlot = findViewById(R.id.btn_apply_slot);
        etSlotPhysId = findViewById(R.id.et_slot_phys_id);
        btnPickPhysId = findViewById(R.id.btn_pick_phys_id);
        btnRescanLenses = findViewById(R.id.btn_rescan_lenses);
        btnCustomTcPresets = findViewById(R.id.btn_custom_tc_presets);

        btnFpsToggle = findViewById(R.id.btn_fps_toggle);
        btnRotOverride = findViewById(R.id.btn_rot_override);
        cbPhotoPreview720p = findViewById(R.id.cb_photo_preview_720p);
        cbPreviewSupersample = findViewById(R.id.cb_preview_supersample);
        cbOisEnabled = findViewById(R.id.cb_ois_enabled);
        btnVideoStabMode = findViewById(R.id.btn_video_stab_mode);
        cbSuperRes25Mp = findViewById(R.id.cb_super_res_25mp);
        cbFastGpuMerge = findViewById(R.id.cb_fast_gpu_merge);
        btnRawQueueLimit = findViewById(R.id.btn_raw_queue_limit);
        btnZslWarmTimeout = findViewById(R.id.btn_zsl_warm_timeout);
        btnSaveOrigOnly = findViewById(R.id.btn_save_orig_only);
        btnSaveCropOnly = findViewById(R.id.btn_save_crop_only);
        btnSaveBoth = findViewById(R.id.btn_save_both);
        tvEvLabel = findViewById(R.id.tv_ev_label);
        seekEv = findViewById(R.id.seek_ev);
    }

    private void setupListeners() {
        findViewById(R.id.btn_req_permission).setOnClickListener(v ->
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA));

        final GestureDetector gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                isAdjustingEvDrag = false;
                evDragStartBias = params.effectiveEvBias();
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (cameraController != null && renderThread != null) {
                    float vpW = renderThread.getLatestVpW();
                    float vpH = renderThread.getLatestVpH();
                    float vpX = renderThread.getLatestVpX();
                    float vpY = renderThread.getLatestVpY();
                    if (vpW > 0f && vpH > 0f) {
                        float tapX = StabMath.clamp(e.getX() - vpX, 0f, vpW);
                        float tapY = StabMath.clamp(e.getY() - vpY, 0f, vpH);
                        if (params.birdTrackEnabled && birdTracker != null) {
                            float normTapX = tapX / vpW;
                            float normTapY = tapY / vpH;
                            BirdTrackCore.TrackSnapshot switched = birdTracker.trySelectCandidateAt(
                                    normTapX, normTapY, SystemClock.uptimeMillis());
                            if (switched != null && switched.hasPrimary) {
                                overlayView.setBirdTrackState(true, switched, frameMeta.afState);
                                overlayView.showBirdEvControl(params.effectiveEvBias(), !params.isFullManualExposure());
                                cameraController.updateBirdTrackingAf(switched, true);
                                return true;
                            }
                            BirdTrackCore.TrackSnapshot curPrimary = renderThread.getLatestProjectedBirdSnapshot();
                            if (curPrimary == null || !curPrimary.hasPrimary) {
                                curPrimary = birdTracker.getLatestSnapshot();
                            }
                            if (BirdTrackCore.isPointInsidePrimary(
                                    curPrimary, normTapX, normTapY, BirdTrackCore.TAP_HIT_PADDING)) {
                                overlayView.showBirdEvControl(params.effectiveEvBias(), !params.isFullManualExposure());
                                cameraController.updateBirdTrackingAf(curPrimary, true);
                                return true;
                            }
                        }
                        boolean willAf = !params.manualFocus && !afLockedState;
                        boolean willAe = !params.isFullManualExposure() && !aeLockedState;
                        String label;
                        int color;
                        if (!willAf && !willAe) {
                            label = "🔒 AE/AF 已鎖定";
                            color = 0xFFFFB74D;
                        } else if (willAf && willAe) {
                            label = "AF/AE";
                            color = 0xFFFFD54F;
                        } else if (willAf) {
                            label = "AF對焦";
                            color = 0xFF4DD0E1;
                        } else {
                            label = "AE測光";
                            color = 0xFFFFD54F;
                        }
                        overlayView.showFocusMeterIndicator(
                                vpX + tapX, vpY + tapY,
                                willAf,
                                params.effectiveEvBias(),
                                !params.isFullManualExposure(),
                                label,
                                color);
                        cameraController.tapToFocusAndMeter(tapX, tapY, vpW, vpH);
                    }
                }
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                if (e1 == null || overlayView == null || params.isFullManualExposure()) {
                    return false;
                }
                boolean focusVisible = overlayView.isFocusIndicatorVisible();
                boolean birdEvReady = params.birdTrackEnabled && overlayView.hasActiveBirdPrimary();
                if (!focusVisible && !birdEvReady) {
                    return false;
                }
                float dyTotal = e1.getY() - e2.getY();
                float dxTotal = e2.getX() - e1.getX();
                if (!isAdjustingEvDrag) {
                    if (Math.abs(dyTotal) > 16f && Math.abs(dyTotal) >= Math.abs(dxTotal)) {
                        isAdjustingEvDrag = true;
                        evDragStartBias = params.effectiveEvBias();
                        if (!focusVisible && birdEvReady) {
                            overlayView.showBirdEvControl(evDragStartBias, true);
                        }
                    } else {
                        return false;
                    }
                }
                float newEv = StabParams.snapEvToThirdStop(
                        StabMath.clamp(evDragStartBias + (dyTotal / 120.0f), -3.0f, 3.0f));
                if (params.evAuto || Math.abs(newEv - params.evBias) >= 0.05f) {
                    prefs.setEvBias(newEv);
                    if (!focusVisible && birdEvReady) {
                        overlayView.showBirdEvControl(newEv, true);
                    } else {
                        overlayView.updateMeterEvDisplay(newEv);
                    }
                    pushParams(false);
                }
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                if (isAdjustingEvDrag) return;
                dismissProDialIfOpen();
                if (params.isFullManualExposure()) {
                    Toast.makeText(MainActivity.this,
                            "全手動 M 模式曝光已固定（按 ↺ 可恢復自動）",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                if (cameraController != null && renderThread != null) {
                    float vpW = renderThread.getLatestVpW();
                    float vpH = renderThread.getLatestVpH();
                    float vpX = renderThread.getLatestVpX();
                    float vpY = renderThread.getLatestVpY();
                    if (vpW > 0f && vpH > 0f) {
                        float tapX = StabMath.clamp(e.getX() - vpX, 0f, vpW);
                        float tapY = StabMath.clamp(e.getY() - vpY, 0f, vpH);
                        overlayView.showFocusMeterIndicator(
                                vpX + tapX, vpY + tapY,
                                false,
                                params.effectiveEvBias(),
                                true,
                                "🔒 AE測光...",
                                0xFFFF9800);
                        cameraController.longPressSpotLockAe(tapX, tapY, vpW, vpH);
                    }
                }
            }
        });
        surfaceView.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                isAdjustingEvDrag = false;
            }
            gd.onTouchEvent(event);
            return true;
        });

        // Mode switch
        btnModePhoto.setOnClickListener(v -> {
            if (isRecording) {
                Toast.makeText(this, "請先停止錄影", Toast.LENGTH_SHORT).show();
                return;
            }
            if (params.captureMode != StabParams.MODE_PHOTO) {
                prefs.setCaptureMode(StabParams.MODE_PHOTO);
                pushParams(false);
            }
        });
        btnModeVideo.setOnClickListener(v -> {
            if (params.captureMode != StabParams.MODE_VIDEO) {
                prefs.setCaptureMode(StabParams.MODE_VIDEO);
                pushParams(false);
            }
        });
        btnBirdTrackToggle.setOnClickListener(v -> {
            prefs.setBirdTrackEnabled(!params.birdTrackEnabled);
            pushParams(false);
        });

        // Photo quick buttons
        btnPhotoAspect.setOnClickListener(v -> {
            prefs.setPhotoAspect((params.photoAspect + 1) % 4);
            pushParams(false);
        });
        btnPhotoRes.setOnClickListener(v -> showPhotoResolutionPicker());
        btnPhotoFormat.setOnClickListener(v -> {
            int next = (params.photoFormat + 1) % 4;
            if ((next == StabParams.FMT_RAW_JPG || next == StabParams.FMT_RAW_HEIC)
                    && capsInfo != null && !capsInfo.hasRaw) {
                next = (next == StabParams.FMT_RAW_JPG) ? StabParams.FMT_JPG : StabParams.FMT_HEIC;
                Toast.makeText(this, "此鏡頭不支援 RAW 輸出", Toast.LENGTH_SHORT).show();
            }
            prefs.setPhotoFormat(next);
            pushParams(false);
        });

        btnPhotoStack.setOnClickListener(v -> showPhotoStackPicker());
        btnPhotoEngine.setOnClickListener(v -> {
            if (params.isIszZoomSlot()) {
                Toast.makeText(this, "ISZ 變焦段自動使用 1200W YUV 無損多幀合成（避免 RAW 鎖定 1x 視角）", Toast.LENGTH_SHORT).show();
                return;
            }
            showPhotoEnginePicker();
        });
        btnPhotoZsl.setOnClickListener(v -> {
            if (params.isIszZoomSlot()) {
                Toast.makeText(this, "ISZ 焦段自動關閉 ZSL，改用全像素 Still Capture 觸發真實 ISZ", Toast.LENGTH_SHORT).show();
                return;
            }
            if (params.photoStackMode == StabParams.STACK_RAW_SINGLE) {
                Toast.makeText(this, "RAW 單張模式不需 ZSL", Toast.LENGTH_SHORT).show();
                return;
            }
            if (params.photoStackMode == StabParams.STACK_RAW_HDR_GCAM) {
                Toast.makeText(this, "HDR+ 採統一欠曝連拍，不使用 ZSL", Toast.LENGTH_SHORT).show();
                return;
            }
            if (params.effectiveMultiFrameEngine() == StabParams.MF_ENGINE_HYBRID) {
                Toast.makeText(this, "RAW+YUV 混合模式採同步雙流連拍，不使用 ZSL", Toast.LENGTH_SHORT).show();
                return;
            }
            if (params.photoStackMode == StabParams.STACK_SINGLE) {
                Toast.makeText(this, "單張模式不需 ZSL，切換多幀降噪時將自動開啟", Toast.LENGTH_SHORT).show();
                return;
            }
            boolean next = !params.zslRingEnabled;
            prefs.setZslRingEnabled(next);
            pushParams(false);
        });

        // Video quick buttons
        btnVideoAspect.setOnClickListener(v -> {
            if (isRecording) return;
            prefs.setVideoAspect((params.videoAspect + 1) % 4);
            pushParams(false);
        });
        btnVideoRes.setOnClickListener(v -> {
            if (isRecording) return;
            int nextRes = (params.videoRes == StabParams.VRES_4K)
                    ? StabParams.VRES_1080P
                    : StabParams.VRES_4K;
            if (nextRes == StabParams.VRES_4K && params.videoOversample == StabParams.VSAMPLE_4K_16_9) {
                Toast.makeText(this, "4K 輸出已切換標準採樣", Toast.LENGTH_SHORT).show();
            } else if (nextRes == StabParams.VRES_1080P && params.videoOversample == StabParams.VSAMPLE_8K_16_9) {
                Toast.makeText(this, "1080p 輸出已離開 8K 超採，切換標準採樣", Toast.LENGTH_SHORT).show();
            }
            prefs.setVideoResSynced(nextRes, params.videoOversample);
            pushParams(false);
        });
        btnVideoSample.setOnClickListener(v -> {
            if (isRecording) return;
            showVideoSamplePicker();
        });
        btnVideoFps.setOnClickListener(v -> {
            if (isRecording) return;
            showVideoFpsPicker();
        });
        btnVideoCodec.setOnClickListener(v -> {
            if (isRecording) return;
            prefs.setVideoCodec(params.videoCodec == StabParams.VCODEC_HEVC
                    ? StabParams.VCODEC_AVC
                    : StabParams.VCODEC_HEVC);
            pushParams(false);
        });

        // Lens cycling & lock buttons (0.6x / 1x / 3x / 10x)
        rebuildDynamicLensBar();

        btnTopNr.setOnClickListener(v -> showNrModePicker());
        btnTcPicker.setOnClickListener(v -> showTeleconverterPicker());

        btnEisMode.setOnClickListener(v -> {
            int prev = params.eisMode;
            int next = (prev + 1) % 3;
            int linkedVstab = StabParams.resolveLinkedVideoStabMode(prev, next, params.videoStabMode);
            prefs.setEisModeWithLinkedVstab(next, linkedVstab);
            pushParams(false);
        });

        btnAeLock.setOnClickListener(v -> {
            if (params.isFullManualExposure()) {
                Toast.makeText(this, "全手動 M 模式曝光已固定", Toast.LENGTH_SHORT).show();
                return;
            }
            if (cameraController != null) {
                boolean next = !aeLockedState;
                cameraController.setAeLocked(next);
                Toast.makeText(this,
                        next ? "🔒 已鎖定曝光 (AE-L)｜對焦維持獨立" : "已解除測光鎖定 (AE)",
                        Toast.LENGTH_SHORT).show();
            }
        });

        btnAfLock.setOnClickListener(v -> {
            if (params.manualFocus) {
                Toast.makeText(this, "手動對焦 MF 模式下焦距已固定", Toast.LENGTH_SHORT).show();
                return;
            }
            if (cameraController != null) {
                boolean next = !afLockedState;
                cameraController.setAfLocked(next);
                Toast.makeText(this,
                        next ? "🔒 已鎖定對焦 (AF-L)｜測光維持獨立" : "已解除對焦鎖定 (連續 AF)",
                        Toast.LENGTH_SHORT).show();
            }
        });

        btnProReset.setOnClickListener(v -> {
            prefs.setIsoAuto(true);
            prefs.setShutterAuto(true);
            prefs.setEvAuto(true);
            prefs.setManualFocus(false);
            activeProPanel = PRO_NONE;
            if (overlayView != null) {
                overlayView.clearFocusIndicator();
            }
            if (cameraController != null) {
                cameraController.resetAutoFocusAndMeter();
            }
            pushParams(false);
            Toast.makeText(this, "已重設為全自動曝光與連續對焦", Toast.LENGTH_SHORT).show();
        });

        llProIso.setOnClickListener(v -> {
            if (cameraController != null && cameraController.isHighSpeedSessionActive()) {
                Toast.makeText(this, "高速錄影模式下維持自動曝光 (AE)", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!hasManualSensor) {
                Toast.makeText(this, "此鏡頭不支援 MANUAL_SENSOR，無法手動調 ISO", Toast.LENGTH_SHORT).show();
                return;
            }
            activeProPanel = (activeProPanel == PRO_ISO) ? PRO_NONE : PRO_ISO;
            configureProDialIfOpen();
            syncLabelsAndButtonsOnly();
        });
        llProShutter.setOnClickListener(v -> {
            if (cameraController != null && cameraController.isHighSpeedSessionActive()) {
                Toast.makeText(this, "高速錄影模式下維持自動曝光 (AE)", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!hasManualSensor) {
                Toast.makeText(this, "此鏡頭不支援 MANUAL_SENSOR，無法手動調快門", Toast.LENGTH_SHORT).show();
                return;
            }
            activeProPanel = (activeProPanel == PRO_SHUTTER) ? PRO_NONE : PRO_SHUTTER;
            configureProDialIfOpen();
            syncLabelsAndButtonsOnly();
        });
        llProEv.setOnClickListener(v -> {
            if (params.isFullManualExposure()) {
                Toast.makeText(this, "全手動 M 模式請直接調整 ISO 或快門（EV 顯示即時測光偏差）", Toast.LENGTH_SHORT).show();
                return;
            }
            activeProPanel = (activeProPanel == PRO_EV) ? PRO_NONE : PRO_EV;
            configureProDialIfOpen();
            syncLabelsAndButtonsOnly();
        });
        llProAf.setOnClickListener(v -> {
            if (minFocusDistance <= 0f) {
                Toast.makeText(this, "此鏡頭無手動對焦焦距控制", Toast.LENGTH_SHORT).show();
                return;
            }
            activeProPanel = (activeProPanel == PRO_AF) ? PRO_NONE : PRO_AF;
            configureProDialIfOpen();
            syncLabelsAndButtonsOnly();
        });

        btnDialClose.setOnClickListener(v -> {
            activeProPanel = PRO_NONE;
            syncLabelsAndButtonsOnly();
        });
        btnDialInput.setOnClickListener(v -> showManualExposureInputDialog());
        btnDialAuto.setOnClickListener(v -> {
            if (activeProPanel == PRO_ISO) {
                if (params.isoAuto) {
                    if (frameMeta.iso > 0) {
                        int[] stops = getAvailableIsoStops();
                        prefs.setManualIso(stops[nearestIsoIndex(stops, frameMeta.iso)]);
                    }
                    prefs.setIsoAuto(false);
                } else {
                    prefs.setIsoAuto(true);
                }
            } else if (activeProPanel == PRO_SHUTTER) {
                if (params.shutterAuto) {
                    if (frameMeta.exposureTimeNs > 0L) {
                        long[] stops = getAvailableShutterStopsNs();
                        prefs.setManualShutterNs(stops[nearestShutterIndex(stops, frameMeta.exposureTimeNs)]);
                    }
                    prefs.setShutterAuto(false);
                } else {
                    prefs.setShutterAuto(true);
                }
            } else if (activeProPanel == PRO_EV) {
                boolean nextAuto = !params.evAuto;
                prefs.setEvAuto(nextAuto);
                if (overlayView != null) {
                    overlayView.updateMeterEvDisplay(nextAuto ? 0f : params.evBias);
                }
            } else if (activeProPanel == PRO_AF) {
                if (!params.manualFocus) {
                    if (minFocusDistance > 0f && frameMeta.focusDistance >= 0f) {
                        prefs.setFocusDist(StabMath.clamp(frameMeta.focusDistance, 0f, minFocusDistance));
                    }
                    prefs.setManualFocus(true);
                } else {
                    prefs.setManualFocus(false);
                }
            }
            pushParams(false);
            configureProDialIfOpen();
        });
        proRuler.setOnIndexChangeListener((index, fromUser) -> {
            if (!fromUser || isUpdatingUi) return;
            if (activeProPanel == PRO_ISO) {
                int[] stops = getAvailableIsoStops();
                int idx = Math.max(0, Math.min(stops.length - 1, index));
                prefs.setIsoAuto(false);
                prefs.setManualIso(stops[idx]);
                pushParams(false);
            } else if (activeProPanel == PRO_SHUTTER) {
                long[] stops = getAvailableShutterStopsNs();
                int idx = Math.max(0, Math.min(stops.length - 1, index));
                prefs.setShutterAuto(false);
                prefs.setManualShutterNs(stops[idx]);
                pushParams(false);
            } else if (activeProPanel == PRO_EV) {
                float ev = StabParams.evFromThirdIndex(index);
                prefs.setEvBias(ev);
                if (overlayView != null) {
                    overlayView.updateMeterEvDisplay(ev);
                }
                pushParams(false);
            } else if (activeProPanel == PRO_AF) {
                float norm = Math.max(0, Math.min(100, index)) / 100.0f;
                float dist = StabParams.focusNormalizedToDiopters(norm, minFocusDistance);
                prefs.setManualFocus(true);
                prefs.setFocusDist(dist);
                pushParams(false);
            }
        });

        btnOverlayToggle.setOnClickListener(v -> {
            boolean next = !params.showOverlay;
            prefs.setShowOverlay(next);
            if (overlayView != null) {
                overlayView.setShowOverlay(next);
            }
            pushParams(false);
        });
        btnTuningDrawer.setOnClickListener(v -> {
            boolean show = drawerContainer.getVisibility() != View.VISIBLE;
            setDrawerVisible(show);
        });
        btnCloseDrawer.setOnClickListener(v -> setDrawerVisible(false));
        drawerContainer.setOnClickListener(v -> setDrawerVisible(false));
        btnDiag.setOnClickListener(v -> {
            if (isRecording) {
                Toast.makeText(this, "錄影中無法開啟診斷頁", Toast.LENGTH_SHORT).show();
                return;
            }
            startActivity(new Intent(this, DiagActivity.class));
        });

        btnPrimaryAction.setOnClickListener(v -> performPrimaryAction());

        btnGalleryThumb.setOnClickListener(v -> openLastMediaInGallery());

        seekCropZ.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || isUpdatingUi) return;
                prefs.setCropZ(1.0f + progress * 0.01f);
                pushParams(false);
            }
        });

        btnCompResidual.setOnClickListener(v -> {
            prefs.setCompMode(StabParams.COMP_RESIDUAL);
            pushParams(false);
        });
        btnCompFull.setOnClickListener(v -> {
            prefs.setCompMode(StabParams.COMP_FULL);
            pushParams(false);
        });

        seekGain.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || isUpdatingUi) return;
                prefs.setGainFine(progress / 100.0f);
                pushParams(false);
            }
        });

        seekOffset.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || isUpdatingUi) return;
                prefs.setTimeOffsetMs(progress - 40.0f);
                pushParams(false);
            }
        });

        cbInvertX.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setInvertX(checked);
            pushParams(false);
        });
        cbInvertY.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setInvertY(checked);
            pushParams(false);
        });
        cbInvertRoll.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setInvertRoll(checked);
            pushParams(false);
        });
        cbRollEnabled.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setRollEnabled(checked);
            pushParams(false);
        });
        btnRollStrengthLow.setOnClickListener(v -> {
            prefs.setRollStrength(StabParams.ROLL_STRENGTH_LOW);
            pushParams(false);
        });
        btnRollStrengthMid.setOnClickListener(v -> {
            prefs.setRollStrength(StabParams.ROLL_STRENGTH_MID);
            pushParams(false);
        });
        btnRollStrengthHigh.setOnClickListener(v -> {
            prefs.setRollStrength(StabParams.ROLL_STRENGTH_HIGH);
            pushParams(false);
        });
        cbEisDampedBias.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setEisDampedBiasEnabled(checked);
            pushParams(false);
        });
        btnEisDampingResponsive.setOnClickListener(v -> {
            prefs.setEisDampingPreset(StabParams.EIS_DAMPING_RESPONSIVE);
            pushParams(false);
        });
        btnEisDampingBalanced.setOnClickListener(v -> {
            prefs.setEisDampingPreset(StabParams.EIS_DAMPING_BALANCED);
            pushParams(false);
        });
        btnEisDampingCinematic.setOnClickListener(v -> {
            prefs.setEisDampingPreset(StabParams.EIS_DAMPING_CINEMATIC);
            pushParams(false);
        });
        cbEisRsStrips.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setEisRsStripsEnabled(checked);
            pushParams(false);
        });
        btnEisRs16.setOnClickListener(v -> {
            prefs.setEisRsStripCount(StabParams.EIS_RS_STRIPS_16);
            pushParams(false);
        });
        btnEisRs32.setOnClickListener(v -> {
            prefs.setEisRsStripCount(StabParams.EIS_RS_STRIPS_32);
            pushParams(false);
        });
        btnEisRs64.setOnClickListener(v -> {
            prefs.setEisRsStripCount(StabParams.EIS_RS_STRIPS_64);
            pushParams(false);
        });
        cbEisVisualHybrid.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setEisVisualHybridEnabled(checked);
            pushParams(false);
        });
        btnBirdTierEco.setOnClickListener(v -> {
            prefs.setBirdTrackTier(StabParams.BIRD_TIER_ECO);
            pushParams(false);
        });
        btnBirdTierBalanced.setOnClickListener(v -> {
            prefs.setBirdTrackTier(StabParams.BIRD_TIER_BALANCED);
            pushParams(false);
        });
        btnBirdTierPerf.setOnClickListener(v -> {
            prefs.setBirdTrackTier(StabParams.BIRD_TIER_PERFORMANCE);
            pushParams(false);
        });
        if (cbBirdEyePose != null) {
            cbBirdEyePose.setOnCheckedChangeListener((b, checked) -> {
                if (isUpdatingUi) return;
                prefs.setBirdEyePoseEnabled(checked);
                pushParams(false);
            });
        }
        if (btnBirdConf25 != null) {
            btnBirdConf25.setOnClickListener(v -> {
                prefs.setBirdMinScore(0.25f);
                pushParams(false);
            });
        }
        if (btnBirdConf35 != null) {
            btnBirdConf35.setOnClickListener(v -> {
                prefs.setBirdMinScore(0.35f);
                pushParams(false);
            });
        }
        if (btnBirdConf50 != null) {
            btnBirdConf50.setOnClickListener(v -> {
                prefs.setBirdMinScore(0.50f);
                pushParams(false);
            });
        }
        if (btnBirdConf60 != null) {
            btnBirdConf60.setOnClickListener(v -> {
                prefs.setBirdMinScore(0.60f);
                pushParams(false);
            });
        }
        if (btnBirdConf75 != null) {
            btnBirdConf75.setOnClickListener(v -> {
                prefs.setBirdMinScore(0.75f);
                pushParams(false);
            });
        }
        if (btnBirdResAuto != null) {
            btnBirdResAuto.setOnClickListener(v -> {
                prefs.setBirdInputRes(BirdTrackCore.RES_AUTO);
                pushParams(false);
            });
        }
        if (btnBirdRes320 != null) {
            btnBirdRes320.setOnClickListener(v -> {
                prefs.setBirdInputRes(BirdTrackCore.RES_320);
                pushParams(false);
            });
        }
        if (btnBirdRes416 != null) {
            btnBirdRes416.setOnClickListener(v -> {
                prefs.setBirdInputRes(BirdTrackCore.RES_416);
                pushParams(false);
            });
        }
        if (btnBirdRes640 != null) {
            btnBirdRes640.setOnClickListener(v -> {
                prefs.setBirdInputRes(BirdTrackCore.RES_640);
                pushParams(false);
            });
        }
        if (btnBirdClassMode != null) {
            btnBirdClassMode.setOnClickListener(v -> showBirdClassModePicker());
        }
        cbBirdTrackPredict.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setBirdTrackPredictEnabled(checked);
            pushParams(false);
        });
        if (cbBirdFlightPredict != null) {
            cbBirdFlightPredict.setOnCheckedChangeListener((b, checked) -> {
                if (isUpdatingUi) return;
                prefs.setBirdFlightPredictEnabled(checked);
                pushParams(false);
            });
        }
        cbBirdTrackBurnIn.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setBirdTrackBurnIn(checked);
            pushParams(false);
        });

        // Quality & LUT
        btnEdgeMode.setOnClickListener(v -> showEdgeModePicker());
        btnNrMode.setOnClickListener(v -> showNrModePicker());
        btnColorNative.setOnClickListener(v -> {
            prefs.setColorProfile(StabParams.COLOR_NATIVE);
            pushParams(false);
        });
        btnColorMaster.setOnClickListener(v -> {
            prefs.setColorProfile(StabParams.COLOR_MASTER_SOFT);
            pushParams(false);
        });
        btnColorLut.setOnClickListener(v -> {
            if (loadedLut == null) {
                Toast.makeText(this, "請先匯入 .cube 3D LUT 檔", Toast.LENGTH_SHORT).show();
                pickCubeLutFile();
                return;
            }
            prefs.setColorProfile(StabParams.COLOR_CUSTOM_LUT);
            pushParams(false);
        });
        btnImportLut.setOnClickListener(v -> pickCubeLutFile());
        seekLutStrength.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || isUpdatingUi) return;
                prefs.setLutStrength(progress / 100.0f);
                pushParams(false);
            }
        });
        cbApplyLutPhoto.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setApplyLutToPhoto(checked);
            pushParams(false);
        });
        cbVideoHlg10.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            if (checked && capsInfo != null && !capsInfo.hasHlg10) {
                Toast.makeText(this, "此鏡頭未支援 HLG10 串流", Toast.LENGTH_SHORT).show();
                cbVideoHlg10.setChecked(false);
                return;
            }
            prefs.setVideoHlg10Input(checked);
            pushParams(false);
        });

        // Video bitrate
        btnBitrateStd.setOnClickListener(v -> {
            prefs.setVideoBitrateTier(StabParams.VBITRATE_STD);
            pushParams(false);
        });
        btnBitrateHigh.setOnClickListener(v -> {
            prefs.setVideoBitrateTier(StabParams.VBITRATE_HIGH);
            pushParams(false);
        });
        btnBitrateUltra.setOnClickListener(v -> {
            prefs.setVideoBitrateTier(StabParams.VBITRATE_ULTRA);
            pushParams(false);
        });

        // Lens & slot config
        btnAccessLogical.setOnClickListener(v -> {
            prefs.setSlotAccessMode(params.activeSlot, StabParams.ACCESS_LOGICAL_ZOOM);
            pushParams(true);
        });
        btnAccessPhysical.setOnClickListener(v -> {
            String pid = etSlotPhysId.getText().toString().trim();
            if (pid.isEmpty()) {
                Toast.makeText(this, "請先輸入或從候選清單選擇實體 ID", Toast.LENGTH_SHORT).show();
                return;
            }
            prefs.setLensPhysicalId(params.activeLens(), pid);
            prefs.setSlotAccessMode(params.activeSlot, StabParams.ACCESS_PHYSICAL_ID);
            pushParams(true);
        });
        btnApplySlot.setOnClickListener(v -> {
            int slot = params.activeSlot;
            try {
                float z = Float.parseFloat(etSlotZoom.getText().toString().trim());
                if (z >= 0.5f && z <= 120f) {
                    prefs.setSlotZoomRatio(slot, params.currentAccessMode(), z);
                }
            } catch (NumberFormatException ignored) {
            }
            try {
                float f = Float.parseFloat(etSlotFocal.getText().toString().trim());
                if (f >= 10f && f <= 2000f) prefs.setSlotEquivFocal(slot, f);
            } catch (NumberFormatException ignored) {
            }
            String pid = etSlotPhysId.getText().toString().trim();
            prefs.setLensPhysicalId(params.activeLens(), pid);
            pushParams(true);
            Toast.makeText(this, "已套用焦段槽位設定", Toast.LENGTH_SHORT).show();
        });
        btnPickPhysId.setOnClickListener(v -> showPhysicalIdPicker());
        if (btnCustomTcPresets != null) {
            btnCustomTcPresets.setOnClickListener(v -> showEditTcPresetsDialog());
        }

        btnRescanLenses.setOnClickListener(v -> {
            boolean ok = prefs.ensureAutoConfigured(this, true);
            pushParams(true);
            Toast.makeText(this,
                    ok ? "已重新偵測並綁定 0.6x / 1x / 3x / 10x 實體鏡頭 ID" : "未偵測到獨立後置實體鏡頭（請至診斷頁檢查）",
                    Toast.LENGTH_SHORT).show();
        });

        btnFpsToggle.setOnClickListener(v -> {
            prefs.setTargetFps(params.targetFps == 60 ? 30 : 60);
            pushParams(false);
        });
        btnRotOverride.setOnClickListener(v -> {
            int[] cycle = {-1, 0, 90, 180, 270};
            int cur = params.previewRotOverride;
            int idx = 0;
            for (int i = 0; i < cycle.length; i++) {
                if (cycle[i] == cur) {
                    idx = (i + 1) % cycle.length;
                    break;
                }
            }
            prefs.setPreviewRotOverride(cycle[idx]);
            pushParams(false);
        });

        cbPhotoPreview720p.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setPhotoPreview720p(checked);
            pushParams(false);
        });
        cbPreviewSupersample.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setPreviewSupersampleEnabled(checked);
            pushParams(false);
        });
        cbOisEnabled.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setOisEnabled(checked);
            pushParams(false);
        });
        btnVideoStabMode.setOnClickListener(v -> {
            prefs.setVideoStabMode((params.videoStabMode + 1) % 3);
            pushParams(false);
        });
        cbSuperRes25Mp.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setSuperRes25Mp(checked);
            pushParams(false);
        });
        cbFastGpuMerge.setOnCheckedChangeListener((b, checked) -> {
            if (isUpdatingUi) return;
            prefs.setFastGpuPipeline(checked);
            pushParams(false);
        });
        btnRawQueueLimit.setOnClickListener(v -> showRawQueueLimitPicker());
        btnZslWarmTimeout.setOnClickListener(v -> showZslWarmTimeoutPicker());
        btnSaveOrigOnly.setOnClickListener(v -> {
            prefs.setPhotoCropSaveMode(StabParams.PHOTO_SAVE_ORIG_ONLY);
            pushParams(false);
        });
        btnSaveCropOnly.setOnClickListener(v -> {
            prefs.setPhotoCropSaveMode(StabParams.PHOTO_SAVE_CROP_ONLY);
            pushParams(false);
        });
        btnSaveBoth.setOnClickListener(v -> {
            prefs.setPhotoCropSaveMode(StabParams.PHOTO_SAVE_BOTH);
            pushParams(false);
        });

        seekEv.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser || isUpdatingUi) return;
                float ev = StabParams.evFromThirdIndex(progress);
                prefs.setEvBias(ev);
                pushParams(false);
            }
        });
    }

    private void pushParams(boolean refreshEditTexts) {
        params = prefs.loadSnapshot();
        if (gyro != null) gyro.setParams(params);
        if (renderThread != null) renderThread.setParams(params);
        if (birdTracker != null) {
            birdTracker.configure(
                params.birdTrackEnabled,
                params.birdTrackTier,
                params.birdTrackPredictEnabled,
                prefs.isBirdFlightPredictEnabled(),
                BirdTrackCore.MODEL_YOLO11N,
                prefs.getBirdInputRes(),
                prefs.getBirdClassMode(),
                prefs.isBirdEyePoseEnabled(),
                prefs.getBirdMinScore());
        }
        if (overlayView != null) {
            overlayView.setShowOverlay(params.showOverlay);
            if (!params.birdTrackEnabled) {
                overlayView.setBirdTrackState(false, BirdTrackCore.TrackSnapshot.EMPTY, -1);
            }
        }
        if (cameraController != null) cameraController.onParamsUpdated(params);
        if (refreshEditTexts) {
            syncUiFromParams();
        } else {
            syncLabelsAndButtonsOnly();
        }
    }

    private void syncUiFromParams() {
        isUpdatingUi = true;
        try {
            etSlotZoom.setText(String.format(Locale.US, "%.2f", params.currentTargetZoomRatio()));
            etSlotFocal.setText(String.format(Locale.US, "%.0f", params.currentEquivFocalMm()));
            etSlotPhysId.setText(params.currentPhysicalId());
            configureProDialIfOpen();
            syncLabelsAndButtonsOnly();
        } finally {
            isUpdatingUi = false;
        }
    }

    private void syncLabelsAndButtonsOnly() {
        boolean prevUpdating = isUpdatingUi;
        isUpdatingUi = true;
        try {
            boolean isVideo = (params.captureMode == StabParams.MODE_VIDEO);
            styleToggleBtn(btnModePhoto, !isVideo, 0xFF00897B);
            styleToggleBtn(btnModeVideo, isVideo, 0xFFD32F2F);

            btnPhotoAspect.setVisibility(isVideo ? View.GONE : View.VISIBLE);
            btnPhotoFormat.setVisibility(isVideo ? View.GONE : View.VISIBLE);
            btnPhotoStack.setVisibility(isVideo ? View.GONE : View.VISIBLE);
            btnPhotoEngine.setVisibility((!isVideo && params.isMultiFrameMode()) ? View.VISIBLE : View.GONE);
            btnPhotoZsl.setVisibility(isVideo ? View.GONE : View.VISIBLE);

            btnVideoAspect.setVisibility(isVideo ? View.VISIBLE : View.GONE);
            btnVideoRes.setVisibility(isVideo ? View.VISIBLE : View.GONE);
            btnVideoSample.setVisibility(isVideo ? View.VISIBLE : View.GONE);
            btnVideoFps.setVisibility(isVideo ? View.VISIBLE : View.GONE);

            btnPhotoAspect.setText(params.photoAspectLabel());
            styleToggleBtn(btnPhotoAspect, false, 0xFF3A3A3A);
            btnPhotoFormat.setText(params.photoFormatLabel());
            styleToggleBtn(btnPhotoFormat, false, 0xFF3A3A3A);
            btnPhotoStack.setText(params.photoStackLabel() + " ▾");
            styleToggleBtn(btnPhotoStack, false, 0xFF3A3A3A);
            btnPhotoEngine.setText(params.photoEngineButtonLabel() + " ▾");
            if (params.isIszZoomSlot()) {
                styleToggleBtn(btnPhotoEngine, true, 0xFF00897B);
                btnPhotoEngine.setAlpha(0.92f);
            } else if (params.photoMfEngine == StabParams.MF_ENGINE_YUV) {
                styleToggleBtn(btnPhotoEngine, true, 0xFF1976D2);
                btnPhotoEngine.setAlpha(1.0f);
            } else if (params.photoMfEngine == StabParams.MF_ENGINE_HYBRID) {
                styleToggleBtn(btnPhotoEngine, true, 0xFF7B1FA2);
                btnPhotoEngine.setAlpha(1.0f);
            } else {
                styleToggleBtn(btnPhotoEngine, false, 0xFF3A3A3A);
                btnPhotoEngine.setAlpha(1.0f);
            }


            updateZslButtonUi();

            double sensorMp = 0.0;
            if (params.photoResW > 0 && params.photoResH > 0) {
                sensorMp = (params.photoResW * (double) params.photoResH) / 1_000_000.0;
            } else if (capsInfo != null && !capsInfo.photoSizes.isEmpty()) {
                sensorMp = capsInfo.photoSizes.get(0).area() / 1_000_000.0;
            }
            styleToggleBtn(btnPhotoRes, false, 0xFF3A3A3A);
            String resLabel;
            if (params.photoStackMode != StabParams.STACK_SINGLE
                    && params.photoStackMode != StabParams.STACK_RAW_SINGLE
                    && params.superRes25Mp) {
                resLabel = "25MP超解";
            } else {
                float effCropZ = params.effectiveCropZ();
                if (sensorMp > 0.0) {
                    if (params.photoOutputsCropped() && effCropZ > 1.01f) {
                        double croppedMp = sensorMp / (effCropZ * effCropZ);
                        resLabel = String.format(Locale.US, "%.1f→%.1fMP", sensorMp, croppedMp);
                    } else {
                        resLabel = String.format(Locale.US, "%.1fMP", sensorMp);
                    }
                } else {
                    resLabel = "最大";
                }
            }
            btnPhotoRes.setText("拍照解析度: " + resLabel + " ▾");

            btnVideoAspect.setText(params.videoAspectLabel());
            styleToggleBtn(btnVideoAspect, false, 0xFF3A3A3A);
            btnVideoRes.setText(params.videoResLabel());
            styleToggleBtn(btnVideoRes, false, 0xFF3A3A3A);
            btnVideoSample.setText(params.videoOversampleLabel() + " ▾");
            styleToggleBtn(btnVideoSample, false, 0xFF3A3A3A);
            int effVidFps = params.effectiveSessionTargetFps();
            boolean iszFpsCapped = params.isIszZoomSlot() && effVidFps < params.videoFps;
            btnVideoFps.setText(iszFpsCapped ? (effVidFps + "fps(ISZ)") : (params.videoFps + "fps"));
            styleToggleBtn(btnVideoFps, iszFpsCapped, 0xFF00897B);
            btnVideoCodec.setText("編碼: " + params.videoCodecLabel());
            styleToggleBtn(btnVideoCodec, params.videoCodec == StabParams.VCODEC_HEVC, 0xFF1976D2);

            float nrEdgeAlpha = CameraController.shouldApplyUserNrAndEdge(params) ? 1.0f : 0.48f;
            btnTopNr.setText(params.nrModeLabel() + " ▾");
            styleToggleBtn(btnTopNr, false, 0xFF3A3A3A);
            btnTopNr.setAlpha(nrEdgeAlpha);

            syncDynamicLensBar();

            boolean tcIsCustom = Math.abs(params.tcFactor - 1.0f) >= 0.02f;
            btnTcPicker.setText("增距:" + StabParams.formatTcFactor(params.tcFactor) + "x ▾");
            styleToggleBtn(btnTcPicker, tcIsCustom, 0xFF1976D2);
            if (btnCustomTcPresets != null && prefs != null) {
                btnCustomTcPresets.setText("自訂增距倍率選單: "
                        + StabParams.formatTcPresetsDisplay(prefs.getTcPresets()) + " ▾");
            }

            if (params.eisMode == StabParams.EIS_OFF) {
                btnEisMode.setText("防抖:關");
                styleToggleBtn(btnEisMode, false, 0xFF455A64);
            } else if (params.eisMode == StabParams.EIS_LOCKED) {
                btnEisMode.setText("防抖:鎖定");
                styleToggleBtn(btnEisMode, true, 0xFF5E35B1);
            } else {
                btnEisMode.setText("防抖:標準");
                styleToggleBtn(btnEisMode, true, 0xFF2E7D32);
            }

            syncLockButtonsUi();
            syncProStripAndDialUi();

            btnOverlayToggle.setText(params.showOverlay ? "HUD:開" : "HUD:關");
            styleToggleBtn(btnOverlayToggle, false, 0xFF3A3A3A);

            boolean drawerOpen = (drawerContainer != null && drawerContainer.getVisibility() == View.VISIBLE);
            btnTuningDrawer.setText(drawerOpen ? "關設定" : "設定");
            styleToggleBtn(btnTuningDrawer, false, 0xFF3A3A3A);
            styleToggleBtn(btnDiag, false, 0xFF3A3A3A);

            updatePrimaryActionUi();

            float badgeCropZ = params.effectiveCropZ();
            tvCropBadge.setText(params.eisMode == StabParams.EIS_OFF
                    ? "無裁切 1.00x"
                    : String.format(Locale.US, "裁切 %.2fx", badgeCropZ));
            boolean eisEnabled = (params.eisMode != StabParams.EIS_OFF);
            float eisDetailAlpha = eisEnabled ? 1.0f : 0.42f;
            tvEisDisabledHint.setVisibility(eisEnabled ? View.GONE : View.VISIBLE);

            tvCropLabel.setText(String.format(Locale.US, "數位裁切 Z: %.2fx", params.cropZ));
            tvCropLabel.setAlpha(eisDetailAlpha);
            seekCropZ.setProgress(Math.max(0, Math.min(200, Math.round((params.cropZ - 1.0f) * 100f))));
            seekCropZ.setEnabled(eisEnabled);
            seekCropZ.setAlpha(eisDetailAlpha);

            tvCompLabel.setAlpha(eisDetailAlpha);
            styleToggleBtn(btnCompResidual, params.compMode == StabParams.COMP_RESIDUAL,
                    eisEnabled ? 0xFF00897B : 0xFF5A5A5A);
            styleToggleBtn(btnCompFull, params.compMode == StabParams.COMP_FULL,
                    eisEnabled ? 0xFFD84315 : 0xFF5A5A5A);
            btnCompResidual.setEnabled(eisEnabled);
            btnCompResidual.setAlpha(eisDetailAlpha);
            btnCompFull.setEnabled(eisEnabled);
            btnCompFull.setAlpha(eisDetailAlpha);

            tvGainLabel.setText(String.format(Locale.US, "增益微調 g: %.0f%%", params.gainFine * 100f));
            tvGainLabel.setAlpha(eisDetailAlpha);
            seekGain.setProgress(Math.max(0, Math.min(200, Math.round(params.gainFine * 100f))));
            seekGain.setEnabled(eisEnabled);
            seekGain.setAlpha(eisDetailAlpha);

            tvOffsetLabel.setText(String.format(Locale.US, "時間偏移: %+.0f ms", params.timeOffsetMs));
            tvOffsetLabel.setAlpha(eisDetailAlpha);
            seekOffset.setProgress(Math.max(0, Math.min(80, Math.round(params.timeOffsetMs + 40f))));
            seekOffset.setEnabled(eisEnabled);
            seekOffset.setAlpha(eisDetailAlpha);

            cbInvertX.setChecked(params.invertX);
            cbInvertY.setChecked(params.invertY);
            cbInvertRoll.setChecked(params.invertRoll);
            cbRollEnabled.setChecked(params.rollEnabled);
            cbEisDampedBias.setChecked(params.eisDampedBiasEnabled);
            cbEisRsStrips.setChecked(params.eisRsStripsEnabled);
            cbEisVisualHybrid.setChecked(params.eisVisualHybridEnabled);

            cbInvertX.setEnabled(eisEnabled);
            cbInvertX.setAlpha(eisDetailAlpha);
            cbInvertY.setEnabled(eisEnabled);
            cbInvertY.setAlpha(eisDetailAlpha);
            cbInvertRoll.setEnabled(eisEnabled);
            cbInvertRoll.setAlpha(eisDetailAlpha);
            cbRollEnabled.setEnabled(eisEnabled);
            cbRollEnabled.setAlpha(eisDetailAlpha);
            cbEisDampedBias.setEnabled(eisEnabled);
            cbEisDampedBias.setAlpha(eisDetailAlpha);
            cbEisRsStrips.setEnabled(eisEnabled);
            cbEisRsStrips.setAlpha(eisDetailAlpha);
            cbEisVisualHybrid.setEnabled(eisEnabled);
            cbEisVisualHybrid.setAlpha(eisDetailAlpha);

            boolean rollStrengthActive = eisEnabled && params.rollEnabled;
            float rollStrengthAlpha = rollStrengthActive ? 1.0f : 0.40f;
            int rollStrengthColor = rollStrengthActive ? 0xFF00897B : 0xFF5A5A5A;
            styleToggleBtn(btnRollStrengthLow,
                    Math.abs(params.rollStrength - StabParams.ROLL_STRENGTH_LOW) < 0.05f, rollStrengthColor);
            styleToggleBtn(btnRollStrengthMid,
                    Math.abs(params.rollStrength - StabParams.ROLL_STRENGTH_MID) < 0.05f, rollStrengthColor);
            styleToggleBtn(btnRollStrengthHigh,
                    Math.abs(params.rollStrength - StabParams.ROLL_STRENGTH_HIGH) < 0.05f, rollStrengthColor);
            btnRollStrengthLow.setEnabled(rollStrengthActive);
            btnRollStrengthLow.setAlpha(rollStrengthAlpha);
            btnRollStrengthMid.setEnabled(rollStrengthActive);
            btnRollStrengthMid.setAlpha(rollStrengthAlpha);
            btnRollStrengthHigh.setEnabled(rollStrengthActive);
            btnRollStrengthHigh.setAlpha(rollStrengthAlpha);

            boolean dampingActive = eisEnabled && params.eisDampedBiasEnabled;
            float dampingAlpha = dampingActive ? 1.0f : 0.40f;
            int dampingColor = dampingActive ? 0xFF00897B : 0xFF5A5A5A;
            tvEisDampingLabel.setAlpha(dampingAlpha);
            styleToggleBtn(btnEisDampingResponsive,
                    params.eisDampingPreset == StabParams.EIS_DAMPING_RESPONSIVE, dampingColor);
            styleToggleBtn(btnEisDampingBalanced,
                    params.eisDampingPreset == StabParams.EIS_DAMPING_BALANCED, dampingColor);
            styleToggleBtn(btnEisDampingCinematic,
                    params.eisDampingPreset == StabParams.EIS_DAMPING_CINEMATIC, dampingColor);
            btnEisDampingResponsive.setEnabled(dampingActive);
            btnEisDampingResponsive.setAlpha(dampingAlpha);
            btnEisDampingBalanced.setEnabled(dampingActive);
            btnEisDampingBalanced.setAlpha(dampingAlpha);
            btnEisDampingCinematic.setEnabled(dampingActive);
            btnEisDampingCinematic.setAlpha(dampingAlpha);

            boolean rsStripsActive = eisEnabled && params.eisRsStripsEnabled;
            float rsStripsAlpha = rsStripsActive ? 1.0f : 0.40f;
            int rsStripsColor = rsStripsActive ? 0xFF00897B : 0xFF5A5A5A;
            styleToggleBtn(btnEisRs16, params.eisRsStripCount == StabParams.EIS_RS_STRIPS_16, rsStripsColor);
            styleToggleBtn(btnEisRs32, params.eisRsStripCount == StabParams.EIS_RS_STRIPS_32, rsStripsColor);
            styleToggleBtn(btnEisRs64, params.eisRsStripCount == StabParams.EIS_RS_STRIPS_64, rsStripsColor);
            btnEisRs16.setEnabled(rsStripsActive);
            btnEisRs16.setAlpha(rsStripsAlpha);
            btnEisRs32.setEnabled(rsStripsActive);
            btnEisRs32.setAlpha(rsStripsAlpha);
            btnEisRs64.setEnabled(rsStripsActive);
            btnEisRs64.setAlpha(rsStripsAlpha);

            boolean birdOn = params.birdTrackEnabled;
            float birdSubAlpha = birdOn ? 1.0f : 0.40f;
            int birdTierColor = birdOn ? 0xFFD32F2F : 0xFF5A5A5A;
            btnBirdTrackToggle.setText(birdOn ? "鳥追:開" : "鳥追:關");
            styleToggleBtn(btnBirdTrackToggle, birdOn, 0xFFE65100);
            cbBirdTrackPredict.setChecked(params.birdTrackPredictEnabled);
            cbBirdTrackPredict.setEnabled(birdOn);
            cbBirdTrackPredict.setAlpha(birdSubAlpha);
            if (cbBirdFlightPredict != null) {
                cbBirdFlightPredict.setChecked(prefs.isBirdFlightPredictEnabled());
                cbBirdFlightPredict.setEnabled(birdOn);
                cbBirdFlightPredict.setAlpha(birdSubAlpha);
            }
            cbBirdTrackBurnIn.setChecked(params.birdTrackBurnIn);
            cbBirdTrackBurnIn.setEnabled(birdOn);
            cbBirdTrackBurnIn.setAlpha(birdSubAlpha);
            tvBirdTrackTierLabel.setAlpha(birdSubAlpha);
            styleToggleBtn(btnBirdTierEco, params.birdTrackTier == StabParams.BIRD_TIER_ECO, birdTierColor);
            styleToggleBtn(btnBirdTierBalanced, params.birdTrackTier == StabParams.BIRD_TIER_BALANCED, birdTierColor);
            styleToggleBtn(btnBirdTierPerf, params.birdTrackTier == StabParams.BIRD_TIER_PERFORMANCE, birdTierColor);

            if (cbBirdEyePose != null) {
                cbBirdEyePose.setChecked(prefs.isBirdEyePoseEnabled());
            }
            int confPct = Math.round(prefs.getBirdMinScore() * 100f);
            int birdRes = prefs.getBirdInputRes();
            int birdClass = prefs.getBirdClassMode();
            int birdOptColor = birdOn ? 0xFF00838F : 0xFF37474F;
            if (btnBirdConf25 != null) styleToggleBtn(btnBirdConf25, confPct == 25, birdOptColor);
            if (btnBirdConf35 != null) styleToggleBtn(btnBirdConf35, confPct == 35, birdOptColor);
            if (btnBirdConf50 != null) styleToggleBtn(btnBirdConf50, confPct == 50, birdOptColor);
            if (btnBirdConf60 != null) styleToggleBtn(btnBirdConf60, confPct == 60, birdOptColor);
            if (btnBirdConf75 != null) styleToggleBtn(btnBirdConf75, confPct == 75, birdOptColor);
            if (btnBirdResAuto != null) {
                styleToggleBtn(btnBirdResAuto, birdRes == BirdTrackCore.RES_AUTO, birdOptColor);
            }
            if (btnBirdRes320 != null) {
                styleToggleBtn(btnBirdRes320, birdRes == BirdTrackCore.RES_320, birdOptColor);
            }
            if (btnBirdRes416 != null) {
                styleToggleBtn(btnBirdRes416, birdRes == BirdTrackCore.RES_416, birdOptColor);
            }
            if (btnBirdRes640 != null) {
                styleToggleBtn(btnBirdRes640, birdRes == BirdTrackCore.RES_640, birdOptColor);
            }
            if (btnBirdClassMode != null) {
                btnBirdClassMode.setText("類別解碼模式: " + BirdTrackCore.classModeLabel(birdClass) + " ▾");
            }
            if (birdTracker != null) {
                updateBirdRuntimeStatusUi(birdTracker.getRuntimeStatus());
            }
            btnBirdTierEco.setEnabled(birdOn);
            btnBirdTierEco.setAlpha(birdSubAlpha);
            btnBirdTierBalanced.setEnabled(birdOn);
            btnBirdTierBalanced.setAlpha(birdSubAlpha);
            btnBirdTierPerf.setEnabled(birdOn);
            btnBirdTierPerf.setAlpha(birdSubAlpha);

            btnEdgeMode.setText(params.edgeModeLabel() + " ▾");
            styleToggleBtn(btnEdgeMode, false, 0xFF3A3A3A);
            btnEdgeMode.setAlpha(nrEdgeAlpha);
            btnNrMode.setText(params.nrModeLabel() + " ▾");
            styleToggleBtn(btnNrMode, false, 0xFF3A3A3A);
            btnNrMode.setAlpha(nrEdgeAlpha);

            styleToggleBtn(btnColorNative, params.colorProfile == StabParams.COLOR_NATIVE, 0xFF37474F);
            styleToggleBtn(btnColorMaster, params.colorProfile == StabParams.COLOR_MASTER_SOFT, 0xFF00897B);
            styleToggleBtn(btnColorLut, params.colorProfile == StabParams.COLOR_CUSTOM_LUT, 0xFF1976D2);

            tvLutName.setText(params.lutDisplayName.isEmpty() ? "未載入 .cube" : params.lutDisplayName);
            tvLutStrength.setText(String.format(Locale.US, "色彩 / LUT 強度: %.0f%%", params.lutStrength * 100f));
            seekLutStrength.setProgress(Math.round(params.lutStrength * 100f));
            cbApplyLutPhoto.setChecked(params.applyLutToPhoto);
            cbVideoHlg10.setChecked(params.videoHlg10Input);

            styleToggleBtn(btnBitrateStd, params.videoBitrateTier == StabParams.VBITRATE_STD, 0xFF1976D2);
            styleToggleBtn(btnBitrateHigh, params.videoBitrateTier == StabParams.VBITRATE_HIGH, 0xFF1976D2);
            styleToggleBtn(btnBitrateUltra, params.videoBitrateTier == StabParams.VBITRATE_ULTRA, 0xFF1976D2);

            tvSlotConfigTitle.setText("焦段槽位設定 (" + params.activeLensLabel() + " · " + params.currentSlotLabel() + ")");
            styleToggleBtn(btnAccessLogical, params.currentAccessMode() == StabParams.ACCESS_LOGICAL_ZOOM, 0xFF1976D2);
            styleToggleBtn(btnAccessPhysical, params.currentAccessMode() == StabParams.ACCESS_PHYSICAL_ID, 0xFF1976D2);

            btnFpsToggle.setText("拍照預覽 FPS: " + params.targetFps);
            btnRotOverride.setText("預覽旋轉: " + (params.previewRotOverride < 0 ? "自動" : params.previewRotOverride + "°"));
            cbPhotoPreview720p.setChecked(params.photoPreview720p);
            cbPreviewSupersample.setChecked(params.previewSupersampleEnabled);

            cbOisEnabled.setChecked(params.oisEnabled);
            updateOisStatusLabel();
            btnVideoStabMode.setText("原廠系統防抖: " + params.videoStabLabel() + " ▾");
            styleToggleBtn(btnVideoStabMode, params.videoStabMode != StabParams.VSTAB_OFF, 0xFF1976D2);
            cbSuperRes25Mp.setChecked(params.superRes25Mp);
            cbFastGpuMerge.setChecked(params.fastGpuPipeline);
            btnRawQueueLimit.setText("多幀背景佇列上限: " + params.rawQueueLimit + " 組 ▾");
            styleToggleBtn(btnRawQueueLimit, false, 0xFF3A3A3A);
            btnZslWarmTimeout.setText("ZSL 預熱維持秒數: " + params.zslWarmTimeoutLabel() + " ▾");
            styleToggleBtn(btnZslWarmTimeout, false, 0xFF3A3A3A);
            updateQueueBadgeUi();
            styleToggleBtn(btnSaveOrigOnly, params.photoCropSaveMode == StabParams.PHOTO_SAVE_ORIG_ONLY, 0xFF00897B);
            styleToggleBtn(btnSaveCropOnly, params.photoCropSaveMode == StabParams.PHOTO_SAVE_CROP_ONLY, 0xFF1976D2);
            styleToggleBtn(btnSaveBoth, params.photoCropSaveMode == StabParams.PHOTO_SAVE_BOTH, 0xFF5E35B1);

            tvEvLabel.setText(params.evAuto
                    ? "曝光補償 EV: 自動 (0.0)"
                    : ("曝光補償 EV: " + StabParams.formatEvThirdStop(params.evBias)));
            seekEv.setProgress(StabParams.nearestEvThirdIndex(params.effectiveEvBias()));
        } finally {
            isUpdatingUi = prevUpdating;
        }
    }

    private void configureProDialIfOpen() {
        if (proRuler == null || activeProPanel == PRO_NONE) return;
        if (activeProPanel == PRO_ISO) {
            int[] stops = getAvailableIsoStops();
            int refIso = (params.isoAuto && frameMeta.iso > 0) ? frameMeta.iso : params.manualIso;
            proRuler.configure(stops.length, nearestIsoIndex(stops, refIso), 3);
        } else if (activeProPanel == PRO_SHUTTER) {
            long[] stops = getAvailableShutterStopsNs();
            long refExp = (params.shutterAuto && frameMeta.exposureTimeNs > 0L)
                    ? frameMeta.exposureTimeNs : params.manualShutterNs;
            proRuler.configure(stops.length, nearestShutterIndex(stops, refExp), 3);
        } else if (activeProPanel == PRO_EV) {
            proRuler.configure(
                    StabParams.EV_STOP_COUNT,
                    StabParams.nearestEvThirdIndex(params.effectiveEvBias()),
                    3);
        } else if (activeProPanel == PRO_AF) {
            float refDist = (!params.manualFocus && frameMeta.focusDistance >= 0f)
                    ? frameMeta.focusDistance
                    : params.focusDist;
            int idx = minFocusDistance > 0f
                    ? Math.max(0, Math.min(100, Math.round(
                            StabParams.focusDioptersToNormalized(refDist, minFocusDistance) * 100f)))
                    : 100;
            proRuler.configure(101, idx, 10);
        }
    }

    private void syncProStripAndDialUi() {
        if (proDialPanel == null) return;
        if (params.isFullManualExposure() && activeProPanel == PRO_EV) {
            activeProPanel = PRO_NONE;
        }

        final int orange = 0xFFFF8A00;
        final int white = 0xFFFFFFFF;
        final int dimLabel = 0xFFBBBBBB;

        boolean isoSel = (activeProPanel == PRO_ISO) || !params.isoAuto;
        tvProIsoLabel.setText(params.isoAuto ? "Ⓐ ISO" : "ISO");
        tvProIsoLabel.setTextColor(isoSel ? orange : dimLabel);
        tvProIsoVal.setTextColor(isoSel ? orange : white);

        boolean shSel = (activeProPanel == PRO_SHUTTER) || !params.shutterAuto;
        tvProShutterLabel.setText(params.shutterAuto ? "Ⓐ S" : "S");
        tvProShutterLabel.setTextColor(shSel ? orange : dimLabel);
        tvProShutterVal.setTextColor(shSel ? orange : white);

        boolean fullManual = params.isFullManualExposure();
        boolean evSel = (activeProPanel == PRO_EV) || (!fullManual && !params.evAuto);
        tvProEvLabel.setText(fullManual ? "測光" : (params.evAuto ? "Ⓐ EV" : "EV"));
        tvProEvLabel.setTextColor(fullManual ? 0xFF80CBC4 : (evSel ? orange : dimLabel));
        tvProEvVal.setTextColor(fullManual ? 0xFF80CBC4 : (evSel ? orange : white));

        boolean afSel = (activeProPanel == PRO_AF) || params.manualFocus;
        tvProAfLabel.setText(params.manualFocus ? "MF" : "Ⓐ AF");
        tvProAfLabel.setTextColor(afSel ? orange : dimLabel);
        tvProAfVal.setTextColor(afSel ? orange : white);

        if (activeProPanel == PRO_NONE) {
            proDialPanel.setVisibility(View.GONE);
        } else {
            proDialPanel.setVisibility(View.VISIBLE);
            btnDialInput.setVisibility(activeProPanel == PRO_AF ? View.GONE : View.VISIBLE);
            boolean panelAuto = false;
            if (activeProPanel == PRO_ISO) panelAuto = params.isoAuto;
            else if (activeProPanel == PRO_SHUTTER) panelAuto = params.shutterAuto;
            else if (activeProPanel == PRO_EV) panelAuto = params.evAuto;
            else if (activeProPanel == PRO_AF) panelAuto = !params.manualFocus;
            btnDialAuto.setBackgroundTintList(ColorStateList.valueOf(panelAuto ? orange : 0xFF424242));
            btnDialAuto.setTextColor(panelAuto ? 0xFF111111 : white);
        }

        refreshLiveProReadouts();
    }

    private void refreshLiveProReadouts() {
        if (tvProIsoVal == null || params == null) return;
        String isoText;
        if (params.isoAuto) {
            isoText = frameMeta.iso > 0 ? String.valueOf(frameMeta.iso) : "--";
        } else {
            isoText = String.valueOf(params.manualIso);
        }
        tvProIsoVal.setText(isoText);

        String shText;
        if (params.shutterAuto) {
            shText = StabParams.formatShutterCompactNs(frameMeta.exposureTimeNs);
        } else {
            shText = StabParams.formatShutterCompactNs(params.manualShutterNs);
        }
        tvProShutterVal.setText(shText);

        String evText;
        if (params.isFullManualExposure()) {
            evText = lumaMeter.hasMeasuredEv() ? formatEvReadout(lumaMeter.getMeasuredEvDelta()) : "--";
        } else {
            evText = formatEvReadout(params.effectiveEvBias());
        }
        tvProEvVal.setText(evText);

        float afNorm = -1f;
        String afText;
        if (minFocusDistance > 0f) {
            if (params.manualFocus) {
                afNorm = StabParams.focusDioptersToNormalized(params.focusDist, minFocusDistance);
                afText = String.format(Locale.US, "%.2f", afNorm);
            } else if (frameMeta.focusDistance >= 0f) {
                afNorm = StabParams.focusDioptersToNormalized(frameMeta.focusDistance, minFocusDistance);
                afText = String.format(Locale.US, "%.2f", afNorm);
            } else {
                afText = "--";
            }
        } else {
            afText = "AF";
        }
        tvProAfVal.setText(afText);

        if (proDialPanel != null && proDialPanel.getVisibility() == View.VISIBLE && tvDialValue != null) {
            if (activeProPanel == PRO_ISO) {
                tvDialValue.setText(isoText);
                if (params.isoAuto && frameMeta.iso > 0 && proRuler != null && !proRuler.isDragging()) {
                    int[] stops = getAvailableIsoStops();
                    proRuler.setSelectedIndex(nearestIsoIndex(stops, frameMeta.iso));
                }
            } else if (activeProPanel == PRO_SHUTTER) {
                tvDialValue.setText(shText);
                if (params.shutterAuto && frameMeta.exposureTimeNs > 0L && proRuler != null && !proRuler.isDragging()) {
                    long[] stops = getAvailableShutterStopsNs();
                    proRuler.setSelectedIndex(nearestShutterIndex(stops, frameMeta.exposureTimeNs));
                }
            } else if (activeProPanel == PRO_EV) {
                tvDialValue.setText(evText);
                if (proRuler != null && !proRuler.isDragging()) {
                    proRuler.setSelectedIndex(StabParams.nearestEvThirdIndex(params.effectiveEvBias()));
                }
            } else if (activeProPanel == PRO_AF) {
                tvDialValue.setText(afText);
                if (minFocusDistance > 0f && afNorm >= 0f && proRuler != null && !proRuler.isDragging()) {
                    proRuler.setSelectedIndex(Math.max(0, Math.min(100, Math.round(afNorm * 100f))));
                }
            }
        }
        if (drawerContainer != null && drawerContainer.getVisibility() == View.VISIBLE) {
            updateOisStatusLabel();
        }
    }

    private void updateOisStatusLabel() {
        if (cbOisEnabled == null) return;
        String suffix = frameMeta.activeOisMode >= 0
                ? (" [HAL實回:" + frameMeta.activeOisMode + "]")
                : "";
        cbOisEnabled.setText("啟用硬體 OIS（光學防抖）" + suffix);
    }

    private static String formatEvReadout(float ev) {
        return StabParams.formatEvThirdStop(ev);
    }

    private int[] getAvailableIsoStops() {
        int minIso = 50;
        int maxIso = 16000;
        if (capsInfo != null && capsInfo.isoRange != null) {
            minIso = capsInfo.isoRange.getLower();
            maxIso = capsInfo.isoRange.getUpper();
        }
        List<Integer> list = new ArrayList<>();
        for (int s : StabParams.ISO_STOPS) {
            if (s >= minIso && s <= maxIso) {
                list.add(s);
            }
        }
        if (list.isEmpty()) {
            list.add(Math.max(minIso, Math.min(maxIso, 400)));
        }
        int[] out = new int[list.size()];
        for (int i = 0; i < list.size(); i++) out[i] = list.get(i);
        return out;
    }

    private long[] getAvailableShutterStopsNs() {
        long minExp = 20_000L;
        long maxExp = 1_000_000_000L;
        if (capsInfo != null && capsInfo.exposureRange != null) {
            minExp = capsInfo.exposureRange.getLower();
            maxExp = capsInfo.exposureRange.getUpper();
        }
        List<Long> list = new ArrayList<>();
        for (long s : StabParams.SHUTTER_NS_STOPS) {
            if (s >= minExp && s <= maxExp) {
                list.add(s);
            }
        }
        if (list.isEmpty()) {
            list.add(Math.max(minExp, Math.min(maxExp, 1_000_000L)));
        }
        long[] out = new long[list.size()];
        for (int i = 0; i < list.size(); i++) out[i] = list.get(i);
        return out;
    }

    private static int nearestIsoIndex(int[] stops, int iso) {
        int bestIdx = 0;
        int bestDiff = Integer.MAX_VALUE;
        for (int i = 0; i < stops.length; i++) {
            int d = Math.abs(stops[i] - iso);
            if (d < bestDiff) {
                bestDiff = d;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static int nearestShutterIndex(long[] stops, long ns) {
        int bestIdx = 0;
        double bestDiff = Double.MAX_VALUE;
        double logTarget = Math.log(Math.max(1L, ns));
        for (int i = 0; i < stops.length; i++) {
            double d = Math.abs(Math.log(Math.max(1L, stops[i])) - logTarget);
            if (d < bestDiff) {
                bestDiff = d;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private void showManualExposureInputDialog() {
        final int panel = activeProPanel;
        EditText input = new EditText(this);
        String title;
        if (panel == PRO_ISO) {
            int lo = (capsInfo != null && capsInfo.isoRange != null) ? capsInfo.isoRange.getLower() : 100;
            int hi = (capsInfo != null && capsInfo.isoRange != null) ? capsInfo.isoRange.getUpper() : 16000;
            title = "輸入 ISO (" + lo + " ~ " + hi + ")";
            input.setInputType(InputType.TYPE_CLASS_NUMBER);
            input.setText(String.valueOf(params.isoAuto && frameMeta.iso > 0 ? frameMeta.iso : params.manualIso));
        } else if (panel == PRO_SHUTTER) {
            title = "輸入快門（例: 1000 表 1/1000s，或 0.5s）";
            input.setInputType(InputType.TYPE_CLASS_TEXT);
            long refNs = params.shutterAuto && frameMeta.exposureTimeNs > 0L ? frameMeta.exposureTimeNs : params.manualShutterNs;
            input.setText(StabParams.formatShutterNs(refNs));
        } else if (panel == PRO_EV) {
            title = "輸入曝光補償 EV (-3.0 ~ +3.0，自動對齊 1/3 檔)";
            input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
            input.setText(StabParams.formatEvThirdStop(params.effectiveEvBias()));
        } else {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(input)
                .setPositiveButton("套用", (d, w) -> {
                    String txt = input.getText().toString().trim();
                    if (panel == PRO_ISO) {
                        try {
                            int val = Integer.parseInt(txt);
                            int lo = (capsInfo != null && capsInfo.isoRange != null) ? capsInfo.isoRange.getLower() : 50;
                            int hi = (capsInfo != null && capsInfo.isoRange != null) ? capsInfo.isoRange.getUpper() : 16000;
                            val = Math.max(lo, Math.min(hi, val));
                            prefs.setIsoAuto(false);
                            prefs.setManualIso(val);
                            pushParams(false);
                            configureProDialIfOpen();
                        } catch (NumberFormatException e) {
                            Toast.makeText(this, "請輸入有效整數 ISO", Toast.LENGTH_SHORT).show();
                        }
                    } else if (panel == PRO_SHUTTER) {
                        long ns = parseShutterInputNs(txt);
                        if (ns <= 0L) {
                            Toast.makeText(this, "格式不正確（請輸入如 1000、1/500 或 0.5s）", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (capsInfo != null && capsInfo.exposureRange != null) {
                            ns = Math.max(capsInfo.exposureRange.getLower(), Math.min(capsInfo.exposureRange.getUpper(), ns));
                        }
                        prefs.setShutterAuto(false);
                        prefs.setManualShutterNs(ns);
                        pushParams(false);
                        configureProDialIfOpen();
                    } else if (panel == PRO_EV) {
                        try {
                            float ev = StabParams.snapEvToThirdStop(Float.parseFloat(txt));
                            prefs.setEvBias(ev);
                            if (overlayView != null) overlayView.updateMeterEvDisplay(ev);
                            pushParams(false);
                            configureProDialIfOpen();
                        } catch (NumberFormatException e) {
                            Toast.makeText(this, "請輸入有效 EV 數值", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showNrModePicker() {
        final int[] modes = {
                StabParams.NR_MINIMAL,
                StabParams.NR_OFF,
                StabParams.NR_FAST,
                StabParams.NR_HQ,
                StabParams.NR_AUTO
        };
        final String[] labels = {
                "極低 (保留細節，推薦)",
                "關閉 (原生噪點)",
                "快速 (低延遲)",
                "高畫質 (極淨低噪)",
                "系統預設"
        };
        int cur = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == params.nrMode) {
                cur = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("選擇降噪模式 (單張拍照 / 錄影生效)")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    prefs.setNrMode(modes[which]);
                    pushParams(false);
                    d.dismiss();
                    if (!CameraController.shouldApplyUserNrAndEdge(params)) {
                        Toast.makeText(this, "提示：拍照多幀/純RAW模式自動由管線控制，此項僅影響單張直出與錄影", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showEdgeModePicker() {
        final int[] modes = {
                StabParams.EDGE_OFF,
                StabParams.EDGE_FAST,
                StabParams.EDGE_HQ,
                StabParams.EDGE_AUTO
        };
        final String[] labels = {
                "關閉 (自然無數位銳化，推薦)",
                "低 (輕微銳化)",
                "高 (高強度銳化)",
                "系統預設"
        };
        int cur = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == params.edgeMode) {
                cur = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("選擇銳化模式 (單張拍照 / 錄影生效)")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    prefs.setEdgeMode(modes[which]);
                    pushParams(false);
                    d.dismiss();
                    if (!CameraController.shouldApplyUserNrAndEdge(params)) {
                        Toast.makeText(this, "提示：拍照多幀/純RAW模式自動由管線控制，此項僅影響單張直出與錄影", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showTeleconverterPicker() {
        final float[] presets = prefs.getTcPresets();
        final String[] labels = new String[presets.length + 2];
        int cur = presets.length;
        for (int i = 0; i < presets.length; i++) {
            float tc = presets[i];
            float defZ = Prefs.defaultCropForTc(tc);
            if (Math.abs(tc - 1.0f) < 0.015f) {
                labels[i] = String.format(Locale.US, "1.0x (無增距鏡 · Z=%.2fx)", defZ);
            } else {
                labels[i] = String.format(Locale.US, "%sx 增距鏡 (Z=%.2fx)", StabParams.formatTcFactor(tc), defZ);
            }
            if (Math.abs(params.tcFactor - tc) < 0.02f) {
                cur = i;
            }
        }
        labels[presets.length] = "單次自訂倍率...";
        labels[presets.length + 1] = "管理增距選單...";

        new AlertDialog.Builder(this)
                .setTitle("選擇外掛增距鏡倍率")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    d.dismiss();
                    if (which >= 0 && which < presets.length) {
                        prefs.setTcPreset(presets[which]);
                        pushParams(true);
                    } else if (which == presets.length) {
                        showCustomTcDialog();
                    } else {
                        showEditTcPresetsDialog();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void updateBirdRuntimeStatusUi(BirdTracker.RuntimeStatus status) {
        if (tvBirdRuntimeStatus == null) return;
        BirdTracker.RuntimeStatus s = (status != null) ? status : BirdTracker.RuntimeStatus.IDLE;
        tvBirdRuntimeStatus.setText(s.toSettingsSummary());
        if (!s.active) {
            tvBirdRuntimeStatus.setTextColor(0xFFB0BEC5);
        } else if (s.usingGpu) {
            tvBirdRuntimeStatus.setTextColor(0xFF81C784);
        } else if (s.fellBackToCpu) {
            tvBirdRuntimeStatus.setTextColor(0xFFFF8A65);
        } else {
            tvBirdRuntimeStatus.setTextColor(0xFFFFD54F);
        }
    }

    private void showBirdClassModePicker() {
        final int[] modes = {
                BirdTrackCore.CLASS_MODE_AUTO,
                BirdTrackCore.CLASS_MODE_COCO,
                BirdTrackCore.CLASS_MODE_SINGLE,
                BirdTrackCore.CLASS_MODE_BIRD_HEAD,
                BirdTrackCore.CLASS_MODE_EYE_POSE
        };
        final String[] labels = {
                "自動（依模型輸出通道自動判斷）",
                "COCO 80 類（bird = class 14）",
                "單類鳥（自訓 1 類模型，class 0 = bird）",
                "雙類鳥＋鳥頭（class 0 = bird, class 1 = bird_head）",
                "鳥眼關鍵點（YOLO11n-pose 6 點鳥眼／鳥頭對焦）"
        };
        int curMode = prefs.getBirdClassMode();
        int cur = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == curMode) {
                cur = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("選擇鳥類偵測類別解碼模式")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    prefs.setBirdClassMode(modes[which]);
                    pushParams(false);
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showEditTcPresetsDialog() {
        final EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        input.setHint("例如：1.0, 1.4, 2.0, 3.5");
        input.setText(StabParams.formatTcPresetsCsv(prefs.getTcPresets()));
        input.setSelection(input.getText().length());

        new AlertDialog.Builder(this)
                .setTitle("自訂增距倍率選單")
                .setMessage("以逗號分隔常用倍率（範圍 0.5～30.0，最多 10 組，會自動保留 1.0x）：")
                .setView(input)
                .setPositiveButton("儲存", (d, w) -> {
                    String raw = input.getText().toString().trim();
                    float[] parsed = StabParams.parseTcPresetsCsv(raw);
                    prefs.setTcPresets(parsed);
                    syncUiFromParams();
                    Toast.makeText(this, "已更新增距選單：" + StabParams.formatTcPresetsDisplay(parsed), Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("恢復預設", (d, w) -> {
                    prefs.resetTcPresets();
                    syncUiFromParams();
                    Toast.makeText(this, "已恢復預設增距選單（1.0x / 1.7x / 3.5x）", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void syncLockButtonsUi() {
        if (btnAeLock != null) {
            btnAeLock.setText(aeLockedState ? "🔒 AE" : "AE-L");
            styleToggleBtn(btnAeLock, aeLockedState, 0xFFFF8A00);
        }
        if (btnAfLock != null) {
            btnAfLock.setText(afLockedState ? "🔒 AF" : "AF-L");
            styleToggleBtn(btnAfLock, afLockedState, 0xFF00ACC1);
        }
    }

    private void showPhotoStackPicker() {
        int targetEngine = params.isIszZoomSlot() ? StabParams.MF_ENGINE_YUV : params.photoMfEngine;
        boolean multiIsYuv = (targetEngine == StabParams.MF_ENGINE_YUV) || (capsInfo != null && !capsInfo.hasRaw);
        boolean multiIsHybrid = !multiIsYuv && (targetEngine == StabParams.MF_ENGINE_HYBRID);
        String engTag = params.isIszZoomSlot() ? "YUV ISZ"
                : (multiIsHybrid ? "RAW+YUV 混合" : (multiIsYuv ? "YUV" : "RAW"));
        String zslSuffix = multiIsHybrid ? "高畫質融合" : "ZSL零延遲＋頻域融合";
        String hdrEv = multiIsYuv ? "-0.5EV" : "-1EV";
        final String[] labels = {
                "單張直出（原生硬體 JPG/HEIC）",
                "★ RAW 單張顯影（GPU 直解＋無塗抹）",
                "★ " + engTag + " 多幀降噪 · 2幀（" + zslSuffix + "）",
                "★ " + engTag + " 多幀降噪 · 3幀（" + zslSuffix + "）",
                "★ " + engTag + " 多幀降噪 · 4幀（推薦｜" + zslSuffix + "）",
                "★ " + engTag + " 多幀降噪 · 6幀（極致細節｜" + (multiIsHybrid ? "RAW+YUV頻域" : "ZSL零延遲＋頻域") + "）",
                "★ " + engTag + " HDR+ 欠曝 · 4幀（" + hdrEv + "壓高光＋頻域融合）",
                "★ " + engTag + " HDR+ 欠曝 · 6幀（GCam路線｜高動態＋頻域）"
        };
        final int[] modes = {
                StabParams.STACK_SINGLE,
                StabParams.STACK_RAW_SINGLE,
                StabParams.STACK_RAW_MFNR,
                StabParams.STACK_RAW_MFNR,
                StabParams.STACK_RAW_MFNR,
                StabParams.STACK_RAW_MFNR,
                StabParams.STACK_RAW_HDR_GCAM,
                StabParams.STACK_RAW_HDR_GCAM
        };
        final int[] frameCounts = {4, 1, 2, 3, 4, 6, 4, 6};
        int cur = 0;
        int effFrames = params.effectiveStackFrames();
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == params.photoStackMode
                    && (modes[i] == StabParams.STACK_SINGLE
                    || modes[i] == StabParams.STACK_RAW_SINGLE
                    || frameCounts[i] == effFrames)) {
                cur = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("選擇拍照模式與合成幀數")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    d.dismiss();
                    int chosenMode = modes[which];
                    if (chosenMode == StabParams.STACK_RAW_SINGLE && capsInfo != null && !capsInfo.hasRaw) {
                        Toast.makeText(this, "此鏡頭未開放 RAW_SENSOR 能力", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    int nextFrames = (chosenMode == StabParams.STACK_RAW_SINGLE) ? params.photoStackFrames : frameCounts[which];
                    prefs.setPhotoStack(chosenMode, nextFrames, params.photoStackMode);
                    pushParams(false);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showPhotoEnginePicker() {
        final String[] labels = {
                "1x 原生 RAW 多幀（頻域融合｜微細節與高光寬容最佳）",
                "1x 全解析 YUV 多幀（OPPO AI色彩＋快拍低負擔）",
                "RAW+YUV 混合實驗（RAW細節/高光＋YUV色調層次）"
        };
        final int[] engines = {
                StabParams.MF_ENGINE_RAW,
                StabParams.MF_ENGINE_YUV,
                StabParams.MF_ENGINE_HYBRID
        };
        int cur = 0;
        for (int i = 0; i < engines.length; i++) {
            if (engines[i] == params.photoMfEngine) {
                cur = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("1x 原生多幀合成引擎（ISZ 變焦固定走 12MP YUV）")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    d.dismiss();
                    int chosen = engines[which];
                    if ((chosen == StabParams.MF_ENGINE_RAW || chosen == StabParams.MF_ENGINE_HYBRID)
                            && capsInfo != null && !capsInfo.hasRaw) {
                        Toast.makeText(this, "此鏡頭未開放 RAW_SENSOR，僅可使用 YUV 多幀", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    prefs.setPhotoMfEngine(chosen);
                    pushParams(false);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static long parseShutterInputNs(String raw) {
        if (raw == null) return -1L;
        String s = raw.trim().toLowerCase(Locale.US).replace(" ", "");
        if (s.isEmpty()) return -1L;
        try {
            if (s.startsWith("1/")) {
                String rest = s.substring(2).replace("s", "");
                double denom = Double.parseDouble(rest);
                return denom > 0 ? Math.round(1_000_000_000.0 / denom) : -1L;
            }
            if (s.endsWith("s")) {
                double sec = Double.parseDouble(s.substring(0, s.length() - 1));
                return sec > 0 ? Math.round(sec * 1_000_000_000.0) : -1L;
            }
            double val = Double.parseDouble(s);
            if (val <= 0) return -1L;
            if (s.contains(".") || val <= 2.0) {
                return Math.round(val * 1_000_000_000.0);
            }
            return Math.round(1_000_000_000.0 / val);
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private void rebuildDynamicLensBar() {
        if (lensBarContainer == null || params == null) return;
        int count = params.lensCount();
        lensBarContainer.removeAllViews();
        dynamicLensButtons.clear();
        float density = getResources().getDisplayMetrics().density;
        int hPx = Math.round(44f * density);
        int marginPx = Math.round(4f * density);
        int padPx = Math.round(2f * density);
        for (int i = 0; i < count; i++) {
            final int lensIdx = i;
            Button btn = new Button(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, hPx, 1f);
            if (i > 0) lp.setMarginStart(marginPx);
            btn.setLayoutParams(lp);
            btn.setGravity(android.view.Gravity.CENTER);
            btn.setLineSpacing(0f, 0.95f);
            btn.setMaxLines(2);
            btn.setMinWidth(0);
            btn.setMinHeight(0);
            btn.setPadding(padPx, padPx, padPx, padPx);
            btn.setAllCaps(false);
            btn.setTextSize(11f);
            btn.setTypeface(null, android.graphics.Typeface.BOLD);
            btn.setOnClickListener(v -> {
                if (isRecording) {
                    Toast.makeText(this, "錄影中無法切換鏡頭", Toast.LENGTH_SHORT).show();
                    return;
                }
                LensCatalog.LensSpec spec = params.deviceProfile.getLens(lensIdx);
                float equivMm = (spec != null) ? spec.equivFocalMm : 24f;
                if (StabMath.shouldResetTcOnLensTap(equivMm, params.tcFactor)) {
                    prefs.setTcPreset(1.0f);
                }
                prefs.tapLensCycleOrSwitch(lensIdx, params.activeSlot);
                pushParams(true);
            });
            lensBarContainer.addView(btn);
            dynamicLensButtons.add(btn);
        }
        lastBuiltProfile = params.deviceProfile;
        syncDynamicLensBar();
    }

    private void syncDynamicLensBar() {
        if (lensBarContainer == null || params == null) return;
        int count = params.lensCount();
        if (params.deviceProfile != lastBuiltProfile || dynamicLensButtons.size() != count) {
            rebuildDynamicLensBar();
            return;
        }
        int activeLens = params.activeLens();
        for (int i = 0; i < count; i++) {
            Button btn = dynamicLensButtons.get(i);
            boolean isActive = (activeLens == i);
            int slot = isActive ? params.activeSlot : prefs.getLastSlotForLens(i);
            btn.setText(params.lensButtonLabel(i, slot, isActive));
            styleToggleBtn(btn, isActive, 0xFF00897B);
        }
    }

    private void showRawQueueLimitPicker() {
        final int[] limits = {1, 2, 3, 4, 5, 6};
        final String[] labels = {
                "1 組（最省記憶體）",
                "2 組（低記憶體保護）",
                "3 組（預設推薦）",
                "4 組（進階測試）",
                "5 組（高負載測試）",
                "6 組（極限測試）"
        };
        int cur = 2;
        for (int i = 0; i < limits.length; i++) {
            if (limits[i] == params.rawQueueLimit) {
                cur = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("設定多幀 RAW 背景佇列上限")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    d.dismiss();
                    prefs.setRawQueueLimit(limits[which]);
                    pushParams(false);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showZslWarmTimeoutPicker() {
        final int[] timeouts = {5, 10, 20, 30, 0};
        final String[] labels = {
                "5 秒（極致省電，拍後短暫預熱）",
                "10 秒（預設推薦，連拍後保持預熱）",
                "20 秒（較長待機預熱窗）",
                "30 秒（長時間待機預熱窗）",
                "常開 (0)（持續背景串流，高耗電）"
        };
        int cur = 1;
        for (int i = 0; i < timeouts.length; i++) {
            if (timeouts[i] == params.zslWarmTimeoutSec) {
                cur = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("設定智慧 ZSL 預熱維持秒數")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    d.dismiss();
                    prefs.setZslWarmTimeoutSec(timeouts[which]);
                    pushParams(false);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void updateZslButtonUi() {
        if (btnPhotoZsl == null || params == null) return;
        boolean zslSupported = params.isZslSupportedForCurrentMode();
        boolean zslOn = params.isEffectiveZslEnabled();
        if (params.isIszZoomSlot()) {
            btnPhotoZsl.setText("ZSL:ISZ關");
            styleToggleBtn(btnPhotoZsl, false, 0xFF3A3A3A);
            btnPhotoZsl.setAlpha(0.48f);
        } else if (!zslOn) {
            btnPhotoZsl.setText("ZSL:關");
            styleToggleBtn(btnPhotoZsl, false, 0xFF3A3A3A);
            btnPhotoZsl.setAlpha(zslSupported ? 1.0f : 0.48f);
        } else if (params.zslWarmTimeoutSec <= 0) {
            btnPhotoZsl.setText("ZSL:開");
            styleToggleBtn(btnPhotoZsl, true, 0xFF00897B);
            btnPhotoZsl.setAlpha(1.0f);
        } else if (frameMeta != null && frameMeta.zslRuntimeWarm) {
            btnPhotoZsl.setText("ZSL:預熱");
            styleToggleBtn(btnPhotoZsl, true, 0xFFEF6C00);
            btnPhotoZsl.setAlpha(1.0f);
        } else {
            btnPhotoZsl.setText("ZSL:待命");
            styleToggleBtn(btnPhotoZsl, true, 0xFF37474F);
            btnPhotoZsl.setAlpha(1.0f);
        }
    }

    private void updateQueueBadgeUi() {
        if (tvQueueBadge == null) return;
        if (pendingRawJobs > 0) {
            tvQueueBadge.setText("處理 " + pendingRawJobs);
            tvQueueBadge.setVisibility(View.VISIBLE);
        } else {
            tvQueueBadge.setVisibility(View.GONE);
        }
    }

    private void updatePrimaryActionUi() {
        if (params.captureMode == StabParams.MODE_VIDEO) {
            btnPrimaryAction.setEnabled(true);
            btnPrimaryAction.setAlpha(1.0f);
            if (isRecording) {
                long sec = Math.max(0L, (SystemClock.uptimeMillis() - recStartMs) / 1000L);
                btnPrimaryAction.setTextSize(15f);
                btnPrimaryAction.setText(String.format(Locale.US, "■ 停止\n%02d:%02d", sec / 60L, sec % 60L));
                btnPrimaryAction.setBackgroundTintList(ColorStateList.valueOf(0xFFD32F2F));
                btnPrimaryAction.setTextColor(0xFFFFFFFF);
            } else {
                btnPrimaryAction.setTextSize(19f);
                btnPrimaryAction.setText("錄影");
                btnPrimaryAction.setBackgroundTintList(ColorStateList.valueOf(0xFFB71C1C));
                btnPrimaryAction.setTextColor(0xFFFFFFFF);
            }
        } else {
            boolean rawMode = params.isRawPipelineMode();
            boolean queueFull = rawMode && (pendingRawJobs >= params.rawQueueLimit);
            if (isCapturingRaw) {
                btnPrimaryAction.setEnabled(false);
                btnPrimaryAction.setAlpha(0.65f);
                btnPrimaryAction.setTextSize(15f);
                btnPrimaryAction.setText("擷取中...");
                btnPrimaryAction.setBackgroundTintList(ColorStateList.valueOf(0xFF757575));
                btnPrimaryAction.setTextColor(0xFFE0E0E0);
            } else if (queueFull) {
                btnPrimaryAction.setEnabled(false);
                btnPrimaryAction.setAlpha(0.75f);
                btnPrimaryAction.setTextSize(14f);
                btnPrimaryAction.setText("佇列滿\n" + pendingRawJobs + "/" + params.rawQueueLimit);
                btnPrimaryAction.setBackgroundTintList(ColorStateList.valueOf(0xFF616161));
                btnPrimaryAction.setTextColor(0xFFFFCC80);
            } else {
                btnPrimaryAction.setEnabled(true);
                btnPrimaryAction.setAlpha(1.0f);
                btnPrimaryAction.setTextSize(19f);
                btnPrimaryAction.setText("拍照");
                btnPrimaryAction.setBackgroundTintList(ColorStateList.valueOf(0xFFE0E0E0));
                btnPrimaryAction.setTextColor(0xFF111111);
            }
        }
    }

    private void styleToggleBtn(Button btn, boolean active, int activeColor) {
        btn.setBackgroundTintList(ColorStateList.valueOf(active ? activeColor : 0xFF3A3A3A));
        btn.setTextColor(0xFFFFFFFF);
    }

    private void showPhotoResolutionPicker() {
        if (capsInfo == null || capsInfo.photoSizes.isEmpty()) {
            Toast.makeText(this, "尚未取得相機解析度清單", Toast.LENGTH_SHORT).show();
            return;
        }
        List<CameraController.PhotoSizeOption> opts = capsInfo.photoSizes;
        List<String> labels = new ArrayList<>();
        labels.add(params.photoOutputsCropped()
                ? "自動最大 (Camera2上限 12.6MP，依裁切設定輸出)"
                : "自動最大 (Camera2 上限 12.6MP / 完整原像素)");
        for (CameraController.PhotoSizeOption o : opts) {
            double mp = o.area() / 1_000_000.0;
            String tag = o.isMaxRes ? " [高像素MaxRes]" : "";
            labels.add(String.format(Locale.US, "%d × %d (%.1f MP)%s", o.width, o.height, mp, tag));
        }
        new AlertDialog.Builder(this)
                .setTitle("選擇拍照感測器輸出解析度")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        prefs.setPhotoResolution(0, 0);
                    } else {
                        CameraController.PhotoSizeOption chosen = opts.get(which - 1);
                        prefs.setPhotoResolution(chosen.width, chosen.height);
                    }
                    pushParams(false);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showVideoSamplePicker() {
        final String[] labels = {
                "標準採樣（與輸出解析度匹配）",
                "4K 超採（同步切換 1080p）",
                "8K 超採（同步切換 4K 30fps）"
        };
        final int[] modes = {
                StabParams.VSAMPLE_NATIVE,
                StabParams.VSAMPLE_4K_16_9,
                StabParams.VSAMPLE_8K_16_9
        };
        int cur = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i] == params.videoOversample) {
                cur = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("選擇錄影採樣模式")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    d.dismiss();
                    prefs.setVideoOversampleSynced(modes[which]);
                    pushParams(false);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showVideoFpsPicker() {
        final int[] candidates = {24, 30, 60};
        final List<Integer> validFps = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        for (int f : candidates) {
            boolean ok = (capsInfo == null) || capsInfo.supportedNormalFps.contains(f);
            if (ok) {
                validFps.add(f);
                labels.add(f + " fps");
            }
        }
        if (validFps.isEmpty()) {
            validFps.add(30);
            labels.add("30 fps");
        }
        new AlertDialog.Builder(this)
                .setTitle("選擇錄影幀率 (FPS)")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    int chosenFps = validFps.get(which);
                    if (chosenFps != 30 && params.videoOversample == StabParams.VSAMPLE_8K_16_9) {
                        Toast.makeText(this, "8K 超採僅支援 30fps，已自動切換標準採樣", Toast.LENGTH_SHORT).show();
                    }
                    prefs.setVideoFpsSynced(chosenFps, params.videoOversample);
                    pushParams(false);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showCustomTcDialog() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setText(String.format(Locale.US, "%.2f", params.tcFactor));
        new AlertDialog.Builder(this)
                .setTitle("自訂增距鏡倍率")
                .setView(input)
                .setPositiveButton("套用", (d, w) -> {
                    try {
                        float val = Float.parseFloat(input.getText().toString().trim());
                        if (Float.isFinite(val) && val >= StabParams.MIN_TC_FACTOR && val <= StabParams.MAX_TC_FACTOR) {
                            prefs.setTcCustom(val);
                            pushParams(false);
                        } else {
                            Toast.makeText(this, "請輸入 0.5 ~ 30.0 之間的數值", Toast.LENGTH_SHORT).show();
                        }
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, "格式不正確", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showPhysicalIdPicker() {
        CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        if (cm == null) return;
        Map<String, String> candidates = new LinkedHashMap<>();
        try {
            String[] listed = cm.getCameraIdList();
            for (String id : listed) {
                addCandidateDesc(cm, id, "系統", candidates);
                CameraCharacteristics c = cm.getCameraCharacteristics(id);
                Set<String> phys = c.getPhysicalCameraIds();
                if (phys != null) {
                    for (String pid : phys) {
                        if (!candidates.containsKey(pid)) {
                            addCandidateDesc(cm, pid, "實體子鏡頭", candidates);
                        }
                    }
                }
            }
            for (int i = 0; i <= 63; i++) {
                String probe = String.valueOf(i);
                if (!candidates.containsKey(probe)) {
                    addCandidateDesc(cm, probe, "探測", candidates);
                }
            }
        } catch (Exception e) {
            Toast.makeText(this, "列舉鏡頭失敗: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            return;
        }
        if (candidates.isEmpty()) {
            Toast.makeText(this, "找不到候選鏡頭 ID", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<String> keys = new ArrayList<>(candidates.keySet());
        final String[] labels = candidates.values().toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setTitle("選擇 " + params.activeLensLabel() + " 實體鏡頭 ID")
                .setItems(labels, (d, which) -> {
                    String chosenId = keys.get(which);
                    etSlotPhysId.setText(chosenId);
                    prefs.setLensPhysicalId(params.activeLens(), chosenId);
                    prefs.setSlotAccessMode(params.activeSlot, StabParams.ACCESS_PHYSICAL_ID);
                    pushParams(true);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void addCandidateDesc(CameraManager cm, String id, String tag, Map<String, String> out) {
        try {
            CameraCharacteristics c = cm.getCameraCharacteristics(id);
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            String fStr = facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT ? "前" : "後";
            float[] focals = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            out.put(id, "ID \"" + id + "\" [" + tag + "/" + fStr + "] f=" + Arrays.toString(focals) + "mm");
        } catch (Exception ignored) {
        }
    }

    private void pickCubeLutFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_PICK_LUT);
        } catch (Exception e) {
            Toast.makeText(this, "無法開啟檔案選擇器: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void importCubeLutFromUri(Uri uri) {
        String displayName = queryDisplayName(uri);
        bgExecutor.execute(() -> {
            File outFile = new File(getFilesDir(), "custom.cube");
            File tmpFile = new File(getFilesDir(), "custom_tmp.cube");
            try (InputStream is = getContentResolver().openInputStream(uri);
                 FileOutputStream fos = new FileOutputStream(tmpFile)) {
                if (is == null) throw new IllegalStateException("無法開啟檔案");
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
            } catch (Exception e) {
                tmpFile.delete();
                mainHandler.post(() -> Toast.makeText(this, "讀取 LUT 失敗: " + e.getMessage(), Toast.LENGTH_LONG).show());
                return;
            }

            try {
                CubeLut parsed = CubeLut.parseFile(tmpFile);
                if (!tmpFile.renameTo(outFile)) {
                    // Fallback copy if rename fails
                    outFile.delete();
                    if (!tmpFile.renameTo(outFile)) {
                        throw new IllegalStateException("儲存 LUT 失敗");
                    }
                }
                final String finalName = !parsed.title.isEmpty() ? parsed.title : displayName;
                mainHandler.post(() -> {
                    loadedLut = parsed;
                    if (renderThread != null) renderThread.setLut(parsed);
                    if (cameraController != null) cameraController.setActiveLut(parsed);
                    prefs.setLutFile(outFile.getAbsolutePath(), finalName);
                    prefs.setColorProfile(StabParams.COLOR_CUSTOM_LUT);
                    pushParams(false);
                    Toast.makeText(this, "已套用 3D LUT (" + parsed.size + "³): " + finalName, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                tmpFile.delete();
                mainHandler.post(() -> Toast.makeText(this, "無效的 .cube 檔: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        });
    }

    private void loadSavedLutAsync(String path) {
        bgExecutor.execute(() -> {
            File f = new File(path);
            if (!f.exists()) return;
            try {
                CubeLut parsed = CubeLut.parseFile(f);
                mainHandler.post(() -> {
                    loadedLut = parsed;
                    if (renderThread != null) renderThread.setLut(parsed);
                    if (cameraController != null) cameraController.setActiveLut(parsed);
                });
            } catch (Exception ignored) {
            }
        });
    }

    private String queryDisplayName(Uri uri) {
        String name = "custom.cube";
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = cursor.getString(idx);
            }
        } catch (Exception ignored) {
        }
        return name;
    }

    private void startRecordingInternal() {
        if (isRecording || renderThread == null) return;
        dismissProDialIfOpen();
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LOCKED);
        isRecording = true;
        recStartMs = SystemClock.uptimeMillis();
        updatePrimaryActionUi();
        mainHandler.post(recTimerTick);

        syncOrientationState();
        int captureOrientDeg = resolveCaptureDeviceOrientDeg();
        int encRotDeg = (360 - captureOrientDeg) % 360;

        if (cameraController != null && cameraController.isHighSpeedSessionActive()) {
            cameraController.startHighSpeedRecording(params.videoCodec, params.videoBitrateTier);
            return;
        }

        VideoRecorder recorder = new VideoRecorder(this);
        int fps = params.effectiveSessionTargetFps();
        boolean isPortrait = (encRotDeg % 180 == 0);
        renderThread.startRecording(new RenderThread.StartRecordRequest(
                recorder,
                fps,
                isPortrait,
                params.currentLongOverShortAspect(),
                params.videoRes,
                params.videoCodec,
                params.videoBitrateTier,
                params,
                encRotDeg));
    }

    private void stopRecordingInternal() {
        if (!isRecording) return;
        isRecording = false;
        mainHandler.removeCallbacks(recTimerTick);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        updatePrimaryActionUi();
        if (cameraController != null && cameraController.isHighSpeedSessionActive()) {
            cameraController.stopHighSpeedRecording();
            return;
        }
        if (renderThread != null) {
            renderThread.stopRecordingBlocking();
        }
    }

    private void showPrimaryVideoSavedToast(VideoRecorder.SavedVideoResult primaryResult) {
        if (primaryResult != null) {
            updateGalleryThumb(primaryResult.uri, primaryResult.mimeType, primaryResult.thumbnail);
            Toast.makeText(MainActivity.this,
                    "已儲存影片 DCIM/Camera/" + primaryResult.displayName,
                    Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(MainActivity.this, "錄影結束（無有效影格）", Toast.LENGTH_SHORT).show();
        }
    }

    private void updateGalleryThumb(Uri uri, String mime, Bitmap thumb) {
        if (uri != null) {
            lastSavedUri = uri;
            lastSavedMime = mime != null ? mime : "image/jpeg";
        }
        if (thumb != null) {
            Bitmap old = lastThumbBitmap;
            lastThumbBitmap = thumb;
            btnGalleryThumb.setImageBitmap(thumb);
            PhotoSaver.SavedMedia cached = (photoSaver != null) ? photoSaver.getLatestSavedMedia() : null;
            boolean heldBySingleton = (cached != null && cached.thumbnail == old);
            if (old != null && old != thumb && !heldBySingleton) old.recycle();
        }
    }

    private void openLastMediaInGallery() {
        if (lastSavedUri == null) {
            Toast.makeText(this, "尚無已拍攝的照片或影片", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(lastSavedUri, lastSavedMime);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(intent);
        } catch (Exception e) {
            Intent fallback = new Intent(Intent.ACTION_VIEW, lastSavedUri);
            fallback.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(fallback);
            } catch (Exception e2) {
                Toast.makeText(this, "找不到可預覽相簿的應用程式", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void loadThumbForUriAsync(Uri uri, String mime) {
        bgExecutor.execute(() -> {
            try {
                Bitmap thumb = null;
                if (mime != null && mime.startsWith("video/")) {
                    android.media.MediaMetadataRetriever mmr = new android.media.MediaMetadataRetriever();
                    try {
                        mmr.setDataSource(this, uri);
                        Bitmap frame = mmr.getFrameAtTime(0);
                        if (frame != null) {
                            thumb = PhotoSaver.makeCenterSquareThumb(frame, 160);
                            if (thumb != frame) frame.recycle();
                        }
                    } finally {
                        mmr.release();
                    }
                } else {
                    try (InputStream is = getContentResolver().openInputStream(uri)) {
                        if (is != null) {
                            BitmapFactory.Options opts = new BitmapFactory.Options();
                            opts.inSampleSize = 8;
                            Bitmap bmp = BitmapFactory.decodeStream(is, null, opts);
                            if (bmp != null) {
                                thumb = PhotoSaver.makeCenterSquareThumb(bmp, 160);
                                if (thumb != bmp) bmp.recycle();
                            }
                        }
                    }
                }
                if (thumb != null) {
                    final Bitmap finalThumb = thumb;
                    mainHandler.post(() -> updateGalleryThumb(uri, mime, finalThumb));
                }
            } catch (Exception ignored) {
            }
        });
    }

    private void loadLatestGalleryMediaAsync() {
        bgExecutor.execute(() -> {
            Uri latestUri = null;
            String latestMime = "image/jpeg";
            long latestDate = -1L;

            String[] projImg = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.MIME_TYPE};
            try (Cursor c = getContentResolver().query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projImg,
                    MediaStore.Images.Media.DISPLAY_NAME + " LIKE ?",
                    new String[]{"PhoneBird_%"},
                    MediaStore.Images.Media.DATE_ADDED + " DESC")) {
                if (c != null && c.moveToFirst()) {
                    long id = c.getLong(0);
                    latestDate = c.getLong(1);
                    String m = c.getString(2);
                    latestUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                    if (m != null) latestMime = m;
                }
            } catch (Exception ignored) {
            }

            String[] projVid = {MediaStore.Video.Media._ID, MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.MIME_TYPE};
            try (Cursor c = getContentResolver().query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    projVid,
                    MediaStore.Video.Media.DISPLAY_NAME + " LIKE ?",
                    new String[]{"PhoneBird_%"},
                    MediaStore.Video.Media.DATE_ADDED + " DESC")) {
                if (c != null && c.moveToFirst()) {
                    long d = c.getLong(1);
                    if (d > latestDate) {
                        long id = c.getLong(0);
                        String m = c.getString(2);
                        latestUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                        latestMime = m != null ? m : "video/mp4";
                    }
                }
            } catch (Exception ignored) {
            }

            if (latestUri != null) {
                loadThumbForUriAsync(latestUri, latestMime);
            }
        });
    }

    private void triggerCaptureFlash() {
        flashOverlay.setVisibility(View.VISIBLE);
        flashOverlay.setAlpha(0.65f);
        flashOverlay.animate()
                .alpha(0f)
                .setDuration(180L)
                .withEndAction(() -> flashOverlay.setVisibility(View.GONE))
                .start();
    }

    private static int snapOrientationWithHysteresis(int rawDeg, int prevSnapped, boolean hasPrev) {
        int a = ((rawDeg % 360) + 360) % 360;
        int nearest = (((a + 45) / 90) * 90) % 360;
        if (!hasPrev) return nearest;
        int diffPrev = Math.abs(a - prevSnapped);
        if (diffPrev > 180) diffPrev = 360 - diffPrev;
        return (diffPrev > 70) ? nearest : prevSnapped;
    }

    private int getDisplayRotationDeg() {
        if (getDisplay() == null) return 0;
        switch (getDisplay().getRotation()) {
            case Surface.ROTATION_0: return 0;
            case Surface.ROTATION_90: return 90;
            case Surface.ROTATION_180: return 180;
            case Surface.ROTATION_270: return 270;
            default: return 0;
        }
    }

    private int resolveEffectiveDisplayRotDeg() {
        int rot = getDisplayRotationDeg();
        Configuration cfg = getResources() != null ? getResources().getConfiguration() : null;
        boolean cfgLandscape = (cfg != null && cfg.orientation == Configuration.ORIENTATION_LANDSCAPE);
        boolean viewLandscape = (surfaceView != null && surfaceView.getWidth() > surfaceView.getHeight());
        if ((cfgLandscape || viewLandscape) && (rot % 180 == 0)) {
            return (physicalOrientObserved && physicalDeviceOrientDeg == 90) ? 270 : 90;
        }
        return rot;
    }

    private int resolveCaptureDeviceOrientDeg() {
        if (physicalOrientObserved) {
            return physicalDeviceOrientDeg;
        }
        int displayRot = resolveEffectiveDisplayRotDeg();
        return (360 - ((displayRot % 360 + 360) % 360)) % 360;
    }

    private void syncOrientationState() {
        int dispRot = resolveEffectiveDisplayRotDeg();
        int capDevOrient = resolveCaptureDeviceOrientDeg();
        if (renderThread != null) {
            renderThread.setDisplayRotation(dispRot);
            renderThread.setCaptureDeviceOrientation(capDevOrient);
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (renderThread != null) {
            renderThread.setDisplaySurface(holder.getSurface());
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (renderThread != null) {
            renderThread.setDisplaySize(width, height);
        }
        syncOrientationState();
    }

    private void applyDrawerPreviewPauseState(boolean drawerOpen) {
        if (drawerOpen) {
            if (!drawerPausedPreview && !isRecording && !isCapturingRaw) {
                drawerPausedPreview = true;
                mainHandler.removeCallbacks(liveReadoutTick);
                if (renderThread != null) {
                    renderThread.setBirdPaused(true);
                }
                if (birdTracker != null) {
                    birdTracker.setPaused(true);
                }
                if (cameraController != null) {
                    cameraController.pausePreview();
                }
                if (gyro != null) {
                    gyro.stop();
                }
            }
        } else if (drawerPausedPreview) {
            drawerPausedPreview = false;
            if (gyro != null) {
                gyro.start();
            }
            if (birdTracker != null) {
                birdTracker.setPaused(false);
            }
            if (renderThread != null) {
                renderThread.setBirdPaused(false);
            }
            if (cameraController != null) {
                cameraController.resumePreview();
            }
            mainHandler.removeCallbacks(liveReadoutTick);
            mainHandler.post(liveReadoutTick);
        }
    }

    private void setDrawerVisible(boolean visible) {
        if (drawerContainer == null) return;
        drawerContainer.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) {
            dismissProDialIfOpen();
            syncUiFromParams();
            btnTuningDrawer.setText("關設定");
            styleToggleBtn(btnTuningDrawer, false, 0xFF3A3A3A);
            registerBackCallback();
            applyDrawerPreviewPauseState(true);
        } else {
            btnTuningDrawer.setText("設定");
            styleToggleBtn(btnTuningDrawer, false, 0xFF3A3A3A);
            unregisterBackCallback();
            applyDrawerPreviewPauseState(false);
        }
    }

    private void registerBackCallback() {
        if (Build.VERSION.SDK_INT >= 33 && api33BackCallback == null) {
            api33BackCallback = Api33BackHelper.register(this, () -> setDrawerVisible(false));
        }
    }

    private void unregisterBackCallback() {
        if (Build.VERSION.SDK_INT >= 33 && api33BackCallback != null) {
            Api33BackHelper.unregister(this, api33BackCallback);
            api33BackCallback = null;
        }
    }

    private static final class Api33BackHelper {
        static Object register(Activity activity, Runnable onBack) {
            if (Build.VERSION.SDK_INT < 33) return null;
            OnBackInvokedCallback cb = onBack::run;
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY, cb);
            return cb;
        }

        static void unregister(Activity activity, Object cbObj) {
            if (Build.VERSION.SDK_INT >= 33 && cbObj instanceof OnBackInvokedCallback) {
                activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                        (OnBackInvokedCallback) cbObj);
            }
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        if (renderThread != null) {
            renderThread.clearDisplaySurfaceBlocking();
        }
    }

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onStartTrackingTouch(SeekBar seekBar) {}

        @Override
        public void onStopTrackingTouch(SeekBar seekBar) {}
    }
}

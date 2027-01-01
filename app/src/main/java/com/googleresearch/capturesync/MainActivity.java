/*
 * Copyright 2021 Mobile Robotics Lab. at Skoltech.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */


package com.googleresearch.capturesync;

import static android.hardware.camera2.CameraMetadata.CONTROL_AF_MODE_OFF;
import static android.hardware.camera2.CameraMetadata.CONTROL_AF_TRIGGER_CANCEL;
import static android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE;

import android.Manifest.permission;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.ImageFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraDevice.StateCallback;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.CamcorderProfile;
import android.media.MediaCodec;
import android.media.MediaRecorder;
import android.media.MediaScannerConnection;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.util.Range;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.SeekBar;
import android.widget.SeekBar.OnSeekBarChangeListener;
import android.widget.TextView;
import android.widget.Toast;

import com.googleresearch.capturesync.softwaresync.CSVLogger;
import com.googleresearch.capturesync.softwaresync.LanDiscoveryHelper;
import com.googleresearch.capturesync.softwaresync.NetworkHelpers;
import com.googleresearch.capturesync.softwaresync.SoftwareSyncLeader;
import com.googleresearch.capturesync.softwaresync.TimeUtils;
import com.googleresearch.capturesync.softwaresync.phasealign.PeriodCalculator;
import com.googleresearch.capturesync.softwaresync.phasealign.PhaseConfig;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.stream.Collectors;

import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.entity.UrlEncodedFormEntity;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.NameValuePair;
import org.apache.hc.core5.http.message.BasicNameValuePair;
import org.jetbrains.annotations.NotNull;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import io.javalin.Javalin;
import io.javalin.websocket.WsMessageContext;

/*
// For Debug Popup
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import androidx.appcompat.app.AppCompatActivity;
*/


/**
 * Main activity for the libsoftwaresync demo app using the camera 2 API.
 */
public class MainActivity extends Activity {
    private static final String TAG = "MainActivity";
    private static final int REC_QUALITY = CamcorderProfile.QUALITY_1080P ;
    private static final int REC_BITRATE = 10*1000*1000;
    private static final int REC_FPS = 30;
    private static final String REC_SUBDIR_NAME = "RecSync";


    private String lastTimeStamp;
    private PeriodCalculator periodCalculator;


    public String getLastVideoPath() {
        return lastVideoPath;
    }

    public void deleteUnusedVideo() {
        String videoPath = getLastVideoPath();
        File videoFile = new File(videoPath);
        boolean result = videoFile.delete();
        if (!result) {
            Log.d(TAG, "Video file could not be deleted");
        }
    }

    private String lastVideoPath;

    public Integer getLastVideoSeqId() {
        return lastVideoSeqId;
    }

    private Integer lastVideoSeqId;

    public CSVLogger getLogger() {
        return mLogger;
    }

    private CSVLogger mLogger;

    private boolean permissionsGranted = false;
    private boolean isFocusLocked = false;
    // Phase config file to use for phase alignment, configs are located in the raw folder.
    private final int phaseConfigFile = R.raw.default_phaseconfig;

    private MediaRecorder mediaRecorder = new MediaRecorder();
    private boolean isVideoRecording = false;

    // Camera controls.
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private Handler send2aHandler;
    private CameraManager cameraManager;

    private String cameraId;
    private CameraDevice cameraDevice;
    private CameraCharacteristics cameraCharacteristics;

    // Cached camera characteristics.
    private Size viewfinderResolution;
    private Size rawImageResolution;
    private Size yuvImageResolution;

    // Top level UI windows.
    private int lastOrientation = Configuration.ORIENTATION_UNDEFINED;

    // UI controls.
    private Button lanPairButton;
    private Button cameraNameButton;
    private Button fpsSelectButton;
    private Button captureStillButton;
    private Button getPeriodButton;
    private Button phaseAlignButton;
    private Button toggleFocusButton;
    private SeekBar exposureSeekBar;
    private SeekBar sensitivitySeekBar;
    private TextView statusTextView;
    private TextView sensorExposureTextView;
    private TextView sensorSensitivityTextView;
    private TextView softwaresyncStatusTextView;
    private TextView phaseTextView;
    private TextView viewfinderHudTextView;
    private View recordingBorderView;
    private TextView recordingRecBadge;
    private Float currentFocusDistance = 0.0f;
    private int currentTargetFps = REC_FPS;
    private String cameraPositionName = "未命名机位";
    private String lastCsvPath = null;
    private static final String PREFS_NAME = "RecSyncPrefs";
    private static final String KEY_CAMERA_NAME = "camera_position_name";

    // LAN pairing state & remote websocket server.
    private enum PairMode { AUTO, FORCE_LEADER, FORCE_CLIENT }
    private volatile PairMode currentPairMode = PairMode.AUTO;
    private volatile InetAddress manualLeaderAddress = null;
    private Javalin remoteWsServer = null;

    // Real-time FPS & HUD updater.
    private long fpsWindowStartNs = 0L;
    private int fpsFrameCount = 0;
    private volatile double currentFps = 0.0;
    private final Handler hudHandler = new Handler(Looper.getMainLooper());
    private final Runnable hudUpdateRunnable = new Runnable() {
        @Override
        public void run() {
            updateViewfinderHud();
            hudHandler.postDelayed(this, 1000);
        }
    };

    // Local variables tracking current manual exposure and sensitivity values.
    private long currentSensorExposureTimeNs = seekBarValueToExposureNs(10);
    private int currentSensorSensitivity = seekBarValueToSensitivity(3);

    // High level camera controls.
    private CameraController cameraController;
    private CameraCaptureSession captureSession;
    private String sessionPrefixText = "";

    /**
     * Manages SoftwareSync setup/teardown. Since softwaresync should only run when the camera is
     * running, it is instantiated in openCamera() and closed inside closeCamera().
     */
    private SoftwareSyncController softwareSyncController;

    private AutoFitSurfaceView surfaceView;

    private final SurfaceHolder.Callback surfaceCallback =
            new SurfaceHolder.Callback() {

                @Override
                public void surfaceCreated(SurfaceHolder holder) {
                    Log.i(TAG, "Surface created.");
                }

                @Override
                public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                    Log.i(TAG, "Surface changed.");
                    viewfinderSurface = holder.getSurface();
                    openCamera();
                }

                @Override
                public void surfaceDestroyed(SurfaceHolder holder) {
                    Log.i(TAG, "destroyed.");
                }
            };
    private Surface viewfinderSurface;
    private PhaseAlignController phaseAlignController;
    private int numCaptures;
    private Toast latestToast;
    private Surface surface;


    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Log.v(TAG, "onCreate");
        Toast.makeText(this, "同步相机：正在启动...", Toast.LENGTH_SHORT).show();

        periodCalculator = new PeriodCalculator();
        //checkPermissions();
        permissionsGranted = true;
        if (permissionsGranted) {
            onCreateWithPermission();
        } else {
            // Wait for user to finish permissions before setting up the app.
        }
    }

    private synchronized void ensureRemoteWsServerStarted() {
        if (remoteWsServer != null) {
            return;
        }
        try {
            remoteWsServer = Javalin.create().start(7867);
            remoteWsServer.ws("/remotecon", ws -> {
                ws.onConnect(ctx -> {
                    String msg = "电脑中控已连接";
                    Log.i(TAG, msg);
                    runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
                });
                ws.onClose(ctx -> {
                    String msg = "电脑中控已断开";
                    Log.i(TAG, msg);
                    runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
                });
                ws.onMessage(this::handleWebSocketMsg);
                ws.onError(ctx -> {
                    String msg = "电脑中控连接出错";
                    Log.i(TAG, msg);
                    runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
                });
            });
            // Endpoint for Clients to sync recorded MP4/CSV directly to the Leader phone.
            remoteWsServer.post("/sync_video", ctx -> {
                String encodedName = ctx.header("X-File-Name");
                String fileType = ctx.header("X-File-Type");
                if (encodedName == null || encodedName.isEmpty()) {
                    ctx.status(400).result("Missing X-File-Name");
                    return;
                }
                String fileName = URLDecoder.decode(encodedName, "UTF-8");
                // Sanitize filename to prevent path traversal.
                fileName = new File(fileName).getName();
                File sdcard = Environment.getExternalStorageDirectory();
                Path targetDir = "csv".equals(fileType)
                        ? Files.createDirectories(Paths.get(sdcard.getAbsolutePath(), REC_SUBDIR_NAME))
                        : Files.createDirectories(Paths.get(sdcard.getAbsolutePath(), REC_SUBDIR_NAME, "VID"));
                File outFile = new File(targetDir.toFile(), fileName);
                try (InputStream in = ctx.req.getInputStream();
                     FileOutputStream out = new FileOutputStream(outFile)) {
                    byte[] buf = new byte[16384];
                    int len;
                    while ((len = in.read(buf)) != -1) {
                        out.write(buf, 0, len);
                    }
                }
                final String savedName = fileName;
                final String savedPath = outFile.getAbsolutePath();
                if (!"csv".equals(fileType)) {
                    scanFileToGallery(savedPath);
                    runOnUiThread(() -> Toast.makeText(
                            this, "已收到从机视频并加入相册：" + savedName, Toast.LENGTH_LONG).show());
                }
                ctx.status(200).result("OK");
            });
        } catch (Exception e) {
            Log.w(TAG, "WebSocket server start skipped or failed", e);
        }
    }

    /*
    private void showLogPopup(String logs){
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        LayoutInflater inflater = getLayoutInflater();
        View dialogView = inflater.inflate(R.layout.popup_log_layout, null);

        // Get the TextView from the dialog layout
        TextView logTextView = dialogView.findViewById(R.id.log_text_view);
        logTextView.setText(logs);

        builder.setView(dialogView)
                .setTitle("Debug Logs")
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        dialog.dismiss();
                    }
                });

        AlertDialog alertDialog = builder.create();
        alertDialog.show();
    }
    */

    private void onCreateWithPermission() {
        setContentView(R.layout.activity_main);
        send2aHandler = new Handler();

        createUi();
        setupPhaseAlignController();

        // Query for camera characteristics and cache them.
        try {
            cameraManager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            cacheCameraCharacteristics();
        } catch (CameraAccessException e) {
            Toast.makeText(this, R.string.error_msg_cant_open_camera2, Toast.LENGTH_LONG).show();
            Log.e(TAG, String.valueOf(R.string.error_msg_cant_open_camera2));
            finish();
        }

        // Set the aspect ratio now that we know the viewfinder resolution.
        surfaceView.setAspectRatio(viewfinderResolution.getWidth(), viewfinderResolution.getHeight());

        // Process the initial configuration (for i.e. initial orientation)
        // We need this because #onConfigurationChanged doesn't get called when
        // the app launches
        maybeUpdateConfiguration(getResources().getConfiguration());
    }

    private void setupPhaseAlignController() {
        // Set up phase aligner.
        PhaseConfig phaseConfig;
        try {
            phaseConfig = loadPhaseConfigFile();
        } catch (JSONException e) {
            throw new IllegalArgumentException("Error reading JSON file: ", e);
        }
        phaseAlignController = new PhaseAlignController(phaseConfig, this);
    }

    /**
     * Called when "configuration" changes, as defined in the manifest. In our case, when the
     * orientation changes, screen size changes, or keyboard is hidden.
     */
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        maybeUpdateConfiguration(getResources().getConfiguration());
    }

    private void maybeUpdateConfiguration(Configuration newConfig) {
        if (lastOrientation != newConfig.orientation) {
            lastOrientation = newConfig.orientation;
            updateViewfinderLayoutParams();
        }
    }

    /**
     * Resize the SurfaceView to be centered on screen.
     */
    private void updateViewfinderLayoutParams() {
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();

        // displaySize is set by the OS: subtract vertical margins so all 4 edges (incl. red border) fit on screen.
        Point displaySize = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(displaySize);
        int verticalMarginPx = getResources().getDimensionPixelSize(R.dimen.activity_vertical_margin) * 2;
        int availHeight = Math.max(100, displaySize.y - verticalMarginPx);
        int availWidth = Math.max(100, (int) (displaySize.x * 0.72));
        Log.i(TAG, String.format("display resized, avail %d x %d", availWidth, availHeight));

        // Fit an image inside the available rectangle maximizing area while keeping all 4 edges visible.
        params.width =
                Math.min(
                        availWidth,
                        availHeight * viewfinderResolution.getWidth() / viewfinderResolution.getHeight());
        params.height =
                Math.min(
                        availWidth * viewfinderResolution.getHeight() / viewfinderResolution.getWidth(),
                        availHeight);
        params.gravity = Gravity.CENTER;

        surfaceView.setLayoutParams(params);
        if (recordingBorderView != null) {
            FrameLayout.LayoutParams borderParams =
                    (FrameLayout.LayoutParams) recordingBorderView.getLayoutParams();
            borderParams.width = params.width;
            borderParams.height = params.height;
            borderParams.gravity = Gravity.CENTER;
            recordingBorderView.setLayoutParams(borderParams);
        }
    }

    @Override
    public void onResume() {
        Log.d(TAG, "onResume");
        super.onResume(); // Required.

        surfaceView
                .getHolder()
                .setFixedSize(viewfinderResolution.getWidth(), viewfinderResolution.getHeight());
        surfaceView.getHolder().addCallback(surfaceCallback);
        Log.d(TAG, "Surfaceview size: " + surfaceView.getWidth() + ", " + surfaceView.getHeight());
        surfaceView.setVisibility(View.VISIBLE);

        startCameraThread();
        hudHandler.removeCallbacks(hudUpdateRunnable);
        hudHandler.post(hudUpdateRunnable);
    }

    private void handleWebSocketMsg(@NotNull WsMessageContext wsMessageContext){
        String msg = wsMessageContext.message();
        String[] infoParts = msg.split("@@");
        String command = infoParts[0];
        Log.i(TAG,"handling the message");
        Button btn;
        btn = (Button)findViewById(R.id.capture_still_button);

        switch(command){
            case "START_REC":
                Log.i(TAG,"handling websocket message START, Session_Prefix :" + infoParts[1]);
                this.sessionPrefixText = infoParts[1];
                btn.callOnClick();
                break;

            case "STOP_REC":
                Log.i(TAG,"handling websocket message STOP");
                btn.callOnClick();
                break;

            case "UPLOAD" :
                Log.i(TAG,"handling websocket message DOWNLOAD:" + infoParts[1]);
                // infoParts[1] is the payload
                sendFilesToServer(infoParts[1]);
                ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                        .broadcastRpc(
                                SoftwareSyncController.METHOD_UPLOAD_RECORDED_FILES,
                               infoParts[1]);

                break;

            case "STATUS" :
                String status = softwaresyncStatusTextView.getText().toString();
                Log.i(TAG,"handling websocket message STATUS:" + status );
                wsMessageContext.send(status);
                break;

            case "DELETE_ALL" :
                Log.i(TAG,"handling websocket message DELETE_ALL" );
                deleteAllFiles();
                ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                        .broadcastRpc(
                                SoftwareSyncController.METHOD_EMPTY_DEVICE,
                                "");

                break;

            case "PREFIX_LIST" :
                Log.i(TAG,"handling websocket message PREFIX_LIST" );
                sendPrefixList();
                ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                        .broadcastRpc(
                                SoftwareSyncController.METHOD_PREFIX_LIST,
                                "0");
                break;

            case "PING" :
                Log.i(TAG,"handling websocket message PING" );
                wsMessageContext.send("PONG");
                break;

            case "PHASE_ALIGN" :
                Log.i(TAG,"handling websocket message PHASE_ALIGN" );

                ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                        .broadcastRpc(SoftwareSyncController.METHOD_DO_PHASE_ALIGN, "");
                break;

            case "CAMERA_SETTINGS":
                Log.i(TAG,"handling websocket message CAMERA_SETTINGS" );
                try {
                    String[] infoSubParts = infoParts[1].split(",");
                    currentSensorExposureTimeNs = Long.parseLong(infoSubParts[0]);
                    currentSensorSensitivity = Integer.parseInt(infoSubParts[1]);
                    runOnUiThread(
                            () -> {Toast.makeText(this,
                                    "同步相机参数：快门 " + prettyExposureValue(currentSensorExposureTimeNs) +
                                            "，ISO " + currentSensorSensitivity,
                                    Toast.LENGTH_SHORT).show();}
                    );
                    startPreview();
                    scheduleBroadcast2a();
                } catch(Exception e){Log.i(TAG,"Camera settings cas didn't work:" + e );}
                break;

            case "START_AUTOFOCUS":
                Log.i(TAG,"handling websocket message START_AUTOFOCUS" );

                startAutofocus();

                ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                        .broadcastRpc(SoftwareSyncController.METHOD_START_FOCUS,"");

                runOnUiThread(() -> toggleFocusButton.setText(R.string.action_stop_autofocus));
                break;

            case "STOP_AUTOFOCUS":
                Log.i(TAG,"handling websocket message STOP_AUTOFOCUS" );

                stopAutofocus();

                ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                        .broadcastRpc(SoftwareSyncController.METHOD_STOP_FOCUS,"");

                runOnUiThread(() -> toggleFocusButton.setText(R.string.action_start_autofocus));
                break ;
        }
    }

    @Override
    public void onPause() {
        Log.d(TAG, "onPause");
        hudHandler.removeCallbacks(hudUpdateRunnable);
        closeCamera();
        stopCameraThread();
        // Make the SurfaceView GONE so that on resume, surfaceCreated() is called,
        // and on pause, surfaceDestroyed() is called.
        surfaceView.getHolder().removeCallback(surfaceCallback);
        surfaceView.setVisibility(View.GONE);

        super.onPause(); // required
    }

    private void startCameraThread() {
        cameraThread = new HandlerThread("CameraThread");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());
    }

    private void stopCameraThread() {
        cameraThread.quitSafely();
        try {
            cameraThread.join();
            cameraThread = null;
            cameraHandler = null;
        } catch (InterruptedException e) {
            Log.e(TAG, "Failed to stop camera thread", e);
        }
    }

    @SuppressLint("MissingPermission")
    private void openCamera() {
        try {
            Log.d(TAG, "resumeCamera");

            StateCallback cameraStateCallback =
                    new StateCallback() {
                        @Override
                        public void onOpened(CameraDevice openedCameraDevice) {
                            cameraDevice = openedCameraDevice;
                            startSoftwareSync();
                            initCameraController();
                            configureCaptureSession(); // calls startPreview();
                        }

                        @Override
                        public void onDisconnected(CameraDevice cameraDevice) {
                        }

                        @Override
                        public void onError(CameraDevice cameraDevice, int i) {
                        }
                    };
            cameraManager.openCamera(cameraId, cameraStateCallback, cameraHandler); // Starts chain.

        } catch (CameraAccessException e) {
            Log.e(TAG, "Cannot open camera!", e);
            finish();
        }
    }

    public void onTimestampNs(long timestampNs) {
        periodCalculator.onFrameTimestamp(timestampNs);
        if (fpsWindowStartNs == 0L) {
            fpsWindowStartNs = timestampNs;
            fpsFrameCount = 0;
        } else {
            fpsFrameCount++;
            long elapsedNs = timestampNs - fpsWindowStartNs;
            if (elapsedNs >= 1_000_000_000L) {
                currentFps = (fpsFrameCount * 1_000_000_000.0) / elapsedNs;
                fpsWindowStartNs = timestampNs;
                fpsFrameCount = 0;
            }
        }
    }

    /* Set up UI controls and listeners based on if device is currently a leader of client. */
    private void setLeaderClientControls(boolean isLeader) {
        getPeriodButton.setOnClickListener(
                view -> {
                    Log.d(TAG, "Calculating frames period.");

                    FutureTask<Integer> periodTask = new FutureTask<Integer>(
                            () -> {
                                try {
                                    long periodNs = periodCalculator.getPeriodNs();
                                    Log.d(TAG, "Calculated period: " + periodNs);
                                    if (latestToast != null) {
                                        latestToast.cancel();
                                    }
                                    latestToast =
                                            Toast.makeText(
                                                    this,
                                                    String.format(Locale.getDefault(), "已计算帧周期：%.2f ms", periodNs / 1e6),
                                                    Toast.LENGTH_LONG);
                                    latestToast.show();
                                    phaseAlignController.setPeriodNs(periodNs);
                                } catch (InterruptedException e) {
                                    Log.d(TAG, "Failed calculating period");
                                    e.printStackTrace();
                                }
                                return 0;
                            }
                    );
                    periodTask.run();
                }
        );

        if (isLeader) {
            // Leader, all controls visible and set.
            captureStillButton.setVisibility(View.VISIBLE);
            fpsSelectButton.setVisibility(View.VISIBLE);
            phaseAlignButton.setVisibility(View.VISIBLE);
            toggleFocusButton.setVisibility(View.VISIBLE);

            getPeriodButton.setVisibility(View.VISIBLE);
            exposureSeekBar.setVisibility(View.VISIBLE);
            sensitivitySeekBar.setVisibility(View.VISIBLE);

            captureStillButton.setOnClickListener(
                    view -> {
                        Log.i(TAG, "Record button clicked. isVideoRecording=" + isVideoRecording);
                        if (isVideoRecording) {
                            Log.i(TAG, "Stopping recording.");
                            runOnUiThread(() -> {
                                Toast.makeText(this, "正在停止录像...", Toast.LENGTH_SHORT).show();
                                captureStillButton.setText(R.string.action_capture_still);
                            });
                            stopVideo();
                            ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                                    .broadcastRpc(
                                            SoftwareSyncController.METHOD_STOP_RECORDING,
                                            "0");
                            startPreview();

                        } else {
                            Log.i(TAG, "Starting recording " + this.sessionPrefixText);
                            runOnUiThread(() -> {
                                Toast.makeText(this, "开始同步录像", Toast.LENGTH_SHORT).show();
                                captureStillButton.setText(R.string.action_stop_capture);
                            });
                            startVideo(false, this.sessionPrefixText);
                            ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                                    .broadcastRpc(
                                            SoftwareSyncController.METHOD_START_RECORDING,
                                            this.sessionPrefixText);
                        }

/*            if (cameraController.getOutputSurfaces().isEmpty()) {
              Log.e(TAG, "No output surfaces found.");
              Toast.makeText(this, R.string.error_msg_no_outputs, Toast.LENGTH_LONG).show();
              return;
            }

            long currentTimestamp = softwareSyncController.softwareSync.getLeaderTimeNs();
            // Trigger request some time in the future (~500ms for example) so all devices have time
            // to receive the request (delayed due to network latency) and prepare for triggering.
            // Note: If the user keeps a running circular buffer of images, they can select frames
            // in the near past as well, allowing for 'instantaneous' captures on all devices.
            long futureTimestamp = currentTimestamp + Constants.FUTURE_TRIGGER_DELAY_NS;

            Log.d(
                TAG,
                String.format(
                    "Trigger button, sending timestamp %,d at %,d",
                    futureTimestamp, currentTimestamp));

            // Broadcast desired synchronized capture time to all devices.
            ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                .broadcastRpc(
                    SoftwareSyncController.METHOD_SET_TRIGGER_TIME,
                    String.valueOf(futureTimestamp));*/
                    });

            phaseAlignButton.setOnClickListener(
                    view -> {
                        Log.d(TAG, "Broadcasting phase alignment request.");
                        // Request phase alignment on all devices.
                        ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                                .broadcastRpc(SoftwareSyncController.METHOD_DO_PHASE_ALIGN, "");
                    });

            toggleFocusButton.setOnClickListener(
                    view -> {
                           if (isFocusLocked) {
                                startAutofocus();
                                toggleFocusButton.setText(R.string.action_stop_autofocus);
                               ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                                       .broadcastRpc(SoftwareSyncController.METHOD_START_FOCUS,"");
                            } else {
                                stopAutofocus();
                                toggleFocusButton.setText(R.string.action_start_autofocus);
                               ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                                       .broadcastRpc(SoftwareSyncController.METHOD_STOP_FOCUS,"");
                            }

                    });


            exposureSeekBar.setOnSeekBarChangeListener(
                    new OnSeekBarChangeListener() {
                        @Override
                        public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                            currentSensorExposureTimeNs = seekBarValueToExposureNs(value);
                            sensorExposureTextView.setText(
                                    "快门速度：" + prettyExposureValue(currentSensorExposureTimeNs));
                            Log.i(
                                    TAG,
                                    "Exposure Seekbar "
                                            + value
                                            + " to set exposure "
                                            + currentSensorExposureTimeNs
                                            + " : "
                                            + prettyExposureValue(currentSensorExposureTimeNs));
                        }

                        @Override
                        public void onStartTrackingTouch(SeekBar seekBar) {
                        }

                        @Override
                        public void onStopTrackingTouch(SeekBar seekBar) {
                            // Do it immediately on leader for immediate feedback, but doesn't update clients
                            // without
                            // clicking the 2A button.
                            startPreview();
                            scheduleBroadcast2a();
                        }
                    });

            sensitivitySeekBar.setOnSeekBarChangeListener(
                    new OnSeekBarChangeListener() {
                        @Override
                        public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                                currentSensorSensitivity = seekBarValueToSensitivity(value);
                            sensorSensitivityTextView.setText("感光度 (ISO)：" + currentSensorSensitivity);
                            Log.i(
                                    TAG,
                                    "Sensitivity Seekbar "
                                            + value
                                            + " to set sensitivity "
                                            + currentSensorSensitivity);
                        }

                        @Override
                        public void onStartTrackingTouch(SeekBar seekBar) {
                        }

                        @Override
                        public void onStopTrackingTouch(SeekBar seekBar) {
                            // Do it immediately on leader for immediate feedback, but doesn't update clients
                            // without
                            // clicking the 2A button.
                            startPreview();
                            scheduleBroadcast2a();
                        }
                    });
        } else {
            // Client. Most controls are invisible.
            captureStillButton.setVisibility(View.GONE);
            fpsSelectButton.setVisibility(View.GONE);
            phaseAlignButton.setVisibility(View.GONE);
            getPeriodButton.setVisibility(View.VISIBLE);
            exposureSeekBar.setVisibility(View.GONE);
            sensitivitySeekBar.setVisibility(View.GONE);
            toggleFocusButton.setVisibility(View.GONE);

            captureStillButton.setOnClickListener(null);
            phaseAlignButton.setOnClickListener(null);
            exposureSeekBar.setOnSeekBarChangeListener(null);
            sensitivitySeekBar.setOnSeekBarChangeListener(null);
        }
    }

    private void startSoftwareSync() {
        // Start softwaresync, close it first if it's already running.
        if (softwareSyncController != null) {
            softwareSyncController.close();
            softwareSyncController = null;
        }
        try {
            if (currentPairMode == PairMode.FORCE_LEADER) {
                softwareSyncController = new SoftwareSyncController(
                        this, phaseAlignController, softwaresyncStatusTextView, true, null);
            } else if (currentPairMode == PairMode.FORCE_CLIENT && manualLeaderAddress != null) {
                softwareSyncController = new SoftwareSyncController(
                        this, phaseAlignController, softwaresyncStatusTextView, false, manualLeaderAddress);
            } else {
                // AUTO mode: quickly scan same Wi-Fi LAN for an existing Leader (1.2s).
                runOnUiThread(() -> softwaresyncStatusTextView.setText("同步状态：正在搜索同一 Wi-Fi 主机..."));
                String localIp = NetworkHelpers.getIPAddress().getHostAddress();
                LanDiscoveryHelper.DiscoveredLeader found =
                        LanDiscoveryHelper.discoverLeader(localIp, 1200);
                if (found != null) {
                    softwareSyncController = new SoftwareSyncController(
                            this, phaseAlignController, softwaresyncStatusTextView, false, found.address);
                    runOnUiThread(() -> Toast.makeText(
                            this, "已自动配对局域网主机：" + found.name, Toast.LENGTH_SHORT).show());
                } else {
                    // No other leader found on LAN -> become Leader and broadcast our IP.
                    softwareSyncController = new SoftwareSyncController(
                            this, phaseAlignController, softwaresyncStatusTextView, true, null);
                }
            }

            final boolean isLeader = softwareSyncController.isLeader();
            if (isLeader) {
                ensureRemoteWsServerStarted();
            }
            runOnUiThread(() -> setLeaderClientControls(isLeader));
        } catch (Exception e) {
            Log.e(TAG, "Couldn't start SoftwareSync: " + e, e);
            runOnUiThread(() -> {
                softwaresyncStatusTextView.setText("同步状态：初始化失败，请点局域网配对重试");
                setLeaderClientControls(true);
            });
        }
    }

    private void reconnectSoftwareSyncAsync() {
        if (cameraHandler == null) {
            return;
        }
        cameraHandler.post(() -> {
            startSoftwareSync();
            if (cameraController != null && softwareSyncController != null) {
                cameraController.close();
                initCameraController();
                if (captureSession != null && cameraDevice != null) {
                    cameraController.configure(cameraDevice);
                    startPreview();
                }
            }
        });
    }

    private void showLanPairingDialog() {
        String localIp = (softwareSyncController != null)
                ? softwareSyncController.getLocalIpString() : "未连接";
        String roleStr = (softwareSyncController != null && softwareSyncController.isLeader())
                ? "当前角色：主机" : "当前角色：从机";

        String[] options = new String[] {
                "作为主机（等待同 Wi-Fi 从机自动连入）",
                "作为从机（自动搜索同 Wi-Fi 主机）",
                "手动输入主机 IP 连接"
        };

        new AlertDialog.Builder(this)
                .setTitle("局域网配对 (" + roleStr + " | 本机IP: " + localIp + ")")
                .setItems(options, (dialog, which) -> {
                    if (which == 0) {
                        currentPairMode = PairMode.FORCE_LEADER;
                        manualLeaderAddress = null;
                        Toast.makeText(this, "正在切换为主机模式...", Toast.LENGTH_SHORT).show();
                        reconnectSoftwareSyncAsync();
                    } else if (which == 1) {
                        currentPairMode = PairMode.AUTO;
                        manualLeaderAddress = null;
                        Toast.makeText(this, "正在同一 Wi-Fi 搜索主机...", Toast.LENGTH_SHORT).show();
                        reconnectSoftwareSyncAsync();
                    } else if (which == 2) {
                        showManualIpDialog();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showManualIpDialog() {
        final EditText input = new EditText(this);
        input.setHint("例如 192.168.1.100");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this)
                .setTitle("输入主机 IP 地址")
                .setView(input)
                .setPositiveButton("连接", (dialog, which) -> {
                    final String ipText = input.getText().toString().trim();
                    if (ipText.isEmpty()) {
                        return;
                    }
                    cameraHandler.post(() -> {
                        try {
                            manualLeaderAddress = InetAddress.getByName(ipText);
                            currentPairMode = PairMode.FORCE_CLIENT;
                            runOnUiThread(() -> Toast.makeText(
                                    this, "正在连接主机 " + ipText + "...", Toast.LENGTH_SHORT).show());
                            reconnectSoftwareSyncAsync();
                        } catch (Exception e) {
                            runOnUiThread(() -> Toast.makeText(
                                    this, "IP 地址格式无效：" + ipText, Toast.LENGTH_SHORT).show());
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String getCurrentWifiName() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && wm.isWifiEnabled()) {
                WifiInfo info = wm.getConnectionInfo();
                if (info != null) {
                    String ssid = info.getSSID();
                    if (ssid != null) {
                        ssid = ssid.replace("\"", "");
                        if (!ssid.isEmpty() && !"<unknown ssid>".equalsIgnoreCase(ssid)) {
                            return ssid;
                        }
                    }
                    int ipInt = info.getIpAddress();
                    if (ipInt != 0) {
                        return String.format(Locale.getDefault(), "%d.%d.%d.%d",
                                (ipInt & 0xff), (ipInt >> 8 & 0xff),
                                (ipInt >> 16 & 0xff), (ipInt >> 24 & 0xff));
                    }
                }
            }
            if (softwareSyncController != null) {
                String ip = softwareSyncController.getLocalIpString();
                if (!"未连接".equals(ip)) {
                    return "热点 (" + ip + ")";
                }
            }
        } catch (Exception e) {
            Log.v(TAG, "Failed to query Wi-Fi name", e);
        }
        return "未连接";
    }

    private void updateViewfinderHud() {
        if (viewfinderHudTextView == null) {
            return;
        }
        String wifiName = getCurrentWifiName();
        String latency = (softwareSyncController != null)
                ? softwareSyncController.getLatencyDisplayText() : "--";
        String fpsText = (currentFps > 0.1)
                ? String.format(Locale.getDefault(), "%.1f fps", currentFps) : "-- fps";
        viewfinderHudTextView.setText(
                "机位：" + cameraPositionName + "\nWi-Fi：" + wifiName + "\n延迟：" + latency + "\n帧率：" + fpsText);
    }

    private void showCameraNameDialog() {
        final String[] presets = new String[] {"正面", "左侧面", "右侧面", "自定义名称..."};
        new AlertDialog.Builder(this)
                .setTitle("设置当前机位名称（当前：" + cameraPositionName + "）")
                .setItems(presets, (dialog, which) -> {
                    if (which < 3) {
                        saveCameraPositionName(presets[which]);
                    } else {
                        final EditText input = new EditText(this);
                        input.setText(cameraPositionName);
                        input.setHint("例如：正面 / 左侧面 / 右侧面");
                        new AlertDialog.Builder(this)
                                .setTitle("输入自定义机位名称")
                                .setView(input)
                                .setPositiveButton("保存", (d, w) -> {
                                    String name = input.getText().toString().trim();
                                    if (!name.isEmpty()) {
                                        saveCameraPositionName(name);
                                    }
                                })
                                .setNegativeButton("取消", null)
                                .show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void saveCameraPositionName(String name) {
        // Strip characters unsafe for filenames.
        cameraPositionName = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        prefs.edit().putString(KEY_CAMERA_NAME, cameraPositionName).apply();
        if (cameraNameButton != null) {
            cameraNameButton.setText("机位名称：" + cameraPositionName);
        }
        updateViewfinderHud();
        Toast.makeText(this, "机位名称已设为：" + cameraPositionName, Toast.LENGTH_SHORT).show();
    }

    private void scanFileToGallery(String filePath) {
        if (filePath == null || filePath.isEmpty()) {
            return;
        }
        MediaScannerConnection.scanFile(
                getApplicationContext(),
                new String[] {filePath},
                new String[] {"video/mp4"},
                (path, uri) -> Log.i(TAG, "Scanned to gallery: " + path + " -> " + uri));
    }

    private void promptSyncAfterRecording(String videoPath) {
        if (videoPath == null) {
            return;
        }
        final String fileName = new File(videoPath).getName();
        runOnUiThread(() -> {
            if (softwareSyncController == null || softwareSyncController.softwareSync == null) {
                Toast.makeText(this, "已保存到相册：" + fileName, Toast.LENGTH_LONG).show();
                return;
            }
            if (!softwareSyncController.isLeader()) {
                // Client: do not show dialog; all sync actions are controlled from Leader.
                Toast.makeText(this, "已保存到相册：" + fileName, Toast.LENGTH_SHORT).show();
            } else if (softwareSyncController.softwareSync instanceof SoftwareSyncLeader) {
                int clientCount = ((SoftwareSyncLeader) softwareSyncController.softwareSync).getClients().size();
                if (clientCount > 0) {
                    // Leader with connected clients: ask if user wants to pull clients' videos to Leader.
                    new AlertDialog.Builder(this)
                            .setTitle("录像已保存")
                            .setMessage("本机文件：" + fileName + "\n已加入相册，是否将从机刚录制的视频同步到本机（主机）？")
                            .setPositiveButton("同步从机视频到主机", (d, w) -> {
                                Toast.makeText(this, "正在通知从机回传视频...", Toast.LENGTH_SHORT).show();
                                ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                                        .broadcastRpc(SoftwareSyncController.METHOD_SYNC_LAST_VIDEO_TO_LEADER, "");
                            })
                            .setNegativeButton("暂不同步", null)
                            .show();
                } else {
                    Toast.makeText(this, "已保存到相册：" + fileName, Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    public void uploadLastVideoToLeader() {
        if (softwareSyncController == null || softwareSyncController.softwareSync == null) {
            Toast.makeText(this, "未连接到主机，无法同步", Toast.LENGTH_SHORT).show();
            return;
        }
        if (softwareSyncController.isLeader()) {
            return;
        }
        final InetAddress leaderAddr = softwareSyncController.softwareSync.getLeaderAddress();
        if (leaderAddr == null || leaderAddr.isLoopbackAddress()) {
            Toast.makeText(this, "主机地址无效，无法同步", Toast.LENGTH_SHORT).show();
            return;
        }
        final String videoPath = lastVideoPath;
        final String csvPath = lastCsvPath;
        if (videoPath == null || !new File(videoPath).exists()) {
            Toast.makeText(this, "未找到刚录制的视频文件", Toast.LENGTH_SHORT).show();
            return;
        }
        final String leaderIp = leaderAddr.getHostAddress();
        runOnUiThread(() -> Toast.makeText(this, "正在同步视频到主机 (" + leaderIp + ")...", Toast.LENGTH_SHORT).show());

        new Thread(() -> {
            try {
                File videoFile = new File(videoPath);
                postFileToLeader(leaderIp, videoFile, "video");
                if (csvPath != null) {
                    File csvFile = new File(csvPath);
                    if (csvFile.exists()) {
                        postFileToLeader(leaderIp, csvFile, "csv");
                    }
                }
                runOnUiThread(() -> Toast.makeText(
                        this, "同步成功：" + videoFile.getName() + " 已发送到主机", Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                Log.e(TAG, "Failed to sync video to leader", e);
                runOnUiThread(() -> Toast.makeText(
                        this, "同步到主机失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void postFileToLeader(String leaderIp, File file, String fileType) throws IOException {
        URL url = new URL("http://" + leaderIp + ":7867/sync_video");
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setDoOutput(true);
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(60000);
        conn.setFixedLengthStreamingMode(file.length());
        conn.setRequestProperty("Content-Type", "application/octet-stream");
        conn.setRequestProperty("X-File-Name", URLEncoder.encode(file.getName(), "UTF-8"));
        conn.setRequestProperty("X-File-Type", fileType);

        try (FileInputStream fis = new FileInputStream(file);
             OutputStream os = conn.getOutputStream()) {
            byte[] buf = new byte[16384];
            int len;
            while ((len = fis.read(buf)) != -1) {
                os.write(buf, 0, len);
            }
            os.flush();
        }
        int code = conn.getResponseCode();
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new IOException("HTTP " + code);
        }
    }

    public void sendPrefixList(){
        HttpResponse httpResponse;
        int statusCode;
        JSONArray fileNamesArray=new JSONArray();
        File sdcard = Environment.getExternalStorageDirectory();
        String videoFilePath = sdcard.getAbsolutePath()+ "/RecSync/VID/";
        String clientID = Settings.Secure.getString(this.getContentResolver(), Settings.Secure.ANDROID_ID);
        File path = new File(videoFilePath);
        File fileList[] = path.listFiles();
        List<NameValuePair> nameValuePairs = new ArrayList<NameValuePair>(2);
        String filename;
        for(int i=0; i< fileList.length; i++){
            filename = fileList[i].getName();
            try{
                fileNamesArray.put(filename);
            }catch (Exception e){
                e.printStackTrace();
            }

        }
        nameValuePairs.add(new BasicNameValuePair("file_list", fileNamesArray.toString()));
        nameValuePairs.add(new BasicNameValuePair("client_id",clientID ));
        try (final CloseableHttpClient httpClient = HttpClients.createDefault()) {
            String endpoint = "http://192.168.5.1:5000/namelist";
            final HttpPost httpPost = new HttpPost(endpoint);
            httpPost.setEntity(new UrlEncodedFormEntity(nameValuePairs));
            httpResponse = httpClient.execute(httpPost);
            statusCode = httpResponse.getCode();
            System.out.println("Response Status:" + statusCode);

        } catch (IOException e) {
            e.printStackTrace();
        }
    }
    private PhaseConfig loadPhaseConfigFile() throws JSONException {
        // Load phase config file and pass to phase aligner.

        JSONObject json;
        try {
            InputStream inputStream = getResources().openRawResource(phaseConfigFile);
            byte[] buffer = new byte[inputStream.available()];
            //noinspection ResultOfMethodCallIgnored
            inputStream.read(buffer);
            inputStream.close();
            json = new JSONObject(new String(buffer, StandardCharsets.UTF_8));
        } catch (JSONException | IOException e) {
            throw new IllegalArgumentException("Error reading JSON file: ", e);
        }
        return PhaseConfig.parseFromJSON(json);
    }

    private void closeCamera() {
//        stopPreview();
        captureSession = null;
        surface.release();
        if (cameraController != null) {
            cameraController.close();
            cameraController = null;
        }

        if (cameraDevice != null) {
            Log.d(TAG, "Closing camera...");
            cameraDevice.close();
            Log.d(TAG, "Camera closed.");
        }

        // Close softwaresync whenever camera is stopped.
        if (softwareSyncController != null) {
            softwareSyncController.close();
            softwareSyncController = null;
        }
    }

    /**
     * Gathers useful camera characteristics like available resolutions and cache them so we don't
     * have to query the CameraCharacteristics struct again.
     */
    private void cacheCameraCharacteristics() throws CameraAccessException {
        cameraId = null;
        for (String id : cameraManager.getCameraIdList()) {
            if (cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
                    == Constants.DEFAULT_CAMERA_FACING) {
                cameraId = id;
                break;
            }
        }
        cameraCharacteristics = cameraManager.getCameraCharacteristics(cameraId);

        StreamConfigurationMap scm =
                cameraCharacteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        // We always capture the viewfinder. Its resolution is special: it's set chosen in Constants.
        List<Size> viewfinderOutputSizes = Arrays.stream(scm.getOutputSizes(SurfaceTexture.class)).filter(
                size -> size.getHeight() <= 1920 && size.getWidth() <= 1080
        ).collect(Collectors.toList());
        if (viewfinderOutputSizes.size() != 0) {
            Log.i(TAG, "Available viewfinder resolutions:");
            for (Size s : viewfinderOutputSizes) {
                Log.i(TAG, s.toString());
            }
        } else {
            throw new IllegalStateException("Viewfinder unavailable!");
        }
        // TODO: max
        viewfinderResolution =
                Collections.max(viewfinderOutputSizes, new CompareSizesByArea());

        Size[] rawOutputSizes = scm.getOutputSizes(ImageFormat.RAW10);
//    if (rawOutputSizes != null) {
//      Log.i(TAG, "Available Bayer RAW resolutions:");
//      for (Size s : rawOutputSizes) {
//        Log.i(TAG, s.toString());
//      }
//    } else {
//      Log.i(TAG, "Bayer RAW unavailable!");
//    }
//    rawImageResolution = Collections.max(Arrays.asList(rawOutputSizes), new CompareSizesByArea());

        CamcorderProfile profile = CamcorderProfile.get(REC_QUALITY);
        List<Size> yuvOutputSizes = Arrays.stream(scm.getOutputSizes(ImageFormat.YUV_420_888)).filter(
                size -> size.getHeight() <= profile.videoFrameHeight && size.getWidth() <= profile.videoFrameWidth
        ).collect(Collectors.toList());
        if (yuvOutputSizes.size() != 0) {
            Log.i(TAG, "Available YUV resolutions:");
            for (Size s : yuvOutputSizes) {
                Log.i(TAG, s.toString());
            }
        } else {
            Log.i(TAG, "YUV unavailable!");
        }
        yuvImageResolution = Collections.max(yuvOutputSizes, new CompareSizesByArea());
        Log.i(TAG, "Chosen viewfinder resolution: " + viewfinderResolution);
//    Log.i(TAG, "Chosen raw resolution: " + rawImageResolution);
        Log.i(TAG, "Chosen yuv resolution: " + yuvImageResolution);
    }

    public void setUpcomingCaptureStill(long upcomingTriggerTimeNs) {
        cameraController.setUpcomingCaptureStill(upcomingTriggerTimeNs);
        double timeTillSec =
                TimeUtils.nanosToSeconds(
                        (double)
                                (upcomingTriggerTimeNs - softwareSyncController.softwareSync.getLeaderTimeNs()));
        runOnUiThread(
                () -> {
                    if (latestToast != null) {
                        latestToast.cancel();
                    }
                    latestToast =
                            Toast.makeText(
                                    this,
                                    String.format(Locale.getDefault(), "将在 %.2f 秒后拍摄", timeTillSec),
                                    Toast.LENGTH_SHORT);
                    latestToast.show();
                });
    }

    public void notifyCapturing(String name) {
        runOnUiThread(
                () -> {
                    if (latestToast != null) {
                        latestToast.cancel();
                    }
                    latestToast = Toast.makeText(this, "正在拍摄 " + name + "...", Toast.LENGTH_SHORT);
                    latestToast.show();
                });
    }

    public void notifyCaptured(String name) {
        numCaptures++;
        runOnUiThread(
                () -> {
                    if (latestToast != null) {
                        latestToast.cancel();
                    }
                    latestToast = Toast.makeText(this, "已完成拍摄：" + name, Toast.LENGTH_LONG);
                    latestToast.show();
                    statusTextView.setText(String.format(Locale.getDefault(), "已拍摄 %d 次", numCaptures));
                });
    }

    /**
     * Compares two {@code Size}s based on their areas.
     */
    static class CompareSizesByArea implements Comparator<Size> {

        @Override
        public int compare(Size lhs, Size rhs) {
            // We cast here to ensure the multiplications won't overflow
            return Long.signum(
                    (long) lhs.getWidth() * lhs.getHeight() - (long) rhs.getWidth() * rhs.getHeight());
        }
    }

    public void injectFrame(long desiredExposureTimeNs) {
        if (captureSession == null || cameraController == null || cameraController.getRequestFactory() == null) {
            Log.w(TAG, "Skipping injectFrame: captureSession or cameraController not ready.");
            return;
        }
        try {
            CaptureRequest.Builder builder =
                    cameraController
                            .getRequestFactory()
                            .makeFrameInjectionRequest(
                                    desiredExposureTimeNs, viewfinderSurface, cameraController.getOutputSurfaces());

            Toast.makeText(this, "正在执行相位对齐...", Toast.LENGTH_SHORT).show();
            captureSession.capture(
                    builder.build(), cameraController.getSynchronizerCaptureCallback(), cameraHandler);
        } catch (CameraAccessException | IllegalStateException e) {
            Log.w(TAG, "Camera capture failure during frame injection.", e);
        }
    }

    private void createUi() {
        Window appWindow = getWindow();
        appWindow.setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        // Disable sleep / screen off.
        appWindow.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // Create the SurfaceView.
        surfaceView = findViewById(R.id.viewfinder_surface_view);

        // TextViews.
        statusTextView = findViewById(R.id.status_text);
        softwaresyncStatusTextView = findViewById(R.id.softwaresync_text);
        sensorExposureTextView = findViewById(R.id.sensor_exposure);
        sensorSensitivityTextView = findViewById(R.id.sensor_sensitivity);
        phaseTextView = findViewById(R.id.phase);
        viewfinderHudTextView = findViewById(R.id.viewfinder_hud_text);
        recordingBorderView = findViewById(R.id.recording_border_view);
        recordingRecBadge = findViewById(R.id.recording_rec_badge);

        // Load saved camera position name.
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        cameraPositionName = prefs.getString(KEY_CAMERA_NAME, "未命名机位");

        // Controls.
        lanPairButton = findViewById(R.id.lan_pair_button);
        lanPairButton.setOnClickListener(v -> showLanPairingDialog());
        cameraNameButton = findViewById(R.id.camera_name_button);
        cameraNameButton.setOnClickListener(v -> showCameraNameDialog());
        cameraNameButton.setText("机位名称：" + cameraPositionName);
        fpsSelectButton = findViewById(R.id.fps_select_button);
        fpsSelectButton.setOnClickListener(v -> showFpsSelectDialog());
        fpsSelectButton.setText("帧率设置：" + currentTargetFps + " fps");
        captureStillButton = findViewById(R.id.capture_still_button);
        phaseAlignButton = findViewById(R.id.phase_align_button);
        toggleFocusButton = findViewById(R.id.make_focus_button);

        getPeriodButton = findViewById(R.id.get_period_button);

        exposureSeekBar = findViewById(R.id.exposure_seekbar);
        sensitivitySeekBar = findViewById(R.id.sensitivity_seekbar);
        sensorExposureTextView.setText("快门速度：" + prettyExposureValue(currentSensorExposureTimeNs));
        sensorSensitivityTextView.setText("感光度 (ISO)：" + currentSensorSensitivity);
    }

    private void scheduleBroadcast2a() {
        send2aHandler.removeCallbacks(null); // Replace delayed callback with latest 2a values.
        send2aHandler.postDelayed(
                () -> {
                    Log.d(TAG, "Broadcasting current 2A values.");
                    String payload =
                            String.format("%d,%d", currentSensorExposureTimeNs, currentSensorSensitivity);
                    // Send 2A values to all devices
                    ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                            .broadcastRpc(SoftwareSyncController.METHOD_SET_2A, payload);
                },
                500);
    }

    void set2aAndUpdatePreview(long sensorExposureTimeNs, int sensorSensitivity) {
        currentSensorExposureTimeNs = sensorExposureTimeNs;
        currentSensorSensitivity = sensorSensitivity;
        sensorExposureTextView.setText("快门速度：" + prettyExposureValue(currentSensorExposureTimeNs));
        sensorSensitivityTextView.setText("感光度 (ISO)：" + currentSensorSensitivity);
        Log.i(
                TAG,
                String.format(
                        " Updating 2A to Exposure %d (%s), Sensitivity %d",
                        currentSensorExposureTimeNs,
                        prettyExposureValue(currentSensorExposureTimeNs),
                        currentSensorSensitivity));
        startPreview();
    }

    void updatePhaseTextView(long phaseErrorNs) {
        phaseTextView.setText(
                String.format(Locale.getDefault(), "相位误差：%.2f ms", TimeUtils.nanosToMillis((double) phaseErrorNs)));
    }

    private long seekBarValueToExposureNs(int value) {
        // Convert 0-10 values ranging from 1/32 to 1/16,000 of a second.
        int[] steps = {32, 60, 125, 250, 500, 1000, 2000, 4000, 8000, 12000, 16000};
        int denominator = steps[10 - value];
        double exposureSec = 1. / denominator;
        return (long) (exposureSec * 1_000_000_000);
    }

    private String prettyExposureValue(long exposureNs) {
        return String.format("1/%.0f", 1. / TimeUtils.nanosToSeconds((double) exposureNs));
    }

    private int seekBarValueToSensitivity(int value) {
        // Convert 0-10 values to 0-800 sensor sensitivities.
        return (value * 1600) / 10;
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            if (Constants.USE_FULL_SCREEN_IMMERSIVE) {
                findViewById(android.R.id.content)
                        .setSystemUiVisibility(
                                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
        }
    }

    /**
     * Create {@link #cameraController}, and subscribe to status change events.
     */
    private void initCameraController() {
        cameraController =
                new CameraController(
                        cameraCharacteristics,
                        Constants.SAVE_RAW ? rawImageResolution : null,
                        Constants.SAVE_YUV ? yuvImageResolution : null,
                        phaseAlignController,
                        this,
                        softwareSyncController.softwareSync);
    }

    private void configureCaptureSession() {
        Log.d(TAG, "Creating capture session.");

        List<Surface> outputSurfaces = new ArrayList<>();
        Log.d(TAG, "Surfaceview size: " + surfaceView.getWidth() + ", " + surfaceView.getHeight());
        Log.d(TAG, "viewfinderSurface valid? " + viewfinderSurface.isValid());
        outputSurfaces.add(viewfinderSurface);

        // MROB. Added MediaRecorder surface
        try {
            if (surface != null) {
                surface.release();
                surface = null;
            }
            createRecorderSurface();
            outputSurfaces.add(surface);
        } catch (IOException e) {
            e.printStackTrace();
        }
        outputSurfaces.addAll(cameraController.getOutputSurfaces());
        if (cameraController.getOutputSurfaces().isEmpty()) {
            Log.e(TAG, "No output surfaces found.");
        }

        Log.d(TAG, "Outputs " + cameraController.getOutputSurfaces());

        try {
            CameraCaptureSession.StateCallback sessionCallback =
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession cameraCaptureSession) {
                            Log.d(TAG, "camera capture configured for " + currentTargetFps + " fps.");
                            captureSession = cameraCaptureSession;
                            cameraController.configure(cameraDevice); // pass in device.
                            startPreview();
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession cameraCaptureSession) {
                            Log.d(TAG, "camera capture configure failed.");
                        }
                    };
            List<OutputConfiguration> outputConfigs = new ArrayList<>();
            for (Surface s : outputSurfaces) {
                outputConfigs.add(new OutputConfiguration(s));
            }
            SessionConfiguration sessionConfig = new SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    outputConfigs,
                    command -> cameraHandler.post(command),
                    sessionCallback);
            CaptureRequest.Builder sessionParamBuilder =
                    cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
            sessionParamBuilder.set(
                    CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    new Range<>(currentTargetFps, currentTargetFps));
            sessionParamBuilder.set(
                    CaptureRequest.SENSOR_FRAME_DURATION,
                    1_000_000_000L / Math.max(1, currentTargetFps));
            sessionConfig.setSessionParameters(sessionParamBuilder.build());
            cameraDevice.createCaptureSession(sessionConfig);
        } catch (CameraAccessException e) {
            Log.e(TAG, "Unable to reconfigure capture request", e);
        }
    }

    public void setCurrentFocusDistance(float cfd){
        currentFocusDistance = cfd;
    }

    public Float getCurrentFocusDistance(){
        return currentFocusDistance;
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private Rect calculateFocusRect(){
        Rect sensorSize = cameraCharacteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        int centerX = sensorSize.centerX();
        int centerY = sensorSize.centerY();
//        showLogPopup(String.format("Height %d Width %d", sensorSize.height(), sensorSize.width()));
        int focusAreaSize = 300;
        // Calculate the left, top, right, and bottom coordinates of the focus area rectangle
        int left = clamp(centerX - focusAreaSize / 2, 0, centerX - focusAreaSize);
        int top = clamp(centerY - focusAreaSize / 2, 0, centerY - focusAreaSize);
        int right = left + focusAreaSize;
        int bottom = top + focusAreaSize;
        return new Rect(left, top, right, bottom);
    }

    private void showFpsSelectDialog() {
        final int[] fpsOptions = new int[] {24, 30, 60};
        final String[] labels = new String[] {"24 fps", "30 fps（推荐）", "60 fps（高帧率防拖影）"};
        new AlertDialog.Builder(this)
                .setTitle("选择录制帧率（同步至所有机位）")
                .setItems(labels, (dialog, which) -> applyTargetFps(fpsOptions[which], true))
                .setNegativeButton("取消", null)
                .show();
    }

    public void applyTargetFps(int fps, boolean broadcastToClients) {
        // Ignore self-echo from SoftwareSyncLeader.broadcastRpc calling onRpc locally.
        if (!broadcastToClients && currentTargetFps == fps) {
            return;
        }
        currentTargetFps = fps;
        fpsWindowStartNs = 0L;
        fpsFrameCount = 0;
        if (fpsSelectButton != null) {
            fpsSelectButton.setText("帧率设置：" + currentTargetFps + " fps");
        }
        // If current exposure is slower than the new frame duration, clamp it for UI consistency.
        long maxExposureNs = 1_000_000_000L / Math.max(1, fps);
        if (currentSensorExposureTimeNs > maxExposureNs) {
            currentSensorExposureTimeNs = maxExposureNs;
            if (sensorExposureTextView != null) {
                sensorExposureTextView.setText("快门速度：" + prettyExposureValue(currentSensorExposureTimeNs));
            }
        }
        Toast.makeText(this, "正在切换帧率至：" + currentTargetFps + " fps...", Toast.LENGTH_SHORT).show();
        if (phaseAlignController != null) {
            phaseAlignController.setPeriodNs(1_000_000_000L / Math.max(1, fps));
        }
        if (cameraDevice != null && !isVideoRecording && cameraHandler != null) {
            cameraHandler.post(() -> {
                if (captureSession != null) {
                    try {
                        captureSession.stopRepeating();
                        captureSession.close();
                    } catch (Exception e) {
                        Log.w(TAG, "Error closing captureSession for FPS switch", e);
                    }
                    captureSession = null;
                }
                configureCaptureSession();
            });
        }
        if (broadcastToClients
                && softwareSyncController != null
                && softwareSyncController.isLeader()
                && softwareSyncController.softwareSync instanceof SoftwareSyncLeader) {
            ((SoftwareSyncLeader) softwareSyncController.softwareSync)
                    .broadcastRpc(SoftwareSyncController.METHOD_SET_FPS, String.valueOf(fps));
        }
    }

    private void startPreview(boolean wantAutoExp) {
        Log.d(TAG, "Starting preview.");
        if (captureSession == null || cameraController == null || cameraController.getRequestFactory() == null) {
            Log.w(TAG, "Cannot start preview: session or controller not ready.");
            return;
        }

        try {
            CaptureRequest.Builder previewRequestBuilder =
                    cameraController
                            .getRequestFactory()
                            .makePreview(
                                    viewfinderSurface,
                                    cameraController.getOutputSurfaces(),
                                    currentSensorExposureTimeNs,
                                    currentSensorSensitivity, wantAutoExp, isFocusLocked, currentTargetFps);
            if (isFocusLocked) {
                previewRequestBuilder.set(CaptureRequest.LENS_FOCUS_DISTANCE, getCurrentFocusDistance());
            }
            captureSession.stopRepeating();
            captureSession.setRepeatingRequest(
                    previewRequestBuilder.build(),
                    cameraController.getSynchronizerCaptureCallback(),
                    cameraHandler);

        } catch (CameraAccessException | IllegalStateException e) {
            Log.w(TAG, "Unable to create preview.", e);
        }
    }

    public void startPreview() {
        startPreview(false);
    }

    /**
     * Create directory and return file
     * returning video file
     */
    private String getOutputMediaFilePath(String prefixText) throws IOException {
//    // External sdcard file location
//    File mediaStorageDir = new File(Environment.getExternalStorageDirectory(),
//            "MROB_VID");
//    if (!mediaStorageDir.exists()) {
//      if (!mediaStorageDir.mkdirs()) {
//        Log.d(TAG, "Oops! Failed create "
//                + "MROB_VID" + " directory");
//        return null;
//      }
//    }

        File sdcard = Environment.getExternalStorageDirectory();

        Path dir = Files.createDirectories(Paths.get(sdcard.getAbsolutePath(), REC_SUBDIR_NAME, "VID"));

        lastTimeStamp = new SimpleDateFormat("yyyyMMdd_HHmmss",
                Locale.getDefault()).format(new Date());
        String basePrefix = (prefixText != null && !prefixText.isEmpty())
                ? (prefixText + "_" + cameraPositionName) : cameraPositionName;
        String mediaFile = dir.toString() + File.separator + basePrefix + "_" + lastTimeStamp + ".mp4";
        return mediaFile;
    }

    private void createRecorderSurface() throws IOException {
        surface = MediaCodec.createPersistentInputSurface();

        MediaRecorder recorder = setUpMediaRecorder(surface, false, "");
        recorder.prepare();
        recorder.release();
        deleteUnusedVideo();
    }

    private MediaRecorder setUpMediaRecorder(Surface surface, String prefixText) throws IOException {
        return setUpMediaRecorder(surface, true, prefixText);
    }

    private MediaRecorder setUpMediaRecorder(Surface surface, boolean specifyOutput, String prefixText) throws IOException {
        MediaRecorder recorder = new MediaRecorder();
        recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        /*
         * create video output file
         * set output file in media recorder
         */

        lastVideoPath = getOutputMediaFilePath(prefixText);
        recorder.setOutputFile(lastVideoPath);

        CamcorderProfile profile = CamcorderProfile.get(REC_QUALITY);
        recorder.setVideoSize(profile.videoFrameWidth, profile.videoFrameHeight);
        recorder.setVideoEncodingBitRate(REC_BITRATE);
        recorder.setVideoFrameRate(currentTargetFps);
        Log.d(TAG, profile.videoBitRate + " Bitrate");

        recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
//    int rotation = getWindowManager().getDefaultDisplay().getRotation();
/*    switch (mSensorOrientation) {
      case SENSOR_ORIENTATION_INVERSE_DEGREES:
        mMediaRecorder.setOrientationHint(INVERSE_ORIENTATIONS.get(rotation));
        break;
    }*/
        recorder.setInputSurface(surface);
        return recorder;
    }

//    public void setVideoRecording(boolean videoRecording) {
//        isVideoRecording = videoRecording;
//    }
//
//    public boolean isVideoRecording() {
//        return isVideoRecording;
//    }

    public void deleteAllFiles() {
        File sdcard = Environment.getExternalStorageDirectory();
        String videoFilePath = sdcard.getAbsolutePath()+ "/RecSync/VID/";
        String csvFilePath = sdcard.getAbsolutePath()+ "/RecSync/";
        File path = new File(videoFilePath);
        File fileList[] = path.listFiles();
        String filename;
        for(int i=0; i< fileList.length; i++){
            filename = fileList[i].getName();
            try{
                File vFile = new File(videoFilePath + filename);
                vFile.delete();
                File csvFile = new File(csvFilePath + filename.split("\\.")[0] + ".csv");
                csvFile.delete();
            }catch (Exception e){
                e.printStackTrace();
            }
        }
    }

    public void startAutofocus(){
        try {
            isFocusLocked = false;
            if (captureSession == null || cameraController == null || cameraController.getRequestFactory() == null) {
                return;
            }
            CaptureRequest.Builder previewRequestBuilder =
                    cameraController
                            .getRequestFactory()
                            .makePreview(
                                    viewfinderSurface,
                                    cameraController.getOutputSurfaces(),
                                    currentSensorExposureTimeNs,
                                    currentSensorSensitivity, false, false, currentTargetFps);

            previewRequestBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);

            captureSession.stopRepeating();
            captureSession.setRepeatingRequest(
                    previewRequestBuilder.build(),
                    cameraController.getSynchronizerCaptureCallback(),
                    cameraHandler);
            runOnUiThread(
                    () -> Toast.makeText(this, "已恢复自动对焦", Toast.LENGTH_SHORT).show()
            );

        } catch (CameraAccessException | IllegalStateException e) {
            Log.w(TAG, "Unable to resume autofocus", e);
        }
    }
    public void stopAutofocus(){
        try {
            isFocusLocked = true;
            if (captureSession == null || cameraController == null || cameraController.getRequestFactory() == null) {
                return;
            }
            CaptureRequest.Builder previewRequestBuilder =
                    cameraController
                            .getRequestFactory()
                            .makePreview(
                                    viewfinderSurface,
                                    cameraController.getOutputSurfaces(),
                                    currentSensorExposureTimeNs,
                                    currentSensorSensitivity, false, true, currentTargetFps);

            previewRequestBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CONTROL_AF_TRIGGER_CANCEL);
            previewRequestBuilder.set(CONTROL_AF_MODE, CONTROL_AF_MODE_OFF);
            previewRequestBuilder.set(CaptureRequest.LENS_FOCUS_DISTANCE, currentFocusDistance);

            captureSession.stopRepeating();
            captureSession.setRepeatingRequest(
                    previewRequestBuilder.build(),
                    cameraController.getSynchronizerCaptureCallback(),
                    cameraHandler);

            runOnUiThread(
                    () -> Toast.makeText(this, "已锁定焦距（" + String.format(Locale.getDefault(), "%.3f", currentFocusDistance) + "）", Toast.LENGTH_SHORT).show()
            );

        } catch (CameraAccessException | IllegalStateException e) {
            Log.w(TAG, "Unable to lock focus", e);
        }
    }



    public void sendFilesToServer(String payload){
        try {

            String []payloadParams =  payload.split(",");
            String clientID = Settings.Secure.getString(this.getContentResolver(), Settings.Secure.ANDROID_ID);
            File sdcard = Environment.getExternalStorageDirectory();
            String videoFilePath = sdcard.getAbsolutePath()+ "/RecSync/VID/";
            String csvFilePath = sdcard.getAbsolutePath()+ "/RecSync/";
            File path = new File(videoFilePath);
            File list[] = path.listFiles();
            Map<String,String> postRequestDataMap = new HashMap<>();
            List<Map<String, String>> dataFileList = new ArrayList<Map<String, String>>();
            String filename = "FileNotFound";
            Boolean fileFoundFlag = Boolean.FALSE;
            String session_prefix = payloadParams[1]+"_";
            for(int i=0; i< list.length; i++){
                filename = list[i].getName();
                if(filename.startsWith(session_prefix)){
                    postRequestDataMap.put("VIDEO_FILE_PATH", videoFilePath + filename);
                    postRequestDataMap.put("CSV_FILE_PATH", csvFilePath + filename.split("\\.")[0] + ".csv" );
                    postRequestDataMap.put("CLIENT_ID", clientID);
                    postRequestDataMap.put("API_ENDPOINT", payloadParams[0]);
                    postRequestDataMap.put("SESSION_PREFIX", payloadParams[1]);
                    //new UploadFileToServer().execute(postRequestDataMap);
                    Map<String, String> myTempCopyMap = new HashMap<String, String>(postRequestDataMap);
                    dataFileList.add(myTempCopyMap);
                    postRequestDataMap.clear();
                    fileFoundFlag = Boolean.TRUE;
                }

            }
            if(fileFoundFlag==Boolean.FALSE){
                //find a way to show this on the app with a msg
                throw new FileNotFoundException();
            }else{
                new UploadFileToServer().execute(dataFileList);
//
//                Map<String, String> myMap ;
//                for (int j=0; j<myFileList.size(); j++)
//                {
//                    myMap = myFileList.get(j);
//                    String val1 = myMap.get("VIDEO_FILE_PATH");
//                    String val2 = myMap.get("CSV_FILE_PATH");
//                    Log.d(TAG, "VIDEO_FILE_PATH :" + val1 + " CSV_FILE_PATH:"+val2);
//                }

            }


        }catch (Exception e){
            e.printStackTrace();
        }
    }

    public void startVideo(boolean wantAutoExp, String prefixText) {
        Log.d(TAG, "Starting video.");

        isVideoRecording = true;
        runOnUiThread(() -> {
            if (recordingBorderView != null) {
                recordingBorderView.setVisibility(View.VISIBLE);
            }
            if (recordingRecBadge != null) {
                recordingRecBadge.setVisibility(View.VISIBLE);
            }
        });
        try {

            Log.d(TAG, "Starting video after toast.");
            mediaRecorder = setUpMediaRecorder(surface, prefixText);
            String basePrefix = (prefixText != null && !prefixText.isEmpty())
                    ? (prefixText + "_" + cameraPositionName) : cameraPositionName;
            String filename = basePrefix + "_" + lastTimeStamp + ".csv";
            lastCsvPath = new File(new File(Environment.getExternalStorageDirectory(), REC_SUBDIR_NAME), filename).getAbsolutePath();
            // Creates frame timestamps logger
            try {
                mLogger = new CSVLogger(REC_SUBDIR_NAME, filename, this);
            } catch (IOException e) {
                e.printStackTrace();
            }
            mediaRecorder.prepare();
            Log.d(TAG, "MediaRecorder surface " + surface);
            CaptureRequest.Builder previewRequestBuilder =
                    cameraController
                            .getRequestFactory()
                            .makeVideo(
                                    surface,
                                    viewfinderSurface,
                                    cameraController.getOutputSurfaces(),
                                    currentSensorExposureTimeNs,
                                    currentSensorSensitivity,
                                    wantAutoExp, isFocusLocked, currentTargetFps);


            captureSession.stopRepeating();
            if (isFocusLocked) {
                previewRequestBuilder.set(CaptureRequest.LENS_FOCUS_DISTANCE, getCurrentFocusDistance());
            }
            mediaRecorder.start();
            lastVideoSeqId = captureSession.setRepeatingRequest(
                    previewRequestBuilder.build(),
                    cameraController.getSynchronizerCaptureCallback(),
                    cameraHandler);
        } catch (CameraAccessException e) {
            Log.w(TAG, "Unable to create video request.");
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public void stopVideo() {
        // Switch to preview again
        isVideoRecording = false;
        runOnUiThread(() -> {
            if (recordingBorderView != null) {
                recordingBorderView.setVisibility(View.GONE);
            }
            if (recordingRecBadge != null) {
                recordingRecBadge.setVisibility(View.GONE);
            }
        });
        try {
            mediaRecorder.stop();
        } catch (RuntimeException e) {
            Log.w(TAG, "mediaRecorder.stop() error", e);
        }
        if (mLogger != null) {
            mLogger.close();
            mLogger = null;
        }
        scanFileToGallery(lastVideoPath);
        promptSyncAfterRecording(lastVideoPath);
    }

    private void stopPreview() {
        Log.d(TAG, "Stopping preview.");
        if (captureSession == null) {
            return;
        }
        try {
            captureSession.stopRepeating();
            Log.d(TAG, "Done: session is now ready.");
        } catch (CameraAccessException e) {
            Log.d(TAG, "Could not stop repeating.");
        }
    }

    private void checkPermissions() {
        List<String> requests = new ArrayList<>(3);

        if (checkSelfPermission(permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requests.add(permission.CAMERA);
        }
        if (checkSelfPermission(permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requests.add(permission.READ_EXTERNAL_STORAGE);
        }
        if (checkSelfPermission(permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requests.add(permission.WRITE_EXTERNAL_STORAGE);
        }
        if (checkSelfPermission(permission.INTERNET) != PackageManager.PERMISSION_GRANTED) {
            requests.add(permission.INTERNET);
        }
        if (checkSelfPermission(permission.ACCESS_WIFI_STATE) != PackageManager.PERMISSION_GRANTED) {
            requests.add(permission.ACCESS_WIFI_STATE);
        }

        if (requests.size() > 0) {
            String[] requestsArray = new String[requests.size()];
            requestsArray = requests.toArray(requestsArray);
            requestPermissions(requestsArray, /*requestCode=*/ 0);
        } else {
            permissionsGranted = true;
        }
    }

    /**
     * Wait for permissions to continue onCreate.
     */
    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        if (grantResults.length < 3) {
            Log.e(TAG, "Wrong number of permissions returned: " + grantResults.length);
            Toast.makeText(this, R.string.error_msg_no_permission, Toast.LENGTH_LONG).show();
            finish();
        }
        for (int grantResult : grantResults) {
            if (grantResult != PackageManager.PERMISSION_GRANTED) {
                permissionsGranted = false;
                Log.e(TAG, "Permission not granted");
                Toast.makeText(this, R.string.error_msg_no_permission, Toast.LENGTH_LONG).show();
                return;
            }
        }

        // All permissions granted. Continue startup.
        onCreateWithPermission();
    }

    @Override
    protected void onDestroy() {
        if (remoteWsServer != null) {
            try {
                remoteWsServer.stop();
            } catch (Exception ignored) {
            }
            remoteWsServer = null;
        }
        super.onDestroy();
    }
}

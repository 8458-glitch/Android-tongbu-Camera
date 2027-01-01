/**
 * Copyright 2019 The Google Research Authors.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.googleresearch.capturesync;

import android.content.Context;
import android.graphics.Color;
import android.net.wifi.WifiManager;
import android.provider.Settings.Secure;
import android.util.Log;
import android.widget.TextView;

import com.googleresearch.capturesync.softwaresync.ClientInfo;
import com.googleresearch.capturesync.softwaresync.LanDiscoveryHelper;
import com.googleresearch.capturesync.softwaresync.NetworkHelpers;
import com.googleresearch.capturesync.softwaresync.RpcCallback;
import com.googleresearch.capturesync.softwaresync.SoftwareSyncBase;
import com.googleresearch.capturesync.softwaresync.SoftwareSyncClient;
import com.googleresearch.capturesync.softwaresync.SoftwareSyncLeader;
import com.googleresearch.capturesync.softwaresync.SyncConstants;
import com.googleresearch.capturesync.softwaresync.TimeUtils;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;

// Note : Needs Network permissions.

/** Controller managing setup and tear down the SoftwareSync object. */
public class SoftwareSyncController implements Closeable {

    private static final String TAG = "SoftwareSyncController";
    private final MainActivity context;
    private final TextView statusView;
    private final PhaseAlignController phaseAlignController;
    private boolean isLeader;
    private InetAddress localIpAddress;
    private final LanDiscoveryHelper lanDiscoveryHelper = new LanDiscoveryHelper();
    SoftwareSyncBase softwareSync;

    /* Tell devices to save the frame at the requested trigger time. */
    public static final int METHOD_SET_TRIGGER_TIME = 200_000;

    /* Tell devices to phase align. */
    public static final int METHOD_DO_PHASE_ALIGN = 200_001;
    /* Tell devices to set manual exposure and white balance to the requested values. */
    public static final int METHOD_SET_2A = 200_002;
    public static final int METHOD_START_RECORDING = 200_003;
    public static final int METHOD_STOP_RECORDING = 200_004;
    public static final int METHOD_UPLOAD_RECORDED_FILES = 200_005;
    public static final int METHOD_EMPTY_DEVICE = 200_006;
    public static final int METHOD_PREFIX_LIST = 200_007;
    public static final int METHOD_STOP_FOCUS = 200_009;
    public static final int METHOD_START_FOCUS = 200_010;
    public static final int METHOD_SET_FPS = 200_011;
    public static final int METHOD_SYNC_LAST_VIDEO_TO_LEADER = 200_012;



    private long upcomingTriggerTimeNs;

    /**
     * Constructor passed in with: - context - For setting UI elements and triggering captures. -
     * captureButton - The button used to send at trigger request by the leader. - statusView - The
     * TextView used to show currently connected clients on the leader device.
     */
    public SoftwareSyncController(
            MainActivity context, PhaseAlignController phaseAlignController, TextView statusView) {
        this(context, phaseAlignController, statusView, null, null);
    }

    public SoftwareSyncController(
            MainActivity context,
            PhaseAlignController phaseAlignController,
            TextView statusView,
            Boolean forceLeader,
            InetAddress explicitLeaderAddress) {
        this.context = context;
        this.phaseAlignController = phaseAlignController;
        this.statusView = statusView;

        setupSoftwareSync(forceLeader, explicitLeaderAddress);
    }

    @SuppressWarnings("StringSplitter")
    private void setupSoftwareSync(Boolean forceLeader, InetAddress explicitLeaderAddress) {
        Log.w(TAG, "setup SoftwareSync");
        if (softwareSync != null) {
            return;
        }

        // Get Wifi Manager and use NetworkHelpers to determine local and leader IP addresses.
        WifiManager wifiManager = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
        InetAddress leaderAddress;
        InetAddress localAddress;

        // Use last 4 digits of the serial as the name of the client.
        String name = lastFourSerial();
        Log.w(TAG, "Name/Serial# (Last 4 digits): " + name);

        try {
            NetworkHelpers networkHelper = new NetworkHelpers(wifiManager);
            localAddress = NetworkHelpers.getIPAddress();
            this.localIpAddress = localAddress;

            if (Boolean.TRUE.equals(forceLeader)) {
                isLeader = true;
                leaderAddress = localAddress;
            } else if (explicitLeaderAddress != null) {
                isLeader = false;
                leaderAddress = explicitLeaderAddress;
            } else {
                leaderAddress = networkHelper.getHotspotServerAddress();
                if (localAddress.equals(leaderAddress)
                        || localAddress.isLoopbackAddress()
                        || localAddress.equals(InetAddress.getByName("0.0.0.0"))
                        || leaderAddress.equals(InetAddress.getByName("0.0.0.0"))) {
                    Log.d(TAG, "Leader == Local Address (or standalone/offline)");
                    isLeader = true;
                }
            }

            Log.w(
                    TAG,
                    String.format(
                            "Current IP: %s , Leader IP: %s | Leader? %s",
                            localAddress, leaderAddress, isLeader ? "Y" : "N"));
        } catch (UnknownHostException | SocketException e) {
            if (isLeader) {
                Log.e(TAG, "Error: " + e);
                throw new IllegalStateException(
                        "Unable to get IP addresses, check if WiFi hotspot is enabled.", e);
            } else {
                throw new IllegalStateException(
                        "Unable to get IP addresses, check Network permissions.", e);
            }
        }

        // Set up shared rpcs.
        Map<Integer, RpcCallback> sharedRpcs = new HashMap<>();
        sharedRpcs.put(
                METHOD_SET_TRIGGER_TIME,
                payload -> {
                    Log.v(TAG, "Setting next trigger to" + payload);
                    upcomingTriggerTimeNs = Long.valueOf(payload);
                    // TODO: (MROB) change to video
                    context.setUpcomingCaptureStill(upcomingTriggerTimeNs);
                });


        sharedRpcs.put(
                METHOD_DO_PHASE_ALIGN,
                payload -> {
                    // Note: One could pass the current phase of the leader and have all clients sync to
                    // that, reducing potential error, though special attention should be placed to phases
                    // close to the zero or period boundary.
                    Log.v(TAG, "Starting phase alignment.");
                    phaseAlignController.startAlign();
                });


        sharedRpcs.put(
                METHOD_SET_2A,
                payload -> {
                    Log.v(TAG, "Received payload: " + payload);

                    String[] segments = payload.split(",");
                    if (segments.length != 2) {
                        throw new IllegalArgumentException("Wrong number of segments in payload: " + payload);
                    }
                    long sensorExposureNs = Long.parseLong(segments[0]);
                    int sensorSensitivity = Integer.parseInt(segments[1]);
                    context.set2aAndUpdatePreview(sensorExposureNs, sensorSensitivity);
                });

        sharedRpcs.put(
                METHOD_SET_FPS,
                payload -> {
                    try {
                        int fps = Integer.parseInt(payload.trim());
                        context.runOnUiThread(() -> context.applyTargetFps(fps, false));
                    } catch (NumberFormatException e) {
                        Log.w(TAG, "Invalid FPS payload: " + payload);
                    }
                });

        if (isLeader) {
            // Leader.
            long initTimeNs = TimeUtils.millisToNanos(System.currentTimeMillis());
            // Create rpc mapping specific to leader.
            Map<Integer, RpcCallback> leaderRpcs = new HashMap<>(sharedRpcs);
            leaderRpcs.put(SyncConstants.METHOD_MSG_ADDED_CLIENT, payload -> updateClientsUI());
            leaderRpcs.put(SyncConstants.METHOD_MSG_REMOVED_CLIENT, payload -> updateClientsUI());
            leaderRpcs.put(SyncConstants.METHOD_MSG_SYNCING, payload -> updateClientsUI());
            leaderRpcs.put(SyncConstants.METHOD_MSG_OFFSET_UPDATED, payload -> updateClientsUI());
            softwareSync = new SoftwareSyncLeader(name, initTimeNs, localAddress, leaderRpcs);
            lanDiscoveryHelper.startBroadcasting(localAddress, name);
        } else {
            // Client.
            Map<Integer, RpcCallback> clientRpcs = new HashMap<>(sharedRpcs);
            clientRpcs.put(
                    SyncConstants.METHOD_MSG_WAITING_FOR_LEADER,
                    payload ->
                            context.runOnUiThread(
                                    () -> statusView.setText("从机 " + softwareSync.getName() + "：等待主机连接...")));
            clientRpcs.put(
                    SyncConstants.METHOD_MSG_SYNCING,
                    payload ->
                            context.runOnUiThread(
                                    () -> statusView.setText("从机 " + softwareSync.getName() + "：正在同步时钟...")));
            clientRpcs.put(
                    METHOD_START_FOCUS,
                    payload -> {
                        Log.v(TAG, "Start Autofocus");
                        context.runOnUiThread(
                                () -> context.startAutofocus()
                        );
                    });
            clientRpcs.put(
                    METHOD_STOP_FOCUS,
                    payload -> {
                        Log.v(TAG, "Stop Autofocus");
                        context.runOnUiThread(
                                () -> context.stopAutofocus()
                        );
                    });

            clientRpcs.put(
                    METHOD_START_RECORDING,
                    payload -> {
                        Log.v(TAG, "Starting video client");
                        context.runOnUiThread(
                                () -> context.startVideo(false, payload)
                        );
                    });

            clientRpcs.put(
                    METHOD_STOP_RECORDING,
                    payload -> {
                        Log.v(TAG, "Stopping video client");
                        context.runOnUiThread(
                                ()->{
                                    context.stopVideo();
                                    context.startPreview();
                                }
                        );
                    });
            clientRpcs.put(
                    METHOD_UPLOAD_RECORDED_FILES,
                    payload -> {
                        Log.v(TAG, "Uploading Recorded Files");
                        context.runOnUiThread(
                                () -> context.sendFilesToServer(payload)
                        );
                    });
//            clientRpcs.put(
//                    METHOD_UPDATE_FOCUS,
//                    payload -> {
//                        Log.v(TAG, "Update Focus function");
//                        context.runOnUiThread(
//                                () -> context.autoFocusUpdate(payload)
//                        );
//                    });

            clientRpcs.put(
                    METHOD_EMPTY_DEVICE,
                    payload -> {
                        Log.v(TAG, "Deleting All Recordings and Related Files");
                        context.runOnUiThread(
                                () -> context.deleteAllFiles()
                        );
                    });

            clientRpcs.put(
                    METHOD_PREFIX_LIST,
                    payload -> {
                        Log.v(TAG, "Sending Files List");
                        context.runOnUiThread(
                                () -> context.sendPrefixList()
                        );
                    });

            clientRpcs.put(
                    METHOD_SYNC_LAST_VIDEO_TO_LEADER,
                    payload -> {
                        Log.v(TAG, "Leader requested last video sync");
                        context.runOnUiThread(
                                () -> context.uploadLastVideoToLeader()
                        );
                    });

            clientRpcs.put(
                    SyncConstants.METHOD_MSG_OFFSET_UPDATED,
                    payload ->
                            context.runOnUiThread(
                                    () ->
                                            statusView.setText(
                                                    String.format(
                                                            "从机 %s\n已同步至主机 %s",
                                                            softwareSync.getName(), softwareSync.getLeaderAddress()))));
            softwareSync = new SoftwareSyncClient(name, localAddress, leaderAddress, clientRpcs);
        }

        if (isLeader) {
            final String ipStr = (localAddress != null && !localAddress.isLoopbackAddress())
                    ? localAddress.getHostAddress() : "单机";
            context.runOnUiThread(
                    () -> {
                        statusView.setText("主机：" + softwareSync.getName() + " (" + ipStr + ")");
                        statusView.setTextColor(Color.rgb(0, 139, 0)); // Dark green.
                    });
        } else {
            context.runOnUiThread(
                    () -> {
                        statusView.setText("从机：" + softwareSync.getName());
                        statusView.setTextColor(Color.rgb(0, 0, 139)); // Dark blue.
                    });
        }
    }

    /**
     * Show the number of connected clients on the leader status UI.
     *
     * <p>If the number of clients doesn't equal TOTAL_NUM_CLIENTS, show as bright red.
     */
    private void updateClientsUI() {
        SoftwareSyncLeader leader = ((SoftwareSyncLeader) softwareSync);
        final int clientCount = leader.getClients().size();
        context.runOnUiThread(
                () -> {
                    StringBuilder msg = new StringBuilder();
                    msg.append(
                            String.format("主机 %s：已连接 %d 台从机\n", softwareSync.getName(), clientCount));
                    for (Entry<InetAddress, ClientInfo> entry : leader.getClients().entrySet()) {
                        ClientInfo client = entry.getValue();
                        if (client.syncAccuracy() == 0) {
                            msg.append(String.format("-从机 %s：同步中...\n", client.name()));
                        } else {
                            msg.append(
                                    String.format(
                                            "-从机 %s：同步误差 %.2f ms\n", client.name(), client.syncAccuracy() / 1e6));
                        }
                    }
                    statusView.setText(msg.toString());
                });
    }

    @Override
    public void close() {
        Log.w(TAG, "close SoftwareSyncController");
        lanDiscoveryHelper.close();
        if (softwareSync != null) {
            try {
                softwareSync.close();
            } catch (IOException e) {
                throw new IllegalStateException("Error closing SoftwareSync", e);
            }
            softwareSync = null;
        }
    }

    public String getLocalIpString() {
        if (localIpAddress != null && !localIpAddress.isLoopbackAddress()) {
            return localIpAddress.getHostAddress();
        }
        return "未连接";
    }

    public String getLatencyDisplayText() {
        if (softwareSync == null) {
            return "--";
        }
        if (isLeader && softwareSync instanceof SoftwareSyncLeader) {
            Map<InetAddress, ClientInfo> clients = ((SoftwareSyncLeader) softwareSync).getClients();
            if (clients.isEmpty()) {
                return "等待从机";
            }
            double sumMs = 0;
            int count = 0;
            for (ClientInfo client : clients.values()) {
                if (client.syncAccuracy() > 0) {
                    sumMs += client.syncAccuracy() / 1e6;
                    count++;
                }
            }
            if (count > 0) {
                return String.format(java.util.Locale.getDefault(), "%.2f ms", sumMs / count);
            }
            return "同步中...";
        } else if (!isLeader && softwareSync instanceof SoftwareSyncClient) {
            double rttMs = ((SoftwareSyncClient) softwareSync).getLastRttMs();
            if (rttMs >= 0) {
                return String.format(java.util.Locale.getDefault(), "%.2f ms", rttMs);
            }
            return "连接中...";
        }
        return "--";
    }

    private String lastFourSerial() {
        String serial = Secure.getString(context.getContentResolver(), Secure.ANDROID_ID);
        if (serial.length() <= 4) {
            return serial;
        } else {
            return serial.substring(serial.length() - 4);
        }
    }

    public boolean isLeader() {
        return isLeader;
    }
}

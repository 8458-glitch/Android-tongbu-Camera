package com.googleresearch.capturesync.softwaresync;

import android.util.Log;
import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight UDP broadcast helper so phones on the same Wi-Fi router can auto-discover
 * and pair with the Leader without needing a phone hotspot or Ethernet cable.
 */
public class LanDiscoveryHelper implements Closeable {
  private static final String TAG = "LanDiscoveryHelper";
  public static final int DISCOVERY_PORT = 18888;
  private static final String BEACON_PREFIX = "RECSYNC_LEADER|";

  public static class DiscoveredLeader {
    public final InetAddress address;
    public final String name;

    public DiscoveredLeader(InetAddress address, String name) {
      this.address = address;
      this.name = name;
    }
  }

  private ScheduledExecutorService broadcastExecutor;
  private DatagramSocket broadcastSocket;

  /** Start broadcasting Leader IP every 1 second over LAN UDP broadcast. */
  public synchronized void startBroadcasting(InetAddress localAddress, String leaderName) {
    stopBroadcasting();
    if (localAddress == null || localAddress.isLoopbackAddress()) {
      return;
    }
    try {
      broadcastSocket = new DatagramSocket();
      broadcastSocket.setBroadcast(true);
    } catch (IOException e) {
      Log.w(TAG, "Failed to open broadcast socket", e);
      return;
    }

    final String message = BEACON_PREFIX + localAddress.getHostAddress() + "|" + leaderName;
    final byte[] payload = message.getBytes(StandardCharsets.UTF_8);

    broadcastExecutor = Executors.newSingleThreadScheduledExecutor();
    broadcastExecutor.scheduleAtFixedRate(
        () -> {
          try {
            Set<InetAddress> targets = getBroadcastAddresses();
            for (InetAddress target : targets) {
              DatagramPacket packet =
                  new DatagramPacket(payload, payload.length, target, DISCOVERY_PORT);
              broadcastSocket.send(packet);
            }
          } catch (Exception e) {
            Log.v(TAG, "Broadcast tick error: " + e.getMessage());
          }
        },
        0,
        1000,
        TimeUnit.MILLISECONDS);
    Log.i(TAG, "Started LAN leader broadcast: " + message);
  }

  public synchronized void stopBroadcasting() {
    if (broadcastExecutor != null) {
      broadcastExecutor.shutdownNow();
      broadcastExecutor = null;
    }
    if (broadcastSocket != null) {
      broadcastSocket.close();
      broadcastSocket = null;
    }
  }

  /**
   * Listen on UDP port 18888 for up to timeoutMs to discover an active Leader on the same Wi-Fi.
   * Ignores packets originating from localIp.
   */
  public static DiscoveredLeader discoverLeader(String localIp, int timeoutMs) {
    DatagramSocket socket = null;
    try {
      socket = new DatagramSocket(null);
      socket.setReuseAddress(true);
      socket.setBroadcast(true);
      socket.bind(new InetSocketAddress(DISCOVERY_PORT));
      socket.setSoTimeout(300);

      long deadline = System.currentTimeMillis() + timeoutMs;
      byte[] buf = new byte[256];
      while (System.currentTimeMillis() < deadline) {
        DatagramPacket packet = new DatagramPacket(buf, buf.length);
        try {
          socket.receive(packet);
          String msg =
              new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
          if (msg.startsWith(BEACON_PREFIX)) {
            String[] parts = msg.split("\\|");
            if (parts.length >= 3) {
              String ip = parts[1];
              String name = parts[2];
              if (!ip.equals(localIp) && !"127.0.0.1".equals(ip)) {
                Log.i(TAG, "Discovered LAN Leader: " + name + " @ " + ip);
                return new DiscoveredLeader(InetAddress.getByName(ip), name);
              }
            }
          }
        } catch (SocketTimeoutException ignored) {
          // Continue until deadline.
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "LAN discovery listen error: " + e.getMessage());
    } finally {
      if (socket != null && !socket.isClosed()) {
        socket.close();
      }
    }
    return null;
  }

  private static Set<InetAddress> getBroadcastAddresses() {
    Set<InetAddress> results = new HashSet<>();
    try {
      results.add(InetAddress.getByName("255.255.255.255"));
      for (NetworkInterface intf : Collections.list(NetworkInterface.getNetworkInterfaces())) {
        if (intf == null || !intf.isUp() || intf.isLoopback()) {
          continue;
        }
        for (InterfaceAddress ia : intf.getInterfaceAddresses()) {
          InetAddress bcast = ia.getBroadcast();
          if (bcast != null) {
            results.add(bcast);
          }
        }
      }
    } catch (Exception e) {
      Log.v(TAG, "Error enumerating broadcast addresses: " + e.getMessage());
    }
    return results;
  }

  @Override
  public void close() {
    stopBroadcasting();
  }
}

package com.voicetxt.reader;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Publishes verified DLNA receivers while the SSDP search is still running. */
final class DlnaDiscovery {
    private static final String GROUP = "239.255.255.250";
    private static final int PORT = 1900;
    private static final int[] PROBE_DELAYS = {0, 400, 1200, 2600};
    private static final String[] TARGETS = {
        "urn:schemas-upnp-org:device:MediaRenderer:1",
        "urn:schemas-upnp-org:device:MediaRenderer:2",
        "urn:schemas-upnp-org:service:AVTransport:1",
        "ssdp:all"
    };
    private static final int SCAN_MS = 5500;
    private static final int DESCRIPTION_GRACE_MS = 1300;
    private static final int MAX_LOCATIONS = 48;
    private static final int MAX_RECEIVERS = 24;

    static void scan(Context context, String recentLocation, String recentReceiver,
            BooleanSupplier searching, Consumer<DlnaCast.Device> publish) throws Exception {
        if (!searching.getAsBoolean()) return;
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        Network network = lanNetwork(connectivity);
        WifiManager wifi = context.getSystemService(WifiManager.class);
        WifiManager.MulticastLock lock = wifi == null ? null : wifi.createMulticastLock("reader-dlna-discovery");
        if (lock != null) {
            lock.setReferenceCounted(false);
            lock.acquire();
        }
        ExecutorService workers = Executors.newFixedThreadPool(4, job -> {
            Thread worker = new Thread(job, "dlna-device-description");
            worker.setDaemon(true);
            return worker;
        });
        ExecutorCompletionService<DlnaCast.Device> completed = new ExecutorCompletionService<>(workers);
        Set<Socket> requests = ConcurrentHashMap.newKeySet();
        AtomicBoolean accepting = new AtomicBoolean(true);
        BooleanSupplier active = () -> accepting.get() && searching.getAsBoolean();
        Set<String> locations = new HashSet<>(), receivers = new HashSet<>();
        try (MulticastSocket socket = new MulticastSocket(0)) {
            if (network != null) {
                network.bindSocket(socket);
                LinkProperties link = connectivity.getLinkProperties(network);
                if (link != null && link.getInterfaceName() != null) {
                    try {
                        NetworkInterface iface = NetworkInterface.getByName(link.getInterfaceName());
                        if (iface != null) socket.setNetworkInterface(iface);
                    } catch (SocketException ignored) {
                        // Android has already bound the socket to the selected network.
                    }
                }
            }
            socket.setTimeToLive(2);
            socket.setSoTimeout(100);
            InetAddress multicast = InetAddress.getByName(GROUP);
            int pending = 0;
            if (!recentLocation.isEmpty() && !recentReceiver.isEmpty()) {
                completed.submit(() -> {
                    DlnaCast.Device device = fetch(recentLocation, network, requests, active);
                    return device != null && recentReceiver.equals(device.key) ? device : null;
                });
                pending++;
            }

            long started = SystemClock.elapsedRealtime();
            int round = 0;
            byte[] buffer = new byte[16384];
            DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
            while (searching.getAsBoolean() && receivers.size() < MAX_RECEIVERS) {
                Future<DlnaCast.Device> result;
                while (receivers.size() < MAX_RECEIVERS && (result = completed.poll()) != null) {
                    pending--;
                    DlnaCast.Device device = result.get();
                    if (device != null && searching.getAsBoolean() && receivers.add(device.key)) publish.accept(device);
                }

                long elapsed = SystemClock.elapsedRealtime() - started;
                if (elapsed >= SCAN_MS) {
                    if (pending == 0 || elapsed >= SCAN_MS + DESCRIPTION_GRACE_MS) break;
                    Thread.sleep(40);
                    continue;
                }
                if (round < PROBE_DELAYS.length && elapsed >= PROBE_DELAYS[round]) {
                    // Ask directly for media renderers before soliciting every UPnP device.
                    sendProbes(socket, multicast, round >= 2);
                    round++;
                }

                try {
                    reply.setLength(buffer.length);
                    socket.receive(reply);
                    String response = new String(reply.getData(), reply.getOffset(), reply.getLength(), StandardCharsets.UTF_8);
                    String location = DlnaCast.ssdpLocation(response);
                    if (location != null && locations.size() < MAX_LOCATIONS && locations.add(location)) {
                        completed.submit(() -> fetch(location, network, requests, active));
                        pending++;
                    }
                } catch (SocketTimeoutException ignored) {
                    // Check completed device descriptions before waiting for another datagram.
                }
            }
            Log.i("ReaderDlna", "Discovery descriptions=" + locations.size() + " receivers=" + receivers.size());
        } finally {
            accepting.set(false);
            workers.shutdownNow();
            for (Socket request : requests) {
                try { request.close(); } catch (IOException ignored) {}
            }
            if (lock != null && lock.isHeld()) lock.release();
        }
    }

    private static void sendProbes(MulticastSocket socket, InetAddress multicast, boolean broad) throws IOException {
        int count = broad ? TARGETS.length : TARGETS.length - 1;
        for (int i = 0; i < count; i++) {
            byte[] request = ("M-SEARCH * HTTP/1.1\r\nHOST: " + GROUP + ":" + PORT +
                    "\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: " + TARGETS[i] + "\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII);
            socket.send(new DatagramPacket(request, request.length, multicast, PORT));
        }
    }

    private static DlnaCast.Device fetch(String location, Network network, Set<Socket> requests,
            BooleanSupplier active) {
        if (!active.getAsBoolean()) return null;
        try {
            URL url = new URL(location);
            InetAddress address = DlnaCast.localAddress(url, network);
            try (Socket socket = network == null ? new Socket() : network.getSocketFactory().createSocket()) {
                requests.add(socket);
                try {
                    if (!active.getAsBoolean()) return null;
                    byte[] description = DlnaCast.localRequest(socket, url, address, "GET", null, null, 1200, 1400);
                    if (!active.getAsBoolean()) return null;
                    return DlnaCast.describe(url, description, address, network);
                } finally {
                    requests.remove(socket);
                }
            }
        } catch (Exception failure) {
            if (active.getAsBoolean()) Log.d("ReaderDlna", "Skipped a device description", failure);
            return null;
        }
    }

    private static Network lanNetwork(ConnectivityManager connectivity) {
        if (connectivity == null) return null;
        Network active = connectivity.getActiveNetwork();
        NetworkCapabilities capabilities = active == null ? null : connectivity.getNetworkCapabilities(active);
        if (capabilities != null && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return active;
        Network ethernet = null;
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities candidate = connectivity.getNetworkCapabilities(network);
            if (candidate == null || candidate.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
            if (candidate.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return network;
            if (candidate.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) ethernet = network;
        }
        return ethernet;
    }

    private DlnaDiscovery() {}
}

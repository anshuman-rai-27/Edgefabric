package com.epam.edgefabric.cache_node_service.swim.transport;


import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.model.SwimMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.function.BiConsumer;

@Component
public class UdpTransport {

    private static final Logger log = LoggerFactory.getLogger(UdpTransport.class);

    private static final int RECEIVE_BUFFER_SIZE = 4096;

    private static final int SOCKET_TIMEOUT_MS = 1000;

    private final SwimConfig config;
    private final MessageCodec codec;

    private DatagramSocket socket;
    private Thread receiveThread;
    private volatile boolean running = false;

    private BiConsumer<SwimMessage, InetSocketAddress> messageListener;


    public UdpTransport(SwimConfig config, MessageCodec codec) {
        this.config = config;
        this.codec = codec;
    }


    public void setMessageListener(
            BiConsumer<SwimMessage, InetSocketAddress> listener) {
        this.messageListener = listener;
    }

    public void start() {
        if (running) {
            log.warn("UdpTransport already running");
            return;
        }

        try {
            InetAddress bindAddr = InetAddress.getByName(config.getBindAddress());
            socket = new DatagramSocket(config.getSwimPort(), bindAddr);
            socket.setSoTimeout(SOCKET_TIMEOUT_MS);
            running = true;

            // Resolve the advertise address exactly once at startup.
            // bindAddress is kept unchanged — it is only used for socket binding.
            // advertiseAddress is what gets shared with peers (JoinRequest, gossip).
            resolveAdvertiseAddress(bindAddr);

            receiveThread = new Thread(this::receiveLoop, "swim-udp-receiver");
            receiveThread.setDaemon(true);
            receiveThread.start();

            log.info("UDP transport started — bind={}:{}, advertise={}",
                    config.getBindAddress(), config.getSwimPort(),
                    config.getAdvertiseAddress());

        } catch (IOException | SecurityException e) {
            throw new IllegalStateException(
                    String.format("UDP transport startup failed on %s:%d",
                            config.getBindAddress(), config.getSwimPort()),
                    e);
        }
    }

    /**
     * Resolves the address that this node advertises to peers.
     * Rules (in priority order):
     *  1. swim.advertise-address is explicitly configured → resolve that hostname/IP to a numeric IP.
     *  2. bindAddress is a specific hostname/IP (not 0.0.0.0) → resolve it to a numeric IP.
     *  3. bindAddress is 0.0.0.0 (any-local) → auto-detect the primary non-loopback IP
     *     using a non-transmitting DatagramSocket routing trick.
     */
    private void resolveAdvertiseAddress(InetAddress bindAddr) throws IOException {
        String configured = config.getAdvertiseAddress();

        String resolved;
        if (configured != null && !configured.isBlank()) {
            // Explicit advertise address configured — resolve hostname to IP
            resolved = InetAddress.getByName(configured).getHostAddress();
            log.info("SWIM advertise address (explicit): {} -> {}", configured, resolved);
        } else if (!bindAddr.isAnyLocalAddress()) {
            // Specific bind address — use its resolved IP
            resolved = bindAddr.getHostAddress();
            log.info("SWIM advertise address (from bind): {} -> {}", config.getBindAddress(), resolved);
        } else {
            // 0.0.0.0 — auto-detect primary outbound IP
            resolved = detectPrimaryAddress();
            log.info("SWIM advertise address (auto-detected from 0.0.0.0): {}", resolved);
        }

        config.setAdvertiseAddress(resolved);
    }

    /**
     * Detects the primary non-loopback outbound IP by opening a non-transmitting
     * UDP socket and checking which local address the OS selects for routing.
     * No actual network traffic is sent.
     */
    private String detectPrimaryAddress() throws IOException {
        String detectionHost = config.getRouteDetectionHost();
        if (detectionHost == null || detectionHost.isBlank()) {
            throw new IllegalStateException(
                "swim.route-detection-host is not configured. Set it in application.properties.");
        }
        try (DatagramSocket probe = new DatagramSocket()) {
            probe.connect(InetAddress.getByName(detectionHost), 53);
            String ip = probe.getLocalAddress().getHostAddress();
            probe.disconnect();
            return ip;
        }
    }

    public void stop() {
        running = false;

        if (socket != null && !socket.isClosed()) {
            socket.close();
        }

        if (receiveThread != null) {
            try {
                receiveThread.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        log.info("UDP transport stopped");
    }

    public void send(String address, int port, SwimMessage message) {
        if (!running || socket == null || socket.isClosed()) {
            log.warn("Cannot send — UDP transport not running");
            return;
        }

        try {
            byte[] data = codec.encode(message);
            if (data.length==0) {
                log.error("Failed to encode message, skipping send");
                return;
            }

            InetAddress destAddr = InetAddress.getByName(address);
            DatagramPacket packet = new DatagramPacket(
                    data, data.length, destAddr, port);

            socket.send(packet);

            log.trace("Sent {} to {}:{} ({} bytes, seq={})",
                    message.getType(), address, port,
                    data.length, message.getSequenceNumber());

        } catch (IOException | IllegalArgumentException e) {
            log.error("Failed to send {} to {}:{}",
                    message.getType(), address, port, e);
        }
    }

    private void receiveLoop() {
        log.info("UDP receive loop started");
        byte[] buffer = new byte[RECEIVE_BUFFER_SIZE];

        while (running) {
            processReceiveIteration(buffer);
        }

        log.info("UDP receive loop stopped");
    }

    private void processReceiveIteration(byte[] buffer) {
        try {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            socket.receive(packet);

            InetSocketAddress senderAddr = new InetSocketAddress(
                    packet.getAddress(), packet.getPort());

            SwimMessage message = codec.decode(
                    packet.getData(), packet.getOffset(), packet.getLength());

            if (message == null) {
                log.warn("Received undecipherable packet from {}", senderAddr);
                return;
            }

            log.trace("Received {} from {} (seq={})",
                    message.getType(), senderAddr, message.getSequenceNumber());

            dispatchMessage(message, senderAddr);

        } catch (SocketTimeoutException e) {
            handleReceiveTimeout();
        } catch (IOException | RuntimeException e) {
            handleReceiveError(e);
        }
    }

    private void handleReceiveTimeout() {
        if (!running && log.isTraceEnabled()) {
            log.trace("UDP receive timeout while transport is stopping");
        }
    }

    private void dispatchMessage(SwimMessage message, InetSocketAddress senderAddr) {
        if (messageListener == null) {
            return;
        }

        try {
            messageListener.accept(message, senderAddr);
        } catch (RuntimeException e) {
            log.error("Error in message listener processing {} from {}",
                    message.getType(), senderAddr, e);
        }
    }

    private void handleReceiveError(Exception e) {
        if (!running) {
            return;
        }

        log.error("Error in UDP receive loop", e);
        pauseAfterReceiveError();
    }

    private void pauseAfterReceiveError() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    public boolean isRunning() {
        return running;
    }
}


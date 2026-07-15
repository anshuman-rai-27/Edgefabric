package com.epam.edgefabric.cache_node_service.swim.transport;

import com.epam.edgefabric.cache_node_service.swim.config.SwimConfig;
import com.epam.edgefabric.cache_node_service.swim.model.SwimMessage;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UdpTransportTest {

    private static final int TEST_PORT    = 19876;
    private static final String BIND_ADDR = "127.0.0.1";

    @Mock private SwimConfig   config;
    @Mock private MessageCodec codec;

    private UdpTransport transport;

    @BeforeEach
    void setUp() {
        lenient().when(config.getBindAddress()).thenReturn(BIND_ADDR);
        lenient().when(config.getSwimPort()).thenReturn(TEST_PORT);
        // advertiseAddress null → resolveAdvertiseAddress derives it from bindAddress
        lenient().when(config.getAdvertiseAddress()).thenReturn(null);
        transport = new UdpTransport(config, codec);
    }

    @AfterEach
    void tearDown() {
        if (transport.isRunning()) {
            transport.stop();
        }
    }

    @Test
    void isRunning_shouldReturnFalse_beforeStart() {
        assertFalse(transport.isRunning());
    }

    @Test
    void isRunning_shouldReturnTrue_afterStart() {
        transport.start();
        assertTrue(transport.isRunning());
    }

    @Test
    void isRunning_shouldReturnFalse_afterStop() {
        transport.start();
        transport.stop();
        assertFalse(transport.isRunning());
    }

    @Test
    void start_shouldBeIdempotent_whenCalledTwice() {
        transport.start();
        transport.start(); // second call is a no-op (running guard)

        assertTrue(transport.isRunning());
        // getSwimPort() called exactly twice per start(): socket bind + log.info
        verify(config, times(2)).getSwimPort();
    }

    @Test
    void start_shouldThrow_whenBindAddressIsInvalid() {
        when(config.getBindAddress()).thenReturn("999.999.999.999");
        when(config.getSwimPort()).thenReturn(TEST_PORT);

        assertThrows(IllegalStateException.class, () -> transport.start());
        assertFalse(transport.isRunning());
    }

    @Test
    void start_shouldThrow_whenPortAlreadyInUse() {
        transport.start();

        UdpTransport second = new UdpTransport(config, codec);
        assertThrows(IllegalStateException.class, second::start);
        assertFalse(second.isRunning());
    }

    @Test
    void stop_shouldBeNoOp_whenNotStarted() {
        assertDoesNotThrow(() -> transport.stop());
        assertFalse(transport.isRunning());
    }

    @Test
    void stop_shouldStopReceiveThread() {
        transport.start();
        assertTrue(transport.isRunning(), "Transport should be running before stop");

        // Capture the exact thread instance before stopping
        Thread receiveThread = (Thread) ReflectionTestUtils.getField(transport, "receiveThread");
        assertNotNull(receiveThread);
        assertTrue(receiveThread.isAlive(), "Receive thread should be alive before stop");

        transport.stop();

        assertFalse(transport.isRunning());
        // Poll the exact thread instance — no ambiguity from other tests' threads
        Awaitility.await()
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(10))
                .until(() -> !receiveThread.isAlive());
    }

    @Test
    void stop_shouldBeIdempotent_whenCalledTwice() {
        transport.start();
        transport.stop();

        assertDoesNotThrow(() -> transport.stop());
        assertFalse(transport.isRunning());
    }

    @Test
    void send_shouldNotCallCodec_whenTransportNotRunning() {
        SwimMessage msg = SwimMessage.createPing(1L, "node-1", BIND_ADDR, TEST_PORT, List.of());

        transport.send(BIND_ADDR, TEST_PORT, msg); // not started

        verify(codec, never()).encode(any());
    }

    @Test
    void send_shouldSkip_whenCodecReturnsEmptyBytes() {
        when(codec.encode(any())).thenReturn(new byte[0]);
        SwimMessage msg = SwimMessage.createPing(1L, "node-1", BIND_ADDR, TEST_PORT, List.of());

        transport.start();
        transport.send(BIND_ADDR, TEST_PORT, msg);

        verify(codec, times(1)).encode(msg);
        assertTrue(transport.isRunning());
    }

    @Test
    void send_shouldEncodeMessage_whenTransportRunning() {
        byte[] encoded = "{\"type\":\"PING\"}".getBytes();
        when(codec.encode(any())).thenReturn(encoded);
        SwimMessage msg = SwimMessage.createPing(1L, "node-1", BIND_ADDR, TEST_PORT, List.of());

        transport.start();
        transport.send(BIND_ADDR, TEST_PORT, msg);

        verify(codec).encode(msg);
        assertTrue(transport.isRunning());
    }

    @Test
    void send_shouldNotCrash_onIOException() {
        when(codec.encode(any())).thenReturn("{\"type\":\"PING\"}".getBytes());
        SwimMessage msg = SwimMessage.createPing(1L, "node-1", BIND_ADDR, TEST_PORT, List.of());

        transport.start();

        assertDoesNotThrow(() -> transport.send("192.0.2.1", 9999, msg));
        assertTrue(transport.isRunning());
    }

    @Test
    void send_shouldNotCrash_onInvalidAddress() {
        when(codec.encode(any())).thenReturn("{\"type\":\"PING\"}".getBytes());
        SwimMessage msg = SwimMessage.createPing(1L, "node-1", BIND_ADDR, TEST_PORT, List.of());

        transport.start();
        assertDoesNotThrow(() -> transport.send("$$not-a-valid-host$$", 9999, msg));
        assertTrue(transport.isRunning());
    }

    @Test
    void messageListener_shouldNotCrash_whenListenerIsNull() {
        byte[] encoded = "{\"type\":\"ACK\"}".getBytes();
        SwimMessage msg = SwimMessage.createAck(1L, "node-1", BIND_ADDR, TEST_PORT + 2, List.of());

        // AtomicInteger tracks decode() calls made by the receive thread
        AtomicInteger decodeCount = new AtomicInteger(0);
        when(codec.encode(any())).thenReturn(encoded);
        when(codec.decode(any(), anyInt(), anyInt())).thenAnswer(inv -> {
            decodeCount.incrementAndGet(); // thread-safe signal
            return msg;
        });

        // No listener set
        transport.start();

        SwimConfig senderConfig = mock(SwimConfig.class);
        when(senderConfig.getBindAddress()).thenReturn(BIND_ADDR);
        when(senderConfig.getSwimPort()).thenReturn(TEST_PORT + 2);
        UdpTransport sender = new UdpTransport(senderConfig, codec);
        sender.start();

        assertDoesNotThrow(() -> sender.send(BIND_ADDR, TEST_PORT, msg));

        // Wait until the receive thread has decoded at least one packet
        Awaitility.await()
                .atMost(Duration.ofSeconds(2))
                .pollInterval(Duration.ofMillis(10))
                .until(() -> decodeCount.get() > 0);

        sender.stop();
        assertTrue(transport.isRunning(), "Transport must stay alive with no listener");
    }

    @Test
    void messageListener_shouldNotInvokeListener_whenDecodedMessageIsNull() {
        byte[] encoded = "bytes".getBytes();

        // AtomicInteger signals when decode() was called by the receive thread
        AtomicInteger decodeCount = new AtomicInteger(0);
        when(codec.encode(any())).thenReturn(encoded);
        when(codec.decode(any(), anyInt(), anyInt())).thenAnswer(inv -> {
            decodeCount.incrementAndGet();
            return null; // simulate undecodable packet
        });

        List<SwimMessage> received = new CopyOnWriteArrayList<>();
        transport.setMessageListener((m, addr) -> received.add(m));
        transport.start();

        SwimConfig senderConfig = mock(SwimConfig.class);
        when(senderConfig.getBindAddress()).thenReturn(BIND_ADDR);
        when(senderConfig.getSwimPort()).thenReturn(TEST_PORT + 3);
        UdpTransport sender = new UdpTransport(senderConfig, codec);
        sender.start();

        SwimMessage dummy = SwimMessage.createPing(1L, "node-1", BIND_ADDR, TEST_PORT, List.of());
        sender.send(BIND_ADDR, TEST_PORT, dummy);

        // Wait until the receive thread actually processed the packet
        Awaitility.await()
                .atMost(Duration.ofSeconds(2))
                .pollInterval(Duration.ofMillis(10))
                .until(() -> decodeCount.get() > 0);

        sender.stop();
        assertTrue(received.isEmpty(), "Listener must not be called when decode returns null");
        assertTrue(transport.isRunning());
    }

}

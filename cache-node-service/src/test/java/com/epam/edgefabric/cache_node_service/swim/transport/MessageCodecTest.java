package com.epam.edgefabric.cache_node_service.swim.transport;

import com.epam.edgefabric.cache_node_service.swim.model.MemberState;
import com.epam.edgefabric.cache_node_service.swim.model.MemberUpdate;
import com.epam.edgefabric.cache_node_service.swim.model.SwimMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("MessageCodec Tests")
class MessageCodecTest {

    private MessageCodec codec;

    @BeforeEach
    void setUp() {
        codec = new MessageCodec(new ObjectMapper());
    }

    @Test
    @DisplayName("Encode and decode preserves all message fields")
    void testEncodeAndDecodeRoundTrip() {
        MemberUpdate update = new MemberUpdate("node-2", "10.0.0.2", 7947, 8081, MemberState.SUSPECT, 3);
        SwimMessage original = SwimMessage.createPing(42L, "node-1", "10.0.0.1", 7946, List.of(update));

        byte[] encoded = codec.encode(original);
        assertNotNull(encoded, "Encoded data should not be null");
        assertTrue(encoded.length > 0, "Encoded data should have content");

        SwimMessage decoded = codec.decode(encoded);
        assertNotNull(decoded, "Decoded message should not be null");
        assertEquals(SwimMessage.Type.PING, decoded.getType());
        assertEquals(42L, decoded.getSequenceNumber());
        assertEquals("node-1", decoded.getSenderNodeId());
        assertEquals("10.0.0.1", decoded.getSenderAddress());
        assertEquals(7946, decoded.getSenderSwimPort());
        assertEquals(1, decoded.getPiggyback().size());
        
        MemberUpdate decodedUpdate = decoded.getPiggyback().getFirst();
        assertEquals("node-2", decodedUpdate.getNodeId());
        assertEquals("10.0.0.2", decodedUpdate.getAddress());
        assertEquals(7947, decodedUpdate.getSwimPort());
        assertEquals(8081, decodedUpdate.getHttpPort());
        assertEquals(MemberState.SUSPECT, decodedUpdate.getState());
        assertEquals(3, decodedUpdate.getIncarnation());
    }

    @Test
    @DisplayName("Encode ACK message with null piggyback")
    void testEncodeAckWithNullPiggyback() {
        SwimMessage ack = SwimMessage.createAck(10L, "node-1", "10.0.0.1", 7946, null);

        byte[] encoded = codec.encode(ack);
        assertNotNull(encoded);
        assertTrue(encoded.length > 0);

        SwimMessage decoded = codec.decode(encoded);
        assertNotNull(decoded);
        assertEquals(SwimMessage.Type.ACK, decoded.getType());
        assertEquals(10L, decoded.getSequenceNumber());
        assertTrue(decoded.getPiggyback().isEmpty());
    }

    @Test
    @DisplayName("Encode PING_REQ with target member details")
    void testEncodePingReqWithTarget() {
        MemberUpdate target = new MemberUpdate("node-3", "10.0.0.3", 7948, 8082, MemberState.ALIVE, 1);
        SwimMessage pingReq = SwimMessage.createPingReq(20L, "node-1", "10.0.0.1", 7946, target.toMember(), List.of());

        byte[] encoded = codec.encode(pingReq);
        assertNotNull(encoded);

        SwimMessage decoded = codec.decode(encoded);
        assertNotNull(decoded);
        assertEquals(SwimMessage.Type.PING_REQ, decoded.getType());
        assertEquals(20L, decoded.getSequenceNumber());
        assertEquals("node-3", decoded.getTargetNodeId());
        assertEquals("10.0.0.3", decoded.getTargetAddress());
        assertEquals(7948, decoded.getTargetSwimPort());
        assertEquals("10.0.0.1", decoded.getRequesterAddress());
        assertEquals(7946, decoded.getRequesterSwimPort());
    }

    @Test
    @DisplayName("Decode with offset and length parameters")
    void testDecodeWithOffsetAndLength() {
        SwimMessage msg = SwimMessage.createAck(5L, "node-1", "10.0.0.1", 7946, List.of());
        byte[] data = codec.encode(msg);

        byte[] padded = new byte[data.length + 10];
        System.arraycopy(data, 0, padded, 5, data.length);

        SwimMessage decoded = codec.decode(padded, 5, data.length);
        assertNotNull(decoded);
        assertEquals(5L, decoded.getSequenceNumber());
        assertEquals(SwimMessage.Type.ACK, decoded.getType());
    }

    @Test
    @DisplayName("Decode corrupted data returns null")
    void testDecodeCorruptedData() {
        byte[] garbage = "not-valid-json{{{".getBytes();

        SwimMessage result = codec.decode(garbage, 0, garbage.length);

        assertNull(result, "Corrupted data should result in null");
    }

    @Test
    @DisplayName("Decode with empty data returns null")
    void testDecodeEmptyData() {
        byte[] empty = new byte[0];
        SwimMessage result = codec.decode(empty);
        assertNull(result);
    }

    @Test
    @DisplayName("Decode convenience overload delegates to main method")
    void testDecodeConvenienceOverload() {
        SwimMessage msg = SwimMessage.createPing(100L, "node-1", "10.0.0.1", 7946, Collections.emptyList());
        byte[] encoded = codec.encode(msg);

        SwimMessage decoded = codec.decode(encoded);
        assertNotNull(decoded);
        assertEquals(100L, decoded.getSequenceNumber());
    }

    @Test
    @DisplayName("Encode message with large piggyback list")
    void testEncodeWithLargePiggybackList() {
        List<MemberUpdate> piggyback = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            piggyback.add(new MemberUpdate("node-" + i, "10.0.0." + i, 7946 + i, 8080 + i, MemberState.ALIVE, i));
        }
        SwimMessage msg = SwimMessage.createPing(1L, "node-1", "10.0.0.1", 7946, piggyback);

        byte[] encoded = codec.encode(msg);
        assertNotNull(encoded);
        assertTrue(encoded.length > 0);

        SwimMessage decoded = codec.decode(encoded);
        assertNotNull(decoded);
        assertEquals(10, decoded.getPiggyback().size());
    }

    @Test
    @DisplayName("Encode oversized message still returns data")
    void testEncodeOversizedMessage() {
        String bigNodeId = "long-node-id-".repeat(200);
        SwimMessage msg = SwimMessage.createPing(1L, bigNodeId, "10.0.0.1", 7946, List.of());

        byte[] encoded = codec.encode(msg);
        assertNotNull(encoded);
        assertTrue(encoded.length > 0);
    }

    @Test
    @DisplayName("Message with all state types encodes/decodes correctly")
    void testEncodeDecodeAllMemberStates() {
        for (MemberState state : MemberState.values()) {
            MemberUpdate update = new MemberUpdate("node-test", "10.0.0.1", 7947, 8081, state, 1);
            SwimMessage msg = SwimMessage.createPing(1L, "node-1", "10.0.0.1", 7946, List.of(update));

            byte[] encoded = codec.encode(msg);
            SwimMessage decoded = codec.decode(encoded);

            assertNotNull(decoded);
            assertEquals(state, decoded.getPiggyback().getFirst().getState());
        }
    }

    @Test
    @DisplayName("MAX_PACKET_SIZE constant is 1200")
    void testMaxPacketSizeConstant() {
        assertEquals(1200, MessageCodec.MAX_PACKET_SIZE);
    }

    @Test
    @DisplayName("Constructor initializes ObjectMapper correctly")
    void testConstructorInitialization() {
        ObjectMapper mapper = new ObjectMapper();
        MessageCodec testCodec = new MessageCodec(mapper);

        assertNotNull(testCodec);
        Object mapperField = ReflectionTestUtils.getField(testCodec, "objectMapper");
        assertSame(mapper, mapperField);
    }

    @Test
    @DisplayName("Decode with invalid offset")
    void testDecodeWithInvalidOffset() {
        SwimMessage msg = SwimMessage.createAck(1L, "node-1", "10.0.0.1", 7946, List.of());
        byte[] data = codec.encode(msg);

        assertNull(codec.decode(data, data.length, 1), "Invalid offset should return null");
    }

    @Test
    @DisplayName("Encode message with multiple piggyback updates for different nodes")
    void testEncodeWithMultipleDifferentNodes() {
        List<MemberUpdate> piggyback = List.of(
            new MemberUpdate("node-2", "10.0.0.2", 7947, 8081, MemberState.ALIVE, 1),
            new MemberUpdate("node-3", "10.0.0.3", 7948, 8082, MemberState.SUSPECT, 2),
            new MemberUpdate("node-4", "10.0.0.4", 7949, 8083, MemberState.DEAD, 3)
        );
        SwimMessage msg = SwimMessage.createPing(50L, "node-1", "10.0.0.1", 7946, piggyback);

        byte[] encoded = codec.encode(msg);
        SwimMessage decoded = codec.decode(encoded);

        assertNotNull(decoded);
        assertEquals(3, decoded.getPiggyback().size());
        assertEquals(MemberState.ALIVE, decoded.getPiggyback().get(0).getState());
        assertEquals(MemberState.SUSPECT, decoded.getPiggyback().get(1).getState());
        assertEquals(MemberState.DEAD, decoded.getPiggyback().get(2).getState());
    }

    @Test
    @DisplayName("Encode with special characters in node IDs")
    void testEncodeWithSpecialCharacters() {
        MemberUpdate update = new MemberUpdate("node@#$%", "192.168.1.1", 7947, 8081, MemberState.ALIVE, 1);
        SwimMessage msg = SwimMessage.createPing(1L, "sender-node!", "192.168.1.2", 7946, List.of(update));

        byte[] encoded = codec.encode(msg);
        SwimMessage decoded = codec.decode(encoded);

        assertNotNull(decoded);
        assertEquals("node@#$%", decoded.getPiggyback().getFirst().getNodeId());
        assertEquals("sender-node!", decoded.getSenderNodeId());
    }
}


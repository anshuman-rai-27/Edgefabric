package com.epam.edgefabric.cache_node_service.swim.transport;

import com.epam.edgefabric.cache_node_service.swim.model.SwimMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class MessageCodec {

    private static final Logger log = LoggerFactory.getLogger(MessageCodec.class);


    public static final int MAX_PACKET_SIZE = 1200;

    private final ObjectMapper objectMapper;

    public MessageCodec(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public byte[] encode(SwimMessage message) {
        try {
            byte[] data = objectMapper.writeValueAsBytes(message);
            if (data.length > MAX_PACKET_SIZE) {
                log.warn("Encoded message size {} exceeds max packet size {}. Reduce piggyback entries. Message type: {}",
                        data.length, MAX_PACKET_SIZE, message.getType());
            }
            return data;
        } catch (Exception e) {
            log.error("Failed to encode SWIM message: {}", message, e);
            return new byte[0];
        }
    }

    public SwimMessage decode(byte[] data, int offset, int length) {
        try {
            return objectMapper.readValue(data, offset, length, SwimMessage.class);
        } catch (Exception e) {
            log.error("Failed to decode SWIM message ({} bytes)", length, e);
            return null;
        }
    }


    public SwimMessage decode(byte[] data) {
        return decode(data, 0, data.length);
    }
}

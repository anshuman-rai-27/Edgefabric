package com.epam.edgefabric.loadbalancer.dto;

import com.epam.edgefabric.common.dto.RegisteredCacheNodeResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RegisteredCacheNodeResponseTest {

    @Test
    @DisplayName("Should create response with all fields")
    void shouldCreateResponseWithAllFields() {

        RegisteredCacheNodeResponse response = new RegisteredCacheNodeResponse("node-1", "localhost", 8081);

        assertEquals("node-1", response.getNodeId());
        assertEquals("localhost", response.getHost());
        assertEquals(8081, response.getPort());
    }


    @Test
    @DisplayName("Should generate registered cache node with different host and port")
    void shouldGenerateIpAddressWithDifferentValues() {
        RegisteredCacheNodeResponse response = new RegisteredCacheNodeResponse("node-2", "192.168.1.100", 9090);

        assertEquals("192.168.1.100:9090", response.getHost() +":"+ response.getPort());
    }
}
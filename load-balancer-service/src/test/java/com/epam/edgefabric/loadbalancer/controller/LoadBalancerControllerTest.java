package com.epam.edgefabric.loadbalancer.controller;

import com.epam.edgefabric.common.dto.RegisteredCacheNodeResponse;
import com.epam.edgefabric.loadbalancer.exception.CacheOperationException;
import com.epam.edgefabric.loadbalancer.exception.CacheValidationException;
import com.epam.edgefabric.loadbalancer.exception.ServiceUnavailableException;
import com.epam.edgefabric.common.model.CacheWriteResult;
import com.epam.edgefabric.common.model.StoredValue;
import com.epam.edgefabric.loadbalancer.service.LoadBalancingService;
import com.epam.edgefabric.loadbalancer.service.NodeQueryService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import static org.springframework.test.web.servlet.result.MockMvcResultHandlers.print;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LoadBalancerControllerTest {

    @Mock
    private LoadBalancingService loadBalancingService;

    @Mock
    private NodeQueryService nodeQueryService;

    @InjectMocks
    private LoadBalancerController controller;

    private MockMvc mockMvc;

    private static final String CLIENT_ID = "client1";
    private static final String CACHE_SPACE = "space1";
    private static final String KEY = "key1";
    private static final String CACHE_KEY = String.join(":", CLIENT_ID, CACHE_SPACE, KEY);

    private static final String CACHE_URI =
            "/cache/{clientId}/{cacheSpace}/{key}";

    private static final String CONTENT_TYPE = MediaType.TEXT_PLAIN_VALUE;

    private static final String HEADER_CONTENT_TYPE = "Content-Type";

    private static final String TEST_VALUE_STRING = "test-value";

    private byte[] testValueBytes;

    private byte[] binaryValue;

    @BeforeEach
    void setUp() {

        MockitoAnnotations.openMocks(this);

        mockMvc =
                MockMvcBuilders
                        .standaloneSetup(controller)
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .build();

        testValueBytes =
                TEST_VALUE_STRING.getBytes(StandardCharsets.UTF_8);

        binaryValue =
                new byte[]{1, 2, 3, 4, 5};
    }


    @Test
    void shouldReturnCreatedWhenValueIsCreated() throws Exception {

        when(loadBalancingService.write(anyString(), any()))
                .thenReturn(CacheWriteResult.CREATED);

        mockMvc.perform(
                        put(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY)
                                .content(testValueBytes)
                                .contentType(CONTENT_TYPE)
                )
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.key").value(CACHE_KEY))
                .andExpect(jsonPath("$.status").value("CREATED"))
                .andExpect(jsonPath("$.message").value("Value created successfully"))
                .andExpect(jsonPath("$.timestamp").exists());

        verify(loadBalancingService, times(1))
                .write(eq(CACHE_KEY), any());
    }


    @Test
    void shouldReturnOkWhenValueIsUpdated() throws Exception {

        when(loadBalancingService.write(anyString(), any()))
                .thenReturn(CacheWriteResult.UPDATED);

        mockMvc.perform(
                        put(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY)
                                .content(testValueBytes)
                                .contentType(CONTENT_TYPE)
                )
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value(CACHE_KEY))
                .andExpect(jsonPath("$.status").value("UPDATED"))
                .andExpect(jsonPath("$.message").value("Value updated successfully"));

        verify(loadBalancingService, times(1))
                .write(eq(CACHE_KEY), any());
    }

    @Test
    void shouldReturnBadRequestWhenValueExceedsMaxSize() throws Exception {

        when(loadBalancingService.write(anyString(), any()))
                .thenThrow(new CacheValidationException("Cache value size exceeds maximum allowed of 2097152 bytes"));

        mockMvc.perform(
                        put(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY)
                                .content(testValueBytes)
                                .contentType(CONTENT_TYPE)
                )
                .andExpect(status().isBadRequest());
    }


    @Test
    void shouldReturnBadRequestWhenValueIsNull() throws Exception {

        when(loadBalancingService.write(anyString(), any()))
                .thenThrow(new CacheValidationException("Cache value and data must not be null"));

        mockMvc.perform(
                        put(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY)
                                .content(testValueBytes)
                                .contentType(CONTENT_TYPE)
                )
                .andExpect(status().isBadRequest());
    }


    @Test
    void shouldReturnServiceUnavailableWhenNoCacheNodeAvailable() throws Exception {

        when(loadBalancingService.write(anyString(), any()))
                .thenThrow(new ServiceUnavailableException("No cache nodes available for key"));

        mockMvc.perform(
                        put(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY)
                                .content(testValueBytes)
                                .contentType(CONTENT_TYPE)
                )
                .andExpect(status().isServiceUnavailable());
    }


    @Test
    void shouldReturnServiceUnavailableWhenWriteQuorumNotMet() throws Exception {

        when(loadBalancingService.write(anyString(), any()))
                .thenThrow(new ServiceUnavailableException("Write quorum not reached for key"));

        mockMvc.perform(
                        put(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY)
                                .content(testValueBytes)
                                .contentType(CONTENT_TYPE)
                )
                .andExpect(status().isServiceUnavailable());
    }


    @Test
    void shouldReturnStoredValueWhenKeyExists() throws Exception {

        StoredValue storedValue = StoredValue.builder()
                .data(testValueBytes)
                .contentType(CONTENT_TYPE)
                .build();

        when(loadBalancingService.read(anyString()))
                .thenReturn(Optional.of(storedValue));

        mockMvc.perform(
                        get(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY)
                )
                .andExpect(status().isOk())
                .andExpect(content().bytes(testValueBytes))
                .andExpect(header().string(
                        HEADER_CONTENT_TYPE,
                        CONTENT_TYPE
                ));

        verify(loadBalancingService, times(1))
                .read(CACHE_KEY);
    }


    @Test
    void shouldReturnNotFoundWhenKeyDoesNotExist() throws Exception {

        when(loadBalancingService.read(anyString()))
                .thenReturn(Optional.empty());

        mockMvc.perform(
                        get(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY)
                )
                .andExpect(status().isNotFound())
                .andExpect(content().string("Cache Miss"));
    }


    @Test
    void shouldReturnBinaryDataCorrectly() throws Exception {

        StoredValue storedValue = StoredValue.builder()
                .data(binaryValue)
                .contentType(MediaType.APPLICATION_OCTET_STREAM_VALUE)
                .build();

        when(loadBalancingService.read(anyString()))
                .thenReturn(Optional.of(storedValue));

        mockMvc.perform(
                        get(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY)
                )
                .andExpect(status().isOk())
                .andExpect(content().bytes(binaryValue));
    }

    @Test
    void shouldHandleMultipleReads() throws Exception {

        StoredValue storedValue = StoredValue.builder()
                .data(testValueBytes)
                .contentType(CONTENT_TYPE)
                .build();

        when(loadBalancingService.read(anyString()))
                .thenReturn(Optional.of(storedValue));

        for (int i = 0; i < 3; i++) {

            mockMvc.perform(
                            get(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY)
                    )
                    .andExpect(status().isOk());
        }

        verify(loadBalancingService, times(3))
                .read(anyString());
    }


    @Test
    void shouldReturnServiceUnavailableWhenReadQuorumNotMet() throws Exception {

        when(loadBalancingService.read(anyString()))
                .thenThrow(new ServiceUnavailableException("Read quorum not reached"));

        mockMvc.perform(
                        get(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY)
                )
                .andExpect(status().isServiceUnavailable());
    }



    @Test
    void shouldReturnInternalServerErrorOnUnexpectedException() throws Exception {
        when(loadBalancingService.read(anyString()))
                .thenThrow(new RuntimeException("Unexpected error"));

        mockMvc.perform(get(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void shouldReturnInternalServerErrorOnCacheOperationException() throws Exception {
        when(loadBalancingService.read(anyString()))
                .thenThrow(new CacheOperationException("Cache operation failed"));

        mockMvc.perform(get(CACHE_URI, CLIENT_ID, CACHE_SPACE, KEY))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void shouldReturnRegisteredNodes() throws Exception {
        List<RegisteredCacheNodeResponse> nodes = List.of(
                new RegisteredCacheNodeResponse("node-1", "localhost", 8081),
                new RegisteredCacheNodeResponse("node-2", "localhost", 8082)
        );

        when(nodeQueryService.getRegisteredNodes()).thenReturn(nodes);

        mockMvc.perform(get("/cache/registered-nodes"))
                .andDo(print())
                .andExpect(status().isOk());
    }

    @Test
    void shouldReturnEmptyListWhenNoNodesRegistered() throws Exception {
        when(nodeQueryService.getRegisteredNodes()).thenReturn(List.of());

        mockMvc.perform(get("/cache/registered-nodes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }
}
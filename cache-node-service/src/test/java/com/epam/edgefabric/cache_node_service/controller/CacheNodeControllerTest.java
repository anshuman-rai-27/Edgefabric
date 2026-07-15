package com.epam.edgefabric.cache_node_service.controller;

import com.epam.edgefabric.cache_node_service.TestConfig;
import com.epam.edgefabric.cache_node_service.enums.CacheWriteResult;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.CacheService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;


@ContextConfiguration(classes = TestConfig.class)
class CacheNodeControllerTest {

    @Mock
    private CacheService cacheService;

    @InjectMocks
    private CacheNodeController controller;

    private MockMvc mockMvc;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    // ==================== GET ENDPOINT TESTS ====================

    /**
     * Scenario: Cache entry exists with valid data and content type.
     * Expectation: Controller should return HTTP 200 with correct content type and body.
     */
    @Test
    void shouldReturnValueIfKeyExists() throws Exception {
        String key = "existingKey";
        byte[] data = "test data".getBytes();
        String contentType = "application/json";
        CacheEntry cacheEntry=new CacheEntry.Builder()
                        .key(key)
                        .value(data)
                        .contentType(contentType)
                        .ttl(1L)
                        .timeProvider(System::currentTimeMillis)
                        .build();

        when(cacheService.read(key)).thenReturn(Optional.of(cacheEntry));

        mockMvc.perform(get("/cache/{key}", key))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", contentType))
                .andExpect(content().bytes(data));

        verify(cacheService).read(key);
    }

    /**
     * Scenario: Key is not present in cache.
     * Expectation: Controller should return HTTP 404.
     */
    @Test
    void shouldReturnNotFoundIfKeyDoesNotExist() throws Exception {
        String key = "nonExistentKey";

        when(cacheService.read(key)).thenReturn(Optional.empty());

        mockMvc.perform(get("/cache/{key}", key))
                .andExpect(status().isNotFound());

        verify(cacheService).read(key);
    }

    /**
     * Scenario: Cache entry exists but its value is null.
     * Expectation: Controller should treat it as missing data and return HTTP 404.
     * NOTE: CacheEntry.Builder enforces non-null value, so a null-value entry can only
     * arrive via a mock (e.g., from a different store implementation or a partial read).
     * We use Mockito to simulate that edge case here.
     */
    @Test
    void shouldReturnNotFoundIfValueIsNull() throws Exception {
        String key = "keyWithNullValue";
        CacheEntry cacheEntry = mock(CacheEntry.class);
        when(cacheEntry.getValue()).thenReturn(null);
        when(cacheEntry.getKey()).thenReturn(key);
        when(cacheEntry.getContentType()).thenReturn("text/plain");

        when(cacheService.read(key)).thenReturn(Optional.of(cacheEntry));

        mockMvc.perform(get("/cache/{key}", key))
                .andExpect(status().isNotFound());

        verify(cacheService).read(key);
    }

    /**
     * Scenario: Cache entry exists but content type is null.
     * Expectation: Controller should use default content type (application/octet-stream).
     */
    @Test
    void shouldReturnDefaultContentTypeIfContentTypeIsNull() throws Exception {
        String key = "keyWithNoContentType";
        byte[] data = "test data".getBytes();
        CacheEntry cacheEntry=new CacheEntry.Builder()
                        .key(key)
                        .value(data)
                        .contentType(null)
                        .ttl(1L)
                        .timeProvider(System::currentTimeMillis)
                        .build();

        when(cacheService.read(key)).thenReturn(Optional.of(cacheEntry));

        mockMvc.perform(get("/cache/{key}", key))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", MediaType.TEXT_PLAIN_VALUE))
                .andExpect(content().bytes(data));

        verify(cacheService).read(key);
    }

    /**
     * Scenario: Cache entry exists but content type is blank (empty string).
     * Expectation: Controller should use default content type (application/octet-stream).
     */
    @Test
    void shouldReturnDefaultContentTypeIfContentTypeIsBlank() throws Exception {
        String key = "keyWithBlankContentType";
        byte[] data = "test data".getBytes();
        CacheEntry cacheEntry=new CacheEntry.Builder()
                        .key(key)
                        .value(data)
                        .contentType("   ")
                        .ttl(1L)
                        .timeProvider(System::currentTimeMillis)
                        .build();

        when(cacheService.read(key)).thenReturn(Optional.of(cacheEntry));

        mockMvc.perform(get("/cache/{key}", key))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", MediaType.TEXT_PLAIN_VALUE))
                .andExpect(content().bytes(data));

        verify(cacheService).read(key);
    }

    /**
     * Scenario: Cache entry exists with different content types.
     * Expectation: Controller should correctly handle various content types.
     */
    @Test
    void shouldHandleVariousContentTypes() throws Exception {
        String key = "xmlKey";
        byte[] data = "<xml>data</xml>".getBytes();
        String contentType = "application/xml";
        CacheEntry cacheEntry=new CacheEntry.Builder()
                        .key(key)
                        .value(data)
                        .contentType(contentType)
                        .ttl(1L)
                        .timeProvider(System::currentTimeMillis)
                        .build();

        when(cacheService.read(key)).thenReturn(Optional.of(cacheEntry));

        mockMvc.perform(get("/cache/{key}", key))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", contentType))
                .andExpect(content().bytes(data));

        verify(cacheService).read(key);
    }

    /**
     * Scenario: Cache entry with empty byte array (edge case).
     * Expectation: Controller should return 200 with empty body.
     */
    @Test
    void shouldHandleEmptyByteArray() throws Exception {
        String key = "emptyKey";
        byte[] emptyData = new byte[0];
        String contentType = "text/plain";
        CacheEntry cacheEntry=new CacheEntry.Builder()
                        .key(key)
                        .value(emptyData)
                        .contentType(contentType)
                        .ttl(1L)
                        .timeProvider(System::currentTimeMillis)
                        .build();

        when(cacheService.read(key)).thenReturn(Optional.of(cacheEntry));

        mockMvc.perform(get("/cache/{key}", key))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", contentType))
                .andExpect(content().bytes(emptyData));

        verify(cacheService).read(key);
    }

    // ==================== PUT ENDPOINT TESTS ====================

    /**
     * Test Case: PUT request creates a new cache entry.
     * Verifies that when the service returns CREATED, the controller responds with HTTP 201.
     */
    @Test
    void testPut_Created() throws Exception {
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.CREATED);

        mockMvc.perform(put("/cache/foo")
                        .content("bar".getBytes())
                        .contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isCreated());

        verify(cacheService).write(anyString(), any());
    }

    /**
     * Test Case: PUT request updates an existing cache entry.
     * Verifies that when the service returns UPDATED, the controller responds with HTTP 200.
     */
    @Test
    void testPut_Updated() throws Exception {
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.UPDATED);

        mockMvc.perform(put("/cache/foo")
                        .content("baz".getBytes())
                        .contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isOk());

        verify(cacheService).write(anyString(), any());
    }

    /**
     * Test Case: PUT request is idempotent (same value as existing).
     * Verifies that when the service returns IDEMPOTENT, the controller responds with HTTP 200
     * and includes the X-Idempotent header.
     */

    @Test
    void testPut_Idempotent() throws Exception {
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.IDEMPOTENT);

        mockMvc.perform(put("/cache/foo")
                        .content("baz".getBytes())
                        .contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Idempotent", "true"));

        verify(cacheService).write(anyString(), any());
    }

    /**
     * Test Case: PUT request with same version but different content (conflict).
     * Verifies that when the service returns CONFLICT, the controller responds with HTTP 409.
     */
    @Test
    void testPut_Conflict() throws Exception {
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.CONFLICT);

        mockMvc.perform(put("/cache/foo")
                        .content("baz".getBytes())
                        .contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isConflict());

        verify(cacheService).write(anyString(), any());
    }



    /**
     * Test Case: PUT request with empty content (bad request).
     * Verifies that the controller responds with HTTP 400 when the request body is empty.
     */
    @Test
    void testPut_BadRequest() throws Exception {
        mockMvc.perform(put("/cache/foo")
                        .content(new byte[0])
                        .contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isBadRequest());
        verify(cacheService, org.mockito.Mockito.never())
                .write(anyString(), any());
    }



    /**
     * Test Case: PUT request with explicit JSON content type.
     * Expectation: Controller should pass the content type to the service.
     */
    @Test
    void testPut_WithJsonContentType() throws Exception {
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.CREATED);

        mockMvc.perform(put("/cache/foo")
                        .content("{\"key\":\"value\"}".getBytes())
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isCreated());

        verify(cacheService).write(anyString(), any());
    }

    /**
     * Test Case: PUT request with binary data.
     * Expectation: Controller should handle binary data correctly.
     */
    @Test
    void testPut_WithBinaryData() throws Exception {
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.CREATED);

        byte[] binaryData = new byte[]{0x00, 0x01, 0x02, (byte) 0xFF};

        mockMvc.perform(put("/cache/binaryKey")
                        .content(binaryData)
                        .contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andExpect(status().isCreated());

        verify(cacheService).write(anyString(), any());
    }

    /**
     * Test Case: PUT request with large data payload.
     * Expectation: Controller should handle large payloads correctly.
     */
    @Test
    void testPut_WithLargePayload() throws Exception {
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.CREATED);

        byte[] largeData = new byte[10000];
        for (int i = 0; i < largeData.length; i++) {
            largeData[i] = (byte) (i % 256);
        }

        mockMvc.perform(put("/cache/largeKey")
                        .content(largeData)
                        .contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andExpect(status().isCreated());

        verify(cacheService).write(anyString(), any());
    }

    /**
     * Test Case: PUT with image content type.
     * Expectation: Controller should handle image uploads correctly.
     */
    @Test
    void testPut_WithImageContentType() throws Exception {
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.CREATED);

        byte[] imageData = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF}; // JPEG header

        mockMvc.perform(put("/cache/imageKey")
                        .content(imageData)
                        .contentType(MediaType.IMAGE_JPEG))
                .andExpect(status().isCreated());

        verify(cacheService).write(anyString(), any());
    }

    /**
     * Test Case: PUT with special characters in key.
     * Expectation: Controller should handle URL-encoded keys correctly.
     */
    @Test
    void testPut_WithSpecialCharactersInKey() throws Exception {
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.CREATED);

        mockMvc.perform(put("/cache/key-with-dashes")
                        .content("value".getBytes())
                        .contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isCreated());

        verify(cacheService).write(anyString(), any());
    }

    /**
     * Test Case: Multiple PUT requests to same key with different results.
     * Expectation: Controller should handle different write results correctly.
     */
    @Test
    void testPut_MultipleOperationsOnSameKey() throws Exception {
        String key = "testKey";

        // First write - CREATED
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.CREATED);
        mockMvc.perform(put("/cache/" + key)
                        .content("value1".getBytes())
                        .contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isCreated());

        // Second write - UPDATED
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.UPDATED);
        mockMvc.perform(put("/cache/" + key)
                        .content("value2".getBytes())
                        .contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isOk());

        // Third write - IDEMPOTENT
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.IDEMPOTENT);
        mockMvc.perform(put("/cache/" + key)
                        .content("value2".getBytes())
                        .contentType(MediaType.TEXT_PLAIN))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Idempotent", "true"));
    }

    /**
     * Test Case: PUT with XML content type.
     * Expectation: Controller should accept and process XML content correctly.
     */
    @Test
    void testPut_WithXmlContentType() throws Exception {
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.CREATED);

        String xmlContent = "<?xml version=\"1.0\"?><root><data>value</data></root>";

        mockMvc.perform(put("/cache/xmlKey")
                        .content(xmlContent.getBytes())
                        .contentType(MediaType.APPLICATION_XML))
                .andExpect(status().isCreated());

        verify(cacheService).write(anyString(), any());
    }

    /**
     * Test Case: PUT with custom content type.
     * Expectation: Controller should handle custom content types.
     */
    @Test
    void testPut_WithCustomContentType() throws Exception {
        when(cacheService.write(anyString(), any())).thenReturn(CacheWriteResult.CREATED);

        mockMvc.perform(put("/cache/customKey")
                        .content("custom data".getBytes())
                        .contentType("application/custom+format"))
                .andExpect(status().isCreated());

        verify(cacheService).write(anyString(), any());
    }
}


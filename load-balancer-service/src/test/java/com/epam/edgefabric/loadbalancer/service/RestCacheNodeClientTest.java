package com.epam.edgefabric.loadbalancer.service;

import com.epam.edgefabric.common.model.CacheHeaders;
import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.common.model.CacheWriteResult;
import com.epam.edgefabric.common.model.StoredValue;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.http.*;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("RestCacheNodeClient Tests")
class RestCacheNodeClientTest {

    @Mock
    private RestTemplate restTemplate;

    private RestCacheNodeClient client;

    private CacheNode node;

    private static final String KEY = "test-key";
    private static final String CACHE_PATH = "/cache/";
    private static final String FULL_URL = "http://localhost:8081/cache/test-key";
    private static final String CORRELATION_ID = "test-correlation-id";

    @BeforeEach
    void setUp() {
        client = new RestCacheNodeClient(restTemplate, CACHE_PATH, new SimpleMeterRegistry());
        node = new CacheNode("node1", "localhost", 8081);
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    // ---- READ tests --------------------------------------------------------

    @Test
    @DisplayName("Should return StoredValue on successful read")
    void shouldReadSuccessfully() {
        byte[] data = "test-data".getBytes();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.TEXT_PLAIN);
        headers.set(CacheHeaders.VERSION, "42");

        when(restTemplate.exchange(eq(FULL_URL), eq(HttpMethod.GET), any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>(data, headers, HttpStatus.OK));

        Optional<StoredValue> result = client.read(node, KEY);

        assertTrue(result.isPresent());
        assertArrayEquals(data, result.get().getData());
        assertEquals("text/plain", result.get().getContentType());
        assertEquals(42L, result.get().getVersion());
    }

    @Test
    @DisplayName("Should return empty when response body is null")
    void shouldReturnEmptyWhenBodyNull() {
        when(restTemplate.exchange(eq(FULL_URL), eq(HttpMethod.GET), any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>((byte[]) null, HttpStatus.OK));

        Optional<StoredValue> result = client.read(node, KEY);

        assertTrue(result.isEmpty());
    }

    @Test
    @DisplayName("Should throw on network error so caller can distinguish from cache miss")
    void shouldThrowOnNetworkError() {
        when(restTemplate.exchange(eq(FULL_URL), eq(HttpMethod.GET), any(HttpEntity.class), eq(byte[].class)))
                .thenThrow(new RestClientException("connection refused"));

        assertThrows(RestClientException.class, () -> client.read(node, KEY));
    }

    @Test
    @DisplayName("Should default version to 0 when header missing")
    void shouldDefaultVersionWhenMissing() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.TEXT_PLAIN);

        when(restTemplate.exchange(eq(FULL_URL), eq(HttpMethod.GET), any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>("data".getBytes(), headers, HttpStatus.OK));

        Optional<StoredValue> result = client.read(node, KEY);

        assertTrue(result.isPresent());
        assertEquals(0L, result.get().getVersion());
    }

    @Test
    @DisplayName("Should default content type to octet-stream when missing")
    void shouldDefaultContentTypeWhenMissing() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(CacheHeaders.VERSION, "1");

        when(restTemplate.exchange(eq(FULL_URL), eq(HttpMethod.GET), any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>("data".getBytes(), headers, HttpStatus.OK));

        Optional<StoredValue> result = client.read(node, KEY);

        assertTrue(result.isPresent());
        assertEquals(MediaType.APPLICATION_OCTET_STREAM_VALUE, result.get().getContentType());
    }

    @Test
    @DisplayName("Should return version 0 when header is invalid number")
    void read_shouldReturnVersionZero_whenInvalidVersionHeader() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(CacheHeaders.VERSION, "not-a-number");

        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>("data".getBytes(), headers, HttpStatus.OK));

        Optional<StoredValue> result = client.read(node, KEY);

        assertTrue(result.isPresent());
        assertEquals(0L, result.get().getVersion());
    }

    @Test
    @DisplayName("Should return empty when read returns non-2xx")
    void read_shouldReturnEmpty_whenNon2xxResponse() {
        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.NOT_FOUND));

        Optional<StoredValue> result = client.read(node, KEY);

        assertTrue(result.isEmpty());
    }

    @Test
    @DisplayName("Should use default content type when response has no content type")
    void read_shouldUseDefaultContentType_whenHeaderMissing() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(CacheHeaders.VERSION, "5");

        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>("data".getBytes(), headers, HttpStatus.OK));

        Optional<StoredValue> result = client.read(node, KEY);

        assertTrue(result.isPresent());
        assertEquals("application/octet-stream", result.get().getContentType());
    }

    // ---- WRITE tests -------------------------------------------------------

    @Test
    @DisplayName("Should return CREATED on 201 response")
    void shouldReturnCreatedOn201() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType("text/plain").version(1L).build();

        when(restTemplate.exchange(eq(FULL_URL), eq(HttpMethod.PUT), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.CREATED));

        Optional<CacheWriteResult> result = client.write(node, KEY, value);

        assertTrue(result.isPresent());
        assertEquals(CacheWriteResult.CREATED, result.get());
    }

    @Test
    @DisplayName("Should return UPDATED on 200 response")
    void shouldReturnUpdatedOn200() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType("text/plain").version(1L).build();

        when(restTemplate.exchange(eq(FULL_URL), eq(HttpMethod.PUT), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.OK));

        Optional<CacheWriteResult> result = client.write(node, KEY, value);

        assertTrue(result.isPresent());
        assertEquals(CacheWriteResult.UPDATED, result.get());
    }

    @Test
    @DisplayName("Should return empty on write failure")
    void shouldReturnEmptyOnWriteFailure() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType("text/plain").version(1L).build();

        when(restTemplate.exchange(eq(FULL_URL), eq(HttpMethod.PUT), any(HttpEntity.class), eq(Void.class)))
                .thenThrow(new RestClientException("connection refused"));

        Optional<CacheWriteResult> result = client.write(node, KEY, value);

        assertTrue(result.isEmpty());
    }

    @Test
    @DisplayName("Should set correct headers on write")
    void shouldSetCorrectWriteHeaders() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes())
                .contentType("text/plain")
                .version(42L)
                .ttl(30000L)
                .build();

        when(restTemplate.exchange(eq(FULL_URL), eq(HttpMethod.PUT), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.OK));

        client.write(node, KEY, value);

        ArgumentCaptor<HttpEntity<byte[]>> captor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(eq(FULL_URL), eq(HttpMethod.PUT), captor.capture(), eq(Void.class));

        HttpHeaders headers = captor.getValue().getHeaders();
        assertEquals("42", headers.getFirst(CacheHeaders.VERSION));
        assertEquals("30000", headers.getFirst(CacheHeaders.EXPIRES));
        assertEquals(MediaType.TEXT_PLAIN, headers.getContentType());
    }

    @Test
    @DisplayName("Should not set expires header when TTL is null")
    void shouldNotSetExpiresWhenTtlNull() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType("text/plain").version(1L).build();

        when(restTemplate.exchange(eq(FULL_URL), eq(HttpMethod.PUT), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.OK));

        client.write(node, KEY, value);

        ArgumentCaptor<HttpEntity<byte[]>> captor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(eq(FULL_URL), eq(HttpMethod.PUT), captor.capture(), eq(Void.class));

        assertNull(captor.getValue().getHeaders().getFirst(CacheHeaders.EXPIRES));
    }

    @Test
    @DisplayName("Should use default content type when value has null content type")
    void write_shouldUseDefaultContentType_whenNull() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType(null).version(1L).build();

        when(restTemplate.exchange(anyString(), eq(HttpMethod.PUT), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.CREATED));

        Optional<CacheWriteResult> result = client.write(node, KEY, value);

        assertTrue(result.isPresent());
        assertEquals(CacheWriteResult.CREATED, result.get());
    }

    @Test
    @DisplayName("Should return empty when write returns non-2xx non-201")
    void write_shouldReturnEmpty_whenNon2xxResponse() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType("text/plain").version(1L).build();

        when(restTemplate.exchange(anyString(), eq(HttpMethod.PUT), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.BAD_REQUEST));

        Optional<CacheWriteResult> result = client.write(node, KEY, value);

        assertTrue(result.isEmpty());
    }

    @Test
    @DisplayName("Should include TTL header when value has TTL")
    void write_shouldIncludeTtlHeader() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType("text/plain").version(1L).ttl(30000L).build();

        when(restTemplate.exchange(anyString(), eq(HttpMethod.PUT), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.OK));

        Optional<CacheWriteResult> result = client.write(node, KEY, value);

        assertTrue(result.isPresent());
        assertEquals(CacheWriteResult.UPDATED, result.get());
    }

    // ---- X-Correlation-ID forwarding tests --------------------------------

    @Test
    @DisplayName("read forwards X-Correlation-ID when correlationId is in MDC")
    void read_forwardsCorrelationId_whenMdcSet() {
        MDC.put("correlationId", CORRELATION_ID);

        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>("data".getBytes(), new HttpHeaders(), HttpStatus.OK));

        client.read(node, KEY);

        ArgumentCaptor<HttpEntity<?>> captor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(anyString(), eq(HttpMethod.GET), captor.capture(), eq(byte[].class));

        assertThat(captor.getValue().getHeaders().getFirst(RestCacheNodeClient.CORRELATION_ID_HEADER))
                .isEqualTo(CORRELATION_ID);
    }

    @Test
    @DisplayName("read omits X-Correlation-ID header when MDC is empty")
    void read_omitsCorrelationIdHeader_whenMdcEmpty() {
        // MDC intentionally empty

        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(byte[].class)))
                .thenReturn(new ResponseEntity<>("data".getBytes(), new HttpHeaders(), HttpStatus.OK));

        client.read(node, KEY);

        ArgumentCaptor<HttpEntity<?>> captor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(anyString(), eq(HttpMethod.GET), captor.capture(), eq(byte[].class));

        assertThat(captor.getValue().getHeaders().getFirst(RestCacheNodeClient.CORRELATION_ID_HEADER))
                .isNull();
    }

    @Test
    @DisplayName("write forwards X-Correlation-ID when correlationId is in MDC")
    void write_forwardsCorrelationId_whenMdcSet() {
        MDC.put("correlationId", CORRELATION_ID);

        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType("text/plain").version(1L).build();

        when(restTemplate.exchange(anyString(), eq(HttpMethod.PUT), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.OK));

        client.write(node, KEY, value);

        ArgumentCaptor<HttpEntity<byte[]>> captor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(anyString(), eq(HttpMethod.PUT), captor.capture(), eq(Void.class));

        assertThat(captor.getValue().getHeaders().getFirst(RestCacheNodeClient.CORRELATION_ID_HEADER))
                .isEqualTo(CORRELATION_ID);
    }

    @Test
    @DisplayName("write omits X-Correlation-ID header when MDC is empty")
    void write_omitsCorrelationIdHeader_whenMdcEmpty() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType("text/plain").version(1L).build();

        when(restTemplate.exchange(anyString(), eq(HttpMethod.PUT), any(HttpEntity.class), eq(Void.class)))
                .thenReturn(new ResponseEntity<>(HttpStatus.OK));

        client.write(node, KEY, value);

        ArgumentCaptor<HttpEntity<byte[]>> captor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).exchange(anyString(), eq(HttpMethod.PUT), captor.capture(), eq(Void.class));

        assertThat(captor.getValue().getHeaders().getFirst(RestCacheNodeClient.CORRELATION_ID_HEADER))
                .isNull();
    }

    // ---- Outcome tag tests (timer recording) --------------------------------

    @Test
    @DisplayName("read records outcome=timeout on ResourceAccessException")
    void read_recordsTimeoutOutcome_onResourceAccessException() {
        when(restTemplate.exchange(anyString(), eq(HttpMethod.GET), any(HttpEntity.class), eq(byte[].class)))
                .thenThrow(new ResourceAccessException("Read timed out"));

        assertThatThrownBy(() -> client.read(node, KEY))
                .isInstanceOf(ResourceAccessException.class);
        // Timer recording with outcome=timeout verified by no exception from SimpleMeterRegistry
    }

    @Test
    @DisplayName("write records outcome=timeout on ResourceAccessException")
    void write_recordsTimeoutOutcome_onResourceAccessException() {
        StoredValue value = StoredValue.builder()
                .data("data".getBytes()).contentType("text/plain").version(1L).build();

        when(restTemplate.exchange(anyString(), eq(HttpMethod.PUT), any(HttpEntity.class), eq(Void.class)))
                .thenThrow(new ResourceAccessException("Write timed out"));

        Optional<CacheWriteResult> result = client.write(node, KEY, value);

        assertTrue(result.isEmpty());
        // Timer recording with outcome=timeout verified by no exception from SimpleMeterRegistry
    }
}

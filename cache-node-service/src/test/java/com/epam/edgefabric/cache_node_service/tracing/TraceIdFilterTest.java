package com.epam.edgefabric.cache_node_service.tracing;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("TraceIdFilter Tests (cache-node-service)")
class TraceIdFilterTest {

    private TracingProperties tracingProperties;
    private TraceIdFilter filter;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        tracingProperties = new TracingProperties();
        tracingProperties.setEnabled(true);
        filter = new TraceIdFilter(tracingProperties);
        request = new MockHttpServletRequest();
        response = new MockHttpServletResponse();
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    @DisplayName("Generates UUID correlationId when X-Correlation-ID header is absent")
    void generatesUuid_whenNoCorrelationIdHeader() throws ServletException, IOException {
        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            assertThat(MDC.get("correlationId")).isNotNull().isNotBlank();
            return null;
        }).when(chain).doFilter(request, response);

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader(TraceIdFilter.CORRELATION_ID_HEADER)).isNotNull().isNotBlank();
        verify(chain).doFilter(request, response);
    }

    @Test
    @DisplayName("Generated UUID conforms to UUID format")
    void generatesUuid_withValidUuidFormat() throws ServletException, IOException {
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader(TraceIdFilter.CORRELATION_ID_HEADER)).matches(
                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    @Test
    @DisplayName("Reuses existing X-Correlation-ID header value without generating new UUID")
    void reusesExistingCorrelationId_whenHeaderPresent() throws ServletException, IOException {
        String existingId = "my-existing-correlation-id";
        request.addHeader(TraceIdFilter.CORRELATION_ID_HEADER, existingId);

        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            assertThat(MDC.get("correlationId")).isEqualTo(existingId);
            return null;
        }).when(chain).doFilter(request, response);

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader(TraceIdFilter.CORRELATION_ID_HEADER)).isEqualTo(existingId);
    }

    @Test
    @DisplayName("Clears MDC correlationId in finally block after normal filter chain")
    void clearsMdc_afterNormalExecution() throws ServletException, IOException {
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(MDC.get("correlationId")).isNull();
    }

    @Test
    @DisplayName("Clears MDC correlationId in finally block even when filter chain throws")
    void clearsMdc_evenWhenFilterChainThrows() throws ServletException, IOException {
        FilterChain chain = mock(FilterChain.class);
        doThrow(new ServletException("downstream error")).when(chain).doFilter(request, response);

        assertThatThrownBy(() -> filter.doFilter(request, response, chain))
                .isInstanceOf(ServletException.class);

        assertThat(MDC.get("correlationId")).isNull();
    }

    @Test
    @DisplayName("Adds X-Correlation-ID to response header")
    void addsCorrelationIdToResponseHeader() throws ServletException, IOException {
        FilterChain chain = mock(FilterChain.class);
        request.addHeader(TraceIdFilter.CORRELATION_ID_HEADER, "req-id-123");

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader(TraceIdFilter.CORRELATION_ID_HEADER)).isEqualTo("req-id-123");
    }

    @Test
    @DisplayName("Bypasses MDC and passes through when tracing is disabled")
    void bypassesMdc_whenTracingDisabled() throws ServletException, IOException {
        tracingProperties.setEnabled(false);
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(MDC.get("correlationId")).isNull();
        assertThat(response.getHeader(TraceIdFilter.CORRELATION_ID_HEADER)).isNull();
        verify(chain).doFilter(request, response);
    }

    @Test
    @DisplayName("Blank X-Correlation-ID header triggers UUID generation")
    void generatesUuid_whenCorrelationIdHeaderIsBlank() throws ServletException, IOException {
        request.addHeader(TraceIdFilter.CORRELATION_ID_HEADER, "   ");
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader(TraceIdFilter.CORRELATION_ID_HEADER)).isNotBlank().isNotEqualTo("   ");
    }

    @Test
    @DisplayName("MDC key constant is 'correlationId'")
    void mdcKeyConstant_isCorrelationId() {
        assertThat(TraceIdFilter.MDC_CORRELATION_KEY).isEqualTo("correlationId");
    }

    @Test
    @DisplayName("Header constant is 'X-Correlation-ID'")
    void headerConstant_isXCorrelationId() {
        assertThat(TraceIdFilter.CORRELATION_ID_HEADER).isEqualTo("X-Correlation-ID");
    }
}

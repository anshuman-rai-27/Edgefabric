package com.epam.edgefabric.cache_node_service.filter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("InternalRebalanceFilter")
class InternalRebalanceFilterTest {

    @Nested
    @DisplayName("When rebalance.internal.secret is not configured (empty)")
    class SecretNotConfigured {

        private final InternalRebalanceFilter filter = new InternalRebalanceFilter("");

        @Test
        @DisplayName("Should pass through without checking any header")
        void shouldAllowWithoutHeader() throws Exception {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/rebalance/keys");
            MockHttpServletResponse res = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter.doFilterInternal(req, res, chain);

            assertThat(res.getStatus()).isEqualTo(200);
            assertThat(chain.getRequest()).isNotNull(); // chain.doFilter was called
        }

        @Test
        @DisplayName("Should pass through even when a header is present")
        void shouldAllowEvenWithHeader() throws Exception {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/internal/rebalance/data");
            req.addHeader(InternalRebalanceFilter.HEADER, "some-value");
            MockHttpServletResponse res = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter.doFilterInternal(req, res, chain);

            assertThat(res.getStatus()).isEqualTo(200);
            assertThat(chain.getRequest()).isNotNull();
        }
    }

    @Nested
    @DisplayName("When rebalance.internal.secret is configured")
    class SecretConfigured {

        private final InternalRebalanceFilter filter = new InternalRebalanceFilter("shared-secret-xyz");

        @Test
        @DisplayName("Should allow request with correct secret header")
        void shouldAllowCorrectSecret() throws Exception {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/rebalance/keys");
            req.addHeader(InternalRebalanceFilter.HEADER, "shared-secret-xyz");
            MockHttpServletResponse res = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter.doFilterInternal(req, res, chain);

            assertThat(res.getStatus()).isEqualTo(200);
            assertThat(chain.getRequest()).isNotNull();
        }

        @Test
        @DisplayName("Should reject request with wrong secret")
        void shouldRejectWrongSecret() throws Exception {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/internal/rebalance/keys");
            req.addHeader(InternalRebalanceFilter.HEADER, "wrong-value");
            MockHttpServletResponse res = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter.doFilterInternal(req, res, chain);

            assertThat(res.getStatus()).isEqualTo(401);
            assertThat(chain.getRequest()).isNull(); // chain was NOT called
        }

        @Test
        @DisplayName("Should reject request with missing header")
        void shouldRejectMissingHeader() throws Exception {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/internal/rebalance/data");
            MockHttpServletResponse res = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter.doFilterInternal(req, res, chain);

            assertThat(res.getStatus()).isEqualTo(401);
            assertThat(chain.getRequest()).isNull();
        }
    }

    @Nested
    @DisplayName("shouldNotFilter path matching")
    class PathMatching {

        private final InternalRebalanceFilter filter = new InternalRebalanceFilter("secret");

        @Test
        @DisplayName("Should NOT filter public cache paths")
        void shouldNotFilterPublicPath() {
            assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/cache/mykey"))).isTrue();
        }

        @Test
        @DisplayName("Should NOT filter health endpoint")
        void shouldNotFilterHealth() {
            assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/actuator/health"))).isTrue();
        }

        @Test
        @DisplayName("Should filter /internal/rebalance/keys")
        void shouldFilterKeysPath() {
            assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/internal/rebalance/keys"))).isFalse();
        }

        @Test
        @DisplayName("Should filter /internal/rebalance/data")
        void shouldFilterDataPath() {
            assertThat(filter.shouldNotFilter(new MockHttpServletRequest("POST", "/internal/rebalance/data"))).isFalse();
        }

        @Test
        @DisplayName("Should filter /internal/rebalance/ack")
        void shouldFilterAckPath() {
            assertThat(filter.shouldNotFilter(new MockHttpServletRequest("POST", "/internal/rebalance/ack"))).isFalse();
        }
    }
}

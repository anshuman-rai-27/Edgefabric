package com.epam.edgefabric.cache_node_service.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Guards /internal/rebalance/** with a shared-secret header check.
 *
 * <p>Security assumption: rebalance endpoints are called only by the rebalance-service
 * within the same trusted network. If {@code rebalance.internal.secret} is not set,
 * the filter logs a warning and allows traffic through — suitable for local dev or
 * environments where network isolation is the sole control.
 *
 * <p>For production, set {@code rebalance.internal.secret} to a strong random value
 * and pass it as the {@code X-Internal-Secret} header from the rebalance-service.
 */
@Component
@Slf4j
public class InternalRebalanceFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Internal-Secret";
    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();
    private static final String INTERNAL_PATH_PATTERN = "/internal/rebalance/**";

    private final String expectedSecret;

    public InternalRebalanceFilter(
            @Value("${rebalance.internal.secret:}") String expectedSecret) {
        this.expectedSecret = expectedSecret;
        if (expectedSecret.isBlank()) {
            log.warn("rebalance.internal.secret is not set — /internal/rebalance endpoints are UNAUTHENTICATED. "
                    + "Set this property in production to enable shared-secret protection.");
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !PATH_MATCHER.match(INTERNAL_PATH_PATTERN, path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (expectedSecret.isBlank()) {
            chain.doFilter(request, response);
            return;
        }

        String provided = request.getHeader(HEADER);
        if (!expectedSecret.equals(provided)) {
            log.warn("Rejected unauthenticated request to {} — missing or wrong {}",
                    request.getRequestURI(), HEADER);
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Missing or invalid " + HEADER);
            return;
        }

        chain.doFilter(request, response);
    }
}

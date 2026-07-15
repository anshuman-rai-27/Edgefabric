package com.epam.edgefabric.loadbalancer.exception;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Exception Tests")
class ExceptionTests {

    private final Throwable cause = new RuntimeException("root cause");

    @Nested
    @DisplayName("CacheOperationException")
    class CacheOperationExceptionTests {

        @Test
        @DisplayName("Should create with message only")
        void shouldCreateWithMessage() {
            CacheOperationException ex = new CacheOperationException("operation failed");
            assertEquals("operation failed", ex.getMessage());
            assertNull(ex.getCause());
        }

        @Test
        @DisplayName("Should create with message and cause")
        void shouldCreateWithMessageAndCause() {
            CacheOperationException ex = new CacheOperationException("operation failed", cause);
            assertEquals("operation failed", ex.getMessage());
            assertEquals(cause, ex.getCause());
        }
    }

    @Nested
    @DisplayName("CacheValidationException")
    class CacheValidationExceptionTests {

        @Test
        @DisplayName("Should create with message only")
        void shouldCreateWithMessage() {
            CacheValidationException ex = new CacheValidationException("invalid data");
            assertEquals("invalid data", ex.getMessage());
            assertNull(ex.getCause());
            assertInstanceOf(CacheOperationException.class, ex);
        }

        @Test
        @DisplayName("Should create with message and cause")
        void shouldCreateWithMessageAndCause() {
            CacheValidationException ex = new CacheValidationException("invalid data", cause);
            assertEquals("invalid data", ex.getMessage());
            assertEquals(cause, ex.getCause());
        }
    }

    @Nested
    @DisplayName("ServiceUnavailableException")
    class ServiceUnavailableExceptionTests {

        @Test
        @DisplayName("Should create with message only")
        void shouldCreateWithMessage() {
            ServiceUnavailableException ex = new ServiceUnavailableException("no nodes");
            assertEquals("no nodes", ex.getMessage());
            assertNull(ex.getCause());
            assertInstanceOf(CacheOperationException.class, ex);
        }

        @Test
        @DisplayName("Should create with message and cause")
        void shouldCreateWithMessageAndCause() {
            ServiceUnavailableException ex = new ServiceUnavailableException("no nodes", cause);
            assertEquals("no nodes", ex.getMessage());
            assertEquals(cause, ex.getCause());
        }
    }
}
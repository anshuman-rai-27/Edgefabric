package com.epam.edgefabric.cache_node_service.exception;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExceptionModelTest {

    // CustomTTLException — message is propagated to RuntimeException superclass
    @Test
    void customTTLException_shouldCarryMessage() {
        CustomTTLException ex = new CustomTTLException("invalid TTL");
        assertThat(ex.getMessage()).isEqualTo("invalid TTL");
        assertThat(ex).isInstanceOf(RuntimeException.class);
    }

    // CustomTTLException — can be thrown and caught
    @Test
    void customTTLException_shouldBeThrowable() {
        try {
            throw new CustomTTLException("thrown");
        } catch (CustomTTLException e) {
            assertThat(e.getMessage()).isEqualTo("thrown");
        }
    }

    // ErrorResponse — constructor sets all fields
    @Test
    void errorResponse_shouldSetMessageAndStatus() {
        ErrorResponse response = new ErrorResponse("Not Found", 404);
        assertThat(response.getMessage()).isEqualTo("Not Found");
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getTimestamp()).isNotNull();
        // Timestamp format is HH:mm:ss — verify it looks like a time string
        assertThat(response.getTimestamp()).matches("\\d{2}:\\d{2}:\\d{2}");
    }

    // ErrorResponse — setter for message updates value
    @Test
    void errorResponse_settersShouldWork() {
        ErrorResponse response = new ErrorResponse("original", 500);
        response.setMessage("updated");
        response.setStatus(503);
        response.setTimestamp("12:00:00");

        assertThat(response.getMessage()).isEqualTo("updated");
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getTimestamp()).isEqualTo("12:00:00");
    }

    // ErrorResponse — different status codes stored correctly
    @Test
    void errorResponse_shouldStoreDifferentStatusCodes() {
        assertThat(new ErrorResponse("bad request", 400).getStatus()).isEqualTo(400);
        assertThat(new ErrorResponse("unauthorized", 401).getStatus()).isEqualTo(401);
        assertThat(new ErrorResponse("internal", 500).getStatus()).isEqualTo(500);
    }
}

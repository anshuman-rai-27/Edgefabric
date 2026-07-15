package com.epam.edgefabric.cache_node_service.service.event;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WebSocketToggleServiceTest {

    @Test
    void shouldInitializeWithGivenState_true() {
        WebSocketToggleService service = new WebSocketToggleService(true);
        assertThat(service.isEnabled()).isTrue();
    }

    @Test
    void shouldInitializeWithGivenState_false() {
        WebSocketToggleService service = new WebSocketToggleService(false);
        assertThat(service.isEnabled()).isFalse();
    }

    @Test
    void toggle_shouldFlipFromFalseToTrue() {
        WebSocketToggleService service = new WebSocketToggleService(false);
        boolean result = service.toggle();
        assertThat(result).isTrue();
        assertThat(service.isEnabled()).isTrue();
    }

    @Test
    void toggle_shouldFlipFromTrueToFalse() {
        WebSocketToggleService service = new WebSocketToggleService(true);
        boolean result = service.toggle();
        assertThat(result).isFalse();
        assertThat(service.isEnabled()).isFalse();
    }

    @Test
    void toggle_twiceReturnsToOriginalState() {
        WebSocketToggleService service = new WebSocketToggleService(false);
        service.toggle();
        service.toggle();
        assertThat(service.isEnabled()).isFalse();
    }

    @Test
    void setEnabled_shouldOverrideCurrentState() {
        WebSocketToggleService service = new WebSocketToggleService(false);
        service.setEnabled(true);
        assertThat(service.isEnabled()).isTrue();

        service.setEnabled(false);
        assertThat(service.isEnabled()).isFalse();
    }
}


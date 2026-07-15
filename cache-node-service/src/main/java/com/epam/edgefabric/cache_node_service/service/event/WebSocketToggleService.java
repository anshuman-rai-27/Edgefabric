package com.epam.edgefabric.cache_node_service.service.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Holds the runtime toggle state for WebSocket event publishing.
 * Initialized from {@code cache.websocket.enabled} property and
 * can be flipped at runtime via the toggle endpoint.
 */
@Service
public class WebSocketToggleService {

    private static final Logger logger = LoggerFactory.getLogger(WebSocketToggleService.class);

    private final AtomicBoolean enabled;

    public WebSocketToggleService(@Value("${cache.websocket.enabled:false}") boolean initialState) {
        this.enabled = new AtomicBoolean(initialState);
        logger.info("WebSocket toggle initialized: enabled={}", initialState);
    }

    /**
     * @return current toggle state
     */
    public boolean isEnabled() {
        return enabled.get();
    }

    /**
     * Toggle the WebSocket publishing state and return the new value.
     */
    public boolean toggle() {
        boolean current;
        boolean next;
        do {
            current = enabled.get();
            next = !current;
        } while (!enabled.compareAndSet(current, next));
        logger.info("WebSocket toggle switched: enabled={}", next);
        return next;
    }

    /**
     * Set the WebSocket publishing state explicitly.
     */
    public void setEnabled(boolean state) {
        enabled.set(state);
        logger.info("WebSocket toggle set: enabled={}", state);
    }
}



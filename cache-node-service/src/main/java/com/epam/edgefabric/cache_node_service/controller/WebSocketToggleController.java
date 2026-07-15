package com.epam.edgefabric.cache_node_service.controller;

import com.epam.edgefabric.cache_node_service.service.event.WebSocketToggleService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * REST endpoint for toggling WebSocket UI event publishing at runtime.
 *
 * <ul>
 *   <li><b>GET  /api/websocket/toggle</b> — returns the current state</li>
 *   <li><b>POST /api/websocket/toggle</b> — flips the state and returns the new value</li>
 *   <li><b>PUT  /api/websocket/toggle</b> — sets the state explicitly via {@code ?enabled=true|false}</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/websocket/toggle")
public class WebSocketToggleController {

    private static final String RESPONSE_KEY = "websocketEnabled";

    private final WebSocketToggleService toggleService;

    public WebSocketToggleController(WebSocketToggleService toggleService) {
        this.toggleService = toggleService;
    }

    /**
     * Returns the current WebSocket enabled state.
     */
    @GetMapping
    public ResponseEntity<Map<String, Boolean>> getStatus() {
        return ResponseEntity.ok(Map.of(RESPONSE_KEY, toggleService.isEnabled()));
    }

    /**
     * Toggles the current WebSocket enabled state and returns the new value.
     */
    @PostMapping
    public ResponseEntity<Map<String, Boolean>> toggle() {
        boolean newState = toggleService.toggle();
        return ResponseEntity.ok(Map.of(RESPONSE_KEY, newState));
    }

    /**
     * Sets the WebSocket enabled state explicitly.
     *
     * @param enabled desired state
     */
    @PutMapping
    public ResponseEntity<Map<String, Boolean>> setEnabled(@RequestParam boolean enabled) {
        toggleService.setEnabled(enabled);
        return ResponseEntity.ok(Map.of(RESPONSE_KEY, enabled));
    }
}


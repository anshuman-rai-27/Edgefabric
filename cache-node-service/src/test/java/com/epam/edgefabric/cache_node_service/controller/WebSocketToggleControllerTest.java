package com.epam.edgefabric.cache_node_service.controller;

import com.epam.edgefabric.cache_node_service.service.event.WebSocketToggleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WebSocketToggleControllerTest {

    @Mock
    private WebSocketToggleService toggleService;

    @InjectMocks
    private WebSocketToggleController controller;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    // ==================== GET STATUS ====================

    @Test
    void getStatus_shouldReturnCurrentState_whenEnabled() throws Exception {
        when(toggleService.isEnabled()).thenReturn(true);

        mockMvc.perform(get("/api/websocket/toggle"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.websocketEnabled").value(true));

        verify(toggleService).isEnabled();
    }

    @Test
    void getStatus_shouldReturnCurrentState_whenDisabled() throws Exception {
        when(toggleService.isEnabled()).thenReturn(false);

        mockMvc.perform(get("/api/websocket/toggle"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.websocketEnabled").value(false));

        verify(toggleService).isEnabled();
    }

    // ==================== POST TOGGLE ====================

    @Test
    void toggle_shouldFlipFromDisabledToEnabled() throws Exception {
        when(toggleService.toggle()).thenReturn(true);

        mockMvc.perform(post("/api/websocket/toggle"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.websocketEnabled").value(true));

        verify(toggleService).toggle();
    }

    @Test
    void toggle_shouldFlipFromEnabledToDisabled() throws Exception {
        when(toggleService.toggle()).thenReturn(false);

        mockMvc.perform(post("/api/websocket/toggle"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.websocketEnabled").value(false));

        verify(toggleService).toggle();
    }

    // ==================== PUT SET ====================

    @Test
    void setEnabled_shouldSetToTrue() throws Exception {
        mockMvc.perform(put("/api/websocket/toggle").param("enabled", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.websocketEnabled").value(true));

        verify(toggleService).setEnabled(true);
    }

    @Test
    void setEnabled_shouldSetToFalse() throws Exception {
        mockMvc.perform(put("/api/websocket/toggle").param("enabled", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.websocketEnabled").value(false));

        verify(toggleService).setEnabled(false);
    }

    @Test
    void setEnabled_shouldReturn400_whenParamMissing() throws Exception {
        mockMvc.perform(put("/api/websocket/toggle"))
                .andExpect(status().isBadRequest());

        verify(toggleService, never()).setEnabled(anyBoolean());
    }
}


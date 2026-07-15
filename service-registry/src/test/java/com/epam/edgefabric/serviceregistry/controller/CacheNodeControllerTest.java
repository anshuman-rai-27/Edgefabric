package com.epam.edgefabric.serviceregistry.controller;

import com.epam.edgefabric.serviceregistry.dto.CacheNodeRequest;
import com.epam.edgefabric.serviceregistry.dto.CacheNodeResponse;
import com.epam.edgefabric.serviceregistry.dto.NodeDeregistrationRequest;
import com.epam.edgefabric.serviceregistry.service.cachenodeservice.NodeRegistryService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(CacheNodeController.class)
class CacheNodeControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private NodeRegistryService registryService;

    @Autowired
    private ObjectMapper objectMapper;

    private CacheNodeRequest validRequest;

    @BeforeEach
    void setUp() {
        validRequest = new CacheNodeRequest("node-1", "localhost", 8080);
    }

    // ─── POST /registry/nodes/register ──────────────────────────────────────

    @Test
    void registerNode_validRequest_returns201() throws Exception {
        when(registryService.registerNode(any(CacheNodeRequest.class))).thenReturn(true);

        mockMvc.perform(post("/registry/nodes/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRequest)))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/registry/nodes/node-1"));

        verify(registryService).registerNode(any(CacheNodeRequest.class));
    }

    @Test
    void registerNode_alreadyExists_returns200() throws Exception {
        when(registryService.registerNode(any(CacheNodeRequest.class))).thenReturn(false);

        mockMvc.perform(post("/registry/nodes/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRequest)))
                .andExpect(status().isOk());

        verify(registryService).registerNode(any(CacheNodeRequest.class));
    }

    @Test
    void registerNode_blankNodeId_returns400() throws Exception {
        CacheNodeRequest bad = new CacheNodeRequest("", "localhost", 8080);

        mockMvc.perform(post("/registry/nodes/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(bad)))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(registryService);
    }

    @Test
    void registerNode_blankHost_returns400() throws Exception {
        CacheNodeRequest bad = new CacheNodeRequest("node-1", " ", 8080);

        mockMvc.perform(post("/registry/nodes/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(bad)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void registerNode_portBelowMin_returns400() throws Exception {
        CacheNodeRequest bad = new CacheNodeRequest("node-1", "localhost", 0);

        mockMvc.perform(post("/registry/nodes/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(bad)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void registerNode_portAboveMax_returns400() throws Exception {
        CacheNodeRequest bad = new CacheNodeRequest("node-1", "localhost", 70000);

        mockMvc.perform(post("/registry/nodes/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(bad)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void registerNode_nullPort_returns400() throws Exception {
        String payload = """
                { "nodeId": "node-1", "host": "localhost", "port": null }
                """;

        mockMvc.perform(post("/registry/nodes/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isBadRequest());
    }

    // ─── DELETE /registry/nodes/deregister ───────────────────────────────────

    @Test
    void deregisterNodes_validList_returnsRemovedIds() throws Exception {
        List<NodeDeregistrationRequest> requests = List.of(new NodeDeregistrationRequest("node-1"));
        when(registryService.deregisterNodes(anyList())).thenReturn(List.of("node-1"));

        mockMvc.perform(delete("/registry/nodes/deregister")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(requests)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.removed[0]").value("node-1"));

        verify(registryService).deregisterNodes(anyList());
    }

    @Test
    void deregisterNodes_emptyList_returnsEmptyRemovedList() throws Exception {
        when(registryService.deregisterNodes(anyList())).thenReturn(List.of());

        mockMvc.perform(delete("/registry/nodes/deregister")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.removed").isArray())
                .andExpect(jsonPath("$.removed").isEmpty());
    }

    // ─── GET /registry/nodes/registered-nodes ────────────────────────────────

    @Test
    void getAllNodes_returnsListOfNodes() throws Exception {
        List<CacheNodeResponse> nodes = List.of(
                new CacheNodeResponse("node-1", "localhost", 8080),
                new CacheNodeResponse("node-2", "192.168.1.2", 9090)
        );
        when(registryService.getAllNodes()).thenReturn(nodes);

        mockMvc.perform(get("/registry/nodes/registered-nodes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].nodeId").value("node-1"))
                .andExpect(jsonPath("$[0].host").value("localhost"))
                .andExpect(jsonPath("$[0].port").value(8080))
                .andExpect(jsonPath("$[1].nodeId").value("node-2"));
    }

    @Test
    void getAllNodes_emptyRegistry_returnsEmptyList() throws Exception {
        when(registryService.getAllNodes()).thenReturn(List.of());

        mockMvc.perform(get("/registry/nodes/registered-nodes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$").isEmpty());
    }
}
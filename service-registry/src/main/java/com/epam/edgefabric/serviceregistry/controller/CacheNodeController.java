package com.epam.edgefabric.serviceregistry.controller;

import com.epam.edgefabric.serviceregistry.dto.CacheNodeRequest;
import com.epam.edgefabric.serviceregistry.dto.CacheNodeResponse;
import com.epam.edgefabric.serviceregistry.dto.NodeDeregistrationRequest;
import com.epam.edgefabric.serviceregistry.service.cachenodeservice.NodeRegistryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/registry/nodes")
@Validated
@Tag(name = "Cache Node Registry", description = "Endpoints for registering and managing cache nodes")
public class CacheNodeController {

    private final NodeRegistryService registryService;

    public CacheNodeController(NodeRegistryService registryService) {
        this.registryService = registryService;
    }

    @Operation(summary = "Register a cache node", description = "Registers a new cache node. If the node already exists, returns 200 with no changes.")
    @ApiResponse(responseCode = "201", description = "Node registered successfully", headers = @Header(name = "Location", description = "Path to the registered node", schema = @Schema(type = "string")))
    @ApiResponse(responseCode = "200", description = "Node already registered — no-op", content = @Content)
    @ApiResponse(responseCode = "400", description = "Invalid request body", content = @Content)

    @PostMapping("/register")
    public ResponseEntity<Void> registerNode(@Valid @RequestBody CacheNodeRequest request) {
        boolean registered = registryService.registerNode(request);
        if (!registered) {
            return ResponseEntity.ok().build();
        }
        return ResponseEntity.created(URI.create("/registry/nodes/" + request.getNodeId())).build();
    }

    @Operation(summary = "Deregister cache nodes", description = "Removes the given node IDs from the registry. Unknown IDs are silently skipped.")
    @ApiResponse(responseCode = "200", description = "Returns list of successfully removed node IDs")

    @DeleteMapping("/deregister")
    public ResponseEntity<Map<String, List<String>>> deregisterNodes(
            @Valid @RequestBody List<NodeDeregistrationRequest> requests) {
        List<String> removed = registryService.deregisterNodes(requests);
        return ResponseEntity.ok(Map.of("removed", removed));
    }

    @Operation(summary = "Get all registered cache nodes", description = "Returns a list of all currently registered cache nodes.")
    @ApiResponse(responseCode = "200", description = "List of registered nodes returned successfully")
    @GetMapping("/registered-nodes")
    public ResponseEntity<List<CacheNodeResponse>> getAllNodes() {
        List<CacheNodeResponse> registeredNodeResponse = registryService.getAllNodes();
        return ResponseEntity.ok(registeredNodeResponse);
    }
}
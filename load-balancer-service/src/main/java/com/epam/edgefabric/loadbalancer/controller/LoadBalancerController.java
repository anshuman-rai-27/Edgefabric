package com.epam.edgefabric.loadbalancer.controller;

import com.epam.edgefabric.loadbalancer.dto.WriteResponse;
import com.epam.edgefabric.common.dto.RegisteredCacheNodeResponse;
import com.epam.edgefabric.common.model.CacheHeaders;
import com.epam.edgefabric.common.model.CacheWriteResult;
import com.epam.edgefabric.common.model.StoredValue;
import com.epam.edgefabric.loadbalancer.service.LoadBalancingService;
import com.epam.edgefabric.loadbalancer.service.NodeQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequestMapping("/cache")
@RequiredArgsConstructor
@Slf4j
public class LoadBalancerController {

    private final LoadBalancingService loadBalancingService;
    private final NodeQueryService nodeQueryService;
    private static final String KEY_DELIMITER = ":";
    private static final String CACHE_MISS_MESSAGE = "Cache Miss";

    @Operation(summary = "Store a value in the cache with a specific key")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Value updated successfully"),
            @ApiResponse(responseCode = "201", description = "Value created successfully"),
            @ApiResponse(responseCode = "400", description = "Invalid request or payload too large"),
            @ApiResponse(responseCode = "503", description = "Service unavailable — cache nodes down or quorum not reached")
    })
    @PutMapping(
            value = "/{clientId}/{cacheSpace}/{key}",
            consumes = MediaType.ALL_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<WriteResponse> put(
            @Parameter(description = "Client ID", required = true) @PathVariable String clientId,
            @Parameter(description = "Cache space", required = true) @PathVariable String cacheSpace,
            @Parameter(description = "Key to store", required = true) @PathVariable String key,
            @Parameter(description = "Value to store", required = true) @RequestBody byte[] value,
            @RequestHeader("Content-Type") String contentType,
            @RequestHeader(value = CacheHeaders.EXPIRES, required = false) Long customTTL) {

        String cacheKey = String.join(KEY_DELIMITER, clientId, cacheSpace, key);
        log.debug("PUT request received for key={}", cacheKey);

        StoredValue storedValue = StoredValue.builder()
                .data(value)
                .contentType(contentType)
                .ttl(customTTL)
                .build();

        CacheWriteResult result = loadBalancingService.write(cacheKey, storedValue);
        log.debug("PUT completed for key={} result={}", cacheKey, result);

        boolean created = result == CacheWriteResult.CREATED;
        HttpStatus status = created ? HttpStatus.CREATED : HttpStatus.OK;

        WriteResponse response = WriteResponse.builder()
                .key(cacheKey)
                .status(result.name())
                .message(created ? "Value created successfully" : "Value updated successfully")
                .timestamp(LocalDateTime.now().toString())
                .build();

        return ResponseEntity.status(status).body(response);
    }

    @Operation(summary = "Retrieve a value from the cache")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Value found", content = @Content(schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "404", description = "Cache miss — key not found"),
            @ApiResponse(responseCode = "503", description = "Service unavailable — cache nodes down or quorum not reached")
    })
    @GetMapping("/{clientId}/{cacheSpace}/{key}")
    public ResponseEntity<Object> get(
            @Parameter(description = "Client ID", required = true) @PathVariable String clientId,
            @Parameter(description = "Cache space", required = true) @PathVariable String cacheSpace,
            @Parameter(description = "Key to retrieve", required = true) @PathVariable String key) {
        String cacheKey = String.join(KEY_DELIMITER, clientId, cacheSpace, key);
        log.debug("GET request received for key={}", cacheKey);
        return loadBalancingService.read(cacheKey)
                .map(this::buildReadResponse)
                .orElse(ResponseEntity.status(HttpStatus.NOT_FOUND).body((Object) CACHE_MISS_MESSAGE));
    }

    @Operation(summary = "List all registered cache nodes")
    @GetMapping("/registered-nodes")
    public ResponseEntity<List<RegisteredCacheNodeResponse>> getRegisteredNodes() {
        return ResponseEntity.ok(nodeQueryService.getRegisteredNodes());
    }

    private ResponseEntity<Object> buildReadResponse(StoredValue value) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(value.getContentType()));
        return ResponseEntity.ok().headers(headers).body(value.getData());
    }
}
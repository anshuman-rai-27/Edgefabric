package com.epam.edgefabric.cache_node_service.controller;

import com.epam.edgefabric.cache_node_service.dto.LoadBalancerRequest;
import com.epam.edgefabric.cache_node_service.enums.CacheWriteResult;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;
import com.epam.edgefabric.cache_node_service.service.CacheService;
import com.epam.edgefabric.cache_node_service.validation.CustomTTLValidator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import lombok.extern.slf4j.Slf4j;

import java.util.Optional;

@RestController
@RequestMapping("/cache")
@Slf4j
public class CacheNodeController {

    private final CacheService cacheService;
    private static final String VERSION_HEADER = "X-Cache-Version";

    @Autowired
    public CacheNodeController(CacheService cacheService) {
        this.cacheService = cacheService;
    }

    @GetMapping("/{key}")
    public ResponseEntity<byte[]> get(@PathVariable String key) throws InterruptedException {
        log.debug("GET request received for key={}", key);
        Optional<CacheEntry> optional = cacheService.read(key);

        if (optional.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        CacheEntry entry = optional.get();

        if (entry.getValue() == null) {
            return ResponseEntity.notFound().build();
        }

        String contentType = entry.getContentType();
        if (contentType == null || contentType.isBlank()) {
            contentType = MediaType.TEXT_PLAIN_VALUE;
        }

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentType))
                .header(VERSION_HEADER, String.valueOf(entry.getVersion()))
                .body(entry.getValue());
    }

    @PutMapping(value = "/{key}", consumes = MediaType.ALL_VALUE)
    public ResponseEntity<Void> put(
            @PathVariable String key,
            @RequestBody byte[] data,
            @RequestHeader(value = "Content-Type") String contentType,
            @RequestHeader(value = VERSION_HEADER, required = false) Long version,
            @RequestHeader(value = "X-Expiration", required = false) String customTTL
    ) throws InterruptedException {
        CustomTTLValidator.validateCustomTTL(customTTL);
        log.debug("PUT request received for key={}", key);
        long finalVersion = (version != null) ? version : System.currentTimeMillis();
        CacheWriteResult result = cacheService.write(
                key,
                new LoadBalancerRequest(
                        data,
                        contentType,
                        finalVersion,
                        customTTL==null?null:Long.parseLong(customTTL)
                )
        );

        return switch (result) {
            case CREATED -> ResponseEntity.status(HttpStatus.CREATED).build();
            case UPDATED -> ResponseEntity.ok().build();
            case IDEMPOTENT -> ResponseEntity.status(HttpStatus.OK).header("X-Idempotent", "true").build();
            case CONFLICT -> ResponseEntity.status(HttpStatus.CONFLICT).build();
        };
    }
}

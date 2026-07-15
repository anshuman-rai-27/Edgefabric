package com.epam.edgefabric.cache_node_service.service;


import com.epam.edgefabric.cache_node_service.dto.LoadBalancerRequest;
import com.epam.edgefabric.cache_node_service.enums.CacheWriteResult;
import com.epam.edgefabric.cache_node_service.model.CacheEntry;

import java.util.Map;
import java.util.Optional;

public interface CacheService {
     Optional<CacheEntry> read(String key) throws InterruptedException;
     CacheWriteResult write(String key, LoadBalancerRequest request) throws InterruptedException;
     Map<String, CacheEntry> getStore();
}

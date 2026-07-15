package com.epam.edgefabric.loadbalancer.service;

import com.epam.edgefabric.common.model.CacheWriteResult;
import com.epam.edgefabric.common.model.StoredValue;

import java.util.Optional;

public interface LoadBalancingService {
    Optional<StoredValue> read(String key);
    CacheWriteResult write(String key, StoredValue value);
}

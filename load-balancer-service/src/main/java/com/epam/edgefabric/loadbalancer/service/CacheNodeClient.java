package com.epam.edgefabric.loadbalancer.service;

import com.epam.edgefabric.common.model.CacheNode;
import com.epam.edgefabric.common.model.CacheWriteResult;
import com.epam.edgefabric.common.model.StoredValue;

import java.util.Optional;

public interface CacheNodeClient {

    Optional<StoredValue> read(CacheNode node, String key);
    Optional<CacheWriteResult> write(CacheNode node, String key, StoredValue value);
}
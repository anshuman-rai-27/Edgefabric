package com.epam.edgefabric.loadbalancer.service;

import com.epam.edgefabric.common.dto.RegisteredCacheNodeResponse;

import java.util.List;

public interface NodeQueryService {
    List<RegisteredCacheNodeResponse> getRegisteredNodes();
}

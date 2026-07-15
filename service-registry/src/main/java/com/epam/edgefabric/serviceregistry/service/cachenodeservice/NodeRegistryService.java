package com.epam.edgefabric.serviceregistry.service.cachenodeservice;

import com.epam.edgefabric.serviceregistry.dto.CacheNodeRequest;
import com.epam.edgefabric.serviceregistry.dto.CacheNodeResponse;
import com.epam.edgefabric.serviceregistry.dto.NodeDeregistrationRequest;

import java.util.List;

public interface NodeRegistryService {

    List<String> deregisterNodes(List<NodeDeregistrationRequest> requests);
    boolean registerNode(CacheNodeRequest request);
    List<CacheNodeResponse> getAllNodes();
}
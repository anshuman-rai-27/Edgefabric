package com.epam.edgefabric.cache_node_service.model;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.List;

@Getter
@AllArgsConstructor
public class KeyPageResponse {
    private final List<String> keys;
    private final int nextOffset;
    private final boolean hasMore;
}

package com.epam.edgefabric.cache_node_service.model.lru;


import lombok.Getter;
import lombok.Setter;

/**
 * Minimal node for the doubly linked list. Contains only the key and pointer references.
 */
@Getter
@Setter

public class Node {
    private final String key;
    private long entrySize;
    private Node prev;
    private Node next;
    public Node(String key, long entrySize) {
        this.key = key;
        this.entrySize = entrySize;
        this.prev = null;
        this.next = null;
    }

}


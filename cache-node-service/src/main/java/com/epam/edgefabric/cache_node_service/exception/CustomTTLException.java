package com.epam.edgefabric.cache_node_service.exception;

public class CustomTTLException extends RuntimeException {
    public CustomTTLException(String message) {
        super(message);
    }
}

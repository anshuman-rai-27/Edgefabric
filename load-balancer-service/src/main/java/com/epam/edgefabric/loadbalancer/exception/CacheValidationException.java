package com.epam.edgefabric.loadbalancer.exception;

public class CacheValidationException extends CacheOperationException{
    public CacheValidationException(String message) {
        super(message);
    }
    public CacheValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}

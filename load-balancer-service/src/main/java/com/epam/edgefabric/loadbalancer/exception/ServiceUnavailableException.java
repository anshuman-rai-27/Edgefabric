package com.epam.edgefabric.loadbalancer.exception;

public class ServiceUnavailableException extends CacheOperationException{
    public ServiceUnavailableException(String message) {
        super(message);
    }
    public ServiceUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}

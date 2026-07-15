package com.epam.edgefabric.cache_node_service.validation;

import com.epam.edgefabric.cache_node_service.exception.CustomTTLException;

public class CustomTTLValidator {
    private CustomTTLValidator() {
    }

    public static void validateCustomTTL(String customTTL) {
        if (customTTL != null) {
            try {
               Long.parseLong(customTTL);
            } catch (NumberFormatException e) {
                throw new CustomTTLException("Custom TTL must be a valid long value representing milliseconds");
            }
        }
    }
}

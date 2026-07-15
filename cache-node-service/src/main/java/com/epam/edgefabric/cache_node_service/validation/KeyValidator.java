package com.epam.edgefabric.cache_node_service.validation;

import com.epam.edgefabric.cache_node_service.exception.KeyValueException;

public class KeyValidator {

    private KeyValidator() {
        /**
         * No Instances for this class
         */
    }

    public static void validateKey(String key){
        if (key == null || key.isBlank()) {
            throw new KeyValueException("Key cannot be empty");
        }
    }
}

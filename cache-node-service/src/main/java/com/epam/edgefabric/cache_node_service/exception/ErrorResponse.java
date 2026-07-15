package com.epam.edgefabric.cache_node_service.exception;

import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

@Getter
@Setter
public class ErrorResponse {
        private String message;
        private int status;
        private String timestamp;
        public ErrorResponse(String message, int status) {
            this.message = message;
            this.status = status;
            this.timestamp = LocalTime.ofInstant(
                    Instant.ofEpochMilli(System.currentTimeMillis()),
                    ZoneId.systemDefault()
            ).format(DateTimeFormatter.ofPattern("HH:mm:ss"));
        }

    }


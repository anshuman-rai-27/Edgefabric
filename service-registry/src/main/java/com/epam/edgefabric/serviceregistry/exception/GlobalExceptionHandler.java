package com.epam.edgefabric.serviceregistry.exception;

import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    public static final String MESSAGE = "MESSAGE";
    public static final String STATUS = "STATUS";
    public static final String TIMESTAMP = "TIMESTAMP";
    public static final String ERROR =  "ERROR";

    @ExceptionHandler(MqttException.class)
    public ResponseEntity<Map<String, Object>> handleMqttException(MqttException e) {
        log.error("MQTT error occurred", e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                STATUS, 503,
                ERROR, "Service Unavailable",
                MESSAGE, "MQTT service is currently unavailable",
                TIMESTAMP, Instant.now().toString()
        ));
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleMethodArgumentNotValidException(MethodArgumentNotValidException e) {
        List<String> errors = e.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .toList();

        return ResponseEntity.badRequest().body(Map.of(
                STATUS, 400,
                ERROR, "Validation Failed",
                MESSAGE, errors,
                TIMESTAMP, Instant.now().toString()
        ));
    }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleMalformedJson(HttpMessageNotReadableException ex) {

        return ResponseEntity.badRequest().body(Map.of(
                STATUS, 400,
                ERROR, "Malformed JSON",
                MESSAGE, "Request body is missing or unreadable",
                TIMESTAMP, Instant.now().toString()
        ));
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGenericException(Exception ex) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                STATUS, 500,
                ERROR, "Internal Server Error",
                MESSAGE, "An unexpected error occurred. Please try again later.",
                TIMESTAMP, Instant.now().toString()
        ));
    }
}

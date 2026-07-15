package com.epam.edgefabric.serviceregistry.exception;

import org.eclipse.paho.client.mqttv3.MqttException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    @DisplayName("handleMqttException should return 503 with generic message")
    void handleMqttException_returns503() {
        MqttException mqttException = new MqttException(MqttException.REASON_CODE_CLIENT_EXCEPTION);

        ResponseEntity<Map<String, Object>> response = handler.handleMqttException(mqttException);

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals(503, body.get(GlobalExceptionHandler.STATUS));
        assertEquals("Service Unavailable", body.get(GlobalExceptionHandler.ERROR));
        assertEquals("MQTT service is currently unavailable", body.get(GlobalExceptionHandler.MESSAGE));
        assertNotNull(body.get(GlobalExceptionHandler.TIMESTAMP));
    }

    @Test
    @DisplayName("handleMethodArgumentNotValidException should return 400 with field errors")
    void handleValidationException_returns400WithErrors() throws NoSuchMethodException {
        BeanPropertyBindingResult bindingResult = new BeanPropertyBindingResult(new Object(), "request");
        bindingResult.addError(new FieldError("request", "nodeId", "nodeId must not be blank"));
        MethodParameter methodParameter = new MethodParameter(
                GlobalExceptionHandlerTest.class.getDeclaredMethod("handleValidationException_returns400WithErrors"), -1);
        MethodArgumentNotValidException exception = new MethodArgumentNotValidException(methodParameter, bindingResult);

        ResponseEntity<Map<String, Object>> response = handler.handleMethodArgumentNotValidException(exception);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals(400, body.get(GlobalExceptionHandler.STATUS));
        assertEquals("Validation Failed", body.get(GlobalExceptionHandler.ERROR));

        @SuppressWarnings("unchecked")
        List<String> errors = (List<String>) body.get(GlobalExceptionHandler.MESSAGE);
        assertEquals(1, errors.size());
        assertTrue(errors.getFirst().contains("nodeId"));
    }

    @Test
    @DisplayName("handleMalformedJson should return 400 with generic message")
    void handleMalformedJson_returns400() {
        HttpMessageNotReadableException exception =
                new HttpMessageNotReadableException("Malformed JSON request", new MockHttpInputMessage(new byte[0]));

        ResponseEntity<Map<String, Object>> response = handler.handleMalformedJson(exception);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals(400, body.get(GlobalExceptionHandler.STATUS));
        assertEquals("Malformed JSON", body.get(GlobalExceptionHandler.ERROR));
        assertEquals("Request body is missing or unreadable", body.get(GlobalExceptionHandler.MESSAGE));
    }

    @Test
    @DisplayName("handleGenericException should return 500 with safe message")
    void handleGenericException_returns500() {
        Exception exception = new RuntimeException("something unexpected");

        ResponseEntity<Map<String, Object>> response = handler.handleGenericException(exception);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals(500, body.get(GlobalExceptionHandler.STATUS));
        assertEquals("Internal Server Error", body.get(GlobalExceptionHandler.ERROR));
        assertEquals("An unexpected error occurred. Please try again later.", body.get(GlobalExceptionHandler.MESSAGE));
    }
}


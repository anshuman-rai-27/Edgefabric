package com.epam.edgefabric.cache_node_service.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

  @ExceptionHandler(InterruptedException.class)
    public ResponseEntity<ErrorResponse> handleInterruptedException(InterruptedException ex) {
        Thread.currentThread().interrupt(); // Restore the interrupted status
      ErrorResponse error = new ErrorResponse(
              "Write operation was interrupted",
              HttpStatus.SERVICE_UNAVAILABLE.value()
      );

      return new ResponseEntity<>(error, HttpStatus.SERVICE_UNAVAILABLE);
    }
    @ExceptionHandler(KeyValueException.class)
    public ResponseEntity<ErrorResponse> handleKeyValueException(KeyValueException ex) {
        ErrorResponse error = new ErrorResponse(
                ex.getMessage(),
                HttpStatus.BAD_REQUEST.value()
        );
        return new ResponseEntity<>(error, HttpStatus.BAD_REQUEST);
    }
    @ExceptionHandler(CustomTTLException.class)
    public ResponseEntity<ErrorResponse> handleCustomTTLException(CustomTTLException ex){
      ErrorResponse error= new ErrorResponse(
              ex.getMessage(),
              HttpStatus.BAD_REQUEST.value()
      );
      return new ResponseEntity<>(error, HttpStatus.BAD_REQUEST);
    }
}

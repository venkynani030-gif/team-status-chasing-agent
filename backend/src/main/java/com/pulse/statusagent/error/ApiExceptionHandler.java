package com.pulse.statusagent.error;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler(com.pulse.statusagent.agent.TeamsNotLinkedException.class)
    ResponseEntity<Map<String, String>> teamsNotLinked(com.pulse.statusagent.agent.TeamsNotLinkedException error) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler(com.pulse.statusagent.agent.TeamsChannelNotReadyException.class)
    ResponseEntity<Map<String, String>> teamsChannelNotReady(com.pulse.statusagent.agent.TeamsChannelNotReadyException error) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", error.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, String>> validation(MethodArgumentNotValidException error) {
        String message = error.getBindingResult().getFieldErrors().stream()
                .map(field -> field.getField() + ": " + field.getDefaultMessage()).findFirst().orElse("Invalid request");
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Map<String, String>> oversized(MaxUploadSizeExceededException error) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("error", "Excel upload is too large"));
    }

    @ExceptionHandler(java.time.format.DateTimeParseException.class)
    ResponseEntity<Map<String, String>> invalidDate(java.time.format.DateTimeParseException error) {
        return ResponseEntity.badRequest().body(Map.of("error", "Date or timestamp format is invalid"));
    }

    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    ResponseEntity<Map<String, String>> conflict(org.springframework.dao.DataIntegrityViolationException error) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "The requested change conflicts with existing data"));
    }

    @ExceptionHandler(org.springframework.dao.EmptyResultDataAccessException.class)
    ResponseEntity<Map<String, String>> missing(org.springframework.dao.EmptyResultDataAccessException error) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Requested record was not found"));
    }
}

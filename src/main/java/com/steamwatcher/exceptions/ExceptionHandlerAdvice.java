package com.steamwatcher.exceptions;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.UUID;


@ControllerAdvice
public class ExceptionHandlerAdvice {

    private static final Logger logger = LoggerFactory.getLogger(ExceptionHandlerAdvice.class);

    @ExceptionHandler(value = { GeneralDataException.class })
    public ResponseEntity<Object> handleGeneralException(GeneralDataException e) {
        // GeneralDataException messages are intentionally user-facing
        logger.error(e.getMessage());
        return ResponseEntity.status(e.getHttpStatus()).body(new ErrorMessage(e.getMessage()));
    }

    @ExceptionHandler(value = { HttpMessageNotWritableException.class })
    public ResponseEntity<Object> handleNotWritableException(HttpMessageNotWritableException e) {
        return internalError(e);
    }

    /**
     * Malformed or invalid client input: respond with 400 instead of a 500.
     */
    @ExceptionHandler(value = {
            MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
            HttpMessageNotReadableException.class })
    public ResponseEntity<Object> handleBadRequestException(Exception e) {
        logger.warn("Bad request: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorMessage("Bad request"));
    }

    /**
     * The caller is authenticated but not allowed to perform the operation.
     */
    @ExceptionHandler(value = { AccessDeniedException.class })
    public ResponseEntity<Object> handleAccessDeniedException(AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
    }

    @ExceptionHandler(value = { Exception.class })
    public ResponseEntity<Object> handleException(Exception e) {
        return internalError(e);
    }

    /**
     * Logs the full exception server-side with a correlation id and returns only a generic message
     * containing that id, so internal details never reach the client.
     */
    private ResponseEntity<Object> internalError(Exception e) {
        String reference = UUID.randomUUID().toString();
        logger.error("Unhandled exception (ref: {})", reference, e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ErrorMessage("Internal server error (ref: " + reference + ")"));
    }

}

package com.swiftbeard.service.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Exception raised when a cart operation fails validation.
 */
@ResponseStatus(HttpStatus.BAD_REQUEST)
public class InvalidCartOperationException extends RuntimeException {

    public InvalidCartOperationException(String message) {
        super(message);
    }
}

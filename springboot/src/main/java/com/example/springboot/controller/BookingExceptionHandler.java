package com.example.springboot.controller;

import com.example.springboot.common.Result;
import com.example.springboot.service.BookingException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.DateTimeException;

/** Translates M3 booking validation and domain errors into semantic HTTP status responses. */
@RestControllerAdvice(assignableTypes = BookingController.class)
public class BookingExceptionHandler {

    @ExceptionHandler(BookingException.class)
    public ResponseEntity<Result<?>> handleBookingException(BookingException e) {
        return ResponseEntity.status(e.getStatus())
                .body(Result.error(String.valueOf(e.getStatus()), e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<?>> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .filter(text -> text != null && !text.trim().isEmpty())
                .findFirst()
                .orElse("Invalid request parameters.");
        return ResponseEntity.badRequest().body(Result.error("400", message));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<?>> handleUnreadableBody() {
        return ResponseEntity.badRequest()
                .body(Result.error("400", "Invalid request body. Check field formats and types."));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<?>> handleMissingParam(MissingServletRequestParameterException e) {
        return ResponseEntity.badRequest()
                .body(Result.error("400", "Missing required parameter: " + e.getParameterName() + "."));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<?>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.badRequest()
                .body(Result.error("400", "Invalid value for parameter: " + e.getName() + "."));
    }

    @ExceptionHandler(DateTimeException.class)
    public ResponseEntity<Result<?>> handleDateError() {
        return ResponseEntity.badRequest()
                .body(Result.error("400", "Invalid date. Use YYYY-MM-DD format."));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Result<?>> handleIllegalArgument(IllegalArgumentException e) {
        String message = e.getMessage() == null || e.getMessage().trim().isEmpty()
                ? "Invalid booking request."
                : e.getMessage();
        return ResponseEntity.badRequest().body(Result.error("400", message));
    }
}

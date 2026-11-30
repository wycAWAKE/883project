package com.example.springboot.service;

/**
 * Semantic HTTP-mapped domain exception for M3 room booking operations.
 * Extends IllegalArgumentException for backwards compatibility with existing callers and tests.
 */
public class BookingException extends IllegalArgumentException {
    private final int status;

    public BookingException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int getStatus() {
        return status;
    }

    public static BookingException badRequest(String message) {
        return new BookingException(400, message);
    }

    public static BookingException unauthorized(String message) {
        return new BookingException(401, message);
    }

    public static BookingException forbidden(String message) {
        return new BookingException(403, message);
    }

    public static BookingException notFound(String message) {
        return new BookingException(404, message);
    }

    public static BookingException conflict(String message) {
        return new BookingException(409, message);
    }
}

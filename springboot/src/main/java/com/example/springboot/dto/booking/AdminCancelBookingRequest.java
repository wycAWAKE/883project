package com.example.springboot.dto.booking;

import lombok.Data;

import javax.validation.constraints.Size;

/** Optional reason provided when an administrator force-cancels a booking. */
@Data
public class AdminCancelBookingRequest {
    @Size(max = 200, message = "Reason must be at most 200 characters.")
    private String reason;
}

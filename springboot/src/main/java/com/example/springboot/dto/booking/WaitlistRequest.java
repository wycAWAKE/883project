package com.example.springboot.dto.booking;

import lombok.Data;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Pattern;

/** Request payload for joining a room/date/timeSlot waitlist. */
@Data
public class WaitlistRequest {
    @NotNull(message = "Room is required.")
    private Long roomId;

    @NotBlank(message = "Date is required.")
    @Pattern(regexp = "^\\d{4}-\\d{2}-\\d{2}$", message = "Date must use YYYY-MM-DD format.")
    private String date;

    @NotBlank(message = "Time slot is required.")
    private String timeSlot;
}

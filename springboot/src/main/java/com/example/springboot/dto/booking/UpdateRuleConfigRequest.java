package com.example.springboot.dto.booking;

import lombok.Data;

import javax.validation.constraints.Max;
import javax.validation.constraints.Min;
import javax.validation.constraints.NotNull;

/** Administrator request payload for updating booking fairness & lifecycle rules. */
@Data
public class UpdateRuleConfigRequest {
    @NotNull(message = "Daily limit is required.")
    @Min(value = 1, message = "Daily limit must be between 1 and 14.")
    @Max(value = 14, message = "Daily limit must be between 1 and 14.")
    private Integer dailyLimit;

    @NotNull(message = "Max active bookings is required.")
    @Min(value = 1, message = "Max active bookings must be between 1 and 50.")
    @Max(value = 50, message = "Max active bookings must be between 1 and 50.")
    private Integer maxActiveBookings;

    @NotNull(message = "Advance days is required.")
    @Min(value = 1, message = "Advance days must be between 1 and 60.")
    @Max(value = 60, message = "Advance days must be between 1 and 60.")
    private Integer advanceDays;

    @NotNull(message = "Check-in grace window is required.")
    @Min(value = 5, message = "Check-in grace window must be between 5 and 60 minutes.")
    @Max(value = 60, message = "Check-in grace window must be between 5 and 60 minutes.")
    private Integer checkinGraceMinutes;

    @NotNull(message = "Temp-leave limit is required.")
    @Min(value = 10, message = "Temp-leave limit must be between 10 and 120 minutes.")
    @Max(value = 120, message = "Temp-leave limit must be between 10 and 120 minutes.")
    private Integer tempLeaveMinutes;

    @NotNull(message = "Violation penalty is required.")
    @Min(value = 0, message = "Violation penalty must be between 0 and 100.")
    @Max(value = 100, message = "Violation penalty must be between 0 and 100.")
    private Integer noShowPenalty;

    @NotNull(message = "Minimum credit threshold is required.")
    @Min(value = 0, message = "Minimum credit threshold must be between 0 and 100.")
    @Max(value = 100, message = "Minimum credit threshold must be between 0 and 100.")
    private Integer minCreditScore;

    @NotNull(message = "Suspension days is required.")
    @Min(value = 1, message = "Suspension days must be between 1 and 30.")
    @Max(value = 30, message = "Suspension days must be between 1 and 30.")
    private Integer banDays;
}

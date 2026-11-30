package com.example.springboot.dto.booking;

import lombok.Data;

import javax.validation.constraints.Pattern;

/** Administrator request payload for updating seat status or amenities. */
@Data
public class UpdateSeatRequest {
    @Pattern(regexp = "^(AVAILABLE|MAINTENANCE|DISABLED)$", message = "Seat status must be AVAILABLE, MAINTENANCE, or DISABLED.")
    private String status;

    private Boolean hasPower;
    private Boolean nearWindow;
}

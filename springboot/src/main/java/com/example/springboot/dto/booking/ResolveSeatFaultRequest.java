package com.example.springboot.dto.booking;

import lombok.Data;

import javax.validation.constraints.Size;

/** Request payload for resolving a seat fault report from the Booking Admin Console. */
@Data
public class ResolveSeatFaultRequest {
    @Size(max = 500, message = "Resolution note must be at most 500 characters.")
    private String resolutionNote;

    private Boolean reopenSeat;
}

package com.example.springboot.dto.booking;

import lombok.Data;

/** Administrator request payload for adding a single seat to a room. */
@Data
public class CreateSeatRequest {
    private Boolean hasPower;
    private Boolean nearWindow;
}

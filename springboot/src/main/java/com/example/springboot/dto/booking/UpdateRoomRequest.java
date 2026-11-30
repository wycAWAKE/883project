package com.example.springboot.dto.booking;

import lombok.Data;

import javax.validation.constraints.Max;
import javax.validation.constraints.Min;
import javax.validation.constraints.Size;

/** Administrator request payload for updating a campus room. */
@Data
public class UpdateRoomRequest {
    @Size(max = 100, message = "Room name must be at most 100 characters.")
    private String roomName;

    @Min(value = 1, message = "Capacity must be at least 1.")
    @Max(value = 500, message = "Capacity must be at most 500.")
    private Integer capacity;

    private Boolean active;
}

package com.example.springboot.dto.booking;

import lombok.Data;

import javax.validation.constraints.Max;
import javax.validation.constraints.Min;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Size;

/** Administrator request payload for adding a campus room. */
@Data
public class CreateRoomRequest {
    @NotBlank(message = "Room code is required.")
    @Size(max = 30, message = "Room code must be at most 30 characters.")
    private String roomCode;

    @NotBlank(message = "Room name is required.")
    @Size(max = 100, message = "Room name must be at most 100 characters.")
    private String roomName;

    @NotNull(message = "Capacity is required.")
    @Min(value = 1, message = "Capacity must be at least 1.")
    @Max(value = 500, message = "Capacity must be at most 500.")
    private Integer capacity;
}

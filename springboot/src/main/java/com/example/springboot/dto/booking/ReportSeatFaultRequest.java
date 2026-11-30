package com.example.springboot.dto.booking;

import lombok.Data;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Pattern;
import javax.validation.constraints.Size;

/** Request payload for reporting a seat fault into M3 booking fault management (and optional M4 sync). */
@Data
public class ReportSeatFaultRequest {
    @Pattern(regexp = "^(MINOR|CRITICAL)$", message = "Severity must be MINOR or CRITICAL.")
    private String severity;

    @NotBlank(message = "Fault title is required.")
    @Size(max = 100, message = "Fault title must be at most 100 characters.")
    private String title;

    @NotBlank(message = "Fault description is required.")
    @Size(max = 2000, message = "Fault description must be at most 2000 characters.")
    private String description;
}

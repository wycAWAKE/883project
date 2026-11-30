package com.example.springboot.dto.booking;

import lombok.Data;

import javax.validation.constraints.Max;
import javax.validation.constraints.Min;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Size;

/** Administrator request payload for adjusting a user's credit score or lifting a suspension. */
@Data
public class AdjustCreditRequest {
    @NotBlank(message = "Account ID is required.")
    private String accountId;

    @NotNull(message = "Target score is required.")
    @Min(value = 0, message = "Target score must be between 0 and 100.")
    @Max(value = 100, message = "Target score must be between 0 and 100.")
    private Integer targetScore;

    private Boolean liftBan;

    @Size(max = 200, message = "Reason must be at most 200 characters.")
    private String reason;
}

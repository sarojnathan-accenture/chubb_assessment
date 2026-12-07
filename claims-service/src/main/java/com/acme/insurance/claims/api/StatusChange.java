package com.acme.insurance.claims.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record StatusChange(
        @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]{1,39}$") String status,
        @Size(max = 80) String reasonCode) {
}

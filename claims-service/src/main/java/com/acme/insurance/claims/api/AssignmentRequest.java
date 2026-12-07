package com.acme.insurance.claims.api;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record AssignmentRequest(@NotNull UUID teamId) {
}

package com.acme.insurance.claims.service;

public class InvalidClaimTransitionException extends RuntimeException {
    public InvalidClaimTransitionException(String fromStatus, String toStatus) {
        super("Transition is not allowed from " + fromStatus + " to " + toStatus);
    }
}

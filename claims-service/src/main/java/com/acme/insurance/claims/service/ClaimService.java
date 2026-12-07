package com.acme.insurance.claims.service;

import com.acme.insurance.claims.api.ClaimResponse;
import com.acme.insurance.claims.api.ClaimSubmission;
import com.acme.insurance.claims.api.StatusChange;
import com.acme.insurance.claims.security.PiiEncryption;
import com.acme.insurance.events.ClaimEvent;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ClaimService {
    private static final Logger log = LoggerFactory.getLogger(ClaimService.class);
    private static final UUID SERVICE_PRINCIPAL_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final JdbcTemplate jdbc;
    private final PiiEncryption encryption;
    private final ObjectMapper objectMapper;
    private final String intakeTeamCode;

    public ClaimService(
            JdbcTemplate jdbc,
            PiiEncryption encryption,
            ObjectMapper objectMapper,
            @Value("${claims.intake-team-code:INTAKE}") String intakeTeamCode) {
        this.jdbc = jdbc;
        this.encryption = encryption;
        this.objectMapper = objectMapper;
        this.intakeTeamCode = intakeTeamCode;
    }

    @Transactional
    public ClaimResponse submit(
            ClaimSubmission request, String issuer, String subject, UUID correlationId) {
        UUID claimId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        Instant reportedAt = Instant.now();
        String claimReference = "CLM-" + claimId.toString().replace("-", "").substring(0, 16).toUpperCase();
        log.info("Submitting claim claimId={} correlationId={}", claimId, correlationId);

        UUID principalId = findOrCreatePrincipal(issuer, subject, "CLAIMANT");
        UUID personId = findOrCreateClaimant(principalId, request.claimant());

        jdbc.update("""
                INSERT INTO claims.claims (
                    claim_id, claim_reference, product_code, jurisdiction_code, status_code,
                    incident_at, reported_at, policy_system_code, external_policy_id,
                    policy_number_ciphertext, incident_details_ciphertext, created_by,
                    created_at, updated_at, version
                ) VALUES (?, ?, ?, ?, 'SUBMITTED', ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)
                """,
                claimId, claimReference, request.productCode(), request.jurisdictionCode(),
                Timestamp.from(request.incidentAt()), Timestamp.from(reportedAt),
                request.policySystemCode(), request.externalPolicyId(),
                encryption.encrypt(request.policyNumber()), encryption.encrypt(request.incidentDetails()),
                principalId, Timestamp.from(reportedAt), Timestamp.from(reportedAt));
        UUID intakeTeamId = jdbc.queryForObject("""
                SELECT team_id FROM claims.teams WHERE team_code = ? AND active
                """, UUID.class, intakeTeamCode);
        jdbc.update("""
                INSERT INTO claims.claim_assignments (
                    assignment_id, claim_id, team_id, assignee_id, assigned_by, assigned_at
                ) VALUES (?, ?, ?, NULL, ?, ?)
                """, UUID.randomUUID(), claimId, intakeTeamId, SERVICE_PRINCIPAL_ID, Timestamp.from(reportedAt));

        UUID claimPartyId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO claims.claim_parties
                    (claim_party_id, claim_id, person_id, principal_id, party_role, is_primary)
                VALUES (?, ?, ?, ?, 'CLAIMANT', TRUE)
                """, claimPartyId, claimId, personId, principalId);

        jdbc.update("""
                INSERT INTO claims.claim_status_history
                    (status_history_id, claim_id, from_status, to_status, changed_by, correlation_id, changed_at)
                VALUES (?, ?, NULL, 'SUBMITTED', ?, ?, ?)
                """, UUID.randomUUID(), claimId, principalId, correlationId, Timestamp.from(reportedAt));
        insertAudit(principalId, claimId, correlationId, reportedAt);
        insertOutbox(new ClaimEvent(1, eventId, "ClaimSubmitted", claimId,
                claimReference, "SUBMITTED", intakeTeamId, null, correlationId, reportedAt));

        log.info("Claim submitted claimId={} status=SUBMITTED correlationId={}", claimId, correlationId);
        return new ClaimResponse(claimId, claimReference, "SUBMITTED", reportedAt);
    }

    @Transactional(readOnly = true)
    public ClaimResponse getForClaimant(UUID claimId, String issuer, String subject) {
        try {
            return jdbc.queryForObject("""
                    SELECT c.claim_id, c.claim_reference, c.status_code, c.reported_at
                    FROM claims.claims c
                    JOIN claims.claim_parties cp ON cp.claim_id = c.claim_id
                    JOIN claims.principal_identities pi ON pi.principal_id = cp.principal_id
                    JOIN claims.principals p ON p.principal_id = pi.principal_id AND p.active
                    WHERE c.claim_id = ? AND cp.party_role = 'CLAIMANT'
                      AND pi.issuer = ? AND pi.subject = ?
                    """, ClaimService::mapClaim, claimId, issuer, subject);
        } catch (EmptyResultDataAccessException ex) {
            throw new ClaimNotFoundException(claimId);
        }
    }

    @Transactional
    public java.util.List<ClaimResponse> getStaffQueue(
            String status, int limit, String issuer, String subject) {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be between 1 and 100");
        }
        UUID principalId = findOrCreatePrincipal(issuer, subject, "STAFF");
        return jdbc.query("""
                SELECT c.claim_id, c.claim_reference, c.status_code, c.reported_at
                FROM claims.claims c
                JOIN claims.claim_assignments a
                    ON a.claim_id = c.claim_id AND a.ended_at IS NULL
                WHERE (? IS NULL OR c.status_code = ?)
                  AND (a.assignee_id IS NULL OR a.assignee_id = ?)
                  AND a.team_id IN (
                      SELECT tm.team_id FROM claims.team_memberships tm
                      WHERE tm.principal_id = ? AND tm.valid_to IS NULL
                  )
                ORDER BY c.reported_at, c.priority DESC
                LIMIT ?
                """, ClaimService::mapClaim, status, status, principalId, principalId, limit);
    }

    @Transactional
    public void assignToSelf(
            UUID claimId, UUID teamId, String issuer, String subject, UUID correlationId) {
        UUID staffId = findOrCreatePrincipal(issuer, subject, "STAFF");
        ClaimResponse claim;
        try {
            claim = jdbc.queryForObject("""
                    SELECT claim_id, claim_reference, status_code, reported_at
                    FROM claims.claims WHERE claim_id = ? FOR UPDATE
                    """, ClaimService::mapClaim, claimId);
        } catch (EmptyResultDataAccessException ex) {
            throw new ClaimNotFoundException(claimId);
        }
        Integer membershipCount = jdbc.queryForObject("""
                SELECT count(*)
                FROM claims.team_memberships tm
                JOIN claims.teams t ON t.team_id = tm.team_id AND t.active
                WHERE tm.team_id = ? AND tm.principal_id = ? AND tm.valid_to IS NULL
                """, Integer.class, teamId, staffId);
        if (membershipCount == null || membershipCount == 0) {
            throw new AccessDeniedException("Staff member is not active in the requested team");
        }
        var existing = jdbc.query("""
                SELECT assignment_id, assignee_id, team_id
                FROM claims.claim_assignments
                WHERE claim_id = ? AND ended_at IS NULL
                FOR UPDATE
                """, (rs, rowNum) -> new ActiveAssignment(
                rs.getObject("assignment_id", UUID.class), rs.getObject("assignee_id", UUID.class),
                rs.getObject("team_id", UUID.class)), claimId);
        if (!existing.isEmpty()) {
            ActiveAssignment assignment = existing.getFirst();
            if (!assignment.teamId().equals(teamId)) {
                throw new AccessDeniedException("Claim is assigned to a different team queue");
            }
            if (assignment.assigneeId() != null && !assignment.assigneeId().equals(staffId)) {
                throw new AccessDeniedException("Claim is already assigned to another staff member");
            }
            if (assignment.assigneeId() != null) {
                return;
            }
            jdbc.update("""
                    UPDATE claims.claim_assignments
                    SET ended_at = now(), end_reason = 'CLAIMED_BY_STAFF'
                    WHERE assignment_id = ?
                    """, assignment.assignmentId());
        }
        UUID assignmentId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO claims.claim_assignments (
                    assignment_id, claim_id, team_id, assignee_id, assigned_by
                ) VALUES (?, ?, ?, ?, ?)
                """, assignmentId, claimId, teamId, staffId, staffId);
        Instant assignedAt = Instant.now();
        insertAssignmentAudit(staffId, claimId, teamId, correlationId, assignedAt);
        insertOutbox(new ClaimEvent(1, UUID.randomUUID(), "ClaimAssigned", claimId,
                claim.claimReference(), claim.status(), teamId, staffId, correlationId, assignedAt));
        log.info("Claim assigned claimId={} teamId={} assigneeId={}", claimId, teamId, staffId);
    }

    @Transactional
    public ClaimResponse transition(
            UUID claimId, StatusChange change, String issuer, String subject, UUID correlationId) {
        UUID staffId = findOrCreatePrincipal(issuer, subject, "STAFF");
        ClaimResponse current;
        try {
            current = jdbc.queryForObject("""
                    SELECT claim_id, claim_reference, status_code, reported_at
                    FROM claims.claims WHERE claim_id = ? FOR UPDATE
                    """, ClaimService::mapClaim, claimId);
        } catch (EmptyResultDataAccessException ex) {
            throw new ClaimNotFoundException(claimId);
        }
        Integer assignmentCount = jdbc.queryForObject("""
                SELECT count(*)
                FROM claims.claim_assignments a
                JOIN claims.team_memberships tm
                  ON tm.team_id = a.team_id AND tm.principal_id = ? AND tm.valid_to IS NULL
                WHERE a.claim_id = ? AND a.ended_at IS NULL
                  AND (a.assignee_id IS NULL OR a.assignee_id = ?)
                """, Integer.class, staffId, claimId, staffId);
        if (assignmentCount == null || assignmentCount == 0) {
            throw new AccessDeniedException("Claim is not assigned to the caller's active team");
        }
        Integer allowed = jdbc.queryForObject("""
                SELECT count(*) FROM claims.claim_status_transitions
                WHERE from_status = ? AND to_status = ?
                """, Integer.class, current.status(), change.status());
        if (allowed == null || allowed == 0) {
            throw new InvalidClaimTransitionException(current.status(), change.status());
        }
        validateTerminalTransition(claimId, change.status());
        Instant changedAt = Instant.now();
        jdbc.update("""
                UPDATE claims.claims SET status_code = ?, updated_at = ?, version = version + 1
                WHERE claim_id = ?
                """, change.status(), Timestamp.from(changedAt), claimId);
        jdbc.update("""
                INSERT INTO claims.claim_status_history (
                    status_history_id, claim_id, from_status, to_status, changed_by,
                    reason_code, correlation_id, changed_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), claimId, current.status(), change.status(), staffId,
                change.reasonCode(), correlationId, Timestamp.from(changedAt));
        insertAudit(staffId, claimId, correlationId, changedAt,
                current.status(), change.status(), "STAFF");
        insertOutbox(new ClaimEvent(1, UUID.randomUUID(), "ClaimStatusChanged", claimId,
                current.claimReference(), change.status(), null, staffId, correlationId, changedAt));
        log.info("Claim status changed claimId={} fromStatus={} toStatus={} correlationId={}",
                claimId, current.status(), change.status(), correlationId);
        return new ClaimResponse(claimId, current.claimReference(), change.status(), current.reportedAt());
    }

    private UUID findOrCreatePrincipal(String issuer, String subject, String principalType) {
        var existing = jdbc.query("""
                SELECT p.principal_id, p.principal_type, p.active FROM claims.principal_identities i
                JOIN claims.principals p ON p.principal_id = i.principal_id
                WHERE i.issuer = ? AND i.subject = ?
                """, (rs, rowNum) -> new PrincipalIdentity(
                rs.getObject("principal_id", UUID.class), rs.getString("principal_type"),
                rs.getBoolean("active")), issuer, subject);
        if (!existing.isEmpty()) {
            PrincipalIdentity principal = existing.getFirst();
            if (!principal.active() || !principal.type().equals(principalType)) {
                throw new AccessDeniedException("Authenticated principal has an incompatible account type");
            }
            return principal.id();
        }

        UUID candidatePrincipalId = UUID.randomUUID();
        jdbc.update("INSERT INTO claims.principals (principal_id, principal_type) VALUES (?, ?)",
                candidatePrincipalId, principalType);
        int inserted = jdbc.update("""
                INSERT INTO claims.principal_identities (identity_id, principal_id, issuer, subject)
                VALUES (?, ?, ?, ?) ON CONFLICT (issuer, subject) DO NOTHING
                """, UUID.randomUUID(), candidatePrincipalId, issuer, subject);
        if (inserted == 0) {
            jdbc.update("""
                    DELETE FROM claims.principals p
                    WHERE p.principal_id = ?
                      AND NOT EXISTS (SELECT 1 FROM claims.principal_identities i
                                      WHERE i.principal_id = p.principal_id)
                    """, candidatePrincipalId);
            PrincipalIdentity principal = jdbc.queryForObject("""
                    SELECT p.principal_id, p.principal_type, p.active
                    FROM claims.principal_identities i
                    JOIN claims.principals p ON p.principal_id = i.principal_id
                    WHERE i.issuer = ? AND i.subject = ?
                    """, (rs, rowNum) -> new PrincipalIdentity(
                    rs.getObject("principal_id", UUID.class), rs.getString("principal_type"),
                    rs.getBoolean("active")), issuer, subject);
            if (principal == null || !principal.active() || !principal.type().equals(principalType)) {
                throw new AccessDeniedException("Authenticated principal has an incompatible account type");
            }
            return principal.id();
        }
        return candidatePrincipalId;
    }

    private UUID findOrCreateClaimant(UUID principalId, ClaimSubmission.Claimant claimant) {
        jdbc.queryForList("SELECT principal_id FROM claims.principals WHERE principal_id = ? FOR UPDATE",
                principalId);
        var people = jdbc.query("""
                SELECT person_id FROM claims.claimant_profiles WHERE principal_id = ?
                """, (rs, rowNum) -> rs.getObject(1, UUID.class), principalId);
        if (!people.isEmpty()) {
            return people.getFirst();
        }
        UUID personId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO claims.people (
                    person_id, given_name_ciphertext, family_name_ciphertext, email_ciphertext,
                    phone_ciphertext, address_ciphertext, pii_key_version
                ) VALUES (?, ?, ?, ?, ?, ?, 'v1')
                """, personId, encryption.encrypt(claimant.givenName()), encryption.encrypt(claimant.familyName()),
                encryption.encrypt(claimant.email()), encryption.encrypt(claimant.phone()),
                encryption.encrypt(claimant.address()));
        jdbc.update("""
                INSERT INTO claims.claimant_profiles (principal_id, person_id)
                VALUES (?, ?)
                """, principalId, personId);
        return personId;
    }

    private void insertAudit(UUID principalId, UUID claimId, UUID correlationId, Instant occurredAt) {
        insertAudit(principalId, claimId, correlationId, occurredAt, null, "SUBMITTED", "CLAIMANT");
    }

    private void insertAssignmentAudit(
            UUID principalId, UUID claimId, UUID teamId, UUID correlationId, Instant occurredAt) {
        try {
            String state = objectMapper.writeValueAsString(java.util.Map.of(
                    "teamId", teamId, "assigneeId", principalId));
            jdbc.update("""
                    INSERT INTO claims.audit_events (
                        audit_event_id, actor_id, action_code, entity_type, entity_id,
                        correlation_id, occurred_at, after_state, source
                    ) VALUES (?, ?, 'CLAIM_ASSIGNED', 'CLAIM', ?, ?, ?, ?::jsonb, 'STAFF')
                    """, UUID.randomUUID(), principalId, claimId, correlationId,
                    Timestamp.from(occurredAt), state);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Unable to serialize assignment audit state", ex);
        }
    }

    private void insertAudit(
            UUID principalId, UUID claimId, UUID correlationId, Instant occurredAt,
            String fromStatus, String toStatus, String source) {
        String state;
        try {
            state = objectMapper.writeValueAsString(java.util.Map.of(
                    "fromStatus", fromStatus == null ? "" : fromStatus,
                    "status", toStatus));
        } catch (JacksonException ex) {
            throw new IllegalStateException("Unable to serialize audit state", ex);
        }
        jdbc.update("""
                INSERT INTO claims.audit_events (
                    audit_event_id, actor_id, action_code, entity_type, entity_id,
                    correlation_id, occurred_at, after_state, source
                ) VALUES (?, ?, ?, 'CLAIM', ?, ?, ?, ?::jsonb, ?)
                """, UUID.randomUUID(), principalId,
                fromStatus == null ? "CLAIM_SUBMITTED" : "CLAIM_STATUS_CHANGED",
                claimId, correlationId, Timestamp.from(occurredAt), state, source);
    }

    private void validateTerminalTransition(UUID claimId, String toStatus) {
        if ("SETTLED".equals(toStatus)) {
            Integer paidSettlement = jdbc.queryForObject("""
                    SELECT count(*)
                    FROM claims.decisions d
                    JOIN claims.settlements s ON s.decision_id = d.decision_id
                    WHERE d.claim_id = ? AND d.decision_state IN ('APPROVED', 'COMMUNICATED')
                      AND d.outcome IN ('ACCEPT', 'PARTIAL') AND s.status = 'PAID'
                    """, Integer.class, claimId);
            if (paidSettlement == null || paidSettlement == 0) {
                throw new InvalidClaimTransitionException("DECISION_PENDING_APPROVAL", toStatus);
            }
        } else if ("REJECTED".equals(toStatus)) {
            Integer approvedRejection = jdbc.queryForObject("""
                    SELECT count(*) FROM claims.decisions
                    WHERE claim_id = ? AND decision_state IN ('APPROVED', 'COMMUNICATED')
                      AND outcome = 'REJECT'
                    """, Integer.class, claimId);
            if (approvedRejection == null || approvedRejection == 0) {
                throw new InvalidClaimTransitionException("DECISION_PENDING_APPROVAL", toStatus);
            }
        }
    }

    private void insertOutbox(ClaimEvent event) {
        try {
            jdbc.update("""
                    INSERT INTO claims.outbox_events (
                        event_id, aggregate_type, aggregate_id, event_type, schema_version, payload
                    ) VALUES (?, 'CLAIM', ?, ?, ?, ?::jsonb)
                    """, event.eventId(), event.claimId(), event.eventType(), event.schemaVersion(),
                    objectMapper.writeValueAsString(event));
        } catch (JacksonException ex) {
            throw new IllegalStateException("Unable to serialize claim event", ex);
        }
    }

    private static ClaimResponse mapClaim(ResultSet rs, int rowNum) throws SQLException {
        return new ClaimResponse(rs.getObject("claim_id", UUID.class),
                rs.getString("claim_reference"), rs.getString("status_code"),
                rs.getTimestamp("reported_at").toInstant());
    }

    private record PrincipalIdentity(UUID id, String type, boolean active) {
    }

    private record ActiveAssignment(UUID assignmentId, UUID assigneeId, UUID teamId) {
    }
}

CREATE TABLE claims.principals (
    principal_id       UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    principal_type     TEXT NOT NULL CHECK (principal_type IN ('CLAIMANT', 'STAFF', 'SERVICE')),
    active             BOOLEAN NOT NULL DEFAULT TRUE,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE claims.principal_identities (
    identity_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    principal_id       UUID NOT NULL REFERENCES claims.principals(principal_id),
    issuer             TEXT NOT NULL,
    subject            TEXT NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (issuer, subject),
    UNIQUE (principal_id, issuer),
    CHECK (length(trim(issuer)) > 0),
    CHECK (length(trim(subject)) > 0)
);

CREATE TABLE claims.people (
    person_id                    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    given_name_ciphertext        BYTEA,
    family_name_ciphertext       BYTEA,
    date_of_birth_ciphertext     BYTEA,
    email_ciphertext             BYTEA,
    phone_ciphertext             BYTEA,
    address_ciphertext           BYTEA,
    pii_key_version              TEXT,
    created_at                   TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at                   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (
        (given_name_ciphertext IS NULL AND family_name_ciphertext IS NULL
          AND date_of_birth_ciphertext IS NULL AND email_ciphertext IS NULL
          AND phone_ciphertext IS NULL AND address_ciphertext IS NULL
          AND pii_key_version IS NULL)
        OR pii_key_version IS NOT NULL
    )
);

CREATE TABLE claims.claimant_profiles (
    principal_id       UUID PRIMARY KEY REFERENCES claims.principals(principal_id),
    person_id          UUID NOT NULL UNIQUE REFERENCES claims.people(person_id),
    verification_state TEXT NOT NULL DEFAULT 'UNVERIFIED'
                       CHECK (verification_state IN ('UNVERIFIED', 'PENDING', 'VERIFIED', 'FAILED')),
    verified_at        TIMESTAMPTZ,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK ((verification_state = 'VERIFIED') = (verified_at IS NOT NULL))
);

CREATE TABLE claims.teams (
    team_id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    team_code          TEXT NOT NULL UNIQUE,
    display_name       TEXT NOT NULL,
    active             BOOLEAN NOT NULL DEFAULT TRUE,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (length(trim(team_code)) > 0),
    CHECK (length(trim(display_name)) > 0)
);

CREATE TABLE claims.team_memberships (
    membership_id      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    team_id            UUID NOT NULL REFERENCES claims.teams(team_id),
    principal_id       UUID NOT NULL REFERENCES claims.principals(principal_id),
    valid_from         TIMESTAMPTZ NOT NULL DEFAULT now(),
    valid_to           TIMESTAMPTZ,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (valid_to IS NULL OR valid_to > valid_from)
);
CREATE UNIQUE INDEX team_memberships_one_current
    ON claims.team_memberships (team_id, principal_id) WHERE valid_to IS NULL;
CREATE INDEX team_memberships_by_principal
    ON claims.team_memberships (principal_id, team_id) WHERE valid_to IS NULL;

CREATE TABLE claims.staff_roles (
    principal_id       UUID NOT NULL REFERENCES claims.principals(principal_id),
    role_code          TEXT NOT NULL CHECK (role_code IN
                       ('ADJUSTER', 'SUPERVISOR', 'DECISION_MAKER', 'CLAIMS_ADMIN', 'AUDITOR')),
    granted_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    granted_by         UUID REFERENCES claims.principals(principal_id),
    PRIMARY KEY (principal_id, role_code)
);

CREATE TABLE claims.claim_statuses (
    status_code        TEXT PRIMARY KEY,
    display_name       TEXT NOT NULL,
    terminal           BOOLEAN NOT NULL DEFAULT FALSE,
    claimant_visible   BOOLEAN NOT NULL DEFAULT TRUE,
    active             BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order         SMALLINT NOT NULL CHECK (sort_order >= 0),
    CHECK (status_code ~ '^[A-Z][A-Z0-9_]{1,39}$')
);

INSERT INTO claims.claim_statuses
    (status_code, display_name, terminal, claimant_visible, sort_order)
VALUES
    ('SUBMITTED', 'Submitted', FALSE, TRUE, 10),
    ('TRIAGE', 'Triage', FALSE, TRUE, 20),
    ('IN_REVIEW', 'In review', FALSE, TRUE, 30),
    ('WAITING_FOR_CLAIMANT', 'Waiting for claimant', FALSE, TRUE, 40),
    ('WAITING_FOR_EXTERNAL', 'Waiting for external information', FALSE, TRUE, 50),
    ('DECISION_PENDING_APPROVAL', 'Decision pending approval', FALSE, TRUE, 60),
    ('SETTLED', 'Settled', TRUE, TRUE, 70),
    ('REJECTED', 'Rejected', TRUE, TRUE, 80);

CREATE TABLE claims.claim_status_transitions (
    from_status        TEXT NOT NULL REFERENCES claims.claim_statuses(status_code),
    to_status          TEXT NOT NULL REFERENCES claims.claim_statuses(status_code),
    PRIMARY KEY (from_status, to_status),
    CHECK (from_status <> to_status)
);

-- Initial examples only; the insurer must approve the actual transition matrix.
INSERT INTO claims.claim_status_transitions (from_status, to_status) VALUES
    ('SUBMITTED', 'TRIAGE'),
    ('TRIAGE', 'IN_REVIEW'),
    ('IN_REVIEW', 'WAITING_FOR_CLAIMANT'),
    ('IN_REVIEW', 'WAITING_FOR_EXTERNAL'),
    ('IN_REVIEW', 'DECISION_PENDING_APPROVAL'),
    ('WAITING_FOR_CLAIMANT', 'IN_REVIEW'),
    ('WAITING_FOR_EXTERNAL', 'IN_REVIEW'),
    ('DECISION_PENDING_APPROVAL', 'IN_REVIEW'),
    ('DECISION_PENDING_APPROVAL', 'SETTLED'),
    ('DECISION_PENDING_APPROVAL', 'REJECTED');

CREATE TABLE claims.claims (
    claim_id                       UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    claim_reference                TEXT NOT NULL UNIQUE,
    product_code                   TEXT NOT NULL,
    jurisdiction_code              TEXT NOT NULL,
    status_code                    TEXT NOT NULL REFERENCES claims.claim_statuses(status_code),
    incident_at                    TIMESTAMPTZ NOT NULL,
    reported_at                    TIMESTAMPTZ NOT NULL DEFAULT now(),
    policy_system_code             TEXT,
    external_policy_id             TEXT,
    policy_number_ciphertext       BYTEA,
    policy_snapshot_ciphertext     BYTEA,
    policy_snapshot_version        SMALLINT,
    incident_details_ciphertext    BYTEA NOT NULL,
    incident_location_ciphertext  BYTEA,
    priority                       SMALLINT NOT NULL DEFAULT 3 CHECK (priority BETWEEN 1 AND 5),
    service_due_at                 TIMESTAMPTZ,
    created_by                     UUID NOT NULL REFERENCES claims.principals(principal_id),
    created_at                     TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at                     TIMESTAMPTZ NOT NULL DEFAULT now(),
    version                        BIGINT NOT NULL DEFAULT 1 CHECK (version > 0),
    CHECK (length(trim(claim_reference)) > 0),
    CHECK (length(trim(product_code)) > 0),
    CHECK (length(trim(jurisdiction_code)) > 0),
    CHECK ((policy_snapshot_ciphertext IS NULL) = (policy_snapshot_version IS NULL)),
    CHECK ((policy_number_ciphertext IS NULL) OR policy_system_code IS NOT NULL)
);
CREATE INDEX claims_queue_by_status_age
    ON claims.claims (status_code, reported_at, priority DESC);
CREATE INDEX claims_by_external_policy
    ON claims.claims (policy_system_code, external_policy_id)
    WHERE external_policy_id IS NOT NULL;
CREATE INDEX claims_by_service_due
    ON claims.claims (service_due_at) WHERE service_due_at IS NOT NULL;

CREATE TABLE claims.claim_parties (
    claim_party_id     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    claim_id           UUID NOT NULL REFERENCES claims.claims(claim_id),
    person_id          UUID NOT NULL REFERENCES claims.people(person_id),
    principal_id       UUID REFERENCES claims.principals(principal_id),
    party_role         TEXT NOT NULL CHECK (party_role IN
                       ('CLAIMANT', 'INSURED', 'REPRESENTATIVE', 'WITNESS', 'THIRD_PARTY')),
    is_primary         BOOLEAN NOT NULL DEFAULT FALSE,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (claim_id, person_id, party_role)
);
CREATE UNIQUE INDEX claim_one_primary_claimant
    ON claims.claim_parties (claim_id)
    WHERE is_primary AND party_role = 'CLAIMANT';
CREATE INDEX claim_parties_by_person
    ON claims.claim_parties (person_id, claim_id);
CREATE INDEX claim_parties_by_principal
    ON claims.claim_parties (principal_id, claim_id) WHERE principal_id IS NOT NULL;

CREATE TABLE claims.claim_assignments (
    assignment_id      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    claim_id           UUID NOT NULL REFERENCES claims.claims(claim_id),
    team_id            UUID NOT NULL REFERENCES claims.teams(team_id),
    assignee_id        UUID REFERENCES claims.principals(principal_id),
    assigned_by        UUID NOT NULL REFERENCES claims.principals(principal_id),
    assigned_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    ended_at           TIMESTAMPTZ,
    end_reason         TEXT,
    CHECK (ended_at IS NULL OR ended_at >= assigned_at),
    CHECK ((ended_at IS NULL) = (end_reason IS NULL))
);
CREATE UNIQUE INDEX claim_one_active_assignment
    ON claims.claim_assignments (claim_id) WHERE ended_at IS NULL;
CREATE INDEX assignments_by_team_queue
    ON claims.claim_assignments (team_id, assigned_at)
    WHERE ended_at IS NULL;
CREATE INDEX assignments_by_assignee_queue
    ON claims.claim_assignments (assignee_id, assigned_at)
    WHERE ended_at IS NULL AND assignee_id IS NOT NULL;

CREATE TABLE claims.claim_status_history (
    status_history_id  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    claim_id           UUID NOT NULL REFERENCES claims.claims(claim_id),
    from_status        TEXT REFERENCES claims.claim_statuses(status_code),
    to_status          TEXT NOT NULL REFERENCES claims.claim_statuses(status_code),
    changed_by         UUID NOT NULL REFERENCES claims.principals(principal_id),
    reason_code        TEXT,
    claimant_message   TEXT,
    correlation_id     UUID NOT NULL,
    changed_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (from_status IS NULL OR from_status <> to_status)
);
CREATE INDEX status_history_by_claim
    ON claims.claim_status_history (claim_id, changed_at DESC);

CREATE TABLE claims.claim_documents (
    document_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    claim_id           UUID NOT NULL REFERENCES claims.claims(claim_id),
    document_kind      TEXT NOT NULL CHECK (document_kind IN
                       ('INCIDENT_EVIDENCE', 'IDENTITY', 'CORRESPONDENCE', 'DECISION_LETTER', 'OTHER')),
    object_key         TEXT NOT NULL UNIQUE,
    original_name_ciphertext BYTEA,
    media_type         TEXT NOT NULL,
    byte_size          BIGINT NOT NULL CHECK (byte_size > 0 AND byte_size <= 104857600),
    sha256             BYTEA NOT NULL CHECK (octet_length(sha256) = 32),
    scan_status        TEXT NOT NULL DEFAULT 'PENDING' CHECK (scan_status IN
                       ('PENDING', 'CLEAN', 'QUARANTINED', 'FAILED')),
    uploaded_by        UUID NOT NULL REFERENCES claims.principals(principal_id),
    uploaded_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    retention_class    TEXT NOT NULL,
    deleted_at         TIMESTAMPTZ,
    CHECK (length(trim(object_key)) > 0),
    CHECK (length(trim(media_type)) > 0)
);
CREATE INDEX documents_by_claim_date
    ON claims.claim_documents (claim_id, uploaded_at DESC);
CREATE INDEX documents_pending_scan
    ON claims.claim_documents (uploaded_at) WHERE scan_status = 'PENDING';

CREATE TABLE claims.information_requests (
    request_id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    claim_id           UUID NOT NULL REFERENCES claims.claims(claim_id),
    requested_from     UUID NOT NULL REFERENCES claims.claim_parties(claim_party_id),
    request_version    INTEGER NOT NULL DEFAULT 1 CHECK (request_version > 0),
    requested_items    JSONB NOT NULL,
    claimant_message   TEXT NOT NULL,
    status             TEXT NOT NULL DEFAULT 'OPEN' CHECK (status IN
                       ('OPEN', 'RESPONDED', 'CANCELLED', 'EXPIRED')),
    requested_by       UUID NOT NULL REFERENCES claims.principals(principal_id),
    requested_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    due_at             TIMESTAMPTZ,
    closed_at          TIMESTAMPTZ,
    UNIQUE (claim_id, request_version),
    CHECK (jsonb_typeof(requested_items) = 'array'),
    CHECK (jsonb_array_length(requested_items) > 0),
    CHECK (due_at IS NULL OR due_at > requested_at),
    CHECK ((status = 'OPEN') = (closed_at IS NULL))
);
CREATE INDEX open_information_requests_by_due
    ON claims.information_requests (due_at, claim_id)
    WHERE status = 'OPEN';

CREATE TABLE claims.information_responses (
    response_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    request_id         UUID NOT NULL REFERENCES claims.information_requests(request_id),
    submitted_by       UUID NOT NULL REFERENCES claims.principals(principal_id),
    response_payload_ciphertext BYTEA NOT NULL,
    submitted_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    correlation_id     UUID NOT NULL
);
CREATE INDEX responses_by_request
    ON claims.information_responses (request_id, submitted_at DESC);

CREATE TABLE claims.information_response_documents (
    response_id        UUID NOT NULL REFERENCES claims.information_responses(response_id),
    document_id        UUID NOT NULL REFERENCES claims.claim_documents(document_id),
    PRIMARY KEY (response_id, document_id)
);

CREATE TABLE claims.assessments (
    assessment_id      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    claim_id           UUID NOT NULL REFERENCES claims.claims(claim_id),
    assessment_type    TEXT NOT NULL,
    findings_ciphertext BYTEA NOT NULL,
    author_id          UUID NOT NULL REFERENCES claims.principals(principal_id),
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    supersedes_id      UUID REFERENCES claims.assessments(assessment_id),
    version            INTEGER NOT NULL CHECK (version > 0),
    UNIQUE (claim_id, assessment_type, version),
    CHECK (supersedes_id IS NULL OR supersedes_id <> assessment_id)
);
CREATE INDEX assessments_by_claim
    ON claims.assessments (claim_id, created_at DESC);

CREATE TABLE claims.decisions (
    decision_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    claim_id           UUID NOT NULL REFERENCES claims.claims(claim_id),
    decision_number    INTEGER NOT NULL CHECK (decision_number > 0),
    outcome            TEXT NOT NULL CHECK (outcome IN ('ACCEPT', 'PARTIAL', 'REJECT')),
    rationale_ciphertext BYTEA NOT NULL,
    decision_state     TEXT NOT NULL DEFAULT 'PENDING_APPROVAL' CHECK (decision_state IN
                       ('PENDING_APPROVAL', 'APPROVED', 'DECLINED', 'COMMUNICATED', 'SUPERSEDED')),
    proposed_by        UUID NOT NULL REFERENCES claims.principals(principal_id),
    decided_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    communicated_at    TIMESTAMPTZ,
    claimant_letter_document_id UUID REFERENCES claims.claim_documents(document_id),
    UNIQUE (claim_id, decision_number),
    CHECK (decision_state <> 'COMMUNICATED' OR communicated_at IS NOT NULL)
);
CREATE UNIQUE INDEX one_live_decision_per_claim
    ON claims.decisions (claim_id)
    WHERE decision_state IN ('PENDING_APPROVAL', 'APPROVED');
CREATE INDEX decisions_by_claim_date
    ON claims.decisions (claim_id, decided_at DESC);

CREATE TABLE claims.decision_approvals (
    approval_id        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    decision_id        UUID NOT NULL REFERENCES claims.decisions(decision_id),
    approver_id        UUID NOT NULL REFERENCES claims.principals(principal_id),
    outcome            TEXT NOT NULL CHECK (outcome IN ('APPROVE', 'DECLINE')),
    comments_ciphertext BYTEA,
    acted_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (decision_id, approver_id)
);

CREATE TABLE claims.settlements (
    settlement_id      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    claim_id           UUID NOT NULL REFERENCES claims.claims(claim_id),
    decision_id        UUID NOT NULL REFERENCES claims.decisions(decision_id),
    amount             NUMERIC(19, 4) NOT NULL CHECK (amount > 0),
    currency_code      CHAR(3) NOT NULL CHECK (currency_code ~ '^[A-Z]{3}$'),
    status             TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN
                       ('PENDING', 'SUBMITTED', 'PROCESSING', 'PAID', 'FAILED', 'CANCELLED')),
    idempotency_key    UUID NOT NULL UNIQUE,
    external_payment_id TEXT UNIQUE,
    initiated_by       UUID NOT NULL REFERENCES claims.principals(principal_id),
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    paid_at            TIMESTAMPTZ,
    CHECK (status <> 'PAID' OR paid_at IS NOT NULL)
);
CREATE INDEX settlements_by_claim
    ON claims.settlements (claim_id, created_at DESC);
CREATE INDEX settlements_reconciliation
    ON claims.settlements (updated_at) WHERE status IN ('SUBMITTED', 'PROCESSING', 'FAILED');

CREATE TABLE claims.audit_events (
    audit_event_id     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    actor_id           UUID REFERENCES claims.principals(principal_id),
    action_code        TEXT NOT NULL,
    entity_type        TEXT NOT NULL,
    entity_id          UUID NOT NULL,
    correlation_id     UUID NOT NULL,
    occurred_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    before_state       JSONB,
    after_state        JSONB,
    source             TEXT NOT NULL CHECK (source IN ('CLAIMANT', 'STAFF', 'SYSTEM', 'INTEGRATION')),
    CHECK (before_state IS NULL OR jsonb_typeof(before_state) = 'object'),
    CHECK (after_state IS NULL OR jsonb_typeof(after_state) = 'object')
);
CREATE INDEX audit_by_entity_time
    ON claims.audit_events (entity_type, entity_id, occurred_at DESC);
CREATE INDEX audit_by_actor_time
    ON claims.audit_events (actor_id, occurred_at DESC) WHERE actor_id IS NOT NULL;

CREATE TABLE claims.outbox_events (
    event_id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    aggregate_type     TEXT NOT NULL,
    aggregate_id       UUID NOT NULL,
    event_type         TEXT NOT NULL,
    schema_version     SMALLINT NOT NULL CHECK (schema_version > 0),
    payload            JSONB NOT NULL,
    occurred_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at       TIMESTAMPTZ,
    attempts           INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_error_code    TEXT,
    CHECK (jsonb_typeof(payload) = 'object')
);
CREATE INDEX outbox_ready_to_publish
    ON claims.outbox_events (next_attempt_at, occurred_at)
    WHERE published_at IS NULL;

CREATE TABLE claims.idempotency_records (
    principal_id       UUID NOT NULL REFERENCES claims.principals(principal_id),
    operation          TEXT NOT NULL,
    idempotency_key    TEXT NOT NULL,
    request_hash       BYTEA NOT NULL CHECK (octet_length(request_hash) = 32),
    response_status    SMALLINT,
    response_body      JSONB,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at         TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (principal_id, operation, idempotency_key),
    CHECK (length(idempotency_key) BETWEEN 1 AND 128),
    CHECK (expires_at > created_at),
    CHECK (response_status IS NULL OR response_status BETWEEN 100 AND 599)
);
CREATE INDEX idempotency_expiry
    ON claims.idempotency_records (expires_at);

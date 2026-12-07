# Insurance Claims Platform — Low-Level Design

## 1. Scope and assumptions

This design turns the platform in the [high-level design](insurance-claims-high-level-design.md) into a relational data model and database contract.

- **Database:** PostgreSQL 16 or later. UUID generation uses `gen_random_uuid()` (available in supported PostgreSQL versions).
- **Deployment model:** one insurer and one logical claims database. Add an insurer/tenant key to all business keys and authorization predicates before adopting a shared multi-insurer database.
- **System of record:** this database owns claim workflow, assignments, information requests, assessments, decisions, payment instructions, and document metadata. The policy administration system and payment/finance system remain authoritative for their respective records.
- **Application boundary:** the application validates authorization, workflow transitions, approval policy, and cross-row business invariants in transactions. Database constraints provide a second line of defense.
- **Privacy:** direct identifiers and free-text incident details are encrypted by the application using managed keys and stored as `BYTEA`; keys are not stored in this database. JSON snapshots must be minimized and treated as sensitive. Documents are stored in encrypted object storage, never as database blobs.
- **Illustrative workflow:** status codes and decision rules below are a starting point only. Product, market, retention, approval, and regulatory owners must approve them before production.

All timestamps are `TIMESTAMPTZ` in UTC. All primary keys are UUIDs unless stated otherwise. Names ending in `_id` are internal UUID keys unless explicitly described as external. Use migrations for schema changes; do not modify production tables manually.

## 2. Logical schema

```mermaid
erDiagram
    PRINCIPALS ||--o{ PRINCIPAL_IDENTITIES : authenticates_as
    PRINCIPALS ||--o| CLAIMANT_PROFILES : has
    PEOPLE ||--o| CLAIMANT_PROFILES : represents
    CLAIMS ||--o{ CLAIM_PARTIES : involves
    PEOPLE ||--o{ CLAIM_PARTIES : participates
    CLAIMS ||--o{ CLAIM_ASSIGNMENTS : assigned
    TEAMS ||--o{ CLAIM_ASSIGNMENTS : owns
    PRINCIPALS ||--o{ CLAIM_ASSIGNMENTS : handles
    CLAIMS ||--o{ CLAIM_STATUS_HISTORY : progresses
    CLAIMS ||--o{ CLAIM_DOCUMENTS : evidence
    CLAIMS ||--o{ INFORMATION_REQUESTS : requests
    INFORMATION_REQUESTS ||--o{ INFORMATION_RESPONSES : receives
    CLAIMS ||--o{ ASSESSMENTS : assessed
    CLAIMS ||--o{ DECISIONS : decided
    DECISIONS ||--o{ DECISION_APPROVALS : approved
    DECISIONS ||--o{ SETTLEMENTS : may_settle
```

`PRINCIPALS` represents authenticated people or service identities; `PEOPLE` contains claim-party identity data. A person may be a claimant, insured, representative, or another participant on different claims. The caller's identity is not inferred from a claim UUID; access is checked through claim-party membership and authorization policy.

## 3. PostgreSQL DDL

The following is a reference schema, intended to be applied in ordered migrations and reviewed against insurer-specific requirements.

```sql
CREATE SCHEMA claims;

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
```

## 4. Data dictionary and important constraints

| Entity | Important columns and types | Integrity / purpose |
|---|---|---|
| `principals`, `principal_identities` | UUID keys; `principal_type` and external `issuer`/`subject` are `TEXT` | Unique identity per issuer and subject; no credentials or access tokens stored. |
| `people`, `claimant_profiles` | Encrypted PII is `BYTEA`; key version is `TEXT`; verification state is constrained `TEXT` | PII remains separate from claim workflow. Verified state requires a verification timestamp. Application must enforce allowed principal type and profile access. |
| `teams`, `team_memberships`, `staff_roles` | UUID keys; validity timestamps are `TIMESTAMPTZ`; role codes are constrained `TEXT` | Partial unique index permits one current membership per team/person while preserving historical memberships. |
| `claim_statuses`, `claim_status_transitions` | Status codes are constrained `TEXT`; sort order is `SMALLINT` | Status catalog and allowed edges are data-driven. Transition enforcement occurs in the same transaction as the claim update and history insert. |
| `claims` | UUID; reference/product/jurisdiction are `TEXT`; incident/report/due times are `TIMESTAMPTZ`; priority is `SMALLINT`; optimistic version is `BIGINT`; encrypted policy/incident values are `BYTEA` | Unique public reference; policy ciphertext and schema version appear together; policy number requires a source system. Version supports compare-and-swap updates. |
| `claim_parties` | UUID keys; role is constrained `TEXT`; `is_primary` is `BOOLEAN` | Unique person-role per claim and at most one primary claimant per claim. A claimant-facing query must verify the authenticated principal's link to a claimant party. |
| `claim_assignments` | UUID keys; assignment and end timestamps are `TIMESTAMPTZ`; optional assignee is UUID | Partial unique index enforces one current assignment per claim. Validate current team membership and staff role in the application before assignment. |
| `claim_status_history` | UUID keys; statuses are foreign keys; reason/message are text; correlation is UUID | Append one row per transition; initial row has null `from_status`. Claim status update and history insert must commit or roll back together. |
| `claim_documents` | UUID; `object_key` and media type are `TEXT`; size is `BIGINT`; SHA-256 is 32-byte `BYTEA`; scan state is constrained `TEXT` | Object key unique; enforce size cap and successful scan before download/use. Object store lifecycle and DB metadata deletion must be coordinated. |
| `information_requests`, `information_responses` | Request items are `JSONB` array; response payload is encrypted `BYTEA`; request due/submission times are `TIMESTAMPTZ` | Responses are append-only. Check requested party belongs to the same claim (see cross-row rules). Do not expose internal notes or other parties' responses. |
| `assessments` | Findings are encrypted `BYTEA`; version is `INTEGER`; superseded assessment is optional UUID | Append revisions rather than overwriting evidence of an earlier assessment. |
| `decisions`, `decision_approvals` | Decision/approval states are constrained `TEXT`; rationale/comments are encrypted `BYTEA`; decision number is `INTEGER` | Unique sequence per claim and at most one live pending/approved decision. Approval thresholds and separation of duties are application policy. |
| `settlements` | Amount is `NUMERIC(19,4)`; currency is 3-letter `CHAR(3)`; external payment ID is optional `TEXT`; idempotency is UUID | Positive amount; unique idempotency and external references; paid state requires `paid_at`. Reconcile asynchronously with finance. |
| `audit_events` | `JSONB` snapshots; actor UUID; action/entity codes and correlation UUID | Append-only by database permissions; snapshots must be redacted/minimized and size-limited by the application. |
| `outbox_events` | Minimal event payload is object `JSONB`; attempts are `INTEGER`; delivery times are `TIMESTAMPTZ` | Insert in same transaction as business update. Consumers are idempotent; publisher claims batches using row locks such as `FOR UPDATE SKIP LOCKED`. |
| `idempotency_records` | Operation/key are `TEXT`; SHA-256 request fingerprint is 32-byte `BYTEA`; response status is `SMALLINT` | Composite key scopes a replay token to principal and operation. Same key with a different request hash must return conflict. Define and enforce retention/expiry cleanup. |

### Type conventions

- **UUID:** internal entity IDs and correlation/idempotency IDs; do not use as a substitute for authorization.
- **TEXT:** codes and variable-length strings. Use allow-listed checks for controlled values; avoid PostgreSQL enums for workflow values that must evolve with products.
- **TIMESTAMPTZ:** event times and deadlines; store in UTC and render in the user's locale.
- **NUMERIC(19,4):** monetary values; never use floating point for money. Confirm scale, rounding, and multi-currency rules per product.
- **JSONB:** versioned flexible questionnaire or event structures only. Keep searchable, frequently constrained fields relational and validate JSON schemas in the application.
- **BYTEA:** application-encrypted sensitive values and binary digests; binary evidence itself belongs in object storage.

## 5. Transaction and workflow rules

### Claim submission

In one database transaction:

1. Insert the claim with status `SUBMITTED`, encrypted incident data, creator, and a generated unique reference.
2. Insert claimant and other party links; ensure exactly one primary claimant.
3. Insert initial status history with `from_status = NULL`.
4. Insert an audit event and a minimal `ClaimSubmitted` outbox event.
5. Commit before returning the claim reference.

Generate the public reference using a database sequence or dedicated reference allocator. It must not expose internal UUIDs or encode personal/policy data. Handle unique collisions by retrying reference allocation, not by weakening the unique constraint.

### Status transition

Within a transaction, lock the claim row (`SELECT ... FOR UPDATE`) or use optimistic concurrency (`WHERE claim_id = :id AND version = :expected_version`). Confirm the requested edge exists in `claim_status_transitions`; validate required fields/approvals and caller authorization; update `status_code`, `updated_at`, and `version`; append status history, audit, and outbox records. A stale version returns a conflict to the client. Never update status without the matching history/outbox writes.

### Assignment

End the current assignment and create the replacement in one transaction. Verify the assignee is active, has required staff role, and is currently a member of the selected team. The partial unique index is the final guard against concurrent assignment. Queue reads must also be scoped to teams the requesting staff member may access.

### Request and response

Create a request and move the claim to `WAITING_FOR_CLAIMANT` atomically. Bind its `requested_from` party to the same `claim_id` using an application check or the composite-FK option below. On response, insert an immutable response and attachment links, close the request, transition the claim to `IN_REVIEW`, and append audit/outbox events in one transaction. A request can have multiple response attempts; define whether incomplete submissions keep it open.

### Decision and settlement

A decision proposal is not a final decision. Enforce approver eligibility, approval count, and separation of duties in the application using the current role/approval policy. Commit the approved decision and claim status transition together. Create a settlement only from an approved eligible decision. A payment adapter submits using the settlement idempotency key and updates state from verified payment-system responses; never infer `PAID` from a successful API submission alone.

## 6. Cross-row rules and database enforcement

Simple row-level rules are encoded with `NOT NULL`, `CHECK`, `UNIQUE`, and foreign keys. These additional rules span rows and must be enforced transactionally in the service or by carefully reviewed constraint triggers:

1. `claim_parties.principal_id`, when populated, must be a `CLAIMANT` principal for a claimant role or otherwise be explicitly authorized for that role.
2. Every submitted claim has exactly one primary claimant party; every information request's `requested_from` party belongs to that request's claim.
3. Only staff principals with active team membership may be assigned; a staff role is required for each action.
4. A status edge must be active in the transition matrix; terminal statuses cannot transition unless a formally approved reopen flow is added.
5. A `SETTLED` claim requires an approved decision and the required settlement state; a `REJECTED` claim requires an approved rejection decision.
6. A decision approver must differ from the proposer when policy requires separation of duties; approval thresholds vary by product/amount.
7. An information response document must belong to the same claim as its request.
8. A decision letter document must belong to the same claim as its decision.
9. A settlement's decision must belong to the same claim as the settlement.

For rules 2, 7, 8, and 9, consider composite foreign keys to make claim ownership declarative. For example, expose `UNIQUE (claim_id, claim_party_id)` on a party relation that carries both columns and reference both from information requests. Alternatively, use `BEFORE INSERT/UPDATE` constraint triggers. Choose one approach in implementation and test concurrent updates; do not rely on UI validation.

## 7. Data access, retention, and operations

- The application database role receives only required `SELECT`/`INSERT`/`UPDATE` permissions. A separate migration role owns DDL. Deny `UPDATE` and `DELETE` on `audit_events`; use a separate, controlled retention procedure for legally authorized disposition.
- Use row-level security only if the connection identity is reliably bound to the authenticated principal and transaction context. Otherwise enforce access in the service and test every endpoint for cross-claim access. Never trust a client-supplied principal ID.
- Keep claimant-safe timelines as an explicit projection of status history and permitted communication; do not return internal audit snapshots, assessments, notes, or raw status metadata.
- Encrypt database volumes, backups, replicas, and WAL; use managed key rotation. Back up object storage consistently with metadata and test restore workflows.
- Partition high-volume `audit_events` and possibly `outbox_events` by time only after volume and retention needs are measured. Add retention jobs for idempotency and outbox rows; preserve required claims/audit records under approved legal holds.
- Monitor connection saturation, slow queries, lock waits, dead tuples, replication lag, outbox backlog/age, failed scans, and settlement reconciliation exceptions.
- Queue and dashboard indexes above are initial candidates. Validate with realistic query plans and production-like data; add indexes only for observed access patterns because every index increases write/storage cost.

## 8. Migration, concurrency, and test requirements

- Ship changes through versioned, reversible migrations where practical. Backfill in bounded batches; avoid long table locks for large production datasets.
- Use optimistic claim version checks for ordinary edits and row locking for transitions or other mutually exclusive actions.
- Ensure all retryable write APIs use idempotency records, and all message consumers deduplicate by event ID.
- Test uniqueness under concurrent claimant submission, duplicate assignment attempts, competing status transitions, repeated payment callbacks, and retries with changed request bodies.
- Test referential integrity and authorization for different principals, teams, claim parties, and document/request pairings; test deletion/retention and restore procedures.
- Validate encryption/key rotation and ensure plaintext PII, free text, document contents, and sensitive event payloads do not appear in logs, traces, or dead-letter queues.

## 9. Items to finalize with the insurer

1. PostgreSQL hosting/version, availability topology, data residency, encryption/key ownership, and recovery objectives.
2. Product-specific claim statuses/transitions, closure and reopen rules, priority/service clock calculations, and claimant-visible timeline events.
3. Identity proofing, person matching, representative authorization, staff/team role mapping, and decision approval thresholds.
4. Policy identifier sensitivity, required policy snapshot fields, incident-data schema, and field-level retention/deletion policy.
5. Evidence formats/size limits, malware-scanning SLA, retention class definitions, and legal-hold behavior.
6. Currency precision, settlement limits, payment reference lifecycle, and reconciliation contract.
7. Audit immutability requirements, partition/retention policy, analytics extracts, and subject-access/deletion handling.

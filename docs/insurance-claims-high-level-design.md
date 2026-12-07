# Insurance Claims Platform — High-Level Design

## 1. Purpose and scope

Provide a secure claims experience for two primary user groups:

- **Claimants** can report an incident, follow claim progress, respond to requests for information, upload supporting evidence, and receive decisions.
- **Claims staff** can work incoming claims, assess evidence, request information, record decisions, progress claims to settlement or rejection, and monitor team workload and performance.

This design covers the digital claims platform and its integration boundaries. It does not prescribe claim-specific rules, coverage interpretation, legal wording, or jurisdictional retention periods; those must be supplied by the insurer and configured for each product and market.

## 2. Design principles

1. Keep claim state changes explicit, validated, and auditable.
2. Treat claimant and policy data, claim notes, and evidence as sensitive information.
3. Keep the claimant experience responsive while handling notifications and external integrations asynchronously.
4. Make workflow stages and decision rules configurable rather than embedding product-specific policy in user interfaces.
5. Start with a modular application and clear domain boundaries; split independently scaling or independently owned capabilities into services when operational evidence justifies it.

## 3. Users and primary journeys

### Claimant

1. Sign in or verify identity using the insurer's approved identity process.
2. Submit an incident report, identify the relevant policy when possible, and provide required details.
3. Receive a claim reference and confirmation.
4. View the current status, significant milestones, and outstanding actions.
5. Respond to a request for information and upload supporting documents or images.
6. Receive a decision and, when applicable, settlement progress or next steps.

### Claims staff

1. Open a role- and team-scoped work queue, filter and sort claims, and claim or assign work.
2. Review the submitted report, policy context, evidence, and claim history.
3. Record assessments and internal notes; request information from the claimant when needed.
4. Progress the claim through valid workflow transitions.
5. Record an authorized settlement or rejection decision with rationale and required approvals.
6. View operational dashboards for queue size, age, status, and team throughput.

## 4. Proposed architecture

```mermaid
flowchart LR
    Claimant[Claimant Web or Mobile] --> Edge[CDN, WAF and API Gateway]
    Staff[Claims Staff Console] --> Edge
    Edge --> Identity[Identity Provider]
    Edge --> App[Claims Application API]
    App --> Claims[Claims Workflow and Domain Modules]
    Claims --> DB[(Transactional Database)]
    Claims --> Docs[Document Service]
    Docs --> ObjectStore[(Encrypted Object Storage)]
    Claims --> Outbox[Transactional Outbox]
    Outbox --> Bus[Message Broker]
    Bus --> Notify[Notification Service]
    Bus --> Integrations[Integration Adapters]
    Integrations --> Policy[Policy Administration]
    Integrations --> Payments[Payment or Finance]
    Integrations --> Comms[Email, SMS or Letter Provider]
    Bus --> Analytics[Reporting Pipeline]
    Analytics --> Warehouse[(Analytics Store)]
    Staff --> Analytics
```

### Components and responsibilities

| Component | Responsibility |
|---|---|
| Claimant web/mobile experience | Incident intake, claim status, requested-information tasks, secure uploads, and decision presentation. |
| Claims staff console | Team queues, claim workspace, assessment, assignment, decision capture, and operational dashboards. |
| Edge/API gateway | TLS termination, request routing, rate limits, web application firewall, and API-level access controls. |
| Identity provider | Authentication, MFA where required, account recovery, and staff single sign-on. Supports the insurer's approved claimant verification method. |
| Claims application | API and domain modules for intake, policy association, workflow, assignment, assessment, decisions, and audit. Enforces authorization and state-transition rules. |
| Document service | Upload authorization, file validation, metadata, malware scanning, access control, and retention/deletion lifecycle. Binary files live outside the transactional database. |
| Transactional database | System of record for claims, workflow state, assignments, requests, decisions, and audit references. |
| Outbox and message broker | Reliably publishes committed domain events for notifications, integrations, and analytics without coupling those workloads to user requests. |
| Integration adapters | Isolate insurer-specific policy, payment/finance, correspondence, and other system protocols from claims-domain logic. |
| Reporting pipeline and analytics store | Read-optimized, access-controlled operational and historical reporting. Sensitive fields are minimized or masked for analytics. |

## 5. Domain model and workflow

Core records include:

- **Claim**: reference, claimant/policy references, incident details, product/jurisdiction, current status, timestamps, and version.
- **Party**: claimant, insured, representative, and other involved parties, with relationship and verification state.
- **Assignment**: owner, team, priority, assignment history, and due dates.
- **Evidence**: document metadata, storage reference, scan state, uploader, and retention classification.
- **Information request**: requested items, recipient, due date, response state, and associated evidence.
- **Assessment**: structured findings and internal notes with author and timestamp.
- **Decision**: outcome, rationale, decision-maker, approval history, and communication status.
- **Payment instruction**: settlement amount/currency, approval state, idempotency reference, and external payment status, if settlement is in scope.
- **Audit event**: actor, action, entity, timestamp, correlation ID, and appropriate before/after state references.

Illustrative statuses are `Submitted`, `Triage`, `In Review`, `Waiting for Claimant`, `Waiting for External Information`, `Decision Pending Approval`, `Settled`, and `Rejected`. The insurer must approve the actual status model, transitions, service-level clocks, and reopening rules.

The application validates transitions server-side. For example, a claim cannot be settled or rejected until required fields and approvals are present. A request for information moves the claim to a waiting state; a claimant response creates an auditable event and returns the claim to an actionable queue. Decision and payment actions use idempotency controls to prevent duplicate outcomes or payments.

## 6. Key interactions and interfaces

Representative APIs (exact schemas and versioning to be defined during detailed design):

- `POST /claims` — submit an incident report and create a claim.
- `GET /claims/{claimId}` — return claimant-visible claim details after ownership checks.
- `GET /claims/{claimId}/timeline` — return a filtered, claimant-safe progress history.
- `POST /claims/{claimId}/documents` — create an authorized upload session.
- `POST /claims/{claimId}/information-responses` — submit requested information.
- `GET /staff/claims` — search/filter the staff queue within the caller's permitted team scope.
- `POST /staff/claims/{claimId}/assignments` — assign or claim work.
- `POST /staff/claims/{claimId}/information-requests` — request further information.
- `POST /staff/claims/{claimId}/decisions` — record an authorized decision.
- `POST /staff/claims/{claimId}/settlements` — initiate an approved settlement, if applicable.

Use OpenAPI for synchronous APIs and a versioned event schema for asynchronous messages. Publish domain events such as `ClaimSubmitted`, `ClaimAssigned`, `InformationRequested`, `InformationReceived`, `DecisionRecorded`, and `SettlementUpdated`. Events carry identifiers and minimal necessary data, not evidence contents or unnecessary personal information.

## 7. Security, privacy, and audit

- Enforce least privilege with separate claimant and staff policies; staff access is scoped by role, team, and claim assignment as appropriate.
- Check claim ownership on every claimant request; never rely on an unguessable claim ID as authorization.
- Require MFA/SSO for staff and use the insurer-approved identity proofing and account recovery flows for claimants.
- Encrypt traffic in transit and data at rest, including backups and document storage; manage keys using the organization's key-management service.
- Use short-lived, claim-scoped upload/download links. Validate file type and size, scan uploads before staff access, and quarantine unsafe or unscanned files.
- Keep immutable or tamper-evident audit records for access to sensitive claims, assignments, status changes, evidence actions, and decisions. Restrict access to internal notes so they never leak through claimant-facing APIs.
- Apply approved retention, deletion, legal hold, data residency, and subject-rights policies by jurisdiction and data class.
- Exclude credentials, full documents, and unnecessary personal data from logs, traces, and analytics. Mask sensitive values and restrict production support access.
- Threat model the flows for account takeover, insecure direct object access, malicious uploads, insider misuse, duplicate payment, and notification disclosure.

## 8. Reliability and operational qualities

- Use database transactions for claim changes and the outbox record; consumers must be idempotent and tolerate duplicate or delayed events.
- Keep core intake and staff work independent of notification-provider availability. Retry transient integration failures with bounded backoff and route exhausted failures to a monitored dead-letter queue.
- Apply timeouts, circuit breakers, correlation IDs, and operational alerts to integrations. Reconcile payment state with the finance/payment system before treating settlement as complete.
- Back up the transactional database and object storage; regularly test restore and disaster-recovery procedures.
- Instrument API latency/error rate, queue age and volume, stuck workflow states, upload scan failures, event lag, integration failures, and payment reconciliation exceptions.
- Proposed initial objectives for business validation: 99.9% monthly availability for core claim access/intake; p95 under 500 ms for common non-upload reads; agree recovery point/time objectives with business continuity owners. Uploads and external-system-dependent operations have separate objectives.

## 9. Workload and performance reporting

Provide operational views by team, status, priority, age, and assigned adjuster. Useful measures include new claims, unassigned claims, work in progress, claims awaiting claimant response, aging against configured service targets, time to first review, decision throughput, and settlement/rejection volumes. Define metric formulas and permissions with operations leadership; distinguish live operational counts from warehouse-backed historical trends. Avoid using individual productivity metrics without appropriate context and governance.

## 10. Deployment and evolution

Deploy the web experiences and stateless application behind managed ingress/API gateway. Use a managed relational database, encrypted object storage, managed message broker, secrets/key management, centralized monitoring, and isolated non-production environments. Apply infrastructure as code, automated tests, dependency/security scanning, and staged releases with rollback capability.

Begin with modular domain boundaries in the claims application and asynchronous event contracts for integrations. Extract document processing, notifications, or other modules into independently deployed services only when their scaling, security, availability, or team ownership requirements warrant the added operational complexity.

## 11. Decisions and open questions

Confirm before detailed design:

1. Which insurance lines, jurisdictions, policy systems, and claim volumes are in scope?
2. What claimant verification, staff roles, team boundaries, and approval thresholds apply?
3. What statuses, decision authorities, service targets, reopening rules, and escalation paths are required?
4. Which payment, correspondence, identity, document-management, and analytics systems must be integrated?
5. What are the regulatory requirements for data residency, retention, audit, accessibility, and claimant communications?
6. What availability, recovery, peak-load, and reporting freshness objectives should be contractual?
7. Is settlement execution part of this platform, or does it only hand approved instructions to a finance system?

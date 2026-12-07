# Insurance Claims Platform

Java 25 / Spring Boot 4.2.0 Maven multi-module starter for the claims platform in `docs/insurance-claims-high-level-design.md` and `docs/insurance-claims-low-level-design.md`.

## Services

| Module | Responsibility |
|---|---|
| `claims-service` | OAuth2-protected claims API, PostgreSQL system of record, Flyway schema migrations, and transactional outbox publisher. |
| `notification-service` | Independent Kafka consumer group for claimant-facing notification events. The provider adapter is an integration point; this starter logs events without sending personal data. |
| `audit-service` | Independent Kafka consumer group for operational event projection. The authoritative audit row is written in the claims database transaction. |
| `claims-events` | Versioned event contract shared by producers and consumers. |

Claims are committed to PostgreSQL together with status history, audit data, and an outbox event. A scheduled publisher leases pending outbox rows and publishes them to Kafka with producer idempotence enabled. Consumers use separate groups, so each receives the event stream independently. Kafka delivery is at least once; downstream side effects must be idempotent on `eventId`.
Topics are configured with six partitions by default for parallel consumption; production replication factor must be raised to match the Kafka cluster.

## Prerequisites

- JDK 25
- Maven 3.10.2+
- Docker Compose v2
- An OIDC provider issuing JWTs whose `iss` matches `OIDC_ISSUER_URI`. Claimant tokens need the `claims.claimant` scope; staff tokens need `claims.staff`.

## Local development

Create a local `.env` file (never commit it) with:

```text
POSTGRES_PASSWORD=<local database password>
OIDC_ISSUER_URI=<OIDC issuer URL reachable by the claims-service container>
CLAIMS_JWT_AUDIENCE=<audience value expected in access-token aud>
CLAIMS_PII_KEY_BASE64=<base64 encoding of a randomly generated 32-byte key>
```

In PowerShell, generate a fresh local encryption key with:

```powershell
[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
```

Use the resulting value only in a local secret store or `.env`; do not commit it. The PII key must be retained and managed with a KMS/Vault in production. Losing it makes encrypted personal and incident data unreadable. The sample AES-GCM encryptor uses a configured key version; implement KMS-backed envelope encryption and key rotation before production.

Start PostgreSQL, Kafka, and all three services:

```powershell
docker compose up --build
```

Flyway applies `V1__claims_schema.sql` and `V2__seed_intake_queue.sql` to the `claims` schema at claims-service startup. PostgreSQL and Kafka are configured as single-node, plaintext local-development instances; they are not production HA or security configurations. The OIDC provider is external and must be reachable from the claims-service container. Use separate least-privilege migration/runtime database roles and authenticated TLS connections for production.

Build and run checks without containers:

```powershell
mvn -B clean verify
```

To run a service directly, start PostgreSQL and Kafka first, set the environment variables above, then run `mvn -pl claims-service -am spring-boot:run` (or replace the module with `notification-service` or `audit-service`).

## API outline

All API calls except `/actuator/health` require a bearer JWT. Request/response DTOs are validated and do not return encrypted or internal-only fields.

| Method and path | Scope | Purpose |
|---|---|---|
| `POST /api/v1/claims` | `claims.claimant` | Submit incident details and encrypted claimant contact information; returns the claim reference and initial status. |
| `GET /api/v1/claims/{claimId}` | `claims.claimant` | Retrieve the caller's own claim summary. Ownership is verified against the authenticated issuer and subject. |
| `GET /api/v1/staff/claims?status=SUBMITTED&limit=50` | `claims.staff` | List claims assigned to one of the caller's active teams. |
| `POST /api/v1/staff/claims/{claimId}/assignment` | `claims.staff` | Claim an unassigned team-queue item; caller must have an active membership in the requested team. |
| `PUT /api/v1/staff/claims/{claimId}/status` | `claims.staff` | Execute a configured status transition for a claim assigned to the caller's active team. |
| `GET /actuator/health` | Public, minimal | Liveness/readiness status without component details. |

`X-Correlation-ID` is accepted when it is a UUID; otherwise the API creates one and returns it in the response header. The identifier is attached to structured logs, audit records, and Kafka events.

Example request (replace the bearer token and values):

```http
POST /api/v1/claims
Authorization: Bearer <OIDC access token with claims.claimant>
Content-Type: application/json

{
  "productCode": "AUTO",
  "jurisdictionCode": "US-CA",
  "incidentAt": "2026-12-01T10:15:00Z",
  "incidentDetails": "Incident description",
  "policySystemCode": "POLICY_ADMIN",
  "externalPolicyId": "external-policy-reference",
  "policyNumber": "policy-number",
  "claimant": {
    "givenName": "Example",
    "familyName": "Claimant",
    "email": "claimant@example.com",
    "phone": "+15555550100",
    "address": "Example address"
  }
}
```

## Operational and security notes

- HTTP, claim transaction, outbox publishing, and Kafka consumption boundaries emit structured ECS logs; logs intentionally exclude request bodies, contact details, and incident text.
- Spring Security validates JWT issuer, signature, configured audience, and token scopes. Add rate limiting and integrate staff identity lifecycle/entitlements before production.
- PII and incident free text are AES-256-GCM encrypted before database persistence. Database, backups, Kafka transport, and persistent volumes must also be encrypted in production.
- The claims API uses parameterized SQL, transaction boundaries, schema constraints, team-membership checks, ownership checks, and a bounded staff queue. Only the claims service owns the claims schema.
- Kafka consumers currently provide explicit integration seams and log event metadata only. Listener failures retry and then route to `claims.events.dlt`; configure notification-provider delivery, durable consumer-side projections, and DLT monitoring/operations before production.
- The database migration seeds an `INTAKE` team and service principal. Provision each staff identity as a `STAFF` principal and grant active `team_memberships` through the insurer's staff lifecycle/entitlement process; the API does not expose team administration.
- The first authenticated staff queue request creates the principal from the token's trusted issuer/subject. An administrative provisioning process must then create the active team membership before the user can see or claim the intake queue.
- Kafka concurrency, database pool size, JVM heap sizing, and replicas are configurable. Scale stateless app replicas horizontally; retain a shared PostgreSQL/Kafka deployment with production-grade replication, backups, monitoring, and tested recovery procedures.
- The schema's status graph is illustrative. Decision approvals, settlement/payment integration, document storage/scanning, information-request endpoints, and product-specific workflow rules require implementation and insurer validation before production use.

See the HLD/LLD under `docs/` for the domain model, SQL constraints, and remaining business decisions.

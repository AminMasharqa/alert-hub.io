# Alert Hub — Technical Architecture Specification

**Document ID:** `ALH-ARCH-001`
**Status:** Baseline / Approved for Implementation
**Audience:** Backend Engineering, Platform/SRE, QA
**Source of truth:** *Alert Hub — MST Project* functional specification

| Field | Value |
|---|---|
| Architecture style | Microservices (10 services), event-driven core, polyglot persistence |
| Primary language / runtime | Java 21 (LTS), Spring Boot 3.3.x, Spring Cloud 2023.0.x |
| Synchronous transport | HTTP/REST via Spring Cloud OpenFeign (blue edges in the source diagram) |
| Asynchronous transport | Apache Kafka 3.7 (red edges in the source diagram) |
| Relational store | MySQL 8.0 (schema-per-service) |
| Document store | MongoDB 7.0 (`logs` collection, Logger service only) |
| API documentation | springdoc-openapi 2.x (OpenAPI 3.1) |
| Orchestration target | Kubernetes via Minikube (local), manifests portable to managed K8s |

> **Language note.** Implementation snippets in this document are Java/Spring Boot because the
> functional specification mandates SLF4J, OpenFeign, and Spring-style Swagger annotations.
> Operational tooling that is language-agnostic (the provider fixture generator in
> Appendix D) is given as a complete, runnable Python script.

---

## Table of Contents

1. [Executive Summary & System Blueprint](#1-executive-summary--system-blueprint)
2. [Detailed Microservice Breakdown](#2-detailed-microservice-breakdown)
3. [Domain Logic & Engine Specifications](#3-domain-logic--engine-specifications)
4. [Analytics & Messaging Pipeline](#4-analytics--messaging-pipeline)
5. [OpenAPI (Swagger) & Quality Assurance Standards](#5-openapi-swagger--quality-assurance-standards)
6. [Minikube & Kubernetes Deployment Blueprint](#6-minikube--kubernetes-deployment-blueprint)
- [Appendix A — Kafka Topic Catalogue](#appendix-a--kafka-topic-catalogue)
- [Appendix B — Environment Variable Contract](#appendix-b--environment-variable-contract)
- [Appendix C — Error Code Catalogue](#appendix-c--error-code-catalogue)
- [Appendix D — Provider Fixture Generator (Python)](#appendix-d--provider-fixture-generator-python)
- [Appendix E — Open Questions & Resolved Ambiguities](#appendix-e--open-questions--resolved-ambiguities)

---

## 1. Executive Summary & System Blueprint

### 1.1 Purpose

Alert Hub observes task-management platforms (GitHub, Jira, ClickUp), evaluates
manager-defined **metrics** and **actions** against the ingested data, and delivers
notifications by **SMS** or **Email** when a boolean condition matrix evaluates to `true`.
It additionally exposes an **Evaluation** capability that answers analytical questions about
developer workload and pushes the answer to the manager's inbox.

### 1.2 System Workflow (end to end)

```
 ┌──────────────┐   1. INGESTION      Loader polls /data/{provider}/ hourly (or on demand),
 │  Data files  │──────────────────►  parses {provider}_yyyy_mm_ddThh_mm_ss, normalises
 │ GitHub/Jira/ │                     nulls, maps provider keys → canonical schema,
 │   ClickUp    │                     persists into platformInformation.
 └──────────────┘
        │
        ▼
 ┌──────────────┐   2. SCHEDULING     Action service cron (every 30 min) selects actions
 │   Action +   │──────────────────►  where is_enabled=true AND is_deleted=false AND
 │  Scheduler   │                     day/time match → publishes JobMessage to jobs topic.
 └──────────────┘
        │
        ▼
 ┌──────────────┐   3. CONDITION      Processor consumes jobs, resolves each metric ID via
 │  Processor   │──────────────────►  Metric service (Feign), runs count queries against
 │  (DNF engine)│      EVALUATION     platformInformation, evaluates OR-of-ANDs matrix.
 └──────────────┘
        │ threshold met
        ▼
 ┌──────────────┐   4. MESSAGING      Processor produces NotificationMessage to
 │    Kafka     │──────────────────►  notifications.email or notifications.sms according
 │   topics     │                     to action_type.
 └──────────────┘
        │
        ▼
 ┌──────────────┐   5. DELIVERY       Sender Email / Sender SMS consume their topic and
 │ Sender Email │──────────────────►  dispatch via SMTP / SMS gateway, with retry +
 │ Sender SMS   │                     dead-letter handling.
 └──────────────┘
        │
        ▼
 ┌──────────────┐   6. LOGGING        Processor + both senders emit structured SLF4J events
 │    Logger    │──────────────────►  through a Kafka Logback appender; Logger service
 │  (MongoDB)   │                     persists them as documents in the logs collection.
 └──────────────┘
```

A parallel, user-initiated path exists: **Client → User → Security (authorise) → target
service**, covering manual scan triggers, manual action execution, and evaluation requests.

### 1.3 System Architecture Diagram (Mermaid)

```mermaid
flowchart TB
    subgraph EXT["External Providers (file drops)"]
        GH["GitHub<br/>/data/github/*.json"]
        JR["Jira<br/>/data/jira/*.json"]
        CU["ClickUp<br/>/data/clickup/*.json"]
    end

    subgraph EDGE["Edge / Client Plane"]
        CL["Client · Postman · Frontend"]
    end

    subgraph AUTH["Identity Plane"]
        USR["User Service :8088<br/>(MySQL: alerthub_user)"]
        SEC["Security Service :8082<br/>(stateless JWT authority)"]
    end

    subgraph CORE["Core Domain Plane"]
        LDR["Loader Service :8081<br/>(MySQL: alerthub_platform)"]
        MTR["Metric Service :8084<br/>(MySQL: alerthub_metric)"]
        ACT["Action Service :8083<br/>+ Job Scheduler<br/>(MySQL: alerthub_action)"]
        PRC["Processor Service :8085<br/>(stateless DNF engine)"]
        EVL["Evaluation Service :8089<br/>(read-only on platform DB)"]
    end

    subgraph MSG["Messaging Plane (Kafka)"]
        TJOB[["alerthub.jobs"]]
        TEML[["alerthub.notifications.email"]]
        TSMS[["alerthub.notifications.sms"]]
        TLOG[["alerthub.logs"]]
    end

    subgraph DLV["Delivery Plane"]
        SEM["Sender Email :8086"]
        SSM["Sender SMS :8087"]
    end

    subgraph OBS["Observability Plane"]
        LOG["Logger Service :8090"]
        MGO[("MongoDB<br/>logs collection")]
    end

    GH --> LDR
    JR --> LDR
    CU --> LDR

    CL -->|REST + Bearer JWT| USR
    USR -->|Feign: /auth/validate, /auth/authorize| SEC
    CL -->|REST| ACT
    CL -->|REST| MTR
    CL -->|REST| EVL
    CL -->|REST: manual scan| LDR

    ACT -->|Feign: metric existence check| MTR
    ACT ==>|produce JobMessage| TJOB
    TJOB ==>|consume| PRC
    PRC -->|Feign: GET /metrics/batch| MTR
    PRC -->|Feign: POST /platform-information/count| LDR
    PRC ==>|produce| TEML
    PRC ==>|produce| TSMS
    EVL -->|read| LDR
    EVL ==>|produce EvaluationReport| TEML

    TEML ==>|consume| SEM
    TSMS ==>|consume| SSM

    PRC -.->|SLF4J → Kafka appender| TLOG
    SEM -.->|SLF4J → Kafka appender| TLOG
    SSM -.->|SLF4J → Kafka appender| TLOG
    TLOG ==>|consume| LOG
    LOG --> MGO

    classDef svc fill:#f8d7e6,stroke:#b3527d,color:#1a1a1a;
    classDef topic fill:#e8e8e8,stroke:#666,color:#1a1a1a;
    class USR,SEC,LDR,MTR,ACT,PRC,EVL,SEM,SSM,LOG svc;
    class TJOB,TEML,TSMS,TLOG topic;
```

**Edge legend**

| Notation | Meaning |
|---|---|
| `-->` solid thin | Synchronous REST (OpenFeign or direct client call) |
| `==>` solid thick | Kafka produce/consume |
| `-.->` dotted | Asynchronous, fire-and-forget log emission |

### 1.4 Service Inventory

| # | Service | Port | Persistence | Inbound | Outbound |
|---|---|---|---|---|---|
| 1 | Loader | 8081 | MySQL `alerthub_platform` | REST (manual scan), filesystem | — |
| 2 | Security | 8082 | none (stateless; Redis optional for token denylist) | REST | Feign → User |
| 3 | Action | 8083 | MySQL `alerthub_action` | REST, internal cron | Feign → Metric, Security; Kafka → `jobs` |
| 4 | Metric | 8084 | MySQL `alerthub_metric` | REST | Feign → Security |
| 5 | Processor | 8085 | none (stateless) | Kafka `jobs`, REST (manual trigger) | Feign → Metric, Loader; Kafka → notifications, logs |
| 6 | Sender Email | 8086 | none | Kafka `notifications.email` | SMTP; Kafka → logs |
| 7 | Sender SMS | 8087 | none | Kafka `notifications.sms` | SMS gateway; Kafka → logs |
| 8 | User | 8088 | MySQL `alerthub_user` | REST | Feign → Security |
| 9 | Evaluation | 8089 | none (reads via Loader API) | REST | Feign → Loader; Kafka → `notifications.email` |
| 10 | Logger | 8090 | MongoDB `alerthub_logs` | Kafka `logs`, REST (fallback + query) | — |

### 1.5 Foundational Architecture Decisions

| ID | Decision | Rationale | Consequence |
|---|---|---|---|
| ADR-01 | **Schema-per-service** on a shared MySQL instance | Preserves bounded-context ownership without paying for four database servers in a Minikube-scale deployment | No cross-schema joins; Evaluation must read `platformInformation` through the Loader API, not by direct JDBC |
| ADR-02 | **Kafka is the only asynchronous transport**; the "Jobs Queue" and "Notifications Queue" from the source diagram are both Kafka topics | One broker to operate, one client library, uniform retry/DLQ semantics | Ordering guaranteed per partition only; partition key is `actionId` |
| ADR-03 | **Security is a stateless Policy Decision Point; User is the system of record** | The source diagram gives User a database and Security none; splitting AuthN policy from identity storage keeps the token authority horizontally scalable | Security calls User over Feign for credential and role lookup; User calls Security to validate incoming tokens |
| ADR-04 | **Logs travel over Kafka, not HTTP** | A synchronous HTTP log sink couples request latency of Processor/Senders to Logger availability | A custom Logback appender is required (§4.3); an HTTP endpoint remains as a break-glass fallback |
| ADR-05 | **Metric primary key is `BIGINT AUTO_INCREMENT`, not `UUID`** | The `condition` matrix stores metric identifiers as integers (`[[1,2],[3]]`); a UUID cannot be an element of that array | A `public_id CHAR(36)` UUID column is added for external references; see Appendix E |
| ADR-06 | **Soft delete for actions, hard delete for nothing in the domain tables** | Spec requires deleted actions to remain in the database | Every read path must filter `is_deleted = false` unless explicitly querying history |
| ADR-07 | **Idempotency keys on all notification messages** | Kafka delivers at-least-once; duplicate SMS/email to a manager is a user-visible defect | `messageId = UUIDv5(actionId + scheduledRunAt)`; senders deduplicate on it |
| ADR-08 | **All timestamps are stored and transported as UTC `Instant`** | Multi-provider ingestion plus cron scheduling across time zones | Scheduling comparisons convert to the configured business zone `ALERTHUB_BUSINESS_TZ` at evaluation time only |

---

## 2. Detailed Microservice Breakdown

Every service in §2 follows the same internal package layout:

```
com.alerthub.<service>
├── api            // @RestController, request/response DTOs, OpenAPI annotations
├── domain         // entities, value objects, domain exceptions
├── service        // application services (the layer under unit test)
├── repository     // Spring Data JPA / Mongo repositories
├── messaging      // Kafka producers, consumers, message DTOs
├── client         // OpenFeign interfaces + fallbacks
├── config         // Spring configuration, security filter chain, Kafka config
└── error          // @RestControllerAdvice, ApiErrorResponse mapping
```

---

### 2.1 Loader Service

#### 2.1.1 Core Responsibility & Context Scope

**Owns:** the canonical `platformInformation` table and everything that writes to it.
**Does:** discover new provider files, parse, normalise, map to the canonical schema, persist,
and record which files have already been consumed. Exposes a read API over
`platformInformation` so that Processor and Evaluation never touch the table directly (ADR-01).

**Out of scope:** condition evaluation, notification, authorisation decisions.

#### 2.1.2 Data Model & DB Schema — `alerthub_platform`

```sql
CREATE TABLE platform_information (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    scan_timestamp   DATETIME(3)  NOT NULL COMMENT 'Time of the scan, per spec note 2',
    provider         ENUM('GITHUB','JIRA','CLICKUP') NOT NULL,
    owner_id         VARCHAR(64)      NULL,
    project          VARCHAR(255)     NULL,
    tag              VARCHAR(255)     NULL,
    label            ENUM('bug','documentation','duplicate','enhancement',
                          'good_first_issue','help_wanted','invalid',
                          'question','wontfix')            NULL,
    developer_id     VARCHAR(64)      NULL,
    task_number      VARCHAR(64)      NULL,
    environment      VARCHAR(64)      NULL,
    user_story       VARCHAR(512)     NULL,
    task_point       INT          NOT NULL DEFAULT 0 COMMENT 'NULL numeric normalised to 0',
    sprint           VARCHAR(64)      NULL,
    source_file      VARCHAR(255) NOT NULL,
    row_hash         CHAR(64)     NOT NULL COMMENT 'SHA-256 of the normalised record',
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_platform_dedup (source_file, row_hash),
    KEY idx_label_scan (label, scan_timestamp),
    KEY idx_dev_scan   (developer_id, scan_timestamp),
    KEY idx_proj_label_scan (project, label, scan_timestamp)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE scan_ledger (
    id             BIGINT      NOT NULL AUTO_INCREMENT,
    provider       ENUM('GITHUB','JIRA','CLICKUP') NOT NULL,
    file_name      VARCHAR(255) NOT NULL,
    file_timestamp DATETIME     NOT NULL COMMENT 'Parsed from the filename suffix',
    status         ENUM('PENDING','SUCCESS','FAILED','SKIPPED') NOT NULL,
    record_count   INT          NOT NULL DEFAULT 0,
    error_detail   TEXT             NULL,
    processed_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_ledger_file (provider, file_name),
    KEY idx_ledger_watermark (provider, file_timestamp DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

`scan_ledger` is the "need to be in sync with the latest scanned files" mechanism: the
high-water mark per provider is `MAX(file_timestamp) WHERE status = 'SUCCESS'`, and the
unique key makes re-processing a file a no-op.

#### 2.1.3 REST API Contracts

| Method | Path | Permission | Description |
|---|---|---|---|
| `POST` | `/api/v1/loader/scan` | `triggerScan` | Manual scan of all providers |
| `POST` | `/api/v1/loader/scan/{provider}` | `triggerScan` | Manual scan of one provider |
| `GET` | `/api/v1/loader/scans` | `read` | Paged scan-ledger history |
| `GET` | `/api/v1/loader/scans/watermark` | `read` | Latest successfully consumed file per provider |
| `POST` | `/api/v1/platform-information/count` | internal (`SCOPE_internal`) | Metric count query used by Processor |
| `GET` | `/api/v1/platform-information` | `read` | Paged, filterable raw records |
| `POST` | `/api/v1/platform-information/analytics/most-label` | internal | Backing query for Evaluation EP-1 |
| `POST` | `/api/v1/platform-information/analytics/label-aggregate` | internal | Backing query for Evaluation EP-2 |
| `POST` | `/api/v1/platform-information/analytics/task-amount` | internal | Backing query for Evaluation EP-3 |

**`POST /api/v1/loader/scan` — response `202 Accepted`**

```json
{
  "scanId": "0f3d5a2c-7c19-4a1f-9c4a-2f8f1a0d61c2",
  "triggeredBy": "1001",
  "triggeredAt": "2026-07-27T09:15:00Z",
  "providers": ["GITHUB", "JIRA", "CLICKUP"],
  "status": "IN_PROGRESS",
  "statusUrl": "/api/v1/loader/scans?scanId=0f3d5a2c-7c19-4a1f-9c4a-2f8f1a0d61c2"
}
```

**`POST /api/v1/platform-information/count` — request**

```json
{
  "label": "bug",
  "timeFrameHours": 12,
  "project": null,
  "ownerId": "1001",
  "asOf": "2026-07-27T09:30:00Z"
}
```

**Response `200 OK`**

```json
{
  "label": "bug",
  "windowStart": "2026-07-26T21:30:00Z",
  "windowEnd": "2026-07-27T09:30:00Z",
  "count": 14
}
```

**`GET /api/v1/loader/scans/watermark` — response `200 OK`**

```json
{
  "watermarks": [
    { "provider": "GITHUB",  "lastFile": "github_2026_07_27T08_00_00",  "lastFileTimestamp": "2026-07-27T08:00:00Z", "recordCount": 212 },
    { "provider": "JIRA",    "lastFile": "jira_2026_07_27T08_00_00",    "lastFileTimestamp": "2026-07-27T08:00:00Z", "recordCount": 97  },
    { "provider": "CLICKUP", "lastFile": "clickup_2026_07_27T07_00_00", "lastFileTimestamp": "2026-07-27T07:00:00Z", "recordCount": 43  }
  ]
}
```

#### 2.1.4 Error & Exception Handling

| Exception | HTTP | `errorCode` | Trigger |
|---|---|---|---|
| `ProviderNotSupportedException` | 400 | `LDR-400-001` | Path variable is not one of the three providers |
| `MalformedFileNameException` | 422 | `LDR-422-001` | Filename does not match `{provider}_yyyy_mm_ddThh_mm_ss` |
| `UnreadableSourceFileException` | 422 | `LDR-422-002` | I/O failure or unparseable payload |
| `MappingViolationException` | 422 | `LDR-422-003` | Required canonical field absent after mapping |
| `UnknownLabelException` | 422 | `LDR-422-004` | Label value outside the 9-member enum |
| `ScanAlreadyRunningException` | 409 | `LDR-409-001` | A scan for that provider holds the distributed lock |
| `DataDirectoryUnavailableException` | 503 | `LDR-503-001` | `/data` mount missing or not readable |

Failures are recorded per file, not per batch: one malformed file marks its own ledger row
`FAILED` and the scan continues with the remaining files.

#### 2.1.5 Testing Strategy

**Service-layer unit tests** (`FileScannerServiceTest`, `RecordMapperTest`, `IngestionServiceTest`):

| Case | Expectation |
|---|---|
| Filename `jira_2024_08_22T13_30_00` | Parsed to `2024-08-22T13:30:00` |
| Filename `jira_2024_13_45T99_99_99` | `MalformedFileNameException` |
| File older than the provider watermark | `SKIPPED`, zero writes |
| ClickUp record with `day: null` | `task_point = 0` |
| GitHub record with `label: ""` | `label = NULL`, record still persisted |
| ClickUp `worker_id` present | Mapped to `developer_id` |
| Same file scanned twice | Second run inserts 0 rows (unique key on `row_hash`) |
| `scan_timestamp` on every row | Equals scan start instant, not the file timestamp |

**Mock strategy:** `FileSystemPort` is an interface; unit tests bind an in-memory
implementation, so no temp directories are needed. `ScanLedgerRepository` and
`PlatformInformationRepository` are Mockito mocks; assertions use `ArgumentCaptor` on the
saved entity list.

**Integration tests:** `@SpringBootTest` + Testcontainers `MySQLContainer`, with fixture files
generated by the Appendix D script into a JUnit `@TempDir` bound to `alerthub.data.root`.
Flyway migrations run against the container to prove schema and code agree.

---

### 2.2 Security Service

#### 2.2.1 Core Responsibility & Context Scope

Stateless **authentication authority** and **Policy Decision Point (PDP)**. It mints and
verifies JWTs, and answers "may subject *S* perform permission *P*?". It stores no user rows —
identity data lives in the User service (ADR-03).

#### 2.2.2 Data Model

No relational schema. Two optional Redis structures:

| Key | Type | TTL | Purpose |
|---|---|---|---|
| `jwt:denylist:{jti}` | string | remaining token lifetime | Immediate logout / revocation |
| `authz:cache:{userId}` | set of permission strings | 60 s | Reduces Feign chatter to User service |

Signing material is an RSA key pair mounted from the `alerthub-jwt-keys` Kubernetes Secret;
the public key is published at `/.well-known/jwks.json` so every other service verifies
tokens locally without a network hop.

#### 2.2.3 REST API Contracts

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/v1/auth/login` | none | Exchange credentials for a token pair |
| `POST` | `/api/v1/auth/refresh` | refresh token | Rotate the access token |
| `POST` | `/api/v1/auth/logout` | Bearer | Add `jti` to the denylist |
| `POST` | `/api/v1/auth/validate` | Bearer | Introspection for services that cannot verify locally |
| `POST` | `/api/v1/auth/authorize` | internal | PDP check |
| `GET` | `/.well-known/jwks.json` | none | Public verification keys |

**`POST /api/v1/auth/login` — request**

```json
{ "username": "Ameen", "password": "secret" }
```

**Response `200 OK`**

```json
{
  "accessToken": "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9...",
  "refreshToken": "eyJhbGciOiJSUzI1NiJ9...",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "userId": 1001,
  "permissions": ["createAction", "updateAction", "deleteAction", "triggerScan", "read"]
}
```

**Access token claims**

```json
{
  "iss": "https://alerthub.local/security",
  "sub": "1001",
  "jti": "0b0b1b6e-1f6f-4c3d-9a55-2a5b7f1b23aa",
  "username": "Ameen",
  "roles": ["createAction", "updateAction", "deleteAction", "triggerScan", "read"],
  "isAdmin": false,
  "iat": 1785000000,
  "exp": 1785000900
}
```

**`POST /api/v1/auth/authorize` — request / response**

```json
{ "userId": 1001, "permission": "deleteMetric", "resourceOwnerId": 1001 }
```

```json
{ "allowed": false, "reason": "MISSING_PERMISSION", "requiredPermission": "deleteMetric" }
```

#### 2.2.4 Error & Exception Handling

| Exception | HTTP | `errorCode` |
|---|---|---|
| `InvalidCredentialsException` | 401 | `SEC-401-001` |
| `TokenExpiredException` | 401 | `SEC-401-002` |
| `TokenRevokedException` | 401 | `SEC-401-003` |
| `MalformedTokenException` | 401 | `SEC-401-004` |
| `InsufficientPermissionException` | 403 | `SEC-403-001` |
| `AdminPrivilegeRequiredException` | 403 | `SEC-403-002` |
| `AccountLockedException` | 423 | `SEC-423-001` |
| `IdentityProviderUnavailableException` | 503 | `SEC-503-001` |

**Deliberate design point:** authentication failures never disclose whether the username
exists. `InvalidCredentialsException` is thrown for both unknown user and wrong password,
with a constant-time password comparison and a fixed minimum response latency.

#### 2.2.5 Testing Strategy

| Test | Expectation |
|---|---|
| Valid credentials | Token issued, claims contain exactly the user's permissions |
| Wrong password | `InvalidCredentialsException`, response time within ±20 ms of the unknown-user case |
| Expired token to `/validate` | 401 `SEC-401-002` |
| Token signed with a foreign key | 401 `SEC-401-004` |
| Denylisted `jti` | 401 `SEC-401-003` |
| Admin subject, any permission | `allowed = true` without consulting `user_role` |
| User service returns 503 | `IdentityProviderUnavailableException`, no token issued |
| Six failed logins in 5 min | `AccountLockedException` |

**Mock strategy:** `UserClient` (Feign) mocked with Mockito for unit tests, replaced by
**WireMock** in integration tests to assert the exact outbound contract. JWT assertions use
`com.nimbusds.jwt.SignedJWT` parsing rather than string matching.

---

### 2.3 Action Service

#### 2.3.1 Core Responsibility & Context Scope

Owns the **action aggregate** — definition, lifecycle, soft deletion — and hosts the
**30-minute Job Scheduler** that publishes due actions onto the jobs topic. It validates that
every metric ID referenced in a `condition` matrix exists (via Feign to Metric) but never
evaluates the condition itself; that is Processor's job.

#### 2.3.2 Data Model & DB Schema — `alerthub_action`

```sql
CREATE TABLE action (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    public_id     CHAR(36)     NOT NULL,
    user_id       BIGINT       NOT NULL COMMENT 'Owner / creator; logical FK to alerthub_user.users.id',
    name          VARCHAR(128) NOT NULL,
    create_date   DATE         NOT NULL,
    `condition`   JSON         NOT NULL COMMENT 'Array of arrays of metric IDs, e.g. [[1,2],[3]]',
    `to`          VARCHAR(255) NOT NULL COMMENT 'Email address or E.164 phone number',
    action_type   ENUM('SMS','EMAIL')                                             NOT NULL,
    run_on_time   TIME         NOT NULL,
    run_on_day    ENUM('SUNDAY','MONDAY','TUESDAY','WEDNESDAY','THURSDAY',
                       'FRIDAY','SATURDAY','ALL')                                 NOT NULL,
    message       VARCHAR(1024) NOT NULL,
    is_enabled    BOOLEAN      NOT NULL DEFAULT TRUE,
    is_deleted    BOOLEAN      NOT NULL DEFAULT FALSE,
    last_update   DATETIME(3)      NULL,
    last_run      DATETIME(3)      NULL,
    version       BIGINT       NOT NULL DEFAULT 0 COMMENT 'JPA optimistic locking',
    PRIMARY KEY (id),
    UNIQUE KEY uk_action_public (public_id),
    UNIQUE KEY uk_action_owner_name (user_id, name),
    KEY idx_action_dispatch (is_enabled, is_deleted, run_on_day, run_on_time),
    CONSTRAINT ck_action_half_hour CHECK (MINUTE(run_on_time) IN (0, 30) AND SECOND(run_on_time) = 0),
    CONSTRAINT ck_action_condition_shape CHECK (JSON_VALID(`condition`) AND JSON_TYPE(`condition`) = 'ARRAY')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE action_dispatch_log (
    id             BIGINT      NOT NULL AUTO_INCREMENT,
    action_id      BIGINT      NOT NULL,
    scheduled_for  DATETIME(3) NOT NULL,
    dispatched_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    trigger_source ENUM('SCHEDULER','MANUAL') NOT NULL,
    message_id     CHAR(36)    NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_dispatch_idempotency (action_id, scheduled_for),
    CONSTRAINT fk_dispatch_action FOREIGN KEY (action_id) REFERENCES action (id)
) ENGINE=InnoDB;
```

`uk_dispatch_idempotency` is what makes the scheduler safe to run on multiple replicas:
two pods that both wake at `14:00` race on the insert, and exactly one wins.

#### 2.3.3 REST API Contracts

| Method | Path | Permission | Description |
|---|---|---|---|
| `POST` | `/api/v1/actions` | `createAction` | Create |
| `GET` | `/api/v1/actions` | `read` | Paged list (`includeDeleted` optional, admin only) |
| `GET` | `/api/v1/actions/{id}` | `read` | Fetch one |
| `PUT` | `/api/v1/actions/{id}` | `updateAction` | Full update |
| `PATCH` | `/api/v1/actions/{id}/enabled` | `updateAction` | Toggle `is_enabled` |
| `DELETE` | `/api/v1/actions/{id}` | `deleteAction` | Soft delete |
| `POST` | `/api/v1/actions/{id}/trigger` | `triggerProcess` | Bypass schedule and conditions, dispatch now |
| `GET` | `/api/v1/actions/{id}/dispatches` | `read` | Dispatch history |

**`POST /api/v1/actions` — request**

```json
{
  "name": "fix bugs",
  "condition": [[1, 2], [3]],
  "to": "ameen@gmail.com",
  "actionType": "EMAIL",
  "runOnTime": "15:30",
  "runOnDay": "ALL",
  "message": "Need to fix",
  "isEnabled": true
}
```

**Response `201 Created`** (`Location: /api/v1/actions/2`)

```json
{
  "id": 2,
  "publicId": "6a2b6f4e-2d67-4a4e-b6bb-3f1f0f3b6cd1",
  "userId": 1001,
  "name": "fix bugs",
  "createDate": "2026-07-27",
  "condition": [[1, 2], [3]],
  "to": "ameen@gmail.com",
  "actionType": "EMAIL",
  "runOnTime": "15:30",
  "runOnDay": "ALL",
  "message": "Need to fix",
  "isEnabled": true,
  "isDeleted": false,
  "lastUpdate": null,
  "lastRun": null
}
```

**`POST /api/v1/actions/{id}/trigger` — response `202 Accepted`**

```json
{
  "actionId": 2,
  "messageId": "b4c2e1a0-9f77-4b6a-89a1-0c2d5e7f1a33",
  "triggerSource": "MANUAL",
  "bypassConditions": true,
  "dispatchedAt": "2026-07-27T09:41:12Z"
}
```

> **Semantics of the manual trigger.** The spec states it "allows a user to bypass all
> predefined conditions and immediately run the check". The dispatched `JobMessage` therefore
> carries `bypassConditions: true`, and Processor short-circuits the DNF engine to `true`
> while still emitting a normal notification. `is_enabled` and `is_deleted` are **not**
> bypassed — a deleted action cannot be manually triggered (`ActionDeletedException`, 410).

#### 2.3.4 Error & Exception Handling

| Exception | HTTP | `errorCode` | Trigger |
|---|---|---|---|
| `ActionNotFoundException` | 404 | `ACT-404-001` | Unknown id, or soft-deleted for a non-admin caller |
| `ActionDeletedException` | 410 | `ACT-410-001` | Mutation attempt on a soft-deleted action |
| `DuplicateActionNameException` | 409 | `ACT-409-001` | `(user_id, name)` collision |
| `InvalidRunTimeException` | 400 | `ACT-400-001` | Minute is not `00` or `30` |
| `InvalidRunDayException` | 400 | `ACT-400-002` | Day outside the enum |
| `InvalidConditionMatrixException` | 400 | `ACT-400-003` | Not a non-empty array of non-empty integer arrays |
| `MetricNotFoundException` | 422 | `ACT-422-001` | A referenced metric ID does not exist (raised on the Feign response) |
| `RecipientFormatException` | 400 | `ACT-400-004` | `to` is not a valid email for `EMAIL`, or E.164 for `SMS` |
| `ConcurrentActionModificationException` | 409 | `ACT-409-002` | JPA `OptimisticLockException` |
| `MetricServiceUnavailableException` | 503 | `ACT-503-001` | Circuit breaker open toward Metric |

#### 2.3.5 Testing Strategy

| Case | Expectation |
|---|---|
| `runOnTime = "14:15"` | `InvalidRunTimeException` |
| `runOnTime = "24:00"` | Normalised to `00:00` of the following day, or rejected — see Appendix E |
| `condition = []` | `InvalidConditionMatrixException` |
| `condition = [[]]` | `InvalidConditionMatrixException` |
| `condition = [[1,"x"]]` | `InvalidConditionMatrixException` |
| `condition = [[1,99]]`, metric 99 absent | `MetricNotFoundException`, nothing persisted |
| `actionType = SMS`, `to = "ameen@gmail.com"` | `RecipientFormatException` |
| `DELETE` an action | `is_deleted = true`, row still `SELECT`-able, `last_update` refreshed |
| Toggling `is_enabled` | `last_update` refreshed (explicit spec requirement) |
| Scheduler tick at 14:00 Sunday | Publishes the `SUNDAY 14:00` action and every `ALL 14:00` action |
| Scheduler tick with `is_enabled = false` | No publish |
| Two scheduler replicas, same tick | Exactly one Kafka record; the loser catches `DataIntegrityViolationException` |

**Mock strategy:** `MetricClient` mocked; `KafkaTemplate` replaced by `MockProducer` for unit
tests and by `@EmbeddedKafka` for the scheduler integration test. Clock is injected as
`java.time.Clock` and fixed with `Clock.fixed(...)` so schedule windows are deterministic.

---

### 2.4 Metric Service

#### 2.4.1 Core Responsibility & Context Scope

Owns metric definitions: the `(label, threshold, timeFrameHours)` triples that Processor
compiles into count queries. It performs no counting itself — it is a definition registry with
a referential-integrity guard against deletion of metrics still referenced by an action.

#### 2.4.2 Data Model & DB Schema — `alerthub_metric`

```sql
CREATE TABLE metric (
    id                BIGINT       NOT NULL AUTO_INCREMENT COMMENT 'Referenced by action.condition',
    public_id         CHAR(36)     NOT NULL COMMENT 'UUID for external references (ADR-05)',
    user_id           BIGINT       NOT NULL,
    name              VARCHAR(128) NOT NULL,
    label             ENUM('bug','documentation','duplicate','enhancement',
                           'good_first_issue','help_wanted','invalid',
                           'question','wontfix')  NOT NULL,
    threshold         INT          NOT NULL,
    time_frame_hours  INT          NOT NULL,
    is_deleted        BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    last_update       DATETIME(3)      NULL,
    version           BIGINT       NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_metric_public (public_id),
    UNIQUE KEY uk_metric_owner_name (user_id, name),
    KEY idx_metric_label (label),
    CONSTRAINT ck_metric_threshold CHECK (threshold >= 1),
    CONSTRAINT ck_metric_window    CHECK (time_frame_hours BETWEEN 1 AND 24)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

Seed data from the specification:

| id | user_id | name | label | threshold | time_frame_hours |
|---|---|---|---|---|---|
| 1 | 1001 | `help_1_4` | `help_wanted` | 1 | 4 |
| 2 | 1001 | `bug_10_12` | `bug` | 10 | 12 |
| 3 | 1001 | `first_1_24` | `good_first_issue` | 1 | 24 |

#### 2.4.3 REST API Contracts

| Method | Path | Permission | Description |
|---|---|---|---|
| `POST` | `/api/v1/metrics` | `createMetric` | Create |
| `GET` | `/api/v1/metrics` | `read` | Paged list |
| `GET` | `/api/v1/metrics/{id}` | `read` | Fetch one |
| `PUT` | `/api/v1/metrics/{id}` | `updateMetric` | Update |
| `DELETE` | `/api/v1/metrics/{id}` | `deleteMetric` | Soft delete, blocked if referenced |
| `POST` | `/api/v1/metrics/batch` | internal | Bulk resolve by ID list — Processor's hot path |
| `GET` | `/api/v1/metrics/labels` | `read` | The 9 enum members with descriptions |

**`POST /api/v1/metrics` — request**

```json
{ "name": "bug_10_12", "label": "bug", "threshold": 10, "timeFrameHours": 12 }
```

**`POST /api/v1/metrics/batch` — request / response**

```json
{ "ids": [1, 2, 3] }
```

```json
{
  "metrics": [
    { "id": 1, "name": "help_1_4",   "label": "help_wanted",      "threshold": 1,  "timeFrameHours": 4  },
    { "id": 2, "name": "bug_10_12",  "label": "bug",              "threshold": 10, "timeFrameHours": 12 },
    { "id": 3, "name": "first_1_24", "label": "good_first_issue", "threshold": 1,  "timeFrameHours": 24 }
  ],
  "missingIds": []
}
```

`missingIds` is non-empty rather than a 404 so that Processor can distinguish "metric
deleted after the action was created" from "Metric service is down" and route the former to a
`ConditionEvaluationFailedException` with a precise cause.

**`GET /api/v1/metrics/labels` — response `200 OK`**

```json
{
  "labels": [
    { "value": "bug",              "description": "Something isn't working" },
    { "value": "documentation",    "description": "Improvements or additions to documentation" },
    { "value": "duplicate",        "description": "This issue or pull request already exists" },
    { "value": "enhancement",      "description": "New feature or request" },
    { "value": "good_first_issue", "description": "Good for newcomers" },
    { "value": "help_wanted",      "description": "Extra attention is needed" },
    { "value": "invalid",          "description": "This doesn't seem right" },
    { "value": "question",         "description": "Further information is requested" },
    { "value": "wontfix",          "description": "This will not be worked on" }
  ]
}
```

#### 2.4.4 Error & Exception Handling

| Exception | HTTP | `errorCode` |
|---|---|---|
| `MetricNotFoundException` | 404 | `MTR-404-001` |
| `DuplicateMetricNameException` | 409 | `MTR-409-001` |
| `InvalidLabelException` | 400 | `MTR-400-001` |
| `InvalidThresholdException` | 400 | `MTR-400-002` |
| `TimeFrameOutOfRangeException` | 400 | `MTR-400-003` (outside 1–24) |
| `MetricInUseException` | 409 | `MTR-409-002` (referenced by a live action) |
| `ConcurrentMetricModificationException` | 409 | `MTR-409-003` |

#### 2.4.5 Testing Strategy

| Case | Expectation |
|---|---|
| `timeFrameHours = 0` / `25` | `TimeFrameOutOfRangeException` |
| `threshold = 0` | `InvalidThresholdException` |
| `label = "criticalbug"` | `InvalidLabelException` listing the 9 valid values |
| Delete a metric used in `[[1,2],[3]]` | `MetricInUseException`, `is_deleted` unchanged |
| Batch resolve `[1, 999]` | `metrics` has 1 entry, `missingIds = [999]`, HTTP 200 |
| Duplicate name for the same user | `DuplicateMetricNameException` |
| Duplicate name for a different user | Accepted |

**Mock strategy:** `ActionClient.countReferences(metricId)` mocked; the in-use guard is
tested for both "referenced" and "referenced only by a deleted action" (the latter must allow
deletion). Repository layer verified with `@DataJpaTest` against Testcontainers MySQL so that
the `CHECK` constraints are genuinely exercised — H2 silently ignores several of them.

---

### 2.5 Processor Service

#### 2.5.1 Core Responsibility & Context Scope

Stateless **condition evaluation engine**. Consumes `alerthub.jobs`, resolves the metric
definitions of an action, executes the count queries, evaluates the DNF matrix, and — only when
the result is `true` — produces a `NotificationMessage` to the topic matching `action_type`.
Full algorithm in §3.2.

#### 2.5.2 Data Model

No database. Two in-memory structures per JVM:

| Store | Implementation | Scope | TTL |
|---|---|---|---|
| `metricDefinitionCache` | Caffeine, max 10 000 entries | Metric definitions by ID | 60 s |
| `countMemo` | `HashMap<MetricCountKey, Long>` | Single job evaluation only | request-scoped |

`countMemo` is what prevents a condition such as `[[1,2],[1,3]]` from issuing four count
queries when three distinct metrics are involved.

#### 2.5.3 REST API Contracts

| Method | Path | Permission | Description |
|---|---|---|---|
| `POST` | `/api/v1/processor/evaluate` | `triggerProcess` | Synchronous, side-effect-free dry run |
| `GET` | `/api/v1/processor/health/consumer` | internal | Consumer lag and assignment |

**`POST /api/v1/processor/evaluate` — request**

```json
{ "condition": [[1, 2], [3]], "asOf": "2026-07-27T09:30:00Z", "dryRun": true }
```

**Response `200 OK`**

```json
{
  "result": true,
  "evaluatedAt": "2026-07-27T09:30:00Z",
  "groups": [
    {
      "index": 0,
      "operator": "AND",
      "result": false,
      "metrics": [
        { "metricId": 1, "label": "help_wanted", "threshold": 1,  "timeFrameHours": 4,  "observed": 3,  "satisfied": true  },
        { "metricId": 2, "label": "bug",         "threshold": 10, "timeFrameHours": 12, "observed": 7,  "satisfied": false }
      ]
    },
    {
      "index": 1,
      "operator": "AND",
      "result": true,
      "metrics": [
        { "metricId": 3, "label": "good_first_issue", "threshold": 1, "timeFrameHours": 24, "observed": 2, "satisfied": true }
      ]
    }
  ],
  "notificationEmitted": false
}
```

The `groups` breakdown exists so that a manager can answer "why did this fire?" without
reading server logs, and so that QA can assert short-circuit behaviour from the API surface.

#### 2.5.4 Kafka Message Contracts

**Consumed — `alerthub.jobs`** (key = `actionId`)

```json
{
  "messageId": "b4c2e1a0-9f77-4b6a-89a1-0c2d5e7f1a33",
  "actionId": 2,
  "userId": 1001,
  "condition": [[1, 2], [3]],
  "actionType": "EMAIL",
  "to": "ameen@gmail.com",
  "message": "Need to fix",
  "scheduledFor": "2026-07-27T15:30:00Z",
  "triggerSource": "SCHEDULER",
  "bypassConditions": false,
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

**Produced — `alerthub.notifications.email` / `alerthub.notifications.sms`** (key = `actionId`)

```json
{
  "messageId": "b4c2e1a0-9f77-4b6a-89a1-0c2d5e7f1a33",
  "actionId": 2,
  "recipient": "ameen@gmail.com",
  "channel": "EMAIL",
  "subject": "Alert Hub — fix bugs",
  "body": "Need to fix",
  "evaluatedAt": "2026-07-27T15:30:00Z",
  "conditionSummary": "OR( AND(m1,m2)=false, AND(m3)=true )",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

`messageId` is propagated unchanged from job to notification: it is the idempotency key the
senders deduplicate on (ADR-07).

#### 2.5.5 Error & Exception Handling

| Exception | HTTP / disposition | `errorCode` |
|---|---|---|
| `MetricNotFoundException` | 422 / DLQ | `PRC-422-001` |
| `InvalidConditionMatrixException` | 400 / DLQ | `PRC-400-001` |
| `ConditionEvaluationFailedException` | 500 / retry then DLQ | `PRC-500-001` |
| `PlatformDataUnavailableException` | 503 / retry | `PRC-503-001` |
| `NotificationDispatchException` | 500 / retry | `PRC-500-002` |
| `MalformedJobMessageException` | — / DLQ immediately | `PRC-422-002` |

**Retry policy:** `DefaultErrorHandler` with exponential backoff (1 s, 2 s, 4 s, 8 s;
4 attempts) for transient classes, and `addNotRetryableExceptions` for the deterministic ones,
which go straight to `alerthub.jobs.DLT`.

#### 2.5.6 Testing Strategy

| Case | Expectation |
|---|---|
| `[[1,2],[3]]`, m1 ✓ m2 ✓ | `true`; group 1 short-circuits, group 2 never evaluated |
| `[[1,2],[3]]`, m1 ✓ m2 ✗ m3 ✓ | `true`; exactly 3 count queries |
| `[[1,2],[3]]`, all ✗ | `false`; **no** Kafka record produced |
| `[[1,1]]` | `true` iff m1 ✓; exactly **1** count query (memoisation) |
| `[[1],[1]]` | Exactly 1 count query |
| Metric 99 missing | `MetricNotFoundException`, record to DLQ, no notification |
| `bypassConditions = true` | Notification produced, zero count queries |
| `actionType = SMS` | Record lands on `notifications.sms` only |
| Loader returns 503 | Retried 4×, then `PlatformDataUnavailableException` |
| Duplicate job `messageId` | Second evaluation still runs, but sender deduplicates |

**Mock strategy:** `MetricClient` and `PlatformInformationClient` are Mockito mocks;
`Mockito.verify(client, times(3))` is how short-circuit and memoisation are proven — the
assertion is on *query count*, not just the boolean result. Integration test uses
`@EmbeddedKafka` with a real `KafkaTemplate`, asserting topic routing and DLQ landing.

---

### 2.6 Sender Email Service

#### 2.6.1 Core Responsibility & Context Scope

Consumes `alerthub.notifications.email`, renders the message, dispatches over SMTP, and emits
a success/failure log event. It is a **pure delivery adapter**: it applies no business rules,
never queries the domain databases, and treats the message body as opaque.

#### 2.6.2 Data Model

No relational schema. One in-memory idempotency store:

| Store | Implementation | TTL | Purpose |
|---|---|---|---|
| `deliveredMessageIds` | Caffeine `Cache<String, Instant>`, max 100 000 | 24 h | Drop Kafka redeliveries (ADR-07) |

In a multi-replica deployment this cache is backed by Redis
(`SETNX alerthub:sent:email:{messageId}` with a 24-hour TTL) so that deduplication survives
rebalancing; the local cache remains as an L1 layer.

#### 2.6.3 Consumer & REST Contracts

| Method | Path | Permission | Description |
|---|---|---|---|
| `POST` | `/api/v1/senders/email/test` | admin | Send a probe email (smoke test) |
| `GET` | `/api/v1/senders/email/status` | internal | Consumer lag, SMTP circuit state, 24 h counters |

**Consumer configuration**

```yaml
spring:
  kafka:
    consumer:
      group-id: alerthub-sender-email
      auto-offset-reset: earliest
      enable-auto-commit: false
      max-poll-records: 20
      properties:
        isolation.level: read_committed
    listener:
      ack-mode: MANUAL_IMMEDIATE
      concurrency: 3
```

`ack-mode: MANUAL_IMMEDIATE` with a manual `acknowledgment.acknowledge()` **after** the SMTP
call returns is what turns Kafka's at-least-once delivery into an at-least-once *send*, which
the idempotency cache then narrows to effectively-once.

**Rendered email**

```
From:    Alert Hub <no-reply@alerthub.local>
To:      ameen@gmail.com
Subject: Alert Hub — fix bugs
X-AlertHub-Message-Id: b4c2e1a0-9f77-4b6a-89a1-0c2d5e7f1a33
X-AlertHub-Trace-Id:   4bf92f3577b34da6a3ce929d0e0e4736

Need to fix

—
Triggered by action "fix bugs" (#2) at 2026-07-27 15:30 UTC.
Condition: OR( AND(m1,m2)=false, AND(m3)=true )
```

#### 2.6.4 Error & Exception Handling

| Exception | Disposition | `errorCode` |
|---|---|---|
| `InvalidRecipientException` | DLQ immediately (non-retryable) | `EML-422-001` |
| `SmtpTransientException` | Retry 5× with backoff | `EML-503-001` |
| `SmtpPermanentException` | DLQ, log `ERROR` | `EML-550-001` |
| `MessageRenderingException` | DLQ | `EML-422-002` |
| `DuplicateMessageException` | Ack and discard, log `WARN` | `EML-409-001` |
| `SmtpAuthenticationException` | Circuit-open, pause the container | `EML-401-001` |

A Resilience4j circuit breaker wraps the SMTP call; when it opens, the listener container is
paused rather than spinning through the backlog, and a `CircuitBreakerStateTransition` event
is logged at `ERROR`.

#### 2.6.5 Testing Strategy

| Case | Expectation |
|---|---|
| Valid message | One SMTP send, offset committed, one `INFO` log with `status=SUCCESS` |
| SMTP throws transient | 5 attempts, offset **not** committed until success |
| SMTP throws permanent 550 | 1 attempt, DLQ, one `ERROR` log with `status=FAILED` |
| Same `messageId` twice | Exactly 1 SMTP send, second acked with a `WARN` log |
| Malformed recipient | DLQ before touching SMTP |
| Consumer restart mid-batch | No message lost, at most one duplicate suppressed by the cache |

**Mock strategy:** `JavaMailSender` is mocked in unit tests; integration tests run
**GreenMail** as an embedded SMTP server inside `@SpringBootTest`, asserting on the actual
received `MimeMessage` headers. Kafka side uses `@EmbeddedKafka`.

---

### 2.7 Sender SMS Service

#### 2.7.1 Core Responsibility & Context Scope

Structurally identical to Sender Email, consuming `alerthub.notifications.sms` and dispatching
through an SMS gateway behind a `SmsGatewayPort` interface. Twilio is the reference adapter;
a `LoggingSmsGateway` no-op adapter is the default in local and test profiles so that no
provider credentials are needed to run the system on Minikube.

#### 2.7.2 Data Model

Same idempotency store as §2.6.2, keyed `alerthub:sent:sms:{messageId}`.

#### 2.7.3 Consumer & REST Contracts

| Method | Path | Permission | Description |
|---|---|---|---|
| `POST` | `/api/v1/senders/sms/test` | admin | Send a probe SMS |
| `GET` | `/api/v1/senders/sms/status` | internal | Consumer lag, gateway circuit state, quota usage |

**Port abstraction**

```java
package com.alerthub.sms.gateway;

public interface SmsGatewayPort {
    SmsDispatchResult send(String toE164, String body, String messageId);
}
```

```java
package com.alerthub.sms.gateway;

public record SmsDispatchResult(
        boolean accepted,
        String providerMessageId,
        String providerStatus,
        Integer segments) { }
```

Message bodies longer than 160 GSM-7 characters are segmented by the gateway; the segment
count is logged so that cost attribution is possible without querying the provider.

#### 2.7.4 Error & Exception Handling

| Exception | Disposition | `errorCode` |
|---|---|---|
| `InvalidPhoneNumberException` | DLQ (non-retryable) | `SMS-422-001` |
| `SmsGatewayTransientException` | Retry 5× with backoff | `SMS-503-001` |
| `SmsGatewayRejectedException` | DLQ, log `ERROR` | `SMS-422-002` |
| `SmsQuotaExceededException` | Pause container, retry after `Retry-After` | `SMS-429-001` |
| `DuplicateMessageException` | Ack and discard | `SMS-409-001` |
| `MessageTooLongException` | DLQ if beyond the configured segment ceiling | `SMS-413-001` |

#### 2.7.5 Testing Strategy

| Case | Expectation |
|---|---|
| `to = "0509999999"` (spec format) | Normalised to `+972509999999` via `libphonenumber` and the configured default region |
| `to = "not-a-number"` | `InvalidPhoneNumberException`, DLQ |
| Gateway HTTP 429 | Container paused, retried after the header interval |
| 200-character body | 2 segments, one `INFO` log recording `segments=2` |
| Duplicate `messageId` | Exactly 1 gateway call |

**Mock strategy:** `SmsGatewayPort` is the seam — unit tests use a hand-rolled fake that
records calls; integration tests use **WireMock** stubbing the Twilio REST contract, including
the 429 + `Retry-After` path.

---

### 2.8 User Service

#### 2.8.1 Core Responsibility & Context Scope

System of record for **identity and authorisation data**: the three tables `users`, `role`,
`user_role`. It is the client-facing administrative API for user lifecycle and permission
grants, and the source Security queries when minting a token (ADR-03). It never issues tokens
itself.

#### 2.8.2 Data Model & DB Schema — `alerthub_user`

```sql
CREATE TABLE users (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    username      VARCHAR(64)  NOT NULL,
    email         VARCHAR(255) NOT NULL,
    phone         VARCHAR(32)  NOT NULL,
    password_hash VARCHAR(120) NOT NULL COMMENT 'BCrypt cost 12 — never the plaintext',
    is_admin      BOOLEAN      NOT NULL DEFAULT FALSE,
    is_active     BOOLEAN      NOT NULL DEFAULT TRUE,
    failed_logins INT          NOT NULL DEFAULT 0,
    locked_until  DATETIME(3)      NULL,
    created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    last_update   DATETIME(3)      NULL,
    version       BIGINT       NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_users_username (username),
    UNIQUE KEY uk_users_email (email),
    UNIQUE KEY uk_users_phone (phone)
) ENGINE=InnoDB AUTO_INCREMENT=1001 DEFAULT CHARSET=utf8mb4;

CREATE TABLE role (
    id   BIGINT      NOT NULL AUTO_INCREMENT,
    role VARCHAR(32) NOT NULL,
    description VARCHAR(255) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_role_name (role)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE user_role (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    user_id    BIGINT      NOT NULL,
    role_id    BIGINT      NOT NULL,
    granted_by BIGINT          NULL,
    granted_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_role (user_id, role_id),
    CONSTRAINT fk_ur_user  FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_ur_role  FOREIGN KEY (role_id) REFERENCES role  (id) ON DELETE RESTRICT,
    CONSTRAINT fk_ur_grant FOREIGN KEY (granted_by) REFERENCES users (id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

**Seeded `role` rows (immutable reference data, loaded by Flyway `V2__seed_roles.sql`):**

| id | role | description |
|---|---|---|
| 1 | `createAction` | Create new actions |
| 2 | `updateAction` | Modify existing actions, including the enabled flag |
| 3 | `deleteAction` | Soft-delete actions |
| 4 | `createMetric` | Create new metrics |
| 5 | `updateMetric` | Modify existing metrics |
| 6 | `deleteMetric` | Soft-delete metrics |
| 7 | `triggerScan` | Manually initiate a data-file scan |
| 8 | `triggerProcess` | Manually execute an action, bypassing conditions |
| 9 | `triggerEvaluation` | Run developer performance evaluations |
| 10 | `read` | Read actions and metrics — implicitly held by every user |

> The specification's example seed user `admin/admin1234` exists only in the `local` and
> `dev` Flyway profiles. In any other profile the bootstrap admin password is injected from
> the `alerthub-bootstrap-admin` Secret and a forced rotation flag is set on first login.

#### 2.8.3 REST API Contracts

| Method | Path | Permission | Description |
|---|---|---|---|
| `POST` | `/api/v1/users` | admin | Create a user |
| `GET` | `/api/v1/users` | admin | Paged user list |
| `GET` | `/api/v1/users/{id}` | self or admin | Fetch one |
| `GET` | `/api/v1/users/me` | authenticated | Current principal |
| `PUT` | `/api/v1/users/{id}` | self or admin | Update profile |
| `DELETE` | `/api/v1/users/{id}` | admin | Deactivate |
| `GET` | `/api/v1/users/{id}/roles` | self or admin | Effective permission list |
| `POST` | `/api/v1/users/{id}/roles` | admin | Grant permissions |
| `DELETE` | `/api/v1/users/{id}/roles/{roleId}` | admin | Revoke a permission |
| `GET` | `/api/v1/roles` | authenticated | The 10 role definitions |
| `POST` | `/api/v1/users/internal/credentials` | internal | Credential + role lookup for Security |

**`POST /api/v1/users` — request**

```json
{
  "username": "Ameen",
  "email": "Ameen@gmail.com",
  "phone": "0523456789",
  "password": "secret",
  "isAdmin": false,
  "roleIds": [1, 2, 3, 7]
}
```

**Response `201 Created`** — the password is never echoed, in any form:

```json
{
  "id": 1001,
  "username": "Ameen",
  "email": "Ameen@gmail.com",
  "phone": "0523456789",
  "isAdmin": false,
  "isActive": true,
  "roles": [
    { "id": 1, "role": "createAction" },
    { "id": 2, "role": "updateAction" },
    { "id": 3, "role": "deleteAction" },
    { "id": 7, "role": "triggerScan" },
    { "id": 10, "role": "read" }
  ],
  "createdAt": "2026-07-27T09:00:00Z"
}
```

Note that `read` (id 10) appears without having been requested: the spec states that every
user has read permission, so it is granted implicitly at creation and cannot be revoked
(`ImplicitRoleRevocationException`).

**`POST /api/v1/users/{id}/roles` — request**

```json
{ "roleIds": [8, 9] }
```

#### 2.8.4 Error & Exception Handling

| Exception | HTTP | `errorCode` |
|---|---|---|
| `UserNotFoundException` | 404 | `USR-404-001` |
| `RoleNotFoundException` | 404 | `USR-404-002` |
| `DuplicateUsernameException` | 409 | `USR-409-001` |
| `DuplicateEmailException` | 409 | `USR-409-002` |
| `DuplicatePhoneException` | 409 | `USR-409-003` |
| `RoleAlreadyGrantedException` | 409 | `USR-409-004` |
| `ImplicitRoleRevocationException` | 409 | `USR-409-005` (attempt to revoke `read`) |
| `SelfDeletionException` | 409 | `USR-409-006` (admin deleting their own account) |
| `LastAdminException` | 409 | `USR-409-007` (would leave zero active admins) |
| `WeakPasswordException` | 400 | `USR-400-001` |
| `AdminPrivilegeRequiredException` | 403 | `USR-403-001` |

#### 2.8.5 Testing Strategy

| Case | Expectation |
|---|---|
| Create user | `password_hash` starts with `$2a$12$`, plaintext absent from the row and from logs |
| Response body serialisation | No `password` or `passwordHash` field on any DTO (asserted by reflection over all DTO classes) |
| Duplicate email, different case | `DuplicateEmailException` (citext-style comparison) |
| Grant role 99 | `RoleNotFoundException` |
| Grant an already-held role | `RoleAlreadyGrantedException` |
| Revoke `read` | `ImplicitRoleRevocationException` |
| Delete the only admin | `LastAdminException` |
| Non-admin calls `POST /users` | 403 `USR-403-001` |
| Admin permission resolution | `isAdmin = true` implies all 10 permissions regardless of `user_role` rows |

**Mock strategy:** `PasswordEncoder` is **not** mocked — the real `BCryptPasswordEncoder` is
used so the hash format is genuinely verified. Repositories are mocked at the service-layer
tests and real (Testcontainers MySQL) at the `@DataJpaTest` level, which is where the three
unique constraints and the cascade behaviour are asserted.

---

### 2.9 Evaluation Service

#### 2.9.1 Core Responsibility & Context Scope

Read-only analytics over `platformInformation`, exposed as three REST endpoints, plus the
side effect required by the spec: **every successful evaluation result is published to the
`email` notification topic** so the requesting manager receives it in their inbox.

It holds no state and reads through Loader's analytics API rather than by direct JDBC
(ADR-01).

#### 2.9.2 Data Model

None. Response projections only:

```java
package com.alerthub.evaluation.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record MostLabelResult(
        String label,
        int sinceDays,
        Instant windowStart,
        Instant windowEnd,
        String developerId,
        long taskCount,
        List<DeveloperCount> runnersUp) { }

public record DeveloperCount(String developerId, long taskCount) { }

public record LabelAggregateResult(
        String developerId,
        int sinceDays,
        Instant windowStart,
        Instant windowEnd,
        Map<String, Long> countsByLabel,
        long total) { }

public record TaskAmountResult(
        String developerId,
        int sinceDays,
        Instant windowStart,
        Instant windowEnd,
        long taskCount,
        long distinctProjects) { }
```

#### 2.9.3 REST API Contracts

Canonical paths follow the source specification exactly. Hyphenated aliases are registered as
permanent 308 redirects for client convenience.

| Method | Canonical path | Alias | Permission |
|---|---|---|---|
| `GET` | `/evaluation/developer/mostlabel?label={labelName}&since={day}` | `/evaluation/developer/most-label` | `triggerEvaluation` |
| `GET` | `/evaluation/developer/{developer_id}/labelaggregate?since={day}` | `.../label-aggregate` | `triggerEvaluation` |
| `GET` | `/evaluation/developer/{developer_id}/task-amount?since={day}` | — | `triggerEvaluation` |

Full specifications, SQL, and the notification hand-off are in §4.1.

#### 2.9.4 Error & Exception Handling

| Exception | HTTP | `errorCode` |
|---|---|---|
| `InvalidLabelException` | 400 | `EVL-400-001` |
| `InvalidSinceParameterException` | 400 | `EVL-400-002` (`since` < 1 or > 365, or non-numeric) |
| `DeveloperNotFoundException` | 404 | `EVL-404-001` (no rows at all for that developer) |
| `NoDataForPeriodException` | 200 + empty payload | `EVL-200-001` (developer exists, window empty) |
| `EvaluationDispatchException` | 502 | `EVL-502-001` (result computed but Kafka publish failed) |
| `PlatformDataUnavailableException` | 503 | `EVL-503-001` |

The distinction between the 404 and the empty-200 matters for the UI: "this developer does not
exist" and "this developer did nothing this week" are different answers, and conflating them
produces misleading management reports.

#### 2.9.5 Testing Strategy

| Case | Expectation |
|---|---|
| `since=7` | `windowStart = now - 7d`, boundary rows at exactly `-7d` **included** |
| `since=0` / `since=-3` / `since=abc` | `InvalidSinceParameterException` |
| `label=notalabel` | `InvalidLabelException` listing valid values |
| Tie for most-label between two developers | Deterministic ordering: highest count, then lexicographic `developerId`; both present in `runnersUp` |
| Developer with no rows in the window | 200 with `taskCount = 0`, notification still sent |
| Unknown developer entirely | 404, **no** notification sent |
| Kafka down | 502 `EVL-502-001`; the computed result is still returned in the error payload's `details` |
| Aggregate response | Contains all 9 labels, zero-filled |

**Mock strategy:** `PlatformInformationClient` mocked with fixture datasets covering the tie
case and the boundary case. `KafkaTemplate` is a `MockProducer` in unit tests; the
"result computed but publish failed" path is forced by a `KafkaTemplate` stub returning a
failed `CompletableFuture`.

---

### 2.10 Logger Service

#### 2.10.1 Core Responsibility & Context Scope

Centralised log sink. Consumes `alerthub.logs`, writes documents to the MongoDB `logs`
collection, and exposes a read API for operators. The spec exempts it from the
testing/exception/Swagger requirements applied to the other nine services; this document
still specifies a minimum bar, because a log sink that silently drops records is worse than
no log sink.

#### 2.10.2 Data Model — MongoDB `alerthub_logs.logs`

```javascript
db.createCollection("logs", {
  validator: {
    $jsonSchema: {
      bsonType: "object",
      required: ["timestamp", "serviceName", "logLevel", "message"],
      properties: {
        _id:         { bsonType: "objectId" },
        timestamp:   { bsonType: "date",   description: "Event time at the emitting service (UTC)" },
        receivedAt:  { bsonType: "date",   description: "Time the Logger persisted the document" },
        serviceName: { bsonType: "string", enum: ["loader","security","action","metric","processor",
                                                  "sender-email","sender-sms","user","evaluation"] },
        logLevel:    { bsonType: "string", enum: ["TRACE","DEBUG","INFO","WARN","ERROR"] },
        message:     { bsonType: "string" },
        loggerName:  { bsonType: "string" },
        threadName:  { bsonType: "string" },
        traceId:     { bsonType: "string" },
        spanId:      { bsonType: "string" },
        podName:     { bsonType: "string" },
        context:     { bsonType: "object", description: "MDC key/values: actionId, messageId, status, ..." },
        stackTrace:  { bsonType: "string" }
      }
    }
  },
  validationLevel: "moderate",
  validationAction: "warn"
});

db.logs.createIndex({ timestamp: -1 });
db.logs.createIndex({ serviceName: 1, timestamp: -1 });
db.logs.createIndex({ logLevel: 1, timestamp: -1 });
db.logs.createIndex({ traceId: 1 });
db.logs.createIndex({ "context.actionId": 1, timestamp: -1 }, { sparse: true });
db.logs.createIndex({ "context.messageId": 1 }, { sparse: true });
db.logs.createIndex({ timestamp: 1 }, { expireAfterSeconds: 2592000 });  // 30-day TTL
```

`validationAction: "warn"` is deliberate — a schema drift in a log document must never cause
log loss. The TTL index caps unbounded growth in a Minikube-sized deployment.

**Example document**

```json
{
  "_id": { "$oid": "66a4f1c2e3b4a51d2c8f9a01" },
  "timestamp": { "$date": "2026-07-27T15:30:01.482Z" },
  "receivedAt": { "$date": "2026-07-27T15:30:01.611Z" },
  "serviceName": "processor",
  "logLevel": "INFO",
  "message": "Produced notification to alerthub.notifications.email",
  "loggerName": "com.alerthub.processor.messaging.NotificationProducer",
  "threadName": "kafka-listener-0-C-1",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "spanId": "00f067aa0ba902b7",
  "podName": "processor-7d9f4b6c8-x2k9p",
  "context": {
    "actionId": "2",
    "messageId": "b4c2e1a0-9f77-4b6a-89a1-0c2d5e7f1a33",
    "topic": "alerthub.notifications.email",
    "partition": "1",
    "offset": "88213"
  }
}
```

#### 2.10.3 REST API Contracts

| Method | Path | Permission | Description |
|---|---|---|---|
| `POST` | `/api/v1/logs` | internal | HTTP fallback ingest (single or batch) |
| `GET` | `/api/v1/logs` | admin | Paged query: `serviceName`, `logLevel`, `traceId`, `from`, `to`, `q` |
| `GET` | `/api/v1/logs/{id}` | admin | Single document |
| `GET` | `/api/v1/logs/trace/{traceId}` | admin | Full cross-service trace, ordered by timestamp |
| `GET` | `/api/v1/logs/stats` | admin | Counts by service and level over a window |

**`GET /api/v1/logs?serviceName=sender-sms&logLevel=ERROR&from=2026-07-27T00:00:00Z&size=2`**

```json
{
  "page": 0,
  "size": 2,
  "totalElements": 7,
  "content": [
    {
      "id": "66a4f1c2e3b4a51d2c8f9a44",
      "timestamp": "2026-07-27T15:31:04.220Z",
      "serviceName": "sender-sms",
      "logLevel": "ERROR",
      "message": "SMS dispatch failed: gateway rejected recipient",
      "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
      "context": { "messageId": "b4c2e1a0-...", "status": "FAILED", "providerStatus": "21211" }
    }
  ]
}
```

#### 2.10.4 Error & Exception Handling

| Exception | Disposition | `errorCode` |
|---|---|---|
| `MalformedLogEventException` | Persist to `logs_quarantine`, ack | `LOG-422-001` |
| `MongoWriteException` (transient) | Retry 3×, then buffer to disk | `LOG-503-001` |
| `MongoUnavailableException` | Pause the container, alert | `LOG-503-002` |
| `LogQueryTimeoutException` | 504 | `LOG-504-001` |

The guiding rule: the Logger never rejects a log event outright. Unparseable payloads are
quarantined with the raw bytes attached, because a log the system could not read is itself a
signal worth keeping.

#### 2.10.5 Testing Strategy

Although exempted by the specification, the following minimum suite is required:

| Case | Expectation |
|---|---|
| Well-formed event | Document persisted, `receivedAt` set server-side |
| Missing `logLevel` | Quarantined, offset still committed |
| Mongo unavailable | Offset **not** committed, container paused, no data loss on restart |
| 10 000-event burst | Bulk-written in batches of 500, under the configured latency budget |
| TTL index present | Verified by `getIndexes()` in the integration test |

**Mock strategy:** `MongoTemplate` mocked at the service layer; integration tests use
Testcontainers `MongoDBContainer` and `@EmbeddedKafka` together, asserting the full
Kafka → Mongo path including the quarantine branch.

---

## 3. Domain Logic & Engine Specifications

### 3.1 Data Ingestion & Mapping — Loader Service

#### 3.1.1 Directory Contract

```
/data
├── github/
│   ├── github_2026_07_27T07_00_00.json
│   └── github_2026_07_27T08_00_00.json
├── jira/
│   └── jira_2026_07_27T08_00_00.json
└── clickup/
    └── clickup_2026_07_27T07_00_00.json
```

Folder name, file prefix, and provider must agree. A `jira_*` file inside `github/` is
rejected with `MalformedFileNameException` rather than silently trusted, because trusting
either half of a contradiction produces data that is wrong in a way nobody can later detect.

In Kubernetes, `/data` is a `PersistentVolumeClaim` mounted read-only into the Loader pod
(§6.2.6).

#### 3.1.2 Filename Parsing

**Grammar:** `{provider}_{yyyy}_{MM}_{dd}T{HH}_{mm}_{ss}.{ext}`
**Regex:** `^(github|jira|clickup)_(\d{4})_(\d{2})_(\d{2})T(\d{2})_(\d{2})_(\d{2})\.(json|csv)$`

```java
package com.alerthub.loader.service;

import com.alerthub.loader.domain.Provider;
import com.alerthub.loader.domain.exception.MalformedFileNameException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ProviderFileName {

    private static final Pattern PATTERN = Pattern.compile(
            "^(github|jira|clickup)_(\\d{4}_\\d{2}_\\d{2}T\\d{2}_\\d{2}_\\d{2})\\.(json|csv)$",
            Pattern.CASE_INSENSITIVE);

    private static final DateTimeFormatter TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy_MM_dd'T'HH_mm_ss");

    private final Provider provider;
    private final LocalDateTime fileTimestamp;
    private final String rawName;

    private ProviderFileName(Provider provider, LocalDateTime fileTimestamp, String rawName) {
        this.provider = provider;
        this.fileTimestamp = fileTimestamp;
        this.rawName = rawName;
    }

    public static ProviderFileName parse(String fileName) {
        Matcher matcher = PATTERN.matcher(fileName);
        if (!matcher.matches()) {
            throw new MalformedFileNameException(fileName,
                    "Expected {provider}_yyyy_MM_ddTHH_mm_ss.{json|csv}");
        }
        Provider provider = Provider.valueOf(matcher.group(1).toUpperCase());
        try {
            // ResolverStyle.STRICT rejects 2024_02_30 and 2024_13_01.
            LocalDateTime timestamp = LocalDateTime.parse(matcher.group(2), TIMESTAMP_FORMAT);
            return new ProviderFileName(provider, timestamp, fileName);
        } catch (DateTimeParseException ex) {
            throw new MalformedFileNameException(fileName, "Unparseable timestamp component", ex);
        }
    }

    public Provider provider()          { return provider; }
    public LocalDateTime fileTimestamp() { return fileTimestamp; }
    public String rawName()              { return rawName; }
}
```

#### 3.1.3 Scan Algorithm

```
FOR each provider P in {GITHUB, JIRA, CLICKUP}:
    acquire distributed lock  alerthub:loader:lock:{P}      # TTL 15 min, SETNX
    IF lock not acquired: record SKIPPED, continue          # -> ScanAlreadyRunningException on manual call

    watermark := SELECT MAX(file_timestamp)
                 FROM scan_ledger
                 WHERE provider = P AND status = 'SUCCESS'

    files := list(/data/{P.lower()}/) filtered by ProviderFileName.parse(...)
    candidates := files WHERE fileTimestamp > watermark
                        AND file_name NOT IN (ledger rows for P)
    sort candidates ASCENDING by fileTimestamp      # order matters: watermark must advance monotonically

    scanStartedAt := Instant.now()                  # ONE value for the whole scan (spec note 2)

    FOR each file F in candidates:
        insert scan_ledger row (P, F, PENDING)
        TRY:
            records := parse(F)
            canonical := records.map(r -> map(P, r, scanStartedAt))
            validate(canonical)
            batchInsert(canonical)                  # INSERT IGNORE on uk_platform_dedup, chunks of 500
            update ledger row -> SUCCESS, record_count
        CATCH RecoverableFileException e:
            update ledger row -> FAILED, error_detail = e.message
            CONTINUE                                # one bad file must not abort the scan
    release lock
```

**Watermark rule.** The watermark advances only over `SUCCESS` rows, and candidates are
processed in ascending timestamp order. A file that fails therefore blocks nothing but itself,
and re-appears as a candidate on the next scan because its ledger row is not `SUCCESS` — but
the `uk_ledger_file` unique key means the retry updates the existing row instead of creating a
second one.

#### 3.1.4 Explicit Mapping Matrix

Canonical target is `platform_information`. Source keys are reproduced **exactly as they
appear in the provider payloads**, including the two upstream misspellings, which must not be
"corrected" in the parser.

| # | GitHub key | ClickUp key | Jira key | Canonical column | Type | Null handling |
|---|---|---|---|---|---|---|
| 1 | *(none — derived)* | *(none — derived)* | *(none — derived)* | `scan_timestamp` | `DATETIME(3)` | Always `scanStartedAt`; never taken from the payload |
| 2 | `manager_id` | `owner_id` | `manager_id` | `owner_id` | `VARCHAR(64)` | Blank/absent → `NULL` |
| 3 | `projects` | `project` | `projects` | `project` | `VARCHAR(255)` | Blank/absent → `NULL`; trimmed |
| 4 | `assignee` | `tag` | `assignee` | `tag` | `VARCHAR(255)` | Blank/absent → `NULL`; trimmed |
| 5 | `label` | `label` | `label` | `label` | `ENUM(9)` | Blank/absent → `NULL`; unknown value → `UnknownLabelException` |
| 6 | `devloper_id` *(sic)* | `worker_id` | `employeeID` | `developer_id` | `VARCHAR(64)` | Blank/absent → `NULL`; numeric input coerced to string |
| 7 | `issue` | `task` | `issue` | `task_number` | `VARCHAR(64)` | Blank/absent → `NULL` |
| 8 | `environment` | `pr_env` | `env` | `environment` | `VARCHAR(64)` | Blank/absent → `NULL`; lower-cased |
| 9 | `user_story` | `user_story` | `user_story` | `user_story` | `VARCHAR(512)` | Blank/absent → `NULL`; truncated at 512 with a `WARN` |
| 10 | `point` | `day` | `point` | `task_point` | `INT NOT NULL` | **Null/blank/absent → `0`** (spec note 1) |
| 11 | `sprint` | `currant_sprint` *(sic)* | `sprint` | `sprint` | `VARCHAR(64)` | Blank/absent → `NULL` |
| 12 | *(derived)* | *(derived)* | *(derived)* | `provider` | `ENUM(3)` | From the folder + filename prefix |
| 13 | *(derived)* | *(derived)* | *(derived)* | `source_file` | `VARCHAR(255)` | Filename, for lineage |
| 14 | *(derived)* | *(derived)* | *(derived)* | `row_hash` | `CHAR(64)` | SHA-256 over the normalised field tuple |

**Two upstream misspellings to preserve verbatim in the source key constants:**
GitHub's `devloper_id` (missing `e`) and ClickUp's `currant_sprint` (should be `current`).
They are declared as string constants in one file, `ProviderKeys`, with a comment marking
them as intentional, so that a well-meaning future refactor cannot silently break ingestion.

#### 3.1.5 Null / Empty Normalisation Rules

| Rule | Applies to | Behaviour |
|---|---|---|
| **N1** | Numeric columns (`task_point`) | `null`, `""`, `"null"`, whitespace, or absent key → `0` |
| **N2** | Numeric columns with a non-numeric value | `"abc"` → `0` plus a `WARN` log naming the file, row index, and key |
| **N3** | Numeric columns with a negative value | Persisted as-is; negatives are a provider-side signal, not a parse error |
| **N4** | String columns | `null`, `""`, whitespace-only, or the literals `"null"` / `"N/A"` / `"-"` → `NULL` |
| **N5** | String columns | Unicode-normalised (NFKC), trimmed, internal whitespace collapsed |
| **N6** | `label` | Case-insensitive match against the 9-member enum after replacing `-` and spaces with `_` (`"Good First Issue"` → `good_first_issue`) |
| **N7** | `label` unknown after N6 | `UnknownLabelException` → the **row** is skipped, the file continues, the ledger records a partial count |
| **N8** | `environment` | Lower-cased; `"PROD"`, `"prod"`, `"Production"` all normalise to `prod` via a configurable alias map |
| **N9** | Over-length strings | Truncated to the column width with a `WARN`; never silently dropped |
| **N10** | Whole row empty after normalisation | Skipped, counted in `ledger.record_count` as rejected |

```java
package com.alerthub.loader.service;

import java.text.Normalizer;
import java.util.Set;

public final class ValueNormalizer {

    private static final Set<String> NULL_TOKENS = Set.of("", "null", "nil", "n/a", "na", "-", "--");

    private ValueNormalizer() { }

    /** Rules N4, N5: canonicalise a string field, returning null for every empty form. */
    public static String normalizeString(Object raw) {
        if (raw == null) {
            return null;
        }
        String value = Normalizer.normalize(raw.toString(), Normalizer.Form.NFKC)
                                 .trim()
                                 .replaceAll("\\s+", " ");
        return NULL_TOKENS.contains(value.toLowerCase()) ? null : value;
    }

    /** Rules N1, N2, N3: NULL numeric becomes 0; unparseable becomes 0 with a caller-side warning. */
    public static int normalizeNumeric(Object raw) {
        String value = normalizeString(raw);
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
```

#### 3.1.6 Hourly Automation

```java
package com.alerthub.loader.scheduler;

import com.alerthub.loader.service.ScanOrchestrator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class HourlyScanScheduler {

    private static final Logger log = LoggerFactory.getLogger(HourlyScanScheduler.class);

    private final ScanOrchestrator orchestrator;

    public HourlyScanScheduler(ScanOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    /** Top of every hour, business time zone. Overlap is prevented by the per-provider lock. */
    @Scheduled(cron = "0 0 * * * *", zone = "${alerthub.business-timezone:UTC}")
    public void runHourlyScan() {
        String scanId = UUID.randomUUID().toString();
        log.info("Hourly scan starting scanId={}", scanId);
        orchestrator.scanAllProviders(scanId, "SCHEDULER", null);
    }
}
```

Manual scans call the same `ScanOrchestrator.scanAllProviders(...)` with
`triggerSource = "MANUAL"` and the authenticated user id — one code path, two entry points.

---

### 3.2 Condition Matrix Engine — Processor Service

#### 3.2.1 The Data Structure

`condition` is an array of arrays of metric IDs stored as MySQL `JSON`:

```
[[1, 2], [3]]
 └──┬──┘  └┬┘
    │      └──── Group 2: metric 3                       → AND over one element
    └─────────── Group 1: metric 1 AND metric 2
Overall: Group 1 OR Group 2
```

This is **disjunctive normal form (DNF)**: an OR of ANDs. The structure cannot express
`NOT`, nested parentheses beyond two levels, or an OR inside a group — which is a deliberate
limitation, since any boolean expression can be rewritten into DNF and the flat shape keeps
both the storage format and the evaluator trivially auditable.

#### 3.2.2 Validation Rules (applied at write time by Action Service, re-applied at read time by Processor)

| ID | Rule | Violation |
|---|---|---|
| C1 | Root is a JSON array | `InvalidConditionMatrixException` |
| C2 | Root is non-empty | `InvalidConditionMatrixException` |
| C3 | Every element is an array | `InvalidConditionMatrixException` |
| C4 | Every inner array is non-empty | `InvalidConditionMatrixException` |
| C5 | Every leaf is a positive integer | `InvalidConditionMatrixException` |
| C6 | Total leaf count ≤ 50 | `ConditionTooComplexException` (413) |
| C7 | Every referenced metric ID exists and is not deleted | `MetricNotFoundException` |
| C8 | Duplicate IDs within a group are allowed but collapsed | *(normalised, no error)* |

#### 3.2.3 Single-Metric Satisfaction

A metric `m` is **satisfied at instant `T`** when:

```sql
SELECT COUNT(*) >= :threshold
FROM   platform_information
WHERE  label = :label
  AND  scan_timestamp >= :T - INTERVAL :timeFrameHours HOUR
  AND  scan_timestamp <= :T
```

Reading the spec's worked example — *"If there are 10 tasks in a project labelled 'bug'
within the last 12 hours from now"* — against metric `bug_10_12`: label `bug`, window 12 h,
threshold 10, comparison `>=`. The window is **inclusive at both ends**; boundary rows count.
`T` is `scheduledFor` from the job message, not `Instant.now()` at consumption time, so a
five-minute consumer lag cannot shift the analysis window.

#### 3.2.4 Evaluation Algorithm

```
FUNCTION evaluate(condition, asOf, metricsById, countPort):
    memo := empty map                       # MetricCountKey -> long

    FOR groupIndex, group IN condition:                          # OR loop
        groupResult := TRUE
        FOR metricId IN group:                                   # AND loop
            metric := metricsById[metricId]
            IF metric IS NULL: THROW MetricNotFoundException(metricId)

            key := (metric.label, metric.timeFrameHours, asOf)
            IF key NOT IN memo:
                memo[key] := countPort.count(metric.label, metric.timeFrameHours, asOf)
            observed := memo[key]

            IF observed < metric.threshold:
                groupResult := FALSE
                BREAK                        # AND short-circuit: skip the rest of this group
        IF groupResult IS TRUE:
            RETURN TRUE                      # OR short-circuit: skip the remaining groups
    RETURN FALSE
```

**Complexity.** Worst case `O(k)` count queries where `k` is the number of *distinct*
`(label, timeFrameHours)` pairs — not the number of leaves. `[[1,1],[1]]` costs exactly one
query. Best case is one query when the first metric of the first group fails or the whole
first group passes on a single metric.

**Two short-circuits, two different reasons.** The AND break is a correctness-neutral
optimisation. The OR return is also correctness-neutral but has a visible side effect: later
groups are never evaluated, so the `groups` array in the dry-run response contains fewer
entries than the stored condition. The API documents this explicitly rather than padding with
fake `null` results.

#### 3.2.5 Reference Implementation

```java
package com.alerthub.processor.service;

import com.alerthub.processor.client.PlatformInformationClient;
import com.alerthub.processor.domain.ConditionMatrix;
import com.alerthub.processor.domain.EvaluationTrace;
import com.alerthub.processor.domain.GroupTrace;
import com.alerthub.processor.domain.MetricDefinition;
import com.alerthub.processor.domain.MetricTrace;
import com.alerthub.processor.domain.exception.ConditionEvaluationFailedException;
import com.alerthub.processor.domain.exception.MetricNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class ConditionEvaluationService {

    private static final Logger log = LoggerFactory.getLogger(ConditionEvaluationService.class);

    private final PlatformInformationClient platformClient;

    public ConditionEvaluationService(PlatformInformationClient platformClient) {
        this.platformClient = platformClient;
    }

    /**
     * Evaluates an OR-of-ANDs condition matrix.
     *
     * @param matrix       validated condition, e.g. [[1,2],[3]]
     * @param metricsById  every metric referenced by the matrix, pre-resolved in one batch call
     * @param asOf         evaluation instant — the job's scheduledFor, never Instant.now()
     * @return a full trace whose {@code result} field is the boolean outcome
     */
    public EvaluationTrace evaluate(ConditionMatrix matrix,
                                    Map<Long, MetricDefinition> metricsById,
                                    Instant asOf) {

        Map<CountKey, Long> memo = new HashMap<>();
        List<GroupTrace> groupTraces = new ArrayList<>();

        List<List<Long>> groups = matrix.groups();
        for (int groupIndex = 0; groupIndex < groups.size(); groupIndex++) {
            List<Long> group = groups.get(groupIndex);
            List<MetricTrace> metricTraces = new ArrayList<>();
            boolean groupSatisfied = true;

            for (Long metricId : group) {
                MetricDefinition metric = metricsById.get(metricId);
                if (metric == null) {
                    throw new MetricNotFoundException(metricId,
                            "Referenced by condition group " + groupIndex);
                }

                CountKey key = new CountKey(metric.label(), metric.timeFrameHours());
                long observed = memo.computeIfAbsent(key, k -> countOrFail(k, asOf));
                boolean satisfied = observed >= metric.threshold();

                metricTraces.add(new MetricTrace(metric.id(), metric.label(),
                        metric.threshold(), metric.timeFrameHours(), observed, satisfied));

                if (!satisfied) {
                    groupSatisfied = false;
                    break;                       // AND short-circuit
                }
            }

            groupTraces.add(new GroupTrace(groupIndex, "AND", groupSatisfied, metricTraces));

            if (groupSatisfied) {                // OR short-circuit
                log.debug("Condition satisfied by group {} after {} distinct count queries",
                        groupIndex, memo.size());
                return new EvaluationTrace(true, asOf, groupTraces);
            }
        }
        return new EvaluationTrace(false, asOf, groupTraces);
    }

    private long countOrFail(CountKey key, Instant asOf) {
        try {
            return platformClient.count(key.label(), key.timeFrameHours(), asOf).count();
        } catch (RuntimeException ex) {
            throw new ConditionEvaluationFailedException(
                    "Count query failed for label=" + key.label()
                            + " window=" + key.timeFrameHours() + "h", ex);
        }
    }

    private record CountKey(String label, int timeFrameHours) { }
}
```

#### 3.2.6 Truth Table for the Specification's Example

Condition `[[1, 2], [3]]` — metric 1 = `help_wanted ≥ 1 / 4h`, metric 2 = `bug ≥ 10 / 12h`,
metric 3 = `good_first_issue ≥ 1 / 24h`.

| m1 | m2 | m3 | Group 1 (`m1 ∧ m2`) | Group 2 (`m3`) | Result | Count queries issued |
|---|---|---|---|---|---|---|
| ✗ | – | ✗ | `false` (short-circuit at m1) | `false` | **false** | 2 |
| ✗ | – | ✓ | `false` (short-circuit at m1) | `true` | **true** | 2 |
| ✓ | ✗ | ✗ | `false` | `false` | **false** | 3 |
| ✓ | ✗ | ✓ | `false` | `true` | **true** | 3 |
| ✓ | ✓ | – | `true` | *not evaluated* | **true** | 2 |

The "count queries issued" column is a test assertion, not documentation trivia: it is how
the short-circuit contract is enforced in CI.

#### 3.2.7 30-Minute Job Scheduler Specification

Owned by Action Service; feeds Processor.

| Property | Value |
|---|---|
| Cron expression | `0 0,30 * * * *` (00 and 30 past every hour, second 0) |
| Time zone | `${alerthub.business-timezone}`, default `UTC` |
| Window semantics | Actions whose `run_on_time` falls in `[tickStart, tickStart + 30m)` |
| Day matching | `run_on_day = <currentDayOfWeek>` **OR** `run_on_day = 'ALL'` |
| Flag gate | `is_enabled = true` **AND** `is_deleted = false` |
| Concurrency | Multi-replica safe via `uk_dispatch_idempotency (action_id, scheduled_for)` |
| Batching | Cursor over 500 rows at a time; producer sends asynchronously with a callback |
| Post-dispatch | `last_run` updated to `scheduledFor` on successful Kafka ack |

**Dispatch query**

```sql
SELECT id, user_id, name, `condition`, `to`, action_type, message, run_on_time, run_on_day
FROM   action
WHERE  is_enabled = TRUE
  AND  is_deleted = FALSE
  AND  (run_on_day = :currentDay OR run_on_day = 'ALL')
  AND  run_on_time >= :tickStart
  AND  run_on_time <  :tickEnd
ORDER  BY id
LIMIT  500 OFFSET :offset;
```

```java
package com.alerthub.action.scheduler;

import com.alerthub.action.service.ActionDispatchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;

@Component
public class ActionJobScheduler {

    private static final Logger log = LoggerFactory.getLogger(ActionJobScheduler.class);

    private final ActionDispatchService dispatchService;
    private final Clock clock;                     // injected so tests can freeze time

    public ActionJobScheduler(ActionDispatchService dispatchService, Clock clock) {
        this.dispatchService = dispatchService;
        this.clock = clock;
    }

    @Scheduled(cron = "0 0,30 * * * *", zone = "${alerthub.business-timezone:UTC}")
    public void dispatchDueActions() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalTime tickStart = now.toLocalTime().truncatedTo(ChronoUnit.MINUTES)
                                 .withMinute(now.getMinute() < 30 ? 0 : 30);
        LocalTime tickEnd = tickStart.plusMinutes(30);

        int dispatched = dispatchService.dispatchWindow(
                now.getDayOfWeek(), tickStart, tickEnd, now.toLocalDate());

        log.info("Scheduler tick day={} window=[{},{}) dispatched={}",
                now.getDayOfWeek(), tickStart, tickEnd, dispatched);
    }
}
```

**Half-open window `[tickStart, tickEnd)`.** An action at `14:30` belongs to the 14:30 tick
only. A closed interval would dispatch it at both 14:00 and 14:30 — a duplicate the
idempotency key would then have to absorb, which is the wrong layer to fix it at.

---

### 3.3 Security & RBAC Enforcement

#### 3.3.1 Schema

Defined in §2.8.2 (`users`, `role`, `user_role`). The trust boundary is: **User owns the
rows, Security owns the decisions.**

#### 3.3.2 Authentication Flow

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant U as User Service
    participant S as Security Service
    participant A as Action Service

    C->>S: POST /api/v1/auth/login {username, password}
    S->>U: POST /users/internal/credentials {username}
    U-->>S: {id, passwordHash, isAdmin, roles[], isActive, lockedUntil}
    S->>S: BCrypt.matches(password, hash) + lockout checks
    S-->>C: 200 {accessToken (15 min), refreshToken (8 h), permissions[]}

    C->>A: POST /api/v1/actions  (Authorization: Bearer ...)
    A->>A: Verify signature locally against cached JWKS
    A->>A: @PreAuthorize("hasAuthority('createAction')")
    A-->>C: 201 Created
```

Token verification is **local** in every service using the JWKS public key, so an outage of
the Security service degrades only login and revocation, not the entire API surface.
The trade-off is that revocation is not instant: a denylisted token remains valid at other
services until it expires (15 min ceiling) unless they consult
`POST /api/v1/auth/validate`, which the two `trigger*` endpoints do because their blast
radius justifies the extra hop.

#### 3.3.3 Permission → Endpoint Matrix

All 10 roles mapped to every guarded endpoint. `read` (id 10) is implicit for every
authenticated user; **admin** satisfies every row unconditionally.

| Role id | Permission | Service | Guarded endpoints |
|---|---|---|---|
| 1 | `createAction` | Action | `POST /api/v1/actions` |
| 2 | `updateAction` | Action | `PUT /api/v1/actions/{id}`, `PATCH /api/v1/actions/{id}/enabled` |
| 3 | `deleteAction` | Action | `DELETE /api/v1/actions/{id}` |
| 4 | `createMetric` | Metric | `POST /api/v1/metrics` |
| 5 | `updateMetric` | Metric | `PUT /api/v1/metrics/{id}` |
| 6 | `deleteMetric` | Metric | `DELETE /api/v1/metrics/{id}` |
| 7 | `triggerScan` | Loader | `POST /api/v1/loader/scan`, `POST /api/v1/loader/scan/{provider}` |
| 8 | `triggerProcess` | Action, Processor | `POST /api/v1/actions/{id}/trigger`, `POST /api/v1/processor/evaluate` |
| 9 | `triggerEvaluation` | Evaluation | all three `/evaluation/developer/**` endpoints |
| 10 | `read` | Action, Metric, Loader | `GET /api/v1/actions/**`, `GET /api/v1/metrics/**`, `GET /api/v1/loader/scans/**`, `GET /api/v1/platform-information` |
| — | **admin only** | User | `POST /api/v1/users`, `DELETE /api/v1/users/{id}`, `POST /api/v1/users/{id}/roles`, `DELETE /api/v1/users/{id}/roles/{roleId}`, `GET /api/v1/logs/**` |

#### 3.3.4 Enforcement Mechanism

Two layers, both required:

1. **Filter layer** — `JwtAuthenticationFilter` extends `OncePerRequestFilter`, verifies the
   signature and expiry, and materialises a `UsernamePasswordAuthenticationToken` whose
   authorities are the `roles` claim, plus `ROLE_ADMIN` when `isAdmin` is true.
2. **Method layer** — `@PreAuthorize` on every controller method. Defence in depth: a routing
   mistake that exposes a controller on an unguarded path is still blocked at the method.

```java
package com.alerthub.common.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtVerifier verifier;

    public JwtAuthenticationFilter(JwtVerifier verifier) {
        this.verifier = verifier;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {

        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            chain.doFilter(request, response);              // anonymous; @PreAuthorize will reject
            return;
        }

        try {
            Claims claims = verifier.verify(header.substring(BEARER_PREFIX.length()));

            List<SimpleGrantedAuthority> authorities = new ArrayList<>();
            claims.get("roles", List.class)
                  .forEach(role -> authorities.add(new SimpleGrantedAuthority(role.toString())));
            if (Boolean.TRUE.equals(claims.get("isAdmin", Boolean.class))) {
                authorities.add(new SimpleGrantedAuthority("ROLE_ADMIN"));
            }

            var authentication = new UsernamePasswordAuthenticationToken(
                    claims.getSubject(), null, authorities);
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authentication);

            org.slf4j.MDC.put("userId", claims.getSubject());
            chain.doFilter(request, response);
        } catch (JwtException ex) {
            SecurityContextHolder.clearContext();
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "SEC-401-004");
        } finally {
            org.slf4j.MDC.remove("userId");
        }
    }
}
```

```java
package com.alerthub.action.api;

import org.springframework.security.access.prepost.PreAuthorize;

// Illustrative guard placement — one annotation per guarded operation.
public interface ActionEndpointGuards {

    @PreAuthorize("hasAnyAuthority('createAction') or hasRole('ADMIN')")
    void create();

    @PreAuthorize("hasAnyAuthority('updateAction') or hasRole('ADMIN')")
    void update();

    @PreAuthorize("hasAnyAuthority('deleteAction') or hasRole('ADMIN')")
    void softDelete();

    @PreAuthorize("hasAnyAuthority('triggerProcess') or hasRole('ADMIN')")
    void manualTrigger();

    @PreAuthorize("isAuthenticated()")   // 'read' is implicit for every user
    void list();
}
```

#### 3.3.5 Ownership vs Permission

Holding `updateAction` does not grant the right to modify **another manager's** action.
Every mutating service method applies a second check:

```
IF NOT principal.isAdmin AND resource.userId != principal.userId:
    THROW ResourceOwnershipException          # 403, errorCode SEC-403-003
```

This is intentionally separate from the RBAC layer: permissions answer *what* a user may do,
ownership answers *to which rows*. Collapsing them into one check is how multi-tenant systems
grow cross-tenant data leaks.

---

## 4. Analytics & Messaging Pipeline

### 4.1 Evaluation Service APIs

All three endpoints share the `since` semantics: `windowStart = asOf - since days`,
`windowEnd = asOf`, **inclusive at both ends**, compared against `scan_timestamp`.
Valid range `1 ≤ since ≤ 365`.

#### 4.1.1 EP-1 — Developer With the Most Occurrences of a Label

```
GET /evaluation/developer/mostlabel?label={labelName}&since={day}
Authorization: Bearer <token>          Permission: triggerEvaluation
```

| Parameter | In | Type | Required | Constraint |
|---|---|---|---|---|
| `label` | query | string | yes | One of the 9 enum values |
| `since` | query | integer | yes | 1–365 |
| `project` | query | string | no | Optional scope narrowing |
| `notify` | query | boolean | no | Default `true`; `false` suppresses the email side effect |

**Backing SQL**

```sql
SELECT   developer_id, COUNT(*) AS task_count
FROM     platform_information
WHERE    label = :label
  AND    developer_id IS NOT NULL
  AND    scan_timestamp >= :windowStart
  AND    scan_timestamp <= :windowEnd
GROUP BY developer_id
ORDER BY task_count DESC, developer_id ASC     -- deterministic tie-break
LIMIT    5;                                     -- winner + 4 runners-up
```

**Response `200 OK`**

```json
{
  "label": "bug",
  "sinceDays": 7,
  "windowStart": "2026-07-20T09:00:00Z",
  "windowEnd": "2026-07-27T09:00:00Z",
  "developerId": "1001",
  "taskCount": 34,
  "runnersUp": [
    { "developerId": "1004", "taskCount": 29 },
    { "developerId": "1002", "taskCount": 17 }
  ],
  "notificationDispatched": true,
  "messageId": "9c1e5d02-4f3a-4b21-8e0f-9a1c3d5b7e11"
}
```

Ties are resolved by `developer_id` ascending and the full top-5 is returned, so a manager can
see that the "winner" led by one task rather than by thirty. A single scalar answer to a
performance question invites a decision the data does not support.

#### 4.1.2 EP-2 — Label Aggregate for One Developer

```
GET /evaluation/developer/{developer_id}/labelaggregate?since={day}
Authorization: Bearer <token>          Permission: triggerEvaluation
```

**Backing SQL**

```sql
SELECT   label, COUNT(*) AS task_count
FROM     platform_information
WHERE    developer_id = :developerId
  AND    label IS NOT NULL
  AND    scan_timestamp >= :windowStart
  AND    scan_timestamp <= :windowEnd
GROUP BY label
ORDER BY task_count DESC;
```

**Response `200 OK`** — all 9 labels present, zero-filled, so clients can render a fixed
chart axis without null handling:

```json
{
  "developerId": "1001",
  "sinceDays": 7,
  "windowStart": "2026-07-20T09:00:00Z",
  "windowEnd": "2026-07-27T09:00:00Z",
  "countsByLabel": {
    "bug": 34, "documentation": 2, "duplicate": 0, "enhancement": 11,
    "good_first_issue": 1, "help_wanted": 5, "invalid": 0, "question": 3, "wontfix": 0
  },
  "total": 56,
  "unlabelled": 4,
  "notificationDispatched": true,
  "messageId": "1de6f80a-5c22-4f7d-9b0a-77c2e1b4a5d9"
}
```

`unlabelled` is reported separately rather than folded into `total`, because
`sum(countsByLabel) != total` would otherwise look like a bug in every client that checks it.

#### 4.1.3 EP-3 — Total Task Amount for One Developer

```
GET /evaluation/developer/{developer_id}/task-amount?since={day}
Authorization: Bearer <token>          Permission: triggerEvaluation
```

**Backing SQL**

```sql
SELECT COUNT(*)                     AS task_count,
       COUNT(DISTINCT project)      AS distinct_projects,
       COALESCE(SUM(task_point), 0) AS total_points
FROM   platform_information
WHERE  developer_id = :developerId
  AND  scan_timestamp >= :windowStart
  AND  scan_timestamp <= :windowEnd;
```

**Response `200 OK`**

```json
{
  "developerId": "1001",
  "sinceDays": 7,
  "windowStart": "2026-07-20T09:00:00Z",
  "windowEnd": "2026-07-27T09:00:00Z",
  "taskCount": 60,
  "distinctProjects": 3,
  "totalPoints": 143,
  "notificationDispatched": true,
  "messageId": "5f0b2c31-8a44-4c9e-b7d2-6e3a1f0c8b22"
}
```

#### 4.1.4 Automatic Email Integration

Per the specification: *"Once the result is obtained from the endpoint, it should be sent to
the notifications queue with the 'email' topic."*

```mermaid
sequenceDiagram
    autonumber
    participant M as Manager (client)
    participant E as Evaluation Service
    participant L as Loader Service
    participant K as alerthub.notifications.email
    participant S as Sender Email

    M->>E: GET /evaluation/developer/1001/labelaggregate?since=7
    E->>E: Validate label / since / permission
    E->>L: POST /platform-information/analytics/label-aggregate
    L-->>E: aggregated counts
    E->>E: Render EvaluationReport (HTML + plaintext)
    E-)K: produce NotificationMessage (async, after commit)
    E-->>M: 200 OK {result..., notificationDispatched: true, messageId}
    K->>S: consume
    S->>S: SMTP dispatch to the requesting manager's email
```

**Recipient resolution.** The report goes to the **authenticated caller's** email, fetched
from the JWT `sub` via a cached Feign call to `GET /api/v1/users/{id}`. It is not sent to the
developer being evaluated, and not to a configured static address — either alternative would
mean one manager's query landing in someone else's inbox.

**Produced `NotificationMessage`**

```json
{
  "messageId": "1de6f80a-5c22-4f7d-9b0a-77c2e1b4a5d9",
  "actionId": null,
  "recipient": "ameen@gmail.com",
  "channel": "EMAIL",
  "subject": "Alert Hub — Evaluation report: developer 1001, last 7 days",
  "body": "Developer 1001 — 20 Jul to 27 Jul 2026\n\nbug: 34\nenhancement: 11\nhelp_wanted: 5\n...\nTotal: 56 tasks across 3 projects (143 points)",
  "source": "EVALUATION",
  "evaluatedAt": "2026-07-27T09:00:00Z",
  "traceId": "9e1f0a4b7c2d3e5f6a8b9c0d1e2f3a4b"
}
```

`actionId` is explicitly `null` and `source` is `EVALUATION`, so the Sender can distinguish
alert traffic from report traffic in its logs and metrics without parsing the subject line.

**Failure isolation.** The Kafka publish is a `@TransactionalEventListener(phase = AFTER_COMMIT)`
side effect. If the publish fails, the HTTP response degrades to `502 EVL-502-001` **with the
computed result still embedded in `details`** — the manager gets their answer on screen even
when the mail path is broken.

---

### 4.2 Notification Consumer Loop

Both senders implement the identical loop; only the topic, the port, and the validation of
`recipient` differ.

```
LOOP forever:
    records := consumer.poll(500ms)                       # max.poll.records = 20
    FOR record IN records:
        MDC.put(traceId, messageId, actionId)
        TRY:
            msg := deserialize(record.value)              # -> MalformedMessage => DLQ, ack
            IF idempotencyStore.seen(msg.messageId):
                log.warn("Duplicate suppressed")          # -> ack, next record
                ack(record); CONTINUE
            validateRecipient(msg.recipient)              # -> Invalid* => DLQ, ack
            result := gateway.send(msg)                    # SMTP or SMS gateway
            idempotencyStore.markSent(msg.messageId, 24h)
            log.info("Notification sent status=SUCCESS provider={} segments={}",
                     result.providerMessageId, result.segments)
            ack(record)                                    # MANUAL_IMMEDIATE, after the send
        CATCH TransientException e:
            log.warn("Transient failure attempt={} — will retry", attempt)
            THROW                                          # DefaultErrorHandler backoff
        CATCH PermanentException e:
            log.error("Notification failed status=FAILED reason={}", e.code, e)
            publishToDlq(record, e); ack(record)
        FINALLY:
            MDC.clear()
```

**Ordering of the three critical steps** — send, mark-sent, acknowledge — is not arbitrary:

- Acking **before** sending would lose messages on a crash between the two.
- Marking sent **before** sending would suppress a legitimate retry of a failed send.
- The chosen order can, in the crash window between `send` and `markSent`, produce one
  duplicate. That is the correct trade: a duplicate alert is an annoyance, a lost alert is a
  missed production incident.

**Consumer group and partitioning**

| Topic | Group | Partitions | Key | Rationale |
|---|---|---|---|---|
| `alerthub.jobs` | `alerthub-processor` | 6 | `actionId` | Per-action ordering; parallelism across actions |
| `alerthub.notifications.email` | `alerthub-sender-email` | 3 | `actionId` | Ordered delivery per action |
| `alerthub.notifications.sms` | `alerthub-sender-sms` | 3 | `actionId` | Same |
| `alerthub.logs` | `alerthub-logger` | 3 | `serviceName` | Groups a service's logs on one partition |

---

### 4.3 Centralised Logging Protocol

#### 4.3.1 Emission Path

```
Application code
  └─ log.info("...")                       SLF4J API — the only thing application code sees
       └─ Logback
            ├─ ConsoleAppender             human-readable, for kubectl logs
            └─ AsyncAppender
                 └─ KafkaLogAppender       serialises ILoggingEvent + MDC -> alerthub.logs
                                            └─ Logger Service consumer -> MongoDB logs
```

`AsyncAppender` with `neverBlock=true` and a 8192-event ring buffer is the load-bearing
detail: when Kafka is slow or down, log events are **dropped**, never queued into the request
thread. A logging subsystem that can apply backpressure to business traffic is an outage
waiting to happen.

#### 4.3.2 Mandatory Log Points (spec requirement)

| Service | Event | Level | Required MDC keys |
|---|---|---|---|
| Processor | Message inserted into Kafka | `INFO` | `actionId`, `messageId`, `topic`, `partition`, `offset` |
| Processor | Condition evaluated `false`, no message produced | `DEBUG` | `actionId`, `messageId`, `groupsEvaluated` |
| Processor | Evaluation failed | `ERROR` | `actionId`, `messageId`, `errorCode` |
| Sender Email | Send succeeded | `INFO` | `messageId`, `recipientHash`, `status=SUCCESS` |
| Sender Email | Send failed | `ERROR` | `messageId`, `recipientHash`, `status=FAILED`, `errorCode` |
| Sender SMS | Send succeeded | `INFO` | `messageId`, `recipientHash`, `status=SUCCESS`, `segments` |
| Sender SMS | Send failed | `ERROR` | `messageId`, `recipientHash`, `status=FAILED`, `providerStatus` |

`recipientHash` rather than `recipient`: log documents live 30 days in a store queried by
operators, and there is no operational reason for a phone number or email address to sit in
them. The hash is `SHA-256(recipient + pepper)` truncated to 16 hex characters, which is
enough to correlate repeated failures to the same recipient without storing the identifier.

#### 4.3.3 Logback Configuration

```xml
<!-- src/main/resources/logback-spring.xml — identical across all services -->
<configuration>
    <springProperty scope="context" name="serviceName" source="spring.application.name"/>
    <springProperty scope="context" name="kafkaBootstrap" source="spring.kafka.bootstrap-servers"/>

    <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
        <encoder>
            <pattern>%d{ISO8601} %-5level [%X{traceId:-},%X{actionId:-}] %logger{36} - %msg%n</pattern>
        </encoder>
    </appender>

    <appender name="KAFKA" class="com.alerthub.common.logging.KafkaLogAppender">
        <topic>alerthub.logs</topic>
        <bootstrapServers>${kafkaBootstrap}</bootstrapServers>
        <serviceName>${serviceName}</serviceName>
        <includeMdc>true</includeMdc>
        <includeStackTrace>true</includeStackTrace>
    </appender>

    <appender name="ASYNC_KAFKA" class="ch.qos.logback.classic.AsyncAppender">
        <queueSize>8192</queueSize>
        <discardingThreshold>0</discardingThreshold>
        <neverBlock>true</neverBlock>            <!-- drop rather than block the caller -->
        <appender-ref ref="KAFKA"/>
    </appender>

    <root level="INFO">
        <appender-ref ref="CONSOLE"/>
        <appender-ref ref="ASYNC_KAFKA"/>
    </root>

    <logger name="com.alerthub" level="DEBUG"/>
    <logger name="org.apache.kafka" level="WARN"/>   <!-- avoid a log feedback loop -->
</configuration>
```

`org.apache.kafka` is pinned to `WARN` deliberately: a Kafka client that logs at `DEBUG`
through a Kafka appender produces log events about producing log events.

#### 4.3.4 Appender Implementation

```java
package com.alerthub.common.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

public class KafkaLogAppender extends UnsynchronizedAppenderBase<ILoggingEvent> {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private String topic = "alerthub.logs";
    private String bootstrapServers;
    private String serviceName = "unknown";
    private boolean includeMdc = true;
    private boolean includeStackTrace = true;

    private Producer<String, String> producer;

    @Override
    public void start() {
        Properties props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.ACKS_CONFIG, "1");            // logs do not need acks=all
        props.put(ProducerConfig.LINGER_MS_CONFIG, 50);
        props.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "snappy");
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 1000);   // never stall the log thread
        this.producer = new KafkaProducer<>(props);
        super.start();
    }

    @Override
    protected void append(ILoggingEvent event) {
        try {
            Map<String, Object> document = new LinkedHashMap<>();
            document.put("timestamp", Instant.ofEpochMilli(event.getTimeStamp()).toString());
            document.put("serviceName", serviceName);
            document.put("logLevel", event.getLevel().toString());
            document.put("message", event.getFormattedMessage());
            document.put("loggerName", event.getLoggerName());
            document.put("threadName", event.getThreadName());

            Map<String, String> mdc = event.getMDCPropertyMap();
            document.put("traceId", mdc.get("traceId"));
            document.put("spanId", mdc.get("spanId"));
            document.put("podName", System.getenv().getOrDefault("POD_NAME", "local"));

            if (includeMdc && !mdc.isEmpty()) {
                Map<String, String> context = new HashMap<>(mdc);
                context.remove("traceId");
                context.remove("spanId");
                document.put("context", context);
            }

            IThrowableProxy throwable = event.getThrowableProxy();
            if (includeStackTrace && throwable != null) {
                document.put("stackTrace", ThrowableProxyUtil.asString(throwable));
            }

            producer.send(new ProducerRecord<>(topic, serviceName,
                    MAPPER.writeValueAsString(document)));
        } catch (Exception ex) {
            addWarn("Log shipping failed; event dropped: " + ex.getMessage());
            // Never rethrow: a failure to log must not fail the request that produced it.
        }
    }

    @Override
    public void stop() {
        if (producer != null) {
            producer.flush();
            producer.close();
        }
        super.stop();
    }

    public void setTopic(String topic)                     { this.topic = topic; }
    public void setBootstrapServers(String bootstrap)      { this.bootstrapServers = bootstrap; }
    public void setServiceName(String serviceName)         { this.serviceName = serviceName; }
    public void setIncludeMdc(boolean includeMdc)          { this.includeMdc = includeMdc; }
    public void setIncludeStackTrace(boolean include)      { this.includeStackTrace = include; }
}
```

#### 4.3.5 Trace Correlation

A `traceId` is generated at the first entry point (HTTP filter or Kafka consumer interceptor),
placed in the MDC, propagated as the `X-Trace-Id` header on every Feign call and as a Kafka
header on every produced record. `GET /api/v1/logs/trace/{traceId}` then reassembles the full
cross-service story of one alert:

```
14:00:00.031 action        INFO  Scheduler tick dispatched=1 actionId=2
14:00:00.114 processor     INFO  Consumed job actionId=2 messageId=b4c2...
14:00:00.298 processor     DEBUG Group 0 result=false observed={m1:3,m2:7}
14:00:00.402 processor     DEBUG Group 1 result=true  observed={m3:2}
14:00:00.417 processor     INFO  Produced notification topic=alerthub.notifications.email
14:00:00.655 sender-email  INFO  Notification sent status=SUCCESS recipientHash=9f2c1a7b4e0d3c85
```

---

## 5. OpenAPI (Swagger) & Quality Assurance Standards

### 5.1 Dependency and Base Configuration

Every service (Logger optional per spec, but recommended) adds:

```xml
<dependency>
    <groupId>org.springdoc</groupId>
    <artifactId>springdoc-openapi-starter-webmvc-ui</artifactId>
    <version>2.6.0</version>
</dependency>
```

| Path | Purpose |
|---|---|
| `/swagger-ui.html` | Interactive UI |
| `/v3/api-docs` | OpenAPI 3.1 JSON |
| `/v3/api-docs.yaml` | OpenAPI 3.1 YAML — committed to the repo and diffed in CI |

```java
package com.alerthub.common.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Configuration
public class OpenApiConfig {

    @Value("${spring.application.name}")
    private String serviceName;

    @Value("${alerthub.api.version:v1}")
    private String apiVersion;

    @Bean
    public OpenAPI alertHubOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Alert Hub — " + serviceName)
                        .version(apiVersion)
                        .description("Alert Hub microservice API. See ARCHITECTURE.md for context.")
                        .contact(new Contact().name("Alert Hub Engineering").email("eng@alerthub.local"))
                        .license(new License().name("Proprietary")))
                .servers(List.of(
                        new Server().url("http://localhost:8080").description("Local"),
                        new Server().url("http://alerthub.local").description("Minikube ingress")))
                .addSecurityItem(new SecurityRequirement().addList("bearerAuth"))
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("JWT issued by POST /api/v1/auth/login")));
    }
}
```

### 5.2 Standardised Annotation Pattern

Every controller method carries the same annotation shape. This is the reference exemplar —
copy the structure, change the nouns:

```java
package com.alerthub.metric.api;

import com.alerthub.common.error.ApiErrorResponse;
import com.alerthub.metric.api.dto.CreateMetricRequest;
import com.alerthub.metric.api.dto.MetricResponse;
import com.alerthub.metric.service.MetricService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

@RestController
@RequestMapping("/api/v1/metrics")
@Tag(name = "Metrics", description = "Definition registry for threshold-based metrics")
public class MetricController {

    private final MetricService metricService;

    public MetricController(MetricService metricService) {
        this.metricService = metricService;
    }

    @Operation(
            summary = "Create a metric",
            description = "Registers a (label, threshold, timeFrameHours) triple that actions "
                        + "may reference by ID inside a condition matrix.",
            operationId = "createMetric")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Metric created",
                    content = @Content(schema = @Schema(implementation = MetricResponse.class))),
            @ApiResponse(responseCode = "400", description = "Validation failure (MTR-400-00x)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Missing or invalid token",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Missing createMetric permission",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Duplicate metric name (MTR-409-001)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    @PreAuthorize("hasAnyAuthority('createMetric') or hasRole('ADMIN')")
    @PostMapping
    public ResponseEntity<MetricResponse> create(
            @Valid @RequestBody CreateMetricRequest request,
            @AuthenticationPrincipal String userId) {

        MetricResponse created = metricService.create(request, Long.valueOf(userId));
        return ResponseEntity.created(URI.create("/api/v1/metrics/" + created.id())).body(created);
    }

    @Operation(summary = "Fetch a metric by ID", operationId = "getMetric")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Found"),
            @ApiResponse(responseCode = "404", description = "Metric not found (MTR-404-001)",
                    content = @Content(schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/{id}")
    public ResponseEntity<MetricResponse> getById(
            @Parameter(description = "Metric identifier as referenced in condition matrices",
                       example = "2", required = true)
            @PathVariable Long id) {
        return ResponseEntity.ok(metricService.findById(id));
    }
}
```

**Annotation checklist enforced in code review:**

1. `@Tag` on every controller, with a description — not just a name.
2. `@Operation` with `summary`, `description`, and a stable `operationId` (client generators
   key off it; renaming one is a breaking change).
3. `@ApiResponses` covering **every** status the method can return, including 401/403.
4. `ApiErrorResponse` as the schema for every non-2xx.
5. `@Parameter` with `description` and `example` on every path and query parameter.
6. `@Schema` on DTO fields with `example`, `description`, and `requiredMode`.
7. `@PreAuthorize` present on every guarded method, and its permission named in the
   `@Operation` description.

**DTO annotation exemplar**

```java
package com.alerthub.metric.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(name = "CreateMetricRequest", description = "Payload for registering a new metric")
public record CreateMetricRequest(

        @Schema(description = "Unique metric name within the owner's scope",
                example = "bug_10_12", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Size(max = 128)
        String name,

        @Schema(description = "One of the nine supported task labels",
                example = "bug", requiredMode = Schema.RequiredMode.REQUIRED,
                allowableValues = {"bug", "documentation", "duplicate", "enhancement",
                                   "good_first_issue", "help_wanted", "invalid",
                                   "question", "wontfix"})
        @NotBlank
        String label,

        @Schema(description = "Minimum matching task count for the metric to be satisfied",
                example = "10", minimum = "1", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull @Min(1)
        Integer threshold,

        @Schema(description = "Look-back window in hours (1-24)",
                example = "12", minimum = "1", maximum = "24",
                requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull @Min(1) @Max(24)
        Integer timeFrameHours) { }
```

### 5.3 Global Exception Handler & `ApiErrorResponse`

**Schema — identical across all 10 services:**

```json
{
  "timestamp": "2026-07-27T09:41:12.338Z",
  "status": 409,
  "error": "Conflict",
  "errorCode": "MTR-409-002",
  "message": "Metric 2 cannot be deleted while referenced by active actions",
  "path": "/api/v1/metrics/2",
  "method": "DELETE",
  "service": "metric-service",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "details": [
    { "field": "id", "issue": "REFERENCED", "value": "2", "referencedBy": [2, 7] }
  ]
}
```

```java
package com.alerthub.common.error;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

@Schema(name = "ApiErrorResponse", description = "Uniform error envelope for every Alert Hub service")
public record ApiErrorResponse(

        @Schema(example = "2026-07-27T09:41:12.338Z") Instant timestamp,
        @Schema(example = "409")                      int status,
        @Schema(example = "Conflict")                 String error,
        @Schema(example = "MTR-409-002",
                description = "Stable machine-readable code: {SERVICE}-{HTTP}-{SEQ}")
        String errorCode,
        @Schema(example = "Metric 2 cannot be deleted while referenced by active actions")
        String message,
        @Schema(example = "/api/v1/metrics/2")        String path,
        @Schema(example = "DELETE")                   String method,
        @Schema(example = "metric-service")           String service,
        @Schema(example = "4bf92f3577b34da6a3ce929d0e0e4736") String traceId,
        List<ErrorDetail> details) {

    @Schema(name = "ErrorDetail")
    public record ErrorDetail(String field, String issue, String value) { }
}
```

```java
package com.alerthub.common.error;

import com.alerthub.common.error.ApiErrorResponse.ErrorDetail;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.List;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @Value("${spring.application.name}")
    private String serviceName;

    /** Every domain exception carries its own HTTP status and stable error code. */
    @ExceptionHandler(AlertHubException.class)
    public ResponseEntity<ApiErrorResponse> handleDomain(AlertHubException ex,
                                                         HttpServletRequest request) {
        HttpStatus status = ex.status();
        if (status.is5xxServerError()) {
            log.error("Domain failure code={} path={}", ex.errorCode(), request.getRequestURI(), ex);
        } else {
            log.warn("Domain rejection code={} path={} msg={}",
                    ex.errorCode(), request.getRequestURI(), ex.getMessage());
        }
        return ResponseEntity.status(status).body(build(status, ex.errorCode(),
                ex.getMessage(), request, ex.details()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException ex,
                                                             HttpServletRequest request) {
        List<ErrorDetail> details = ex.getBindingResult().getFieldErrors().stream()
                .map(fieldError -> new ErrorDetail(
                        fieldError.getField(),
                        fieldError.getDefaultMessage(),
                        String.valueOf(fieldError.getRejectedValue())))
                .toList();
        return ResponseEntity.badRequest().body(build(HttpStatus.BAD_REQUEST,
                serviceCode() + "-400-000", "Request validation failed", request, details));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiErrorResponse> handleAccessDenied(AccessDeniedException ex,
                                                               HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(build(HttpStatus.FORBIDDEN,
                "SEC-403-001", "Insufficient permission for this operation", request, List.of()));
    }

    /** Catch-all: never leak a stack trace or an internal message to the client. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(Exception ex,
                                                             HttpServletRequest request) {
        log.error("Unhandled exception path={}", request.getRequestURI(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(build(HttpStatus.INTERNAL_SERVER_ERROR, serviceCode() + "-500-000",
                        "An unexpected error occurred. Reference the traceId when reporting.",
                        request, List.of()));
    }

    private ApiErrorResponse build(HttpStatus status, String code, String message,
                                   HttpServletRequest request, List<ErrorDetail> details) {
        return new ApiErrorResponse(
                Instant.now(), status.value(), status.getReasonPhrase(), code, message,
                request.getRequestURI(), request.getMethod(), serviceName,
                MDC.get("traceId"), details);
    }

    private String serviceCode() {
        return switch (serviceName) {
            case "loader-service"       -> "LDR";
            case "security-service"     -> "SEC";
            case "action-service"       -> "ACT";
            case "metric-service"       -> "MTR";
            case "processor-service"    -> "PRC";
            case "sender-email-service" -> "EML";
            case "sender-sms-service"   -> "SMS";
            case "user-service"         -> "USR";
            case "evaluation-service"   -> "EVL";
            case "logger-service"       -> "LOG";
            default                     -> "GEN";
        };
    }
}
```

```java
package com.alerthub.common.error;

import com.alerthub.common.error.ApiErrorResponse.ErrorDetail;
import org.springframework.http.HttpStatus;

import java.util.List;

/** Base class for every Alert Hub domain exception. */
public abstract class AlertHubException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;
    private final List<ErrorDetail> details;

    protected AlertHubException(HttpStatus status, String errorCode, String message) {
        this(status, errorCode, message, List.of(), null);
    }

    protected AlertHubException(HttpStatus status, String errorCode, String message,
                                List<ErrorDetail> details, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.errorCode = errorCode;
        this.details = details == null ? List.of() : List.copyOf(details);
    }

    public HttpStatus status()          { return status; }
    public String errorCode()           { return errorCode; }
    public List<ErrorDetail> details()  { return details; }
}
```

```java
package com.alerthub.metric.domain.exception;

import com.alerthub.common.error.AlertHubException;
import org.springframework.http.HttpStatus;

public class MetricNotFoundException extends AlertHubException {
    public MetricNotFoundException(Long metricId) {
        super(HttpStatus.NOT_FOUND, "MTR-404-001", "Metric " + metricId + " was not found");
    }
}
```

### 5.4 Quality Assurance Standards

#### 5.4.1 Test Pyramid and Gates

| Layer | Tooling | Scope | Coverage gate |
|---|---|---|---|
| Unit — service layer | JUnit 5, Mockito, AssertJ | One class, all collaborators mocked | **≥ 85 % line, ≥ 80 % branch** on `**/service/**` |
| Unit — mapping/validation | JUnit 5 parameterised | Pure functions: mappers, normalisers, condition validator | ≥ 95 % |
| Slice — persistence | `@DataJpaTest` + Testcontainers MySQL | Repositories, constraints, cascades | — |
| Slice — web | `@WebMvcTest` + `@MockBean` | Controllers, validation, status mapping, security | — |
| Contract — Feign | WireMock | Outbound HTTP contracts | — |
| Integration — messaging | `@EmbeddedKafka` or Testcontainers Kafka | Producer → topic → consumer, DLQ, retry | — |
| End-to-end | docker-compose + REST Assured | Scan → schedule → evaluate → notify → log | Happy path + 3 failure paths |

The service layer is where the spec places its requirement ("Testing service layer"), and it
is the layer with the hard gate. Controllers and repositories are covered by slices without a
percentage gate, because chasing coverage there mostly produces tests of the framework.

#### 5.4.2 Mock Strategy by Dependency Type

| Dependency | Unit test | Integration test |
|---|---|---|
| Spring Data repository | Mockito mock | Testcontainers MySQL / MongoDB |
| Feign client | Mockito mock | WireMock with a recorded contract |
| `KafkaTemplate` | `MockProducer` | `@EmbeddedKafka` |
| Kafka consumer | Direct listener invocation | `@EmbeddedKafka` + `KafkaTestUtils` |
| `JavaMailSender` | Mockito mock | GreenMail |
| SMS gateway | Hand-rolled fake recording calls | WireMock |
| Filesystem | `FileSystemPort` in-memory fake | JUnit `@TempDir` |
| `Clock` | `Clock.fixed(...)` | `Clock.fixed(...)` |
| `PasswordEncoder` | **Real** `BCryptPasswordEncoder` | Real |

`Clock` is injected everywhere rather than calling `Instant.now()` inline. Every time-window
behaviour in this system — the 30-minute tick, the 12-hour metric window, the `since` day
range — is otherwise untestable without `Thread.sleep`, and tests that sleep are tests that
flake.

#### 5.4.3 Cross-Cutting Test Cases (every service)

| # | Case | Expectation |
|---|---|---|
| X1 | Unauthenticated request to a guarded endpoint | 401, `ApiErrorResponse` shape, no stack trace |
| X2 | Authenticated but missing the permission | 403 `SEC-403-001` |
| X3 | Malformed JSON body | 400, `errorCode` ends `-400-000` |
| X4 | Unknown path | 404 in the standard envelope, not a Whitelabel page |
| X5 | Unhandled runtime exception | 500 with a generic message; internal detail only in logs |
| X6 | `/v3/api-docs` | Returns valid OpenAPI 3.1; every `operationId` unique |
| X7 | Committed `api-docs.yaml` vs generated | Identical, or CI fails (drift detection) |
| X8 | `traceId` propagation | Present in the response envelope and in every emitted log document |
| X9 | Actuator `/actuator/health` | `UP` with the DB and Kafka sub-indicators |

#### 5.4.4 CI Pipeline Stages

```
1. compile            mvn -B clean compile
2. unit               mvn -B test                        # fails under the coverage gate
3. static analysis    SpotBugs + Checkstyle + OWASP dependency-check
4. slice + contract   mvn -B verify -Pslice
5. integration        mvn -B verify -Pintegration        # Testcontainers
6. openapi drift      diff target/api-docs.yaml docs/api-docs.yaml
7. image              docker build + Trivy scan (fail on HIGH/CRITICAL)
8. e2e                docker compose up + REST Assured suite
9. publish            docker push on green
```

---

## 6. Minikube & Kubernetes Deployment Blueprint

### 6.1 Dockerization

#### 6.1.1 Base Image Selection

| Stage | Image | Reason |
|---|---|---|
| Build | `maven:3.9-eclipse-temurin-21` | Full JDK + Maven; discarded after the build |
| Runtime | `eclipse-temurin:21-jre-alpine` | JRE only, ~180 MB, no compiler or build tooling in the shipped image |
| Hardened alternative | `gcr.io/distroless/java21-debian12:nonroot` | No shell at all; use where a compliance regime requires it |

The runtime image ships no JDK, no Maven, no shell utilities beyond BusyBox, and runs as a
non-root user. The single largest security win available at this layer is simply not shipping
the build toolchain.

#### 6.1.2 Multi-Stage Dockerfile (template for all 10 services)

```dockerfile
# syntax=docker/dockerfile:1.7
# ---------- Stage 1: dependency cache ----------
FROM maven:3.9-eclipse-temurin-21 AS deps
WORKDIR /build
COPY pom.xml .
# Resolve dependencies in their own layer so source edits do not invalidate the cache.
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline

# ---------- Stage 2: build ----------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY --from=deps /root/.m2 /root/.m2
COPY pom.xml .
COPY src ./src
RUN mvn -B -q clean package -DskipTests
# Explode the fat jar so Spring Boot layers land in separate Docker layers.
RUN java -Djarmode=layertools -jar target/*.jar extract --destination target/extracted

# ---------- Stage 3: runtime ----------
FROM eclipse-temurin:21-jre-alpine AS runtime

RUN addgroup -S alerthub && adduser -S alerthub -G alerthub \
 && apk add --no-cache curl tzdata

WORKDIR /app
ARG EXTRACTED=/build/target/extracted
COPY --from=build --chown=alerthub:alerthub ${EXTRACTED}/dependencies/          ./
COPY --from=build --chown=alerthub:alerthub ${EXTRACTED}/spring-boot-loader/    ./
COPY --from=build --chown=alerthub:alerthub ${EXTRACTED}/snapshot-dependencies/ ./
COPY --from=build --chown=alerthub:alerthub ${EXTRACTED}/application/           ./

USER alerthub
EXPOSE 8080

ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError \
                       -Djava.security.egd=file:/dev/./urandom"
ENV SPRING_PROFILES_ACTIVE=k8s

HEALTHCHECK --interval=30s --timeout=3s --start-period=45s --retries=3 \
  CMD curl -fsS http://localhost:8080/actuator/health/liveness || exit 1

ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
```

**Why layer extraction matters here.** A fat jar is one ~60 MB Docker layer that changes on
every commit. Extracted layers put third-party dependencies (which change monthly) below
application classes (which change hourly), so a routine code push transfers roughly 2 MB
instead of 60 MB — across ten services and a day of iteration, that is the difference between
a fast and a painful inner loop.

**`.dockerignore`**

```
target/
.git/
.idea/
*.iml
**/node_modules/
docs/
*.md
.env*
```

### 6.2 Kubernetes Manifests

Namespace and shared objects first, then the per-service template, then stateful backing
services.

#### 6.2.1 Namespace

```yaml
# k8s/00-namespace.yaml
apiVersion: v1
kind: Namespace
metadata:
  name: alerthub
  labels:
    app.kubernetes.io/part-of: alert-hub
```

#### 6.2.2 ConfigMap — non-secret configuration

```yaml
# k8s/01-configmap.yaml
apiVersion: v1
kind: ConfigMap
metadata:
  name: alerthub-config
  namespace: alerthub
data:
  SPRING_PROFILES_ACTIVE: "k8s"
  ALERTHUB_BUSINESS_TIMEZONE: "UTC"

  # --- Kafka ---
  KAFKA_BOOTSTRAP_SERVERS: "kafka.alerthub.svc.cluster.local:9092"
  KAFKA_TOPIC_JOBS: "alerthub.jobs"
  KAFKA_TOPIC_EMAIL: "alerthub.notifications.email"
  KAFKA_TOPIC_SMS: "alerthub.notifications.sms"
  KAFKA_TOPIC_LOGS: "alerthub.logs"

  # --- Datastores (host/port/db only; credentials live in the Secret) ---
  MYSQL_HOST: "mysql.alerthub.svc.cluster.local"
  MYSQL_PORT: "3306"
  MONGO_HOST: "mongodb.alerthub.svc.cluster.local"
  MONGO_PORT: "27017"
  MONGO_DATABASE: "alerthub_logs"

  # --- Service discovery for OpenFeign ---
  SERVICE_LOADER_URL:     "http://loader-service.alerthub.svc.cluster.local:8080"
  SERVICE_SECURITY_URL:   "http://security-service.alerthub.svc.cluster.local:8080"
  SERVICE_METRIC_URL:     "http://metric-service.alerthub.svc.cluster.local:8080"
  SERVICE_ACTION_URL:     "http://action-service.alerthub.svc.cluster.local:8080"
  SERVICE_USER_URL:       "http://user-service.alerthub.svc.cluster.local:8080"

  # --- Domain settings ---
  ALERTHUB_DATA_ROOT: "/data"
  ALERTHUB_SCAN_CRON: "0 0 * * * *"
  ALERTHUB_DISPATCH_CRON: "0 0,30 * * * *"
  ALERTHUB_JWT_ACCESS_TTL_SECONDS: "900"
  ALERTHUB_JWT_REFRESH_TTL_SECONDS: "28800"
```

#### 6.2.3 Secrets

Committed as a template only; real values are injected by `kubectl create secret` or an
external secrets operator. **Never** commit populated `data:` blocks.

```yaml
# k8s/02-secrets.template.yaml   (apply via kubectl create secret, not via this file)
apiVersion: v1
kind: Secret
metadata:
  name: alerthub-db-credentials
  namespace: alerthub
type: Opaque
stringData:
  MYSQL_USER: "REPLACE_ME"
  MYSQL_PASSWORD: "REPLACE_ME"
  MYSQL_ROOT_PASSWORD: "REPLACE_ME"
  MONGO_USER: "REPLACE_ME"
  MONGO_PASSWORD: "REPLACE_ME"
---
apiVersion: v1
kind: Secret
metadata:
  name: alerthub-jwt-keys
  namespace: alerthub
type: Opaque
stringData:
  JWT_PRIVATE_KEY_PEM: "REPLACE_ME"
  JWT_PUBLIC_KEY_PEM: "REPLACE_ME"
---
apiVersion: v1
kind: Secret
metadata:
  name: alerthub-notification-credentials
  namespace: alerthub
type: Opaque
stringData:
  SMTP_HOST: "REPLACE_ME"
  SMTP_PORT: "587"
  SMTP_USERNAME: "REPLACE_ME"
  SMTP_PASSWORD: "REPLACE_ME"
  SMS_PROVIDER_ACCOUNT_SID: "REPLACE_ME"
  SMS_PROVIDER_AUTH_TOKEN: "REPLACE_ME"
  SMS_PROVIDER_FROM_NUMBER: "REPLACE_ME"
```

Generation commands:

```bash
# RSA key pair for JWT signing
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out jwt-private.pem
openssl rsa -pubout -in jwt-private.pem -out jwt-public.pem

kubectl -n alerthub create secret generic alerthub-jwt-keys \
  --from-file=JWT_PRIVATE_KEY_PEM=jwt-private.pem \
  --from-file=JWT_PUBLIC_KEY_PEM=jwt-public.pem

kubectl -n alerthub create secret generic alerthub-db-credentials \
  --from-literal=MYSQL_USER=alerthub \
  --from-literal=MYSQL_PASSWORD="$(openssl rand -base64 24)" \
  --from-literal=MYSQL_ROOT_PASSWORD="$(openssl rand -base64 24)" \
  --from-literal=MONGO_USER=alerthub \
  --from-literal=MONGO_PASSWORD="$(openssl rand -base64 24)"
```

#### 6.2.4 Deployment + Service Template (stateless services)

This is the canonical template. Substitute `${SERVICE}` and `${PORT}` for each of the ten.

```yaml
# k8s/10-processor.yaml   (representative; identical shape for the other services)
apiVersion: apps/v1
kind: Deployment
metadata:
  name: processor-service
  namespace: alerthub
  labels:
    app: processor-service
    app.kubernetes.io/part-of: alert-hub
spec:
  replicas: 2
  revisionHistoryLimit: 3
  strategy:
    type: RollingUpdate
    rollingUpdate:
      maxSurge: 1
      maxUnavailable: 0
  selector:
    matchLabels:
      app: processor-service
  template:
    metadata:
      labels:
        app: processor-service
      annotations:
        prometheus.io/scrape: "true"
        prometheus.io/path: "/actuator/prometheus"
        prometheus.io/port: "8080"
    spec:
      securityContext:
        runAsNonRoot: true
        runAsUser: 1000
        fsGroup: 1000
      containers:
        - name: processor-service
          image: <dockerhub-username>/alerthub-processor:1.0.0
          imagePullPolicy: IfNotPresent
          ports:
            - name: http
              containerPort: 8080
          envFrom:
            - configMapRef:
                name: alerthub-config
            - secretRef:
                name: alerthub-db-credentials
          env:
            - name: POD_NAME
              valueFrom:
                fieldRef:
                  fieldPath: metadata.name
            - name: SPRING_APPLICATION_NAME
              value: processor-service
            - name: JWT_PUBLIC_KEY_PEM
              valueFrom:
                secretKeyRef:
                  name: alerthub-jwt-keys
                  key: JWT_PUBLIC_KEY_PEM
          resources:
            requests:
              cpu: "150m"
              memory: "384Mi"
            limits:
              cpu: "700m"
              memory: "768Mi"
          startupProbe:                     # tolerates slow JVM start; guards the other probes
            httpGet:
              path: /actuator/health/liveness
              port: http
            failureThreshold: 30
            periodSeconds: 5
          livenessProbe:
            httpGet:
              path: /actuator/health/liveness
              port: http
            periodSeconds: 15
            failureThreshold: 3
          readinessProbe:
            httpGet:
              path: /actuator/health/readiness
              port: http
            periodSeconds: 10
            failureThreshold: 3
          lifecycle:
            preStop:
              exec:
                command: ["sh", "-c", "sleep 10"]   # drain in-flight Kafka polls
          securityContext:
            allowPrivilegeEscalation: false
            readOnlyRootFilesystem: true
            capabilities:
              drop: ["ALL"]
          volumeMounts:
            - name: tmp
              mountPath: /tmp
      volumes:
        - name: tmp
          emptyDir: {}
      terminationGracePeriodSeconds: 45
---
apiVersion: v1
kind: Service
metadata:
  name: processor-service
  namespace: alerthub
  labels:
    app: processor-service
spec:
  type: ClusterIP
  selector:
    app: processor-service
  ports:
    - name: http
      port: 8080
      targetPort: http
```

**Probe design note.** `readinessProbe` maps to Spring's readiness group, which includes the
Kafka consumer and datasource indicators. A Processor pod that cannot reach Kafka is removed
from the Service endpoints instead of accepting dry-run requests it cannot serve —
and `startupProbe` prevents the liveness probe from killing a JVM that is merely still warming
up, which is the single most common cause of an endless `CrashLoopBackOff` on a first
Kubernetes deployment.

#### 6.2.5 Per-Service Deployment Parameters

| Service | Image | Replicas | CPU req/lim | Mem req/lim | Extra |
|---|---|---|---|---|---|
| loader-service | `alerthub-loader:1.0.0` | 1 | 150m / 600m | 384Mi / 768Mi | Mounts `/data` PVC read-only |
| security-service | `alerthub-security:1.0.0` | 2 | 100m / 500m | 256Mi / 512Mi | Mounts JWT private key |
| action-service | `alerthub-action:1.0.0` | 2 | 150m / 600m | 384Mi / 768Mi | Scheduler enabled on all replicas (idempotency key protects) |
| metric-service | `alerthub-metric:1.0.0` | 2 | 100m / 400m | 256Mi / 512Mi | — |
| processor-service | `alerthub-processor:1.0.0` | 2 | 150m / 700m | 384Mi / 768Mi | Scale with `alerthub.jobs` lag |
| sender-email-service | `alerthub-sender-email:1.0.0` | 2 | 100m / 400m | 256Mi / 512Mi | SMTP secret |
| sender-sms-service | `alerthub-sender-sms:1.0.0` | 2 | 100m / 400m | 256Mi / 512Mi | SMS secret |
| user-service | `alerthub-user:1.0.0` | 2 | 100m / 500m | 256Mi / 512Mi | — |
| evaluation-service | `alerthub-evaluation:1.0.0` | 1 | 100m / 600m | 256Mi / 640Mi | Read-heavy |
| logger-service | `alerthub-logger:1.0.0` | 2 | 100m / 500m | 320Mi / 640Mi | Mongo credentials |

Total requests: roughly **1.15 vCPU / 3 GiB**, which fits a `minikube start --cpus=4
--memory=8192` profile alongside MySQL, MongoDB, and Kafka.

#### 6.2.6 Data Volume for the Loader

```yaml
# k8s/03-loader-pvc.yaml
apiVersion: v1
kind: PersistentVolumeClaim
metadata:
  name: alerthub-data-pvc
  namespace: alerthub
spec:
  accessModes: ["ReadWriteOnce"]
  resources:
    requests:
      storage: 2Gi
  storageClassName: standard        # Minikube default provisioner
```

```yaml
# fragment for the loader Deployment
          volumeMounts:
            - name: provider-data
              mountPath: /data
              readOnly: true
      volumes:
        - name: provider-data
          persistentVolumeClaim:
            claimName: alerthub-data-pvc
```

Seeding the volume from the host:

```bash
minikube mount "$(pwd)/data:/mnt/alerthub-data" &
# or, without a live mount:
kubectl -n alerthub cp ./data/github  loader-service-<pod>:/data/github
kubectl -n alerthub cp ./data/jira    loader-service-<pod>:/data/jira
kubectl -n alerthub cp ./data/clickup loader-service-<pod>:/data/clickup
```

#### 6.2.7 Stateful Backing Services

```yaml
# k8s/05-mysql.yaml
apiVersion: apps/v1
kind: StatefulSet
metadata:
  name: mysql
  namespace: alerthub
spec:
  serviceName: mysql
  replicas: 1
  selector:
    matchLabels:
      app: mysql
  template:
    metadata:
      labels:
        app: mysql
    spec:
      containers:
        - name: mysql
          image: mysql:8.0
          args: ["--default-authentication-plugin=mysql_native_password"]
          ports:
            - containerPort: 3306
              name: mysql
          env:
            - name: MYSQL_ROOT_PASSWORD
              valueFrom:
                secretKeyRef:
                  name: alerthub-db-credentials
                  key: MYSQL_ROOT_PASSWORD
            - name: MYSQL_USER
              valueFrom:
                secretKeyRef:
                  name: alerthub-db-credentials
                  key: MYSQL_USER
            - name: MYSQL_PASSWORD
              valueFrom:
                secretKeyRef:
                  name: alerthub-db-credentials
                  key: MYSQL_PASSWORD
          volumeMounts:
            - name: data
              mountPath: /var/lib/mysql
            - name: init
              mountPath: /docker-entrypoint-initdb.d
          resources:
            requests: { cpu: "200m", memory: "512Mi" }
            limits:   { cpu: "1",    memory: "1Gi"  }
          readinessProbe:
            exec:
              command: ["sh", "-c", "mysqladmin ping -h 127.0.0.1 -u root -p$MYSQL_ROOT_PASSWORD"]
            initialDelaySeconds: 20
            periodSeconds: 10
      volumes:
        - name: init
          configMap:
            name: mysql-init-schemas
  volumeClaimTemplates:
    - metadata:
        name: data
      spec:
        accessModes: ["ReadWriteOnce"]
        resources:
          requests:
            storage: 5Gi
---
apiVersion: v1
kind: Service
metadata:
  name: mysql
  namespace: alerthub
spec:
  clusterIP: None            # headless: stable DNS for the StatefulSet pod
  selector:
    app: mysql
  ports:
    - port: 3306
      targetPort: 3306
```

```yaml
# k8s/04-mysql-init-configmap.yaml
apiVersion: v1
kind: ConfigMap
metadata:
  name: mysql-init-schemas
  namespace: alerthub
data:
  01-schemas.sql: |
    CREATE DATABASE IF NOT EXISTS alerthub_platform CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
    CREATE DATABASE IF NOT EXISTS alerthub_action   CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
    CREATE DATABASE IF NOT EXISTS alerthub_metric   CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
    CREATE DATABASE IF NOT EXISTS alerthub_user     CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
    GRANT ALL PRIVILEGES ON alerthub_platform.* TO 'alerthub'@'%';
    GRANT ALL PRIVILEGES ON alerthub_action.*   TO 'alerthub'@'%';
    GRANT ALL PRIVILEGES ON alerthub_metric.*   TO 'alerthub'@'%';
    GRANT ALL PRIVILEGES ON alerthub_user.*     TO 'alerthub'@'%';
    FLUSH PRIVILEGES;
```

Table DDL itself is **not** in this ConfigMap — each service owns its schema through Flyway
migrations that run at startup. The ConfigMap only creates empty databases and grants, so
schema ownership stays with the service that uses it (ADR-01).

MongoDB and Kafka follow the same StatefulSet pattern; for a Minikube-scale deployment the
Bitnami Helm charts are an acceptable substitute:

```bash
helm repo add bitnami https://charts.bitnami.com/bitnami
helm install kafka bitnami/kafka -n alerthub \
  --set listeners.client.protocol=PLAINTEXT \
  --set controller.replicaCount=1 \
  --set persistence.size=4Gi
helm install mongodb bitnami/mongodb -n alerthub \
  --set auth.rootPassword="$MONGO_ROOT_PW" \
  --set persistence.size=4Gi
```

#### 6.2.8 Kafka Topic Bootstrap Job

```yaml
# k8s/06-topics-job.yaml
apiVersion: batch/v1
kind: Job
metadata:
  name: kafka-topic-bootstrap
  namespace: alerthub
spec:
  backoffLimit: 4
  template:
    spec:
      restartPolicy: OnFailure
      containers:
        - name: create-topics
          image: bitnami/kafka:3.7
          command: ["/bin/bash", "-c"]
          args:
            - |
              set -euo pipefail
              BROKER="kafka.alerthub.svc.cluster.local:9092"
              create() {
                kafka-topics.sh --bootstrap-server "$BROKER" --create --if-not-exists \
                  --topic "$1" --partitions "$2" --replication-factor 1 \
                  --config retention.ms="$3"
              }
              create alerthub.jobs                    6 604800000
              create alerthub.notifications.email     3 604800000
              create alerthub.notifications.sms       3 604800000
              create alerthub.logs                    3 2592000000
              create alerthub.jobs.DLT                1 2592000000
              create alerthub.notifications.email.DLT 1 2592000000
              create alerthub.notifications.sms.DLT   1 2592000000
              kafka-topics.sh --bootstrap-server "$BROKER" --list
```

#### 6.2.9 Ingress

```yaml
# k8s/20-ingress.yaml
apiVersion: networking.k8s.io/v1
kind: Ingress
metadata:
  name: alerthub-ingress
  namespace: alerthub
  annotations:
    nginx.ingress.kubernetes.io/rewrite-target: /$1
    nginx.ingress.kubernetes.io/use-regex: "true"
    nginx.ingress.kubernetes.io/proxy-body-size: "8m"
    nginx.ingress.kubernetes.io/proxy-read-timeout: "60"
spec:
  ingressClassName: nginx
  rules:
    - host: alerthub.local
      http:
        paths:
          - path: /api/v1/auth/(.*)
            pathType: ImplementationSpecific
            backend: { service: { name: security-service,     port: { number: 8080 } } }
          - path: /api/v1/users/(.*)
            pathType: ImplementationSpecific
            backend: { service: { name: user-service,         port: { number: 8080 } } }
          - path: /api/v1/actions/(.*)
            pathType: ImplementationSpecific
            backend: { service: { name: action-service,       port: { number: 8080 } } }
          - path: /api/v1/metrics/(.*)
            pathType: ImplementationSpecific
            backend: { service: { name: metric-service,       port: { number: 8080 } } }
          - path: /api/v1/loader/(.*)
            pathType: ImplementationSpecific
            backend: { service: { name: loader-service,       port: { number: 8080 } } }
          - path: /api/v1/processor/(.*)
            pathType: ImplementationSpecific
            backend: { service: { name: processor-service,    port: { number: 8080 } } }
          - path: /api/v1/senders/email/(.*)
            pathType: ImplementationSpecific
            backend: { service: { name: sender-email-service, port: { number: 8080 } } }
          - path: /api/v1/senders/sms/(.*)
            pathType: ImplementationSpecific
            backend: { service: { name: sender-sms-service,   port: { number: 8080 } } }
          - path: /evaluation/(.*)
            pathType: ImplementationSpecific
            backend: { service: { name: evaluation-service,   port: { number: 8080 } } }
          - path: /api/v1/logs/(.*)
            pathType: ImplementationSpecific
            backend: { service: { name: logger-service,       port: { number: 8080 } } }
```

**Local port map (NodePort fallback when ingress is unavailable)**

| Service | Internal | NodePort | Local URL after `minikube service` |
|---|---|---|---|
| loader-service | 8080 | 30081 | `http://<minikube-ip>:30081/swagger-ui.html` |
| security-service | 8080 | 30082 | `http://<minikube-ip>:30082/swagger-ui.html` |
| action-service | 8080 | 30083 | … |
| metric-service | 8080 | 30084 | … |
| processor-service | 8080 | 30085 | … |
| sender-email-service | 8080 | 30086 | … |
| sender-sms-service | 8080 | 30087 | … |
| user-service | 8080 | 30088 | … |
| evaluation-service | 8080 | 30089 | … |
| logger-service | 8080 | 30090 | … |

#### 6.2.10 Autoscaling (optional, requires metrics-server)

```yaml
# k8s/30-hpa-processor.yaml
apiVersion: autoscaling/v2
kind: HorizontalPodAutoscaler
metadata:
  name: processor-hpa
  namespace: alerthub
spec:
  scaleTargetRef:
    apiVersion: apps/v1
    kind: Deployment
    name: processor-service
  minReplicas: 2
  maxReplicas: 6            # never exceed the partition count of alerthub.jobs
  metrics:
    - type: Resource
      resource:
        name: cpu
        target:
          type: Utilization
          averageUtilization: 70
```

Replica count above the topic's partition count buys nothing — the extra consumers in a group
sit idle with no partition assignment. `maxReplicas` is therefore pinned to 6, matching
`alerthub.jobs`.

### 6.3 Step-by-Step CLI Execution Guide

#### Phase 0 — Prerequisites

```bash
docker --version            # >= 24
minikube version            # >= 1.33
kubectl version --client    # >= 1.29
helm version                # >= 3.14  (optional, for Kafka/Mongo charts)
java -version               # 21
mvn -version                # 3.9
```

#### Phase 1 — Build every image

```bash
export DOCKERHUB_USER="your-dockerhub-username"
export TAG="1.0.0"

SERVICES="loader security action metric processor sender-email sender-sms user evaluation logger"

for svc in $SERVICES; do
  echo "==> Building alerthub-$svc"
  docker build -t "alerthub-$svc:$TAG" "./services/$svc"
done

docker images | grep alerthub
```

#### Phase 2 — Tag and push to Docker Hub

```bash
docker login

for svc in $SERVICES; do
  docker tag  "alerthub-$svc:$TAG" "$DOCKERHUB_USER/alerthub-$svc:$TAG"
  docker tag  "alerthub-$svc:$TAG" "$DOCKERHUB_USER/alerthub-$svc:latest"
  docker push "$DOCKERHUB_USER/alerthub-$svc:$TAG"
  docker push "$DOCKERHUB_USER/alerthub-$svc:latest"
done
```

> **Faster local loop.** Skip Docker Hub entirely during development:
> `eval $(minikube docker-env)` before Phase 1 builds the images straight into Minikube's
> daemon. Set `imagePullPolicy: Never` in the Deployments when you do.

#### Phase 3 — Start Minikube

```bash
minikube start \
  --cpus=4 \
  --memory=8192 \
  --disk-size=30g \
  --kubernetes-version=v1.29.4 \
  --driver=docker

minikube addons enable ingress
minikube addons enable metrics-server

kubectl config use-context minikube
kubectl get nodes
```

#### Phase 4 — Namespace, config, and secrets

```bash
kubectl apply -f k8s/00-namespace.yaml
kubectl apply -f k8s/01-configmap.yaml
kubectl apply -f k8s/04-mysql-init-configmap.yaml

# Secrets are created imperatively — see §6.2.3 for the generation commands.
kubectl -n alerthub create secret generic alerthub-db-credentials --from-literal=... 
kubectl -n alerthub create secret generic alerthub-jwt-keys --from-file=...
kubectl -n alerthub create secret generic alerthub-notification-credentials --from-literal=...

kubectl -n alerthub get secrets
```

#### Phase 5 — Backing services

```bash
kubectl apply -f k8s/03-loader-pvc.yaml
kubectl apply -f k8s/05-mysql.yaml
kubectl apply -f k8s/07-mongodb.yaml
kubectl apply -f k8s/08-kafka.yaml

kubectl -n alerthub rollout status statefulset/mysql   --timeout=300s
kubectl -n alerthub rollout status statefulset/mongodb --timeout=300s
kubectl -n alerthub rollout status statefulset/kafka   --timeout=300s

kubectl apply -f k8s/06-topics-job.yaml
kubectl -n alerthub wait --for=condition=complete job/kafka-topic-bootstrap --timeout=180s
kubectl -n alerthub logs job/kafka-topic-bootstrap
```

#### Phase 6 — Deploy the microservices

```bash
# Substitute your Docker Hub user into the manifests, then apply in dependency order.
sed -i.bak "s|<dockerhub-username>|$DOCKERHUB_USER|g" k8s/1*.yaml

kubectl apply -f k8s/10-user.yaml
kubectl apply -f k8s/11-security.yaml
kubectl apply -f k8s/12-loader.yaml
kubectl apply -f k8s/13-metric.yaml
kubectl apply -f k8s/14-action.yaml
kubectl apply -f k8s/15-processor.yaml
kubectl apply -f k8s/16-sender-email.yaml
kubectl apply -f k8s/17-sender-sms.yaml
kubectl apply -f k8s/18-evaluation.yaml
kubectl apply -f k8s/19-logger.yaml

for d in user security loader metric action processor sender-email sender-sms evaluation logger; do
  kubectl -n alerthub rollout status "deployment/$d-service" --timeout=180s
done
```

#### Phase 7 — Expose

```bash
kubectl apply -f k8s/20-ingress.yaml

# Route alerthub.local to the cluster
echo "$(minikube ip)  alerthub.local" | sudo tee -a /etc/hosts

kubectl -n alerthub get ingress
curl -s http://alerthub.local/api/v1/auth/../actuator/health | jq .
```

#### Phase 8 — Verify

```bash
kubectl -n alerthub get pods -o wide
kubectl -n alerthub get svc
kubectl -n alerthub get endpoints

# Health of every service
for p in 30081 30082 30083 30084 30085 30086 30087 30088 30089 30090; do
  echo "--- $p"
  curl -s "http://$(minikube ip):$p/actuator/health" | jq -c '.status'
done

kubectl -n alerthub logs -l app=processor-service --tail=50
kubectl -n alerthub describe pod -l app=loader-service
```

#### Phase 9 — Access a specific service

```bash
minikube service loader-service -n alerthub --url
minikube service metric-service -n alerthub          # opens Swagger UI in a browser
kubectl -n alerthub port-forward svc/mysql 3306:3306 # local MySQL client access
```

#### Phase 10 — End-to-end smoke test

```bash
BASE="http://alerthub.local"

# 1. Authenticate
TOKEN=$(curl -s -X POST "$BASE/api/v1/auth/login" \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin1234"}' | jq -r '.accessToken')

# 2. Trigger a manual scan
curl -s -X POST "$BASE/api/v1/loader/scan" -H "Authorization: Bearer $TOKEN" | jq .

# 3. Confirm ingestion
curl -s "$BASE/api/v1/loader/scans/watermark" -H "Authorization: Bearer $TOKEN" | jq .

# 4. Create a metric
curl -s -X POST "$BASE/api/v1/metrics" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"name":"bug_10_12","label":"bug","threshold":10,"timeFrameHours":12}' | jq .

# 5. Create an action referencing it
curl -s -X POST "$BASE/api/v1/actions" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"name":"fix bugs","condition":[[1]],"to":"ameen@gmail.com","actionType":"EMAIL",
       "runOnTime":"15:30","runOnDay":"ALL","message":"Need to fix","isEnabled":true}' | jq .

# 6. Manually trigger it (bypasses the schedule and the conditions)
curl -s -X POST "$BASE/api/v1/actions/1/trigger" -H "Authorization: Bearer $TOKEN" | jq .

# 7. Run an evaluation (also emails the caller)
curl -s "$BASE/evaluation/developer/1001/labelaggregate?since=7" \
  -H "Authorization: Bearer $TOKEN" | jq .

# 8. Confirm the whole chain in the centralised log
TRACE=$(curl -s "$BASE/api/v1/logs?serviceName=processor&size=1" \
  -H "Authorization: Bearer $TOKEN" | jq -r '.content[0].traceId')
curl -s "$BASE/api/v1/logs/trace/$TRACE" -H "Authorization: Bearer $TOKEN" | jq .
```

#### Phase 11 — Teardown

```bash
kubectl delete namespace alerthub
minikube stop
minikube delete            # destroys the cluster and all PVs
```

### 6.4 Troubleshooting Reference

| Symptom | Likely cause | Command |
|---|---|---|
| `ImagePullBackOff` | Image not pushed, or `imagePullPolicy: Never` without `minikube docker-env` | `kubectl -n alerthub describe pod <pod>` |
| `CrashLoopBackOff` on startup | Liveness probe firing before the JVM is warm | Confirm `startupProbe` exists; `kubectl logs <pod> --previous` |
| Service reachable but 503 | Readiness probe failing on the DB or Kafka indicator | `curl <pod>:8080/actuator/health/readiness` |
| Consumer lag climbing | Too few replicas, or all replicas assigned to one partition | `kafka-consumer-groups.sh --describe --group alerthub-processor` |
| Loader finds no files | PVC empty or mounted at the wrong path | `kubectl -n alerthub exec <loader-pod> -- ls -R /data` |
| No logs in Mongo | Kafka appender misconfigured, or `alerthub.logs` topic missing | `kubectl logs job/kafka-topic-bootstrap` |
| Ingress 404 | `/etc/hosts` entry missing, or the regex path did not match | `kubectl -n alerthub describe ingress alerthub-ingress` |
| Pods `Pending` | Minikube out of CPU or memory | `kubectl -n alerthub describe pod <pod>` → Events; restart with more resources |

---

## Appendix A — Kafka Topic Catalogue

| Topic | Producer | Consumer group | Partitions | Key | Retention | Payload |
|---|---|---|---|---|---|---|
| `alerthub.jobs` | Action (scheduler + manual trigger) | `alerthub-processor` | 6 | `actionId` | 7 d | `JobMessage` |
| `alerthub.notifications.email` | Processor, Evaluation | `alerthub-sender-email` | 3 | `actionId` | 7 d | `NotificationMessage` |
| `alerthub.notifications.sms` | Processor | `alerthub-sender-sms` | 3 | `actionId` | 7 d | `NotificationMessage` |
| `alerthub.logs` | All services (Logback appender) | `alerthub-logger` | 3 | `serviceName` | 30 d | `LogEvent` |
| `alerthub.jobs.DLT` | Processor error handler | manual / ops | 1 | `actionId` | 30 d | `JobMessage` + failure headers |
| `alerthub.notifications.email.DLT` | Sender Email error handler | manual / ops | 1 | `actionId` | 30 d | `NotificationMessage` + headers |
| `alerthub.notifications.sms.DLT` | Sender SMS error handler | manual / ops | 1 | `actionId` | 30 d | `NotificationMessage` + headers |

**Standard headers on every record:** `X-Trace-Id`, `X-Message-Id`, `X-Source-Service`,
`X-Schema-Version`. DLT records add `kafka_dlt-exception-fqcn`,
`kafka_dlt-exception-message`, `kafka_dlt-original-topic`, `kafka_dlt-original-offset`.

---

## Appendix B — Environment Variable Contract

| Variable | Services | Source | Default |
|---|---|---|---|
| `SPRING_PROFILES_ACTIVE` | all | ConfigMap | `k8s` |
| `SPRING_APPLICATION_NAME` | all | Deployment env | — |
| `POD_NAME` | all | Downward API | `local` |
| `ALERTHUB_BUSINESS_TIMEZONE` | action, loader | ConfigMap | `UTC` |
| `KAFKA_BOOTSTRAP_SERVERS` | all | ConfigMap | — |
| `KAFKA_TOPIC_JOBS` | action, processor | ConfigMap | `alerthub.jobs` |
| `KAFKA_TOPIC_EMAIL` | processor, evaluation, sender-email | ConfigMap | `alerthub.notifications.email` |
| `KAFKA_TOPIC_SMS` | processor, sender-sms | ConfigMap | `alerthub.notifications.sms` |
| `KAFKA_TOPIC_LOGS` | all | ConfigMap | `alerthub.logs` |
| `MYSQL_HOST` / `MYSQL_PORT` | loader, action, metric, user | ConfigMap | — |
| `MYSQL_USER` / `MYSQL_PASSWORD` | loader, action, metric, user | Secret | — |
| `MONGO_HOST` / `MONGO_PORT` / `MONGO_DATABASE` | logger | ConfigMap | — |
| `MONGO_USER` / `MONGO_PASSWORD` | logger | Secret | — |
| `JWT_PRIVATE_KEY_PEM` | security | Secret | — |
| `JWT_PUBLIC_KEY_PEM` | all | Secret | — |
| `ALERTHUB_JWT_ACCESS_TTL_SECONDS` | security | ConfigMap | `900` |
| `ALERTHUB_JWT_REFRESH_TTL_SECONDS` | security | ConfigMap | `28800` |
| `ALERTHUB_DATA_ROOT` | loader | ConfigMap | `/data` |
| `ALERTHUB_SCAN_CRON` | loader | ConfigMap | `0 0 * * * *` |
| `ALERTHUB_DISPATCH_CRON` | action | ConfigMap | `0 0,30 * * * *` |
| `SMTP_HOST` / `SMTP_PORT` / `SMTP_USERNAME` / `SMTP_PASSWORD` | sender-email | Secret | — |
| `SMS_PROVIDER_ACCOUNT_SID` / `_AUTH_TOKEN` / `_FROM_NUMBER` | sender-sms | Secret | — |
| `SERVICE_*_URL` | callers | ConfigMap | — |

---

## Appendix C — Error Code Catalogue

Format: `{SERVICE}-{HTTP_STATUS}-{SEQUENCE}`. Codes are **append-only**; a code, once
published, never changes meaning.

| Prefix | Service | Codes defined in |
|---|---|---|
| `LDR` | Loader | §2.1.4 |
| `SEC` | Security | §2.2.4, §3.3.5 |
| `ACT` | Action | §2.3.4 |
| `MTR` | Metric | §2.4.4 |
| `PRC` | Processor | §2.5.5 |
| `EML` | Sender Email | §2.6.4 |
| `SMS` | Sender SMS | §2.7.4 |
| `USR` | User | §2.8.4 |
| `EVL` | Evaluation | §2.9.4 |
| `LOG` | Logger | §2.10.4 |
| `GEN` | Shared / unclassified | §5.3 |

Reserved sequence `000` in every service means "framework-level failure of this status class"
(`-400-000` = bean validation, `-500-000` = unhandled exception).

---

## Appendix D — Provider Fixture Generator (Python)

Generates realistic `/data` fixtures for local development, integration tests, and the
Minikube smoke test. It deliberately emits the two upstream key misspellings
(`devloper_id`, `currant_sprint`) and injects nulls, empty strings, and non-numeric point
values so that normalisation rules N1–N10 are actually exercised.

```python
#!/usr/bin/env python3
"""Generate Alert Hub provider fixture files.

Usage:
    python generate_fixtures.py --root ./data --hours 6 --records 120
    python generate_fixtures.py --root ./data --hours 1 --records 20 --seed 42 --clean

Produces:
    <root>/github/github_YYYY_MM_DDTHH_MM_SS.json
    <root>/jira/jira_YYYY_MM_DDTHH_MM_SS.json
    <root>/clickup/clickup_YYYY_MM_DDTHH_MM_SS.json
"""

from __future__ import annotations

import argparse
import json
import random
import shutil
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Callable, Dict, List

LABELS: List[str] = [
    "bug",
    "documentation",
    "duplicate",
    "enhancement",
    "good_first_issue",
    "help_wanted",
    "invalid",
    "question",
    "wontfix",
]

ENVIRONMENTS: List[str] = ["dev", "staging", "prod", "qa"]
PROJECTS: List[str] = ["alert-hub", "billing-core", "mobile-app", "data-platform"]
MANAGER_IDS: List[str] = ["1001", "1002", "1003"]
DEVELOPER_IDS: List[str] = [str(uid) for uid in range(2001, 2013)]
SPRINTS: List[str] = ["sprint-41", "sprint-42", "sprint-43"]

# Values that must normalise to NULL (strings) or 0 (numerics) per rules N1-N4.
DIRTY_STRINGS: List[Any] = [None, "", "   ", "null", "N/A", "-"]
DIRTY_NUMERICS: List[Any] = [None, "", "null", "abc", "  "]

FILENAME_FORMAT = "%Y_%m_%dT%H_%M_%S"


def maybe_dirty(value: Any, dirt_rate: float, pool: List[Any], rng: random.Random) -> Any:
    """Return a dirty sentinel with probability ``dirt_rate``, else the clean value."""
    return rng.choice(pool) if rng.random() < dirt_rate else value


def github_record(rng: random.Random, dirt_rate: float) -> Dict[str, Any]:
    return {
        "manager_id": maybe_dirty(rng.choice(MANAGER_IDS), dirt_rate, DIRTY_STRINGS, rng),
        "projects": maybe_dirty(rng.choice(PROJECTS), dirt_rate, DIRTY_STRINGS, rng),
        "assignee": maybe_dirty(f"user_{rng.randint(1, 40)}", dirt_rate, DIRTY_STRINGS, rng),
        "label": rng.choice(LABELS),
        # Intentional upstream misspelling — do not "fix" this key.
        "devloper_id": maybe_dirty(rng.choice(DEVELOPER_IDS), dirt_rate, DIRTY_STRINGS, rng),
        "issue": f"GH-{rng.randint(1000, 9999)}",
        "environment": maybe_dirty(rng.choice(ENVIRONMENTS), dirt_rate, DIRTY_STRINGS, rng),
        "user_story": maybe_dirty(
            f"As a user I want feature {rng.randint(1, 99)}", dirt_rate, DIRTY_STRINGS, rng
        ),
        "point": maybe_dirty(rng.choice([1, 2, 3, 5, 8]), dirt_rate, DIRTY_NUMERICS, rng),
        "sprint": maybe_dirty(rng.choice(SPRINTS), dirt_rate, DIRTY_STRINGS, rng),
    }


def jira_record(rng: random.Random, dirt_rate: float) -> Dict[str, Any]:
    return {
        "manager_id": maybe_dirty(rng.choice(MANAGER_IDS), dirt_rate, DIRTY_STRINGS, rng),
        "projects": maybe_dirty(rng.choice(PROJECTS), dirt_rate, DIRTY_STRINGS, rng),
        "assignee": maybe_dirty(f"user_{rng.randint(1, 40)}", dirt_rate, DIRTY_STRINGS, rng),
        "label": rng.choice(LABELS),
        "employeeID": maybe_dirty(rng.choice(DEVELOPER_IDS), dirt_rate, DIRTY_STRINGS, rng),
        "issue": f"JIRA-{rng.randint(1000, 9999)}",
        "env": maybe_dirty(rng.choice(ENVIRONMENTS), dirt_rate, DIRTY_STRINGS, rng),
        "user_story": maybe_dirty(
            f"As a manager I want report {rng.randint(1, 99)}", dirt_rate, DIRTY_STRINGS, rng
        ),
        "point": maybe_dirty(rng.choice([1, 2, 3, 5, 8, 13]), dirt_rate, DIRTY_NUMERICS, rng),
        "sprint": maybe_dirty(rng.choice(SPRINTS), dirt_rate, DIRTY_STRINGS, rng),
    }


def clickup_record(rng: random.Random, dirt_rate: float) -> Dict[str, Any]:
    return {
        "owner_id": maybe_dirty(rng.choice(MANAGER_IDS), dirt_rate, DIRTY_STRINGS, rng),
        "project": maybe_dirty(rng.choice(PROJECTS), dirt_rate, DIRTY_STRINGS, rng),
        "tag": maybe_dirty(f"tag_{rng.randint(1, 20)}", dirt_rate, DIRTY_STRINGS, rng),
        "label": rng.choice(LABELS),
        "worker_id": maybe_dirty(rng.choice(DEVELOPER_IDS), dirt_rate, DIRTY_STRINGS, rng),
        "task": f"CU-{rng.randint(1000, 9999)}",
        "pr_env": maybe_dirty(rng.choice(ENVIRONMENTS), dirt_rate, DIRTY_STRINGS, rng),
        "user_story": maybe_dirty(
            f"As a developer I want tooling {rng.randint(1, 99)}", dirt_rate, DIRTY_STRINGS, rng
        ),
        "day": maybe_dirty(rng.choice([0.5, 1, 2, 3]), dirt_rate, DIRTY_NUMERICS, rng),
        # Intentional upstream misspelling — do not "fix" this key.
        "currant_sprint": maybe_dirty(rng.choice(SPRINTS), dirt_rate, DIRTY_STRINGS, rng),
    }


GENERATORS: Dict[str, Callable[[random.Random, float], Dict[str, Any]]] = {
    "github": github_record,
    "jira": jira_record,
    "clickup": clickup_record,
}


def write_file(
    root: Path,
    provider: str,
    stamp: datetime,
    record_count: int,
    dirt_rate: float,
    rng: random.Random,
) -> Path:
    directory = root / provider
    directory.mkdir(parents=True, exist_ok=True)

    filename = f"{provider}_{stamp.strftime(FILENAME_FORMAT)}.json"
    path = directory / filename

    generator = GENERATORS[provider]
    payload = [generator(rng, dirt_rate) for _ in range(record_count)]

    with path.open("w", encoding="utf-8") as handle:
        json.dump(payload, handle, indent=2, ensure_ascii=False)

    return path


def parse_args(argv: List[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Generate Alert Hub provider fixtures.")
    parser.add_argument("--root", type=Path, default=Path("./data"),
                        help="Data directory root (default: ./data)")
    parser.add_argument("--hours", type=int, default=6,
                        help="Number of hourly files per provider (default: 6)")
    parser.add_argument("--records", type=int, default=100,
                        help="Records per file (default: 100)")
    parser.add_argument("--dirt-rate", type=float, default=0.12,
                        help="Fraction of fields emitted as null/empty/invalid (default: 0.12)")
    parser.add_argument("--seed", type=int, default=None,
                        help="RNG seed for reproducible fixtures")
    parser.add_argument("--clean", action="store_true",
                        help="Delete the provider directories before generating")
    return parser.parse_args(argv)


def main(argv: List[str]) -> int:
    args = parse_args(argv)

    if not 0.0 <= args.dirt_rate <= 1.0:
        print("error: --dirt-rate must be between 0.0 and 1.0", file=sys.stderr)
        return 2
    if args.hours < 1 or args.records < 1:
        print("error: --hours and --records must be >= 1", file=sys.stderr)
        return 2

    rng = random.Random(args.seed)
    root: Path = args.root

    if args.clean:
        for provider in GENERATORS:
            shutil.rmtree(root / provider, ignore_errors=True)

    # Files are stamped on exact hour boundaries, oldest first, ending at the last full hour.
    now = datetime.now(timezone.utc).replace(minute=0, second=0, microsecond=0)
    written: List[Path] = []

    for offset in range(args.hours - 1, -1, -1):
        stamp = now - timedelta(hours=offset)
        for provider in GENERATORS:
            written.append(
                write_file(root, provider, stamp, args.records, args.dirt_rate, rng)
            )

    for path in written:
        print(f"wrote {path}")
    print(f"\n{len(written)} files, {len(written) * args.records} records total")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
```

---

## Appendix E — Open Questions & Resolved Ambiguities

The source specification contains a small number of internal contradictions. Each is resolved
below with a decision the implementation follows; anything marked **OPEN** needs a product
answer before the affected story is closed.

| # | Ambiguity in the source | Resolution |
|---|---|---|
| E1 | Metric `id` described as both "UUID" and "automatically generated and incremented" | `BIGINT AUTO_INCREMENT` is the PK (condition matrices store integers), plus a `public_id CHAR(36)` UUID column. ADR-05. |
| E2 | Action fields listed as `owner_id` in prose but `user_id` in the example table | Column is `user_id`; it holds the id of the creating manager. |
| E3 | `run_on_time` range given as "00:00 to 24:00" | `24:00` is not a valid `TIME` of day. Accepted range is `00:00`–`23:30` inclusive, half-hour steps. A client sending `24:00` receives `ACT-400-001`. **Confirm with product.** |
| E4 | Condition example text says "Group 2 ([3]): Metric 2 alone must be satisfied" | Typo in the source; group `[3]` refers to metric **3**. The engine follows the IDs, not the prose. |
| E5 | Security service described as managing users *and* permissions, while the diagram gives User the database | Split per ADR-03: User owns the data, Security owns the decisions. |
| E6 | "Notifications Queue" and "Jobs Queue" drawn as queue components distinct from Kafka | Both implemented as Kafka topics. ADR-02. |
| E7 | Metric example row 1 uses label `helpWanted`; the enum defines `help_wanted` | Canonical enum value is `help_wanted`; normalisation rule N6 accepts camelCase input and converts it. |
| E8 | Metric condition scope — spec's worked example says "in a project" but the metric table has no project column | Counting is **global across projects** by default. An optional `project` filter is available on the count API but is not referenced by metrics. **OPEN: should metrics be project-scoped?** |
| E9 | `platformInformation` has no natural key; re-scanning could duplicate rows | Resolved with `uk_platform_dedup (source_file, row_hash)`. |
| E10 | Manual trigger "bypasses all predefined conditions" — unclear whether it also bypasses `is_enabled` / `is_deleted` | Conditions are bypassed; the two flags are not. A deleted action cannot be triggered (`ACT-410-001`). |
| E11 | Evaluation results are sent to "the notifications queue" — recipient unspecified | Sent to the authenticated caller's email address (§4.1.4). |
| E12 | Evaluation endpoint paths use `mostlabel` / `labelaggregate` but `task-amount` is hyphenated | Spec paths are canonical; hyphenated aliases registered as 308 redirects. |
| E13 | `since={day}` unit not stated as inclusive or exclusive | Inclusive at both ends; `since=7` means `[now-7d, now]`. |
| E14 | Sample admin credentials `admin/admin1234` appear in the spec | Seeded only in `local` and `dev` profiles; forced rotation elsewhere (§2.8.2). |
| E15 | Logger is exempt from testing, exception handling, and Swagger | Exemption accepted, but the minimum suite in §2.10.5 is still required — a silent log sink is an operational hazard. |
| E16 | Retention policy for `platformInformation` unspecified | **OPEN.** Metric windows never exceed 24 h and evaluation windows are bounded at 365 d, so a 400-day partition-drop policy is proposed. |

---

*End of document — `ALH-ARCH-001`.*

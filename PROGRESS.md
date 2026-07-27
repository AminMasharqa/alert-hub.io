# PROGRESS.md — Alert Hub Live Status

> **Update this file at the end of every session.** Check off completed items, add new ones as you discover them.
> Companion docs: `ROADMAP.md` (plan), `HANDOFF.md` (session context), `AGENT_RULES.md` (rules).

**Current phase:** `Phase 0 — Bootstrap` (complete except for manual branch protection + live compose boot verification)
**Current tag on `main`:** `v0.0.0` (Phase 0 milestone)
**Last updated:** 2026-07-27 (session 2b — Phase 0 wrap-up)

---

## Regressions found & fixed
_(Log any bug in a previous phase you had to go back and fix. Format: `YYYY-MM-DD — Phase X — <one line> — commit <sha>`.)_

_None yet._

---

## Decisions log
_(Deviations from `ARCHITECTURE.md` or `ROADMAP.md`. Any new ADR belongs here plus in `ARCHITECTURE.md` §1.5.)_

- **2026-07-27** — Project coordinates fixed:
  - GitHub: `AminMasharqa/alert-hub.io` (remote `https://github.com/AminMasharqa/alert-hub.io.git`)
  - Docker Hub namespace: `aminmasharqa` (image names `aminmasharqa/alerthub-<service>:<tag>`)
  - Recorded in `HANDOFF.md` under "Project coordinates".

---

## Phase 0 — Bootstrap ✅ (essentially complete)
_See `docs/phases/phase-00-bootstrap.md`._

- [x] `git init`, `main` branch created, initial `.gitignore` + `LICENSE` + `README.md` (commit `226ac44`)
- [x] Remote created on GitHub, `main` pushed (`origin/main` tracking)
- [x] `CODEOWNERS`, `CONTRIBUTING.md`, `.editorconfig`
- [x] `.gitattributes` — LF line endings enforced at git layer (PR `chore/gitattributes-line-endings`, commit `d67679d`)
- [x] PR template + issue templates (`.github/PULL_REQUEST_TEMPLATE.md`, `.github/ISSUE_TEMPLATE/*`) — PR #3 `feat/phase-00-github-templates`
- [x] pre-commit config (`detect-secrets`, whitespace, Conventional Commits, hadolint, yamllint) — PR #3
- [x] Parent Maven POM (`pom.xml`) with modules + BOMs (Spring Boot 3.3.4, Spring Cloud 2023.0.3) — PR #2 `feat/phase-00-maven-scaffolding`
- [x] `common` module: `ApiErrorResponse`, `AlertHubException`, `GlobalExceptionHandler`, `OpenApiConfig`, `JwtAuthenticationFilter`, `JwtVerifier`, `RsaJwtVerifier`, `KafkaLogAppender`, `logback-spring.xml` — PR #2
- [x] `services/` skeleton with 10 stub POMs — PR #2
- [x] `docker-compose.dev.yml` for local infra (MySQL, MongoDB, Kafka KRaft, MailHog, Redis) + `dev/mysql-init/`, `dev/mongo-init/` — PR #1 `feat/phase-00-dev-infra`
- [x] GitHub Actions workflows (`ci.yml`) covering stages 1–7 (compile, unit+JaCoCo, static, slice, integration, openapi drift, lint) — PR #4 `feat/phase-00-ci`
- [x] `.yamllint.yml` — YAML lint config (hotfix PR #6 `fix/ci-yamllint-config`)
- [x] `docs/api-docs/` folder created for committed OpenAPI YAMLs — PR #2
- [x] All 6 Phase 0 PRs merged to `main` (PRs #1–#6)
- [x] Tag `v0.0.0` created and pushed
- [ ] **Branch protection on `main`** — **manual, via GitHub UI** — see HANDOFF "Open user actions"
- [ ] **Live `docker compose up` verification** — pending (Docker Desktop was not running during session 2b) — see HANDOFF

**Verified across session 2 + 2b:**
- `mvn -B compile` — BUILD SUCCESS across all 12 modules (parent + common + 10 stubs).
- `python -m yamllint -c .yamllint.yml .` — exit 0.
- `docker compose -f docker-compose.dev.yml config -q` — valid syntax.
- CI on `main` green after PR #6 landed the yamllint hotfix.

**Not yet verified (deferred to Phase 1 kickoff):**
- Live boot of the compose stack (needs Docker Desktop running on the host).
  Command: `docker compose -f docker-compose.dev.yml up -d && docker compose -f docker-compose.dev.yml ps`

Exit gate reached: parent build green + CI green + tag cut. Remaining manual items do not block Phase 1 code work but should be closed before merging Phase 1 PRs.

---

## Phase 1 — User + Security
_See `docs/phases/phase-01-user-security.md`._

- [ ] `alerthub_user` schema Flyway V1 (users, role, user_role, seeded roles)
- [ ] User Service entities, repository, service, controller
- [ ] `POST /users/internal/credentials` endpoint for Security
- [ ] BCrypt (real, not mocked) + password never in DTOs (reflection test)
- [ ] Implicit `read` role logic + `ImplicitRoleRevocationException`
- [ ] `LastAdminException` + `SelfDeletionException` guards
- [ ] Security Service: RSA keypair loading, JWKS endpoint, login/refresh/logout/validate/authorize
- [ ] JWT filter published in `common`; consumed by other services
- [ ] Integration test: User ↔ Security full login flow (WireMock in unit, real Feign in integration)
- [ ] Cross-cutting X1–X9 tests present in both services
- [ ] OpenAPI YAML committed for both services
- [ ] Tag `v0.1.0`

Exit gate: `POST /auth/login` with the seeded admin returns a valid JWT; a token signed by a foreign key is rejected with `SEC-401-004`; `/actuator/health` is `UP` on both.

---

## Phase 2 — Metric
_See `docs/phases/phase-02-metric.md`._

- [ ] `alerthub_metric` schema Flyway V1 (metric table + CHECKs + seed rows 1/2/3)
- [ ] Metric CRUD + soft delete blocked when referenced by a live action (`MetricInUseException`)
- [ ] `POST /metrics/batch` returns `missingIds` (not 404)
- [ ] `GET /metrics/labels` returns 9 labels + descriptions
- [ ] `@DataJpaTest` proves `CHECK (threshold >= 1)` and `CHECK (time_frame_hours BETWEEN 1 AND 24)`
- [ ] Cross-cutting X1–X9 present
- [ ] OpenAPI YAML committed
- [ ] Tag `v0.2.0`

Exit gate: seeded metrics 1/2/3 resolvable via `POST /metrics/batch`; deleting a metric referenced by an action returns `MTR-409-002`.

---

## Phase 3 — Loader
_See `docs/phases/phase-03-loader.md`._

- [ ] `alerthub_platform` schema Flyway V1 (`platform_information` + `scan_ledger`)
- [ ] `ProviderFileName` parser with strict `LocalDateTime`
- [ ] `ValueNormalizer` implementing N1–N10
- [ ] Provider record mappers (GitHub, Jira, ClickUp) using `ProviderKeys` constants (incl. misspellings)
- [ ] `ScanOrchestrator` with per-provider distributed lock (Redis or DB-lock fallback)
- [ ] `HourlyScanScheduler` + `POST /loader/scan` manual endpoint
- [ ] `POST /platform-information/count` (Processor's hot path)
- [ ] Analytics endpoints (`most-label`, `label-aggregate`, `task-amount`) — SQL scaffold for Phase 7
- [ ] Fixture generator (Appendix D script) runnable from `dev/`
- [ ] Testcontainers integration test: scan, dedupe, watermark, malformed file quarantined
- [ ] OpenAPI YAML committed
- [ ] Tag `v0.3.0`

Exit gate: running the fixture generator + scan endpoint populates `platform_information`; re-running is a no-op; watermark endpoint shows the newest file per provider.

---

## Phase 4 — Action + Scheduler
_See `docs/phases/phase-04-action-scheduler.md`._

- [ ] `alerthub_action` schema Flyway V1 (action + `action_dispatch_log` + `uk_dispatch_idempotency`)
- [ ] Action CRUD + soft delete + `PATCH .../enabled`
- [ ] Condition validator (C1–C8) exposed as reusable component
- [ ] Feign to Metric with circuit breaker (Resilience4j)
- [ ] Recipient format validation (email vs E.164 per `actionType`)
- [ ] `POST /actions/{id}/trigger` with `bypassConditions: true` in JobMessage
- [ ] `ActionJobScheduler` with injected `Clock`, half-open window `[tickStart, tickEnd)`
- [ ] Kafka producer to `alerthub.jobs`; key = `actionId`
- [ ] Multi-replica idempotency proven by test (two schedulers, one Kafka record)
- [ ] Cross-cutting X1–X9 present
- [ ] OpenAPI YAML committed
- [ ] Tag `v0.4.0`

Exit gate: creating an action for `runOnTime = <current+30m>` results in exactly one Kafka record at the next tick; manual trigger sends immediately with `bypassConditions=true`.

---

## Phase 5 — Processor
_See `docs/phases/phase-05-processor.md`._

- [ ] Kafka consumer for `alerthub.jobs` (manual ack, `read_committed`, key=actionId)
- [ ] `ConditionEvaluationService` matching §3.2.5 exactly (memo + short-circuit)
- [ ] Feign clients to Metric (`/metrics/batch`) and Loader (`/platform-information/count`)
- [ ] Notification producer with topic routing by `actionType`
- [ ] `DefaultErrorHandler` with retry + DLQ (`alerthub.jobs.DLT`)
- [ ] `POST /processor/evaluate` dry-run endpoint with full `groups` breakdown
- [ ] Test proves count query count matches §3.2.6 truth table (asserted via `Mockito.verify(times(N))`)
- [ ] `messageId` propagated unchanged from job → notification
- [ ] Cross-cutting X1–X9 present
- [ ] OpenAPI YAML committed
- [ ] Tag `v0.5.0`

Exit gate: end-to-end: create action with condition satisfiable → scheduler ticks → Processor consumes → produces to `notifications.email` topic (observed via `kafka-console-consumer`).

---

## Phase 6 — Senders (Email + SMS)
_See `docs/phases/phase-06-senders.md`._

- [ ] Sender Email consumer + `JavaMailSender` + `GreenMail` integration test
- [ ] Sender SMS consumer + `SmsGatewayPort` (Twilio adapter + `LoggingSmsGateway` for local)
- [ ] Idempotency cache (Caffeine + Redis) keyed on `messageId`
- [ ] Circuit breaker (Resilience4j) around outbound gateway; container pause on trip
- [ ] Retry (5×, backoff) + DLQ (`.email.DLT`, `.sms.DLT`)
- [ ] `MANUAL_IMMEDIATE` ack ordering: send → markSent → ack
- [ ] `libphonenumber` normalisation (`0509999999` → `+972509999999`)
- [ ] `X-AlertHub-Message-Id` + `X-AlertHub-Trace-Id` on outbound email
- [ ] Cross-cutting X1–X9 present
- [ ] OpenAPI YAML committed
- [ ] Tag `v0.6.0`

Exit gate: end-to-end: manual trigger of an EMAIL action lands a message in GreenMail (or MailHog locally) with correct headers; duplicate `messageId` sends only once.

---

## Phase 7 — Evaluation
_See `docs/phases/phase-07-evaluation.md`._

- [ ] Evaluation Service: 3 endpoints (`mostlabel`, `labelaggregate`, `task-amount`)
- [ ] 308 redirect aliases (`most-label`, `label-aggregate`)
- [ ] `since` validation (1–365 inclusive)
- [ ] Feign to Loader analytics endpoints
- [ ] `@TransactionalEventListener(AFTER_COMMIT)` publish to `notifications.email`
- [ ] Recipient resolution: authenticated caller's email via Feign to User + cache
- [ ] `502 EVL-502-001` returns computed result in `details` when Kafka publish fails
- [ ] Zero-filled 9-label response for aggregate
- [ ] Cross-cutting X1–X9 present
- [ ] OpenAPI YAML committed
- [ ] Tag `v0.7.0`

Exit gate: `GET /evaluation/developer/{id}/labelaggregate?since=7` returns aggregated JSON AND the caller receives an email of the report.

---

## Phase 8 — Logger + Central Logging
_See `docs/phases/phase-08-logger.md`._

- [ ] `KafkaLogAppender` wired via `logback-spring.xml` in every service (AsyncAppender, `neverBlock=true`)
- [ ] Logger Service: Mongo collection with validator + indexes + TTL
- [ ] Consumer: `alerthub.logs` → `logs` collection; quarantine to `logs_quarantine` on malformed
- [ ] Query endpoints (`GET /logs`, `GET /logs/{id}`, `GET /logs/trace/{traceId}`, `GET /logs/stats`)
- [ ] Recipient hashing (`recipientHash`) present in Sender log docs (no PII in logs)
- [ ] Integration test: full Kafka → Mongo path + quarantine branch
- [ ] Cross-cutting minimum test suite from §2.10.5
- [ ] Tag `v0.8.0`

Exit gate: `GET /logs/trace/{traceId}` returns cross-service chain matching §4.3.5 example.

---

## Phase 9 — Kubernetes (Minikube)
_See `docs/phases/phase-09-k8s.md`._

- [ ] Multi-stage `Dockerfile` template applied to all 10 services (layer extraction, non-root, healthcheck)
- [ ] `.dockerignore`
- [ ] `k8s/00-namespace.yaml` … `k8s/20-ingress.yaml` per §6.2
- [ ] `k8s/02-secrets.template.yaml` committed; real secrets applied via `kubectl create secret` scripts
- [ ] `k8s/05-mysql.yaml` StatefulSet + `k8s/04-mysql-init-configmap.yaml` schemas
- [ ] MongoDB + Kafka via Bitnami Helm or bespoke manifests
- [ ] `k8s/06-topics-job.yaml` bootstrap job
- [ ] Loader PVC + host seed script (`minikube mount`)
- [ ] All 10 Deployments + Services applied and `Ready`
- [ ] Ingress reachable at `alerthub.local`; hosts file entry documented
- [ ] Optional: HPA for Processor
- [ ] Tag `v0.9.0`

Exit gate: `kubectl -n alerthub get pods` shows all 10 services + backing services `Running`; Phase 10 smoke script (below) runs green against Minikube.

---

## Phase 10 — E2E + Docs Freeze
_See `docs/phases/phase-10-e2e-docs.md`._

- [ ] E2E script per §6.3 Phase 10 (login → scan → metric → action → trigger → evaluation → log trace)
- [ ] REST Assured suite for the same flow committed under `e2e/`
- [ ] `docker compose up` alternative for laptop runs
- [ ] `README.md` includes quickstart + architecture summary + link to `ARCHITECTURE.md`
- [ ] Runbook: on-call scenarios from §6.4 troubleshooting table
- [ ] All OpenAPI YAMLs regenerated and committed one final time
- [ ] Appendix E "OPEN" items either resolved or ticketed
- [ ] `v1.0.0` tag + GitHub release with changelog

Exit gate: fresh clone → `docker compose up` → all E2E tests pass.

---

*End of PROGRESS.md.*

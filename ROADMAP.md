# ROADMAP.md — Alert Hub Development Plan

> **Purpose.** The ordered list of phases that take Alert Hub from an empty repo to a Minikube-deployable, end-to-end-tested system per `ARCHITECTURE.md`.
> **Stability.** Only edited when scope changes. Day-to-day status lives in `PROGRESS.md`.

---

## Guiding principles (from `AGENT_RULES.md`)

1. **One phase at a time.** Do not start Phase N+1 until Phase N's exit criteria are all green.
2. **Test before advance.** Coverage gate met, integration tests green, manual smoke passed.
3. **Git discipline.** Every phase completes with a tagged release: `v0.<phase>.0`.
4. **Vertical slices.** Prefer end-to-end vertical increments over horizontal layer sweeps.

---

## Phase overview

| # | Phase | Deliverable | Depends on | Duration (rough) | Tag |
|---|---|---|---|---|---|
| 0 | **Bootstrap** | Repo, parent POM, common lib, docker-compose for infra, CI skeleton | — | 1–2 sessions | `v0.0.0` |
| 1 | **User + Security** | User service (CRUD, roles), Security service (JWT, PDP), integration | 0 | 2–3 sessions | `v0.1.0` |
| 2 | **Metric** | Metric service (CRUD, batch resolve, in-use guard) | 1 | 1–2 sessions | `v0.2.0` |
| 3 | **Loader** | Loader service (scan, mapping, dedup, ledger, count API) | 0, 1 | 2–3 sessions | `v0.3.0` |
| 4 | **Action + Scheduler** | Action service (CRUD, condition validation, soft delete, 30-min scheduler, Kafka producer) | 2 | 2–3 sessions | `v0.4.0` |
| 5 | **Processor** | Processor service (Kafka consumer, DNF engine, dry-run endpoint, notification producer, DLQ) | 3, 4 | 2–3 sessions | `v0.5.0` |
| 6 | **Senders (Email + SMS)** | Sender Email + Sender SMS with idempotency, circuit breaker, DLQ | 5 | 2 sessions | `v0.6.0` |
| 7 | **Evaluation** | 3 analytics endpoints + email side effect via Kafka | 3, 6 | 1–2 sessions | `v0.7.0` |
| 8 | **Logger + Central Logging** | Kafka Logback appender in every service + Logger service (Mongo, query APIs) | 6 | 1–2 sessions | `v0.8.0` |
| 9 | **Kubernetes (Minikube)** | Dockerfiles, K8s manifests, ingress, backing services deployed | 8 | 2–3 sessions | `v0.9.0` |
| 10 | **E2E + Docs Freeze** | Full smoke test scripted, OpenAPI committed, README + runbook | 9 | 1–2 sessions | `v1.0.0` |

Total: **10 phases, ~18–26 sessions** depending on breadth of testing and re-work.

---

## Cross-cutting workstreams (touched in every phase)

- **OpenAPI docs** — regenerated per service; committed YAML diffed in CI.
- **Error catalogue** — every new exception adds a row in Appendix C of `ARCHITECTURE.md`.
- **Flyway migrations** — append-only per service schema.
- **Trace propagation** — `traceId` header + MDC + Kafka header in every producer/consumer edge.
- **Logging discipline** — every service uses the shared `KafkaLogAppender` and the mandatory log points of §4.3.2.
- **Security** — every guarded endpoint carries `@PreAuthorize` + ownership check per §3.3.5.

---

## Dependency graph (compact)

```
Phase 0  ──► Phase 1 (User+Security)
              │
              ├──► Phase 2 (Metric)
              │       │
              │       └──► Phase 4 (Action+Scheduler)
              │                │
              ├──► Phase 3 (Loader)
              │       │
              │       └──► Phase 5 (Processor) ◄── Phase 4
              │                │
              │                └──► Phase 6 (Senders)
              │                         │
              │                         └──► Phase 7 (Evaluation)
              │                                  │
              │                                  └──► Phase 8 (Logger)
              │                                            │
              │                                            └──► Phase 9 (K8s)
              │                                                     │
              │                                                     └──► Phase 10 (E2E)
```

---

## Exit criteria template (applied to every phase file)

Each `docs/phases/phase-XX-<name>.md` ends with a checklist of this shape. A phase is "done" only when **every** box is ticked:

- [ ] All service code merged into `main` via reviewed PR(s).
- [ ] Flyway migrations applied and idempotent (re-run without error).
- [ ] Unit-test coverage ≥ 85% line / 80% branch on `**/service/**`.
- [ ] All integration tests (Testcontainers + `@EmbeddedKafka` where applicable) green in CI.
- [ ] All cross-cutting tests X1–X9 (§5.4.3) present for this phase's services.
- [ ] OpenAPI YAML regenerated and committed; drift check clean.
- [ ] Manual smoke of this phase's happy path recorded in the phase file's "Verification log".
- [ ] `docs/api-docs.yaml` refreshed.
- [ ] `PROGRESS.md` fully checked off for this phase.
- [ ] `HANDOFF.md` prepared for the next phase.
- [ ] Git tag `v0.<phase>.0` created; release notes reference the closed issues.

---

## Deviation policy

If a phase reveals that the plan is wrong (e.g. Processor needs a change in Action's message schema), do **not** silently reshuffle. Instead:

1. Note the discovery in `HANDOFF.md` under "Decisions".
2. Update `ROADMAP.md` in a `docs(roadmap):` commit that explains the deviation.
3. Amend the affected phase file's scope.
4. If the change alters `ARCHITECTURE.md`, add an ADR row (§1.5) in the same PR.

---

*End of ROADMAP.md.*

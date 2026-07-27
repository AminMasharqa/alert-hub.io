# Phase specifications

Each file is a self-contained spec for one development phase. Work them in order. Do not start Phase N+1 until Phase N's exit criteria are all green.

| # | File | Deliverable |
|---|---|---|
| 0 | [phase-00-bootstrap.md](phase-00-bootstrap.md) | Repo, parent POM, common lib, docker-compose, CI skeleton |
| 1 | [phase-01-user-security.md](phase-01-user-security.md) | User + Security services, JWT + PDP |
| 2 | [phase-02-metric.md](phase-02-metric.md) | Metric service (CRUD + batch resolve) |
| 3 | [phase-03-loader.md](phase-03-loader.md) | Loader service (ingestion, mapping, count API) |
| 4 | [phase-04-action-scheduler.md](phase-04-action-scheduler.md) | Action service + 30-min Kafka scheduler |
| 5 | [phase-05-processor.md](phase-05-processor.md) | Processor: DNF condition engine + Kafka consumer |
| 6 | [phase-06-senders.md](phase-06-senders.md) | Sender Email + Sender SMS with idempotency |
| 7 | [phase-07-evaluation.md](phase-07-evaluation.md) | Evaluation analytics + auto-email side effect |
| 8 | [phase-08-logger.md](phase-08-logger.md) | Central logging + Logger service (Mongo) |
| 9 | [phase-09-k8s.md](phase-09-k8s.md) | Dockerize + Minikube deployment |
| 10 | [phase-10-e2e-docs.md](phase-10-e2e-docs.md) | E2E tests, README, runbook, v1.0.0 |

Companion docs at the repo root:
- `AGENT_RULES.md` — rules, git workflow, testing gates.
- `ROADMAP.md` — phase dependency graph and stable plan.
- `PROGRESS.md` — live checklist.
- `HANDOFF.md` — session-to-session context.
- `ARCHITECTURE.md` — the authoritative technical specification.

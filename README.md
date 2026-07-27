# Alert Hub

> An event-driven microservices system that observes task-management platforms (GitHub, Jira, ClickUp), evaluates manager-defined metrics against ingested data, and delivers SMS/email notifications when configurable boolean conditions fire.

**Status.** Under construction — see [`PROGRESS.md`](PROGRESS.md) for the live status and [`ROADMAP.md`](ROADMAP.md) for the phased plan.

---

## At a glance

| | |
|---|---|
| Architecture | 10 microservices, event-driven core, polyglot persistence |
| Language / runtime | Java 21 (LTS), Spring Boot 3.3.x, Spring Cloud 2023.0.x |
| Sync transport | HTTP/REST via Spring Cloud OpenFeign |
| Async transport | Apache Kafka 3.7 |
| Relational store | MySQL 8.0 (schema-per-service) |
| Document store | MongoDB 7.0 (centralised logs) |
| Orchestration | Kubernetes via Minikube |
| API docs | springdoc-openapi 2.x (OpenAPI 3.1) |

Full technical specification: [**ARCHITECTURE.md**](ARCHITECTURE.md).

---

## Repository map

| Path | Purpose |
|---|---|
| [`ARCHITECTURE.md`](ARCHITECTURE.md) | Authoritative technical specification (`ALH-ARCH-001`) |
| [`ROADMAP.md`](ROADMAP.md) | Phased development plan (10 phases, tags `v0.0.0` → `v1.0.0`) |
| [`PROGRESS.md`](PROGRESS.md) | Live checklist and decisions log |
| [`HANDOFF.md`](HANDOFF.md) | Session-to-session context |
| [`AGENT_RULES.md`](AGENT_RULES.md) | Rules of engagement (git workflow, testing gates, coding standards) |
| [`CONTRIBUTING.md`](CONTRIBUTING.md) | How to contribute |
| [`docs/phases/`](docs/phases/) | Per-phase spec + exit criteria |
| `common/` | Shared library (error envelope, JWT filter, Kafka log appender) *(coming Phase 0)* |
| `services/` | The 10 microservices *(scaffolded across Phases 1–8)* |
| `k8s/` | Kubernetes manifests *(Phase 9)* |
| `e2e/` | REST Assured end-to-end suite *(Phase 10)* |

---

## Services

| # | Service | Port | Persistence |
|---|---|---|---|
| 1 | Loader | 8081 | MySQL `alerthub_platform` |
| 2 | Security | 8082 | stateless (optional Redis) |
| 3 | Action | 8083 | MySQL `alerthub_action` |
| 4 | Metric | 8084 | MySQL `alerthub_metric` |
| 5 | Processor | 8085 | stateless |
| 6 | Sender Email | 8086 | stateless |
| 7 | Sender SMS | 8087 | stateless |
| 8 | User | 8088 | MySQL `alerthub_user` |
| 9 | Evaluation | 8089 | stateless |
| 10 | Logger | 8090 | MongoDB `alerthub_logs` |

---

## Quickstart

Full quickstart (Docker Compose and Minikube variants) lands in **Phase 10**. For now, only the tracking scaffolding exists — see [`docs/phases/phase-00-bootstrap.md`](docs/phases/phase-00-bootstrap.md) for the current work.

---

## Development workflow

1. Read [`AGENT_RULES.md`](AGENT_RULES.md) — it defines the git workflow (Conventional Commits, PR requirements, testing gates ≥ 85% line / 80% branch on service layers).
2. Check [`HANDOFF.md`](HANDOFF.md) for the current session's context.
3. Check [`PROGRESS.md`](PROGRESS.md) for the phase currently in flight.
4. Open the relevant `docs/phases/phase-XX-*.md` and work its checklist top to bottom.
5. Do not advance to Phase N+1 until Phase N's exit criteria are all green.

---

## License

MIT — see [`LICENSE`](LICENSE).

# HANDOFF.md — Session Continuity

> **Every session updates this file at the end.** Replace "Last session" with what you actually did. Write specific "Next actions" that name files and commands, not vague verbs.
> Read order at session start: `AGENT_RULES.md` → `HANDOFF.md` (this file) → `PROGRESS.md` → current phase file.

---

## Current state snapshot

| Field | Value |
|---|---|
| Date of last update | 2026-07-27 |
| Active phase | **Phase 0 — Bootstrap** (in progress — 1 of ~8 items done) |
| Active branch | `main` (initial commit pushed to `origin/main`) |
| Latest tag | none |
| Last green build | n/a (no Maven build yet) |
| Blockers | none |

## Project coordinates

| Field | Value |
|---|---|
| GitHub remote | `https://github.com/AminMasharqa/alert-hub.io.git` |
| GitHub owner / repo | `AminMasharqa / alert-hub.io` |
| Docker Hub namespace | `aminmasharqa` (image names: `aminmasharqa/alerthub-<service>:<tag>`) |
| Default branch | `main` |
| Local path | `C:\dev\alert-hub` |

---

## Last session — what was done

**Session 1 — 2026-07-27 (planning + repo bootstrap)**

- Read `ARCHITECTURE.md` in full.
- Created development tracking scaffolding: `AGENT_RULES.md`, `ROADMAP.md`, `PROGRESS.md`, `HANDOFF.md`, `docs/phases/README.md` + 11 phase specs.
- Confirmed project coordinates (GitHub: `AminMasharqa/alert-hub.io`, Docker Hub: `aminmasharqa`).
- Started Phase 0:
  - Created repo hygiene files: `.gitignore`, `.editorconfig`, `LICENSE` (MIT, © 2026 Amin Masharqa — swap freely), `README.md`, `CONTRIBUTING.md`, `CODEOWNERS`.
  - `git init -b main`, staged 23 files, committed as `226ac44` (`chore: initial repo scaffolding — architecture, plan, rules`).
  - Added remote `origin` → `https://github.com/AminMasharqa/alert-hub.io.git`.
  - Pushed: `main` set up to track `origin/main`. ✅

Working tree clean. No Maven build yet (Phase 0 continues).

---

## Next actions — do these first, in order

Continue Phase 0. Open `docs/phases/phase-00-bootstrap.md` and pick up at step 0.2.

1. **Enable branch protection on GitHub (manual, one-time — user action).**
   - Go to `https://github.com/AminMasharqa/alert-hub.io/settings/branches`.
   - Add rule for `main`: require PR before merging, require status checks (add CI checks once workflow exists in step 5), require linear history, do not allow force pushes / deletions.
   - `CODEOWNERS` is already in the repo; enable "Require review from Code Owners".
2. **Parent `pom.xml`** (Phase 0.2) — multi-module, `<packaging>pom</packaging>`, Java 21 enforcer, Spring Boot 3.3.x BOM, Spring Cloud 2023.0.x BOM, springdoc 2.6.0, Testcontainers BOM, JaCoCo with 85%/80% gate on `**/service/**`, Checkstyle + SpotBugs.
3. **`common/` module** (Phase 0.3) — copy classes verbatim from `ARCHITECTURE.md`:
   - §5.3: `ApiErrorResponse`, `AlertHubException`, `GlobalExceptionHandler`
   - §5.1: `OpenApiConfig`
   - §3.3.4: `JwtAuthenticationFilter` + a `JwtVerifier` interface
   - §4.3.4: `KafkaLogAppender`
   - §4.3.3: `logback-spring.xml`
4. **`docker-compose.dev.yml`** (Phase 0.4) — MySQL 8.0 (creates the four `alerthub_*` databases), MongoDB 7.0, Kafka 3.7 (KRaft, single node), MailHog.
5. **CI workflow** `.github/workflows/ci.yml` (Phase 0.5) — jobs: compile, unit, static (Checkstyle+SpotBugs+OWASP dep-check), slice+contract, integration, openapi-drift.
6. **Pre-commit** `.pre-commit-config.yaml` (Phase 0.6) — detect-secrets, whitespace hooks, Checkstyle fast subset.
7. **Service stubs** — 10 empty `services/<name>/pom.xml` modules so the parent build resolves.
8. **Tag** `v0.0.0` once CI is green on `main` (Phase 0.8).

**Workflow reminder:** for each of the above, work on a `feat/phase-00-<slug>` branch and open a PR back into `main`. First commit already went direct to `main` only because there was no repo yet — from now on everything is PR-based per `AGENT_RULES.md §4`.

---

## Decisions
_(Anything that diverges from `ARCHITECTURE.md` or `ROADMAP.md` — record it here AND update the source doc.)_

_None yet._

---

## Open questions to escalate to the user

- Confirm business time zone (`ALERTHUB_BUSINESS_TIMEZONE`). Default is `UTC`; if the team is in a specific TZ, set it now so cron behaves the same everywhere.
- Confirm Appendix E OPEN items when they become relevant:
  - E3 — accept `24:00` in `run_on_time`? (Phase 4)
  - E8 — should metrics be project-scoped? (Phase 2)
  - E16 — retention policy for `platformInformation`? (Phase 3)

_Answered in session 1:_
- ✅ GitHub remote → `https://github.com/AminMasharqa/alert-hub.io.git`
- ✅ Docker Hub namespace → `aminmasharqa`

---

## Blockers
_(If ending mid-task, describe: file being edited, last passing test, exact next command.)_

_None._

---

## Notes for the next agent

- Do not skip reading `AGENT_RULES.md` — it defines the git workflow, commit message format, testing gates, and safety rules that the CI pipeline will enforce.
- Every phase file has an "Exit criteria" block at the bottom. That is the source of truth for "am I done".
- If a design conflict emerges with `ARCHITECTURE.md`, do NOT silently deviate. Log it under **Decisions** above, add an ADR row in `ARCHITECTURE.md` §1.5 in the same PR.
- Keep this file **short and specific**. It should let the next agent be productive in under 5 minutes.

---

*End of HANDOFF.md.*

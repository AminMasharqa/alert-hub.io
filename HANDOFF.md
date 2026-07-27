# HANDOFF.md — Session Continuity

> **Every session updates this file at the end.** Replace "Last session" with what you actually did. Write specific "Next actions" that name files and commands, not vague verbs.
> Read order at session start: `AGENT_RULES.md` → `HANDOFF.md` (this file) → `PROGRESS.md` → current phase file.

---

## Current state snapshot

| Field | Value |
|---|---|
| Date of last update | 2026-07-27 (end of session 2) |
| Active phase | **Phase 0 — Bootstrap** (in progress — 4 PRs open, awaiting merge) |
| Active branch | `main` at `c738608`; four `feat/phase-00-*` branches pushed to origin |
| Latest tag | none |
| Last green build | `mvn -B compile` — 12/12 modules SUCCESS (verified locally session 2, in `feat/phase-00-maven-scaffolding`) |
| Blockers | none |

## Open pull requests (awaiting user action)

Open these in order and merge — each is self-contained:

1. https://github.com/AminMasharqa/alert-hub.io/pull/new/feat/phase-00-github-templates — PR/issue templates + pre-commit config
2. https://github.com/AminMasharqa/alert-hub.io/pull/new/feat/phase-00-maven-scaffolding — parent POM + `common` + 10 service stubs (compiles clean)
3. https://github.com/AminMasharqa/alert-hub.io/pull/new/feat/phase-00-dev-infra — docker-compose.dev.yml + MySQL/Mongo init
4. https://github.com/AminMasharqa/alert-hub.io/pull/new/feat/phase-00-ci — GitHub Actions workflow (bootstrap-friendly guards)

Also open the small docs update PR after the above are merged:

5. `docs/phase-00-session-2-update` (this session's PROGRESS + HANDOFF updates)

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

**Session 2 — 2026-07-27 (Phase 0 continued: templates + Maven + infra + CI)**

Split the remaining Phase 0 work into 4 PR branches. All pushed; all await user merge.

1. **PR 1 — `feat/phase-00-github-templates`** (commit `924d7e1`)
   - `.github/PULL_REQUEST_TEMPLATE.md` (enforces DoD from AGENT_RULES.md)
   - `.github/ISSUE_TEMPLATE/{bug_report,feature_request,config}.md`
   - `.pre-commit-config.yaml` — detect-secrets, whitespace, Conventional Commits, hadolint, yamllint

2. **PR 2 — `feat/phase-00-maven-scaffolding`** (commit `285363d`)
   - Parent `pom.xml` — Java 21, Spring Boot 3.3.4, Spring Cloud 2023.0.3, testcontainers BOM, springdoc 2.6, jjwt 0.12.6, JaCoCo gate 85%/80% on `**/service/**`
   - `common/` — full sources: `ApiErrorResponse`, `AlertHubException`, `GlobalExceptionHandler`, `OpenApiConfig`, `JwtVerifier`, `RsaJwtVerifier`, `JwtAuthenticationFilter`, `KafkaLogAppender`, `logback-spring.xml`
   - 10 `services/<name>/pom.xml` stubs pointing at parent
   - `docs/api-docs/.gitkeep`
   - **Verified:** `mvn -B compile` → BUILD SUCCESS, 12/12 modules.

3. **PR 3 — `feat/phase-00-dev-infra`** (commit `ffe69d0`)
   - `docker-compose.dev.yml` — MySQL 8, MongoDB 7, Kafka 3.7 KRaft, MailHog, Redis
   - `dev/mysql-init/01-schemas.sql` — 4 databases + local user
   - `dev/mongo-init/01-collections.js` — logs collection + validator + 6 indexes + 30-day TTL + logs_quarantine
   - Includes `kafka-topics-init` one-shot job creating the 7 topics from Appendix A
   - **Verified:** `docker compose config -q` passes. **Not verified**: live boot — Docker Desktop wasn't running.

4. **PR 4 — `feat/phase-00-ci`** (commit `2323d80`)
   - `.github/workflows/ci.yml` — 7 jobs (lint, compile, unit+JaCoCo, static, slice, integration, openapi drift)
   - Every Maven job guarded by `[[ -f pom.xml ]]` so early commits pass, and CI turns green fully once PR 2 merges
   - Concurrency scoped per ref, cancels stale runs
   - Integration job runs on `push:main` and on PRs labelled `run-integration`

Docs update sitting on `docs/phase-00-session-2-update` (this file + PROGRESS.md updates).

---

## Next actions — do these first, in order

**User actions (must be done manually via GitHub web UI):**

1. **Merge the 4 open Phase 0 PRs** (see "Open pull requests" block above). Merge in order 1 → 2 → 3 → 4. Use squash-merge with a clean Conventional Commit subject.
2. **Merge the docs update PR** (`docs/phase-00-session-2-update`) after the four above land.
3. **Enable branch protection on `main`** — https://github.com/AminMasharqa/alert-hub.io/settings/branches. Rule for `main`:
   - Require PR before merging
   - Require status checks: `Compile`, `Unit tests + coverage gate`, `Static analysis`, `Slice + contract tests`, `OpenAPI drift check`, `Lint (YAML + PR title)`
   - Require linear history
   - Do not allow force pushes / deletions
   - Enable "Require review from Code Owners"

**Agent actions for the next session:**

4. Verify CI is green on `main` after all PRs merge. If not, diagnose from the Actions tab.
5. **Boot the dev infra locally** to confirm it works end-to-end (needs Docker Desktop running):
   ```bash
   docker compose -f docker-compose.dev.yml up -d
   docker compose -f docker-compose.dev.yml ps    # wait for healthy
   mysql -h127.0.0.1 -uroot -proot -e "SHOW DATABASES;" | grep alerthub_
   mongosh --port 27017 --eval 'db.getSiblingDB("alerthub_logs").getCollectionNames()'
   docker exec alerthub-kafka kafka-topics.sh --bootstrap-server localhost:9092 --list
   ```
   Record the output in `docs/phases/phase-00-bootstrap.md` under "Verification log".
6. **Tag `v0.0.0`** once (4) + (5) green:
   ```bash
   git tag -a v0.0.0 -m "Phase 0 — Bootstrap complete"
   git push origin v0.0.0
   ```
7. Update `PROGRESS.md` (Phase 0 fully checked) and `HANDOFF.md` (kick off Phase 1 — User + Security). Open `docs/phases/phase-01-user-security.md` to begin.

**Workflow reminder:** All work from here on is PR-based per `AGENT_RULES.md §4`. Once branch protection is enabled, direct pushes to `main` will be rejected.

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

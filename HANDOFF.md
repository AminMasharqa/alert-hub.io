# HANDOFF.md — Session Continuity

> **Every session updates this file at the end.** Replace "Last session" with what you actually did. Write specific "Next actions" that name files and commands, not vague verbs.
> Read order at session start: `AGENT_RULES.md` → `HANDOFF.md` (this file) → `PROGRESS.md` → current phase file.

---

## Current state snapshot

| Field | Value |
|---|---|
| Date of last update | 2026-07-27 |
| Active phase | **Phase 0 — Bootstrap** (not started) |
| Active branch | `main` (repo not yet initialised) |
| Latest tag | none |
| Last green build | none |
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

**Session 1 — 2026-07-27 (initial planning session)**

- Read `ARCHITECTURE.md` in full.
- Created the development tracking scaffolding:
  - `AGENT_RULES.md` — process rules, git workflow, testing gates.
  - `ROADMAP.md` — 10 phases with dependencies and tags.
  - `PROGRESS.md` — checklist per phase, current status.
  - `HANDOFF.md` — this file.
  - `docs/phases/README.md` + `phase-00-bootstrap.md` … `phase-10-e2e-docs.md`.

No code written. No commits made (repo is not yet a git repo).

---

## Next actions — do these first, in order

**Coordinates are known** (see Project coordinates block above). Next session may start Phase 0 immediately.

1. **Start Phase 0.** Open `docs/phases/phase-00-bootstrap.md` and work top to bottom.
2. **Repo init + first push** (Phase 0.1 + 0.7 combined):
   ```bash
   cd /c/dev/alert-hub
   git init -b main
   # create .gitignore, LICENSE, README.md, CONTRIBUTING.md first (Phase 0.1)
   git add .
   git commit -m "chore: initial repo scaffolding

   Refs: docs/phases/phase-00-bootstrap.md"
   git remote add origin https://github.com/AminMasharqa/alert-hub.io.git
   git push -u origin main
   ```
   (User has provided the remote already — no need to ask.)
3. On GitHub, enable branch protection on `main` (require PR, require green CI, no direct push, linear history). Add `CODEOWNERS`.
4. Draft the parent `pom.xml` — modules list may be stubs at first.
5. Create the `common/` module with `AlertHubException`, `ApiErrorResponse`, `GlobalExceptionHandler`, `OpenApiConfig`, `JwtAuthenticationFilter`, `KafkaLogAppender` (all source in `ARCHITECTURE.md` §5.3, §3.3.4, §4.3.4).
6. Create `docker-compose.dev.yml` with MySQL 8, MongoDB 7, Kafka (KRaft), MailHog.
7. Add GitHub Actions `.github/workflows/ci.yml` covering §5.4.4 stages 1–6.
8. Once CI green on `main`: tag `v0.0.0` and push.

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

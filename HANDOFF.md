# HANDOFF.md — Session Continuity

> **Every session updates this file at the end.** Replace "Last session" with what you actually did. Write specific "Next actions" that name files and commands, not vague verbs.
> Read order at session start: `AGENT_RULES.md` → `HANDOFF.md` (this file) → `PROGRESS.md` → current phase file.

---

## Current state snapshot

| Field | Value |
|---|---|
| Date of last update | 2026-07-27 (end of session 2b) |
| Active phase | **Phase 0 — Bootstrap: DONE** ✅ (branch protection + live-boot verification remain — see "Open user actions") |
| Active branch | `main` @ `21e823a` (+ docs/phase-00-complete pending merge) |
| Latest tag | `v0.0.0` (Phase 0 milestone) |
| Last green build | `mvn -B compile` — 12/12 modules SUCCESS. CI green on `main` after PR #6 (yamllint hotfix). |
| Blockers | none |

## Open user actions (must be done manually via GitHub / IDE)

1. **Merge open PRs** — in this order:
   - https://github.com/AminMasharqa/alert-hub.io/pull/new/chore/gitattributes-line-endings (line-ending normalisation)
   - https://github.com/AminMasharqa/alert-hub.io/pull/new/docs/phase-00-complete (this docs update — mark Phase 0 done, kick off Phase 1)
2. **Enable branch protection on `main`** — https://github.com/AminMasharqa/alert-hub.io/settings/branches. Rule for `main`:
   - Require PR before merging
   - Require status checks: `Compile`, `Unit tests + coverage gate`, `Static analysis`, `Slice + contract tests`, `OpenAPI drift check`, `Lint (YAML + PR title)`
   - Require linear history
   - Do not allow force pushes / deletions
   - Enable "Require review from Code Owners"
3. **Start Docker Desktop** (needed for local compose verification and for all subsequent phase work — Phase 1 tests use Testcontainers which requires a running Docker daemon).
4. **`CONTRIBUTING.md` local mod:** you have an unstaged local change (`111#` prefix on the H1) — looks like an editor typo. Either revert (`git checkout CONTRIBUTING.md`) or intentionally include in a follow-up commit.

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

**Session 2b — 2026-07-27 (Phase 0 wrap-up + hotfixes)**

After the initial 4 Phase 0 PRs merged (PRs #1–#5):

1. **Hotfix `fix/ci-yamllint-config`** (PR #6, commit `63dfedd`)
   - CI was red on `main` — yamllint step passed config content instead of a file path to `karancode/yamllint-github-action`, which crashed on `conf['extends'] is None`.
   - Added `.yamllint.yml` at repo root with the intended rules; disabled `new-lines` so Windows CRLF working copies do not fail LF checkouts on ubuntu-latest CI.
   - Verified locally with `python -m yamllint -c .yamllint.yml .` → exit 0.
   - Merged; `main` CI green.

2. **Housekeeping `chore/gitattributes-line-endings`** (commit `d67679d`, PR open)
   - Added `.gitattributes` enforcing LF at the git layer with `text=auto eol=lf` plus explicit patterns for common file types.
   - Windows batch files keep CRLF; binaries excluded.
   - Does NOT renormalise existing tracked files (would produce an unreviewable diff); new/edited files normalise going forward.

3. **Docs `docs/phase-00-complete`** (this file + PROGRESS.md — PR open)
   - Marks Phase 0 essentially complete.
   - Prepares Phase 1 kickoff instructions below.

4. **Tag `v0.0.0`** created on `main` @ `21e823a` (Phase 0 milestone). Pushed to origin.

---

## Next actions — Phase 1 (User + Security)

Open `docs/phases/phase-01-user-security.md`. This is the largest single service phase — split into 5 PRs, one at a time, verifying each with the coverage + integration gates before opening the next.

### PR A — User service scaffold + persistence layer
- Populate `services/user/pom.xml` with Spring Boot (web, security, data-jpa, validation), MySQL driver, Flyway, jjwt (for `common`), `common` module dep, springdoc, Testcontainers MySQL + `@DataJpaTest`.
- `services/user/src/main/java/com/alerthub/user/UserServiceApplication.java` — `@SpringBootApplication`, port 8088.
- `services/user/src/main/resources/application.yml` + `application-k8s.yml` + `application-test.yml` (Testcontainers profile).
- Flyway `V1__init.sql` — `users`, `role`, `user_role` per `ARCHITECTURE.md §2.8.2` (exact DDL — including `AUTO_INCREMENT=1001`, `BCrypt cost 12` in the column comment, all uniques + FKs).
- Flyway `V2__seed_roles.sql` — the 10 role rows from §2.8.2.
- Flyway `V3__seed_admin.sql` — only under `local`/`dev` profile; seeds `admin/admin1234` (per §2.8.2 note).
- JPA entities: `User`, `Role`, `UserRole` with `@Version` optimistic locking.
- Repositories.
- `@DataJpaTest` against Testcontainers MySQL asserting the three unique constraints (`username`, `email`, `phone`), cascade delete on `user_id`, FK `RESTRICT` on `role_id`.

**Exit for PR A:** `mvn -pl services/user verify` green with Testcontainers up; `docker compose -f docker-compose.dev.yml up -d mysql && mvn -pl services/user flyway:migrate` succeeds.

### PR B — User service business logic
- `UserService`, `RoleService`, `AuthorizationService` with all domain exceptions from §2.8.4 (`USR-*` codes).
- Implicit `read` grant on creation; `ImplicitRoleRevocationException` on revoke of `read`.
- `LastAdminException`, `SelfDeletionException`, `WeakPasswordException`, `DuplicateEmailException` (case-insensitive), `DuplicatePhoneException`, `RoleAlreadyGrantedException`.
- Real `BCryptPasswordEncoder` (cost 12) — not mocked.
- Unit tests ≥ 85% line / 80% branch on `**/service/**`.

### PR C — User REST controllers + `/users/internal/credentials`
- Controllers per §2.8.3.
- `@PreAuthorize` on every guarded endpoint (§3.3.4).
- `POST /users/internal/credentials` scoped to `internal` — for Security's login flow.
- `@WebMvcTest` slices covering 200/201/400/401/403/404/409.
- **Reflection test** across all DTOs asserting no field named `password*` (per §2.8.5).
- Cross-cutting X1–X9 (§5.4.3).
- Regenerate `docs/api-docs/user.yaml` and commit.

### PR D — Security service
- `services/security/pom.xml` with Spring Security, jjwt, Feign (to User), Redis (optional denylist), Testcontainers, WireMock.
- RSA keypair loaded from env (`JWT_PRIVATE_KEY_PEM`, `JWT_PUBLIC_KEY_PEM`).
- `/.well-known/jwks.json`.
- Endpoints per §2.2.3.
- Constant-time credential comparison; unknown-user and wrong-password indistinguishable (±20 ms).
- Failed-login lockout (6 fails / 5 min).
- Domain exceptions from §2.2.4 (`SEC-*` codes).
- WireMock unit tests for `UserClient` outbound contract.
- Regenerate `docs/api-docs/security.yaml`.

### PR E — Cross-service integration + tag
- Full-stack integration test: docker-compose or Testcontainers → real Security calls real User → mint JWT → parse via `common.JwtVerifier` → hit a dummy protected endpoint → 200.
- Update PROGRESS Phase 1 checklist; update HANDOFF for Phase 2.
- Tag `v0.1.0`.

**Blockers to resolve BEFORE Phase 1 code lands:**
- Docker Desktop running (Testcontainers requires it).
- Branch protection enabled (so PRs cannot bypass CI).

**Session-start pattern (per `AGENT_RULES.md §2`):** read this file → `PROGRESS.md` → `docs/phases/phase-01-user-security.md`. Then pick up the next open PR from the list above.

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

_Answered:_
- ✅ GitHub remote → `https://github.com/AminMasharqa/alert-hub.io.git`
- ✅ Docker Hub namespace → `aminmasharqa`

---

## Blockers
_(If ending mid-task, describe: file being edited, last passing test, exact next command.)_

_None (session 2b ends clean)._

---

## Notes for the next agent

- Do not skip reading `AGENT_RULES.md` — it defines the git workflow, commit message format, testing gates, and safety rules that the CI pipeline will enforce.
- Every phase file has an "Exit criteria" block at the bottom. That is the source of truth for "am I done".
- If a design conflict emerges with `ARCHITECTURE.md`, do NOT silently deviate. Log it under **Decisions** above, add an ADR row in `ARCHITECTURE.md` §1.5 in the same PR.
- Keep this file **short and specific**. It should let the next agent be productive in under 5 minutes.
- For Phase 1: copy DDL and code snippets from `ARCHITECTURE.md` §2.8, §2.2, §3.3 verbatim — deviate only with an ADR row.

---

*End of HANDOFF.md.*

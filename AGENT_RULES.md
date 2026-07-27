# AGENT_RULES.md — Rules of Engagement for Alert Hub

> **Read this file first, every session.** Then read `HANDOFF.md`, then `PROGRESS.md`, then the current phase file under `docs/phases/`.

This document is the contract every AI agent (and human) works under while building Alert Hub. Deviations require an explicit note in `HANDOFF.md` under **Decisions**.

---

## 1. Source of truth

| Concern | Authority | Location |
|---|---|---|
| System design, contracts, DB schemas, error codes | `ARCHITECTURE.md` | repo root |
| Development plan (phases, ordering) | `ROADMAP.md` | repo root |
| What is done / in progress | `PROGRESS.md` | repo root |
| Last session context and next actions | `HANDOFF.md` | repo root |
| Per-phase spec, exit criteria | `docs/phases/phase-XX-*.md` | per phase |
| Rules (this file) | `AGENT_RULES.md` | repo root |

**If two documents disagree**, `ARCHITECTURE.md` wins on design; `AGENT_RULES.md` wins on process. Fix the conflict in the same PR that discovers it — never leave contradictory docs behind.

---

## 2. Session start / end ritual

### Start of every session

1. `git status` and `git log --oneline -10` — know what state you're in.
2. Read `HANDOFF.md` (top to bottom).
3. Read `PROGRESS.md` — find the current phase and its open items.
4. Read the current phase file under `docs/phases/`.
5. Confirm with the user which task from the current phase you're picking up.

### End of every session

1. Update `PROGRESS.md` — check off what was completed; add new items discovered.
2. Update `HANDOFF.md` — replace the "Last session" block with what you actually did; write a specific "Next actions" list (verb + file + line, not vague verbs).
3. Commit the doc updates in a separate commit from code changes (`docs: update progress and handoff after <task>`).
4. Push if a remote is configured.

If the session ends mid-task, `HANDOFF.md` **must** describe: (a) the file(s) being edited, (b) the last successful test/build, (c) the exact next command to run.

---

## 3. Phase discipline

- **One phase at a time.** Do not start Phase N+1 until Phase N's exit criteria are green (see the phase file).
- **Exit criteria are boolean.** Every phase file ends with a checklist. All boxes ticked → the phase is done.
- **Test gate before advance.** No advance without: unit tests green, integration tests green, coverage gate met, OpenAPI drift check clean (where applicable), and a manual smoke of the phase's happy path.
- **Vertical slices within a phase.** Prefer end-to-end vertical slices (controller → service → repo → test) over horizontal layers. It's easier to verify.
- **Do not skip ahead.** If you notice a bug in an earlier phase, fix it *in place* and note it in `PROGRESS.md` under "Regressions found & fixed".

---

## 4. Git & GitHub workflow

### Branch model — trunk-based with short-lived feature branches

- `main` is protected. No direct pushes; every change lands via PR.
- Branch naming: `feat/<phase>-<short-slug>`, `fix/<short-slug>`, `chore/<short-slug>`, `docs/<short-slug>`.
  - Example: `feat/phase-01-user-service-crud`, `fix/scheduler-half-open-window`.
- Rebase (not merge) your branch onto `main` before opening a PR. Keep history linear.
- Delete branches after merge.

### Commit messages — Conventional Commits

```
<type>(<scope>): <imperative subject, ≤ 72 chars>

<body — the WHY, wrapped at 72 chars. Reference ADR/spec sections.>

Refs: ARCHITECTURE.md §2.3, ADR-07
```

Types: `feat`, `fix`, `docs`, `test`, `refactor`, `chore`, `build`, `ci`, `perf`, `style`.
Scopes: service names (`user`, `security`, `action`, `metric`, `processor`, `sender-email`, `sender-sms`, `loader`, `evaluation`, `logger`) or `common`, `k8s`, `ci`, `docs`.

**Rules:**
- One logical change per commit. If the diff needs "and" in the subject, split it.
- No commented-out code, no debug prints, no `TODO` without an issue link.
- No secrets, ever. Pre-commit hook must scan (see §7).
- Never use `--no-verify` or `--amend` on pushed commits without user approval.

### Pull requests

- Open a PR as soon as the branch has one meaningful commit, mark `draft` until ready.
- PR title = a Conventional Commit subject.
- PR body template:
  ```
  ## Summary
  - <what changed, 1-3 bullets>

  ## Phase / spec
  Phase XX — <name>. Implements §<section> of ARCHITECTURE.md.

  ## Test plan
  - [ ] `mvn -pl services/<svc> test` passes locally
  - [ ] Integration tests: <list>
  - [ ] Manual smoke: <exact curl commands>

  ## Risk / rollback
  <what could break; how to revert>
  ```
- All CI checks must be green before merge.
- Squash-merge into `main` with a clean subject; the squash commit is what future readers see.

### GitHub hygiene

- One issue per unit of work; link the issue in the PR (`Closes #NN`).
- Labels: `phase-XX`, `type:feat|fix|docs|chore`, `service:<name>`, `blocker`, `needs-decision`.
- CODEOWNERS file protects `ARCHITECTURE.md`, `AGENT_RULES.md`, and `k8s/`.
- Release tags: `vMAJOR.MINOR.PATCH` at the end of a phase that ships something usable.

---

## 5. Testing gates (non-negotiable)

Per phase, the exit criteria include:

| Layer | Tool | Gate |
|---|---|---|
| Unit (service layer) | JUnit 5 + Mockito + AssertJ | **≥ 85% line, ≥ 80% branch** on `**/service/**` (JaCoCo) |
| Unit (mapping/validation) | JUnit 5 parameterised | ≥ 95% |
| Slice (persistence) | `@DataJpaTest` + Testcontainers MySQL | Constraints exercised |
| Slice (web) | `@WebMvcTest` | Every endpoint, incl. 401/403/404 |
| Contract (Feign) | WireMock | Recorded outbound contract |
| Messaging | `@EmbeddedKafka` / Testcontainers Kafka | Producer→topic→consumer, retry, DLQ |
| Cross-cutting (X1–X9 in §5.4.3 of ARCHITECTURE.md) | as-per | Present in every service |
| OpenAPI drift | `diff target/api-docs.yaml docs/api-docs.yaml` | Clean |

**Testcontainers over H2.** MySQL check-constraints and JSON validation do not behave in H2. No H2 for repository tests.

**Clock injection.** Every scheduler, window, and cron test uses an injected `java.time.Clock` fixed with `Clock.fixed(...)`. **No `Thread.sleep` in tests.**

**Definition of Done for a story:**
1. Code compiles clean under `mvn -B verify`.
2. All test layers above pass.
3. Coverage gate met.
4. OpenAPI regenerated and committed (drift check clean).
5. Flyway migration added (never edit an old migration; append `V<n>__desc.sql`).
6. `PROGRESS.md` updated.
7. PR opened, CI green, reviewed (self-review at minimum: read your own diff).

---

## 6. Coding standards

- **Java 21, Spring Boot 3.3.x, Spring Cloud 2023.0.x** (see ARCHITECTURE.md front-matter).
- Package layout **exactly** as §2 of ARCHITECTURE.md (`api`, `domain`, `service`, `repository`, `messaging`, `client`, `config`, `error`). Do not invent new top-level packages.
- Every service has: `Application.java`, `logback-spring.xml`, `application.yml`, `application-k8s.yml`, `application-test.yml`.
- Every controller method: `@Operation`, full `@ApiResponses`, `@PreAuthorize`, DTO with `@Schema` + Jakarta validation. See §5.2 checklist.
- Every domain exception extends `AlertHubException` and carries a stable `errorCode` from Appendix C. **Codes are append-only.**
- No `Instant.now()` inline in production code — inject a `Clock`.
- No `System.out` / `println`. SLF4J only. Log points from §4.3.2 are mandatory where listed.
- No secrets in code, configs, tests, or logs. Recipient values are hashed in log docs (§4.3.2).
- No cross-schema JDBC. Evaluation reads platform via Loader API (ADR-01).
- Metric IDs are `Long`. Public IDs are UUID. Do not conflate (ADR-05).
- Kafka messages carry `messageId` as the idempotency key (ADR-07). Senders dedupe on it.
- All timestamps stored/transported as UTC `Instant` (ADR-08).

---

## 7. Repository hygiene

- `.gitignore` covers: `target/`, `.idea/`, `*.iml`, `.vscode/`, `.env*`, `**/*.log`, `**/generated-sources/`, `k8s/*.secret.yaml`.
- `.editorconfig` present, 4-space indent for Java, 2 for YAML.
- Pre-commit hooks (`pre-commit` framework):
  - `detect-secrets` — block accidental credentials.
  - `trailing-whitespace`, `end-of-file-fixer`.
  - `checkstyle` fast subset.
  - `mvn -B -pl <changed-module> -am compile` where feasible.
- `CODEOWNERS` requires review on: `ARCHITECTURE.md`, `AGENT_RULES.md`, `ROADMAP.md`, `k8s/**`, `.github/workflows/**`.
- `LICENSE`, `README.md`, `CONTRIBUTING.md` created in Phase 0.

---

## 8. CI/CD (GitHub Actions)

Stages (per §5.4.4 of ARCHITECTURE.md):

1. `compile` — `mvn -B clean compile`
2. `unit` — `mvn -B test` (fails under coverage gate)
3. `static` — Checkstyle + SpotBugs + OWASP dependency-check
4. `slice+contract` — `mvn -B verify -Pslice`
5. `integration` — `mvn -B verify -Pintegration` (Testcontainers)
6. `openapi-drift` — diff generated vs committed YAML
7. `image` — `docker build` + Trivy scan (fail on HIGH/CRITICAL)
8. `e2e` — `docker compose up` + REST Assured suite
9. `publish` — push image on `main` only, tagged with commit SHA + phase tag

PR checks required to merge: 1–6. Nightly on `main` runs 7–9.

---

## 9. Documentation obligations

Every PR that changes behavior updates the relevant doc **in the same PR**:

- New endpoint or contract change → OpenAPI regenerated + `docs/api-docs.yaml` refreshed.
- New error code → append to Appendix C table and to the service's error section.
- New env var → append to Appendix B table + ConfigMap/Secret template.
- New Kafka topic or header → append to Appendix A.
- Design decision that diverges from `ARCHITECTURE.md` → append a new ADR row in §1.5 with rationale.

Never update `ARCHITECTURE.md` silently — the architecture doc is a versioned baseline; changes need a commit that explains why.

---

## 10. Safety rules for the agent

- **Never run destructive git commands** (`push --force`, `reset --hard`, `branch -D`, `clean -fd`) without explicit user approval in the current session.
- **Never edit history that has been pushed** without approval.
- **Never commit secrets** — if you find one already committed, stop and tell the user; do not attempt to scrub history yourself.
- **Never bypass pre-commit hooks** (`--no-verify`) to make a commit succeed. Fix the underlying issue.
- **Never edit** `ARCHITECTURE.md` in a way that changes design without a corresponding ADR entry.
- **Do not create files** the user did not ask for (`CHANGELOG.md`, `.envrc`, `Dockerfile.dev`, etc.) unless a phase spec calls for them.
- **When blocked**, stop and record the blocker in `HANDOFF.md`. Do not hack around it.
- **When in doubt**, ask.

---

## 11. Handoff quality bar

A good `HANDOFF.md` lets the next agent be productive in under 5 minutes. Bad handoffs cost hours.

**Bad:** "Worked on user service. Continue tomorrow."
**Good:**
> - Last completed: `UserService.create()` + 6 unit tests. All green (`mvn -pl services/user test`).
> - In progress: `POST /api/v1/users` controller wiring. `UserController.java:34` — need to inject `PasswordEncoder` and finish `@PreAuthorize`.
> - Next: (1) wire controller, (2) add `@WebMvcTest` for 201/400/403, (3) run `mvn -pl services/user verify`, (4) update PROGRESS Phase-1 checklist item "User CRUD REST".
> - Blocker: none.

---

*End of AGENT_RULES.md. Version-controlled — edits require a `docs(rules):` commit and PR review.*

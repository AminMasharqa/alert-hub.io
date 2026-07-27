1# Contributing to Alert Hub

Thanks for your interest. Alert Hub is a specification-driven microservices project — before writing code, please read the two documents that govern it:

1. [`ARCHITECTURE.md`](ARCHITECTURE.md) — the technical specification (contracts, schemas, error codes, ADRs).
2. [`AGENT_RULES.md`](AGENT_RULES.md) — the process rules (git workflow, testing gates, coding standards).

Everything below is a short pointer to what's in those docs.

---

## Where to start

1. Skim [`README.md`](README.md).
2. Read [`AGENT_RULES.md`](AGENT_RULES.md) end to end — it's the contract.
3. Check [`PROGRESS.md`](PROGRESS.md) — find the current phase.
4. Open the corresponding `docs/phases/phase-XX-*.md` — it lists deliverables and exit criteria.
5. If ending mid-task, update [`HANDOFF.md`](HANDOFF.md) so the next contributor is productive in under 5 minutes.

---

## Branching & commits

- Trunk-based. Branch off `main`, keep branches short-lived.
- Naming: `feat/<phase>-<slug>`, `fix/<slug>`, `chore/<slug>`, `docs/<slug>`.
- [Conventional Commits](https://www.conventionalcommits.org/) — see `AGENT_RULES.md §4`.
- Rebase (not merge) on `main` before opening a PR.

## Pull requests

- All merges go through PR — direct pushes to `main` are blocked.
- Use the PR template. Fill the test plan (real commands you ran locally).
- Every CI check must be green.
- One reviewer minimum; `CODEOWNERS` gates the sensitive paths.
- Squash-merge with a clean Conventional Commit subject.

## Testing gates

Non-negotiable, per `AGENT_RULES.md §5`:

- Unit-test coverage ≥ 85% line / 80% branch on `**/service/**` (JaCoCo).
- No H2 for repository tests — use Testcontainers MySQL.
- Inject `Clock`, never `Instant.now()` inline.
- No `Thread.sleep` in tests.
- OpenAPI drift check must pass.

## Definition of Done

A change is done when:
1. Code compiles under `mvn -B verify`.
2. All test layers pass.
3. Coverage gate met.
4. OpenAPI regenerated and committed.
5. Flyway migration appended (never edit an old one).
6. `PROGRESS.md` updated.
7. PR opened, CI green, self-reviewed.

## Reporting issues

- One issue per unit of work.
- Labels: `phase-XX`, `type:feat|fix|docs|chore`, `service:<name>`, `blocker`, `needs-decision`.
- Link the issue in the PR (`Closes #NN`).

## Security

Do not open public issues for security concerns. Email the maintainer instead.

---

Thank you.

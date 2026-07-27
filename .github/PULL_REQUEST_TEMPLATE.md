<!--
    Alert Hub pull-request template.
    See CONTRIBUTING.md and AGENT_RULES.md for the full contract.
-->

## Summary

<!-- 1–3 bullets. What changed and why. Not a description of the diff. -->
-

## Phase / spec reference

Phase **XX** — `<name>`. Implements §<section> of [`ARCHITECTURE.md`](../ARCHITECTURE.md).

Closes #<issue-number>

## Test plan

<!-- The actual commands you ran locally. CI will re-run these; that's not a substitute. -->
- [ ] `mvn -B verify` (or per-module: `mvn -B -pl services/<svc> verify`)
- [ ] Unit tests green
- [ ] Integration tests green (list any Testcontainers involved)
- [ ] Manual smoke (paste the exact curl or command sequence you ran):
  ```
  ```

## Docs updated in this PR

- [ ] `PROGRESS.md` — phase checkbox ticked
- [ ] `HANDOFF.md` — next actions revised (if session is ending)
- [ ] OpenAPI YAML regenerated & committed under `docs/api-docs/` (if endpoints changed)
- [ ] New error code added to `ARCHITECTURE.md` Appendix C (if applicable)
- [ ] New env var added to `ARCHITECTURE.md` Appendix B + ConfigMap template (if applicable)
- [ ] New Kafka topic / header added to `ARCHITECTURE.md` Appendix A (if applicable)
- [ ] ADR row added in `ARCHITECTURE.md` §1.5 (if this diverges from the baseline)

## Risk / rollback

<!-- What could break? How do we revert cleanly? -->
-

## Reviewer checklist

- [ ] Follows package layout in `ARCHITECTURE.md` §2
- [ ] Every controller method has `@Operation`, `@ApiResponses`, `@PreAuthorize`, DTO with `@Schema`
- [ ] Domain exceptions extend `AlertHubException` and use a stable code from Appendix C
- [ ] No `Instant.now()` inline in production code (inject `Clock`)
- [ ] No secrets, no PII (raw email/phone) in code or logs
- [ ] Flyway migration appended (never edits an old one)
- [ ] Coverage gate met on `**/service/**` (≥ 85 % line, ≥ 80 % branch)

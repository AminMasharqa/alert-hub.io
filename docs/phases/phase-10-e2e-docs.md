# Phase 10 — End-to-End Tests + Documentation Freeze

**Goal.** A fresh clone → a green E2E test run against either `docker compose up` or `minikube`. Docs are complete enough for a new engineer to onboard alone. Cut `v1.0.0`.

**Depends on.** Phase 9 (K8s deployment works).
**Blocks.** Nothing — this is the release phase.
**Reference.** `ARCHITECTURE.md` §6.3 Phase 10, all appendices, `AGENT_RULES.md`.

---

## Scope

1. E2E test suite (`e2e/`) using REST Assured that runs the full §6.3 Phase 10 flow:
   - login
   - trigger scan
   - confirm watermark
   - create metric
   - create action
   - manual trigger
   - run evaluation (all 3 endpoints)
   - fetch centralised trace and assert cross-service chain
2. Docker Compose stack (`docker-compose.e2e.yml`) that stands up all 10 services + backing services for local E2E. Used by CI.
3. GitHub Actions E2E job that runs the suite against `docker-compose.e2e.yml` on every `main` push.
4. `README.md` finalised:
   - What is Alert Hub (1-paragraph elevator)
   - Architecture diagram (link to `ARCHITECTURE.md`)
   - Quickstart (Docker Compose)
   - Quickstart (Minikube)
   - Development workflow (link to `AGENT_RULES.md`, `PROGRESS.md`, `docs/phases/`)
   - Test / build commands
   - License
5. Runbook (`docs/runbooks/oncall.md`) covering every row of §6.4 troubleshooting table with resolution steps.
6. Resolve or ticket every Appendix E **OPEN** item:
   - E3 `run_on_time = 24:00` — decision + code confirms
   - E8 project-scoped metrics — decision + code confirms
   - E16 `platformInformation` retention — decision + partition/archive job
7. Regenerate all 10 OpenAPI YAMLs one final time; CI drift check must be clean.
8. `v1.0.0` tag + GitHub Release with changelog auto-generated from PR titles since `v0.0.0`.

---

## Deliverables

```
e2e/
  pom.xml
  src/test/java/com/alerthub/e2e/
    AlertHubE2E.java             (REST Assured, one @Test per scenario)
    scenarios/
      HappyPathScenario.java
      MetricInUseScenario.java
      InvalidTokenScenario.java
      EvaluationEmptyWindowScenario.java
docker-compose.e2e.yml
.github/workflows/e2e.yml
README.md                        (finalised)
docs/runbooks/oncall.md
docs/api-docs/*.yaml             (all 10, final versions)
CHANGELOG.md                     (v1.0.0)
```

---

## Design notes

- **REST Assured over ad-hoc bash.** Same E2E script that CI runs, engineers can run locally in the same repo, IDE-runnable.
- **Failure scenarios matter as much as the happy path.** Include: invalid token → 401, missing permission → 403, metric-in-use delete → 409, evaluation for unknown developer → 404.
- **Docker Compose for CI.** Minikube in CI is heavier and slower than compose; compose is enough for functional E2E. Keep Minikube for manual verification of §6 manifests.
- **Runbook is a living doc** — new incidents get appended there in the same PR that fixes them.

---

## Manual acceptance

```bash
# 1. Fresh clone
git clone <repo> alert-hub-check
cd alert-hub-check

# 2. Local E2E via compose
docker compose -f docker-compose.e2e.yml up -d --build
mvn -pl e2e verify
# Expect: 0 failures, 0 errors, all scenarios green

# 3. K8s E2E
scripts/deploy-minikube.sh
E2E_BASE_URL=http://alerthub.local mvn -pl e2e verify

# 4. Docs onboarding check — can a new engineer:
#    - Read README → get first curl working in < 15 minutes?
#    - Read AGENT_RULES + a phase file → make a small change and open a PR?
```

---

## Verification log
_(Append actual runs.)_

---

## Exit criteria

- [ ] E2E suite committed and runs green locally against docker compose
- [ ] E2E CI job green on `main`
- [ ] `docker-compose.e2e.yml` boots all 10 services + backing services healthy
- [ ] Minikube E2E green (same tests, different `E2E_BASE_URL`)
- [ ] Every §6.3 Phase 10 curl command reproduced in REST Assured
- [ ] `README.md` finalised with quickstart, architecture summary, dev workflow links
- [ ] `docs/runbooks/oncall.md` covers §6.4 table
- [ ] All Appendix E `OPEN` items either resolved (with ADR row) or converted to GitHub issues
- [ ] All 10 OpenAPI YAMLs regenerated; drift check clean
- [ ] CHANGELOG.md prepared for v1.0.0 (auto-gen from PR titles acceptable)
- [ ] Tag `v1.0.0` created; GitHub Release published
- [ ] PROGRESS.md fully checked through Phase 10; HANDOFF cleared for maintenance mode

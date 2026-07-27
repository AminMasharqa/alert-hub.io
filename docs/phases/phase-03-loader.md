# Phase 3 — Loader Service

**Goal.** Provider files under `/data/{provider}/` are ingested, normalised, deduped, and persisted into `platformInformation`. A count API is available for Processor and analytics endpoints are ready for Evaluation.

**Depends on.** Phase 0 (infra), Phase 1 (auth).
**Blocks.** Phase 5 (Processor needs count API), Phase 7 (Evaluation reads via Loader).
**Reference.** `ARCHITECTURE.md` §2.1, §3.1, Appendix D.

---

## Scope

1. Flyway V1: `platform_information` + `scan_ledger` per §2.1.2.
2. `ProviderFileName` parser (§3.1.2) — strict, rejects `2024_02_30`.
3. `ValueNormalizer` implementing rules N1–N10 (§3.1.5).
4. Provider record mappers using `ProviderKeys` constants (§3.1.4). **Preserve upstream misspellings** `devloper_id`, `currant_sprint`.
5. `ScanOrchestrator` per §3.1.3, per-provider distributed lock (Redis, or MySQL row lock as fallback).
6. `HourlyScanScheduler` (§3.1.6) — cron `0 0 * * * *`.
7. Endpoints per §2.1.3, including `POST /platform-information/count` and the three analytics endpoints.
8. Fixture generator (Appendix D) usable from `dev/generate_fixtures.py`.
9. Domain exceptions from §2.1.4 with `LDR-*` codes.

---

## Deliverables

```
services/loader/
  src/main/resources/db/migration/V1__init.sql
  src/main/java/com/alerthub/loader/
    api/               ScanController, PlatformInformationController, AnalyticsController
    domain/            Provider, LabelEnum, PlatformInformation, ScanLedger, exceptions
    service/           ProviderFileName, ValueNormalizer, RecordMapper, IngestionService, ScanOrchestrator, FileSystemPort
    repository/        PlatformInformationRepository, ScanLedgerRepository
    scheduler/         HourlyScanScheduler
    config/            LoaderConfig, LockConfig, SecurityConfig
  src/test/...        unit + Testcontainers integration + fixtures
dev/generate_fixtures.py                (Appendix D verbatim)
docs/api-docs/loader.yaml
```

---

## Design notes

- **Watermark rule.** `MAX(file_timestamp) WHERE status='SUCCESS'`. Files are processed **oldest first** so watermark advances monotonically.
- **Per-file failure isolation.** One malformed file is `SKIPPED`/`FAILED` in the ledger; the scan continues with the rest.
- **`scan_timestamp`.** Always `scanStartedAt` for the entire scan (spec note 2). Never taken from the file.
- **Dedup.** `uk_platform_dedup (source_file, row_hash)`. `INSERT IGNORE` on batch inserts.
- **`FileSystemPort` interface.** Enables in-memory unit tests without temp directories.
- **Distributed lock.** Redis `SETNX alerthub:loader:lock:{provider}` with 15 min TTL. If Redis unavailable, fall back to `SELECT ... FOR UPDATE NOWAIT` on a row in `scan_lock` table.
- **Numeric normalisation** (rule N1). NULL/blank/`"null"`/whitespace → `0`.
- **String normalisation** (rules N4–N9). NFKC, trim, collapse whitespace, null-tokens → `NULL`, over-length → truncate with WARN.
- **Analytics endpoints.** SQL bodies match §4.1.1–§4.1.3 exactly. Callable by Evaluation service in Phase 7.

---

## Tests (mandatory)

From §2.1.5 plus X1–X9. Highlights:

- Filename `jira_2024_08_22T13_30_00` → parsed OK.
- Filename `jira_2024_13_45T99_99_99` → `MalformedFileNameException`.
- File older than watermark → `SKIPPED`, zero writes.
- ClickUp record `day: null` → `task_point = 0`.
- GitHub `label: ""` → `label = NULL`, row still persisted.
- ClickUp `worker_id` → mapped to `developer_id`.
- Same file scanned twice → second run inserts 0 rows.
- Every persisted row has `scan_timestamp = scanStartedAt` (not file timestamp).
- Integration: Testcontainers MySQL + `@TempDir` + generated fixtures → full ingest + count query + watermark verified.

---

## Manual smoke

```bash
# Generate fixtures
python dev/generate_fixtures.py --root ./data --hours 3 --records 50 --seed 42

# Bring loader up
mvn -pl services/loader spring-boot:run

# Manual scan
TOKEN=$(./scripts/login.sh admin admin1234)
curl -s -X POST http://localhost:8081/api/v1/loader/scan \
  -H "Authorization: Bearer $TOKEN" | jq .

# Watermark
curl -s http://localhost:8081/api/v1/loader/scans/watermark \
  -H "Authorization: Bearer $TOKEN" | jq .

# Count query used by Processor
curl -s -X POST http://localhost:8081/api/v1/platform-information/count \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"label":"bug","timeFrameHours":12,"asOf":"2026-07-27T09:30:00Z"}' | jq .
```

---

## Verification log
_(Append actual runs.)_

---

## Exit criteria

- [ ] Loader builds green
- [ ] Flyway V1 idempotent
- [ ] `ProviderFileName` handles the 8 filename edge cases in §2.1.5
- [ ] `ValueNormalizer` covered ≥ 95% by parameterised tests
- [ ] Ingestion is idempotent (second scan of same file = 0 new rows)
- [ ] Watermark advances only on `SUCCESS`
- [ ] `POST /platform-information/count` returns correct counts against fixture data
- [ ] Analytics endpoints return valid JSON with fixture data
- [ ] `HourlyScanScheduler` runs on the hour with correct cron
- [ ] Cross-cutting X1–X9 present
- [ ] OpenAPI YAML committed
- [ ] Manual smoke recorded
- [ ] PROGRESS Phase 3 checked; tag `v0.3.0`; HANDOFF prepared for Phase 4

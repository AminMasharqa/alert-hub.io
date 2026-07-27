# Phase 2 — Metric Service

**Goal.** A definitions registry for `(label, threshold, timeFrameHours)` triples that Action will reference and Processor will consume.

**Depends on.** Phase 1 (JWT + Feign patterns).
**Blocks.** Phase 4 (Action needs metric existence check).
**Reference.** `ARCHITECTURE.md` §2.4.

---

## Scope

1. Flyway V1: `metric` table per §2.4.2, including `CHECK` constraints and seeded rows 1/2/3.
2. CRUD endpoints per §2.4.3.
3. `POST /metrics/batch` — Processor's hot path. Returns `missingIds` instead of 404.
4. `GET /metrics/labels` — hard-coded 9 labels + descriptions.
5. Soft-delete guarded by `MetricInUseException` (checks Action service via Feign).
6. Domain exceptions from §2.4.4 with `MTR-*` codes.
7. Full test suite per §2.4.5 + cross-cutting X1–X9.

---

## Deliverables

```
services/metric/
  src/main/resources/db/migration/V1__init.sql   (metric + seed rows)
  src/main/java/com/alerthub/metric/
    api/               MetricController, DTOs
    domain/            Metric entity, Label enum, exceptions
    service/           MetricService, InUseGuard
    repository/        MetricRepository
    client/            ActionClient (Feign, for InUseGuard)
    config/            SecurityConfig, FeignConfig
  src/test/java/...   unit, @DataJpaTest, @WebMvcTest, WireMock
docs/api-docs/metric.yaml
```

---

## Design notes

- **`batch` returns `missingIds`, not 404.** Processor needs to distinguish "deleted metric" from "Metric service is down" to route errors correctly (§2.4.3).
- **`InUseGuard`** — before soft-delete, Feign `GET /api/v1/actions?metricId={id}&isDeleted=false` (or a dedicated `HEAD /api/v1/actions/references/{metricId}`). If any live action references the metric, throw `MetricInUseException` (`MTR-409-002`). The endpoint on Action side is added in Phase 4; for Phase 2 we mock the client and verify contract via WireMock, and add a `@Profile("!with-action")` bypass for local dev.
- **Public ID (ADR-05).** `id BIGINT` is what conditions store; `public_id CHAR(36)` for external references.

---

## Tests (mandatory)

From §2.4.5 plus X1–X9. Highlights:

- `timeFrameHours = 0 / 25` → `TimeFrameOutOfRangeException` (`MTR-400-003`).
- `threshold = 0` → `InvalidThresholdException`.
- `label = "criticalbug"` → `InvalidLabelException` listing valid values.
- Delete referenced metric → `MetricInUseException`.
- Batch `[1, 999]` → `metrics.size() == 1`, `missingIds == [999]`, HTTP 200.
- Duplicate name same user → `DuplicateMetricNameException`. Different user → accepted.
- `@DataJpaTest` on Testcontainers MySQL proves `CHECK` constraints (not H2).

---

## Manual smoke

```bash
TOKEN=$(./scripts/login.sh admin admin1234)

# Seed row check
curl -s http://localhost:8084/api/v1/metrics/1 -H "Authorization: Bearer $TOKEN" | jq .

# Create
curl -s -X POST http://localhost:8084/api/v1/metrics \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"name":"my_bug","label":"bug","threshold":5,"timeFrameHours":6}' | jq .

# Batch
curl -s -X POST http://localhost:8084/api/v1/metrics/batch \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"ids":[1,2,3,999]}' | jq .
# missingIds should include 999
```

---

## Verification log
_(Append actual runs.)_

---

## Exit criteria

- [ ] Metric service builds green
- [ ] Seeded rows 1, 2, 3 present after Flyway
- [ ] Unit coverage ≥ 85% line / 80% branch on service layer
- [ ] `@DataJpaTest` against Testcontainers MySQL exercises `CHECK` constraints
- [ ] `POST /metrics/batch` behaves per §2.4.3 (`missingIds` populated)
- [ ] `MetricInUseException` returns `MTR-409-002` when a live action references the metric
- [ ] Cross-cutting X1–X9 present
- [ ] OpenAPI YAML committed
- [ ] Manual smoke recorded
- [ ] PROGRESS Phase 2 checked; tag `v0.2.0`; HANDOFF prepared for Phase 3

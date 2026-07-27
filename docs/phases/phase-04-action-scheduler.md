# Phase 4 — Action Service + 30-min Job Scheduler

**Goal.** Managers can define alert actions; a scheduler publishes due actions to Kafka every 30 minutes; manual trigger works end-to-end.

**Depends on.** Phase 2 (Metric — for existence check).
**Blocks.** Phase 5 (Processor consumes the jobs topic).
**Reference.** `ARCHITECTURE.md` §2.3, §3.2.7.

---

## Scope

1. Flyway V1: `action` + `action_dispatch_log` per §2.3.2, including all `CHECK` constraints.
2. CRUD endpoints per §2.3.3, soft-delete, `PATCH .../enabled`.
3. Condition validator implementing C1–C8 (§3.2.2). Reusable component (also used by Processor at read time).
4. Feign to Metric with Resilience4j circuit breaker → `MetricNotFoundException` (`ACT-422-001`) and `MetricServiceUnavailableException` (`ACT-503-001`).
5. Recipient validation: email for `EMAIL`, E.164 for `SMS`.
6. `POST /actions/{id}/trigger` → dispatches JobMessage with `bypassConditions=true` (respects `is_enabled` and `is_deleted`; deleted returns `ACT-410-001`).
7. `ActionJobScheduler` per §3.2.7. Injected `Clock`. Half-open window `[tickStart, tickEnd)`.
8. Kafka producer to `alerthub.jobs`, key = `actionId`. Message shape per §2.5.4.
9. Multi-replica safety via `uk_dispatch_idempotency (action_id, scheduled_for)`.
10. Cross-cutting X1–X9.

---

## Deliverables

```
services/action/
  src/main/resources/db/migration/V1__init.sql
  src/main/java/com/alerthub/action/
    api/               ActionController, DTOs
    domain/            Action, ActionType, RunDay, ConditionMatrix, exceptions, ConditionValidator
    service/           ActionService, ActionDispatchService, RecipientValidator
    repository/        ActionRepository, DispatchLogRepository
    client/            MetricClient (Feign)
    messaging/         JobMessage, JobMessageProducer
    scheduler/         ActionJobScheduler
    config/            SecurityConfig, KafkaConfig, FeignConfig, ResilienceConfig, ClockConfig
  src/test/...        unit + @EmbeddedKafka + Testcontainers MySQL
docs/api-docs/action.yaml
```

---

## Design notes

- **`ConditionValidator`** is a pure function. Lives in `domain/` so Processor can reuse it. Also stored in `common/` if we prefer — but keeping it in Action avoids a circular dep.
- **Metric existence check** on create/update: single `POST /metrics/batch` call, expect `missingIds` empty; otherwise `ACT-422-001` with the missing IDs in `details`.
- **Half-open window.** `[tickStart, tickEnd)` — `14:30` action fires on the 14:30 tick only, never at 14:00.
- **`bypassConditions`** in JobMessage — Processor short-circuits DNF to `true` when this is set.
- **`last_run`** updated only on successful Kafka ack (not on send attempt).
- **Optimistic locking** with `@Version`; conflicts → `ACT-409-002`.
- **Ownership check** (§3.3.5). Non-admin cannot modify another user's action.

---

## Tests (mandatory)

From §2.3.5 plus X1–X9. Highlights:

- `runOnTime = "14:15"` → `InvalidRunTimeException`.
- `condition = []` or `[[]]` or `[[1,"x"]]` → `InvalidConditionMatrixException`.
- Metric 99 missing on create → `MetricNotFoundException`, nothing persisted.
- `actionType = SMS` + `to = "email@x.com"` → `RecipientFormatException`.
- Toggling `is_enabled` refreshes `last_update`.
- Scheduler tick at 14:00 Sunday → publishes SUNDAY 14:00 + ALL 14:00 actions.
- Scheduler tick with `is_enabled = false` → no publish.
- **Two scheduler replicas, same tick → exactly one Kafka record**, loser catches `DataIntegrityViolationException`. Use `@EmbeddedKafka` and two `ActionJobScheduler` beans in the test.
- `@Clock.fixed(...)` for all scheduler tests. No `Thread.sleep`.

---

## Manual smoke

```bash
TOKEN=$(./scripts/login.sh admin admin1234)

# Create action for the *next* half-hour boundary
NEXT_TICK=$(date -u -d '+30 minutes' +'%H:%M' | awk -F: '{m=($2<30?"00":"30"); h=($2<30?$1:sprintf("%02d",$1+1)%24); print h":"m}')
curl -s -X POST http://localhost:8083/api/v1/actions \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"name\":\"smoke\",\"condition\":[[1]],\"to\":\"ameen@gmail.com\",\"actionType\":\"EMAIL\",\"runOnTime\":\"$NEXT_TICK\",\"runOnDay\":\"ALL\",\"message\":\"hi\",\"isEnabled\":true}" | jq .

# Watch the jobs topic
kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic alerthub.jobs --from-beginning

# Manual trigger (bypasses schedule + conditions)
curl -s -X POST http://localhost:8083/api/v1/actions/1/trigger \
  -H "Authorization: Bearer $TOKEN" | jq .
```

---

## Verification log
_(Append actual runs.)_

---

## Exit criteria

- [ ] Action service builds green
- [ ] Flyway V1 idempotent; CHECK constraints exercised on Testcontainers MySQL
- [ ] `ConditionValidator` C1–C8 covered ≥ 95%
- [ ] Metric existence check via Feign works and circuit-breaks correctly
- [ ] `ActionJobScheduler` uses injected `Clock`; no `Thread.sleep` in tests
- [ ] Half-open window semantics verified by test
- [ ] Multi-replica idempotency proven by test
- [ ] Manual trigger produces JobMessage with `bypassConditions=true`
- [ ] `last_run` updates on Kafka ack, not before
- [ ] Ownership check enforced on mutations (`SEC-403-003`)
- [ ] Cross-cutting X1–X9 present
- [ ] OpenAPI YAML committed
- [ ] Manual smoke recorded
- [ ] PROGRESS Phase 4 checked; tag `v0.4.0`; HANDOFF prepared for Phase 5

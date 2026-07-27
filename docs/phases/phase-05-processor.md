# Phase 5 — Processor Service (DNF Condition Engine)

**Goal.** Jobs from `alerthub.jobs` are evaluated against `platformInformation`. Satisfied conditions produce notifications on the correct topic. Short-circuit and memoisation are provably correct.

**Depends on.** Phase 3 (Loader count API), Phase 4 (jobs topic).
**Blocks.** Phase 6 (senders consume the notification topics).
**Reference.** `ARCHITECTURE.md` §2.5, §3.2.

---

## Scope

1. Stateless service. No DB. Two in-memory stores: `metricDefinitionCache` (Caffeine, 60 s TTL) + request-scoped `countMemo`.
2. Kafka consumer for `alerthub.jobs`:
   - group `alerthub-processor`
   - `enable-auto-commit=false`, `MANUAL_IMMEDIATE`
   - `isolation.level=read_committed`
   - key=`actionId` (per-action ordering)
3. `ConditionEvaluationService` implementing §3.2.4 pseudocode exactly (see §3.2.5 reference impl).
4. Feign clients:
   - `MetricClient` → `POST /metrics/batch`
   - `PlatformInformationClient` → `POST /platform-information/count`
5. Notification producer to `alerthub.notifications.email` OR `.sms` per `actionType`. Message shape per §2.5.4. `messageId` propagated unchanged.
6. `DefaultErrorHandler` with exponential backoff (1/2/4/8 s, 4 attempts) for transient; `addNotRetryableExceptions` for deterministic → straight to `alerthub.jobs.DLT`.
7. `POST /processor/evaluate` — synchronous, side-effect-free dry run returning full `groups` breakdown (§2.5.3).
8. `GET /processor/health/consumer` — lag + assignment.
9. Domain exceptions from §2.5.5 with `PRC-*` codes.

---

## Deliverables

```
services/processor/
  src/main/java/com/alerthub/processor/
    api/               ProcessorController (dry-run + health)
    domain/            ConditionMatrix, MetricDefinition, EvaluationTrace, exceptions
    service/           ConditionEvaluationService, EvaluationOrchestrator
    client/            MetricClient, PlatformInformationClient
    messaging/         JobMessageConsumer, NotificationProducer, MessageDTOs
    config/            KafkaConfig (consumer+producer), FeignConfig, ResilienceConfig, CaffeineConfig
  src/test/...        unit + @EmbeddedKafka + WireMock
docs/api-docs/processor.yaml
```

---

## Design notes

- **`asOf` = `scheduledFor`** from the JobMessage, **not** `Instant.now()`. Consumer lag must not shift the analysis window.
- **Memoisation.** Key = `(label, timeFrameHours)`. `[[1,1],[1]]` → **1 count query**. This is asserted in tests via `Mockito.verify(times(1))`.
- **Short-circuits.**
  - AND: `break` on first unsatisfied metric.
  - OR: `return true` on first satisfied group. Later groups omitted from the dry-run `groups` response (documented).
- **`bypassConditions=true`.** Skip evaluation entirely; produce notification. Zero count queries.
- **DLQ topology.** `alerthub.jobs.DLT` for deterministic failures. Retries land back on the main topic per Spring Kafka's `DefaultErrorHandler` behavior with a `DeadLetterPublishingRecoverer` fallback.
- **`messageId` propagation.** UUIDv5 per ADR-07; senders dedupe on it.
- **Idempotency.** Duplicate job `messageId` — Processor re-evaluates (cheap, memoised), sender dedupes on the second notification.

---

## Tests (mandatory)

From §2.5.6 plus X1–X9. Highlights (all with mocked `MetricClient`/`PlatformInformationClient`):

- `[[1,2],[3]]`, m1 ✓ m2 ✓ → result `true`; group 1 short-circuits; group 2 never evaluated.
- `[[1,2],[3]]`, m1 ✓ m2 ✗ m3 ✓ → result `true`; exactly 3 count queries.
- `[[1,2],[3]]`, all ✗ → result `false`; **zero** Kafka records produced.
- `[[1,1]]` → true iff m1 ✓; exactly **1** count query.
- `[[1],[1]]` → 1 count query.
- Metric 99 missing → `MetricNotFoundException`, record → DLQ, no notification.
- `bypassConditions=true` → notification produced, zero count queries.
- `actionType=SMS` → record lands on `notifications.sms` only.
- Loader returns 503 → retried 4×, then `PlatformDataUnavailableException`.
- Duplicate job `messageId` → second evaluation runs (senders dedupe).
- §3.2.6 truth table asserted end-to-end (5 cases; each asserts result AND count query count).

---

## Manual smoke

```bash
# With Action, Loader, Metric all running (or use their Testcontainers alternatives)
TOKEN=$(./scripts/login.sh admin admin1234)

# Dry run
curl -s -X POST http://localhost:8085/api/v1/processor/evaluate \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"condition":[[1,2],[3]],"asOf":"2026-07-27T09:30:00Z","dryRun":true}' | jq .

# Watch the notification topic
kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic alerthub.notifications.email --from-beginning
```

Trigger the manual action from Phase 4; observe a NotificationMessage appear on the email topic within seconds.

---

## Verification log
_(Append actual runs.)_

---

## Exit criteria

- [ ] Processor builds green
- [ ] `ConditionEvaluationService` matches §3.2.5 reference implementation
- [ ] All 5 rows of §3.2.6 truth table pass (result + query count asserted)
- [ ] Kafka retry + DLQ behavior verified with `@EmbeddedKafka`
- [ ] Deterministic exceptions go straight to DLQ (no retry)
- [ ] `messageId` propagated unchanged from job → notification
- [ ] `POST /processor/evaluate` returns full trace matching §2.5.3 example
- [ ] Cross-cutting X1–X9 present
- [ ] OpenAPI YAML committed
- [ ] Manual end-to-end: action → scheduler → processor → notification topic observed
- [ ] PROGRESS Phase 5 checked; tag `v0.5.0`; HANDOFF prepared for Phase 6

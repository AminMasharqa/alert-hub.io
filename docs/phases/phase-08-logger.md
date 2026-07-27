# Phase 8 — Logger Service + Centralised Logging

**Goal.** All services emit structured log events through Kafka; Logger persists them to MongoDB with the schema, indexes, and TTL from §2.10.2. Operators can query cross-service traces.

**Depends on.** Phase 6 (needs the retry/DLQ patterns validated).
**Blocks.** Phase 9 (K8s wiring wants central logging working locally first).
**Reference.** `ARCHITECTURE.md` §2.10, §4.3.

---

## Scope

### Every service (wiring)

- `common/logback-spring.xml` (from Phase 0) already defines `CONSOLE` + `ASYNC_KAFKA` appenders.
- Confirm every service's `application.yml` sets `spring.application.name` and picks up `KAFKA_BOOTSTRAP_SERVERS`.
- Confirm the mandatory log points from §4.3.2 are present and emit the required MDC keys.
- Confirm `traceId` propagation: HTTP filter generates it at edge, Feign forwards `X-Trace-Id`, Kafka producer/consumer set/read the `traceId` header.

### Logger Service (`services/logger`)

1. MongoDB collection `alerthub_logs.logs` created with validator + indexes + TTL per §2.10.2. Use `mongo-init.js` on first boot or Mongock migration.
2. Kafka consumer on `alerthub.logs`, group `alerthub-logger`, key = `serviceName`. Bulk write in batches of 500.
3. Quarantine: malformed events → `logs_quarantine` (retain raw bytes), ack. Never drop silently.
4. Endpoints per §2.10.3:
   - `POST /api/v1/logs` — HTTP fallback ingest
   - `GET /api/v1/logs` — paged query with filters
   - `GET /api/v1/logs/{id}` — single doc
   - `GET /api/v1/logs/trace/{traceId}` — cross-service trace
   - `GET /api/v1/logs/stats` — counts by service/level
5. Exceptions from §2.10.4 (`LOG-*` codes).
6. Minimum test suite from §2.10.5.

---

## Deliverables

```
services/logger/
  src/main/java/com/alerthub/logger/
    api/               LogController, StatsController
    domain/            LogEvent, ContextMap, exceptions
    service/           IngestService, QueryService, QuarantineService
    repository/        LogRepository (Spring Data Mongo)
    messaging/         LogEventConsumer
    config/            MongoConfig, KafkaConfig, IndexConfig (creates TTL + composite indexes on startup)
  src/main/resources/mongo/schema.js       (collection validator + indexes)
  src/test/...        Testcontainers Mongo + @EmbeddedKafka
docs/api-docs/logger.yaml
```

(No new schema in existing services; only confirmation + wiring tests.)

---

## Design notes

- **AsyncAppender `neverBlock=true`, `discardingThreshold=0`, `queueSize=8192`** — logging must not backpressure business traffic. When Kafka is slow, log events are dropped, not queued (§4.3.3).
- **`org.apache.kafka` pinned to WARN** in `logback-spring.xml` — a debug-logging Kafka client through a Kafka appender is a log feedback loop.
- **Producer config for the log appender:** `acks=1`, `linger=50ms`, `compression=snappy`, `max.block.ms=1000` — never stall the log thread.
- **Quarantine over drop.** Malformed events go to `logs_quarantine` with raw payload. A log the system couldn't parse is itself a signal.
- **TTL 30 days** on `timestamp`. Cap unbounded growth for a Minikube-sized cluster.
- **Recipient hashing** — reconfirmed here: no raw email/phone in log documents (§4.3.2).

---

## Tests (mandatory)

From §2.10.5 plus cross-cutting where applicable (Logger is exempt from most, per spec, but §2.10.5 minimum is required):

- Well-formed event → doc persisted, `receivedAt` set server-side.
- Missing `logLevel` → quarantined, offset still committed.
- Mongo unavailable → offset NOT committed, container paused.
- 10 000-event burst → batches of 500, under latency budget.
- TTL index present (verified via `getIndexes()`).
- **End-to-end trace test:** trigger an action manually through the Action service; then `GET /api/v1/logs/trace/{traceId}` returns log lines from Action, Processor, Sender in timestamp order — matching the §4.3.5 example.

---

## Manual smoke

```bash
# Start all services (or use docker compose profile)
# Trigger one action manually (Phase 4 smoke)
TOKEN=$(./scripts/login.sh admin admin1234)
curl -s -X POST http://localhost:8083/api/v1/actions/1/trigger \
  -H "Authorization: Bearer $TOKEN" | jq .

# Pull the traceId of the produced job
TRACE=$(curl -s "http://localhost:8090/api/v1/logs?serviceName=action&size=1" \
  -H "Authorization: Bearer $TOKEN" | jq -r '.content[0].traceId')

# Full cross-service story
curl -s "http://localhost:8090/api/v1/logs/trace/$TRACE" \
  -H "Authorization: Bearer $TOKEN" | jq '.[].serviceName, .[].message'
```

---

## Verification log
_(Append actual runs.)_

---

## Exit criteria

- [ ] Logger service builds green
- [ ] Mongo collection created with validator + 6 indexes + TTL on startup
- [ ] Kafka appender wired in all 9 emitting services; confirmed by log docs from each
- [ ] Mandatory log points from §4.3.2 present (Processor, Senders)
- [ ] Quarantine branch verified by test
- [ ] Consumer pauses (not drops) on Mongo unavailability
- [ ] `GET /logs/trace/{traceId}` returns cross-service chain
- [ ] No raw recipient PII in log documents (assertion in Sender tests)
- [ ] Manual E2E trace recorded
- [ ] OpenAPI YAML committed
- [ ] PROGRESS Phase 8 checked; tag `v0.8.0`; HANDOFF prepared for Phase 9

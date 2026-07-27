# Phase 6 — Sender Email + Sender SMS

**Goal.** Notifications on `alerthub.notifications.email` and `.sms` are delivered exactly once (effectively) to the recipient, with retry, DLQ, and circuit-breaker protection.

**Depends on.** Phase 5 (Processor produces notifications).
**Blocks.** Phase 7 (Evaluation uses the email sender for reports).
**Reference.** `ARCHITECTURE.md` §2.6, §2.7, §4.2.

---

## Scope

### Sender Email (`services/sender-email`)

1. Kafka consumer on `alerthub.notifications.email`, group `alerthub-sender-email`, `MANUAL_IMMEDIATE`, `read_committed`.
2. `JavaMailSender` (SMTP) with subject/body rendering per §2.6.3.
3. Idempotency cache: Caffeine L1 + Redis L2 (`SETNX alerthub:sent:email:{messageId}` 24 h TTL).
4. Retry (5×, backoff) for transient SMTP; DLQ for permanent.
5. Circuit breaker (Resilience4j) around SMTP; container pause on `SmtpAuthenticationException`.
6. `POST /senders/email/test` (admin) + `GET /senders/email/status`.
7. Exceptions from §2.6.4 with `EML-*` codes.

### Sender SMS (`services/sender-sms`)

1. Same consumer skeleton on `alerthub.notifications.sms`.
2. `SmsGatewayPort` interface + `TwilioGateway` adapter + `LoggingSmsGateway` no-op (default in local/test profiles).
3. `libphonenumber` normalisation (`0509999999` → `+972509999999` per configured region).
4. Segment counting (long body → multiple segments) reported in the log.
5. Same idempotency + retry + DLQ + circuit breaker patterns.
6. Exceptions from §2.7.4 with `SMS-*` codes.

---

## Deliverables

```
services/sender-email/
  src/main/java/com/alerthub/email/
    api/               EmailTestController, StatusController
    domain/            NotificationMessage, exceptions
    messaging/         NotificationConsumer, IdempotencyStore, EmailRenderer
    smtp/              SmtpDispatcher
    config/            KafkaConfig, MailConfig, ResilienceConfig, RedisConfig
  src/test/...        unit + @EmbeddedKafka + GreenMail

services/sender-sms/
  src/main/java/com/alerthub/sms/
    api/               SmsTestController, StatusController
    domain/            NotificationMessage, exceptions, PhoneNumberNormalizer
    messaging/         NotificationConsumer, IdempotencyStore
    gateway/           SmsGatewayPort, TwilioGateway, LoggingSmsGateway, SmsDispatchResult
    config/            KafkaConfig, ResilienceConfig, RedisConfig
  src/test/...        unit + @EmbeddedKafka + WireMock (Twilio contract)
```

---

## Design notes

- **Send → markSent → ack** — ordering matters (§4.2). Ack before send loses messages; markSent before send loses legitimate retries. A crash between send and markSent can cause at most one duplicate — accepted trade-off (duplicate < missed).
- **`neverBlock=true`** on the AsyncAppender (§4.3.3) — logging must not backpressure business traffic.
- **Recipient hashing** in logs — `SHA-256(recipient + pepper)` truncated to 16 hex chars. No raw email/phone in log documents.
- **SMTP transient vs permanent** — `MailSendException` with a permanent code (5xx) is `SmtpPermanentException` → DLQ. Transient (4xx, network) → retry.
- **Twilio 429** — respect `Retry-After` header; pause the container until then.
- **Local dev.** Use MailHog (port 1025) for SMTP + `LoggingSmsGateway` for SMS. No provider credentials required.

---

## Tests (mandatory)

From §2.6.5 + §2.7.5 + X1–X9. Highlights:

- Valid EMAIL message → 1 SMTP send, offset committed, INFO log `status=SUCCESS`.
- SMTP transient throws → 5 attempts, offset NOT committed until success.
- SMTP permanent 550 → 1 attempt, DLQ, ERROR log.
- Same `messageId` twice → exactly 1 SMTP send.
- Malformed recipient → DLQ before SMTP call.
- `to = "0509999999"` (SMS) → normalised to `+972509999999`.
- Gateway HTTP 429 → container paused, retried after header interval.
- Consumer restart mid-batch → no message lost, at most one duplicate suppressed by cache.
- GreenMail integration for Email; WireMock for SMS gateway (incl. 429 + `Retry-After`).

---

## Manual smoke

```bash
# Local: MailHog on http://localhost:8025
docker compose -f docker-compose.dev.yml up -d mailhog

# Start both senders
mvn -pl services/sender-email spring-boot:run
mvn -pl services/sender-sms spring-boot:run

# Trigger action from Phase 4 (EMAIL) → check MailHog UI
open http://localhost:8025

# SMS goes to LoggingSmsGateway; check logs
kubectl -n alerthub logs -f deployment/sender-sms-service
```

Duplicate test:

```bash
# Manually produce the same message twice
kafka-console-producer.sh --bootstrap-server localhost:9092 \
  --topic alerthub.notifications.email <<EOF
{"messageId":"dup-test-1","actionId":1,"recipient":"a@b.com","channel":"EMAIL","subject":"x","body":"y","evaluatedAt":"2026-07-27T00:00:00Z","traceId":"x"}
{"messageId":"dup-test-1","actionId":1,"recipient":"a@b.com","channel":"EMAIL","subject":"x","body":"y","evaluatedAt":"2026-07-27T00:00:00Z","traceId":"x"}
EOF

# MailHog shows exactly 1 email; sender log has 1 INFO + 1 WARN "Duplicate suppressed"
```

---

## Verification log
_(Append actual runs.)_

---

## Exit criteria

- [ ] Both senders build green
- [ ] Idempotency proven: duplicate `messageId` sends exactly once
- [ ] Retry + DLQ verified with `@EmbeddedKafka`
- [ ] Circuit breaker trips on auth failure and pauses container
- [ ] `MANUAL_IMMEDIATE` ack ordering (send → markSent → ack) verified
- [ ] Recipient hashing present in log docs; no raw PII
- [ ] `libphonenumber` normalisation covered by unit tests
- [ ] GreenMail integration test for Email; WireMock for SMS
- [ ] Cross-cutting X1–X9 present in both
- [ ] OpenAPI YAMLs committed
- [ ] Manual E2E smoke recorded (action → MailHog inbox)
- [ ] PROGRESS Phase 6 checked; tag `v0.6.0`; HANDOFF prepared for Phase 7

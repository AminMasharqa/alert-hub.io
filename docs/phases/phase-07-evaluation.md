# Phase 7 — Evaluation Service

**Goal.** Three analytics endpoints answer manager questions about developer workload, AND publish the result to the caller's email via the notifications pipeline.

**Depends on.** Phase 3 (Loader analytics endpoints), Phase 6 (email sender).
**Blocks.** Phase 8 (nothing hard — but cleanest to have full traces before hooking central logging).
**Reference.** `ARCHITECTURE.md` §2.9, §4.1.

---

## Scope

1. Three endpoints per §4.1:
   - `GET /evaluation/developer/mostlabel?label=&since=` (alias `/most-label` via 308)
   - `GET /evaluation/developer/{id}/labelaggregate?since=` (alias `/label-aggregate`)
   - `GET /evaluation/developer/{id}/task-amount?since=`
2. `since` validation: 1–365 inclusive; else `EVL-400-002`.
3. Feign clients to Loader analytics (`/platform-information/analytics/*`).
4. Recipient resolution: caller's email via Feign to `GET /api/v1/users/{id}` (cached).
5. `@TransactionalEventListener(phase = AFTER_COMMIT)` publishes `NotificationMessage` to `alerthub.notifications.email` with `source=EVALUATION`, `actionId=null`.
6. `?notify=false` suppresses the email side effect.
7. Failure isolation: Kafka publish failure → HTTP `502 EVL-502-001` **with computed result in `details`**.
8. Zero-filled 9-label response for aggregate.
9. Deterministic tie-break: highest count then lexicographic `developerId`.
10. Exceptions from §2.9.4 with `EVL-*` codes.

---

## Deliverables

```
services/evaluation/
  src/main/java/com/alerthub/evaluation/
    api/               EvaluationController
    domain/            MostLabelResult, LabelAggregateResult, TaskAmountResult, exceptions
    service/           EvaluationService, ReportRenderer, RecipientResolver
    client/            LoaderAnalyticsClient (Feign), UserClient (Feign)
    messaging/         NotificationProducer, EvaluationDispatchedEvent
    config/            SecurityConfig, KafkaConfig, FeignConfig, CaffeineConfig
  src/test/...        unit + WireMock (Loader + User) + @EmbeddedKafka
docs/api-docs/evaluation.yaml
```

---

## Design notes

- **404 vs 200 empty.** "Developer does not exist" (no rows for them anywhere in `platformInformation`) → 404 `EVL-404-001` and no notification. "Developer exists but window empty" → 200 with zeros AND notification sent. This distinction matters for management reports (§2.9.4).
- **Tie-break.** SQL already orders by `task_count DESC, developer_id ASC`. Return top 5 (winner + 4 runners-up) so callers see how close the race was.
- **`@TransactionalEventListener(AFTER_COMMIT)`.** Even though we have no DB, use the Spring event mechanism so a future refactor to a persistent report table works. The immediate benefit: the HTTP response is generated before we attempt the Kafka publish, and a publish failure degrades gracefully.
- **`?notify=false`** — for tests and automation that don't need the email side effect.
- **Recipient resolution.** Read `sub` claim → Feign `GET /users/{id}` (cached 60 s). Never send to a hard-coded address; never send to the developer being evaluated (§4.1.4).

---

## Tests (mandatory)

From §2.9.5 plus X1–X9. Highlights:

- `since=7` → `windowStart = now - 7d`; boundary rows at exactly `-7d` **included**.
- `since=0 / -3 / abc` → `InvalidSinceParameterException` (`EVL-400-002`).
- `label=notalabel` → `InvalidLabelException` listing valid values.
- Tie between two developers → both appear; deterministic ordering.
- Developer with zero rows in window → 200 with `taskCount=0`; notification still sent.
- Unknown developer entirely → 404; **no** notification sent.
- Kafka down → 502 `EVL-502-001`; **computed result present in `details`**.
- Aggregate response contains all 9 labels, zero-filled.
- `?notify=false` → no Kafka record produced.

---

## Manual smoke

```bash
TOKEN=$(./scripts/login.sh admin admin1234)

# EP-1
curl -s "http://localhost:8089/evaluation/developer/mostlabel?label=bug&since=7" \
  -H "Authorization: Bearer $TOKEN" | jq .

# EP-2
curl -s "http://localhost:8089/evaluation/developer/2001/labelaggregate?since=7" \
  -H "Authorization: Bearer $TOKEN" | jq .

# EP-3
curl -s "http://localhost:8089/evaluation/developer/2001/task-amount?since=7" \
  -H "Authorization: Bearer $TOKEN" | jq .

# Check MailHog for the report email
open http://localhost:8025
```

---

## Verification log
_(Append actual runs.)_

---

## Exit criteria

- [ ] Evaluation service builds green
- [ ] All 3 endpoints match `ARCHITECTURE.md` §4.1 response shapes exactly
- [ ] 308 redirects for hyphenated aliases work
- [ ] Zero-filled 9-label aggregate response verified
- [ ] Deterministic tie-break verified by test
- [ ] `?notify=false` suppresses Kafka publish
- [ ] Failure isolation: 502 payload includes computed result in `details`
- [ ] Recipient resolves to authenticated caller's email
- [ ] Cross-cutting X1–X9 present
- [ ] OpenAPI YAML committed
- [ ] Manual E2E: request landing in MailHog with correct subject and body
- [ ] PROGRESS Phase 7 checked; tag `v0.7.0`; HANDOFF prepared for Phase 8

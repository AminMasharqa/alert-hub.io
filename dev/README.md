# `dev/` — local development helpers

Everything under this folder supports the **local (non-Kubernetes) developer loop**. Production behavior lives under `k8s/` (added in Phase 9).

| Path | Purpose |
|---|---|
| `mysql-init/01-schemas.sql` | Creates the four MySQL databases + local dev user. Mounted into `alerthub-mysql` at `/docker-entrypoint-initdb.d/`. |
| `mongo-init/01-collections.js` | Creates the `alerthub_logs.logs` collection with validator, indexes, and 30-day TTL (per ARCHITECTURE.md §2.10.2). Mounted into `alerthub-mongo`. |
| (later) `generate_fixtures.py` | Appendix D fixture generator. Lands in Phase 3. |

## Boot the local infra

From the repo root:

```bash
docker compose -f docker-compose.dev.yml up -d
docker compose -f docker-compose.dev.yml ps
```

Wait for `alerthub-mysql`, `alerthub-mongo`, `alerthub-kafka` to be `healthy`, then `alerthub-kafka-topics-init` will exit `0` after creating the seven Kafka topics.

## Endpoints

| Service | Host URL / notes |
|---|---|
| MySQL | `jdbc:mysql://localhost:3306/alerthub_platform` (user `alerthub` / pw `alerthub`, root pw `root`) |
| MongoDB | `mongodb://localhost:27017/alerthub_logs` |
| Kafka | `localhost:9092` (PLAINTEXT) |
| MailHog SMTP | `localhost:1025` |
| MailHog UI | http://localhost:8025 |
| Redis | `localhost:6379` |

## Tear down

```bash
docker compose -f docker-compose.dev.yml down       # keep volumes (fast restart)
docker compose -f docker-compose.dev.yml down -v    # nuke volumes (fresh state)
```

# Phase 0 — Bootstrap

**Goal.** Empty repo → a `main` branch with parent Maven build, `common` module, docker-compose infra, GitHub Actions CI. No business logic yet.

**Depends on.** Nothing.
**Blocks.** All other phases.
**Reference.** `ARCHITECTURE.md` §5, §6.1, Appendix B.

---

## Scope

1. Git repo initialised; remote created; `main` protected.
2. Project layout scaffolded — parent POM + `common/` module + `services/*` stubs.
3. Shared code in `common/`:
   - `ApiErrorResponse` (§5.3)
   - `AlertHubException` (§5.3)
   - `GlobalExceptionHandler` (§5.3)
   - `OpenApiConfig` (§5.1)
   - `JwtAuthenticationFilter` + `JwtVerifier` (§3.3.4)
   - `KafkaLogAppender` + `logback-spring.xml` (§4.3.3, §4.3.4)
4. Local infra via docker-compose: MySQL 8, MongoDB 7, Kafka (KRaft), MailHog.
5. GitHub Actions CI covering §5.4.4 stages 1–6.
6. Repo hygiene files: `.gitignore`, `.editorconfig`, `LICENSE`, `README.md`, `CONTRIBUTING.md`, `CODEOWNERS`, PR + issue templates, pre-commit config.

---

## Deliverables (files created)

```
.gitignore
.editorconfig
LICENSE
README.md
CONTRIBUTING.md
CODEOWNERS
.github/
  workflows/ci.yml
  pull_request_template.md
  ISSUE_TEMPLATE/bug_report.md
  ISSUE_TEMPLATE/feature_request.md
.pre-commit-config.yaml
pom.xml                          (parent Maven POM)
common/
  pom.xml
  src/main/java/com/alerthub/common/error/{AlertHubException,ApiErrorResponse,GlobalExceptionHandler}.java
  src/main/java/com/alerthub/common/config/OpenApiConfig.java
  src/main/java/com/alerthub/common/security/{JwtAuthenticationFilter,JwtVerifier}.java
  src/main/java/com/alerthub/common/logging/KafkaLogAppender.java
  src/main/resources/logback-spring.xml
services/{loader,security,action,metric,processor,sender-email,sender-sms,user,evaluation,logger}/   (empty pom.xml stubs)
docker-compose.dev.yml
docs/api-docs/.gitkeep
```

---

## Step-by-step

### 0.1 Repo init

```bash
cd /c/dev/alert-hub
git init -b main
```

Create `.gitignore` with entries per `AGENT_RULES.md` §7. Add `LICENSE` (choose with the user), `README.md` (project name + link to `ARCHITECTURE.md`), `CONTRIBUTING.md` (link to `AGENT_RULES.md`).

### 0.2 Parent POM

Multi-module Maven, `<packaging>pom</packaging>`. Manages:
- `spring-boot-dependencies` 3.3.x BOM
- `spring-cloud-dependencies` 2023.0.x BOM
- `springdoc-openapi` 2.6.0
- `testcontainers-bom`
- JaCoCo plugin with the 85% line / 80% branch gate on `**/service/**`
- Checkstyle + SpotBugs
- Maven Enforcer requiring Java 21

Modules: `common`, then `services/user`, `services/security`, etc. — service modules can be **stubs** for now (empty `Application.java` optional).

### 0.3 Common module

Copy `ApiErrorResponse`, `AlertHubException`, `GlobalExceptionHandler` from `ARCHITECTURE.md` §5.3 verbatim. Same for `OpenApiConfig` (§5.1), `JwtAuthenticationFilter` (§3.3.4), `KafkaLogAppender` (§4.3.4), `logback-spring.xml` (§4.3.3).

Add a `JwtVerifier` interface with an RSA-JWKS implementation (public key mounted via env var `JWT_PUBLIC_KEY_PEM`).

### 0.4 docker-compose.dev.yml

```yaml
services:
  mysql: {image: mysql:8.0, ports: ["3306:3306"], env: MYSQL_ROOT_PASSWORD, healthcheck: mysqladmin ping}
  mongodb: {image: mongo:7.0, ports: ["27017:27017"]}
  kafka: {image: bitnami/kafka:3.7, KRaft single-node, ports: ["9092:9092"]}
  mailhog: {image: mailhog/mailhog, ports: ["1025:1025","8025:8025"]}
```

Include volumes for persistence. Bind schemas creation via `docker-entrypoint-initdb.d` script that creates the four MySQL databases (per §6.2.7).

### 0.5 GitHub Actions

`.github/workflows/ci.yml` with jobs:
- `compile`
- `unit` (JaCoCo enforced)
- `static` (Checkstyle, SpotBugs, dependency-check)
- `slice-contract` (Maven profile `slice`)
- `integration` (Maven profile `integration`, uses services in `services:` block — MySQL, Mongo, Kafka)
- `openapi-drift` (diff generated vs committed)

Trigger on `pull_request` and `push` to `main`.

### 0.6 Pre-commit

`.pre-commit-config.yaml` with hooks: `detect-secrets`, `trailing-whitespace`, `end-of-file-fixer`, `check-yaml`, `maven-compile` (custom, on changed modules).

### 0.7 GitHub setup

- Create repo on GitHub.
- Push `main`.
- Enable branch protection: require PR, require green CI checks, disallow direct push, require linear history.
- Add `CODEOWNERS` protecting `ARCHITECTURE.md`, `AGENT_RULES.md`, `ROADMAP.md`, `k8s/**`, `.github/**`.

### 0.8 Tag

Once CI is green on `main` on an empty-ish parent build, tag:

```bash
git tag -a v0.0.0 -m "Bootstrap: parent POM, common module, CI, dev infra"
git push origin v0.0.0
```

---

## Verification (manual smoke, record output in the log below)

- `mvn -B verify` on the parent → BUILD SUCCESS.
- `docker compose -f docker-compose.dev.yml up -d` → all four services healthy.
- `mysql -h 127.0.0.1 -uroot -p<...>` → connects, `SHOW DATABASES;` lists the four `alerthub_*` schemas.
- `mongosh --port 27017 --eval 'db.serverStatus().ok'` → 1.
- `kafka-topics.sh --bootstrap-server localhost:9092 --list` → OK.
- GitHub Actions on `main`: all six jobs green.

---

## Verification log
_(Append your actual runs here.)_

```
[YYYY-MM-DD by <agent>]
$ mvn -B verify
...
BUILD SUCCESS
```

---

## Exit criteria

- [ ] Git repo initialised, `main` pushed, protection rules on
- [ ] Parent POM builds green
- [ ] `common` module compiles and its tests pass
- [ ] `docker-compose -f docker-compose.dev.yml up` starts all four services healthy
- [ ] GitHub Actions CI green on `main`
- [ ] `CODEOWNERS`, PR template, issue templates in place
- [ ] Pre-commit hooks installed and running locally
- [ ] Tag `v0.0.0` created and pushed
- [ ] `PROGRESS.md` Phase 0 fully checked off
- [ ] `HANDOFF.md` updated with Phase 1 kickoff instructions

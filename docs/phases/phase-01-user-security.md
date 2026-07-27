# Phase 1 — User + Security

**Goal.** Auth is possible end-to-end: an operator can `POST /auth/login` and receive a valid JWT that other services will accept.

**Depends on.** Phase 0.
**Blocks.** Every subsequent phase (guarded endpoints require the JWT filter).
**Reference.** `ARCHITECTURE.md` §2.2 (Security), §2.8 (User), §3.3 (RBAC).

---

## Scope

Two services delivered together because they are tightly coupled (ADR-03):

1. **User Service** — system of record for `users`, `role`, `user_role`. Issues no tokens.
2. **Security Service** — stateless PDP. Mints/verifies JWTs. Calls User over Feign for credentials.

Shared JWT filter from `common/` (built in Phase 0) is consumed by all future services.

---

## Deliverables

### User Service (`services/user`)

- Flyway `V1__init.sql` — `users`, `role`, `user_role` per §2.8.2. Seeded roles 1–10.
- Flyway `V2__seed_roles.sql` — the 10 role rows.
- Flyway `V3__seed_admin.sql` — active only under `local`/`dev` profile; seeds `admin/admin1234`.
- Entities, JPA repositories.
- Service layer: `UserService`, `RoleService`, `AuthorizationService`.
- Controllers per §2.8.3, including `POST /users/internal/credentials` for Security.
- Domain exceptions from §2.8.4 (all extend `AlertHubException`, use `USR-*` codes).
- Implicit `read` grant on user creation; `ImplicitRoleRevocationException` on revoke attempt.
- `LastAdminException`, `SelfDeletionException`, `WeakPasswordException`.
- Real `BCryptPasswordEncoder` (cost 12). Reflection test proves no DTO exposes `password`/`passwordHash`.
- Unit tests, `@DataJpaTest` for constraints/cascades, `@WebMvcTest` for controllers, X1–X9 cross-cutting.

### Security Service (`services/security`)

- No relational schema. Optional Redis for `jwt:denylist:{jti}` and `authz:cache:{userId}`.
- RSA keypair loaded from env (`JWT_PRIVATE_KEY_PEM`, `JWT_PUBLIC_KEY_PEM`).
- JWKS endpoint `/.well-known/jwks.json`.
- Endpoints per §2.2.3: `/auth/login`, `/auth/refresh`, `/auth/logout`, `/auth/validate`, `/auth/authorize`.
- BCrypt matches + constant-time comparison; unknown-user and wrong-password indistinguishable.
- Domain exceptions from §2.2.4 (`SEC-*` codes).
- Failed-login lockout (6 fails / 5 min).
- Feign client to User (`POST /users/internal/credentials`).
- Unit tests, WireMock integration tests, X1–X9.

### Shared

- `common/`: nothing new to add; the JWT filter from Phase 0 is now consumed by both services (Security uses it on `/auth/logout`, `/auth/validate`, `/auth/authorize`; User uses it on all admin endpoints).
- Contract test: JWT minted by Security → parsed by `common/JwtVerifier` → accepted by a dummy protected endpoint.

---

## Tests (mandatory)

Per §2.2.5 and §2.8.5, plus cross-cutting X1–X9. Highlights:

- Valid credentials → token with exactly the user's permissions.
- Wrong password vs unknown user → **response times within ±20 ms** (constant-time guarantee).
- Denylisted `jti` → 401 `SEC-401-003`.
- Admin subject → `allowed = true` regardless of `user_role`.
- `POST /users` non-admin → 403 `USR-403-001`.
- Reflection scan of all DTOs → no `password*` field ever.
- Duplicate email different case → `DuplicateEmailException`.
- Delete only admin → `LastAdminException`.
- Revoke `read` → `ImplicitRoleRevocationException`.
- Integration: full login flow with real Testcontainers MySQL + WireMock Security↔User.

---

## Kafka / messaging

Nothing yet. Logs are still console-only (the `KafkaLogAppender` is wired but Kafka is optional in dev; it may drop events).

---

## Manual smoke

```bash
# Boot local infra + both services
docker compose -f docker-compose.dev.yml up -d
mvn -pl services/user,services/security spring-boot:run   # in two terminals

# Login with seeded admin
TOKEN=$(curl -s -X POST http://localhost:8082/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin1234"}' | jq -r .accessToken)
echo "$TOKEN" | cut -c1-40

# Use the token against User service (admin-only endpoint)
curl -s http://localhost:8088/api/v1/users -H "Authorization: Bearer $TOKEN" | jq .

# Foreign token → 401
BAD_TOKEN=$(python -c "import jwt; print(jwt.encode({'sub':'evil'},'wrong','HS256'))")
curl -si http://localhost:8088/api/v1/users -H "Authorization: Bearer $BAD_TOKEN" | head -1
# HTTP/1.1 401
```

Record output in Verification log below.

---

## Verification log
_(Append actual runs.)_

---

## Exit criteria

- [ ] Both services build green under `mvn -B verify`
- [ ] Flyway migrations idempotent (drop + re-run works)
- [ ] Unit coverage ≥ 85% line / 80% branch on `**/service/**`
- [ ] All §2.2.5 + §2.8.5 tests pass
- [ ] Cross-cutting X1–X9 present in both services
- [ ] Reflection test proves no DTO exposes password material
- [ ] JWKS endpoint returns valid keys; foreign-signed tokens rejected everywhere
- [ ] OpenAPI YAMLs committed under `docs/api-docs/user.yaml` and `security.yaml`
- [ ] Manual smoke recorded above
- [ ] PROGRESS Phase 1 fully checked
- [ ] Tag `v0.1.0` created; HANDOFF prepared for Phase 2

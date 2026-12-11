# DataMine — delivery phases

Each phase is finished and verified before it is marked done. "Verified" means the listed checks were actually run.

| # | Phase | Status |
|---|---|---|
| 0 | Foundation: repo layout, build tooling, API contract | ✅ Done |
| 1 | Core engine (`datamine-dialect`): dialects, metadata, type mapping, DDL, value conversion, transforms | ✅ Done |
| 2 | Platform: discovery server, API gateway, shared security, auth & admin service | ✅ Done |
| 3 | Connection service: encrypted profiles, test, metadata explorer | ⏭ Next |
| 4 | Schema sync service: type matrix, custom rules, plan/compare, apply, history | ⏳ Planned |
| 5 | Migration service (Spring Batch): jobs, transforms, progress, stop/restart, validation | ⏳ Planned |
| 6 | Frontend (Angular 22): design system, all screens, dark/light, mock mode | ⏸ Foundation built, paused for plan review |
| 7 | Integration: run everything together, end-to-end migration test, run scripts, README | ⏳ Planned |
| 8 | Hardening backlog (documented, not built yet) | ⏳ Planned |

---

## Phase 0 — Foundation
* Maven multi-module backend (Java 21, Spring Boot 4.2, Spring Cloud 2026.0, Spring Batch 6.1) with the Maven wrapper.
* REST contract shared by backend and UI: [`docs/API.md`](API.md).
* **Verified:** reactor resolves and compiles; library APIs checked against the real jars.

## Phase 1 — Core engine (`backend/datamine-dialect`)
Framework-free Java used by the connection, schema and migration services.
* `DatabaseType`, JDBC URL builder, pooled data sources, connection tester.
* Metadata reader: schemas, tables, columns, primary keys, indexes, foreign keys.
* Canonical type model and per-engine mapping both ways, custom mapping rules.
* DDL generator: CREATE TABLE, identity, defaults, PK, indexes, FKs, ALTER ADD COLUMN, name-case and length rules.
* Value reader/binder: converts values between engines (booleans, UUIDs, JSON/XML, LOBs, time zones, Oracle empty strings, PostgreSQL NUL bytes).
* **Data transformation engine**: rename/drop/retype columns, 23 transforms (text, null handling, value maps, masking/hashing, numbers, dates, types), computed columns (constant, now, UUID, template).
* **Verified:** 38 tests pass (`./mvnw -pl datamine-dialect test`):
  * type mapping for every engine pair, including every sample type of every engine → every engine;
  * CREATE TABLE / index / FK / ALTER syntax for Oracle, SQL Server, PostgreSQL and Db2;
  * default-value translation, name shortening and de-duplication, JDBC URLs, value conversions;
  * all 23 transforms, computed columns, column rename/drop/retype and validation errors;
  * a real PostgreSQL 17 run: read metadata → generate DDL → copy rows with transforms → reset identity
    (`DATAMINE_IT_PG_HOST=... ./mvnw -pl datamine-dialect test`).
  It found and fixed two bugs: NULL JSON values sent as large objects to PostgreSQL, and date parsing that
  silently turned 31/02 into 29/02.
* Oracle, SQL Server and Db2 are covered by unit tests only so far (no servers on this machine); live tests
  for them are planned with the Docker sample databases in Phase 7.

## Phase 2 — Platform & security
* `discovery-server` (Eureka, :8761): the service registry.
* `api-gateway` (Spring Cloud Gateway, :8080): checks the JWT, routes `/api/**` to services through Eureka, CORS for
  the UI, never forwards `/internal/**` or an `X-Internal-Key` header, readable 503/502/504/404 problem details, and
  `GET /api/system/health` (every service, its instances and their health).
* `datamine-common` (auto-configured into every servlet service): stateless JWT security (HS256, issuer, expiry,
  `perms` claim → authorities for `@PreAuthorize`), the permission catalogue, RFC 7807 errors with field errors,
  `/internal/**` key filter, `ServiceClients` (Eureka + token relay + internal key), `AuditLogger` (background,
  never fails the user's action), paging, OpenAPI/Swagger UI, shared `datamine-common.yml`.
* `auth-service` (:8081): login with JWT, profile/theme/accent, change password, users, roles and the permission
  matrix, audit trail with search and filters, admin stats, seeded roles (ADMIN, DATA_ENGINEER, OPERATOR, VIEWER) and
  the first `admin` user. Rules: account lock after 5 wrong passwords (15 min), password rule, the last enabled admin
  is protected, system roles cannot be renamed or deleted, ADMIN always holds every permission.
* Storage: H2 file database by default (`./.runtime/data`, nothing to install); `postgres` profile for shared use.
* Engine refinement from the plan review: text going to SQL Server is always Unicode (`NCHAR`/`NVARCHAR`, `MAX` above
  4000), also SQL Server → SQL Server, so a target with another collation never loses characters. Text going to Db2
  from other engines gets character lengths (`VARCHAR(n CODEUNITS32)`), so multi-byte text such as "é" or "日本"
  always fits.
* **Verified:**
  * 58 automated tests pass: engine 39 (+1 for the text rules), auth-service API 9 (over real HTTP with the real
    security chain), gateway 6, common 3, discovery 1.
  * Live run of discovery + auth + gateway as separate processes: auth registers in Eureka; login through the
    gateway; no token → 401; VIEWER → 403 on users, roles, audit and system health; validation errors name the
    fields; audit trail records logins and admin actions with the client IP; system health shows auth UP and
    the services not built yet DOWN; calling a stopped service → 503 with a clear message; `/internal/**` is not
    reachable through the gateway.
  * Restart keeps the data without re-seeding; the `postgres` profile creates its tables and signs in on PostgreSQL 17.

## Phase 3 — Connection service (:8082)
* Connection profiles for Oracle / SQL Server / PostgreSQL / DB2 with AES-GCM encrypted passwords.
* Test connection, metadata explorer, data preview, row counts, stats.
* Internal credential endpoint for other services (internal key + user token relay).
* **Verify:** against a real PostgreSQL instance.

## Phase 4 — Schema sync service (:8083)
* Type-mapping matrix per engine pair, custom mapping rules.
* Plan: compare source vs target, generate DDL, warnings, column mapping; apply by phase (tables / foreign keys); history.
* **Verify:** plan + apply between two real PostgreSQL databases; DDL unit tests for the other engines.

## Phase 5 — Migration service (:8084, Spring Batch)
* Job per migration: prepare (create tables, truncate, count) → parallel table copy (reader → **transform processor** → writer, chunked, skip limits) → finalize (foreign keys, identity reset, row-count validation).
* Live progress, logs, stop / restart (resume) / re-run, stats, transform catalogue and before/after preview.
* **Verify:** real migration with transforms between two PostgreSQL databases; stop/restart.

## Phase 6 — Frontend (`frontend/`, Angular 22)
* Design system (glass, gradients, floating animated background, dark/light/system + accent colours), shell, command palette.
* Login, dashboard, connections, explorer, schema sync, type mappings, migrations (wizard with transform editor + preview, live detail), admin (users, roles & permission matrix, audit, system health), profile, 404.
* Mock mode to demo without the backend.
* **Verify:** production build, screenshots reviewed.

## Phase 7 — Integration
* Start scripts, full end-to-end run through the gateway with the UI, README with setup steps.

## Phase 8 — Hardening backlog
Listed in the README when we get there (Flyway migrations, refresh tokens, message broker for events, HA job runner, etc.).

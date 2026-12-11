# DataMine — delivery phases

Each phase is finished and verified before it is marked done. "Verified" means the listed checks were actually run.

| # | Phase | Status |
|---|---|---|
| 0 | Foundation: repo layout, build tooling, API contract | ✅ Done |
| 1 | Core engine (`datamine-dialect`): dialects, metadata, type mapping, DDL, value conversion, transforms | ✅ Done |
| 2 | Platform: discovery server, API gateway, shared security, auth & admin service | ✅ Done |
| 3 | Connection service: encrypted profiles, test, metadata explorer | ✅ Done |
| 4 | Schema sync service: type matrix, custom rules, plan/compare, apply, history | ⏭ Next |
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
* Connection profiles for Oracle / SQL Server / PostgreSQL / Db2: create, edit, delete, search and filter by type
  or environment, tags, statistics (by type, by environment, healthy / failing / untested).
* Secrets: the password and sensitive driver properties are encrypted with AES-256-GCM (`DATAMINE_ENCRYPTION_KEY`,
  a base64 32-byte key or a passphrase stretched with PBKDF2). Each value is bound to its profile and field, so a
  value copied elsewhere does not decrypt. Secrets are never returned (`hasPassword`, `********`); the edit form
  keeps them when left blank. A changed key gives a clear "enter the password again" message.
* Test a saved profile (outcome and server version stored) or an unsaved form (the edit form reuses the stored
  password). Editing how a connection opens clears the old test result. Every test is audited.
* Metadata explorer: schemas (system schemas hidden), tables and views, columns with display types, primary key,
  indexes, foreign keys, first rows (JSON-safe values: large numbers as text, long text cut, binary measured),
  row counts. Names match ignoring case. Short read-only connections with statement and network timeouts.
* Internal credentials endpoint for the schema and migration services: internal key **and** the relayed user
  token with `CONNECTION_USE`; `Cache-Control: no-store`.
* Safety added to the engine (`DriverPropertyPolicy`, `JdbcUrls`): driver options that can load classes, use JNDI
  or write log/trace files are refused, in properties and in custom URLs; a custom URL must match the engine and
  carry no credentials; host and database must be plain names so they cannot smuggle options into the URL. The
  check runs when saving and again whenever a connection is opened.
* Shared: `ApiException.invalid(errors)` so rules spanning several fields return the same `errors` map as
  annotation checks.
* **Verified:**
  * 71 automated tests pass: engine 44 (5 new for the URL/property policy, plus the live PostgreSQL test),
    connection-service 15 (11 API tests over real HTTP, 3 encryption tests, 1 live PostgreSQL explorer test),
    auth-service 9, common 3.
  * API tests cover: encryption at rest (checked in the database), masking, keeping secrets on edit, a ciphertext
    copied to another profile failing to decrypt, field-by-field validation, unique names ignoring case, defaults,
    permissions (VIEWER reads but cannot change, test or browse), failed tests stored and cleared on edit, the
    internal endpoint's two checks, filters and stats, delete removing secrets.
  * Live run of discovery + auth + connection + gateway as separate processes against PostgreSQL 17.10, all through
    the gateway with a real login: create → test (stored SUCCESS and server version) → schemas, tables/views,
    structure, preview, count → stats; refused dangerous input; Oracle driver error shown clearly; `/internal/**`
    blocked at the gateway; VIEWER 200/403/403; system health shows connection-service UP; audit events from
    connection-service stored by auth-service; Swagger UI up.
  * On disk the password is only ciphertext; restart with a different key → clear 409; restart with the right key
    → the saved connection works again.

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

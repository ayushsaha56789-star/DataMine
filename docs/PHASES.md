# DataMine — delivery phases

Each phase is finished and verified before it is marked done. "Verified" means the listed checks were actually run.

| # | Phase | Status |
|---|---|---|
| 0 | Foundation: repo layout, build tooling, API contract | ✅ Done |
| 1 | Core engine (`datamine-dialect`): dialects, metadata, type mapping, DDL, value conversion, transforms | ✅ Done |
| 2 | Platform: discovery server, API gateway, shared security, auth & admin service | ⏳ Planned |
| 3 | Connection service: encrypted profiles, test, metadata explorer | ⏳ Planned |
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
* `discovery-server` (Eureka, :8761), `api-gateway` (Spring Cloud Gateway, :8080, JWT check, routing, CORS, `/api/system/health`).
* `datamine-common`: JWT resource-server config, permission model, RFC 7807 errors, token relay, audit client.
* `auth-service` (:8081): login/JWT, profile & theme, users, roles, permission matrix, audit trail, admin stats, seeded roles and admin user.
* **Verify:** services start, register in Eureka, login through the gateway, permission checks return 403.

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

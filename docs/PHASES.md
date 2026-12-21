# DataMine — delivery phases

Each phase is finished and verified before it is marked done. "Verified" means the listed checks were actually run.

| # | Phase | Status |
|---|---|---|
| 0 | Foundation: repo layout, build tooling, API contract | ✅ Done |
| 1 | Core engine (`datamine-dialect`): dialects, metadata, type mapping, DDL, value conversion, transforms | ✅ Done |
| 2 | Platform: discovery server, API gateway, shared security, auth & admin service | ✅ Done |
| 3 | Connection service: encrypted profiles, test, metadata explorer | ✅ Done |
| 4 | Schema sync service: type matrix, custom rules, plan/compare, apply, history | ✅ Done |
| 5 | Migration service (Spring Batch): jobs, transforms, progress, stop/restart, validation | ✅ Done |
| 6 | Frontend (Angular 22): design system, all screens, dark/light, mock mode | ✅ Done |
| 7 | Integration: run scripts, Docker, sample databases, end-to-end tests, setup guide | ✅ Done |
| 8 | Hardening backlog (documented, not built yet) | ✅ Done |
| 1.0.1 | Release: checks on GitHub, all four engines in all 16 directions, Windows, macOS and Docker proven | ✅ Done |
| 9 | Keep targets in sync: insert-or-update, incremental copies (release 1.1) | ✅ Done |
| 10 | Schedules and run history (release 1.1) | ✅ Done |
| 11 | Notifications: in the app and webhooks (release 1.1) | ✅ Done |
| 12 | Data compare: source and target row by row (release 1.1) | ✅ Done |
| 13 | SQL workspace, read-only (release 1.1) | ✅ Done |
| 14 | Faster everyday work: search, bulk actions, shortcuts, reports (release 1.1) | ✅ Done |
| 1.1.0 | Release: productivity (phases 9 to 14), tag `v1.1.0` | ✅ Done |
| 15 | Versioned database changes with Flyway (release 1.2) | ✅ Done |
| 16 | Secrets: own keys per installation, key rotation (release 1.2) | ✅ Done |
| 17 | UI unit and component tests (release 1.2) | ✅ Done |
| 18 | Sessions: short-lived tokens, refresh, revocation (release 1.2) | ✅ Done |
| 19 | Passwords and sign-in protection (release 1.2) | ✅ Done |
| 20 | Encryption in transit and security headers (release 1.2) | ✅ Done |
| 21 | Retention and backups (release 1.2) | ⏳ Planned |
| 22 | Observability: metrics, traces, logs, alerts (release 1.2) | ⏳ Planned |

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
* Engines (`/dialects`) and the type-mapping matrix per engine pair, with custom rules applied.
* Custom mapping rules: per source engine + native type + target engine (or "any"), placeholders
  `{length} {precision} {scale}`; the most specific rule wins. The target definition goes into DDL, so only type
  syntax is accepted (no quotes, `;` or comments).
* Plan: reads both databases through connection-service (the user's token relayed: CONNECTION_USE applies), maps
  every column, compares with existing target tables (columns, types as the target spells them, nullability,
  primary key) and decides per table: CREATE / ALTER (add missing columns, the default) / RECREATE / SKIP / NONE.
  DDL per table, warnings, differences and the column mapping are returned for review.
* Foreign keys come after the tables: all keys of new tables plus keys an existing table lacks. A missing key is
  never a difference, so "tables now, keys later" works without recreating anything. Recreating a table first
  drops the keys of other tables that point to it and adds them back afterwards (SQL Server cannot drop a
  referenced table otherwise; PostgreSQL and Oracle would silently lose those keys).
* Apply (decision 3): regenerates the plan on the server, never runs SQL from the browser; tables to recreate must
  be confirmed by name (`confirmDropTables`). Phases ALL / TABLES / FOREIGN_KEYS; a failure skips the rest of that
  table, and everything after it unless `continueOnError`. Every apply is stored (history with each statement's
  result) and audited.
* Engine: `SyncPlanner` (pure comparison and DDL logic, reusable by the migration service),
  `MetadataReader.referencingKeys`, `Dialect.dropForeignKey`.
* **Verified:**
  * 96 automated tests pass: engine 53 (9 new planner tests: create, identical, add columns, safe NOT NULL and
    identity additions, recreate with key handling, skip, name case rules incl. SQL Server, Oracle to all four
    engines, custom rules), schema-service 9 (7 API tests with a fake connection-service checking token and key
    relay, 1 test for connection-service being down, 1 live PostgreSQL test), connection 15, auth 9, gateway 6,
    common 3, discovery 1.
  * The live PostgreSQL test runs the whole flow: create tables → plan shows an exact match (types round-trip) →
    add foreign keys → a new source column is added → a narrower target column → recreate refused until
    confirmed, then recreated with the keys from other tables restored → a failing statement gives PARTIAL and the
    rest of the table is skipped → history and detail.
  * Live run of discovery + auth + connection + schema + gateway against PostgreSQL 17.10, through the gateway with
    real logins: schema-service fetched credentials from connection-service through Eureka; a custom rule
    (text → VARCHAR(4000)) shaped the plan; apply created tables, indexes and the foreign key; a second plan had
    nothing left to do; VIEWER cannot plan, OPERATOR can plan but not apply or add rules; health shows
    schema-service UP; SCHEMA_APPLY and MAPPING_RULE_CREATE are in the audit trail; with connection-service
    stopped, planning answers 503 with a clear reason.

## Phase 5 — Migration service (:8084, Spring Batch)
* One Spring Batch job per run, identified by (migration, run): **prepare** → **table copies in parallel** (a split
  flow, at most `parallelism` at a time) → **finalize**. Each table is a chunk-oriented step: reader (rows in
  primary-key order) → **transform processor** (the engine's 23 transforms, renames, drops, retypes, computed
  columns) → writer (JDBC batches, one commit per chunk). Jobs launch in the background (`@BatchTaskExecutor`,
  at most 4 migrations at a time, others QUEUED).
* Prepare: checks tables, creates missing ones (column settings and schema sync's custom type rules applied),
  removes foreign keys on or pointing to existing target tables (recorded first, restored at the end, kept across
  failed runs and restored before a delete), empties targets (TRUNCATE, else DELETE, in passes), counts rows.
* Finalize: indexes and foreign keys of created tables, removed keys restored, identity moved past the copied ids,
  row-count check (MATCH/MISMATCH). Problems are warnings (`COMPLETED_WITH_WARNINGS`), not failures.
* Stop (between chunks), restart (resume: finished tables kept, the others continue after the rows already
  written), start (a fresh run). After a crash the migration becomes FAILED on the next start; resuming counts the
  target table and continues after rows that were committed but not yet recorded, so nothing is copied twice.
* Bad rows: skipped and logged up to `maxErrorRows` per table, otherwise the table fails with the row and reason.
* API: create (checked against the databases first: tables, column settings, filters run on one row, target names),
  list with filters, detail with per-table progress and rows/s, live logs, stats (14 days, success rate, by engine),
  transform catalogue, before/after preview on real rows. Filters cannot contain `;` or comments.
* Shared: the "credentials from connection-service" client moved to `datamine-common` (used by schema and migration
  services); schema-service gained `GET /internal/mapping-rules`; the engine renames constraints with a renamed
  table (`messy_pkey` → `messy_strict_pkey`).
* **Verified:**
  * 106 automated tests pass: engine 54, migration-service 8 (4 API tests; 4 live PostgreSQL tests: transforms +
    created tables + keys + identity + fresh re-run with key removal/restore + delete; stop after part of 400,000
    rows and resume including a simulated crash window; skipped vs failing bad rows; preview), schema-service 10,
    connection 15, auth 9, gateway 6, common 3, discovery 1.
  * Live run of all six services through the gateway (system health UP for all): preview, a migration with
    transforms and a custom type rule, foreign key, identity reset and row checks; audit entries for every action.
  * Real `kill -9` of migration-service in the middle of a 600,000-row copy: marked FAILED on restart, resumed,
    exactly 600,000 rows, no duplicates. Found and fixed on the way: resuming after a crash (target ahead of the
    saved position), loading existing tables with foreign keys in parallel, and constraint name clashes for renamed
    tables. H2 keeps its default write delay: forcing a write per commit grew the file to 318 MB (52 KB now).

## Phase 6 — Frontend (`frontend/`, Angular 22)
Standalone components, signals, zoneless change detection, strict TypeScript and templates, every page lazy-loaded.
* **Design**: glass cards, gradients, floating animated background, dark / light / system theme with a circular
  reveal, five accent colours saved to the profile, staggered entrances, confetti on success, command palette
  (`Ctrl K`), responsive down to phones (the sidebar becomes a drawer).
* **Shell**: sidebar filtered by permissions, live "N running" badge, accent picker, theme toggle, account menu.
* **Sign in**: orbiting engine logos; server messages for wrong passwords, locked or disabled accounts; a clear hint
  when the gateway refuses the browser's address (CORS).
* **Dashboard**: KPIs, rows migrated per day, migrations by target engine, recent migrations with progress (auto
  refresh while something runs), health ring, engines, recent activity, people, service status.
* **Connections**: cards with environment, last test and server version; create/edit drawer with engine picker,
  live JDBC URL, Oracle service name/SID, SSL, custom URL, driver properties (secret ones hidden), tags,
  "test before save", field errors from the server; delete asks to type the name for PROD connections.
* **Explorer**: connection pills, schemas (system ones optional), tables and views, columns with PK/FK/identity,
  keys and indexes, sample rows (25–500) with NULLs and number styling, row count; jump to sync or migrate.
* **Schema sync**: five-step wizard (source, target, tables, options, review); plan summary, per-table column
  mapping with rule and warning markers, differences, SQL per table, foreign keys, full script download; apply
  everything / tables / keys, "keep going after an error", and for tables that would be dropped a checklist plus
  typing `DROP` (sent as `confirmDropTables`); result per statement; history with every statement.
* **Type mappings**: matrix between any two engines (swap, lossy filter), custom rules with placeholder helpers,
  client checks matching the server's rule.
* **Migrations**: list with live progress and status filters; six-step wizard (source, target, tables, transform,
  options, review) with suggested name, "start now" or draft, server errors mapped to table names, "duplicate"
  from an existing migration; **transform editor** per table: target name, row filter, row limit, keep/drop,
  rename, retype (portable types), transform chains built from the server's catalogue (search, parameters by kind
  including value maps, reorder), computed columns with placeholder buttons, and a **before/after preview** on real
  rows with changed values highlighted and failing rows explained; **live detail**: progress ring, speed, ETA,
  per-table progress and validation, job log (level and table filters, follow, download), stop / resume / run
  again / delete with explanations, confetti when it completes.
* **Admin**: users (search, roles, lock state, reset password with generator and clipboard, delete with typed
  confirmation), roles (cards, editable permission matrix with unsaved-change bar, role editor with colours),
  audit trail (filters, details, CSV export of a page), system health (topology, per-instance status, auto refresh).
* **Profile**: details, theme and accent, password change with strength meter, own permissions.
* **Demo mode** (`npm run start:mock`): a fake backend inside the browser with sample Oracle, SQL Server, PostgreSQL
  and Db2 databases, generated rows, plans and applies, a simulated live migration, the 23 transforms implemented in
  TypeScript for the preview, users with different roles. Swapped in at build time, so the production bundle
  does not contain it.
* Gateway: the default allowed browser origins now include `http://127.0.0.1:4200` besides `http://localhost:4200`.
* **Verified:**
  * Production and demo builds pass with strict TypeScript and templates; initial bundle 428 kB (110 kB over the
    network); Prettier check clean.
  * Screenshot review of every screen in dark and light themes and on a phone-sized screen (demo mode, headless
    Chrome), no console errors. Fixed on the way: the area chart never measured its width, lost spaces between
    inline elements, labels' required markers, slider fill, a clipped chart label.
  * End-to-end in a real browser against the real backend (six services + PostgreSQL 17), 37 checks, all passing:
    wrong password refused, connection created with "test before save" and tested, explorer columns/rows/count,
    schema sync plan (3 tables) and apply (tables and 2 foreign keys created on PostgreSQL), "already in sync"
    afterwards, history; migration with TRIM + lower case + MASK previewed and run: 42,300 rows, every table MATCH,
    data checked in PostgreSQL (trimmed lower-case emails, masked phones, keys restored); user created; roles,
    audit and system pages; signing in as a viewer hides admin pages, the explorer and "New migration", and an
    admin URL redirects.

## Phase 7 — Integration
* **Run scripts** for Linux/macOS (`scripts/*.sh`) and Windows (`scripts/*.ps1`, PowerShell 5.1 and 7):
  * `check`: Java, Node.js, npm, Docker, PostgreSQL programs, Chrome, free ports, disk, memory.
  * `build`: backend jars with the Maven wrapper, UI bundle.
  * `start`: builds what is missing, starts the services in order with capped memory, waits until each one is
    healthy and the gateway really routes, serves the UI.
  * `stop` / `status`: only touch processes recorded in `.runtime/pids` whose command line is still DataMine's.
  * Settings from the environment or a `.env` file (the same one Docker Compose reads); `.env.example` lists them.
  * `scripts/serve-ui.mjs`: serves the built UI and forwards `/api`, like nginx in Docker. It has no dependencies
    and runs on Node.js 16+.
* **Sample databases** (`samples/`): the same shop in PostgreSQL, Oracle, SQL Server and Db2. Every value comes from
  a formula, so all four hold identical rows:
  * schema `shop`: 4 tables, 142,300 rows, with identity keys, a composite key, 3 foreign keys, indexes,
    decimals, flags, timestamps, large text and Unicode;
  * schema `warehouse`: empty, the target;
  * messy values on purpose for trying transforms;
  * re-runnable init scripts for existing servers;
  * `scripts/sample-pg.sh`: a private PostgreSQL with the sample, no Docker and no root.
* **Docker**:
  * `backend/Dockerfile`: one recipe for the six service images, with a shared build stage, a non-root user and a
    health check.
  * `frontend/Dockerfile`: nginx without root, forwarding `/api`.
  * `compose.yml`: a PostgreSQL for DataMine's own data, the six services and the UI, started in order of health.
    Databases on the host are reached as `host.docker.internal`.
  * `compose.samples.yml`: the four sample databases with their init scripts and health checks.
* **Tests moved into the repository** (`tests/`):
  * `cross-engine.mjs` (new): for every pair of running samples, schema sync with drop-and-create confirmation,
    a full copy, row counts and a Unicode check; prints a grid.
  * `ui-e2e.mjs` (from Phase 6, now 40 checks on the new sample).
  * `screenshots.mjs`: the demo-mode tour.
* **Fixed while running everything together**:
  * With DataMine's own data on PostgreSQL (as in Docker), parallel table copies failed at random with "could not
    serialize access". Spring Batch creates its step records in SERIALIZABLE transactions; the fix is
    `spring.batch.jdbc.isolation-level-for-create: read_committed`.
  * After a start or restart, the gateway and the services could not find a service for up to about 45 seconds
    (503). Their copies of the service list were cached for 35 seconds. Now the list is refreshed every 5 s and
    cached for 5 s, and `start` waits until the routes work.
  * The UI served by the scripts or by nginx works from any address, a LAN IP included. It is one origin for the
    browser, so the Origin header is not passed on to the gateway's CORS check.
* **Docs**: `docs/SETUP.md` (demo, scripts, Docker, samples, a five-minute walkthrough, tests, troubleshooting),
  `samples/README.md`, `tests/README.md`, and a quick start in the README.
* **Verified** on Linux:
  * Scripts:
    * `check` and `build` (backend and UI);
    * `start` from scratch, ready in about 50 s; `status`; `stop` (graceful);
    * restarting one service;
    * `sample-pg.sh start`, `reset`, `status` and `psql` (PostgreSQL 18).
  * `cross-engine.mjs`, PostgreSQL → PostgreSQL, run repeatedly: 142,300 rows, 3 foreign keys, the order totals
    and Unicode text identical.
  * A schema plan and a migration called straight after `start` reported ready, both answered on the first try.
  * UI end-to-end in Chrome: 40/40, several runs, both with H2 and with DataMine's own data on PostgreSQL
    configured the way `compose.yml` does it.
  * Backend tests: 106, all passing, with the live PostgreSQL tests switched on.
  * Both compose files validated with `docker compose config`.
  * Screenshot tour: 30 screens, 0 browser problems.
  * Not run yet:
    * the Docker images and containers (this user may not use the Docker daemon on this PC);
    * the Oracle, SQL Server and Db2 sample scripts (no such servers here);
    * the PowerShell scripts (PowerShell is not installed here).

## Phase 8 — Hardening backlog
* [`docs/BACKLOG.md`](BACKLOG.md) (and a PDF): everything version 1 does not do yet, as 31 items. Each item has a
  priority, an effort, why it matters, how to build it and when it counts as done. Items:
  * **P0**, checks still owed: the Docker platform, the Oracle, SQL Server and Db2 samples with the 4 × 4
    cross-engine test, and the PowerShell and macOS scripts.
  * **P1**, before real use: continuous integration, Flyway instead of `ddl-auto: update`, refusing development
    secrets and rotating the encryption key, short-lived tokens with refresh and revocation (the UI keeps an 8-hour
    token in `localStorage` today), a first sign-in password change, sign-in rate limiting (the account lock alone
    lets anyone lock a user out), TLS and security headers, retention and backups, metrics, tracing and alerts, and
    UI unit tests.
  * **P2**, scale and reliability: a highly available migration runner, faster copies of big tables (key ranges in
    parallel, native bulk loading), consistent reads for keyless tables, validation beyond row counts, a redundant
    registry and gateway (or Kubernetes), events over a message broker, accessibility and translations, API
    contract checks, load and failure tests, released images.
  * **P3**, new features: per-connection access and approvals, single sign-on, schedules, notifications, more schema
    objects (views, sequences, checks, comments), more data types, change data capture, more engines.
* Each item is grounded in the code as it is: for example, there is no rate limiter in the gateway, no
  Content-Security-Policy in nginx, no metrics export, no UI spec files and no CI workflow yet.
* Suggested releases: 1.0.1 (owed checks and CI), 1.1 (ready for a shared environment), 1.2 (scale), 2.0
  (features).
* The PDF tool now lets a long table continue on the next page instead of leaving the page empty.

## After version 1 — UI refresh (16 December 2026)
The first impression, reworked on request:
* **Overview** (the dashboard):
  * **Hero**: a greeting whose verb rolls through move / sync / reshape / validate / migrate, soft moving aurora
    colours, and a scene of the four engines around the DataMine gem with data packets flowing along the links.
    When a migration runs, its source and target light up and the flow speeds up.
  * **Pills**: system status, a streak of days with migrations, and a Ctrl K hint.
  * **KPI tiles**: a connection health bar, a live counter, a 14-day sparkline with the week-over-week trend, and
    a success-rate bar.
  * **Live now**: the running migration with an animated pipe between the engines, percentage, rows, speed (from
    the server), time left, and each table's progress. Without one, a calm state with the last finished run.
  * **Get started**: a five-step checklist for new installs (connection, test, schema sync, migration, clean
    finish) with the next step highlighted; it hides itself when done or when dismissed.
  * The chart shows the 14-day total and its trend; engines get usage bars and a breakdown by environment;
    activity becomes a timeline.
* **Sign-in page**: beams carrying data from each orbiting engine into the gem, a drifting gradient headline,
  counters (4 engines, 16 directions, 23 transforms), a light running around the sign-in card, and a slight 3D
  tilt towards the mouse.
* **Everywhere**: cards and KPI tiles glow around the mouse pointer (border and inner light), the sticky top bar
  turns to frosted glass once the page scrolls, and a branded loading splash shows until the app starts, already
  in the saved theme.
* **Fixed on the way**:
  * The rows chart's smoothing dipped below zero between days: it now uses monotone curves.
  * The chart's last two date labels could overlap.
  * `scripts/serve-ui.mjs` crashed when a request arrived while the UI was being rebuilt; it now answers 503
    ("reload in a moment") and keeps running.
  * `tests/lib/common.mjs` was committed unformatted.
* **Motion is optional**: with the system's reduced-motion setting, the word stays still, the packets and the tilt
  are off, and every CSS animation is cut short.
* **Verified**:
  * Production build: initial bundle 431 kB (111 kB over the network), 3 kB more than before; no budget warnings;
    Prettier clean.
  * Screenshot review of the overview and sign-in in dark, light, phone size and reduced motion; the full 30-screen
    tour in dark and light with 0 browser problems.
  * The first-run overview on a fresh real backend.
  * `tests/ui-e2e.mjs` 40/40 against the real services and the sample PostgreSQL.

### Every page in the same style (16 December 2026)
* **Page headers**: all 13 pages (connections, explorer, schema sync, sync history, type mappings, migrations, new
  migration, migration detail, users, roles, audit, system health, profile) open with the Overview's look. Each
  header is a glass banner with drifting aurora colours, the page's icon in a floating gradient tile with a
  turning halo, and a large faded watermark of that icon. One shared style plus one line per page
  (`<dm-page-art>`).
* **Motion**: the sections of every page arrive one after another, and so do the first rows of every table.
* **Empty states**: the icon is in the accent gradient, with rings rippling out of its tile.
* **404 page**: the gem with two orbiting rings, a "404" that glitches now and then, "This page took a wrong
  JOIN." with the matching `SELECT … → 0 rows`, and buttons back home or to the command palette.
* **Verified**:
  * Production build 433 kB (111 kB over the network), no warnings, Prettier clean.
  * The 30-screen tour in dark and light: 0 browser problems.
  * `tests/ui-e2e.mjs` 40/40 against the real services.

### Setup on Windows, macOS and Linux (16 December 2026)
* `docs/SETUP.md` (and a PDF) gains "Install the tools", with the exact commands per system:
  * Windows: winget for Git, Java 21, Node.js LTS and Docker Desktop; long paths; the script policy.
  * macOS: Homebrew for Java 21, Node.js 24 with PATH, Docker Desktop and PostgreSQL; Apple silicon notes.
  * Linux: apt and nvm.
  * Plus a table of the same commands on every system, how to update a machine to a newer version, and
    troubleshooting rows for each system.
* **Fixed**:
  * `scripts/build.ps1` called `mvnw.cmd` by its bare name, which PowerShell does not run from the current
    folder: the first start on Windows would have failed at the build step.
  * The PowerShell scripts now turn off Windows PowerShell 5.1's progress bar, which makes every web request
    (the health checks) very slow.
  * The bash scripts fall back to a plain `sort` where `sort -V` is missing (older macOS).

## Release 1.0.1 — proven on every system (16 December 2026)
Backlog items 0.1, 0.2, 0.3 and 1.1: prove what version 1 does, and keep it proven. The list of changes is in
[CHANGELOG.md](../CHANGELOG.md); the tag is `v1.0.1`.
* **Workflows** (GitHub Actions, in `.github/workflows/`):
  * `ci.yml`, on every push and pull request: backend tests with the live PostgreSQL tests and Spotless; the UI's
    Prettier check, production and demo builds; the Linux scripts with the sample PostgreSQL, then
    `tests/smoke.mjs`, `tests/cross-engine.mjs --engines postgresql` (sync and copy through the API) and
    `tests/ui-e2e.mjs`; the Docker platform with the same tests and a restart that must keep the data
    (`smoke.mjs --expect-data`); on Windows, in PowerShell 5.1 and 7, `start.ps1`, `status.ps1`, the smoke test
    and `stop.ps1`.
  * `macos.yml`: the shell scripts on an Intel Mac (`macos-26-intel`), with Postgres.app for the sample
    PostgreSQL. Apple silicon (`macos-latest`) only on demand ("Run workflow" → "Also on Apple silicon"): GitHub's
    queue for it often never starts the job, and a job that never starts marks the run as failed even with
    `continue-on-error`.
  * `engines.yml`: the four sample databases in Docker, then `tests/cross-engine.mjs --require` over all 16
    directions. Nightly, on demand, and on changes to the engine, the samples or the test.
  * `.github/scripts/noted.sh` runs a step and, if it fails, turns the end of its output into annotations, which
    GitHub shows on the run's page without sign-in.
* **Cross-engine test flow**: for each direction, sync the tables, copy the data, then add the foreign keys (the
  target may still hold rows from another direction until the copy replaces them). One "Cross-engine results"
  annotation lists every direction.
* **Found and fixed by the new checks** (each is in the changelog):
  * Oracle metadata: `ORA-17027` because the `LONG` column default was read after later columns
    (`MetadataReader.readColumns` now reads in order; the Oracle driver also gets
    `useFetchSizeWithLongColumn`).
  * Oracle to PostgreSQL and SQL Server: a foreign key column `NUMBER(19)` referencing an identity `NUMBER` became
    `NUMERIC(19)` against a `BIGINT` key. `TableModelBuilder.linkKeys` gives such columns the key's type; used by
    the schema plan and by the migration's prepare step. New test
    `SyncPlannerTest.keysReferencingADecimalIdentityGetItsBigintType`.
  * Windows: `mvnw.cmd` by full path, npm's warnings no longer stop PowerShell 5.1 (`Invoke-Native`), and the
    health checks ask for JSON, convert the bytes and use `127.0.0.1`.
  * Docker: the nginx cache rule's regular expression is quoted, so the UI container starts. The image build
    failed once because the Maven wrapper's single download of Maven failed (`wget: Failed to fetch`, after
    0.4 s): `backend/Dockerfile` now runs `mvnw -v` up to four times, 15, 30 and 45 s apart, before the build
    (checked with a wrapper that fails 0, 2 and 4 times).
  * After the Docker restart, the gateway reported two services DOWN for a while: Eureka's read-only response
    cache (refreshed every 30 s) hid their new registrations. The discovery server now sets
    `use-read-only-response-cache: false`; measured with the discovery server and one service, a registration is
    visible after 0.02 s (4.5 s and up to 30 s before). `tests/smoke.mjs` also gives the services up to 60 s
    (`SMOKE_WAIT_SECONDS`) to show UP.
  * macOS on Intel: Homebrew has no Intel bottles any more (PostgreSQL, Node.js and Git compile from source), so
    `brew install postgresql@17` ran for over ten minutes. The macOS job installs Postgres.app 2.9.7 (PostgreSQL
    17, Intel and Apple silicon) instead, which `sample-pg.sh` and now `check.sh` find. `docs/SETUP.md` has the
    Intel Mac steps.
* **Version** 1.0.1 in the Maven build, `frontend/package.json` and `tests/package.json`.
* **Verified** on GitHub at `b96142a`, the release code. The commits after it add this documentation, Apple
  silicon on demand and the Maven download retry; `v1.0.1` goes on the last one once its CI and Engines runs pass
  (macOS ran on the commit before it, as the Dockerfile is not used there):
  * CI: every job passes: backend, UI, Linux, Docker with the restart, Windows in PowerShell 5.1 and 7. (At
    `9380700` the Docker restart check had failed on the registry delay.)
  * macOS on the Intel Mac: Postgres.app, `check.sh`, the sample PostgreSQL, `start.sh` (full build), the smoke
    test, the API test and `stop.sh` all pass.
  * Engines: 16 of 16 directions pass (the same at `6bec6e9`).

    | From \ to | PostgreSQL | Oracle | SQL Server | Db2 |
    |---|---|---|---|---|
    | **PostgreSQL** | 6 s | 15 s | 6 s | 20 s |
    | **Oracle** | 7 s | 5 s | 12 s | 20 s |
    | **SQL Server** | 4 s | 5 s | 6 s | 20 s |
    | **Db2** | 13 s | 14 s | 14 s | 26 s |

* **Left for later**: live tests per engine inside the Maven build (the Engines workflow covers the four engines
  through the API), and "require status checks to pass" for `main`, which is a repository setting.

## Phase 9 — Keep targets in sync (17 December 2026)
The first phase of release 1.1 ([PLAN.md](PLAN.md), section 5): a load mode "insert or update", and incremental
copies that read only the rows added or changed since the last run. The user's side is in
[CHANGELOG.md](../CHANGELOG.md), the API in [API.md](API.md) ("Load modes", "Incremental tables").
* **Engine** (`datamine-dialect`):
  * `SqlBuilder` builds the new statements for every dialect, with quoted names: `update` (SET by key), `exists`,
    `max`, `window` and `and`.
  * `Watermarks`: the column kinds that can carry a mark (`TINYINT, SMALLINT, INTEGER, BIGINT, DECIMAL, DATE,
    TIMESTAMP, TIMESTAMP_TZ`). Marks are text (`2026-12-17T13:34:08.365`, digits for numbers), compared by value
    and decoded for binding. A mark that no longer fits the column fails with "... reset it".
* **Migration service**:
  * `LoadMode.UPSERT`. The writer handles each chunk in two batches: an UPDATE by primary key for every row, then
    an INSERT of the rows the update did not find. Without MERGE, it is the same on all four engines and binds
    large values like a plain insert.
    * When a driver answers `SUCCESS_NO_INFO`, and for tables whose columns are all key columns, one exists probe
      per row decides.
    * Identity (generated) columns are never set. Two rows with the same key in one chunk: the last wins.
    * The target's primary key must be among the copied columns. The prepare step checks existing targets before
      anything is written, so a target without a key fails at once with the reason.
  * Incremental tables, `TableSpec.incrementalColumn`:
    * Checked when created: the column exists, its type can grow, and the load mode is not `TRUNCATE_INSERT`.
      A row limit is refused too.
    * The prepare step fixes the window (from the last mark up to `MAX(column)` under the table's filter) and
      saves it, so `restart` continues in the same window. Only windowed reads use a `PreparedStatement`; full
      copies stay plain statements, so PostgreSQL's `?` JSON operators keep working in filters.
    * The mark moves when the table completes. `POST /api/migrations/{id}/reset-incremental` clears it (audited as
      `MIGRATION_RESET_INCREMENTAL`).
  * Counting: `rowsUpdated` is stored and `rowsInserted` is derived (`rowsWritten` − `rowsUpdated`), so rows from
    1.0 read correctly. The row-count check expects the rows before the run plus the rows inserted. The log's
    "Done" line gives both numbers, and a last line says where the next incremental run starts.
* **Upgrade from 1.0** (`datamine-common`): Hibernate had created H2 `ENUM` columns for enum fields (on PostgreSQL,
  `CHECK` lists), and they refuse new values such as `UPSERT` or a new permission. `EnumColumnUpkeep` runs when
  each service with a database starts (an auto-configuration). It changes such columns to `VARCHAR(64)` and drops
  `CHECK` constraints that only list values. It logs every change and never stops a start. It can be switched off
  with `datamine.enum-upkeep.enabled=false`.
* **UI**:
  * Table settings: "New or changed rows only", offering the columns that can grow (numbers, dates and times; not
    SQL Server `rowversion`).
  * Wizard: three load-mode cards, "Replace", "Append" and "Insert or update". An incremental table switches the
    migration to "Insert or update" (with a note) and disables "Replace". The review shows the mode.
  * Migration page:
    * inserted and updated rows in the figures and the table facts, and an icon on incremental tables;
    * this run's window and where the next run starts (`2026-12-17 13:34:08.365`, numbers grouped);
    * "Read all again" for one table, or for all of them;
    * "Run again" says what the next run does in each mode.
  * Demo mode does the same, with a seeded "Ledger sync (incremental)" migration and three runs.
* **Tests**:
  * `SqlBuilderTest`: the statements and the marks.
  * `EnumColumnUpkeepTest`: on H2, and on live PostgreSQL.
  * `PostgresMigrationTest`, four new tests:
    * insert or update over four incremental runs, the last after a reset;
    * append by id;
    * the checks when a migration is created;
    * a target without a key.
  * New `tests/incremental.mjs`, in CI (PostgreSQL) and in the Engines workflow (all four engines). It runs a
    round trip PostgreSQL → engine → PostgreSQL, using incremental insert-or-update by a change time:
    * 30,000 rows, then 1,000 changed and 2,000 new;
    * the second run of each leg must insert exactly 2,000 rows and update the changed ones;
    * every change must be back in PostgreSQL;
    * then long text: notes of 12,000 characters inserted, 20,000 (about 40 KB) updated in place, and read back.
* **Verified** (on this machine, with the sample PostgreSQL):
  * Backend `verify` on all modules with the live PostgreSQL tests: 116 tests, none skipped. Spotless passes.
  * UI: production, development and demo builds; Prettier.
  * Upgrade, on copies of real 1.0 databases:
    * the six services started on them and changed 20 columns in four services;
    * all values and `NOT NULL` were kept, and a second start changed nothing;
    * 1.0 migrations read with inserted = written and updated = 0.
  * On that upgraded stack:
    * `smoke.mjs`: sign-in and the six services. The UI check fails only because no UI was served on port 4200
      at that moment.
    * `cross-engine.mjs --engines postgresql`.
    * `incremental.mjs --engines postgresql`, run twice in a row: second runs with 2,000 inserted and 1,000
      updated, and the notes of 20,000 characters equal on both sides.
    * The 40-check `ui-e2e.mjs`.
    * Screenshots of a real incremental migration in both themes.
* **Decisions and limits**:
  * Deleted source rows stay in the target. That needs change data capture (backlog 3.7).
  * Rows whose column is null are copied by the first run only.
  * The window's upper bound is fixed before the copy, so rows arriving during a run wait for the next run and
    are never half-read.
  * With insert or update, the lower bound is inclusive: rows that share the mark's value (the same
    millisecond) are read again and updated, never lost. With append it is strict, which suits an id.
  * SQL Server's legacy `datetime` rounds to 1/300 s. Both bounds compare the same way, so a row on a boundary
    can wait for the next run, but it is never lost or copied twice.

## Phase 10 — Schedules and run history (17 December 2026)
The second phase of release 1.1 ([PLAN.md](PLAN.md), section 5): migrations that start by themselves, and a
history of every run. The user's side is in [CHANGELOG.md](../CHANGELOG.md), the API in [API.md](API.md)
("Schedules", "Run history", and `/internal/auth/run-as` under the internal endpoints).
* **Rules** (`ScheduleRules`, migration-service):
  * Six kinds:
    * `HOURLY`: every 1, 2, 3, 4, 6, 8 or 12 hours, at a chosen minute;
    * `DAILY`, `WEEKDAYS` and `WEEKLY` (chosen days);
    * `MONTHLY`: a day from 1 to 28, or the last day (`L`);
    * `CRON`: five fields get `0` for the seconds; six fields and macros such as `@daily` are used as they are.
  * Every kind becomes a Spring `CronExpression`, plus a sentence for people ("Every 6 hours at :20, from 00:20").
  * Times follow the wall clock of an IANA zone (UTC by default). The next time is the rule's next local time,
    placed in the zone:
    * a time in a gap (clocks forward) runs right after it (02:30 → 03:30);
    * in an overlap (clocks back), the first pass is used, and the times in the repeated hour's second pass are
      skipped, so such a time runs once.
  * Checked in the preview and when saved: the rule must come due, and not more often than once a minute.
    Errors name the field.
* **Saving** (`ScheduleService`):
  * One schedule per migration (`MigrationSchedule`, with `@Version`).
  * Whoever saves it becomes its owner, which needs `MIGRATION_RUN` and `CONNECTION_USE`. Saving clears a pause
    and the count of failed starts.
  * Saving and removing are logged on the migration and audited (`SCHEDULE_SAVE`, `SCHEDULE_DELETE`). Deleting a
    migration deletes its schedule and history.
* **Running** (`ScheduleRunner`, its own thread, every `schedule-poll`, 15 s by default). For each due schedule:
  * The previous run is still going: `SKIPPED`. Two runs never overlap.
  * Otherwise migration-service asks auth-service for a token of the owner (`RunAsClient`, through Eureka or
    `DATAMINE_AUTH_SERVICE_URL`). It decodes the token, puts it in the security context, and calls
    `MigrationService.startScheduled`. That is the same start as a person's: the credentials are fetched with that
    token, and the run's trigger is `SCHEDULE`.
  * Owner problems (`404`, `409` or `403` from auth-service, or `403` from the start) switch the schedule off,
    with the reason.
  * auth-service or connection-service does not answer (`503`, no answer, or a token that is not accepted): the
    same due time is tried at every check for up to `schedule-retry` (10 minutes), then it is `NOT_STARTED`.
  * Any other error: `NOT_STARTED`. Three in a row switch the schedule off.
  * An outcome is written only while the schedule still has that due time (`update`), so a schedule saved
    meanwhile keeps the new rule.
  * A time missed while the service was down runs once, at the first check.
* **Tokens for a schedule's owner** (auth-service, `datamine-common`, api-gateway):
  * `POST /internal/auth/run-as` (with the internal key only) gives a token for one minute. It holds only the
    permissions asked for, and only if the user exists, is enabled and still holds them. Grants and refusals are
    audited as `RUN_AS_TOKEN`.
  * These tokens carry the claim `run_as`. The gateway refuses them (a JWT validator), and `RunAsTokenFilter` in
    every service refuses them outside `/internal/**`. So even a leaked one cannot be used on the public API.
* **Run history** (`MigrationRun`, `RunHistory`):
  * A line when a run begins (number, trigger, who), updated when it is resumed (`attempts`) and at the end of
    each attempt: rows read, written, inserted, updated and skipped, tables, warnings, message and duration.
  * A line without a run for each `SKIPPED` and `NOT_STARTED` time.
  * Writing the history never fails a run (a failure is logged).
  * When the service starts, `StartupRecovery` gives migrations from before 1.1 their latest run as the first line.
* **UI**:
  * Migration page:
    * a schedule card: the rule in words, the next run in the schedule's zone and how soon, the owner, the last
      result, and the reason when it was switched off;
    * an on/off switch that asks first when it would take over another user's schedule;
    * "Run it on a schedule" when there is none;
    * the run history: a bar chart of the last 30 runs (height: duration, colour: result) and a table with pages.
  * Schedule editor (a drawer):
    * cards for the kinds; hours and minute, time, day chips, day of the month;
    * a cron field with examples; a time-zone field with suggestions and "Use mine";
    * a live preview of the next five times, in the zone and in the browser's, with errors under the field.
  * New Schedules page (`/schedules`, in the menu and the command palette):
    * counts: on, next 24 hours, did not start, off;
    * a 24-hour time line with every coming run;
    * filters and search, and each schedule with its switch.
  * Migrations list: when each one runs next.
  * Demo mode:
    * the same rules in TypeScript (`mock/schedule-rules.ts`, checked against 22 cases of the Java rules);
    * four seeded schedules with a history;
    * due schedules start while the demo is open.
  * Fixed on the way:
    * The entrance animations of pages, sections, list items and table rows now fill `backwards`. A held end state
      made the page its own stacking context, so the schedule editor opened under the top bar.
    * Tooltips exist only while shown. Hidden ones near the right edge made the Schedules page wider than the
      window.
    * Drawer footers lay out the buttons placed in them, so left-hand buttons such as "Remove" sit on the left
      again.
* **Tests**:
  * `ScheduleRulesTest` (6 tests):
    * presets, zones, weekly, monthly and last day, and the cron forms;
    * summer time in Berlin: gap, overlap, hourly, and the second pass;
    * errors.
  * `ScheduleApiTest` (9 tests), with a clock the test moves and a fake auth-service:
    * preview, permissions and the list;
    * a due start as the owner, with the token passed on to connection-service;
    * skipped while running; switched off when the owner is disabled;
    * waiting for auth-service, then giving up after 10 minutes;
    * three times without a start; delete;
    * a run-as token refused on the API.
  * `AuthApiTest`: run-as tokens (key, claims, one minute, refusals with their messages, audit).
  * `GatewayApiTest`: a run-as token is refused.
  * New `tests/schedules.mjs`, in CI on Linux and in Docker: 25 checks in about 90 s.
* **Verified** (on this machine, with the sample PostgreSQL):
  * Backend `verify` on all modules with the live PostgreSQL tests: 133 tests (17 new), none skipped. Spotless passes.
  * UI: production, development and demo builds; Prettier.
  * The six services started on the Phase 9 data: the history started for 62 migrations with their latest run.
  * On that stack:
    * `schedules.mjs`: 25 checks; the scheduled run started 1.5 s after its time;
    * `smoke.mjs`, and `incremental.mjs --engines postgresql`;
    * the 40-check `ui-e2e.mjs`;
    * screenshots against the real API: the Schedules page, a migration with its schedule and history, and the
      editor. The demo was also captured, in both themes.
* **Decisions and limits**:
  * A schedule runs as whoever saved it last, so a run never has more rights than a person who chose it. Saving
    another user's schedule takes it over (the UI asks first).
  * Run-as tokens last one minute and are used only to start the run. The copy keeps the credentials in memory,
    as for a person's start.
  * Checks run every 15 s, so a run starts up to 15 s after its time.
  * One migration-service instance, as for runs (backlog 2.1). With two, the start refuses a second run, but the
    other instance could record that time as skipped.
  * Monthly schedules offer days 1 to 28 (every month has them); "last day" covers month ends.

## Phase 11 — Notifications and webhooks (18 December 2026)
The third phase of release 1.1 ([PLAN.md](PLAN.md), section 5): DataMine tells people when something needs them,
in the app and in the tools teams already watch. The user's side is in [CHANGELOG.md](../CHANGELOG.md), the API in
[API.md](API.md) ("Notifications", "Watching a migration" and "Integrations"). Everything is in migration-service,
where runs and schedules happen, so there is no new service and no new setup step.
* **Events** (`EventType`): seven to subscribe to (`run.completed`, `run.completed_with_warnings`, `run.failed`,
  `run.stopped`, `schedule.skipped`, `schedule.not_started`, `schedule.paused`), plus `webhook.test` (the test
  button) and `webhook.paused` (in the app only). Each has a level (info, success, warning, error), a label and a
  description, served by `GET /api/integrations/events`.
* **Who is told** (`Notifier`):
  * A run that ends: whoever started it (a person, or the schedule's owner), and everyone watching the migration.
    When a person stops a run, they are not told about it.
  * A schedule that skips a time, does not start or is switched off: its owner and the watchers.
  * A webhook that DataMine switches off: whoever last changed it.
  * The messages and the webhook deliveries are saved in one transaction, after the run's history line. A failure
    there is logged and never fails a run.
  * Hooked in where things end: the batch job listener, the stop of a queued run, the recovery at start-up, and the
    schedule runner. Stopping a queued run now also closes its history line (it stayed "running").
* **The bell** (`NotificationService`, `/api/notifications`): a page of messages (all or unread), a summary (unread
  and the newest id, cheap enough to ask every 15 s), read one, read all, delete. Each user sees and changes only
  their own; anyone else's is "not found". Messages are kept 90 days.
* **Watching** (`MigrationWatch`): `PUT` and `DELETE /api/migrations/{id}/watch` for anyone who may read the
  migration. The migration page shows whether you watch it and how many do. Deleting a migration removes its
  watchers.
* **Webhooks** (`WebhookService`, `/api/integrations`, new permission `INTEGRATION_MANAGE`, held by
  administrators):
  * Three kinds:
    * Slack: an incoming webhook message, with a text (`&`, `<` and `>` escaped, so `<!channel>` in a name
      cannot ping anyone) and blocks: a line with a coloured icon and a link, the message, and the facts;
    * Microsoft Teams: an Adaptive Card 1.4 (a Workflows or connector URL), with a title coloured by level, the
      facts and "Open in DataMine";
    * JSON: the event itself, `{id, type, occurredAt, level, title, message, link, migration, run, schedule}`,
      the last three always present (null when they do not apply).
  * Every message is signed: `X-DataMine-Signature: sha256=<hex HMAC-SHA256 of "<timestamp>.<body>">`, with the
    timestamp in `X-DataMine-Timestamp`, and `X-DataMine-Event`, `X-DataMine-Event-Id` (the same for every
    attempt and resend, so receivers can drop repeats) and `X-DataMine-Delivery`. The page shows Python and
    Node.js code that checks it.
  * The secret (`whsec_` and 32 random bytes) is shown once, when the webhook is added or given a new one. The
    address and the secret are stored encrypted with `DATAMINE_ENCRYPTION_KEY`, each bound to its webhook and
    purpose (AES-GCM associated data). `SecretCipher` moved from connection-service to `datamine-common` for
    this. Afterwards the API shows only a hint of the address (`https://hooks.slack.com/…o9fA`), since Slack's
    carry a token.
  * Names are unique (whatever the case); at least one event; changes, tests, new secrets and resends are
    audited (`WEBHOOK_*`).
* **Addresses** (`UrlGuard`), checked when a webhook is saved and again before every attempt: `http` or
  `https`, no user name or password, and every address the host resolves to must be public. Loopback, private,
  link-local (cloud metadata), carrier-grade NAT, multicast, documentation and other special ranges are
  refused, for IPv4, IPv6 and IPv4 inside IPv6. `DATAMINE_WEBHOOK_ALLOWED_HOSTS` allows hosts, `*.domains`,
  addresses or CIDR ranges anyway (a receiver on the company network). Redirects are not followed. A host that
  cannot be found is refused when saving and tried again when sending.
* **Delivery** (`WebhookDispatcher`, `WebhookSender`):
  * An outbox in the database: each event becomes a delivery per subscribed, switched-on webhook, saved with the
    messages. One thread checks every 3 s and sends up to 20 due deliveries, so a slow receiver never holds up a
    run, and nothing is lost when the service restarts.
  * One `POST` with a 5 s connect and 10 s answer timeout, HTTP/1.1, `User-Agent: DataMine-Webhook/1.1`. The
    first 1 KB of the answer is kept for the log.
  * A network error, a 5xx, 408 or 429 is tried again after 15 s, 1 min, 5 min, 30 min and 2 h (a longer
    `Retry-After` is honoured, up to 2 h). Any other answer is final.
  * After 10 failed deliveries in a row, the webhook is switched off with the reason, audited as done by
    `datamine`, and its last editor gets a message. Switching it back on clears the count.
  * The test button sends at once and shows the answer. Its delivery is held, so the dispatcher cannot send it
    too, and it never counts toward switching off.
  * Resend: a finished delivery goes again as a new delivery with the same event id (`202`).
  * Deliveries of a webhook that was switched off or removed are closed with the reason. Finished deliveries are
    kept 30 days.
* **UI**:
  * The bell in the top bar:
    * the unread count, which rings when it grows;
    * a panel with All and Unread, mark all read, and read or remove per message;
    * each message opens its migration or page;
    * new messages also come as toasts (at most three at once) with "Open migration", except for a run of the
      migration on screen;
    * the tab title counts unread messages ("(2) Dashboard · DataMine");
    * desktop alerts, if you switch them on (the browser asks).
    * It asks every 15 s, at once when the tab comes back, and every minute in the background only with desktop
      alerts on.
  * Migration page: Watch / Watching, with the number of watchers. It is shown to everyone who may read the
    migration; the run buttons stay for those who may run it.
  * New Integrations page (`/admin/integrations`, in the menu and the command palette):
    * cards to start with;
    * a card per webhook: switch, events, last delivery, waiting messages and the reason it was switched off;
    * an editor with the kinds, the address (left empty to keep the old one), events grouped with "Problems only"
      and "Everything", and a new secret;
    * the secret drawer, shown once, with copy and the checking code;
    * the delivery log: status filters, attempts, answer, time, the JSON, and resend.
  * Demo mode:
    * three seeded webhooks (Slack, Teams, and a JSON one switched off after 10 failures), watchers and past
      messages;
    * runs and schedules raise the same events;
    * addresses with "down" in them answer 503.
* **Tests**:
  * `UrlGuardTest` (45 tests): schemes and user info; every refused IPv4 and IPv6 range, IPv4 inside IPv6 included;
    a host with one private address among public ones; the allow list (host, `*.domain`, address, CIDR) and a bad
    entry, which stops the service; hosts that cannot be found; the hint.
  * `WebhookPayloadsTest` (7 tests): the three bodies, escaping, the always-present keys, and the signature against
    values computed independently (with Python's `hmac`), Unicode included.
  * `NotificationApiTest` (7 tests), with a clock the test moves and a receiver on 127.0.0.1:
    * a failed run reaches its starter, its watchers and a signed webhook;
    * messages are per user; permissions;
    * address checks and encryption at rest;
    * the test button and a new secret;
    * retries, Retry-After, switching off, and resend;
    * a schedule switched off reaches its owner, the watchers and Teams.
  * `SecretCipherTest` moved with the cipher. `AuthApiTest` now expects 13 permissions.
  * New `tests/notifications.mjs`, in CI on Linux and in Docker: 31 checks in about 20 s.
  * `ui-e2e.mjs` grew to 48 checks: watching, the bell, and adding (after a refused private address) and deleting
    a webhook. The test now records the address of console errors, so it can expect the refused one's 400.
* **Verified** (on this machine, with the sample PostgreSQL):
  * Backend `verify` on all modules with the live PostgreSQL tests: 192 tests (59 new), none skipped. Spotless
    passes.
  * UI: production, development and demo builds; Prettier.
  * The six services started on the Phase 10 data with `DATAMINE_WEBHOOK_ALLOWED_HOSTS=127.0.0.1`. On that stack:
    * `notifications.mjs`: 31 checks; the resend was tried again 15 s after the 503;
    * `smoke.mjs`, `cross-engine.mjs --engines postgresql`, `incremental.mjs --engines postgresql` and
      `schedules.mjs`;
    * the 48-check `ui-e2e.mjs`.
  * The demo in both themes: the bell, watching, the Integrations page, the editor with a refused address, the
    secret drawer, the delivery log with its JSON, and a toast for a run that ended while on another page.
    Fixed from the pictures: the checking code was wider than the drawer, and a seeded failure showed a time in
    the future.
* **Decisions and limits**:
  * Messages and webhooks are about runs and schedules only. Changes to connections, users or roles stay in the
    audit trail.
  * Webhooks are for administrators: they send data about migrations outside DataMine, and they make DataMine's
    server reach other addresses.
  * The address is checked before each attempt, but a host's DNS could change between the check and the
    connection (DNS rebinding). Fixing that means connecting to the checked address; it is in the backlog.
  * One migration-service instance sends webhooks, as for runs and schedules (backlog 2.1).
  * The bell asks every 15 s instead of a push channel: simpler, and fine for a team-sized tool.

## Phase 12 — Data compare (18 December 2026)
The fourth phase of release 1.1 ([PLAN.md](PLAN.md), section 5): proof that a copy is right, row by row, not only
by its number of rows. The user's side is in [CHANGELOG.md](../CHANGELOG.md), the API in [API.md](API.md) ("Data
compare"). Everything is in migration-service, next to the runs; no new service and no new setup step.
* **Engine** (`datamine-dialect`): `SqlBuilder.keyIn` builds the lookup of a batch of keys, `t."id" IN (?, ?)` for
  one key column and `(t.[A] = ? AND t.[B] = ?) OR (...)` for several.
* **One table** (`TableComparer`):
  * Reads the source as the copy does (`TableSetup.load`: the same filter, row limit and primary-key order; an
    incremental table in full) and passes each row through the same column settings. The source is streamed
    (auto-commit off, rolled back at the end); the target connection has the query timeout as network timeout.
  * Looks the rows up on the target in batches of at most 500 keys (2,000 bind values; 100 for tables with large
    columns). A full batch reuses one prepared statement. Rows are matched by their normalized key; keys left over
    get a second, looser match (text without case, times within the rounding) when that is at most 250,000 pairs.
  * Counts matching, missing, different (per column) and skipped rows (the column settings reject them, as the
    copy does); extra = target rows − (matching + different). Keeps the first 50 different rows (column, source
    value after the settings, target value) and the first 20 missing keys.
  * Lists the extra rows (target keys streamed in order, looked up on the source with the migration's filter) when
    the table has no row limit and no key column is transformed or computed; otherwise only counts them and says
    why.
  * Tables without a primary key, or whose key is not copied in full, compare their numbers of rows (`COUNT`).
    Computed `NOW` and `UUID` columns are not compared. A key value written to a fixed-length `CHAR` key column is
    padded to its length, as the target stores it.
* **Values** (`ValueComparator`): each source value is converted to the target column's type the way `ValueBinder`
  writes it, then compared with the target's value:
  * `''` and `NULL` are the same when Oracle is on either side (an Oracle `NOT NULL` column stores `' '`), and
    PostgreSQL drops NUL characters;
  * numbers by value, rounded half up or half even to the column's scale; `REAL` within 10⁻⁶ (relative) and
    `DOUBLE` within 10⁻¹²; `CHAR` and `NCHAR` without their padding; fixed-length `BINARY` without trailing zero
    bytes;
  * `JSON` by content (numbers as numbers); `XML` without its declaration and the whitespace between tags, then
    parsed (no DTDs, no external entities, secure processing, errors kept quiet) and compared node by node;
  * times within one unit of the target column's precision: SQL Server `DATETIME` 4 ms, `SMALLDATETIME` 30 s, an
    unknown precision 1 µs for timestamps and 1 ms for times; times with a time zone by instant.
  * Values are shown as text: bytes in hex (the first 32 bytes), text cut at 200 characters, with the full length.
* **A compare** (`DataCompare`, `Comparison` and `ComparisonTable` entities, tables `comparison` and
  `comparison_table`):
  * `begin` records it with a row per table; `run` compares the tables one by one and never throws: a table that
    cannot be compared is `FAILED`, and so is the compare. The result is `EQUAL`, `DIFFERENT`, `FAILED` or
    `STOPPED`.
  * Every write, and its log lines, is a transaction of its own, so progress (at most every 500 ms) shows while a
    run's compare step holds its own transaction. The last 20 compares of a migration are kept.
  * Log lines: when it starts, one per table ("all 2000 rows match the source", "299 rows match, 1 different
    (price), 1 extra on the target"), and the outcome ("Data compare finished in 1.4 s: 2 of 4 tables equal,
    2 different (1 row missing, 1 different, 1 extra)").
* **On demand** (`CompareService`, `CompareController`):
  * `POST /api/migrations/{id}/compare` (`MIGRATION_RUN` + `CONNECTION_USE`) answers `202` and compares on a pool
    of `DATAMINE_COMPARE_THREADS` threads (2). One compare per migration at a time (the start is synchronized),
    none while the migration is queued, running or stopping.
  * A list and a detail (`MIGRATION_READ`); keys and values only with `CONNECTION_USE` (`valuesHidden`).
  * Stop: a flag the compare reads between batches; a compare that is part of a run is stopped by stopping the
    run. Audited as `MIGRATION_COMPARE` and `MIGRATION_COMPARE_STOP`.
  * At start-up, a compare left running by a stopped service is marked failed ("The migration service stopped
    while this data compare was running").
* **After every run** (`compareAfterRun`, `CompareTasklet`): the job gets a last step, after the finishing step. It
  checks whether the migration is stopping (at most every 2 s) and stops with it. Differences, or a compare that
  fails, add a warning, so the run ends `COMPLETED_WITH_WARNINGS`. The job is now built with a flow builder.
* **Around it**: while a compare runs, start, resume and delete answer `409`; deleting a migration deletes its
  compares; `MigrationDetail` has the newest compare (`comparison`). A schedule that comes due during a compare
  skips that time, recorded as skipped: it does not count as a run that did not start (three of those switch a
  schedule off). The run context (connections, settings) moved from `MigrationService` to `RunContexts`, shared
  with the compare.
* **UI**:
  * Migration page: a "Data compare" card under the tables and the log.
    * "Compare now" (or "Compare again"), off while the migration runs; Stop while a compare by hand runs.
    * A verdict ("Source and target match", "2 tables of 4 differ", why it failed or who stopped it), the totals,
      and the live progress with the table being compared.
    * A row per table: status, "row count" for tables compared by count, matching, different, missing and extra
      rows, and its own progress. Unfolded: the columns that differ (most first), the different rows with source
      and target values, the missing and the extra keys, and notes; without "Use connections", a note that keys
      and values are hidden.
    * Who started it (or "after run N"), when, how long it took, and the last six compares to switch between.
    * A toast when a compare followed on the page ends; the page and its log are read again.
  * Wizard: "Compare the data after each run" in the options, and in the review. The settings list of the
    migration page shows it.
  * Fixed: the UI used `var(--accent)`, which no theme defines (the accent is `--a1`), so the live dot and the
    running run's colour in the run history were missing; `.dot.accent` added.
  * Demo mode: compares play out over a few seconds and can be stopped. The HR copy has rows changed by hand
    (three different rows in two tables, one deleted, two added) and a compare that found them; the incremental
    ledger sync compares after every run; the draft's compare fails (its target table does not exist yet). Runs,
    starts, deletes and schedules wait for compares as on the server.
* **Tests**:
  * `ValueComparatorTest` (8 tests): numbers and scales, floats, text with padding, empty strings and NUL
    characters, JSON, XML (a DTD with an external entity is refused, not read), bytes, UUIDs and dates, times and
    precisions, keys, and how values are shown.
  * `PostgresCompareTest` (3 tests, live PostgreSQL): equal after a copy with column settings, then every kind of
    difference between two schemas (different, missing and extra rows with their keys, columns and values, a
    composite key, a masked column, a table compared by count), what a viewer sees, the list, and deleting; a
    compare after every run (an extra row makes the run "with warnings", then a clean run compares equal); and
    200,000 rows compared in about 4 s while start, delete and a second compare answer `409`, stopped by an
    operator before the end ("Stopped by op").
  * `MigrationApiTest`: the compare's permissions (`403` without them, `401` without a token) and `404`s.
    `ScheduleApiTest`: a schedule due during a compare skips the time without counting a failure. `SqlBuilderTest`:
    the key lookups.
  * `cross-engine.mjs` turns on the compare after the run and fails a direction unless it finds every row equal,
    printing the first differences. In CI on Linux, in Docker and on macOS (PostgreSQL), and in the Engines
    workflow (all 16 directions).
  * `ui-e2e.mjs` grew to 56 checks: a compare after the copy must be equal (transforms included); then a price is
    changed, an order line deleted and a product added on the target with SQL, and the next compare must list
    exactly those three with their keys and values; a viewer sees the counts but not the keys and values.
* **Verified** (on this machine, with the sample PostgreSQL):
  * Backend `verify` on all modules with the live PostgreSQL tests: 205 tests (13 new), none skipped. Spotless
    passes.
  * UI: production, development and demo builds; Prettier. The demo checked in a browser, dark and light.
  * The six services started on the Phase 11 data (the new tables and column were added at start). On that stack:
    * `ui-e2e.mjs`: 56 checks;
    * `cross-engine.mjs --engines postgresql`: 142,300 rows copied, then compared equal in 1.3 s;
    * `smoke.mjs`, `incremental.mjs --engines postgresql`, `schedules.mjs` and `notifications.mjs`.
* **Decisions**:
  * Row by row in DataMine rather than sums or hashes in each database: it shows which rows and values differ,
    works the same on the four engines, and compares after the same column settings. The cost is reading every
    row once more; a range checksum for very large tables is in the backlog (2.4).
  * Values are compared as the target stores them, so the engines' known differences (empty text in Oracle,
    padding, scale, time precision) are not reported as changes, while a real change is.
  * One compare at a time per migration, and no run while it compares: a compare of a target that is being
    written would report the run's own rows.

## Phase 13 — SQL workspace (18 December 2026)
The fifth phase of release 1.1 ([PLAN.md](PLAN.md), section 5): questions about the data answered with SQL, in
DataMine, with no way to change anything. The user's side is in [CHANGELOG.md](../CHANGELOG.md), the API in
[API.md](API.md) ("SQL workspace"). Everything is in connection-service, next to the explorer; no new service and no
new setup step.
* **The statement check** (`datamine-dialect`, `ReadOnlySql.check`), the first of several guards:
  * Splits the text into tokens the way each engine does: comments, strings and quoted names with each engine's
    rules (PostgreSQL dollar quotes and `E'...'`, Oracle `q'[...]'`, SQL Server `[names]`). What could be read two
    ways is refused instead of guessed: a comment inside a comment, a string that never closes, control
    characters.
  * Accepts one statement (a `;` may only end it) whose first word reads: `SELECT` or `WITH`; on PostgreSQL also
    `VALUES`, `TABLE`, `SHOW` and `EXPLAIN`; on Db2 also `VALUES`.
  * Refuses, wherever they stand outside quotes, the words that change something: `INSERT`, `UPDATE`, `DELETE`,
    `MERGE`, `INTO` (`SELECT ... INTO` creates a table), DDL, grants, `COMMIT`, `ROLLBACK`, `CALL`, `EXEC`;
    `ANALYZE` on PostgreSQL (`EXPLAIN ANALYZE` runs the statement); on SQL Server, where statements need no
    separator, the statements that act on the server, locking hints and `OPENROWSET`-like reads; `NEXT VALUE` on
    SQL Server and Db2.
  * Refuses, quoted or not, functions that act outside the query: sequence steps, and per engine links to other
    databases, server signals, files, network and job packages (`dblink`, `pg_read_file`, `set_config`,
    `UTL_HTTP`, `DBMS_SCHEDULER`, `HTTPGET` and others).
  * Returns the statement without what surrounds it (blanks, comments, a final `;`). Each refusal says what to do,
    and a table or column named like a refused word works in quotes.
* **Running a query** (`QueryService`):
  * A new connection for each query, with the time limit as network timeout, auto-commit off and `setReadOnly` as
    a hint. PostgreSQL and Oracle then start `SET TRANSACTION READ ONLY` (Oracle's driver only records the flag),
    and PostgreSQL turns `standard_conforming_strings` on, as the check reads strings that way. SQL Server and Db2
    have no read-only transaction: there the check, the rollback and the database user's own rights are the
    guards.
  * The schema asked for: PostgreSQL `search_path`, Oracle `CURRENT_SCHEMA`, Db2 `SET SCHEMA`; SQL Server keeps the
    user's default schema.
  * Escape processing off, `DATAMINE_SQL_TIMEOUT` (60 s), one row more than the limit read to tell whether there
    were more, values converted as in the explorer, at most 10 million characters per result. The transaction is
    always rolled back.
  * At most `DATAMINE_SQL_MAX_RUNNING` (8) queries at a time, 2 per person (`429`). A query is stopped by the id
    the page gave it (`Statement.cancel`); a stop that comes before the statement exists is kept.
  * Every query, refused ones too, goes into its author's history (`SUCCESS`, `FAILED`, `REFUSED`, `STOPPED`,
    `TIMEOUT`; the newest 100 per person are kept) and the audit trail (`QUERY_RUN`).
  * Saved queries (`SavedQueryService`): private or shared, names unique per person, 200 per person, changed or
    deleted only by their owner; audited.
* **Permission `QUERY_RUN`** ("Run queries", group Connections), for `ADMIN` and `DATA_ENGINEER`; running also
  needs `CONNECTION_USE`. Existing installations: system roles now record which version of the defaults they
  have. At start-up auth-service gives each role the permissions added since then, once (`SystemRoles.UPGRADES`,
  `DataSeeder.upgrade`), so a permission an administrator removes later stays removed. The gateway sends
  `/api/queries/**` to connection-service.
* **UI** (`features/sql`, route `/sql`, needs `QUERY_RUN` and `CONNECTION_USE`):
  * Connections as pills, a schema picker, the row limit (100 to 10,000, remembered), a warning on `PROD`
    connections.
  * The schema's tables and views with a filter; unfolded, their columns and types. A click puts a name in the
    query (quoted where needed); ▶ runs `SELECT *` on the table.
  * The editor (`SqlEditor`, `core/sql-text.ts`) is a textarea over a highlighted copy of its text, with no editor
    library: keywords, functions, types, strings, numbers, names and comments in colour, and the words that change
    data underlined. Completion of tables, columns (also after `alias.`), keywords and functions. Ctrl+Enter runs
    the selection or the statement under the cursor, Esc stops, Ctrl+/ comments lines, Shift+Alt+F formats (a
    small formatter), Tab indents, Ctrl+S saves. The text is kept between visits.
  * Results in a grid: types under the names, numbers to the right, `NULL` marked, sort, filter, double-click to
    copy a value, 500 rows at a time. Copy as tab-separated text, CSV (with a BOM for Excel; text that a
    spreadsheet would read as a formula gets an apostrophe) and JSON. An error is shown by its kind (refused, not
    sent, stopped, too long, too many at once, unreachable, the database's own message), with what to do.
  * History and Saved tabs; a drawer to save (name, description, remember the connection and schema, share).
  * A "Query" button in the explorer, the sidebar entry and the command palette.
  * Fixed: the explorer's schema list showed the first schema when the page opened on another one (the value was
    set before the options existed; the options now carry `selected`). A change of the address's query alone faded
    the whole page out and in (router view transitions), and clicks went nowhere while it did: when the page's
    path stays the same, the transition now runs without animation (`onViewTransitionCreated` in `app.config.ts`
    marks it, `_base.scss` turns the fade off). `skipTransition()` was tried first: the router logs every skipped
    transition as an error in development builds.
* **Demo mode** (`mock/sql-engine.ts`): a small SQL engine over the sample tables, one table per query:
  `SELECT [DISTINCT] [TOP n] ... FROM [schema.]table` with `WHERE`, `GROUP BY`, `HAVING`, `ORDER BY`, each engine's
  row limit (`LIMIT`/`OFFSET`, `OFFSET ... FETCH`, `ROWNUM`, `TOP`), aggregates and common functions, PostgreSQL's
  `TABLE`, `EXPLAIN` and `SHOW`, Oracle's `DUAL` and Db2's `SYSIBM.SYSDUMMY1`. It answers in each engine's own words
  (names, types, `ORA-00942`, `Invalid column name`, `SQL0204N`); joins, subqueries and the like get a message that
  the demo does not run them. The server's check (with its messages) runs first; history, four saved queries,
  stop, the time limit and the audit work as on the server; `pg_sleep` gives a query to stop.
* **Tests**:
  * `ReadOnlySqlTest` (10 tests): queries that read run as typed; one statement; statements that do not read, and
    writes inside reading ones, are refused; SQL Server statements without separators; words split where each
    engine splits them; text that engines read differently is refused; each engine's strings hide what is in them;
    functions that act outside the query are refused, in quotes too.
  * `QueryApiTest` (4 tests): the permissions (`403`, `401`), refusals kept in the history and the audit trail,
    the newest 100 queries kept per person, and saved queries (private unless shared, only their owner changes
    them, names, limits).
  * `PostgresQueryTest` (2 tests, live PostgreSQL): queries with the schema, limits and types; a `SELECT` that
    calls a function which writes passes the check and is stopped by the read-only transaction; the time limit;
    the history; and a running query stopped, two per person.
  * `AuthApiTest`: 14 permissions, and the upgrade of an existing installation's roles.
  * `queries.mjs` (new): on every engine, results, the row limit, column types, the schema, the read-only
    transaction (PostgreSQL), a database error, four refusals, a long query stopped and the history; then saved
    queries, who may run queries, and the audit trail. In CI on Linux, in Docker and on macOS (PostgreSQL), and in
    the Engines workflow (all four).
  * `ui-e2e.mjs` grew to 63 checks: the explorer opens its table in the workspace, a grouped query adds up to the
    2,000 customers, a `DELETE` is refused, the history lists both, a query is saved with Ctrl+S; a viewer has no
    SQL workspace and is sent away from its address.
* **Verified** (on this machine, with the sample PostgreSQL):
  * Backend `verify` on all modules with the live PostgreSQL tests: 222 tests (17 new), none skipped. Spotless
    passes.
  * UI: production, development and demo builds; Prettier. The demo checked in a browser, dark and light, at
    desktop and phone widths: every kind of result and error, completion, the statement under the cursor, stop,
    history, saved queries, Explorer to workspace; no console errors.
  * The six services started on the Phase 12 data: the data engineer role got `QUERY_RUN` once, and the new tables
    were added at start. On that stack:
    * `queries.mjs --engines postgresql`: 19 checks; `ui-e2e.mjs`: 63 checks;
    * `smoke.mjs`, `cross-engine.mjs --engines postgresql` (142,300 rows, compared equal), `incremental.mjs`,
      `schedules.mjs` and `notifications.mjs`.
* **Decisions**:
  * Read-only by several guards, none trusted alone: the check refuses what is not plainly a reading statement,
    the transaction is read-only where the engine has one and always rolled back, and the query runs as the
    connection's database user, whose rights are the real limit. For the workspace on production databases, a
    connection whose user may only read is the advice.
  * One table per query in demo mode: enough to show the workspace in each engine's dialect without writing a
    database in the browser. The real workspace runs any reading statement the database runs.
  * The editor is a textarea with a highlighted copy behind it rather than an editor library: no new dependency,
    native undo, selection, scrolling and accessibility, and the highlighting needs only the tokenizer the page
    has anyway.

## Phase 14 — Find, act on many, report (18 December 2026)
The last phase of release 1.1 ([PLAN.md](PLAN.md), section 5): less clicking and searching in everyday work. The
user's side is in [CHANGELOG.md](../CHANGELOG.md), the API in [API.md](API.md) ("Several migrations at once", and
the new filters of `GET /api/migrations`). One new endpoint in migration-service; the rest is UI. No new setup step.
* **Migrations API** (migration-service):
  * `GET /api/migrations` takes `engine` (the source or the target type; an unknown name is a `400` that names the
    four) and `connection` (the source or the target connection's id), beside `status` and `search`; `search` now
    also matches both connections' names and both schemas.
  * `POST /api/migrations/bulk` (`MigrationBulk`): `{action, ids}` with `START`, `RESUME`, `STOP` or `DELETE` and 1
    to 100 ids. It calls the same service methods as the single endpoints, one migration after the other, in the
    order given and each id once. A refusal (`ApiException`) becomes that migration's result (`ok: false`, its
    status now, the message); anything unexpected is logged and reported as "It could not be done: …". So one
    migration never holds up the others. Start and resume need `CONNECTION_USE`, as their single endpoints do
    (`403` before anything is done). Each change is audited by the method it calls.
* **UI**:
  * Migrations page: an engine and a connection filter below the statuses, beside the search (all kept in the
    address). With `MIGRATION_RUN`, a checkbox per migration and one for the page (half-ticked when part of it is
    chosen), and a sticky bar with a button per action that counts the selected migrations it applies to, plus a
    clear button; Esc clears too. Start, stop and delete ask first. Then a toast, and when some were not changed,
    a callout that lists them with the reason. Changing pages clears the selection.
  * The command palette (`shared/command-palette.ts`) searches as you type (debounced, one request per kind, shown
    as each answers, older searches cancelled): migrations (server search, 5), connections (server search), saved
    queries (with `QUERY_RUN` and `CONNECTION_USE`), schedules, and the tables of up to three schemas browsed lately
    (table lists cached while the palette is open). Each kind only for those who may open it. With nothing typed,
    "Recent" comes first.
  * Recent items (`core/recent.service.ts`): migrations opened, connections and tables picked in the explorer,
    saved queries opened; the 12 newest per user in `localStorage` (`dm.recent.<username>`), in-app links only.
  * The SQL workspace opens `?saved=<id>` (the palette's link to a saved query): opened, not run. A deleted or no
    longer shared one is dropped from Recent, with a note.
  * Keyboard shortcuts (`layout/shortcuts.ts`): `?` lists them (the SQL workspace's too); `g` then a letter goes
    to a page (14 pages, each only with its permission); `n` then `m` or `c` starts a migration or a connection;
    `/` goes to the page's search box (or opens the palette when the page has none). After `g` or `n`, a hint shows
    the choices for two seconds. Keys typed into a field, keys with Ctrl, Alt or ⌘, and keys while a dialog or the
    palette is open are left alone.
  * The migration report (`features/migrations/migration-report.*`, route `/migrations/:id/report`,
    `MIGRATION_READ`, outside the shell): a verdict sentence (amber when the row counts or the data compare of the
    latest run disagree), the source and target, the latest run's figures, the tables with their checks, the latest
    compare, the options, the last 10 runs, and the warnings and errors of the latest run (its log read 500 lines
    at a time, at most 20,000). The page is a sheet of paper with its own light colours in both themes. In print
    (`@media print` in the component and `_base.scss`) the app's background, toasts and buttons are left out, small
    sections stay on one page and table headings repeat. The page title becomes the migration's name, so a saved
    PDF gets a sensible file name. "Download CSV" writes one line per table, with the SQL workspace's CSV writer.
    The options and per-table settings are described by the same code as on the migration page
    (`migration-text.ts`).
  * Fixed: the Connections page opened its form from `?new=1` and `?edit=<id>` only when it was first opened, so
    the palette's "New connection" did nothing on that page; it now follows the address. The palette lost keys
    typed between Ctrl+K and its search box taking the focus, and when it closed before that focus came, the
    closing box took the focus and the keys meant for the page (found by the browser test): early keys now go into
    the search, and the box takes the focus only while the palette is open.
* **Demo mode**: the same filters and the bulk endpoint, with the server's messages; the palette's search, Recent,
  the shortcuts and the report work in the demo too.
* **Docs tooling**: `scripts/docs/md2pdf.py` keeps a paragraph that is bold only (such as "**Phase 14 — …**") on
  the page of what follows it.
* **Tests**:
  * `MigrationBulkApiTest` (5 tests): the engine and connection filters (and an unknown engine); a result per
    migration (a draft that cannot be stopped, an unknown id, a draft that cannot be resumed, a delete with a
    repeated id, in order); start, fail and resume as attempt 2 of run 1; permissions (a viewer gets `403`, an
    operator without `CONNECTION_USE` may delete but not start, no token `401`); validation messages.
  * `ui-e2e.mjs` grew to 78 checks: the report (tables, row counts, the compare's result), ready to print, and its
    CSV; the palette finds this run's migration, connection and saved query, opens the migration and lists it in
    Recent; `g m` and `?`; the connection filter shows this run's three migrations; Esc clears the selection; two
    drafts made through the API are deleted together and are gone on the server; a viewer gets no checkboxes.
  * Fixed: `queries.mjs` compared Db2's `CURRENT SCHEMA` without trimming it (Db2 pads it with blanks). It was the
    only failure of phase 13's Engines run, fixed in 979150f.
* **Verified** (on this machine, with the sample PostgreSQL):
  * Backend `verify` on all modules with the live PostgreSQL tests: 227 tests (5 new), none skipped. Spotless
    passes.
  * UI: production, development and demo builds; Prettier. The demo checked in a browser, dark and light, at
    desktop and phone widths: the filters, selecting, Esc, the bulk bar, the palette's search (typed at once after
    Ctrl+K) and Recent, `?`, `g` and `n` sequences, `/`, and the report on screen, printed (two A4 pages) and as
    CSV, for a draft and for a migration that does not exist; no console errors.
  * The six services rebuilt and started on the Phase 13 data. On that stack:
    * `smoke.mjs`; `ui-e2e.mjs`: 78 checks, with only the three expected console errors;
    * `queries.mjs --engines postgresql`: 19 checks; `cross-engine.mjs --engines postgresql`: 142,300 rows,
      compared equal; `incremental.mjs`; `schedules.mjs`: 25 checks; `notifications.mjs`: 31 checks.
* **Decisions**:
  * Bulk actions run the single actions one by one in one request and answer per migration, rather than all or
    nothing: each migration is independent (a run starts its own job), and a list of what was not done, and why,
    is more useful than a batch refused whole.
  * The report is a web page made for printing, not a generated PDF: no PDF library on the server or in the
    browser, the same page serves the screen, and the browser's PDF keeps selectable, searchable text.
  * Recent items stay in the browser, per user, and hold only names and links: nothing on the server for something
    this personal, and every page still checks permissions when it is opened.
  * Shortcuts are single keys and two-key sequences, never Ctrl or Alt combinations, so they cannot clash with the
    browser, the operating system or the SQL editor.

## Release 1.1.0 — productivity (18 December 2026)
Phases 9 to 14 ([PLAN.md](PLAN.md), section 5). The list of changes and the upgrade steps are in
[CHANGELOG.md](../CHANGELOG.md); the tag is `v1.1.0`.
* **Version** 1.1.0 in the Maven build, `frontend/package.json` and `tests/package.json` (and their lock files),
  and in the manual start steps of `docs/SETUP.md`.
* **Fixed for the upgrade**: `jar_for` (`scripts/lib.sh`) and `Get-ServiceJar` (`scripts/lib.ps1`) took the first
  jar of a service by name. The build does not clean `target/`, so after `git pull` and `start --build` the
  previous version's jar (`-1.0.1.jar`, which sorts before `-1.1.0.jar`) would have started instead of the new
  one. They now take the newest. On this machine's build folder, which holds the 1.0.0-SNAPSHOT, 1.0.1 and 1.1.0
  jars of every service, the old function picked the 1.0.0-SNAPSHOT jars of all six services (so an upgrade from
  1.0.0 to 1.0.1 kept running 1.0.0), the new one the 1.1.0 jars; also checked in a folder whose path has a
  space. The Windows jobs of CI run the PowerShell version. Docker was never affected (its build context leaves
  `target/` out).
* **Upgrading** keeps the data: each service adds its new tables and columns at start, `EnumColumnUpkeep` widens
  the H2 enum columns that gained values, and auth-service gives the data engineer role "Run queries" once. The
  stack on this machine has kept its data since 17 December and was upgraded on it at every phase since.
* **Verified** on GitHub at `bb42094`, the Phase 14 code, the last code of the release. The release commit adds
  the version, the jar fix and this record; `v1.1.0` goes on it once its own CI, macOS and Engines runs pass.
  * CI: every job passes: backend with the live PostgreSQL tests and Spotless; UI (Prettier, production and demo
    builds); Linux (the scripts, the sample PostgreSQL, `smoke.mjs`, `cross-engine.mjs` with the compare,
    `incremental.mjs`, `schedules.mjs`, `notifications.mjs`, `queries.mjs`, and the browser test's 78 checks);
    Docker with the restart; Windows in PowerShell 5.1 and 7.
  * macOS on the Intel Mac: `check.sh`, the sample PostgreSQL, `start.sh` (full build), `smoke.mjs`,
    `cross-engine.mjs` with the compare, `queries.mjs` and `stop.sh`.
  * Engines: every step passes: the 16 directions between the four engines with the compare after each copy,
    incremental copies through every engine, and the SQL workspace on every engine. Phase 13's one failure there
    (Db2's padded schema name in `queries.mjs`) was fixed by 979150f, whose runs all passed too.
* **Verified** on this machine: the 1.1.0 build (all six jars `-1.1.0.jar`, the ones the fixed scripts pick) on
  the upgraded data: `smoke.mjs`, and `ui-e2e.mjs` with 78 checks and only the three expected console errors.

## Phase 15 — Versioned database changes (21 December 2026)
The first phase of release 1.2 ([PLAN.md](PLAN.md), section 5; backlog 1.2): the services' tables come from
numbered Flyway scripts instead of Hibernate's `ddl-auto: update`, and databases made by 1.0 and 1.1 are taken
over in place. The user's side and the upgrade steps are in [CHANGELOG.md](../CHANGELOG.md); how to upgrade, back
up and add a script is in [SETUP.md](SETUP.md#upgrading). No new setup step: each service's first start does it.
* **Flyway** 12.11 (managed by Spring Boot 4.2) in auth-, connection-, schema- and migration-service
  (`spring-boot-starter-flyway`, `flyway-database-postgresql`). The settings are shared, in `datamine-common.yml`:
  `spring.flyway.locations: classpath:db/migration/{vendor}` (the folder `h2` or `postgresql`),
  `baseline-on-migrate: true` with `baseline-version: 0`, and `spring.jpa.hibernate.ddl-auto: validate` in place
  of each service's `update`.
* **V1** (`db/migration/{h2,postgresql}/V1__initial_tables.sql` in each service): the tables of 1.1, from the DDL
  Hibernate generates for the entities with each dialect, enum value lists left out. Hibernate's names for foreign
  keys and unique constraints are kept, so they are the same in old and new databases. Every statement adds only
  what is missing:
  * `create table if not exists`, then `add column if not exists` for the columns 1.1 added to tables of 1.0
    (`app_role.defaults_version`, `migration.compare_after_run`, and six columns of `migration_table`);
  * `create index if not exists`;
  * foreign keys with `add constraint if not exists` (H2), or a `do` block that looks in `pg_constraint`
    (PostgreSQL);
  * in migration-service, Spring Batch 6.1's own `schema-h2.sql` / `schema-postgresql.sql`, each table and
    sequence created only when missing. `BatchSchema`, which ran those scripts at each start, is gone.

  The PostgreSQL scripts switch off the notices about what they skip, for their own transaction only
  (`set local client_min_messages = warning`). Otherwise Flyway logs each one as a warning: 36 for an upgraded
  1.1 database of migration-service.
* **Old databases**: one made by 1.0 or 1.1 has the tables but no history. Flyway records it as version 0, then
  runs V1 on it as on an empty one: a 1.0 database gets the 1.1 tables and columns; a 1.1 database is not changed.
* **Step 1.1** (`OpenEnumColumns`, datamine-common): a Java migration that Spring Boot hands to Flyway as a bean,
  doing once what 1.1's `EnumColumnUpkeep` did at each start: H2 `ENUM` columns become `VARCHAR(64)`, and
  `CHECK` constraints that list an enum's values are dropped (PostgreSQL). A statement that fails now stops the
  start (before, it was logged and the start went on), because the history must not record a step that did not
  happen. The setting `datamine.enum-upkeep.enabled` is gone.
* **Enum fields** (34, `@Enumerated(STRING)`) also carry `@JdbcTypeCode(SqlTypes.VARCHAR)`. On H2, Hibernate 7
  maps them to a native `ENUM` column whenever the dialect has one (`prefer_native_enum_types` only affects named
  enums), so validation would have refused the text columns V1 makes.
* **Validation**: at start Hibernate checks every table, column and sequence of the entities, and their types.
  `TablesMismatchFailureAnalyzer` (datamine-common, registered in `META-INF/spring.factories`) turns its failure
  into Spring Boot's "APPLICATION FAILED TO START" report: "The tables of auth-service do not match this version of
  DataMine: missing column [theme] in table [app_user].", then what causes it and what to do. It finds Hibernate's
  exception by its class name, so datamine-common needs no Hibernate; other failures are left to Spring Boot.
* **Logs**: Flyway's warning at each start that H2 2.5 is newer than the H2 it was tested with is off (that
  logger only reports version checks). With the `postgres` profile it stays on, so a PostgreSQL newer than Flyway
  knows is still reported.
* **Tests**:
  * `UpgradeTest` in each service: a database as 1.0.1 and as 1.1.0 left it, then the service started on it. The
    tables are a real database's schema (H2's `SCRIPT NODATA`, `pg_dump --schema-only`) in
    `src/test/resources/upgrade/`, with hand-written rows. Checked: the history is 0, 1, 1.1; the rows read back
    through Hibernate; and what the start does with them. ADMIN gets every permission. A 1.0 data engineer role
    gets "Run queries" once, while a 1.1 one an administrator took it from stays without it. A 1.0 migration's
    run starts its run history. 1.1's saved queries, query history and incremental settings stay. Spring Batch
    records a new job in the old tables. H2 always; PostgreSQL when `DATAMINE_IT_PG_HOST` is set (CI), each in a
    database of its own: 16 tests.
  * auth-service's `UpgradeTest` also drops a column by hand, and expects the next start to fail with the report
    above.
  * `OldDatabase` (datamine-common's test classes, given to the services as a `test-jar`) prepares those
    databases and starts a service on them.
  * `TablesMismatchFailureAnalyzerTest` (5 tests). `OpenEnumColumnsTest` (formerly `EnumColumnUpkeepTest`): a
    change that fails must stop the migration.
* **Verified** (this machine, with the sample PostgreSQL 18):
  * Backend `verify` on all modules with the live PostgreSQL tests: 250 tests (23 new), none skipped. Spotless
    passes.
  * Copies of real H2 databases of 1.0.0, 1.0.1 and 1.1.0 (with their data) upgraded by all four services. Row
    counts before and after: no table lost a row. A 1.1.0 copy is unchanged (1128, 98, 158 and 4828 rows in
    the four databases). The 1.0 copies changed as expected: `app_role_permission` gained the three permissions
    1.0's enum refused, and their 1.0 migrations got their first run history line. Compared with new databases
    (columns, types, keys, indexes, sequences), they are the same, apart from the enum columns' width: 64 after the
    1.1 change, 10 to 40 in a new database, which validation does not check.
  * PostgreSQL databases made by the 1.0.1 and 1.1.0 jars themselves upgraded by all four services, and compared
    with new databases through `pg_catalog` (columns, types, defaults, constraints with their definitions,
    indexes): the same. This found the one difference, now fixed: V1 had declared `app_user_role`'s primary key
    as (role_id, user_id), where Hibernate made (user_id, role_id).
  * A broken V1 (the 1.1 column of `migration` left out) fails `UpgradeTest` for 1.0.1 with "missing column
    [compare_after_run] in table [migration]".
  * The six services rebuilt and started on the 1.1.0 stack's data (in use since 17 December), which they
    upgraded on that start: version 0, then V1 and 1.1 in each service, and only the known warnings in the logs
    (the development secrets, SpringDoc). On that stack:
    * `smoke.mjs --expect-data` (17 connections and 151 migrations still there); `ui-e2e.mjs`: 78 checks, with
      only the three expected console errors;
    * `queries.mjs --engines postgresql`: 19 checks; `cross-engine.mjs --engines postgresql`: 142,300 rows,
      compared equal; `incremental.mjs`; `schedules.mjs`: 25 checks; `notifications.mjs`: 31 checks.
  * Flyway's version check: its logger is at `ERROR` on H2 and at `WARN` with the `postgres` profile (read from
    `/actuator/loggers` of a started auth-service).
* **Decisions**:
  * Old databases are recorded at version 0, and V1 adds only what is missing, rather than recording them at 1
    with a V1 for new databases only. A 1.0 database lacks the 1.1 tables and columns, which would need a script
    of their own. And with one way through the scripts for every database, old and new end the same, which the
    comparisons above check.
  * One script per database engine (h2, postgresql) rather than one portable script: the types differ (`clob` or
    `text`), and so does what each can make conditional (H2's `add constraint if not exists`, PostgreSQL's `do`
    blocks).
  * Step 1.1 is Java: what it changes depends on what it finds (which columns are `ENUM`, which constraints list
    values, and their names), which one SQL script cannot express for both engines.
  * The upgrade tests start the real service rather than only Flyway: validation, the seeder and the recovery at
    start read and write the old rows, and they are part of an upgrade.
  * Hibernate's checks do not include column widths, so the enum columns may differ in width between old and new
    databases; a value longer than its column needs a script, like any other change.

## Phase 16 — Secrets (21 December 2026)
The second phase of release 1.2 ([PLAN.md](PLAN.md), section 5; backlog 1.3): no two installations share a secret
any more. Each one makes its own keys at its first start, or takes them from the environment; the development
values of 1.1 are refused; and the encryption key can change without losing a saved password or webhook. The
user's side and the upgrade steps are in [CHANGELOG.md](../CHANGELOG.md); how it works and how to change a key is
in [SETUP.md](SETUP.md#secrets-and-keys). No new setup step: nothing needs to be set.
* **`datamine-keys`**, a new module that needs only Spring Boot, used by the four services (through
  `datamine-common`) and by the gateway. Its `SecretsEnvironmentPostProcessor` runs once a service's settings are
  read and before anything uses them. It finds the secrets the service names in `datamine.keys.needed` (its own
  `application.yml`): the gateway needs the JWT secret, auth- and schema-service the internal key as well, and
  connection- and migration-service the encryption key too. For each, the first of these wins:
  1. the Spring setting (`datamine.security.jwt-secret`, `datamine.security.internal-key`,
     `datamine.encryption.key`), which the tests use;
  2. the environment variable (`DATAMINE_JWT_SECRET`, `DATAMINE_INTERNAL_KEY`, `DATAMINE_ENCRYPTION_KEY`);
  3. the file named by the same variable with `_FILE` added (Docker and Kubernetes secrets);
  4. the key file.

  An empty value counts as none. What it finds goes into a property source of its own, ahead of the others, so
  every part of the service reads the same values. Each service logs where its secrets came from, never the
  values: "Secrets: jwt-secret, internal-key and encryption-key from the key file …".
* **The key file**, `datamine.keys` in the data folder (`DATAMINE_KEY_FILE` moves it): name=value lines under a
  header that says what the file is and that it must be backed up and kept private.
  * The first service that lacks an entry takes a lock: a file lock on `datamine.keys.lock` between processes,
    and a Java lock within one. It reads the file again, then gives every missing secret a random value from
    `SecureRandom` (48 bytes for the JWT secret, 32 for the internal key, and a 32-byte AES-256 key, all in
    base64).
  * It writes a temporary file, readable by its owner only on POSIX systems, and renames it over the key file in
    one step. So no service reads half a file, and services that start together agree on one set of keys.
  * Entries it does not know are kept. A service that finds everything it needs takes no lock, so a read-only key
    file works. A key file that other users can read is reported in the log.
  * Docker keeps it in a volume of its own, `platform-keys`, mounted at `/app/keys` (mode 700) in the five
    services that need it. The scripts keep it in `.runtime/data`. `.gitignore` and the backend's
    `.dockerignore` leave out key files wherever a backup puts them, so a copy is never committed or sent to a
    Docker build.
* **Refused values**: 1.1's development values (`dev-only-…`, which anyone can read in the source code), a JWT
  secret under 32 characters, and an internal or encryption key under 16. The service stops before it does anything
  else, with Spring Boot's "APPLICATION FAILED TO START" report (`SecretFailureAnalyzer`). The report names the
  secret and where it came from, why it matters, and what to do. Values that are set are checked before the key
  file is read or made.
* **The development defaults are gone**: from `datamine-common.yml`, every `application.yml`, the gateway and
  migration-service's beans, together with the warnings that 1.1 logged about them. The tests set their own
  values, which say what they are, in `src/test/resources/config/application.properties` of each module.
* **Encryption with key ids** (`SecretCipher`, datamine-common):
  * A value is now `v2:<key id>:` followed by the AES-GCM output (IV, ciphertext and tag, in base64). The key id is
    8 characters derived from the key with SHA-256 and a fixed prefix: it shows which key encrypted a value without
    revealing the key.
  * The key itself is made from the setting as in 1.1: a base64 value of 32 bytes is the key, anything else is a
    passphrase stretched with PBKDF2. So a 1.1 installation that set its own key keeps reading its values.
  * Older keys still decrypt. They come from `DATAMINE_ENCRYPTION_OLD_KEYS` (separated by commas or new lines, or
    in its `_FILE`), from `encryption-old-keys` in the key file, and from the key file's own `encryption-key` when
    the variable sets another one.
  * Values of 1.1 (`v1:`, with no key id) are tried with the current key, then the older ones, then 1.1's
    development key, which only decrypts.
* **Re-encryption** (`EncryptedValues`, datamine-common; `ConnectionSecrets` and `WebhookSecrets` in the
  services):
  * When connection- and migration-service start, every saved password, encrypted connection property, webhook
    address and webhook secret that is not on the current key is encrypted again with it. Each connection or
    webhook is saved in a transaction of its own. One that someone else changes at the same moment is left to
    the next start.
  * Values that cannot be read are counted and named in the log. The service still starts: it reports them, and
    the user can type them again.
  * `GET /api/connections/encryption` and `GET /api/integrations/encryption` give the current key id, how many
    older keys there are, and how many values are on the current key, on an older key, or unreadable (with up to
    50 names). `POST …/encryption/re-encrypt` moves what is left now, and the audit trail records it
    (`ENCRYPTION_REENCRYPT`). Both need the permission to monitor the system, which only administrators have by
    default.
  * A password that cannot be decrypted now says why and what to do: "The saved password of connection 'sales'
    cannot be decrypted: it was saved with an encryption key this installation does not have. Edit the connection
    and enter the password again, or add that key to DATAMINE_ENCRYPTION_OLD_KEYS and restart." Webhooks say the
    same.
* **UI**: Settings, System has an "Encryption keys" card. One row each for saved database passwords and for
  webhook addresses and secrets shows the current key id and how many values are on the current key, on an older
  key, and unreadable. "Re-encrypt now" appears when something is on an older key. Callouts appear when connection-
  and migration-service use two different keys, for values saved with a key the installation does not have (named),
  and for older keys that are no longer needed. The mock backend answers both endpoints, so the demo shows the card.
* **Tests**:
  * `SecretsEnvironmentPostProcessorTest` (19 tests):
    * the order of the sources;
    * a new key file, private and shared by the other services, and no key shared between two installations;
    * 16 services starting at once that agree on one key file;
    * an entry missing from the key file is added, and the rest are kept;
    * 1.1's development values are refused wherever they come from, and so are values that are too short;
    * older keys from every source, never the current one;
    * a secret file or a key file that cannot be read, and a folder that cannot be written to;
    * the log line, which never holds a value;
    * two real Spring Boot starts: one that stops with the report, and one where the secrets are in place before
      anything reads them.
  * `SecretCipherTest` (9 tests): key ids, older keys after a key change, 1.1 values with every key and with the
    development key (which never encrypts), and a value on a key the installation does not have.
  * `EncryptionApiTest` in connection- and migration-service (4 tests): values under the development key, an older
    key and a lost key. The tests check the status and the re-encryption, and that a user without the permission
    gets 403 and a call without a token gets 401.
  * The `UpgradeTest`s: the 1.0.1 and 1.1.0 rows of connection-service now hold a password and an `sslpassword`
    encrypted with 1.1's development key by 1.1's own cipher (from the `v1.1.0` tag). Migration-service's 1.1.0
    rows gained a webhook. After the start, the values are on the new key and read back as they were.
  * `ConnectionApiTest` and `NotificationApiTest` expect the new format.
  * `ui-e2e.mjs` checks the card: passwords and webhooks on one current key, none unreadable (79 checks).
* **Verified** (this machine, with the sample PostgreSQL 18):
  * Backend `verify` on all modules with the live PostgreSQL tests: 279 tests (29 new), none skipped. Spotless
    passes. UI: Prettier, the production and mock builds, and the demo build Render makes.
  * The data of the stack that Phase 15 upgraded from 1.1.0: 18 connections, saved in 1.0 and 1.1, with passwords
    encrypted with 1.1's development key. The six services were rebuilt and started on it.
    * At the first start, the gateway, which was up first, made the key file (`rw-------`, three entries), and every
      service logged that it read its secrets there. connection-service logged "Moved the saved passwords of 18
      connections to the current encryption key (key id …)".
    * Both status endpoints: everything on the current key and nothing unreadable. A re-encryption moved nothing,
      and a call without a token got 401.
    * The suites: `smoke.mjs --expect-data` (18 connections and 168 migrations), `queries.mjs` (19 checks),
      `cross-engine.mjs` (142,300 rows, compared equal), `incremental.mjs`, `schedules.mjs` (25 checks),
      `notifications.mjs` (31 checks; its webhooks were saved under the new key), and `ui-e2e.mjs` (79 checks, with
      only the three expected console errors).
    * A key change as SETUP.md describes it, after adding a webhook. The key moved to `encryption-old-keys`, a new
      one from `openssl rand -base64 32` went in its place, and the stack restarted. At that start, 19 passwords
      and the webhook's address and secret moved to the new key; Settings, System showed one older key and
      "Everything is on the current key".
    * Then the old key was removed and the stack restarted again. Nothing was unreadable, a connection saved
      before the upgrade still connected to the sample PostgreSQL, and the webhook's test reached its address.
      Every stored password began with `v2:` and the new key id.
    * "Re-encrypt now" in a real browser against this stack, with the page told by the test that two passwords
      were on an older key. It posted to connection-service only, and the card and the message showed the answer.
  * Two starts of the built jars that were refused: auth-service with 1.1's development JWT secret, and the gateway
    with one of 18 characters. Both stopped with the report (exit code 1) and made no key file.
  * CI: Phase 15's Docker job failed because Maven could not be downloaded from Maven Central (a network error,
    four tries; the address answers again). This push changes `compose.yml` and the Dockerfile, so that job runs
    again.
* **Decisions**:
  * A key file made at the first start, rather than keys the user must set: nothing to do, and two installations
    never share a key. Variables and `_FILE` still win, for those who keep secrets elsewhere. The key file sits
    next to the data it protects, so a backup of the data folder includes it; Docker keeps it in a volume of its
    own, so a `docker compose down -v` that deletes the data deletes the keys too.
  * The development values are refused, not just reported. 1.1 logged a warning that was easy to miss, and anyone
    with those values could sign tokens with any permission or read saved passwords.
  * A key id in every value rather than trying each key in turn: re-encryption knows what to move, the status can
    count values per key, and a value under a lost key says so instead of failing as wrong data. The id is a hash
    of the key, and tells no more about it than the encrypted values do.
  * Values move at start, one at a time, and a value that cannot be read never stops the service: a lost key must
    not lock everyone out of the connections that still work.
  * 1.1's development key stays in the code, to decrypt only, so that an upgrade needs no step. The first start
    moves those values to the installation's own key.

## Phase 17 — UI unit tests (21 December 2026)
The third phase of release 1.2 ([PLAN.md](PLAN.md), section 5; backlog 4.1): the UI's logic has unit and component
tests that run in seconds, locally and in CI. Until now the UI was tested only through a browser (`tests/ui-e2e.mjs`
and the screenshot tour). How to run and write them is in [frontend/README.md](../frontend/README.md#tests). No new
setup step: `npm ci` installs the two new packages with the others.
* **Set-up**:
  * Angular's unit-test builder (`@angular/build:unit-test`, the new `test` target in `angular.json`) with Vitest
    5.1.2, in Node with jsdom 31.3.0 in place of a browser. Both are pinned development packages. Nothing else is
    needed: no Karma, no browser, no mock library.
  * `tsconfig.spec.json` compiles the specs and `src/testing/` with Vitest's globals (`describe`, `it`, `expect`,
    `vi`). `tsconfig.app.json` leaves both out, so neither bundle contains test code.
  * `npm test` runs the tests once (`ng test --no-watch`); `npm run test:watch` runs them again on every change.
  * `src/testing/setup.ts` runs before every test: it empties `localStorage` and `sessionStorage`, and gives jsdom
    the `matchMedia` it lacks (the theme and the confetti ask it).
  * **The demo backend is the test double.** `demoBackend()` (`src/testing/demo.ts`) gives a test the app's HTTP
    client with the real sign-in interceptor and the demo's request router behind it, and a router. The demo's
    delays now go through `demoLatency.scale` in `mock-backend.ts`: 1 in the demo, as before, and 0 in tests.
    `signIn('maya')` signs in through `AuthService` as a demo user, and `settle(fixture)` waits until the backend
    has answered and the page shows it. The demo keeps its state in memory for the length of a test file, so the
    tests of one file use names of their own.
  * `dom.ts` (`el`, `all`, `text`, `type`, `press`, `key`) uses a component as a person would. `profiles.ts` makes
    profiles and leaves a sign-in in storage, for the sign-in code and the guards with no backend.
* **The tests**: 125 in 16 files, each next to the file it tests.

  | File | Tests | What |
  |---|---|---|
  | `core/format.spec.ts` | 15 | Numbers, durations, times ago and until, times in a zone, the zone list, initials, enum labels, cell text, problem messages and field errors |
  | `core/db-meta.spec.ts` | 7 | JDBC URLs per engine (SSL, Oracle SID, placeholders, an override), default types, derived names per engine |
  | `core/sql-text.spec.ts` | 16 | Tokens and write words; strings, comments, dollar and q-quotes; highlighting that escapes HTML; statements and the one under the cursor; the formatter; quoted names; CSV (BOM, quoting, the formula guard) and TSV |
  | `core/auth.service.spec.ts` | 5 | Sign-in, a session that expires (fake timers), `can()`, preferences saved after 900 ms |
  | `core/http.spec.ts` | 9 | The token goes to `/api` only; 401 signs out; toasts, field errors and silent requests; the three guards |
  | `core/api.services.spec.ts` | 3 | The API client: empty filters left out, paged migrations with a silent request, both services' encryption endpoints |
  | `core/recent.service.spec.ts`, `core/theme.service.spec.ts` | 5 + 5 | Recent items (last first, twelve at most, per person, links away from the app refused); theme and accent (stored, from the profile, following the system) |
  | `features/admin/password.spec.ts` | 5 | The password rules, generated passwords (200 of them), the strength meter |
  | `features/admin/system.spec.ts` | 7 | The encryption keys card: the demo's one key, values on an older key moved, nothing left to move, unreadable values, two different keys, a service that does not answer, a failed move |
  | `features/connections/connection-form.spec.ts` | 9 | Defaults and the URL preview, changing engine, validation, test before save, the server's objections, driver properties, editing, tags |
  | `features/migrations/migration-text.spec.ts` | 4 | A migration's options in words, and what a table's own settings change |
  | `features/migrations/transform-editor.spec.ts` | 9 | Columns with their saved settings, growing columns for incremental copies, adding, moving and removing transforms, the type a chain makes, keeping the key, what is saved, the refusals, a preview on real rows |
  | `features/migrations/migration-wizard.spec.ts` | 9 | All six steps through the page to a started migration, a draft, an incremental table switching the load mode, target names and table summaries, a copy of a migration, a link with a source and tables, the server's objections by table, the name |
  | `layout/shortcuts.spec.ts` | 8 | `g` and `n` sequences, pages by permission, the two-second wait, the list on `?`, keys in fields and with modifiers, the palette and dialogs, `/` |
  | `shared/command-palette.spec.ts` | 9 | Ctrl+K, commands by role, keywords, the data search, arrow keys and Enter, recent items, Escape, keys typed before focus |
* **Found and fixed by the tests**:
  * The password strength meter showed nothing for a short password the rules refuse, such as `abc`: a refused
    password scored `Math.min(s, 1)`, which is 0 when nothing else scored. A refused password is now always
    "weak". This was in the code since phase 6, so in 1.0.1 and 1.1.0.
  * The encryption keys card on Settings, System broke when connection- or migration-service did not answer.
    `loadKeys` kept `undefined` for that service, and `anyOlder`, `keyIds` and `olderKeysUnused` read it, throwing
    a `TypeError` at every change detection: both rows stayed at "Checking…". Only the statuses that arrived count
    now. This came in with phase 16 (f694dff) and was never released.
* **CI**: the UI job, now "UI · formatting, unit tests, production and demo builds", runs `npm test` after the
  formatting check, through `noted.sh`, so a failure leaves its last lines as an annotation.
* **Phase 16's checks on GitHub**: CI passed on f694dff, the Docker job included. The Engines workflow failed at
  "Start DataMine (backend only)" after 34 seconds, before any service had started, and said nothing about why:
  the step's output was not kept, and the report step found nothing in the services' logs. Commit e8602d5 runs
  that step through `noted.sh`, with the last lines of every service's log as the note on failure, and drops the
  report's filter for 1.1's development-secret warnings, which no longer exist. Its run passed: 16 directions,
  incremental copies and the SQL workspace on all four engines, with phase 16's code.
* **Verified** (this machine):
  * `npm test`: 125 tests in 16 files, about 6 seconds (Vitest itself about 2.5). Prettier passes, and so do the
    production and demo builds.
  * Bugs put in on purpose, two in the wizard (Replace no longer switched to "insert or update"; a summary word
    changed) and two in the shortcuts (keys typed into a field taken as shortcuts; the `g` kept for 20 seconds):
    each failed the test that covers it.
  * Both fixes in Chrome against the real backend, the stack of phase 16 on its own key, with a production build of
    the code before the fixes and one after. In both, migration-service's answer on the keys was replaced by a 503
    in the browser.
    * Before: "abc" gave the meter no label and no segment. Both rows of the keys card stayed at "Checking…", and
      the console logged `TypeError: Cannot read properties of undefined (reading 'older')` again and again.
    * After: "weak", with one segment. The passwords row showed the installation's key and its 19 passwords, the
      webhooks row "migration-service is not running", and the console held only the 503 itself.
  * `ui-e2e.mjs` with the build that has the fixes, against the same stack: 79 checks, no unexpected browser error.
* **Decisions**:
  * The demo backend as the test double, rather than `HttpTestingController` or a mock per test. It already
    answers like the API, field errors and permissions included, so tests see what a user of the demo sees and
    read like a person using the page, and the demo is tested along the way. Where a test needs an answer the demo
    never gives (a service that is down, values on an older key), it replaces one API method with `vi.spyOn`.
  * jsdom rather than a real browser (Vitest's browser mode): nothing to install, on a developer's machine or in
    CI, and seconds instead of a browser start. What jsdom does not do (layout, canvas, text typed by synthetic key
    events) stays with the browser tests in `tests/`.
  * Tests press buttons, type and read the page where a person meets the logic: the forms, the wizard's steps, the
    palette, the shortcuts. They set a component's signals directly only to skip steps another test walks
    through, and read its state only where the page shows it in passing.
  * `scripts/build.sh --tests` still means the backend's tests. `npm test` is one command, and CI runs it on every
    push.

## Phase 18 — Sign-in sessions (21 December 2026)
The fourth phase of release 1.2 ([PLAN.md](PLAN.md), section 5; backlog 1.4): a sign-in token lasts 15 minutes and
no script can read it, a session cookie renews it, and sessions can be ended, by their user, by an administrator,
and by DataMine when a cookie is used twice. The user's side and the upgrade steps are in
[CHANGELOG.md](../CHANGELOG.md); how sessions work and end is in [SETUP.md](SETUP.md#sign-in-sessions), the
endpoints in [API.md](API.md#sessions-and-tokens-12). No new setup step: the gateway reads the internal key from the
key file, as the services do.
* **auth-service**:
  * Flyway `V2__sessions` (H2 and PostgreSQL): a `user_session` table (user, generation, created, last used,
    rotated, longest life, browser, address; deleted with its user) and `token_version` on each user.
  * `SessionService`: a session starts at sign-in; renewing checks the cookie, replaces it, and gives a token; a
    session that nothing renewed for 8 hours (`DATAMINE_SESSION_IDLE`) or that is a day old (`DATAMINE_SESSION_MAX`)
    has ended, and a purge every 10 minutes deletes it.
  * The refresh token is `<session id>.<generation>.<signature>`, an HMAC-SHA256 with a key of its own derived
    from the JWT secret (`RefreshTokens`). Nothing secret is stored: a copy of the sessions table renews nothing.
    The current generation renews; the one before gets the same answer again for 30 seconds (two tabs at once, a
    lost answer); any older one, or the one before after that, ends the session and is audited as
    `SESSION_REUSE`.
  * The cookie (`RefreshCookie`): `datamine_session`, HttpOnly, SameSite=Strict, `Path=/api/auth`, `Max-Age` until
    the session would end, and `Secure` as `DATAMINE_COOKIE_SECURE` says (`auto`: when the browser came over
    HTTPS).
  * Tokens carry their session (`sid`) and their user's token version (`ver`), and never outlive their session.
    The version rises with a new role, a role's changed permissions or name (one update for all its users),
    disabling, and a new password; disabling, a password set by an administrator, an administrator's "sign out
    everywhere" and deleting a user end the sessions; a user's own new password ends their other sessions.
  * Endpoints: `POST /api/auth/refresh`, `POST /api/auth/logout`, `GET /api/auth/sessions`, `DELETE
    /api/auth/sessions/{id}`, `DELETE /api/auth/sessions` (everywhere else), `DELETE /api/users/{id}/sessions`,
    `activeSessions` on each user, and `GET /internal/auth/sessions/{id}` for the gateway (internal key). Audited:
    `LOGOUT`, `SESSION_END`, `SESSIONS_END_OTHERS`, `USER_SESSIONS_END`, `SESSION_REUSE`.
* **The gateway** checks the session of every token (`SessionCheckingJwtDecoder` around the JWT decoder, and
  `SessionCheck`):
  * A token without a session, 1.1's included, is refused. What auth-service says about a session is kept in a
    Caffeine cache for 30 seconds (`datamine.gateway.session-check`); requests for the same session meanwhile wait
    for one answer. A token of a newer version than the kept answer makes the gateway ask again at once; an older
    one is refused, so a renewed token works at once and the one before stops.
  * When auth-service does not answer, no token is trusted: 503, "auth-service is not running or not registered
    yet". When it refuses the gateway's internal key: 503 with that reason.
  * `/api/auth/login`, `/refresh` and `/logout` need no token and ignore one sent along (an expired token must not
    stand in the way of renewing it). CORS allows credentials, for the development server.
  * The gateway needs the internal key now (`needed: jwt-secret, internal-key`); `compose.yml` passes
    `DATAMINE_INTERNAL_KEY` to it too.
* **The services** ignore a token on their public paths (`datamine-common`), so an expired one sent along does not
  turn a sign-in into a 401.
* **UI**:
  * `AuthService` keeps the token in memory only. At start it asks for a token with the cookie (`restore()`, an app
    initializer, only when `dm.signedIn` says there may be a session), so a reload keeps you signed in. It renews
    a minute before the token ends (at the end for tokens of two minutes or less), every 15 seconds after a
    failure that is not a 401, once for all the requests that need it, and ignores a renewal that answers after a
    sign-out. Signing out in one tab signs out the others (a `BroadcastChannel`). 1.1's `dm.token`, `dm.user` and
    `dm.expiresAt` are removed.
  * The interceptor sends the token to `/api` only, and not to the three sign-in paths. A 401 is renewed once and
    the request sent again; when renewing fails with a 401 too, "Your session has ended" shows once and the
    sign-in page opens.
  * Profile: "Where you're signed in": each session's browser and system (`core/user-agent.ts`; also curl,
    Node.js, Java, Python, PowerShell and API clients), address, when it started, last use and end, "Sign out" for
    one and "Sign out everywhere else". After a password change the message says the other sessions ended.
  * Users: each user's sessions under the last sign-in, and "Sign out everywhere".
  * The audit filter lists every action the services record: 1.1's schedule, webhook, data compare, SQL workspace
    and run-as actions were missing. The new actions have icons, on the audit page and the overview.
  * The demo backend has sessions: the cookie is a value in `sessionStorage`, tokens carry the session and the
    version, and three sample sessions (two for admin, one for maya) show the profile and the Users page.
* **Found and fixed on the way**:
  * **The gateway passed neither the browser's address nor its protocol to the services.** Spring Cloud Gateway
    drops `X-Forwarded-*` unless `trusted-proxies` is set, and with a pattern it keeps of `X-Forwarded-For` only
    the addresses that match it, which leaves out the browser's own. So since 1.0 the audit trail recorded the
    gateway's address (127.0.0.1 with the scripts, its container in Docker) for every request through it, and the
    session cookie could not have known it came over HTTPS. Found by sending a sign-in with `X-Forwarded-Proto:
    https` through the gateway: no `Secure`. Now the gateway trusts every hop and leaves the decision to the
    services' Tomcat, which takes the browser's address past the proxies it trusts (loopback and private
    networks); `X-Forwarded-Proto` goes on as it came (the gateway's own `http` added after it makes it plain
    HTTP to Tomcat), and `X-Forwarded-Host`, `-Port`, `-Prefix` and `Forwarded` are removed.
  * The profile page's role chips were drawn as cards since 1.0: the accent picker's `.accent` rule matched the
    `chip accent` class too. It is scoped to the picker now. Seen as a full-width "this browser" badge in the
    browser test's screenshot.
  * The sessions list showed headless Chrome as "Linux"; it is "Headless Chrome on Linux" now, worth telling apart
    from a person's browser.
* **Tests**:
  * auth-service: `SessionApiTest`, 13 tests with a movable clock: the cookie's flags; renewal; the 30 seconds and
    the same answer; reuse after them (audited); cookies that are refused; an old token sent along to sign-in,
    renewal and sign-out; signing out; the sessions list, ending one, everywhere else, and another user's session;
    the internal status and its key; every change that raises the version or ends the sessions; the Users page's
    counts; idle and longest life; the purge. `UpgradeTest`: databases of 1.0.1 and 1.1.0 upgrade to version 2,
    with token version 0 and no sessions.
  * Gateway: 8 new tests in `GatewayApiTest` (15), against a stand-in for auth-service (the JDK's HTTP server):
    a token without a session, a session asked about once in a while and its end noticed within that time, an
    older version, a renewed token checked at once, auth-service failing and refusing the key, the sign-in paths
    with an old token, and what of the proxies' headers reaches a service (schema-service's route leads to the
    stand-in, which answers with the headers it got). Taking out `trusted-proxies` or `proto-enabled: false` makes
    that test fail.
  * UI: 152 tests in 19 files (125 before): `auth.service.spec.ts` 12 (restoring, renewing early and once,
    retrying, the late answer after a sign-out, another tab signing out), `http.spec.ts` 13 (renew and send again,
    one renewal for many requests, the session ended once), and new `user-agent.spec.ts` (12), `profile.spec.ts`
    (3) and `users.spec.ts` (1). `src/testing/profiles.ts` now signs in through a test's HTTP stand-in
    (`signInWith`) instead of leaving a token in storage.
  * `tests/lib/common.mjs`: the API client keeps the session cookie, sends it only to `/auth/...`, and renews once
    on a 401, as the UI does.
  * New `tests/sessions.mjs`: seven parts with users of their own, run at the same time so the waits for the
    gateway overlap: the cookie, renewing (a new cookie each time, the one before for 30 seconds, then reuse ends
    the session), the sessions list and ending one, a disabled user, an administrator's "sign out everywhere", a
    new role (the token before refused, then renewed with the new permission), signing out; then the audit trail.
    In CI on Linux and in Docker, after the smoke test.
  * `tests/ui-e2e.mjs`, 87 checks (79): a reload keeps you signed in; nothing in storage and the cookie not
    readable; the profile lists this browser and the test's API client, with "this browser" as a badge; "Sign out
    everywhere else", after which the API client cannot renew; signing out from the account menu, after which a
    reload stays on the sign-in page.
* **CI**: a "Sign-in sessions through the API" step in the Linux and Docker jobs; the browser test steps say 87
  checks.
* **Verified** (this machine):
  * The backend's tests: 296, none failing (21 need database servers and were skipped). The UI's 152 tests,
    Prettier, and the production (445.75 kB initial) and demo builds.
  * The stack of the earlier phases, on its own data: auth-service upgraded it from version 1.1 to 2 at start.
    Against it: `smoke.mjs`; `sessions.mjs`, all checks in 62 seconds (the gateway refused ended and too old tokens
    about 30 seconds after the change, a disabled user's at once, since auth-service refuses them itself); the
    browser test, 87 checks; `cross-engine.mjs`, `incremental.mjs`, `schedules.mjs`, `notifications.mjs` and
    `queries.mjs` on PostgreSQL.
  * The README's curl example: signing in keeps the cookie, the renewal gives a new token that works, signing out
    answers 204, and renewing after it 401.
  * Through the gateway, after the fix: a sign-in over plain HTTP gets no `Secure`, one with `X-Forwarded-Proto:
    https` does; the session and the audit trail record the browser's address (203.0.113.77 in the test), where
    the entries before the fix show 127.0.0.1.
  * The browser test's first run failed twice: it looked for "Sign out" before the account menu had opened (it
    opens a frame after the click, without Zone.js), and so went on signed in. The test now waits for the menu.
* **Decisions**:
  * The access token in memory and the refresh token in an HttpOnly cookie, rather than either in `localStorage`:
    a script injected into the page can use the session while the page is open, but cannot take anything away
    that works later. SameSite=Strict, `Path=/api/auth` and an answer only a page of DataMine can read keep other
    sites from using the cookie.
  * Rotation with 30 seconds for the cookie before, rather than a lock between tabs: it covers tabs, lost
    answers and slow networks alike, and still ends a session whose cookie someone copied.
  * A signed refresh token rather than a random one stored as a hash: nothing secret in the database, and the
    answer within the 30 seconds can be given again exactly.
  * The gateway checks sessions, the services only the token's signature: one place, one cache, and services
    that need no change. An ended session's token stops within 30 seconds at the gateway; renewing stops at once.
  * Token versions for changes of permissions, ending sessions for everything that should sign someone out: a new
    role should not send anyone to the sign-in page, a disabled user should.
  * When auth-service cannot answer, the gateway refuses (503) rather than trusting tokens it cannot check.
  * 1.1's tokens are refused: everyone signs in again once, as phase 16's own JWT secret already required.

## Phase 19 — Passwords and sign-in protection (21 December 2026)
The fifth phase of release 1.2 ([PLAN.md](PLAN.md), section 5; backlog 1.5 and 1.6): a password someone else
chose must be replaced before anything else works, the last five passwords cannot be chosen again, and instead of
locking an account for everyone after five wrong passwords, sign-in slows down for that name from that address
only. The gateway limits sign-ins per address and requests per user. The user's side and the upgrade steps are in
[CHANGELOG.md](../CHANGELOG.md); the settings, and which address counts, in
[SETUP.md](SETUP.md#passwords-and-sign-in-protection); the endpoints in
[API.md](API.md#passwords-someone-else-chose-12). New settings, none needed: `DATAMINE_SIGN_IN_FREE_TRIES`,
`DATAMINE_SIGN_IN_WAIT_MAX`, `DATAMINE_SIGN_IN_LIMIT`, `DATAMINE_REQUEST_LIMIT` and `DATAMINE_PROXY_HOPS`.
* **auth-service**:
  * Flyway `V3__passwords` (H2 and PostgreSQL): `must_change_password` on users; the lock's `failed_logins` and
    `locked_until` dropped; `password_history` (the hashes of a user's passwords before the current one, deleted
    with the user) and `sign_in_failure` (wrong passwords in a row per user name as typed and client address, and
    when the next attempt may come).
  * A password to choose: set when an administrator creates a user or sets a password, and at a sign-in with the
    built-in `Admin@123`, which also catches an account that had it before the upgrade. The first admin is flagged
    at creation only when it gets the built-in password, and `DataSeeder` says so in its log. The token carries
    `chpw`; the one-minute tokens for scheduled runs never do.
  * `PasswordHistoryService`: a password a user chooses must differ from the current one and the four kept hashes;
    each change keeps the current hash and trims to four. An administrator's reset keeps it too, but is not
    checked against them: a refusal would tell the administrator which passwords the user had.
  * `SignInThrottle`: each attempt is counted before the password is checked, in a transaction of its own with a
    row lock (`PESSIMISTIC_WRITE`). The first for a name and address inserts its row; when two arrive at the same
    moment, the duplicate key sends the second to count again under the lock. A right password deletes the row.
    No wait for the first `sign-in-free-tries` (3), then 1 second, doubling, up to `sign-in-wait-max` (15m). An
    attempt before its time is refused with `429` without comparing the password, and not audited. Rows quiet
    for a day are purged; an administrator's reset forgets all of a user's.
  * Signing in checks the password outside any transaction and starts the session in one (`TransactionTemplate`),
    so a sign-in never holds two database connections at once (the audit trail writes in a transaction of its
    own). Failures are audited with what happened: "Wrong password; 5 in a row from this address; the next attempt
    waits 4 seconds" ("Unknown user" for a name no account has). A wrong current password in a password change
    counts as a wrong password too.
  * Changing a password answers with field errors (`currentPassword`, `newPassword`) and refuses, in this order,
    the same password, the password rule, the built-in password, and the last five; then the other sessions end
    and the token version rises, as in phase 18.
  * Users: `mustChangePassword` and `slowedSignIns` (addresses with at least the free tries) instead of `locked`.
    A reset is audited as "New password set; must choose their own at the next sign-in; signed out of 1 session;
    sign-in no longer waits at 1 address", counting only addresses where signing in waited.
* **datamine-common**: `PasswordChangeFilter`, after the run-as filter in every service: a token with `chpw` may
  only `GET /api/auth/me`, `POST /api/auth/change-password` and `POST /api/auth/logout`; anything else is `403`
  "Choose a new password first: until then, your sign-in works only for changing the password."
  `ApiException.tooManyRequests(message, wait)`, and the error handler adds `Retry-After` (whole seconds, rounded
  up, at least 1) and `retryAfterSeconds`.
* **The gateway**:
  * `ClientAddress`, a filter before security, decides the client's address: the request's peer, unless the peer
    is this machine or a private network (loopback, site-local, link-local, `fc00::/7`) and `proxy-hops` is above
    0; then the `X-Forwarded-For` entry that many from the end (the first, when there are fewer). Only IP
    literals count (with a port or brackets, at most 64 characters); a name is never looked up. The gateway sends
    that one address on as `X-Forwarded-For` (`x-forwarded.for-enabled: false`, so it adds nothing), so every
    service sees the same one.
  * `RateLimitFilter` with `RequestLimit`, token buckets in Caffeine (forgotten after two idle minutes, at most
    100,000): `POST /api/auth/login` per address (`sign-in-limit`, 20 a minute), everything else under `/api/` per
    signed-in user or else per address (`request-limit`, 1200 a minute). Preflights and other paths are not
    counted; 0 turns a limit off. Above it: `429` problem details with `Retry-After` and `retryAfterSeconds`.
  * A token with `chpw` gets no permissions. The rules let it reach `GET /api/auth/me` and
    `POST /api/auth/change-password` (and the paths that need no token), and the refusal says the same as the
    services.
* **UI**:
  * Signing in with a password to choose opens the new page "Choose your password" (`/change-password`), with a
    safe return address. The password just typed stays in memory for that page, taken once, so it asks only for
    the new one; after a reload it asks for both. After the change, `changePassword` waits for the renewed token,
    so the next page sees a profile without the flag.
  * Guards: `ownPasswordGuard` (the app's shell and the report page) sends a sign-in with the flag to that page;
    `passwordToChooseGuard` sends everyone else from it to the profile. The interceptor sends a `403` "Choose a new
    password first" there too (another tab), and shows "Slow down" for a `429`.
  * Users: the chips "New password" and "Slowed" (the tooltip counts the addresses), "Reset password" always, and
    the new-user and reset drawers say what happens next. The sign-in page's footer and the profile's password
    help say the new rules.
  * The demo backend has the rules, the history and the waits (with `429`), a user who must choose a password
    (`priya`) and one slowed elsewhere (`sam`). The demo's own admin is not asked: the demo is public, and
    everyone signs in as admin.
* **Found and fixed on the way**:
  * An empty `DATAMINE_ADMIN_PASSWORD` (set, but blank, outside `.env` and Compose) made a first administrator
    nobody could sign in as, since signing in refuses a blank password (since 1.0). It now counts as not set.
  * Copying a new password on the Users page threw where the browser has neither the Clipboard API nor the older
    copy command (found by the Users page's test in jsdom); it now says nothing was copied.
  * The status table at the top of this file still showed phases 17 and 18 as planned.
  * Three traps the tests found while the code was written, worth knowing for later tests. `RestClient.create()`
    picks Apache HttpClient 5 when it is on the class path, and its default retry strategy sends a request again
    after a `429` or `503` with `Retry-After`, even a POST: the test saw the end of the wait instead of the
    refusal, so `PasswordApiTest` uses the JDK's client. Spring Data's `save` merges an entity with an id of its
    own, so two first failures at the same moment overwrote each other: `SignInFailure` implements `Persistable`,
    and a new row is inserted. And the database keeps microseconds: the next attempt's time is truncated before it
    is stored, or the rounding put it after "now" and refused one attempt too many.
* **Tests**:
  * auth-service: new `PasswordApiTest` (8 tests, client addresses made up in `X-Forwarded-For`): the forced change
    and the renewal by cookie; the built-in password at sign-in; slowing down at one address only; names no
    account has; 12 attempts at the same moment with the clock stopped (3 × `401`, 9 × `429`); wrong current
    passwords; the last five; an administrator's reset. New `FirstStartTest`: the first admin with the built-in
    password (from an empty setting), the log line and the forced change. `AuthApiTest`: the lock test is gone;
    the admin's flag, the field error, run-as tokens without `chpw`. `SessionApiTest`: users choose their password
    before the sessions list. `UpgradeTest`: databases of 1.0.1 and 1.1.0 upgrade to version 3.
  * Gateway: new `ClientAddressTest` (19 cases), `RequestLimitTest` (2) and `RateLimitTest` (4: sign-ins per
    address with `Retry-After` 20, requests per user with 12, per address before signing in, preflights and health
    not counted); `GatewayApiTest` (16): the address the services get (values written before the proxy dropped, a
    name instead of an address ignored), and a sign-in with a password to choose that reaches only that.
  * migration-service: `MigrationApiTest` refuses a token with `chpw` in the service itself.
  * UI: 162 tests in 20 files (152 in 19): `auth.service.spec.ts` +2 (the password kept for the page, once; the
    change done only after the renewal), `http.spec.ts` +4 (`429`, the `403` that opens the page, the two guards),
    new `change-password.spec.ts` (2), `users.spec.ts` +1 (the chips, and a reset that ends the waits),
    `format.spec.ts` +1 (copying where nothing can).
  * `tests/lib/common.mjs`: the API client chooses a password for users an administrator made (the given one plus
    `-own`, used whenever the given one is used again), stops at once with the reason when the administrator still
    has the built-in password, and waits when DataMine answers `429` (up to 30 seconds).
  * New `tests/passwords.mjs`, 18 checks: a user an administrator made, refused everywhere until the change, then
    working, with their other sessions ended; the last five; the waits of 1, 2 and 4 seconds at one address while
    another signs in at once, the Users page, the audit trail and a reset; the gateway's `429` for a script
    hammering the sign-in, not for another address, and an address written by the client not believed through the
    UI's proxy. In CI on Linux and in Docker.
  * `tests/ui-e2e.mjs`, 91 checks (87): the new user's "New password" chip; the viewer's first sign-in opens
    "Choose your password", which asks only for the new one and refuses the one the administrator chose, then goes
    on.
* **CI and setup**: a test administrator password (`DATAMINE_ADMIN_PASSWORD`) in the jobs that start DataMine
  (Linux, Docker, Windows, macOS and Engines; not the backend job, whose `FirstStartTest` needs the default); a
  "Passwords and sign-in protection through the API" step on Linux and in Docker; the browser test steps say 91
  checks. `compose.yml` passes the new settings, `.env.example` lists them, and the start scripts say what the
  first sign-in asks.
* **Phase 18's checks on GitHub**: for 3588695, Linux, Windows (PowerShell 5.1 and 7), Backend, Docker, macOS and
  Engines passed. The UI job failed: a test found the demo as another test file had left it, which happens when
  several files share a worker, as on CI's two cores. 45d1818 starts every test from the demo's first state, and
  its run passed completely.
* **Verified** (this machine):
  * The backend's tests: 331, none failing (21 need database servers and were skipped), and Spotless.
    `FirstStartTest` also with `DATAMINE_ADMIN_PASSWORD=from-the-environment-1` set while it ran. The UI's 162
    tests, Prettier, and the production (446.69 kB initial) and demo builds.
  * The stack of the earlier phases, on its own data: auth-service upgraded it from version 2 to 3 at start. Its
    administrator still had the built-in password, so `smoke.mjs` stopped at once and said what to do. Signing in
    as admin gave a sign-in for choosing a password only (`403` "Choose a new password first" from
    migration-service); after the change everything worked. Then, against it: `smoke.mjs`; `passwords.mjs`, 18
    checks in 10 seconds (waits of 1, 2 and 4 seconds; 20 hammering sign-ins let through, then `429`);
    `sessions.mjs` in 62 seconds, its users choosing their passwords on the way; the browser test, 91 checks;
    `cross-engine.mjs`, `incremental.mjs`, `schedules.mjs`, `notifications.mjs` and `queries.mjs` on PostgreSQL.
  * The browser test's first run failed one check: it waited for DataMine's answer to the password the
    administrator had chosen, but the page refuses that one itself, without asking ("Choose a password other than
    the one you were given"). The check now expects the page's words.
* **Decisions**:
  * Waits per name and address instead of a lock per account: guessing from one place gets slow fast, and nobody
    else's guesses keep a user out. What it does not stop alone, guesses spread over many addresses, the gateway's
    limit per address and the audit trail help with.
  * An attempt is counted before the password is compared, so parallel requests cannot all get in before the
    count rises; one refused while waiting costs no password hashing and is not audited (a flood would fill the
    audit trail).
  * Token buckets in each gateway's memory instead of Spring Cloud Gateway's `RequestRateLimiter`, which needs
    Redis: nothing new to run. With several gateways, each counts its own.
  * `X-Forwarded-For` believed only from this machine and private networks, and only as far back as the proxies
    DataMine knows of: a client on the internet cannot choose its address, nor one behind the UI's proxy. A program
    that reaches the gateway or a service directly from a private network can, which is why SETUP asks to expose
    the UI's address only. Phase 20's HTTPS at the edge is the place to stop publishing the gateway's port.
  * The forced change is enforced by the gateway and every service, not only by the UI's pages.
  * The test client chooses passwords for the users the tests make, but never for the administrator: changing an
    installation's admin password unasked would lock its owner out.

## Phase 20 — Encryption in transit and security headers (21 December 2026)
The sixth phase of release 1.2 ([PLAN.md](PLAN.md), section 5; backlog 1.7): HTTPS at the UI's address, HTTPS
between the services in Docker with the installation's own certificate authority, and security headers on the UI
and the API. The user's side and the upgrade steps are in [CHANGELOG.md](../CHANGELOG.md); how to turn it on, and
the certificates, in [SETUP.md](SETUP.md#encryption-in-transit). New settings, none needed: `DATAMINE_TLS`,
`DATAMINE_TLS_HOSTS`, `DATAMINE_TLS_CERT` and `DATAMINE_TLS_KEY` (the scripts), `DATAMINE_TLS_CERTS` (Docker),
`DATAMINE_INTERNAL_TLS`, `DATAMINE_INTERNAL_TLS_HOSTS` and `DATAMINE_TLS_DIR`.
* **datamine-keys**: the certificates, made by the first service to start, the way it makes the key file.
  * `Der` and `CertificateMaker`: X.509 v3 certificates written as DER (the JDK reads certificates but cannot make
    them), ECDSA P-256 keys and SHA-256 signatures. The authority may sign server certificates only
    (`pathlen:0`, keyCertSign and cRLSign); a server certificate has its names (DNS names, IPv4 and IPv6
    addresses), digitalSignature, serverAuth, and key identifiers. Keys are PKCS #8 PEM, which Java, OpenSSL and
    Node.js read.
  * `TlsFolder`: `ca.crt`/`ca.key`, `edge.crt`/`edge.key` (the UI's address, exactly `DATAMINE_TLS_HOSTS`) and
    `service.crt`/`service.key` (every service's name, `localhost`, and the names services ask for, kept for the
    others). Made again when missing, unreadable, signed by another authority, near their end (60 days; the
    authority a year before) or, for the edge, when the names change. Written under a file lock and renamed into
    place whole; keys readable by their owner only, `edge.key` by the owner's group too.
  * `TlsEnvironmentPostProcessor`: with `DATAMINE_TLS` or `DATAMINE_INTERNAL_TLS` on, makes what is missing; with
    `DATAMINE_INTERNAL_TLS` the SSL bundle `datamine` (the services' certificate, the authority to trust),
    `server.ssl.bundle`, Eureka's secure port instead of the plain one, the gateway's HTTP client bundle and
    `datamine.tls.internal`. Added after the configuration files, so a setting of your own wins. A value it does
    not understand, or a name that is not a host name or an address, stops the service and says so.
* **Clients**: `ServiceClients` (every service-to-service call) takes the bundle's `SSLContext`; the gateway's own
  calls (session checks, health probes) go through the new `InternalHttp`, a Reactor Netty client that trusts the
  authority and checks the host name; the registry is probed over plain HTTP.
* **The gateway**: API answers get `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'` and
  `Cross-Origin-Resource-Policy: same-origin` besides Spring Security's headers; no Strict-Transport-Security from
  the gateway (the UI's web server knows the browser's address).
* **The UI**: the theme script moved to `public/theme.js`, and the production builds no longer inline critical CSS
  (`inlineCritical: false`), whose loader is an inline script. The page now loads only files.
* **nginx** (`frontend/nginx/`): `default.conf` (was `nginx.conf.template`) with a map that sends
  Strict-Transport-Security over HTTPS at any name but `localhost`, 127.0.0.1 and ::1; `headers.conf` with the
  Content-Security-Policy (`script-src 'self'`, styles also inline, `frame-ancestors 'none'`, `object-src 'none'`),
  X-Frame-Options, nosniff, Referrer-Policy `same-origin`, Permissions-Policy and Cross-Origin-Opener-Policy on every
  page and file; `datamine.sh`, run by the image before nginx, writes the listen part (HTTP, or HTTPS on the same
  port with TLS 1.2 and 1.3, HTTP/2, plain HTTP redirected with `error_page 497`) and the gateway part (with
  `DATAMINE_INTERNAL_TLS`, `https://` and its certificate checked against `ca.crt`). Your `tls.crt`/`tls.key`
  in `/etc/datamine/own` win over the made ones. A plain-HTTP health port on 127.0.0.1:8081 for Docker's check.
* **`scripts/serve-ui.mjs`**: the same headers; with `DATAMINE_TLS=on`, HTTPS and the redirect on one port (the
  first byte tells a TLS handshake from plain HTTP), with `DATAMINE_TLS_CERT`/`KEY` or the made `edge.crt`, and
  `X-Forwarded-Proto: https`.
* **Docker**: the backend image has `/app/tls` (the new `platform-tls` volume) and a fixed group id, 10001, which
  the UI's nginx joins (`group_add`) to read `edge.key`, and nothing else there; its health check became a file
  that uses OpenSSL with `DATAMINE_INTERNAL_TLS`. `compose.yml` passes the settings to the five services, the
  gateway and the UI, mounts `docker/tls` for your certificate, and publishes the gateway and the registry on
  127.0.0.1 only (the open item from phase 19).
* **Scripts**: `start` and `status` (bash and PowerShell) know the UI's address is `https://` with `DATAMINE_TLS`,
  and check it without verifying the certificate (their own computer). They set `DATAMINE_INTERNAL_TLS=off`: every
  service runs on one computer and they talk over its loopback interface.
* **Tests**:
  * `TlsTest` (16): the authority's constraints, the edge certificate's names and a PKIX path to the authority, a
    real handshake by name and by address and another installation's authority refused, what is up to date kept
    (also with ::1 written as 0:0:0:0:0:0:0:1), new names from the same authority, hosts kept for other services,
    renewal of the certificate and of the authority, broken files made again, permissions, six starts at once
    sharing one authority, and the settings.
  * The gateway's `InternalTlsTest` (2): it answers HTTPS only, and checks sessions with and routes to an HTTPS
    stand-in whose certificate comes from the authority. `GatewayApiTest` +1: the headers on an answer of the
    gateway and on a routed one. auth-service's `InternalTlsTest` (2): Tomcat over HTTPS from the PEM files, the
    service clients trusting it, plain HTTP refused, and the session cookie `Secure` only when the browser used
    HTTPS.
  * New `tests/headers.mjs` (24 checks over HTTP, 26 over HTTPS): the page's policy and headers, a page with no
    inline script or handler, a hashed file, an app route, the API through the UI and from the gateway, the
    cookie, and over HTTPS TLS 1.2 or later with a trusted certificate, the redirect to the same page, and
    Strict-Transport-Security at a name but not at `localhost`.
  * `tests/ui-e2e.mjs` runs under the policy (any refusal is a browser error and fails it), and over HTTPS when
    `DATAMINE_URL` is `https://`.
  * CI: Linux runs `headers.mjs`, then `serve-ui.mjs` over HTTPS with a certificate made by OpenSSL, at
    `datamine.test` and at `localhost` (`headers.mjs`, `smoke.mjs`). Docker runs `headers.mjs`; records the traffic
    of `smoke.mjs` over plain HTTP and finds a token and the administrator's password in it (so the check can
    tell); restarts with `DATAMINE_TLS`, `DATAMINE_INTERNAL_TLS` and `datamine.test`, keeping the data; runs
    `headers.mjs` over HTTPS; and records all the traffic (the containers' network included) while
    `sessions.mjs`, `passwords.mjs` and `cross-engine.mjs` run: the plain registry traffic is in it, and no token,
    session cookie, administrator's password, internal key, saved database password or password the tests chose
    (`.github/scripts/wire.sh`).
* **Phase 19's checks on GitHub**: for cb48327, every job passed: Linux, Docker, Windows (PowerShell 5.1 and 7),
  Backend, UI, macOS and Engines (all 16 directions).
* **Verified** (this machine):
  * The backend's tests: 352, none failing (21 need database servers and were skipped), and Spotless. The UI's
    162 tests and its production build, whose page has two scripts, both files. OpenSSL verifies the made
    certificates against `ca.crt` and reads their keys.
  * The stack of the earlier phases, on its own data, with `DATAMINE_TLS` and `DATAMINE_INTERNAL_TLS` on: the
    first service made the authority and the certificates; the five served HTTPS and registered only their secure
    ports with Eureka; the image's health check script answered over TLS (and refused a plain port). Against the
    gateway over HTTPS: `sessions.mjs`, `passwords.mjs`, `cross-engine.mjs`, `incremental.mjs`, `schedules.mjs`,
    `notifications.mjs` and `queries.mjs` passed, and `smoke.mjs`'s six services UP (its UI check has no UI there).
  * The first run showed every service making the services' certificate again: `::1` was compared as written,
    and the certificate gives it back as 0:0:0:0:0:0:0:1. Addresses are now written one way, `TlsTest` checks it,
    and the next start made nothing.
  * With `DATAMINE_TLS` alone, as the scripts run it, from an empty folder: one service made the authority and the
    edge certificate; `serve-ui.mjs` over HTTPS: `headers.mjs` (26 checks), Strict-Transport-Security at
    `datamine.test` (curl) and not at `localhost`, `smoke.mjs`; with a certificate made by OpenSSL the same; with
    none, the clear message. The browser test's 91 checks over HTTPS, then over HTTP, with no browser error.
* **Decisions**:
  * The services make the certificates, not a separate script: no tool to install (OpenSSL is not on every
    Windows), the same on every system, and in Docker no root step or extra container; the code is small, and
    checked against OpenSSL, Java's PKIX validation and real handshakes.
  * One certificate for all the services, extended with the names they ask for: they already share one trust
    domain (one key file); a certificate per service would add files and gain nothing against an attacker who has
    one service.
  * The shared internal key stays beside TLS (mutual TLS was the other option): it already works everywhere, and
    TLS now keeps it off the network.
  * The registry (Eureka) stays plain HTTP: it carries only addresses, and the CI recording shows it is what the
    check expects to see.
  * `style-src 'unsafe-inline'` stays: Angular adds its components' styles to the page; a nonce per page would
    need nginx to write one into each answer.
  * Strict-Transport-Security for a year, without `includeSubDomains` (DataMine cannot know what else runs under
    the name), and never for `localhost`, where it would force HTTPS on every program on the computer.
  * The gateway's and the registry's ports are published on 127.0.0.1 in Docker: the UI's address serves the API,
    and a client elsewhere could otherwise claim any browser address to the gateway.

## Phase 21 — Retention and backups (21 December 2026)
The seventh phase of release 1.2 ([PLAN.md](PLAN.md), section 5; backlog 1.8): old records archived, then removed,
by each service on a schedule; backups of DataMine's own databases while it runs; and a restore with one command,
practised in CI. The user's side and the upgrade notes are in [CHANGELOG.md](../CHANGELOG.md); the settings, the
archive and the backup and restore steps in [SETUP.md](SETUP.md#retention-and-archive). New settings, none needed:
`DATAMINE_KEEP_AUDIT`, `_QUERIES`, `_RUNS`, `_LOGS`, `_BATCH`, `_DELIVERIES`, `_NOTIFICATIONS`,
`DATAMINE_CLEANUP_AT`, `DATAMINE_ARCHIVE`, `DATAMINE_ARCHIVE_DIR`, `DATAMINE_BACKUP_DIR`, `DATAMINE_BACKUP_KEEP`,
`DATAMINE_BACKUP_AT`, and `TZ` in Docker.
* **datamine-common, `retention`**: a clean-up engine the four services share; each says only what goes.
  * `RetentionRule` and `Rows`: a rule's tables, each with its key, a `where` with the cutoff as `?`, whether its
    times are local (`inLocalTime`, Spring Batch's), and children (and theirs) removed with it by a parent column.
  * `Retention`: each rule in batches (500 rows, 100 with children; `fetch first … rows only`): the keys selected,
    the children's rows then the parents' written to the archive, deleted (an `in` list, or a batch for a composite
    key), the archive flushed, committed. A rule that fails stops with its error and the others go on. Nightly at
    `datamine.retention.at` in the machine's zone, and once 10 minutes after the start; one clean-up at a time
    (`409` for a second); `RETENTION_CLEANUP` in the audit trail when something was removed.
  * `Archive`: `<archive>/<service>/<rule>-<date>-<time>.jsonl.gz` (`-2`, `-3`… when taken), opened when the first
    row comes, folders and files the owner's only; times as ISO instants, text LOBs as text, bytes as Base64.
  * `Keep` and `RetentionSettings`: `365`, `365d`, `12h`, `30m`, `forever` (or `off`, `never`, `0`); a value it does
    not understand stops the service and says which setting and what to write. `RetentionController`: `GET` and
    `POST /run` at each service's `datamine.retention.api` (`SYSTEM_MONITOR`).
* **datamine-common, `backup`**: `H2Backup` and `POST /internal/backup?name=` (the internal key; no user token): H2
  writes every table out as SQL (`SCRIPT`) in one serializable transaction, so writes go on and an unfinished one is
  not copied, and the SQL is loaded into a new database file with the service's own user and password, closed, and
  renamed `<db>.mv.db` into the backup's folder. On PostgreSQL `409`, naming the backup service.
  `DatamineRetentionAutoConfiguration` makes both for any service with a database.
* **The rules**: auth-service `audit`; connection-service `queries`; schema-service `runs` (sync runs with their
  statements); migration-service `logs`, `runs` (runs and data compares with their tables, keeping each migration's
  last run), `batch` (Spring Batch job instances whose executions all ended before the cutoff and that no migration
  points to, with executions, parameters, contexts, steps and step contexts), `deliveries` (delivered or failed) and
  `notifications`. No rule for sign-in sessions: they already go when they end.
* **The UI**: Settings > System, **Retention and archive**: each service's rules with their setting and how long
  each keeps, what the last clean-up removed (each table on hover) or why a rule stopped, the time of the next, the
  archive folder, a service that does not answer, and **Clean up now** after a confirmation, with a message counting
  what went. The demo answers with the default settings.
* **Scripts**: `backup.sh` and `backup.ps1` (DataMine running: each service's copy, the key file, a README, the
  archive collected in `backups/archive`, the newest `DATAMINE_BACKUP_KEEP` kept; `--list`/`-List`); `restore.sh`
  and `restore.ps1` (DataMine stopped: a backup folder or `latest`, its files copied in as `.part` first, then what
  was there moved aside to `before-restore-<date>-<time>` and the copies renamed into place). `start` gives the
  services `DATAMINE_BACKUP_DIR`. The bash scripts use no `ls` output and quote every path (folders may have spaces).
* **Docker**: the `backup` service (`postgres:17-alpine`, `docker/backup/backup.sh`, POSIX sh for BusyBox): `now`,
  `list`, `restore`, and `schedule` (a backup each day at `DATAMINE_BACKUP_AT`, or `off`). A backup is built in a
  hidden folder and renamed when whole, its files given to the owner of `./backups`; it records whose the key file
  was (`keys.owner`). `restore` refuses while services are connected, makes each database anew (`dropdb`,
  `createdb`, `pg_restore --exit-on-error`), and puts the key file back with the owner of the key volume, or, into a
  new volume, the recorded one. The `platform-archive` volume (`/app/archive` in the image), `TZ` for the containers,
  and the backup service's volumes mounted with `nocopy`.
* **Tests**:
  * `RetentionTest` (8, on H2 and on PostgreSQL): 1,200 rows in batches; children and grandchildren; a composite
    key; local-time columns; kept for ever; the archive's lines and permissions; the audit; the status; a second run
    that finds nothing; archive off; a rule that fails while the others go on; the settings and their messages; the
    next time in Asia/Kolkata; a second clean-up refused while one runs.
  * `H2BackupTest` (5): a copy while the database is open has what was committed (a BLOB and a sequence too) and not
    a write still open, which it did not wait for; the copy opens with the service's user and password; a pool's
    connection goes back with its isolation and auto-commit as they were; the database's name from its address;
    names that would leave the folder refused; PostgreSQL answers `409`.
  * migration-service's `RetentionApiTest` (2): every rule on real rows of a file database (what goes and what stays,
    Spring Batch's rows by job), the permission, and `/internal/backup` without the key, with a wrong one, and with it.
  * UI: 5 tests of the card (the demo's rules, a clean-up after the question, nothing when declined, counts and an
    error, a service that does not answer).
  * New `tests/retention.mjs` (each service's rules and settings, and a clean-up now without an error) and
    `tests/backup.mjs` (`mark <name>` makes a role, a connection with a password, a type mapping rule and a webhook
    that is switched off; `check <before> <after>` finds the first set back and the second gone, every saved
    password and webhook readable, and removes them).
  * CI: Linux and macOS run `retention.mjs`, then `backup.sh`, `stop.sh`, `restore.sh latest`, `start.sh`, the check
    and `smoke.mjs --expect-data`; Windows (PowerShell 5.1 and 7) the same with the PowerShell scripts; Docker runs
    `retention.mjs` on PostgreSQL, then the backup service, `docker compose down -v`, the database and the backup
    service alone, `restore latest`, and everything up again over HTTPS before the check, which the HTTPS steps
    after it go on from.
* **Phase 20's checks on GitHub**: for 8ab9705 Linux, Windows, Backend, UI, macOS and Engines passed; Docker failed
  where the recording over plain HTTP should have held the token. 3da89a7 made the recording say what it held
  (tcpdump had received 644 packets and written 284: stopped, it lost the packets of its last block); d899a51
  (`--immediate-mode`, two seconds before the stop) fixed that, and Docker went on to the HTTPS restart, where the
  services could not write `/app/tls`: the UI image's `/etc/datamine/tls` is root's, and Docker gives an empty
  volume the owner of the folder it is mounted on when it makes a container, the UI's last. 78a12cd mounts it there
  with `nocopy`; with it every job passed, the HTTPS checks and the recording that must hold no secret included.
* **Verified** (this machine):
  * The backend's tests: 371 (19 new), none failing and, with the sample PostgreSQL for its tests, none skipped;
    Spotless. The UI's 167 tests, Prettier, and the production and demo builds.
  * The stack of the earlier phases on its own data: each service logged its nightly time; a clean-up through the
    gateway, with short settings, removed and archived 1,067 audit entries, 13 queries, 158 rows of schema sync
    history, 2,085 log lines, 55 rows of runs and compares, 310 Spring Batch rows and 90 notifications, and the
    audit trail recorded it; the archives held those rows. `retention.mjs` passed.
  * `backup.sh` while it ran, then `restore.sh` with it stopped (and refused while it ran, or for a folder that is
    no backup): what the clean-up had removed was back. `backup.mjs` around a backup and a restore: all ten checks;
    then new records, and a migration with its data compare (`cross-engine.mjs`) on the restored data.
  * The first round trip found a real gap: with H2's `BACKUP TO`, the records made a second before the backup were
    missing in three databases. Copies of these databases, made by H2 itself after a commit and a `CHECKPOINT`,
    lacked it as well, and so did the file after the process was killed; a new database did not show it. The copy
    is now an export as SQL loaded into a new file, which had every record, on those same files.
  * A restore stopped half-way (its output cut short) had left three databases moved aside and not replaced: the
    restore scripts now copy everything in first.
  * Docker's `backup.sh` in a sandbox with stand-ins for the PostgreSQL programs: backups, pruning, the archive, the
    list, a bad `DATAMINE_BACKUP_KEEP` or time refused, a restore into the services' key volume and into a new one
    (the recorded owner given, `0:0` or a missing record refused).
* **Decisions**:
  * Each service cleans up its own records, with the engine shared: only the service knows its tables, and each
    database stays the service's own.
  * The archive is JSON lines, gzip: one line a record keeps each table's columns and types, any tool reads it, and
    it compresses well; CSV was the other option in the backlog.
  * Batches, each committed with its archive flushed first: a clean-up of months of records takes no long locks,
    and a stop in the middle loses nothing that was not archived.
  * Spring Batch's rows go by job instance, and only when every execution ended and no migration points to it: the
    run history links to its last execution.
  * Backups with the scripts go through the services (`/internal/backup`): H2 is embedded, so only the service can
    read its database while it runs, and nothing has to stop.
  * Docker's backups use `pg_dump` in a container of the same `postgres` image as the database, rather than a tool
    on the host: the same on every system, and nothing to install.
  * The archive stays out of the restore: it holds what was removed on purpose, and backups keep every file of it.

## Phase 22 — Observability (21 December 2026)
The last phase of release 1.2 ([PLAN.md](PLAN.md), section 5; backlog 1.9): metrics for Prometheus, one trace from
the gateway to the database call, the trace id in logs, answers, errors and runs, JSON logs, and an optional
Prometheus, Grafana and Jaeger with alerts. The user's side and the upgrade notes are in
[CHANGELOG.md](../CHANGELOG.md); the settings, the metrics, the alerts and the Docker stack in
[SETUP.md](SETUP.md#observability). New settings, none needed: `DATAMINE_METRICS_TOKEN`, `DATAMINE_LOG_FORMAT`,
`DATAMINE_OTLP_ENDPOINT`, `DATAMINE_TRACE_SAMPLING`, and for `compose.observability.yml` `DATAMINE_GRAFANA_PASSWORD`,
`DATAMINE_METRICS_KEEP` and the three ports.
* **Dependencies**: `micrometer-registry-prometheus` and `spring-boot-starter-opentelemetry` in datamine-common and
  the gateway, without `micrometer-registry-otlp` (it would push metrics to `localhost:4318` by default) and with the
  JDK's HTTP client to send traces instead of OkHttp; the registry gets the Prometheus registry and datamine-keys.
* **datamine-keys**:
  * `MetricsToken`: the token (16 characters at least, or the service stops and says how to make one), compared in
    constant time, `Bearer` in any case; and the texts of the 401 and the 404.
  * `ObservabilityEnvironmentPostProcessor`: `DATAMINE_LOG_FORMAT` (`text`, `json` = ECS, `logstash`, `gelf`; anything
    else stops the service with the values it takes) to `logging.structured.format.console`, and
    `DATAMINE_OTLP_ENDPOINT` (an `http(s)` address with a host; `/v1/traces` added to a bare address) to Boot's OTLP
    exporter, set only when there is one: Boot makes an exporter for the property even when it is empty.
  * `TlsEnvironmentPostProcessor` leaves the registry alone (`datamine.tls.registry`), which now has datamine-keys.
* **The metrics token**: `MetricsTokenFilter` in the services' security chain, before the bearer token filter, whose
  resolver skips `/actuator/prometheus` (a metrics token is no JWT); `MetricsTokenWebFilter` in the gateway; a filter
  of its own in the registry (`MetricsAccess`). 404 without a token configured; 401 with `WWW-Authenticate: Bearer
  realm="metrics"` otherwise, as a problem body.
* **The trace id**: `TraceIds` (the current trace id from the log context, none for an empty or all-zero one);
  `TraceIdHeaderFilter` (`X-Trace-Id` on every answer of a service) after Boot's observation filter; `GatewayTraces`
  in the gateway, from the request's observation (`spring.reactor.context-propagation: auto` puts it in the
  gateway's log lines as well), and the CORS settings expose the header. `ProblemWriter`, the gateway's `Problems` and
  `GlobalExceptionHandler` add `traceId` to every error; an unexpected error's reference is that id. The gateway
  passes the trace on in `traceparent`; migration-service's job executor and each run's table executor carry the
  context on (`ContextPropagatingTaskDecorator`), and Spring Batch's job, steps and chunks are observed.
* **Database calls**: `DbCalls` wraps the connections to the databases DataMine migrates and queries in a proxy that
  observes connecting and each statement (`datamine.db`: `connect postgresql`, `SELECT oracle`, `INSERT postgresql
  batch`…, with `db.system`, `db.operation` and, high-cardinality, the connection's name, the batch size and, for
  migrations and schema syncs, the statement up to 1,000 characters). The SQL workspace's statements are never
  recorded. With no observation registry the connection is returned as it is.
* **DataMine's metrics**: `datamine.migration.runs{outcome,trigger}` and `datamine.webhook.attempts{outcome}`
  registered at 0 when migration-service starts (Prometheus sees no increase in a counter that first appears at 1),
  `datamine.migrations{status}` (a count in the database at most every 10 seconds), `datamine.rows.copied`,
  `datamine.compares` and `datamine.compare.differences`, `datamine.queries`, `datamine.schema.applies`,
  `datamine.sign.in.failures{reason}` and `datamine.retention.removed{rule}`; `application` on every metric.
* **Runs**: Flyway `V2__run_trace.sql` (H2 and PostgreSQL) adds `migration_run.trace_id`; a run, a skipped or
  missed schedule time, and a restart record the current trace id; `traceId` in the run history's API.
* **The UI**: `traceReference()` (the body's `traceId`, else the header, only if it looks like one); a server error's
  message shows it with `dm-trace-ref` (copy button) and stays 15 seconds, the timer bar following each message's own
  time; the run history shows each run's reference, short, copying the whole id. The demo answers with trace ids.
* **Docker**: `compose.yml` passes the four settings to the services, the gateway (with `TZ`) and the registry.
  `compose.observability.yml`: Jaeger 2.23 (memory), Prometheus v3.17 and Grafana 13.3, on `127.0.0.1` only, the token
  required by Compose with a message saying how to make one. `docker/observability/prometheus/start.sh` writes the
  token to a file in memory and the scrape configuration (HTTPS with the installation's authority when
  `DATAMINE_INTERNAL_TLS` is on, waiting for it, and the registry left out then), and `alerts.yml` the five alerts;
  Grafana's data sources, dashboard provider and a dashboard of 19 panels are provisioned from files.
* **Tests**:
  * datamine-keys `ObservabilityTest` (4): the token's rules and checks, the log formats, the trace addresses, the
    properties set and not set.
  * datamine-common `DbCallsTest` (4, H2): names and keys of a connect, a create, a batch insert and a select; a
    failing select without its text; a failing connect; the operation of each kind of statement; no proxy without
    observations.
  * The gateway (2 new): a request's trace id in `X-Trace-Id` and in the `traceparent` it forwards; the metrics with
    and without the token. The registry's test: its metrics need the token.
  * migration-service `ObservabilityApiTest` (3): the metrics token (an administrator's sign-in token refused too),
    the runs counters at 0 before any run; answers and errors with the trace id, a caller's trace continued; a run
    made to fail keeps the trace id of its start, is counted, and its failed connection's observation descends from
    the request to `/api/migrations/{id}/start`. `UpgradeTest` knows schema version 2.
  * UI: 3 tests (the reference from the body or the header; a server error's message with it, copied; the run
    history's references).
  * New `tests/observability.mjs`; CI runs it on Linux (scripts, JSON logs) and in Docker with
    `compose.observability.yml`, over HTTP and again after the HTTPS restart (`--stack`): Prometheus reads every
    service, the alert fires, Jaeger has the trace from the gateway to the failed connection, Grafana's dashboard and
    data sources answer. The recording over plain HTTP must hold the metrics token, the one over HTTPS must not.
* **Phase 21's checks on GitHub**: for 744b9b6 Backend, UI, Linux, Docker (the backup restored on a new machine, then
  HTTPS), Windows PowerShell 7, macOS and Engines passed. Windows PowerShell 5.1 failed at its first smoke test:
  connection-service `DOWN` 61 seconds after a start whose log shows nothing wrong. `tests/smoke.mjs` now says what the
  gateway saw of each service that is not up (no instance in the registry, or each instance's answer), so the next
  time says why.
* **Verified** (this machine):
  * The backend's tests: 384 (13 new), none failing and, with the sample PostgreSQL for its tests, none skipped;
    Spotless. The UI's 170 tests, Prettier, and the production and demo builds.
  * The six services from the new jars with `DATAMINE_METRICS_TOKEN` and `DATAMINE_LOG_FORMAT=json`:
    `observability.mjs --logs` passed all 21 checks (each service's metrics only with the token; the reference in
    answers and errors; a traceparent continued; a failed run with the trace id of its start; seven JSON log lines of
    migration-service with it, `traceId` and `spanId` fields).
  * `compose.yml` with `compose.observability.yml` rendered by `docker compose config` (and refused, with the message,
    without a token); Prometheus's start script in both modes, and without a token. Prometheus, Grafana and Jaeger
    themselves run in CI: Docker cannot run on this machine.
  * Two of the new tests found real faults: the connect span was named `connect POSTGRESQL` while the statements'
    were in lower case, and the trace test read the request after Tomcat had recycled it (it now reads the route).
    And the new UI test left its stand-in clipboard behind, which failed another test now and then (one run in
    five); it removes it after each test now, and six runs in a row passed.
* **Decisions**:
  * The metrics need a token of their own, not a sign-in token: Prometheus is not a user, and a user's token in its
    configuration would be a password lying around. Without a token the metrics are not served at all.
  * No metrics are pushed (no OTLP metrics): Prometheus reads them, so nothing leaves a service unasked, and a service
    without Prometheus sends nothing.
  * Traces are sent only with an address; the trace ids are made all the same, as references.
  * The statements of migrations and schema syncs are in their traces, those of the SQL workspace never: the first
    are DataMine's own, with parameters as `?`; the second are the user's, values included.
  * The registry stays plain HTTP (phase 20), so with HTTPS between the services Prometheus does not read it rather
    than send the token unencrypted; Settings > System still shows whether it is up.
  * Jaeger keeps traces in memory: a trace is for looking a recent failure up; an installation that wants to keep
    them sends them to its own collector.

## Release 1.2.0 — ready for a shared environment (21 December 2026)
Phases 15 to 22 ([PLAN.md](PLAN.md), section 5; backlog 1.2 to 1.9 and 4.1). The list of changes and the upgrade
steps are in [CHANGELOG.md](../CHANGELOG.md); the tag is `v1.2.0`.
* **Version** 1.2.0 in the Maven build (the parent and nine module poms), `frontend/package.json` and
  `tests/package.json` (and their lock files), and in the manual start steps of `docs/SETUP.md`.
* **Phase 22's checks on GitHub**: for 130ba42 Backend, UI, Linux (JSON logs and `observability.mjs`), Windows in
  PowerShell 5.1 and 7, macOS and Engines passed. Docker passed every check of the new stack on its first run
  (Prometheus read all six services and raised `DataMineMigrationFailed`; Jaeger had the run's trace, 25 spans from
  the gateway to the failed connection; Grafana had the dashboard and its Prometheus source) but one: Grafana's
  Jaeger source answered 404. Jaeger 2.23 keeps only `/api/traces/{id}` and its v3 API, and Grafana 13's Jaeger
  plugin uses the v3 API only with the feature `jaegerEnableGrpcEndpoint` (its search not yet). 295d57a turns it on
  and has the test find the run's trace through Grafana: every job passed, the HTTPS restart and the recording
  that must not hold the metrics token included. Windows PowerShell 5.1 passed both times; phase 21's one failure
  there has not come back.
* **Upgrading** keeps the data: each service brings its database up to date with Flyway at its first start
  (sessions, passwords and run traces are version 2 or 3 of their service), makes the installation's key file and
  moves saved passwords and webhooks from 1.1's development key to it; everyone signs in once more. The steps,
  including the settings that changed, are in the CHANGELOG. The stack on this machine has kept its data since
  17 December and was upgraded at every phase; it now runs 1.2.0.
* **Verified** on GitHub at 295d57a, the last code of the release: CI, macOS and Engines, every job. The release
  commit adds the version and the records; `v1.2.0` goes on it once its own CI, macOS and Engines runs pass.
* **Verified** on this machine: the 1.2.0 build (the six services from their `-1.2.0.jar`, the production UI
  through `scripts/serve-ui.mjs`) on the upgraded data, with a metrics token: `smoke.mjs`, `sessions.mjs`,
  `passwords.mjs`, `cross-engine.mjs` and `incremental.mjs` on PostgreSQL, `schedules.mjs`, `notifications.mjs`,
  `queries.mjs`, `retention.mjs`, `observability.mjs --logs` (20 checks, text logs), `headers.mjs`, and `ui-e2e.mjs`
  with its 91 checks and only the three expected console errors: everything passed.
* **Open**: phase 21 found that on the services' long-lived H2 files a copy of the file, H2's `BACKUP TO`, a
  `CHECKPOINT` and the recovery after a killed process all missed changes committed just before, which a new
  database did not show. Backups do not depend on it (they export SQL in one transaction), but it says H2 is for one
  person's machine: for a team, DataMine's own data belongs in PostgreSQL (Docker's `platform-db`, or
  `SPRING_PROFILES_ACTIVE=postgres`). Whether H2 itself loses committed changes when the process stops is not yet
  known.

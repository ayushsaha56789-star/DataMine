# DataMine — Project Plan

Cross-database schema sync and data migration platform for Oracle, SQL Server, PostgreSQL and IBM Db2.
Version 2.1, December 2026. Status: phases 0 to 8 done, and release 1.0.1 proved them on every system (checks on
GitHub for every push, all four engines in all 16 directions, Windows, macOS and Docker). Release 1.1,
productivity (phases 9 to 14, section 5), is done too: tag `v1.1.0`. In progress: release 1.2, ready for a shared
environment (phases 15 to 22, section 5), with all eight phases done; the version 1.2.0 comes next. Decisions
confirmed (section 8).

## 1. What we are building

DataMine is a web application that moves database **structure** and **data** between four engines,
in any direction (Oracle ⇄ SQL Server ⇄ PostgreSQL ⇄ Db2, including the same engine to itself).

| Capability | What the user gets |
|---|---|
| Connections | Save database credentials (encrypted), test them, browse schemas, tables, columns, keys and sample data |
| Schema sync | Compare a source schema with a target, see the type mapping and warnings, generate compatible DDL, apply it |
| Data migration | Copy many tables in parallel with live progress, stop / resume / re-run, skip bad rows, validate row counts |
| Data transforms | Optionally change data on the way: rename/drop/retype columns, 23 transforms, computed columns, row filters, preview |
| Administration | Users, roles, a permission matrix, an audit trail and microservice health |
| Modern UI | Angular 22, dark/light themes with accent colours, glass design, floating animations, command palette |

Out of scope for version 1: stored procedures/triggers/views translation, continuous replication (CDC),
scheduling, engines other than the four above. These are listed in the backlog (docs/BACKLOG.md, Phase 8);
scheduling, notifications and data comparison come in release 1.1.

## 2. Status at a glance

| Phase | Name | Status | Commit |
|---|---|---|---|
| 0 | Foundation: repo, build tooling, API contract, tech stack | DONE | 7e38f27 |
| 1 | Core engine: dialects, type mapping, DDL, value conversion, transforms | DONE | 4a05604 |
| 2 | Platform: discovery, gateway, security, auth & admin service | DONE | fed870a |
| 3 | Connection service | DONE | 144b511 |
| 4 | Schema sync service | DONE | c7db208 |
| 5 | Migration service (Spring Batch) | DONE | a720b7a |
| 6 | Frontend (Angular 22) | DONE | 4cd2933 |
| 7 | Integration, setup scripts, Docker, end-to-end test | DONE | 1f6a313 |
| 8 | Hardening backlog (documented) | DONE | 5fd860b |
| 9 | Keep targets in sync: insert-or-update, incremental copies | DONE | 8fd344a |
| 10 | Schedules and run history | DONE | 37f83ff |
| 11 | Notifications: in the app and webhooks | DONE | 8311948 |
| 12 | Data compare: source and target row by row | DONE | 24fc10c |
| 13 | SQL workspace (read-only queries) | DONE | 22873dc |
| 14 | Faster everyday work: search, bulk actions, shortcuts, reports | DONE | bb42094 |
| 15 | Versioned database changes (Flyway) | DONE | fffeb8c |
| 16 | Secrets: own keys per installation, key rotation | DONE | f694dff |
| 17 | UI unit and component tests | DONE | f426ccd |
| 18 | Sessions: short-lived tokens, refresh, revocation | DONE | 3588695 |
| 19 | Passwords and sign-in protection | DONE | cb48327 |
| 20 | Encryption in transit and security headers | DONE | 8ab9705 |
| 21 | Retention and backups | DONE | 744b9b6 |
| 22 | Observability: metrics, traces, logs, alerts | DONE | |

## 3. Architecture

<!-- diagram:architecture -->

| Service | Port | Responsibility | Own data |
|---|---|---|---|
| discovery-server | 8761 | Eureka registry: every service registers here and finds the others by name | — |
| api-gateway | 8080 | The only door for the browser: routes /api/**, checks JWTs, CORS, aggregated health | — |
| auth-service | 8081 | Login and JWTs, profile and theme, users, roles, permission matrix, audit trail, admin stats | users, roles, permissions, audit events |
| connection-service | 8082 | Connection profiles (AES-GCM encrypted passwords), test, metadata explorer, data preview | connection profiles |
| schema-service | 8083 | Type-mapping matrix, custom mapping rules, plan (compare + DDL), apply, history | mapping rules, sync runs |
| migration-service | 8084 | Spring Batch jobs, transforms, progress, logs, stop/restart, validation, stats, preview | migrations, table tasks, logs, Batch metadata |

Shared libraries: **datamine-dialect** (the engine built in Phase 1, no Spring), **datamine-common**
(security filter, permission model, error format, token relay, audit client, encryption) and, from Phase 16,
**datamine-keys** (where each secret comes from, and the key file each installation makes).

Design rules:

* Each service owns its database (H2 by default for zero setup; PostgreSQL for production via a profile). Its
  tables come from numbered Flyway scripts, run at start (since 1.2); Hibernate only checks them.
* The browser only talks to the gateway. Services call each other by name through Eureka with a load-balanced HTTP client.
* Database passwords never leave connection-service except through an internal endpoint that needs both
  the user's token (with CONNECTION_USE) and a shared internal key; they are kept in memory only while a job runs.
* Saved passwords are encrypted with AES-256-GCM. Driver options that could load code or write files on the server
  (socket factories, JNDI, callbacks, log/trace files) are refused in properties and custom URLs, and host and
  database names cannot carry extra options into the JDBC URL.
* All APIs follow `docs/API.md`; errors use the RFC 7807 problem format.

## 4. Key flows

### 4.1 Login and permissions

1. The user signs in on the Login page; auth-service checks the BCrypt password, starts a session and issues a
   JWT for 15 minutes that carries the user's roles and permission codes, plus an HttpOnly session cookie that
   gets the next token (the UI renews a minute before the end; phase 18).
2. Every request goes to the gateway with `Authorization: Bearer <token>`; the gateway validates it, checks that
   its session is still on (asking auth-service at most every 30 seconds per session) and routes the call.
3. Each service validates the token again and checks the permission on every endpoint
   (for example `MIGRATION_RUN` to start a job). The UI hides buttons and pages the user may not use.
4. Important actions (logins, connection changes, schema applies, migration starts/stops) are written to the audit trail.

| Default role | Can do |
|---|---|
| ADMIN | Everything, including users, roles, audit and system health |
| DATA_ENGINEER | Connections (manage and use), schema sync (plan and apply), migrations (run) |
| OPERATOR | Use existing connections, view schema plans, run and stop migrations |
| VIEWER | Read-only: dashboard, connections, schema plans, migration progress |

Roles are editable in the permission matrix (13 permissions in 4 groups); new roles can be created.

### 4.2 Connect a database

1. Pick the engine (Oracle, SQL Server, PostgreSQL, Db2): port and database defaults are filled in.
2. Enter host, database/service, user, password, default schema, environment (DEV/QA/STAGING/PROD), SSL and extra driver properties; the JDBC URL is previewed live.
3. "Test connection" opens one connection, runs the engine's test query and shows latency, product and version.
4. Save: the password is encrypted with AES-256-GCM before it is stored.
5. Explorer: schemas → tables → columns, keys, indexes, foreign keys and a data preview.

### 4.3 Schema sync

<!-- diagram:schema -->

1. Choose source connection + schema and target connection + schema, then tables (or all).
2. Options: name case (target default / preserve / upper / lower), primary keys, indexes, foreign keys,
   defaults, identity columns, and what to do with tables that already exist (skip / add missing columns / drop and recreate).
3. **Plan**: the engine reads both sides, maps every column through the canonical type model, builds the
   target tables and compares them with what already exists. The user reviews, per table, the action
   (create / alter / recreate / skip), the column mapping with warnings, and the DDL (copy or download as .sql).
4. **Apply** in phases: tables first, foreign keys after the data is loaded (or everything at once).
   The server regenerates the plan itself; SQL sent by a browser is never executed. Results are kept in history.

### 4.4 Data migration (Spring Batch)

<!-- diagram:migration -->

1. The wizard collects source, target, tables (with optional target name, WHERE filter, row limit and column
   transforms) and options: chunk size, parallel tables, load mode (append or truncate + insert), create missing
   tables, add foreign keys after load, reset identity columns, validate row counts, maximum bad rows.
2. A Spring Batch job runs three steps:
   * **Prepare**: check both connections, create missing tables (matching the transforms), truncate targets, count source rows.
   * **Copy**: one partition per table, several tables in parallel. Each partition reads with a streaming cursor,
     runs the **transform processor** (rename, drop, retype, transforms, computed columns) and writes in JDBC batches.
     Each chunk is one transaction on the target. Rows that fail are logged and skipped up to the limit.
   * **Finalize**: add foreign keys, move identity sequences past the copied values, compare source and target row counts.
3. The detail page polls every 2 s: overall and per-table progress, rows per second, ETA, live log console.
4. **Stop** finishes the current chunk and stops. **Restart** resumes from the last committed chunk. **Re-run** starts again from scratch.

### 4.5 Transforming data while migrating

For each table the user can open a mapping editor:

* Column grid: include/exclude, new name, optional target type (portable syntax such as `VARCHAR(200)` or `DECIMAL(12,2)`).
* Transform chain per column, run in order. 23 transforms:

| Group | Transforms |
|---|---|
| Text | TRIM, UPPERCASE, LOWERCASE, CAPITALIZE, REPLACE (plain or regex), SUBSTRING, TRUNCATE, PAD |
| Null handling | EMPTY_TO_NULL, NULL_IF, DEFAULT_IF_NULL |
| Values | CONSTANT, MAP_VALUES (e.g. A → Active) |
| Privacy | MASK (****1234), HASH (SHA-256 with optional salt) |
| Numbers | ROUND, MATH (add / subtract / multiply / divide), TO_NUMBER |
| Dates | FORMAT_DATE, PARSE_DATE (strict), SHIFT_TIMEZONE |
| Types | TO_STRING, TO_BOOLEAN (e.g. Y/N → true/false) |

* Computed columns: CONSTANT, NOW, UUID, or TEMPLATE such as `{FIRST_NAME} {LAST_NAME}`.
* **Preview** runs the settings on 20 sample rows and shows before/after side by side, with row errors, without writing anything.
* When "create missing tables" is on, the new table already has the renamed, dropped, retyped and computed columns.

All of this is already implemented and tested in the Phase 1 engine; Phases 5 and 6 add the job and the screens.

## 5. Phases in detail

### Phase 0 — Foundation (DONE)
Maven multi-module backend with the Maven Wrapper, Spotless code formatting, EditorConfig, the REST contract
(`docs/API.md`), the phase tracker (`docs/PHASES.md`) and the technology list (`docs/TECH-STACK.md`).
Verified: the build resolves and validates; Spring Batch 6.1, Spring Security 7.2 and Jackson 3 APIs checked against the real jars.

### Phase 1 — Core engine (DONE)
`datamine-dialect`: four dialects, canonical type mapping in both directions with notes and lossy flags,
custom mapping rules, JDBC URLs and pools, connection tester, metadata reader, DDL generator (identity, defaults,
keys, indexes, foreign keys, safe names), value reading/binding across engines, and the transformation engine.
Verified: 38 automated tests, including a real PostgreSQL 17 run (metadata → DDL → copy with transforms →
identity reset) that found and fixed two bugs.

### Phase 2 — Platform & security (DONE)
discovery-server, api-gateway (routing, JWT check, CORS, readable errors, health aggregation), datamine-common
(security, permissions, errors, internal key, token relay, audit client), auth-service (login, JWT, profile/theme,
users, roles, permission matrix, audit trail, admin stats, seeded roles and admin user, account lock after
5 wrong passwords). The engine got the two text rules from section 8.
Verified: 58 automated tests; a live run of the three services through the gateway (login, 401, 403,
validation errors, audit trail, system health, 503 for a stopped service); the PostgreSQL profile on PostgreSQL 17.

### Phase 3 — Connection service (DONE)
connection-service: profiles with AES-256-GCM encrypted passwords and sensitive properties (never returned,
kept on edit, clear message if the key changes), test of saved profiles and unsaved forms, explorer (schemas,
tables and views, columns, keys, indexes, foreign keys, JSON-safe preview, row count), stats, and the internal
credentials endpoint. The engine got a driver-option safety policy and strict host/database names.
Verified: 78 automated tests (including a live PostgreSQL explorer test); a live run of four services through the
gateway against PostgreSQL 17.10, plus restart and changed-key checks.

### Phase 4 — Schema sync service (DONE)
schema-service: engines, type matrix, custom mapping rules (only type syntax accepted), plan with compare
(create / add missing columns / recreate / skip / nothing, DDL and differences per table), foreign keys after the
tables (including keys of other tables around a recreate), apply by phase with drop confirmation by table name,
history and audit. The comparison and DDL logic lives in the engine (SyncPlanner) for reuse by migrations.
Verified: 96 automated tests (planner tests for all four target engines; a live PostgreSQL plan-and-apply flow);
a live run of five services through the gateway, with credentials fetched from connection-service via Eureka.

### Phase 5 — Migration service (DONE)
migration-service: one Spring Batch job per run (prepare → parallel chunk steps reader → transform processor →
writer → finalize), created tables follow the custom type rules, foreign keys of existing tables removed for the
load and restored, identity reset, row-count checks, stop / resume / fresh re-run, crash recovery that never copies
a row twice, bad-row skipping, live logs, stats, transform catalogue and before/after preview.
Verified: 106 automated tests (live PostgreSQL migrations incl. stop and resume of 400,000 rows); a live run of all
six services through the gateway; a real kill -9 in the middle of a 600,000-row copy, resumed to exactly 600,000 rows.

### Phase 6 — Frontend (DONE)
Angular 22 app on the design system: shell with command palette, sign-in, dashboard, connections (test before
save), explorer, schema sync wizard (plan review, drop confirmation, apply, history), type mappings and rules,
migrations (wizard, per-table transform editor with before/after preview on real rows, live detail with job log
and stop / resume / run again), admin (users, roles and permission matrix, audit, system health), profile with
theme and accent. Demo mode runs the whole app on a fake backend inside the browser.
Verified: production and demo builds; screenshot review of every screen in dark, light and phone size; a browser
end-to-end run against all six services and PostgreSQL (37 checks: connection, explorer, schema sync apply,
migration with transforms checked in the database, user and role access).

### Phase 7 — Integration & setup (DONE)
Scripts for Linux/macOS and Windows: check, build, start (in order, waits until everything really answers),
stop and status. The UI is served with `/api` forwarded, as in production.

Docker Compose runs the whole platform, with DataMine's own data in PostgreSQL. A second compose file holds the
sample databases: the same 142,300-row shop in Oracle, SQL Server, PostgreSQL and Db2, with an empty target schema
in each. Without Docker, this PC can run a private PostgreSQL with the same sample.

The end-to-end tests are now in the repository: every engine pair through the API, the UI in Chrome (40 checks)
and a screenshot tour. There is also a setup guide (`docs/SETUP.md`).

Running everything together found and fixed two backend problems:
* With DataMine's data on PostgreSQL, parallel copies sometimes failed. Spring Batch created its records in
  SERIALIZABLE transactions; they now use READ COMMITTED.
* For about 45 seconds after a start, services could not find each other (cached service lists). The lists are
  now refreshed and cached for 5 seconds.

Verified on this PC: the scripts; every PostgreSQL test (the cross-engine round, the UI 40/40 on H2 and on a
PostgreSQL platform database, the backend tests with live PostgreSQL); both compose files validated. Still to run
once Docker works here: the containers and the Oracle, SQL Server and Db2 samples. The PowerShell scripts need a
Windows machine.

### Phase 8 — Hardening backlog (DONE, documented)
`docs/BACKLOG.md` (and a PDF) lists 31 items that version 1 does not do yet. Each has a priority, an effort, the
reason, the approach and a "done when". The priorities:
* **P0**: checks still owed (the Docker platform, the Oracle, SQL Server and Db2 samples, the PowerShell scripts).
* **P1**, before real use: CI, Flyway, secrets handling and key rotation, short-lived tokens with revocation,
  password change on first sign-in, rate limiting, TLS and security headers, retention and backups,
  observability, UI unit tests.
* **P2**, scale and reliability: a highly available migration runner, faster copies of big tables, consistent
  reads for keyless tables, validation beyond row counts, a redundant registry and gateway, events over a broker.
* **P3**, new features: per-connection access and approvals, single sign-on, schedules, notifications, more schema
  objects and data types, change data capture, more engines.

Suggested releases (changed in plan 2.0): 1.0.1 (the owed checks and CI), 1.1 (productivity, below), 1.2 (ready
for a shared environment), 1.3 (scale), 2.0 (features).

### Release 1.0.1 — proven on every system (DONE, tag `v1.0.1`)
The P0 checks and CI (backlog 0.1 to 0.3 and 1.1), as GitHub Actions workflows:
* **CI**, on every push and pull request: backend tests (live PostgreSQL included) and formatting, the UI builds
  and formatting, the Linux scripts with the API and browser tests, the whole platform in Docker with a restart,
  and the PowerShell scripts on Windows in PowerShell 5.1 and 7.
* **macOS**: the shell scripts on an Intel Mac; Apple silicon on demand (GitHub rarely has one free).
* **Engines**: Oracle, SQL Server, PostgreSQL and Db2 samples, schema sync and copy in all 16 directions: 16/16
  pass. Nightly and on changes to the engine.

The checks found and fixed: Oracle `ORA-17027` while reading column metadata; foreign keys from Oracle identity
keys with mismatched types on PostgreSQL and SQL Server; four Windows script problems; the UI container's nginx
configuration; services invisible to the gateway for up to 30 s after a restart (Eureka's response cache); and
Intel Macs, where Homebrew now compiles PostgreSQL, Node.js and Git (the guide gives other ways). The list is in
`CHANGELOG.md`.

### Release 1.1 — productivity (phases 9 to 14, DONE, tag `v1.1.0`)
Make everyday work faster and let DataMine work unattended: fewer full reloads, no watching long runs, proof that
the data matches, and quicker ways to look at data and move around. Hardening for a shared environment (backlog
1.2 to 1.9 and 4.1) moves to release 1.2.

| Phase | Name | What users get |
|---|---|---|
| 9 | Keep targets in sync | A load mode "insert or update" by primary key on all four engines, and incremental copies that read only the rows added or changed since the last run |
| 10 | Schedules and run history | Runs hourly, daily, weekly or on any cron rule, in a chosen time zone, as the schedule's owner, never twice at once; every run recorded with rows, duration and result |
| 11 | Notifications | A bell with messages when runs finish, fail or need attention; webhooks to Slack, Microsoft Teams or any URL (signed), with a test button and a delivery log |
| 12 | Data compare | Source and target compared row by row by primary key, after the same transforms: missing, extra and different rows, with the column and both values |
| 13 | SQL workspace | A read-only SQL editor for every connection: schema browser, results grid, CSV export, history and saved queries, with time and row limits, audited |
| 14 | Faster everyday work | Search for connections, migrations and tables in the command palette, bulk start/stop/delete, keyboard shortcuts, migration reports to download or print |

**Phase 9 — Keep targets in sync (DONE, 17 December 2026; details in [PHASES.md](PHASES.md)).**
* Load mode `UPSERT` ("insert or update"): for each chunk, an UPDATE by primary key for every row, then an INSERT
  for the rows that did not exist. The same on all four engines, large values included. Inserted and updated rows
  are counted separately; the row-count check uses the inserted rows.
* Incremental tables: pick a column whose value only grows (an id, a last-modified time). Each run fixes its
  window before copying: from the high-water mark of the last completed run up to the current maximum, so a nightly
  run of a large table reads only the new rows. The mark moves only when the table completes; "Reset" goes back
  to a full copy. Deleted rows are not copied (that needs change data capture, backlog 3.7).
* Done when: a source that gains rows and changes rows reaches the target with a second, incremental run, checked
  in CI by a round trip PostgreSQL → each engine → PostgreSQL that must end identical.

**Phase 10 — Schedules and run history (DONE, 17 December 2026; details in [PHASES.md](PHASES.md)).**
* A schedule per migration: presets (every N hours, daily, weekdays, weekly, monthly) or a cron rule, a time zone,
  on/off, and the next run times before saving. migration-service checks due schedules every 15 s. A run starts
  as the schedule's owner: auth-service issues a short-lived token with the owner's current permissions, so a
  disabled owner or a lost permission stops the run with a clear message. A run still going is never started
  twice (the skip is recorded); a time missed while the service was down runs once when it starts.
* Run history: every run with its trigger (a person or the schedule), times, rows read, written, inserted, updated
  and skipped, warnings and error, on the migration page with a chart of the last 30 runs (duration and result).
* Done when: a schedule set for the next minute starts a run with nobody signed in, in CI, and its history shows it.

**Phase 11 — Notifications (DONE, 18 December 2026; details in [PHASES.md](PHASES.md)).**
* In the app: a bell with an unread count and messages when your run (or a run of a migration you watch)
  completes, completes with warnings, fails or is stopped, or when a schedule is skipped, cannot start or is
  switched off; toasts with a link while the app is open, the count in the tab title, and desktop alerts if
  wanted; mark as read. "Watch" on the migration page.
* Webhooks (new permission "Manage integrations"): Slack, Microsoft Teams or generic JSON signed with HMAC-SHA256,
  an event filter, a test button, retries with back-off (15 s to 2 h), switched off after 10 failures in a row,
  and a delivery log with resend. Addresses and secrets are stored encrypted; only public addresses are reached,
  unless an administrator allows others.
* Done when: a failed run gives its owner a message with the reason and a link, and a webhook receiver in CI gets
  the signed event. Met: `tests/notifications.mjs` in CI on Linux and in Docker.

**Phase 12 — Data compare (DONE, 18 December 2026; details in [PHASES.md](PHASES.md)).**
* For each table with a primary key, source rows (after the migration's transforms) are compared in batches with
  the target rows of the same keys. Values are compared as values (numbers, times, text, bytes, JSON, XML), not as
  text, with the engines' known differences allowed for (Oracle's empty text, padding, scale, time precision).
  Result per table: matching rows, rows missing on the target, extra rows on the target, and different rows with
  the column and both values (the first 50). Tables without a primary key compare row counts. Runs in the
  background with progress, on demand or after every run (differences then mean "completed with warnings").
* Done when: all 16 directions compare equal after their copy in the Engines workflow, and a deliberately changed
  target row is reported with its key, column and both values. Checked by: the cross-engine test, which now
  compares every copied row after each copy (all 16 directions in the Engines workflow, PostgreSQL in CI), and
  the browser test, which changes a price, deletes an order line and adds a product on the target and must see
  exactly those three, with their keys and values.

**Phase 13 — SQL workspace (DONE, 18 December 2026; details in [PHASES.md](PHASES.md)).**
* A page with a connection and schema picker, the schema's tables and columns (click to insert), an editor with
  SQL highlighting and completion, results in a grid (types, sort, filter, copy), CSV and JSON export, and history
  and saved queries (private or shared). The explorer opens a table in it.
* Read-only by design: one SELECT, WITH or EXPLAIN-style statement at a time, checked before it runs with each
  engine's rules, then run in a transaction that is read-only where the engine has one and always rolled back,
  with a time limit and a row limit (1,000 by default, at most 10,000); a running query can be stopped. New
  permission "Run queries" (ADMIN and DATA_ENGINEER, given once to existing installations); every query goes into
  the audit trail.
* Done when: queries run on all four engines in the API test, and statements that change data are refused.
  Checked by: `tests/queries.mjs` (results, limits, the schema, refusals, a stopped query, history, saved queries,
  the permission) on PostgreSQL in CI and on all four engines in the Engines workflow; the live PostgreSQL test,
  where a SELECT calling a function that writes passes the check and is stopped by the read-only transaction; and
  the browser test.

**Phase 14 — Faster everyday work (DONE, 18 December 2026; details in [PHASES.md](PHASES.md)).**
* The command palette searches migrations, connections, saved queries, schedules and the tables of recently
  browsed schemas as you type, and starts with the items opened lately.
* Migrations list: select several, or a whole page, to start, resume, stop or delete together
  (`POST /api/migrations/bulk`, with a result per migration); filter by engine and connection besides status and
  name.
* Keyboard shortcuts: "?" lists them, "g" then a letter opens a page, "n" then a letter starts something new, "/"
  goes to the page's search box.
* A migration report (the outcome, every table with its checks, the latest compare, the options, recent runs, the
  warnings and errors) to print or save as PDF, with its tables as CSV.
* Done when: the browser test covers search, bulk actions and the report. Checked by: `tests/ui-e2e.mjs` (78
  checks, among them the report and its CSV, the palette's search and recent items, shortcuts, the connection
  filter and a bulk delete) and `MigrationBulkApiTest` (filters, a result per migration, resume, permissions,
  validation).

### Release 1.2 — ready for a shared environment (phases 15 to 22, DONE; version 1.2.0 next)
Make DataMine safe to run for a team on a shared server: its own database changes under version control, no
well-known secrets, sessions that can be ended, passwords nobody else chose, encrypted traffic, bounded storage
with backups, and the means to see what it is doing. This is the hardening backlog's P1 part (backlog 1.2 to 1.9
and 4.1). Flyway comes first, because the later phases add tables and columns, each as a new numbered script.

| Phase | Name | What users get |
|---|---|---|
| 15 | Versioned database changes | Every service's tables created and upgraded by numbered Flyway scripts (H2 and PostgreSQL) and checked against the code at start; databases made by 1.0 and 1.1 upgrade in place with their data |
| 16 | Secrets | No well-known secrets: each installation gets its own keys on the first start (or takes them from environment variables or secret files), development keys are refused, and saved passwords and webhook secrets move to a new encryption key without being typed again |
| 17 | UI unit tests | Unit and component tests for the UI's logic (Vitest), run in seconds locally and in CI |
| 18 | Sessions | Sign-in tokens that last minutes, renewed through a cookie scripts cannot read; signing out, disabling a user or changing a password or role ends their sessions within a minute; a list of your sessions with "sign out everywhere" |
| 19 | Passwords and sign-in protection | A new password at the first sign-in for accounts someone else set up (the first admin included), recent passwords refused, and sign-in attempts limited per address, so nobody can lock another user out by guessing |
| 20 | Encryption in transit and security headers | HTTPS for the UI and the API (your certificate or a generated one), optional TLS between the services, and browser protection headers (Content-Security-Policy, HSTS and others) |
| 21 | Retention and backups | Audit trail, logs and history kept for a set time and archived before deletion, and backup and restore for DataMine's own databases, practised in CI |
| 22 | Observability | Metrics for Prometheus (DataMine's own included), one trace across the gateway and the services, JSON logs with the trace id, and an optional Grafana dashboard with alerts |

**Phase 15 — Versioned database changes (backlog 1.2; DONE, 21 December 2026; details in [PHASES.md](PHASES.md)).**
* Flyway in auth-, connection-, schema- and migration-service, with scripts for H2 (the default file databases)
  and PostgreSQL (the `postgres` profile and Docker). `V1` creates the 1.1 tables, Spring Batch's included (from
  Spring Batch's own scripts, instead of the service's `BatchSchema`); every later change is a new numbered script.
* Databases made by Hibernate in 1.0 and 1.1 are brought to `V1` in place on the first start: what an older
  version lacked is added, the history is recorded, and the data stays.
* Hibernate only validates (`ddl-auto: validate`): a service whose tables do not match its code refuses to start
  and names the table and the column.
* Done when: a new database is built only by Flyway on H2 and on PostgreSQL, copies of real 1.0.1 and 1.1.0
  databases upgrade without loss, a deliberate mismatch stops the service with a clear message, and the API,
  browser and Docker tests pass on the new schema. Checked by: `UpgradeTest` in each service (databases as 1.0.1
  and 1.1.0 left them, with rows, on H2 and on PostgreSQL: 16 tests, plus a column dropped by hand that stops
  auth-service with "The tables of auth-service do not match this version of DataMine: missing column [theme] in
  table [app_user]."); copies of real 1.0.0, 1.0.1 and 1.1.0 databases upgraded with every row kept and compared
  with new ones; the backend's 250 tests; and the API and browser tests on a 1.1.0 stack upgraded in place (Docker
  in CI).

**Phase 16 — Secrets (backlog 1.3; DONE, 21 December 2026; details in [PHASES.md](PHASES.md)).**
* The JWT secret, the internal key and the encryption key come from environment variables, from files
  (`DATAMINE_*_FILE`, for Docker and Kubernetes secrets) or, when neither is set, from a key file with random
  values that the first service to start creates and the others share (the start scripts and Docker set this up).
  The development values of 1.1 are refused, and so are keys that are too short.
* Key rotation: every encrypted value records the key that encrypted it. A new key encrypts; older keys, listed
  in `DATAMINE_ENCRYPTION_OLD_KEYS`, still decrypt; values are re-encrypted with the new key at start and by an
  administrator's action. This covers saved database passwords, and the webhook addresses and secrets.
  Installations that used the development key move to their own on the upgrade, without typing anything again.
* Done when: a start with a development or weak secret fails with a clear message, two installations never share
  a key by default, and the encryption key can be changed without losing a saved password or webhook. Checked by:
  `SecretsEnvironmentPostProcessorTest` (19 tests: each source and its order, refused values with Spring Boot's
  report, 16 services starting at once that agree on one key file, a key file that cannot be read or written);
  `SecretCipherTest` (rotation, key ids, 1.1 values); `EncryptionApiTest` in connection- and migration-service
  (values under the development key, an older key and a lost key: status, re-encryption, permissions); the
  `UpgradeTest`s, whose 1.0.1 and 1.1.0 rows are now encrypted with 1.1's development key and read back after the
  move; the backend's 279 tests; and a 1.1.0 stack upgraded in place (18 saved passwords moved to its own key at
  the first start), then the API and browser tests on it, and a key change as SETUP.md describes it.

**Phase 17 — UI unit tests (backlog 4.1; DONE, 21 December 2026; details in [PHASES.md](PHASES.md)).**
* Angular's unit-test builder with Vitest: the core services (sign-in, the API client, recent items, theme), the
  formatting helpers, `db-meta.ts` (JDBC URLs), `sql-text.ts` (statements and tokens), the password rules, and
  the components with logic (the transform editor, the migration and connection forms, the command palette),
  with the demo backend as the test double where a component needs data.
* A step in CI's UI job. From here on, each phase adds unit tests for its own UI logic.
* Done when: the core UI logic is covered and the tests run in seconds, locally and in CI. Checked by: 125 tests in
  16 files, about six seconds for `npm test` (Vitest itself about 2.5), also covering the keyboard shortcuts and
  Settings, System's encryption keys; bugs put into the wizard and the shortcuts on purpose (two each), all caught;
  and the two bugs the tests found (the strength meter, and the keys card when a service is down), seen before and
  after the fix in Chrome against the real backend, followed by the browser test's 79 checks.

**Phase 18 — Sessions (backlog 1.4; DONE, 21 December 2026; details in [PHASES.md](PHASES.md)).**
* Access tokens valid for 15 minutes and kept in memory only, not in `localStorage`. A refresh token in an
  `HttpOnly`, `SameSite=Strict` cookie (`Secure` over HTTPS) renews them; it is replaced on every use, and an old
  one used again ends that session (a sign of theft). The one before still renews for 30 seconds, so two tabs
  renewing at once, or a lost answer, do not trip it; a tab renews for all its requests at once.
* Revocation: sessions end when the user signs out (everywhere), is disabled or deleted, or a password changes;
  each user also has a token version, raised by a new role, a role's changed permissions, disabling and a new
  password, which makes older tokens too old to use. The gateway checks both, cached for at most 30 seconds.
* Profile → "Where you're signed in" (browser and system, address, last use, end), to sign out one session or
  all the others; administrators can end a user's sessions on the Users page, which shows how many they have.
* API clients and the tests keep working: sign-in still returns the access token, and the test client renews it.
* Done when: disabling a user or changing their role takes effect within a minute, no long-lived credential is
  readable from JavaScript, and the browser test renews a session, signs out everywhere and sees the old
  session refused. Checked by: `SessionApiTest` (13 tests: the cookie, renewal and its 30 seconds, reuse, idle and
  longest life, signing out, the sessions list, every change that ends a session or makes its tokens too old, the
  clean-up) and the gateway's tests (a token without a session, an ended session within the interval, too old a
  version, a renewed one checked at once, auth-service down or refusing the key, and what of the proxies' headers
  reaches a service); the UI's 152 tests; the new
  `tests/sessions.mjs` against the real stack (seven parts at once, 62 seconds: the gateway refused ended and too
  old tokens 30 seconds after the change, at once for a disabled user); the browser test's 87 checks (a reload
  keeps the sign-in, nothing readable by a script, sign out everywhere else, sign out); and every other end-to-end
  test, on the earlier phases' data folder upgraded in place (its auth database from version 1.1 to 2 at start).

**Phase 19 — Passwords and sign-in protection (backlog 1.5 and 1.6; DONE, 21 December 2026; details in
[PHASES.md](PHASES.md)).**
* Accounts whose password someone else chose (created or reset by an administrator, and the first admin while it
  has the default password) must choose a new one at the next sign-in; until then only that page works, and the
  API refuses everything else.
* The last five passwords cannot be used again.
* Sign-in requests are limited per client address at the gateway, and other requests per user; the answer is
  `429` with `Retry-After`. Instead of locking an account for everyone after five wrong passwords, sign-in slows
  down for that account from that address only, with growing delays, and repeated failures go into the audit
  trail.
* Done when: no account works with a password someone else chose, a script hammering the sign-in gets `429`
  quickly, and a user is not locked out by someone else's guesses. Checked by: `PasswordApiTest` (8 tests: the
  forced change, the built-in password, waits at one address only, names no account has, 12 attempts at the same
  moment, wrong current passwords, the last five, a reset) and `FirstStartTest`; the gateway's `ClientAddressTest`,
  `RequestLimitTest` and `RateLimitTest`, and a service refusing a token with a password to choose; the UI's 162
  tests; the new `tests/passwords.mjs` against the real stack (18 checks in 10 seconds: waits of 1, 2 and 4
  seconds at one address while another signs in at once, `429` after 20 hammering sign-ins, an address written by
  the client not believed); the browser test's 91 checks (a new user chooses a password first); and every other
  end-to-end test, on the earlier phases' data upgraded in place, whose administrator had to replace the built-in
  password first.

**Phase 20 — Encryption in transit and security headers (backlog 1.7; DONE, 21 December 2026; details in
[PHASES.md](PHASES.md)).**
* HTTPS at the edge: the UI container (nginx) serves HTTPS with your certificate, or one DataMine makes, and sends
  HTTP on to HTTPS on the same port; the scripts' UI server (`serve-ui.mjs`) does the same.
* Optional TLS between the services (Spring Boot SSL bundles), with the installation's own certificate authority:
  the first service to start makes it and the certificates, as it makes the key file, so the internal key, tokens
  and database credentials never cross a network in clear. The service registry stays plain HTTP (no credentials).
* Headers for the browser: Content-Security-Policy (scripts only from DataMine itself), Strict-Transport-Security
  over HTTPS, Referrer-Policy, Permissions-Policy, frame-ancestors and X-Content-Type-Options, on the UI and the
  API. Docker publishes the gateway and the registry on this computer only.
* Done when: with TLS on, no credential or token crosses a network unencrypted (checked in Docker in CI), and a
  security-header check of the UI and the API passes in CI. Checked by: `TlsTest` (16 tests: the authority and the
  certificates, a real TLS handshake by name and by address and another installation's authority refused,
  renewal, names written two ways, permissions, six services starting at once sharing one authority, the
  settings), the gateway's `InternalTlsTest` (HTTPS served, session checks and routes over HTTPS) and a header test,
  auth-service's `InternalTlsTest` (Tomcat over HTTPS, the service clients, the cookie following the browser's
  protocol); OpenSSL verifying the certificates; the whole stack run here with TLS between the services (every
  end-to-end suite passing) and with HTTPS at the edge (the new `tests/headers.mjs`, 26 checks, and the browser
  test's 91 checks over HTTPS under the policy); and in CI, Docker over HTTPS with a recording of all the traffic
  that must hold no password, token, cookie or key.

**Phase 21 — Retention and backups (backlog 1.8; DONE, 21 December 2026; details in [PHASES.md](PHASES.md)).**
* Retention, set on the System page or in settings: for example the audit trail 365 days, migration logs 90,
  finished Spring Batch records 30, webhook deliveries 30. A nightly clean-up in each service first writes what it
  removes to a compressed archive (JSON lines).
* Backups of DataMine's own databases: scripts for both systems (an online H2 backup, no stop needed, and
  `pg_dump` for PostgreSQL), a scheduled backup service in Docker that keeps a set number of copies, and restore
  steps in the setup guide.
* Done when: storage stays bounded (old records are archived, then removed, in a test) and CI restores a backup
  into an empty platform, on H2 and in Docker, and finds the data. Checked by: `RetentionTest` (8 tests, on H2 and
  PostgreSQL: batches, children and grandchildren, a composite key, local-time columns, the archive's content and
  permissions, settings, one clean-up at a time), `H2BackupTest` (5: a copy as one moment saw it, an unfinished write
  neither waited for nor copied, the service's credentials, the pool's connection handed back as it came, names),
  migration-service's `RetentionApiTest` (every rule on real rows, the permission, `/internal/backup` and its key);
  5 UI tests; the scripts and the Docker backup service's restore into a new key volume tried here; the whole stack
  here, its clean-up through the gateway removing and archiving records in all four services, then a backup, a
  restore and a migration on the restored data; and in CI the new `tests/backup.mjs` round trip on Linux, macOS,
  Windows and Docker (every volume deleted first) and `tests/retention.mjs` on H2 and PostgreSQL.

**Phase 22 — Observability (backlog 1.9).**
* Metrics for Prometheus on every service, with DataMine's own: rows copied per second, migrations by status,
  failed runs, compare differences, schema applies, sign-in failures, webhook failures, queries run.
* Tracing with Micrometer and OpenTelemetry: one trace from the gateway through the services, its id in every log
  line and in error responses (the UI shows it as the reference), sent to any OTLP collector that is configured.
* JSON logs when wanted (`DATAMINE_LOG_FORMAT=json`).
* An optional `compose.observability.yml`: Prometheus, Grafana with a DataMine dashboard and alert rules (a
  service down, a migration failed, the error rate), and Jaeger for traces.
* Done when: a failed migration raises an alert and can be followed from the UI click to the database call, and
  CI checks the metrics and the trace id.

The release ends with version 1.2.0, its notes in `CHANGELOG.md` with upgrade steps, and the tag `v1.2.0`.

Estimates are working time and assume no major surprises; each phase is committed and pushed when verified.

## 6. Setup and testing approach

| Where | How |
|---|---|
| Any machine (from GitHub) | `git clone`, Java 21 + Node.js 24, then `scripts/start.sh` (Windows `scripts\start.ps1`): builds with the Maven wrapper, starts everything, serves the UI on :4200. The platform DB is embedded (H2), so nothing else is needed. Guide: `docs/SETUP.md`. |
| Any machine with Docker | `docker compose up -d --build` starts the services, the UI and a PostgreSQL for DataMine's data; `docker compose -f compose.samples.yml up -d` starts sample Oracle, SQL Server, PostgreSQL and Db2 databases. |
| No backend at all | `npm run start:mock` in `frontend`: demo mode with fake data inside the browser. |
| This PC | `scripts/sample-pg.sh start`: a private PostgreSQL 18 with the sample on port 55432 (no Docker, no root); run scripts and logs under `.runtime/`. |
| Automated tests | Unit tests per module; live tests against PostgreSQL when `DATAMINE_IT_PG_*` is set; `tests/smoke.mjs` (everything up, sign-in), `tests/cross-engine.mjs` (every engine pair through the API), `tests/ui-e2e.mjs` (the UI in Chrome), `tests/screenshots.mjs`. |
| GitHub (every push) | `.github/workflows/ci.yml`, `macos.yml` and `engines.yml` run the tests above on Linux, Windows, macOS and in Docker, and the four engines nightly. Results on the repository's Actions page. |

Notes for this PC: the home partition is 99% full (under 1 GB free). A full local build needs about 1.5 GB (Maven
files, node_modules, jars), so builds during development run in a temporary folder on the larger partition. The
installed Node.js (16) can serve a built UI but cannot build it: install Node.js 24. Docker needs permission for
your user once (`sudo usermod -aG docker $USER`, then sign in again) before the containers and the Oracle, SQL
Server and Db2 samples can run here.

## 7. How the work is delivered

* One commit per phase on `main`, pushed to GitHub, with a message listing what the phase delivered and how it was verified.
* `docs/PHASES.md` is updated in the same commit, so the repository always shows the real status.
* Code is formatted (Spotless + Palantir for Java, Prettier for the UI) and follows one package layout per service:
  `config`, `web`, `service`, `domain`, `repository`, `dto`, `client`.

## 8. Decisions (confirmed on 11 December 2026)

| # | Decision | What we do |
|---|---|---|
| 1 | Platform database for the services | H2 files by default, nothing to install; `postgres` profile for shared or production use (built and verified in Phase 2) |
| 2 | Text columns going to SQL Server | Always Unicode: NCHAR / NVARCHAR, NVARCHAR(MAX) above 4000 characters, also SQL Server → SQL Server, so a target with another collation never loses characters. The same "never fail later" rule for Db2: text from other engines gets character lengths, VARCHAR(n CODEUNITS32), so multi-byte text always fits (needs a Unicode Db2 database, the default since Db2 9.5) |
| 3 | Tables that already exist on the target | Default "add missing columns"; "drop and recreate" only after an explicit confirmation (Phase 4) |
| 4 | Default admin account | admin / Admin@123, which must be replaced at the first sign-in (since 1.2, phase 19); `DATAMINE_ADMIN_PASSWORD` sets another one before the first start |
| 5 | Live tests for Oracle, SQL Server and Db2 | No test servers yet, so Phase 7 added Docker sample databases (Oracle Free, SQL Server, Db2 Community, PostgreSQL) and `tests/cross-engine.mjs`, which tests every pair that is running. Docker on this PC needs a one-time `sudo usermod -aG docker $USER` |
| 6 | Windows support for scripts | PowerShell scripts alongside the Linux/macOS shell scripts (done in Phase 7) |

# DataMine

[![CI](https://github.com/ayushsaha56789-star/DataMine/actions/workflows/ci.yml/badge.svg)](https://github.com/ayushsaha56789-star/DataMine/actions/workflows/ci.yml)
[![Engines](https://github.com/ayushsaha56789-star/DataMine/actions/workflows/engines.yml/badge.svg)](https://github.com/ayushsaha56789-star/DataMine/actions/workflows/engines.yml)

**Live demo: [datamine-demo.onrender.com](https://datamine-demo.onrender.com)**. Click **Demo mode** on the sign-in
page (`admin` / `Admin@123`). The demo runs entirely in your browser on sample data, with no server or real
databases behind it; each tab gets its own copy, which resets when the tab is closed.

**Move data between worlds.** DataMine is a web platform for moving schemas and data between
**Oracle, SQL Server, PostgreSQL and IBM Db2**, in any direction:

* **Connections**: store database credentials (encrypted), test them, browse schemas, tables and data.
* **Schema sync**: compare a source schema with a target and generate compatible DDL (types, keys,
  indexes, foreign keys, identity columns, defaults), then apply it.
* **Data migration**: Spring Batch jobs that copy tables in parallel chunks, with live progress,
  stop/restart, row-count validation and **optional data transforms** (rename/drop/retype columns,
  trim, case, replace, mask, hash, value maps, date formats, computed columns, row filters).
* **Keep targets in sync**: "insert or update" by primary key, and incremental copies that read only the rows
  added or changed since the last run (by an id or a last-change time), on all four engines.
* **Schedules**: migrations that start by themselves, hourly, daily, on weekdays, weekly, monthly or by a cron
  rule, in a chosen time zone, as the user who saved the schedule; never two runs at once. Every run is kept in
  the migration's history (who or what started it, how long it took, rows, result).
* **Notifications**: a bell with a message when your run ends or a schedule needs you, toasts, desktop alerts,
  and "Watch" on any migration. Webhooks to Slack, Microsoft Teams or any JSON tool, signed (HMAC-SHA256), with a
  test button, retries and a delivery log; only public addresses unless allowed.
* **Data compare**: the source and the target checked row by row by primary key, after the same column settings,
  value by value (numbers, times, text, bytes, JSON, XML): rows missing, extra and different, with the column and
  both values. On demand with live progress, or after every run (differences then mean "with warnings").
* **SQL workspace**: read-only SQL on any connection: tables and columns to click into the query, highlighting
  and completion, a results grid to sort, filter and copy, CSV and JSON, history and saved queries (private or
  shared). One statement that reads at a time, checked before it runs and run in a transaction that is rolled
  back, with time and row limits; every query is audited.
* **Work faster**: the command palette (Ctrl+K) finds migrations, connections, tables, saved queries and
  schedules as you type, and keeps what you opened lately; keyboard shortcuts (`?` lists them); several
  migrations started, resumed, stopped or deleted at once; migrations filtered by engine and connection; and a
  migration report to print or save as PDF, with its tables as CSV.
* **Admin**: users, roles, a permission matrix, an audit trail and microservice health; old records archived, then
  removed, on a schedule you set; backups while DataMine runs (the scripts, or a backup service in Docker) and a
  restore with one command.
* **Security**: short sign-in sessions you can end from anywhere, passwords of your own (not the last five), waits
  after wrong passwords instead of locked accounts, limits at the gateway, HTTPS at the UI's address and between the
  services (your certificate, or one from the installation's own certificate authority), and browser security
  headers: scripts only from DataMine itself.
* **UI**: Angular 22 with dark/light themes, five accent colours, glass design and floating animations, a live
  overview (data flowing between the engines, the running migration table by table, a first-run checklist), plus
  a demo mode that runs entirely in the browser.

> Status: version 1 is complete (backend, UI, setup, Docker, sample databases, tests), built in phases: see
> [docs/PHASES.md](docs/PHASES.md). Release 1.1 (productivity, tag `v1.1.0`) added keeping targets in sync,
> schedules, notifications, data compare, the SQL workspace, and search, bulk actions, shortcuts and reports: see
> [CHANGELOG.md](CHANGELOG.md). Release 1.2 (ready for a shared environment, tag `v1.2.0`) added versioned database
> changes, its own secrets per installation, UI unit tests, short sessions you can end from anywhere, password rules
> and sign-in protection, HTTPS with security headers, retention and backups, and metrics, traces and alerts: see
> [CHANGELOG.md](CHANGELOG.md), with the upgrade steps. Later work is in the
> [hardening backlog](docs/BACKLOG.md).

## Quick start

| | Commands | Then |
|---|---|---|
| **Demo** (no backend, fake data in the browser) | `cd frontend && npm ci && npm run start:mock` | http://localhost:4200 |
| **On your machine** (Java 21 + Node.js 24) | `scripts/start.sh` (Windows: `.\scripts\start.ps1`) | http://localhost:4200 |
| **Docker** | `docker compose up -d --build` | http://localhost:4200 |

Sign in as **admin / Admin@123** and choose a password of your own (or set `DATAMINE_ADMIN_PASSWORD` before the
first start). Something to migrate: `scripts/sample-pg.sh start` (PostgreSQL, no Docker) or
`docker compose -f compose.samples.yml up -d` (PostgreSQL, Oracle, SQL Server, Db2 with the same sample data).
New computer? [Install the tools](docs/SETUP.md#install-the-tools) has the exact commands for **Windows, macOS
and Linux**. The full guide, with troubleshooting: **[docs/SETUP.md](docs/SETUP.md)**.

## Documentation

| Document | What's in it |
|---|---|
| [docs/SETUP.md](docs/SETUP.md) · [PDF](docs/SETUP.pdf) | Setting up and running DataMine on Windows, macOS and Linux: tools to install, demo, scripts, Docker, sample databases, tests, troubleshooting |
| [docs/PLAN.md](docs/PLAN.md) · [PDF](docs/PLAN.pdf) | Project plan: scope, architecture, flows, phases, decisions |
| [docs/PHASES.md](docs/PHASES.md) | Delivery phases and their status |
| [docs/BACKLOG.md](docs/BACKLOG.md) · [PDF](docs/BACKLOG.pdf) | Hardening backlog: what is not done yet, by priority, with effort and "done when" |
| [docs/API.md](docs/API.md) | REST API contract between the UI and the services |
| [docs/TECH-STACK.md](docs/TECH-STACK.md) · [PDF](docs/TECH-STACK.pdf) | Every framework and library with its version |
| [samples/README.md](samples/README.md) | The sample databases: tables, logins, how each engine stores them |
| [tests/README.md](tests/README.md) | End-to-end tests: every engine pair, the UI in a browser, screenshots |
| [frontend/README.md](frontend/README.md) | The UI: screens, permissions, tests, code layout |

## Repository layout

```
DataMine/
├── backend/                     Maven multi-module project (Java 21, Spring Boot 4.2)
│   ├── datamine-dialect/        Framework-free engine: dialects, metadata, type mapping, DDL, transforms
│   ├── datamine-keys/           Where each secret comes from; the key file and certificates made at the first start
│   ├── datamine-common/         Shared security, errors, token relay, audit client, encryption
│   ├── discovery-server/        Eureka registry                 :8761
│   ├── api-gateway/             Spring Cloud Gateway             :8080
│   ├── auth-service/            Users, roles, permissions, JWT   :8081
│   ├── connection-service/      Connection profiles & explorer   :8082
│   ├── schema-service/          Schema compare & DDL             :8083
│   └── migration-service/       Spring Batch migrations          :8084
├── frontend/                    Angular 22 app                   :4200
├── scripts/                     start / stop / status / build / check / backup / restore (.sh and .ps1), sample-pg.sh, serve-ui.mjs
│   └── docs/md2pdf.py           Regenerates the PDFs: python3 scripts/docs/md2pdf.py docs/PLAN.md docs/PLAN.pdf
├── samples/                     The sample database for each engine (+ Docker init scripts)
├── tests/                       End-to-end tests (cross-engine API, UI in Chrome, screenshot tour)
├── docker/platform-db/          Creates DataMine's own databases in Docker
├── docker/tls/                  Your certificate for HTTPS in Docker (tls.crt, tls.key; not committed)
├── compose.yml                  The whole platform in Docker
├── compose.samples.yml          Sample Oracle, SQL Server, PostgreSQL and Db2 databases
├── .env.example                 Settings for the scripts and Docker (copy to .env)
└── docs/                        Setup guide, plan, backlog, API contract, tech stack (Markdown + PDF)
```

Each service follows the same package layout:
`config` (Spring configuration), `web` (REST controllers), `service` (business logic),
`domain` (JPA entities), `repository` (Spring Data), `dto` (request/response records), `client` (calls to other services).

## Build and test

```bash
cd backend
./mvnw clean verify        # compile + tests (Windows: mvnw.cmd clean verify)
./mvnw spotless:apply      # format Java code
cd ../frontend
npm ci && npm run build    # the UI bundle (dist/datamine-ui/browser)
npm test                   # the UI's unit and component tests (Vitest, a few seconds)
npm run format             # format the UI code
node ../tests/cross-engine.mjs   # with DataMine and the sample databases running: every engine pair
```

`scripts/build.sh` (Windows `scripts\build.ps1`) builds both. The end-to-end tests are described in
[tests/README.md](tests/README.md).

## Using the API

Swagger UI per service (click "Authorize" and paste a token): auth http://localhost:8081/swagger-ui.html,
connections :8082, schema sync :8083, migrations :8084. Everything also goes through the gateway on :8080:

```bash
# with your own password: the built-in Admin@123 only lets you choose one (POST /api/auth/change-password)
TOKEN=$(curl -s -c session.txt -X POST http://localhost:8080/api/auth/login \
     -H 'Content-Type: application/json' -d '{"username":"admin","password":"your-password-1"}' \
     | python3 -c 'import sys, json; print(json.load(sys.stdin)["accessToken"])')

curl -s -X POST http://localhost:8080/api/connections -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -d '{"name":"Sample PG","type":"POSTGRESQL","host":"localhost",
     "port":55432,"database":"sample","username":"datamine","password":"DataMine2026"}'
# then: POST /api/connections/{id}/test, GET /api/connections/{id}/schemas, .../tables?schema=shop, ...

# plan a schema sync and apply it (see docs/API.md, "Schema sync"):
curl -s -X POST http://localhost:8080/api/schema/plan -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -d '{"sourceConnectionId":"<id>","sourceSchema":"shop",
     "targetConnectionId":"<id>","targetSchema":"warehouse"}'

# copy the data (all tables of the schema; see docs/API.md, "Data migration", for transforms and options):
curl -s -X POST http://localhost:8080/api/migrations -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -d '{"name":"First copy","sourceConnectionId":"<id>","sourceSchema":"shop",
     "targetConnectionId":"<id>","targetSchema":"warehouse","startNow":true}'
# then: GET /api/migrations/{id} (progress), GET /api/migrations/{id}/logs, POST .../stop, POST .../restart

# a token lasts 15 minutes; the session cookie kept in session.txt gets the next one, and signs out at the end:
TOKEN=$(curl -s -b session.txt -c session.txt -X POST http://localhost:8080/api/auth/refresh \
     | python3 -c 'import sys, json; print(json.load(sys.stdin)["accessToken"])')
curl -s -b session.txt -c session.txt -X POST http://localhost:8080/api/auth/logout
```

## Settings

Environment variables, all optional on your own machine. `scripts/start.sh` and Docker Compose also read them
from a `.env` file in the repository root (see [.env.example](.env.example)).

| Variable | Used by | Default |
|---|---|---|
| `DATAMINE_JWT_SECRET` | all services and the gateway (same value everywhere, 32+ characters) | the installation's own, from its key file |
| `DATAMINE_INTERNAL_KEY` | all services and the gateway (service-to-service calls; the gateway asks auth-service about sessions with it; 16+ characters) | the installation's own, from its key file |
| `DATAMINE_ENCRYPTION_KEY` | connection-service and migration-service (same value): encrypts saved database passwords, and webhook addresses and secrets. A base64 32-byte key (`openssl rand -base64 32`) or a passphrase of 16+ characters | the installation's own, from its key file |
| `DATAMINE_ENCRYPTION_OLD_KEYS` | connection-service and migration-service: keys used before a key change, comma-separated. They still decrypt, and saved values move to the current key at start | empty |
| `DATAMINE_JWT_SECRET_FILE` (and `_FILE` after each of the four above) | the path of a file holding the value, for Docker and Kubernetes secrets | not used |
| `DATAMINE_KEY_FILE` | all services and the gateway: the key file, made with random values on the first start | `datamine.keys` in `DATAMINE_DATA_DIR` |
| `DATAMINE_CONNECTION_TEST_TIMEOUT` / `DATAMINE_CONNECTION_QUERY_TIMEOUT` | connection-service | `10s` / `60s` |
| `DATAMINE_SQL_TIMEOUT` | connection-service: how long a query in the SQL workspace may run | `60s` |
| `DATAMINE_SQL_MAX_ROWS` | connection-service: the most rows a query in the SQL workspace returns (the page offers 100 to 10,000) | `10000` |
| `DATAMINE_SQL_MAX_RUNNING` | connection-service: SQL workspace queries running at the same time (each person may run 2) | `8` |
| `DATAMINE_SCHEMA_CONNECT_TIMEOUT` / `DATAMINE_SCHEMA_STATEMENT_TIMEOUT` | schema-service: opening a database / one DDL statement | `10s` / `5m` |
| `DATAMINE_CONNECTION_SERVICE_URL` | schema and migration service: fixed address of connection-service instead of Eureka | empty (Eureka) |
| `DATAMINE_SCHEMA_SERVICE_URL` | migration-service: fixed address of schema-service (custom type rules) | empty (Eureka) |
| `DATAMINE_AUTH_SERVICE_URL` | migration-service: fixed address of auth-service (tokens for scheduled runs) | empty (Eureka) |
| `DATAMINE_MIGRATION_MAX_JOBS` | migration-service: migrations running at the same time (others wait as QUEUED) | `4` |
| `DATAMINE_COMPARE_THREADS` | migration-service: data compares started by hand that run at the same time (others wait; a compare after a run runs in its run) | `2` |
| `DATAMINE_SCHEDULE_POLL` | migration-service: how often due schedules are looked for; `0` switches schedules off for that instance | `15s` |
| `DATAMINE_SCHEDULE_RETRY` | migration-service: how long a due run waits for auth-service or connection-service before that time is given up | `10m` |
| `DATAMINE_PUBLIC_URL` | migration-service: the address people open DataMine at, for the links in Slack, Teams and JSON messages | `http://localhost:4200` |
| `DATAMINE_WEBHOOK_ALLOWED_HOSTS` | migration-service: webhooks may only reach public addresses; these hosts, `*.domains`, addresses or CIDR ranges are allowed anyway (comma-separated) | empty |
| `DATAMINE_MIGRATION_CONNECT_TIMEOUT` / `DATAMINE_MIGRATION_QUERY_TIMEOUT` | migration-service: opening a database / row counts and finishing statements | `15s` / `30m` |
| `DATAMINE_MIGRATION_DB_POOL` | migration-service: connections to its own database (parallel tables each use one) | `40` |
| `DATAMINE_ADMIN_PASSWORD` | auth-service, first start only: the first administrator's password. The built-in one must be replaced at the first sign-in | `Admin@123` |
| `DATAMINE_SIGN_IN_FREE_TRIES` / `DATAMINE_SIGN_IN_WAIT_MAX` | auth-service: wrong passwords in a row from one address before signing in as that user waits there (1, 2, 4… seconds) / the longest wait | `3` / `15m` |
| `DATAMINE_SIGN_IN_LIMIT` / `DATAMINE_REQUEST_LIMIT` | gateway: sign-in attempts a minute per address / other requests a minute per user (per address before signing in); `0`: no limit | `20` / `1200` |
| `DATAMINE_PROXY_HOPS` | gateway: proxies in front of it that report the browser's address in `X-Forwarded-For` (2 with a load balancer in front of DataMine's nginx, 0 with none) | `1` |
| `DATAMINE_TOKEN_TTL` | auth-service: how long a sign-in token lasts; the UI renews it with the session cookie a minute before | `15m` |
| `DATAMINE_SESSION_IDLE` / `DATAMINE_SESSION_MAX` | auth-service: a session ends this long after its last use / after signing in | `8h` / `24h` |
| `DATAMINE_COOKIE_SECURE` | auth-service: the session cookie is `Secure` when the request came over HTTPS (`auto`), `always` or `never`. Behind HTTPS that ends before DataMine's own proxy, use `always` | `auto` |
| `DATAMINE_TLS` | the UI's nginx and `scripts/serve-ui.mjs`: HTTPS at the UI's address (plain HTTP is redirected); the services then make the certificate when there is none of yours ([docs/SETUP.md](docs/SETUP.md#encryption-in-transit)) | `off` |
| `DATAMINE_TLS_HOSTS` | all services: the names and addresses in the certificate DataMine makes | `localhost,127.0.0.1` |
| `DATAMINE_TLS_CERT` / `DATAMINE_TLS_KEY` | `scripts/serve-ui.mjs`: your certificate and key, PEM files (Docker: `tls.crt` and `tls.key` in `docker/tls`, or `DATAMINE_TLS_CERTS`) | the one DataMine makes |
| `DATAMINE_INTERNAL_TLS` / `DATAMINE_INTERNAL_TLS_HOSTS` | Docker: the services answer each other over HTTPS only, checking certificates against the installation's authority / more names for the services' certificate | `off` / none |
| `DATAMINE_TLS_DIR` | all services: where the certificates DataMine makes are kept | `tls` in `DATAMINE_DATA_DIR` |
| `DATAMINE_DATA_DIR` | services using the H2 database, and the key file | `./.runtime/data` |
| `DATAMINE_KEEP_AUDIT` / `_QUERIES` / `_RUNS` / `_LOGS` / `_BATCH` / `_DELIVERIES` / `_NOTIFICATIONS` | the services that keep each: how long the audit trail, SQL workspace history, sync and migration runs, migration logs, Spring Batch records, webhook deliveries and notifications are kept (days, `12h`, `30m` or `forever`); older ones are archived, then removed ([docs/SETUP.md](docs/SETUP.md#retention-and-archive)) | `365d` / `90d` / `365d` / `90d` / `30d` / `30d` / `90d` |
| `DATAMINE_CLEANUP_AT` / `DATAMINE_ARCHIVE` / `DATAMINE_ARCHIVE_DIR` | auth, connection, schema and migration service: the time of the nightly clean-up (`off`: from Settings > System only) / archive removed records first / where | `03:30` / `on` / `archive` in `DATAMINE_DATA_DIR` |
| `DATAMINE_METRICS_TOKEN` | all services and the gateway: `/actuator/prometheus` answers only with `Authorization: Bearer <token>` (16+ characters, `openssl rand -hex 32`) ([docs/SETUP.md](docs/SETUP.md#observability)) | none: the metrics are not served |
| `DATAMINE_LOG_FORMAT` | all services and the gateway: `text`, or JSON lines: `json` (Elastic Common Schema), `logstash`, `gelf`; each line carries the trace id | `text` |
| `DATAMINE_OTLP_ENDPOINT` / `DATAMINE_TRACE_SAMPLING` | the gateway and the services: where traces go (an OpenTelemetry collector, OTLP over HTTP) / the share of requests traced | none (nothing sent) / `1.0` |
| `DATAMINE_GRAFANA_PASSWORD` / `DATAMINE_METRICS_KEEP` | `compose.observability.yml`: Grafana's `admin` password / how long Prometheus keeps the metrics | `admin` / `15d` |
| `DATAMINE_BACKUP_DIR` / `DATAMINE_BACKUP_KEEP` / `DATAMINE_BACKUP_AT` | `scripts/backup.sh`, `backup.ps1` and Docker's backup service: where backups go / how many are kept / when the backup service makes one (`off`: never) ([docs/SETUP.md](docs/SETUP.md#backups-and-restore)) | `./backups` / `7` / `02:30` |
| `SPRING_PROFILES_ACTIVE=postgres` with `DATAMINE_AUTH_DB_URL` / `DATAMINE_CONNECTION_DB_URL` / `DATAMINE_SCHEMA_DB_URL` / `DATAMINE_MIGRATION_DB_URL`, `DATAMINE_DB_USER`, `DATAMINE_DB_PASSWORD` | auth / connection / schema / migration service on PostgreSQL | off (H2) |
| `EUREKA_URL` / `DATAMINE_HOST` | all services | `http://localhost:8761/eureka/` / `localhost` |
| `DATAMINE_CORS_ORIGINS` | gateway | `http://localhost:4200,http://127.0.0.1:4200` |

The secrets need no setting: DataMine 1.1's development values and values that are too short are refused, and
without a value each installation makes its own ([docs/SETUP.md](docs/SETUP.md#secrets-and-keys)). The scripts add
three of their own:
`DATAMINE_RUNTIME_DIR` (logs, pids and data; default `.runtime`), `DATAMINE_UI_PORT` (4200) and
`DATAMINE_JAVA_OPTS` (extra JVM options).

# DataMine — Hardening backlog

Version 1 is complete (Phases 0 to 7, see [PHASES.md](PHASES.md)): schema sync, data migration with transforms,
connections, administration, the UI, run scripts, Docker and sample databases. This document lists what is not
done yet: why each item matters, how we would build it, the effort, and how we would know it is done. Nothing here
is built; it is the plan for what comes next.

**Priorities.** **P0**: checks still owed on version 1. **P1**: before DataMine holds real credentials or runs in a
shared environment. **P2**: scale and reliability. **P3**: new features.

**Effort** for one developer: **S** up to 1 day, **M** 2 to 5 days, **L** 1 to 3 weeks, **XL** more than 3 weeks.

## Summary

| # | Item | Priority | Effort |
|---|---|---|---|
| 0.1 | ✅ Run the Docker platform end to end (done in 1.0.1) | P0 | S |
| 0.2 | ✅ Run the Oracle, SQL Server and Db2 samples and the full 4 × 4 cross-engine test (done in 1.0.1) | P0 | M |
| 0.3 | ✅ Run the PowerShell scripts on Windows, and the shell scripts on macOS (done in 1.0.1) | P0 | S |
| 1.1 | ✅ Continuous integration (GitHub Actions) (done in 1.0.1) | P1 | S–M |
| 1.2 | ✅ Versioned database changes with Flyway (done in 1.2, phase 15) | P1 | M |
| 1.3 | ✅ Secrets: refuse development values, secret files, key rotation (done in 1.2, phase 16) | P1 | M |
| 1.4 | ✅ Short-lived tokens with refresh and revocation (done in 1.2, phase 18) | P1 | M–L |
| 1.5 | ✅ First sign-in password change, password history (done in 1.2, phase 19) | P1 | S |
| 1.6 | ✅ Sign-in rate limiting instead of account locks (done in 1.2, phase 19) | P1 | S–M |
| 1.7 | ✅ TLS everywhere and security headers (done in 1.2, phase 20) | P1 | M |
| 1.8 | ✅ Retention and backups (audit trail, migration logs, platform database) (done in 1.2, phase 21) | P1 | S–M |
| 1.9 | ✅ Observability: metrics, tracing, structured logs, alerts (done in 1.2, phase 22) | P1 | M |
| 2.1 | Highly available migration runner | P2 | L |
| 2.2 | Faster copies: split big tables, native bulk loading | P2 | L |
| 2.3 | Consistent reads for tables without a primary key | P2 | M |
| 2.4 | ✅ Data validation beyond row counts: a row-by-row data compare (done in 1.1, phase 12) | P2 | M |
| 2.5 | Redundant registry and gateway, Kubernetes deployment | P2 | M–L |
| 2.6 | Events over a message broker, live progress pushed to the UI | P2 | M–L |
| 3.1 | Per-connection access, teams, approval for production targets | P3 | M–L |
| 3.2 | Single sign-on (OIDC / SAML) | P3 | M |
| 3.3 | ✅ Scheduled and recurring migrations (done in 1.1, phase 10); templates still to come | P3 | M |
| 3.4 | ✅ Notifications: in the app, Slack, Teams, webhooks (done in 1.1, phase 11); e-mail still to come | P3 | S–M |
| 3.5 | More objects in schema sync (views, sequences, checks, comments, partitions) | P3 | L–XL |
| 3.6 | More data types (intervals, arrays, spatial, user-defined) | P3 | M–L |
| 3.7 | Change data capture: keep the target in sync after the first copy | P3 | XL |
| 3.8 | More engines (MySQL / MariaDB first, then cloud warehouses) | P3 | L each |
| 4.1 | ✅ UI unit and component tests (done in 1.2, phase 17) | P1 | M |
| 4.2 | Accessibility review and translations | P2 | M |
| 4.3 | API contract checks and generated client types | P2 | S–M |
| 4.4 | Load, soak and failure tests | P2 | M |
| 4.5 | Released images, versions and a changelog | P2 | M |

Suggested releases:
* **1.0.1** (released, see [CHANGELOG.md](../CHANGELOG.md)): 0.1 to 0.3 and 1.1 (prove what exists, and keep it
  proven). Left from these items: live tests per engine inside the Maven build (the cross-engine workflow covers
  the four engines through the API), and turning on "require status checks" for `main` in the repository settings.
* **1.1** (released, see [CHANGELOG.md](../CHANGELOG.md)): productivity. 3.3 and 3.4, 2.4 as a row-by-row
  comparison, and new work: insert-or-update and incremental copies (a first step towards 3.7, done in phase 9),
  a read-only SQL workspace (done in phase 13), search, bulk actions, shortcuts and reports (done in phase 14).
* **1.2** (in progress, all eight phases done, see [PLAN.md](PLAN.md) section 5): 1.2 to 1.9 and 4.1, ready for a shared environment,
  as phases 15 to 22.
* **1.3**: the rest of section 2 and 4.2 to 4.5 (scale, reliability).
* **2.0**: the rest of section 3, chosen by what users ask for.

---

## 0. Checks still owed on version 1

### 0.1 Run the Docker platform end to end — P0, S
**Why.** `compose.yml`, both Dockerfiles and the nginx setup passed `docker compose config`, and the same
configuration was run without containers (services on PostgreSQL, UI behind a proxy), but no image was built and no
container started on the development PC: the user there may not use the Docker daemon yet.

**How.** Give the user Docker access (`sudo usermod -aG docker $USER`), `docker compose up -d --build`, run
`tests/ui-e2e.mjs` and `tests/cross-engine.mjs` against it, fix what appears.

**Done when.** Both tests pass against the containers, a restart (`down` / `up`) keeps the data, and
`docker compose ps` shows every container healthy.

**Status: done in 1.0.1.** The CI workflow's Docker job builds the images, waits for every container to be healthy,
runs the smoke, API and browser tests, restarts the platform and checks that the data is still there. It found
that the UI container did not start (an unquoted nginx regular expression), and that after the restart the gateway
could not see the services for up to 30 s (Eureka's response cache); both fixed.

### 0.2 Oracle, SQL Server and Db2 samples and the 4 × 4 test — P0, M
**Why.** The engine and the live tests ran against PostgreSQL only. The other three dialects are covered by unit
tests (type mapping, DDL, SQL), not by real servers, and their sample scripts have never run.

**How.** `docker compose -f compose.samples.yml up -d` (one engine at a time if memory is short: Db2 needs about
4 GB), then `node tests/cross-engine.mjs`: 16 directions, each with schema sync, a full copy, row counts and a
Unicode check. Expect fixes in the dialects (types, identity handling, quoting) and possibly in the seed scripts.
Add live tests to the Maven build for each engine, switched on by environment variables like the PostgreSQL ones.

**Done when.** 16/16 directions pass and the seed scripts load on a fresh container.

**Status: done in 1.0.1.** The Engines workflow loads all four samples on fresh containers and runs the 16
directions: 16/16 pass. It found two Oracle problems (`ORA-17027` while reading column metadata, and foreign keys
to identity keys with a different type on the target); both fixed. Not done: live tests per engine inside the
Maven build. The Engines workflow covers the four engines through the API instead.

### 0.3 PowerShell and macOS — P0, S
**Why.** The `.ps1` scripts were written for Windows PowerShell 5.1 and PowerShell 7 and reviewed by hand, but
never run; the shell scripts ran on Linux only.

**How.** Run check, build, start, status and stop on Windows 10/11 (both PowerShell versions) and on macOS.
Better: make it part of CI (1.1) on `windows-latest` and `macos-latest`.

**Done when.** The scripts work there, and CI repeats it on every change.

**Status: done in 1.0.1.** CI runs start, status, the smoke test and stop on Windows in Windows PowerShell 5.1 and
PowerShell 7, and the shell scripts on an Intel Mac (`macos.yml`; Apple silicon on demand, because GitHub often
has no such machine free). Windows needed four fixes (the `mvnw.cmd` path, npm warnings, health checks,
the progress bar).

## 1. Before real use

### 1.1 Continuous integration — P1, S–M
**Why.** Every check so far was run by hand. Nothing stops a change that breaks the build, the formatting or a
test from reaching `main`.

**How.** GitHub Actions on every push and pull request:
* backend: `./mvnw verify` and `spotless:check`;
* UI: `npm ci`, `npm run build`, `npm run format:check`;
* a PostgreSQL service container, so the live tests and `tests/cross-engine.mjs` run;
* `tests/ui-e2e.mjs` in headless Chrome;
* `docker compose build`.

Later, a nightly job that also starts the Oracle and SQL Server samples, and Windows/macOS runners for the scripts.
Protect `main` so that it needs green checks.

**Done when.** Every pull request shows the checks and `main` cannot be broken by a merge.

**Status: done in 1.0.1**, as `.github/workflows/ci.yml`, `engines.yml` (the nightly job, with Db2 as well) and
`macos.yml`. Left: turning on "Require status checks to pass" for `main` under the repository's Settings →
Branches, which only the owner can do.

### 1.2 Versioned database changes with Flyway — P1, M
**Why.** Each service creates and changes its own tables with Hibernate's `ddl-auto: update`. That cannot rename or
drop a column, changes nothing it cannot guess, keeps no history, and behaves differently on H2 and PostgreSQL.
Spring Batch's tables are created by the service's own `BatchSchema` code.

**How.** Flyway per service: a `V1__baseline.sql` taken from today's tables (H2 and PostgreSQL), then one script
per change, `ddl-auto: validate`. Existing installations are baselined at version 1. Batch tables come from
Spring Batch's official scripts inside the migration-service's Flyway history.

**Done when.** A new database is built only by Flyway, an existing one upgrades without loss, and validation fails
loudly when the code and the tables disagree.

**Status: done in 1.2, phase 15.** One difference from the plan: existing installations are recorded as version 0,
not 1, and `V1` is written so that it adds only what is missing. So `V1` runs on them as well, and a 1.0 database
gets the tables and columns of 1.1 from it. The 1.1 change to enum columns is step 1.1, in Java
(`OpenEnumColumns`), and a start stopped by validation explains itself (`TablesMismatchFailureAnalyzer`). Each
service's `UpgradeTest` upgrades databases as 1.0.1 and 1.1.0 left them, on H2 and on PostgreSQL in CI.

### 1.3 Secrets — P1, M
**Why.** The JWT secret, the internal key and the encryption key have development defaults so that DataMine
starts with nothing configured; the services only log a warning. Changing the encryption key today means
typing every saved password again.

**How.**
* Outside a `dev` profile, refuse to start while a development secret is in use.
* Read secrets from files (`DATAMINE_JWT_SECRET_FILE`, for Docker and Kubernetes secrets) and optionally from
  HashiCorp Vault or a cloud secret manager.
* Key rotation for saved passwords: a new key encrypts, old keys still decrypt (key id stored with each value),
  and a "re-encrypt all" admin action retires the old key. The same for the webhook addresses and secrets that
  migration-service keeps (1.1): today a new key means entering each webhook's address again.

**Done when.** A misconfigured production start fails with a clear message, and the encryption key can be changed
without losing saved passwords.

**Status: done in 1.2, phase 16.** Two differences from the plan. There is no `dev` profile that allows the
development values: they are refused everywhere, and an installation with nothing set makes its own random keys
instead (a key file the first service writes and the others read), so a new machine still starts with nothing
configured. And Vault or a cloud secret manager is not built in: their agents and CSI drivers write secrets to
files, which `DATAMINE_*_FILE` reads. Values move to a new key at start as well as by the administrator's action
(Settings, System), and values saved by 1.0 and 1.1 with the development key are still read, so no one types a
password again on the upgrade.

### 1.4 Short-lived tokens with refresh and revocation — P1, M–L
**Why.** Sign-in returns one token valid for 8 hours. The UI keeps it in `localStorage`, where any injected script
could read it. There is no way to end a session early: signing out, disabling a user, changing a password or a
role does not invalidate tokens already issued.

**How.**
* Access tokens of about 15 minutes.
* A refresh token in an `HttpOnly`, `Secure`, `SameSite=Strict` cookie, rotated on every use, with reuse detection.
* A token version per user (raised on sign-out-everywhere, disable, password or role change), checked by the
  gateway through a small cache.
* A Content Security Policy (1.7) to make script injection harder in the first place.

**Done when.** Disabling a user or changing their role takes effect within a minute, and no long-lived credential
is readable from JavaScript.

**Status: done in 1.2, phase 18.** Tokens last 15 minutes and stay in the UI's memory; the refresh token is a
`datamine_session` cookie (HttpOnly, SameSite=Strict, `/api/auth` only, `Secure` over HTTPS), replaced on every
use. Two differences from the plan. The cookie before still renews for 30 seconds, so two tabs or a lost answer do
not look like theft; used after that, it ends the session. And a sign-out or "sign out everywhere" ends sessions
rather than raising the token version: the gateway checks the session of every token as well as its version
(cached 30 seconds), so a role change keeps you signed in and renews your permissions, while a disabled user, an
administrator's "sign out everywhere" and a new password end the sessions. Profile shows where you are signed in;
the Users page counts and ends a user's sessions. The Content Security Policy came with 1.7 (phase 20). Along the
way: the gateway passed neither the browser's address nor its protocol to the services, so since 1.0 the audit
trail recorded the gateway's own address, and a cookie could not have known it came over HTTPS; both reach the
services now.

### 1.5 Password rules on first sign-in — P1, S
**Why.** The first administrator is created with `Admin@123` unless `DATAMINE_ADMIN_PASSWORD` is set (decision 4 in
the plan), and nothing makes anyone change it. The same goes for passwords that administrators set for users.

**How.** A "must change password" flag on users created or reset by an administrator, including the first admin.
The UI shows only the change-password page until it is done. Optionally refuse the last few passwords.

**Done when.** No account can work with a password that someone else chose.

**Status: done in 1.2, phase 19.** A user an administrator created or reset, and anyone signing in with the
built-in `Admin@123`, gets a sign-in that works only for choosing a password: the UI shows only that page, the
token carries `chpw`, and the gateway and every service refuse everything else with 403 and the reason. The first
admin is flagged only while it has the built-in password, so `DATAMINE_ADMIN_PASSWORD` still lets an installer
choose it. A password people choose must differ from their last five (the current one and four kept hashes), and
from the built-in one; an administrator's reset is not checked against them, so it reveals nothing about them.

### 1.6 Sign-in rate limiting — P1, S–M
**Why.** After 5 wrong passwords an account is locked for 15 minutes. That stops guessing, but anyone who knows a
user name can lock that user out again and again, and the gateway does not limit requests at all.

**How.** Rate limits at the gateway (Spring Cloud Gateway `RequestRateLimiter`): strict for `/api/auth/login` per
client address, looser for the rest per user. Replace the hard lock with growing delays per account and address,
and record repeated failures in the audit trail.

**Done when.** A script hammering the sign-in gets `429` quickly, and real users are not locked out by someone else.

**Status: done in 1.2, phase 19.** The lock is gone. Wrong passwords are counted per user name and client
address: three are free, then the next attempt from there waits 1 second, then 2, 4… up to 15 minutes, refused
with `429` and `Retry-After` without looking at the password; from other addresses the user signs in as usual.
Each attempt is counted before the password is checked, under a row lock, so parallel guesses cannot slip past
the count. The audit trail records each failure with how many came in a row; the Users page marks the user
"Slowed"; an administrator's reset ends the waits. At the gateway, token buckets in memory (Caffeine) rather than
Spring Cloud Gateway's `RequestRateLimiter`, which needs Redis: 20 sign-in attempts a minute per address and 1200
requests a minute per user, both with `429` and `Retry-After`. The client address is the one DataMine's own proxy
reports, believed only from this machine and private networks (`DATAMINE_PROXY_HOPS`). Limits are per gateway
instance; with several gateways, a shared store would be the next step.

### 1.7 TLS everywhere and security headers — P1, M
**Why.** Everything speaks plain HTTP: the browser to the UI and gateway, and the services to each other (including
the internal endpoint that hands out database credentials, which is protected by a shared key).

**How.**
* TLS at the edge: nginx, or a load balancer or ingress.
* Between services, TLS with a private CA (Spring Boot SSL bundles), or mutual TLS in place of the shared
  internal key.
* Database connections already support SSL per connection.
* nginx security headers: `Content-Security-Policy`, `Strict-Transport-Security`, `Referrer-Policy`,
  `Permissions-Policy` and `frame-ancestors`.

**Done when.** No credential or token crosses a network unencrypted, and a security-header scan passes.

**Status: done in 1.2, phase 20.** `DATAMINE_TLS=on` makes the UI's address HTTPS (nginx in Docker,
`serve-ui.mjs` with the scripts; plain HTTP to that port is redirected), with your certificate or one signed by the
installation's own certificate authority. The first service to start makes the authority and the certificates, as
it makes the key file; no separate script or tool is needed, and the Java code that writes them (DER, ECDSA P-256)
is checked against OpenSSL and a real handshake. `DATAMINE_INTERNAL_TLS=on` (Docker) puts the services, the
gateway and the UI's nginx on HTTPS to each other, each checking the other's certificate and name against that
authority; the shared internal key stays as well (mutual TLS was not needed for the goal). The service registry
stays plain HTTP: it carries addresses only. Headers: a Content-Security-Policy with scripts only from DataMine
itself (the inline theme script became a file, and the build no longer inlines critical CSS, which needs an inline
script), Strict-Transport-Security over HTTPS except at `localhost`, Referrer-Policy, Permissions-Policy,
frame-ancestors, X-Content-Type-Options and Cross-Origin-Opener-Policy on the UI, and `default-src 'none'` with
nosniff and `no-store` on the API. Styles may still be inline (`style-src 'unsafe-inline'`: Angular adds component
styles to the page); a nonce per page would remove that. Docker publishes the gateway and the registry on this
computer only. CI records all the traffic of Docker over HTTPS while sign-ins, sessions, password changes and a copy
run, and finds no password, token, cookie or key in it.

### 1.8 Retention and backups — P1, S–M
**Why.** The audit trail and the migration logs only grow (a large migration can write thousands of log lines), and
there is no guidance on backing up DataMine's own databases.

**How.** Retention settings (for example audit 365 days, migration logs 90 days, finished Spring Batch metadata 30
days) with a nightly clean-up job and an export (CSV/JSON) before deletion. A backup section in the setup guide and
in compose (scheduled `pg_dump`), and a tested restore.

**Done when.** Storage stays bounded and a restore from backup has been practised.

**Status: done in 1.2, phase 21.** Each service cleans up its own records each night (`DATAMINE_CLEANUP_AT`) and
10 minutes after it starts, by rules with a setting each (`DATAMINE_KEEP_AUDIT` 365 days, `_LOGS` 90, `_BATCH` 30,
`_DELIVERIES` 30, and the SQL workspace history, sync and migration runs, and notifications), in batches, and
writes what it removes to gzip files of JSON lines first (the export, as JSON only: one line a record keeps each
table's columns, which CSV would flatten). Settings > System shows the rules and the last clean-up, with **Clean up
now**. Backups: `scripts/backup.sh` and `backup.ps1` while DataMine runs (each service exports its H2 database as
one moment saw it and loads it into a new file), `restore.sh`/`restore.ps1` with DataMine stopped, and in Docker a
backup service (`pg_dump` each night, the key file and the archive, the newest 7 kept) whose `restore` also works on
a new machine. The restore is practised in CI on every push, on Linux, macOS, Windows and in Docker with every volume
deleted first. Sign-in sessions needed no rule: they already go when they end.

### 1.9 Observability — P1, M
**Why.** Each service exposes health and info only. There are no metrics to graph, no trace across the gateway and
services, and the logs are plain text.

**How.**
* Micrometer with a Prometheus endpoint, including DataMine's own metrics: rows per second, migrations by status,
  failures, schema applies, sign-in failures.
* Micrometer Tracing with OpenTelemetry, so one request can be followed across the gateway and services.
* JSON logs with the trace id.
* A Grafana dashboard and alert rules (service down, migration failed, error rate), shipped as an optional
  compose file.

**Done when.** A failed migration raises an alert and can be followed from the UI click to the database call.

**Status: done in 1.2, phase 22.** Every service serves its metrics for Prometheus only with a metrics token
(`DATAMINE_METRICS_TOKEN`), DataMine's own included (runs by outcome, migrations by status, rows copied, calls to the
migrated databases, compares, queries, schema applies, webhook attempts, refused sign-ins, clean-ups). Micrometer
Tracing with OpenTelemetry follows a request from the gateway through the services into a migration's job, its
steps and each database call, and sends it to an OTLP collector (`DATAMINE_OTLP_ENDPOINT`). The trace id is in
every log line (JSON with `DATAMINE_LOG_FORMAT=json`), in each answer (`X-Trace-Id`) and error (`traceId`), in the
UI as the reference of an error, and in each run of a migration's history. `compose.observability.yml` adds
Prometheus with the alert rules (a service down, a migration failed, the error rate, failed sign-ins, webhooks
given up), Grafana with a DataMine dashboard, and Jaeger. CI fails a migration and finds its alert in Prometheus and
its trace in Jaeger, from the request that started it to the database call that failed.

## 2. Scale and reliability

### 2.1 Highly available migration runner — P2, L
**Why.** A migration runs inside one migration-service instance, which holds the database credentials in memory.
If that instance stops, the run becomes `FAILED` and someone has to press restart. A second instance would not take
over, and starting two instances today could start the same queued work twice.

**How.**
* Store the queue in the database; instances claim work with row locks (`SELECT … FOR UPDATE SKIP LOCKED`) and a
  heartbeat.
* When an instance's heartbeat stops, another instance resumes its runs from the saved positions, which already
  survive a crash.
* Credentials for resumed runs: a service-to-service grant from connection-service, limited to the connections of
  that migration.
* Graceful drain on shutdown: finish the current chunks, release the claims.
* Schedules (1.1) the same way: an instance claims a due time before it starts the run. Today every instance
  would check the schedules; the start itself refuses a second run, but another instance could record that time
  as skipped. A resumed scheduled run can ask auth-service for a token of the schedule's owner, as a due run does.
* Webhook deliveries (1.1) too: each instance's dispatcher claims due deliveries with `SKIP LOCKED`, so a message
  is never sent twice. Today one instance sends them all.

**Done when.** Killing the instance that runs a migration lets another one finish it, with exact row counts.

### 2.2 Faster copies — P2, L
**Why.** Each table is read by one reader in primary-key order and written with JDBC batches. Tables run in
parallel, but one very large table limits the whole migration.

**How.**
* Split big tables into primary-key ranges and copy the ranges in parallel (Spring Batch partitioning, with
  positions saved per range).
* Native bulk paths where the engine has one: PostgreSQL `COPY`, the SQL Server bulk copy API, Oracle array
  binding with `APPEND_VALUES`, Db2 `INGEST` or `LOAD`.
* Measure on 10 to 100 million rows.

**Done when.** A large single table copies several times faster, with stop/resume and validation still exact.

### 2.3 Consistent reads for tables without a primary key — P2, M
**Why.** Tables without a primary key are read in the database's own order. Resuming such a table assumes the
source did not change in the meantime (the log says so), and rows changed during the copy may be missed or doubled.

**How.** An option to read from a consistent snapshot: PostgreSQL exported snapshots, Oracle `AS OF SCN`, SQL
Server snapshot isolation; Db2 has no shareable snapshot, so there the table is read under a share lock. Or use a physical row id (`ctid`, `ROWID`) for ordering where
the engine has one, and warn clearly when neither is possible.

**Done when.** A keyless table that changes during a copy still ends with exactly the snapshot's rows.

### 2.4 Data validation beyond row counts — P2, M
**Why.** Validation compares row counts. A copy with the right number of rows but changed values (for example lost
precision or a time zone shift) passes.

**How.** Optional checks per table: sums of numeric columns, min/max of dates, a hash over a sample of rows read in
key order from both sides, computed in each database where possible. Transformed columns are excluded or compared
after applying the same transforms. A report lists the differing rows.

**Done when.** A deliberately damaged target is reported with the table, column and example keys.

**Done in 1.1 (phase 12)**, as a row-by-row compare rather than sums and hashes: every source row, after the
column settings, against the target row with the same key, value by value, on demand or after every run. Still
to come:
* tables without a primary key compare only their numbers of rows; a compare by all columns (or by a unique
  index) would find changed rows there too;
* the compare reads every row through DataMine; for very large tables, checksums of key ranges computed in each
  database would read far less, and only the ranges that differ would then be compared row by row;
* a compare of chosen tables only, and a schedule of its own (today: by hand, or after every run).

### 2.5 Redundant registry and gateway, Kubernetes — P2, M–L
**Why.** One Eureka server and one gateway: if either stops, the UI stops working.

**How.** Two Eureka peers and two or more gateways behind a load balancer. Or, on Kubernetes, use its own service
discovery instead of Eureka (Spring Cloud Kubernetes) with a Helm chart: probes (the services already expose
liveness and readiness), resource limits, secrets, horizontal scaling.

**Done when.** Any single instance can be stopped without users noticing.

### 2.6 Events over a message broker — P2, M–L
**Why.** Audit events are posted from service to service over HTTP in the background (lost if auth-service is down
at that moment), and the UI polls migration progress every 2 seconds.

**How.** RabbitMQ or Kafka for domain events (audit, migration status, schema applies), with the outbox pattern so
that no event is lost. The gateway or a small notification service pushes progress to the browser over
Server-Sent Events or WebSockets.

**Done when.** Stopping auth-service for a minute loses no audit events, and progress appears without polling.

## 3. New features

### 3.1 Per-connection access, teams and approvals — P3, M–L
**Why.** Permissions are global: anyone with `CONNECTION_USE` can use every saved connection, including production
ones.

**How.** An owner and a share list per connection (users or teams). Optionally workspaces that group connections,
migrations and people. Production connections can only be a target after an approval by a second person, recorded
in the audit trail.

**Done when.** A user sees and uses only the connections shared with them, and a production load needs two people.

### 3.2 Single sign-on — P3, M
**Why.** Companies want their own identity provider and do not want separate DataMine passwords.

**How.** OpenID Connect (Keycloak, Microsoft Entra ID, Okta, Google) and optionally SAML. DataMine roles are mapped
from the provider's groups. Local accounts stay available for the first administrator and break-glass access.

**Done when.** A user signs in with the company account and gets the role their group maps to.

### 3.3 Scheduled and recurring migrations — P3, M
**Why.** Out of scope for version 1. Teams want nightly refreshes of test databases and repeatable runs.

**How.** A schedule per migration (cron with a time zone), "run only if the last run finished", templates that save
source/target/tables/transforms for reuse, and a comparison of runs (rows, duration, warnings).

**Done when.** A nightly copy runs unattended and its history shows every run.

**Done in 1.1 (phase 10).** Schedules (presets or cron, any time zone, as the owner, never two runs at once) and
the run history with a chart. Still to come: templates, and comparing two runs side by side.

### 3.4 Notifications — P3, S–M
**Why.** Long migrations finish when nobody is watching.

**How.** Per user and per migration: e-mail (SMTP), Slack, Microsoft Teams, or a generic webhook (signed) on
completion, failure or warnings. Templates include a link to the run.

**Done when.** A failed night run sends a message with the reason and the link.

**Done in 1.1 (phase 11).** The bell (the starter and the watchers of a migration, schedule owners), toasts and
desktop alerts; webhooks to Slack, Teams and JSON, signed, with retries, switching off, a delivery log and checks
that keep them to public addresses. Still to come:
* e-mail (SMTP), with a daily digest as an option;
* choosing per user which events reach the bell;
* connecting to the very address that was checked: today the host is resolved for the check and again for the
  connection, so a host whose DNS changes in between (DNS rebinding) could still reach a private address. A
  resolver pinned per attempt, or an egress proxy, closes that;
* message templates that administrators can change.

### 3.5 More objects in schema sync — P3, L–XL
**Why.** Schema sync creates tables, columns, primary keys, indexes, foreign keys, identity columns and defaults.
It does not carry views, sequences, check constraints, table and column comments, computed columns, partitioning,
triggers or stored procedures.

**How.**
* In order of value: comments and check constraints (mostly portable), then sequences, then views.
* Views need their SQL translated between dialects; show the translation for review, never apply it blindly.
* Computed columns and partitioning per engine.
* Triggers and procedures only as assisted translation with a human review; out of scope for version 1.

**Done when.** Each object type has its compare, plan, DDL and apply steps with tests on all four engines.

### 3.6 More data types — P3, M–L
**Why.** Types outside the canonical set are copied as text with a warning, which keeps the data but loses its type.
That covers intervals, arrays, spatial types (PostGIS, `SDO_GEOMETRY`, SQL Server `geometry`), enums,
user-defined and range types.

**How.** Canonical kinds for intervals and spatial data (WKB/WKT between engines). Arrays become JSON where the
target has no arrays. Enums become checked text. Each type gets a type-mapping row and value-conversion tests.

**Done when.** Each added type copies with its type preserved or a documented, reversible fallback.

### 3.7 Change data capture — P3, XL
**Why.** A migration is a one-time copy. Moving a live system needs the target kept up to date until the switch.

**How.** After the first copy, read changes with Debezium (PostgreSQL logical decoding, SQL Server CDC, Oracle
LogMiner, Db2) through Kafka Connect, apply them in order with the same transforms, show the lag, and offer a
cut-over step (stop writes, wait for zero lag, final validation).

**Done when.** A source under write load is followed by the target with bounded lag and a clean cut-over.

**Already there** (release 1.1, phase 9): repeated incremental runs with "insert or update" bring added and changed
rows across, by a column that grows (an id or a last-change time). They do not see deleted rows, and they need such
a column; change data capture closes both gaps and removes the wait between runs.

### 3.8 More engines — P3, L each
**Why.** Four engines today. MySQL and MariaDB are the most requested next. Cloud warehouses are common targets.

**How.** A new `Dialect` (types, metadata, DDL, quoting, value binding) plus its type-mapping tables and tests,
following the existing four. MySQL/MariaDB first; then Snowflake, BigQuery or Redshift as targets, through their
bulk-load paths.

**Done when.** The new engine passes the cross-engine test in every direction with the samples.

## 4. Engineering quality

### 4.1 UI unit and component tests — P1, M
**Why.** The UI is covered by end-to-end tests (`tests/ui-e2e.mjs`) and the screenshot tour, but has no unit
tests. Logic such as the transform editor, the wizards' validation and the JDBC URL builder is only tested through
the browser.

**How.** Angular's unit test runner with Vitest: services, pipes, `db-meta.ts`, password rules; component tests for
the transform editor and the wizards; run in CI. Keep the demo-mode backend as a test double.

**Done when.** The core UI logic is covered and the tests run in seconds in CI.

**Status: done in 1.2, phase 17.** As planned: 125 tests that take about six seconds (`npm test` in `frontend`), a
step of CI's UI job. Beyond the plan, the command palette, the keyboard shortcuts and the encryption keys card on
Settings, System are covered too. Writing the tests found two bugs, both fixed: the password strength meter showed
nothing for a short password the rules refuse, and the encryption keys card broke when one service did not answer.

### 4.2 Accessibility and translations — P2, M
**Why.** The UI has keyboard shortcuts and focus styles, but it has not been reviewed against WCAG, and all text is
English.

**How.** A WCAG 2.2 AA review (keyboard paths, focus order, contrast in both themes and all five accents,
screen-reader labels, reduced motion), automated axe checks in the end-to-end test, and Angular i18n with
extracted messages for a second language.

**Done when.** The axe checks pass on every screen and a second language can be switched on.

### 4.3 API contract checks — P2, S–M
**Why.** `docs/API.md` and the UI's TypeScript models were kept in line with the services by hand.

**How.** Export the OpenAPI document of each service in CI, fail when it changes without a matching change to the
docs, and generate the UI's request and response types from it.

**Done when.** A changed endpoint that the UI or the docs do not follow fails the build.

### 4.4 Load, soak and failure tests — P2, M
**Why.** Performance and memory were checked with tables up to 600,000 rows and a handful of parallel jobs.

**How.** Repeatable tests:
* tens of millions of rows;
* the maximum number of concurrent jobs;
* hours of mixed use to find memory growth;
* failure injection: kill services, the source or the target in the middle of a copy.

Record throughput per engine pair.

**Done when.** Published numbers per engine pair, and every failure case ends in an exact, resumable state.

### 4.5 Released images, versions and a changelog — P2, M
**Why.** Everything is built from source; there are no versions, released images or release notes.

**How.** Semantic versions with git tags. CI builds and signs the images and publishes them to GitHub Container
Registry, with a software bill of materials and a vulnerability scan. A `CHANGELOG.md`, and a compose file that
uses the published images instead of building.

**Done when.** `docker compose up` on a fresh machine runs a released version without building anything.

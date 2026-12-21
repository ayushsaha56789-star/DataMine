# Changelog

What changed in each version of DataMine. The details of how each part was built and checked are in
[docs/PHASES.md](docs/PHASES.md); what is still to come is in [docs/BACKLOG.md](docs/BACKLOG.md).

## 1.2.0 (21 December 2026)

Makes DataMine ready for a shared environment: versioned database changes, its own secrets per installation, UI
unit tests, short sessions that can be ended, password rules and sign-in protection, encrypted traffic with
security headers, retention and backups, and metrics, traces and alerts. Plan: [docs/PLAN.md](docs/PLAN.md),
section 5. Read the upgrade steps below before upgrading: secrets, sign-in tokens, the gateway's port and old
records change.

### Upgrading from 1.1.x or 1.0.x

* Back up DataMine's own data first: with the scripts, stop DataMine and copy the folder `.runtime/data`; with
  Docker, dump the four databases of `platform-db` ([docs/SETUP.md](docs/SETUP.md#upgrading)). Then `git pull`,
  and `scripts/start.sh --build` (Windows: `.\scripts\start.ps1 -Build`) or `docker compose up -d --build`. From
  1.2 on, `scripts/backup.sh` and Docker's backup service make backups while DataMine runs.
* **Old records are archived, then removed**: from 10 minutes after the first start, and each night, the audit
  trail older than a year, migration logs older than 90 days, Spring Batch records older than 30 days and the rest
  of the list in [docs/SETUP.md](docs/SETUP.md#retention-and-archive). To keep everything, set those
  `DATAMINE_KEEP_…` settings to `forever` before upgrading.
* Docker has a new `backup` service, which writes to `./backups` (`DATAMINE_BACKUP_DIR`) each night, a
  `platform-archive` volume for what the clean-ups removed, and its containers run in `TZ` (UTC when unset).
* **DataMine 1.1's development secrets are refused.** If your `.env` or environment still sets
  `DATAMINE_JWT_SECRET`, `DATAMINE_INTERNAL_KEY` or `DATAMINE_ENCRYPTION_KEY` to a `dev-only-…` value, remove
  it (or set a real one): a service with such a value stops and says so. With nothing set, the first service to
  start makes random keys for this installation and keeps them in its key file, `datamine.keys` in the data folder
  (`.runtime/data`, or the new `platform-keys` volume in Docker). Back it up with the data from now on.
* Saved database passwords and webhooks stay readable: those encrypted with the development key move to the new
  key at the first start, without anyone typing them again. Everyone signs in again once, as the JWT secret
  changed.
* Each service brings its own database up to date on its first start and records it there; your connections,
  migrations, users and history stay. Once upgraded, a database is not meant for an older version: to go back,
  restore the backup.
* The setting `datamine.enum-upkeep.enabled` (1.1) is gone: the change it switched is now one of the numbered
  steps, run once.
* **Sign-in tokens last 15 minutes** instead of 8 hours, and signing in also sets a session cookie that gets the
  next token. The UI renews by itself. Scripts that call the API keep the cookie and `POST /api/auth/refresh` with
  it, or sign in again ([README](README.md#using-the-api)). If `.env` sets `DATAMINE_TOKEN_TTL=8h` from 1.1,
  remove it.
* **The gateway needs the internal key** now, to ask auth-service about sessions. The scripts and `compose.yml`
  give it the key file; if you set `DATAMINE_INTERNAL_KEY` yourself, set it for the gateway as well.
* Behind HTTPS that ends before DataMine's own nginx, set `DATAMINE_COOKIE_SECURE=always`
  ([docs/SETUP.md](docs/SETUP.md#sign-in-sessions)).
* **Passwords someone else chose must be replaced.** Signing in with the built-in `Admin@123` now asks for a new
  password before anything else, and so will every password an administrator gives from now on (passwords people
  have now stay as they are). A script that signs in as such a user chooses a password first
  (`POST /api/auth/change-password`, then renews its token).
* **No account is locked any more** after wrong passwords: sign-in waits at that address instead. 1.1's settings
  `datamine.auth.max-failed-logins` and `lock-duration` are gone (see `DATAMINE_SIGN_IN_FREE_TRIES` and
  `DATAMINE_SIGN_IN_WAIT_MAX`), and so is the `locked` field of users in the API.
* **The gateway limits requests** and answers `429` with `Retry-After` above the limits: scripts wait that long and
  send again. With a load balancer in front of DataMine's nginx, set `DATAMINE_PROXY_HOPS=2`, or everyone shares
  the balancer's address ([docs/SETUP.md](docs/SETUP.md#passwords-and-sign-in-protection)).
* **Docker publishes the gateway (8080) and the service registry (8761) on this computer only.** Everyone else uses
  the UI's address, which serves `/api` too. To publish the gateway to the network as before, set
  `DATAMINE_GATEWAY_PORT=8080`.
* The UI image's nginx site moved from `frontend/nginx.conf.template` to `frontend/nginx/default.conf` (with the
  headers in `headers.conf` and a start script that sets up HTTP or HTTPS), and the image's health check now asks
  port 8081 inside the container. `DATAMINE_GATEWAY_URL` works as before.
* The UI's page loads its theme from `theme.js` instead of an inline script; a proxy of your own in front of
  DataMine passes it like the other files.
* HTTPS is new and stays off until you turn it on ([docs/SETUP.md](docs/SETUP.md#encryption-in-transit)). With it
  on at a name, browsers keep to HTTPS for that name for a year: keep it on.
* **Metrics, traces and JSON logs are new**, and need settings: the metrics with `DATAMINE_METRICS_TOKEN`, traces
  with `DATAMINE_OTLP_ENDPOINT`, JSON with `DATAMINE_LOG_FORMAT=json`
  ([docs/SETUP.md](docs/SETUP.md#observability)). Each log line now names its service, trace id and span id
  (`[migration-service,4bf92f35…,00f067aa…]`): a tool that reads the lines by their layout may need a change.
* Every answer has an `X-Trace-Id` header and every error a `traceId`; an unexpected error's reference is now that
  trace id instead of 8 characters.

### Observability (phase 22)

* **A reference for every request.** Each request has a trace id, from the gateway to the services and on into a
  migration's job and steps in the background (W3C `traceparent`, continued when a caller sends one). Answers carry
  it in `X-Trace-Id`, errors in `traceId`, and each log line beside the service's name. The UI shows it with a server
  error as its reference, with a copy button and a message that stays 15 seconds, and each run in a migration's
  history keeps the reference of the request (or schedule check) that started it.
* **Metrics for Prometheus** at `/actuator/prometheus` on each service, the registry included, only with
  `Authorization: Bearer <DATAMINE_METRICS_TOKEN>` (16+ characters; without a token the metrics are not served, and
  a sign-in token is never accepted there). Each metric names its service. DataMine's own: runs ended by outcome
  and trigger, migrations by status, rows copied, calls to the databases migrated and queried (connect, select,
  insert… with their errors), data compares and differences, SQL workspace queries, schema syncs applied, webhook
  attempts, refused sign-ins by reason, records the clean-ups removed. The counters an alert watches start at 0.
* **Traces** with `DATAMINE_OTLP_ENDPOINT` (OpenTelemetry, OTLP over HTTP; `DATAMINE_TRACE_SAMPLING`, 1.0): the
  gateway, the services, calls between them, the job, its steps and each database call, with the statement for
  migrations and schema syncs (never the SQL workspace's queries).
* **JSON logs**: `DATAMINE_LOG_FORMAT=json` (Elastic Common Schema), `logstash` or `gelf`, with the trace id.
* **`compose.observability.yml`**: Prometheus (v3.17) with DataMine's alerts (a service down, a failed run, server
  errors above 5%, many failed sign-ins, webhook messages given up), Grafana (13.3) with a DataMine dashboard and its
  Prometheus and Jaeger data sources provisioned (a trace shown by its id; searching for traces is on Jaeger's own
  page), and Jaeger (2.23) for the traces; all on this computer only. With
  `DATAMINE_INTERNAL_TLS=on` Prometheus reads the services over HTTPS against the installation's authority, and the
  token never travels unencrypted.
* **Checked**: new tests `tests/observability.mjs` in CI with the scripts (JSON logs) and in Docker over HTTP and
  then HTTPS: the metrics only with the token on every service, the reference in answers and errors, a traceparent
  continued, a failed run's reference in its history, its log lines, its trace in Jaeger (the gateway,
  migration-service and the failed connection), the alert in Prometheus, the dashboard and both data sources in
  Grafana, and, in a recording of the network, the token never unencrypted over HTTPS. Backend tests for the token
  on the gateway, the registry and the services, the trace across the gateway and into the job's database calls, the
  settings, and the database call names; UI tests for the reference.

### Retention, archive and backups (phase 21)

* **Old records go, archived first.** Each service removes the records older than their setting allows, each
  night at `DATAMINE_CLEANUP_AT` (03:30) and 10 minutes after it starts: the audit trail (`DATAMINE_KEEP_AUDIT`, 365
  days), the SQL workspace's history (`_QUERIES`, 90), schema sync history with its statements and migration runs
  with their data compares (`_RUNS`, 365; each migration keeps its last run), migration logs (`_LOGS`, 90), Spring
  Batch's records of finished jobs no migration points to (`_BATCH`, 30), ended webhook deliveries
  (`_DELIVERIES`, 30) and notifications (`_NOTIFICATIONS`, 90). Days, hours, minutes or `forever`. Before removing
  them, a service writes them to a gzip file of JSON lines in its folder of the archive (`DATAMINE_ARCHIVE_DIR`;
  Docker: the `platform-archive` volume), readable by its owner only. In batches, each in its own transaction, so
  the service goes on working; one clean-up at a time; audited `RETENTION_CLEANUP`.
* **Settings > System, Retention and archive**: each service's rules, how long each keeps, what the last clean-up
  removed (a table's rows on hover), when the next runs, and **Clean up now** after a confirmation. API:
  `GET /api/{auth,connections,schema,migrations}/retention` and `POST …/retention/run` (`SYSTEM_MONITOR`).
* **Backups while DataMine runs.** `scripts/backup.sh` (Windows: `scripts\backup.ps1`) asks each service for a copy
  of its database as one moment saw it: H2 writes every table out as SQL in one serializable transaction, so writes
  go on meanwhile, and loads it into a new, closed database file. With the key file and a README, into
  `backups/datamine-<date>-<time>`; the newest 7 are kept (`DATAMINE_BACKUP_KEEP`), and the archive is collected in
  `backups/archive`. Not H2's `BACKUP TO` or a copy of the file: in a database with some history, H2 puts new changes
  where a copy of the open file does not find them, and such a copy lacked the last minutes of work.
* **Restore with one command**, DataMine stopped: `scripts/restore.sh latest` (or a folder; `restore.ps1`). The
  backup's files are copied in first, and only then does what was there move aside, to
  `before-restore-<date>-<time>` in the data folder, never deleted.
* **Docker: a backup service.** `postgres:17-alpine` running `docker/backup/backup.sh`: each night at
  `DATAMINE_BACKUP_AT` (02:30) `pg_dump` of the four databases, the key file and the archive, into `./backups`,
  owned by whoever owns that folder. `docker compose exec backup sh /datamine/backup.sh now | list | restore
  latest`. A restore makes each database anew and refuses while the services are connected; into a new key volume
  (a new machine, or after `docker compose down -v`) it gives the key file the owner it had.
* **Proved in CI, on Linux, macOS, Windows and Docker**: a record in each of the four databases, a backup, another
  record, a restore, and the first is back while the second is not, and every saved password opens; in Docker every
  volume is deleted before the restore, and DataMine comes back over HTTPS. New tests `tests/backup.mjs` and
  `tests/retention.mjs` (each rule runs without an error, on PostgreSQL in Docker). Backend tests: the clean-up
  engine on H2 and PostgreSQL (batches, children and grandchildren, composite keys, local-time columns, the archive,
  one at a time), the backup (a write not yet committed is neither waited for nor copied; the copy opens with the
  service's credentials), and migration-service's rules end to end; 5 UI tests.

### Encryption in transit and security headers (phase 20)

* **HTTPS at the UI's address.** `DATAMINE_TLS=on` makes the UI's port answer HTTPS (TLS 1.2 and 1.3), and plain
  HTTP sent to it is redirected to the same page over HTTPS: nginx in Docker, `scripts/serve-ui.mjs` with the
  scripts. Bring your own certificate (Docker: `tls.crt` and `tls.key` in `docker/tls`; the scripts:
  `DATAMINE_TLS_CERT` and `DATAMINE_TLS_KEY`), or let DataMine make one for `DATAMINE_TLS_HOSTS`.
* **The installation's own certificate authority.** The first service to start makes it, as it makes the key file,
  in the data folder's `tls` (Docker: the new `platform-tls` volume), and signs the certificates with it: ECDSA
  P-256 keys, the authority for 10 years, the UI's certificate for 825 days (what browsers accept), renewed at a
  start before their end or when the names change. Trust its `ca.crt` in a browser to open DataMine without a
  warning. The keys are readable by their owner only (the UI's key also by the group nginx joins in Docker).
* **HTTPS between the services (Docker).** `DATAMINE_INTERNAL_TLS=on` makes every service answer HTTPS only and
  register that port with Eureka; the UI's nginx, the gateway (its routes, session checks and health probes) and
  the services' calls to each other check the certificate and its name against the installation's authority.
  The service registry stays plain HTTP: it carries addresses, no credentials. The image's health check uses
  OpenSSL then.
* **Proved in CI.** Docker runs over HTTPS at the UI and between the services while all the traffic is recorded,
  and the recording holds none of the administrator's password, the tokens, the session cookie, the internal key or
  a saved database password; the same recording over plain HTTP holds them.
* **Security headers on every page and file of the UI**: a Content-Security-Policy that lets scripts, styles,
  fonts and requests come only from DataMine itself (no inline script, no `eval`, no other site's code) and lets no
  site frame DataMine, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: same-origin`,
  a `Permissions-Policy` without camera, microphone, location, payment or USB, and
  `Cross-Origin-Opener-Policy: same-origin`. Over HTTPS at a name other than `localhost`,
  `Strict-Transport-Security` for a year. The page's theme script became a file and the production build no longer
  inlines critical CSS, so nothing inline is left for the policy to refuse.
* **And on every API answer**: `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'`,
  `Cross-Origin-Resource-Policy: same-origin`, besides nosniff, `X-Frame-Options: DENY`, `no-store` and
  `Referrer-Policy: no-referrer`.
* **Docker publishes the gateway and the registry on this computer only**: a client elsewhere reaching the gateway
  directly could claim any browser address.
* New test `tests/headers.mjs` (the headers, the cookie, and with an `https://` address TLS, the redirect and
  Strict-Transport-Security); the browser test runs under the policy and over HTTPS too. 20 new backend tests:
  certificates OpenSSL and Java accept (a real TLS handshake, by name and by address; another installation's
  authority refused), renewal, concurrent first starts sharing one authority, permissions, and the gateway and a
  service running with HTTPS between them.

### Passwords and sign-in protection (phase 19)

* **A password someone else chose must be replaced.** Someone an administrator creates, or whose password an
  administrator sets, chooses a password of their own at the next sign-in, and so does anyone who signs in with the
  built-in `Admin@123`. Until then DataMine shows only "Choose your password" (right after signing in it asks only
  for the new one), and the API refuses everything else with 403 and the reason. The Users page marks them "New
  password". `DATAMINE_ADMIN_PASSWORD` set before the first start still gives the first administrator a password of
  your own.
* **The last five passwords cannot be chosen again**, nor the built-in one.
* **No more locked accounts.** 1.1 locked an account for everyone for 15 minutes after five wrong passwords, which
  anyone who knew a user name could do again and again. Now wrong passwords slow down sign-in for that name from
  that address only: three are free, then each attempt waits longer (1, 2, 4… seconds, up to 15 minutes;
  `DATAMINE_SIGN_IN_FREE_TRIES`, `DATAMINE_SIGN_IN_WAIT_MAX`). The right password ends the waits there, and an
  administrator's new password everywhere. Each failure is in the audit trail with how many came in a row and the
  wait that follows; the Users page marks the user "Slowed", with the number of addresses.
* **The gateway limits requests**: 20 sign-in attempts a minute per address, and 1200 requests a minute per user
  (per address before signing in), with `429` and `Retry-After` above that (`DATAMINE_SIGN_IN_LIMIT`,
  `DATAMINE_REQUEST_LIMIT`). The UI says "Slow down". The address is the browser's, as the proxy in front of the
  gateway reports it (`DATAMINE_PROXY_HOPS`); an address a client writes itself is not believed.
* API: `mustChangePassword` on the profile and on users, `slowedSignIns` on users, the token claim `chpw`, field
  errors from `POST /api/auth/change-password`, and `Retry-After` with `retryAfterSeconds` on every `429`
  ([docs/API.md](docs/API.md#passwords-someone-else-chose-12)).
* The demo mode has a user who must choose a password (`priya`) and one whose sign-in waits elsewhere (`sam`).
* New end-to-end test `tests/passwords.mjs` (about 15 seconds), in CI on Linux and in Docker. The browser test has
  91 checks: a new user chooses a password of their own first. CI starts DataMine with a test administrator
  password.
* **Fixed: an empty `DATAMINE_ADMIN_PASSWORD`** (set, but blank, outside `.env` and Compose) made a first
  administrator nobody could sign in as (since 1.0). It now counts as not set.

### Sign-in sessions (phase 18)

* **Short tokens, renewed from a session.** Signing in gives a token for 15 minutes and sets a session cookie,
  `datamine_session`: HttpOnly, SameSite=Strict, sent only to `/api/auth`, `Secure` over HTTPS. The UI keeps the
  token in memory only (1.1 kept it in `localStorage`, where any script in the page could read it), renews it a
  minute before it ends, gets one at start from the cookie, so a reload keeps you signed in, and renews once and
  sends again when a request is answered 401. Signing out in one tab signs out the others.
* **Each renewal replaces the cookie.** The cookie before still renews for 30 seconds (two tabs at once, a lost
  answer); used after that, someone has a copy: the session ends and the audit trail records `SESSION_REUSE`.
* **Sessions end**: after 8 hours without use and a day after signing in (`DATAMINE_SESSION_IDLE`,
  `DATAMINE_SESSION_MAX`), when you sign out, when you change your password (your other sessions), and when an
  administrator disables or deletes you, sets your password or signs you out everywhere. A new role, or a role
  with other permissions, makes the tokens from before too old: the UI renews and goes on with the new
  permissions.
* **The gateway checks the session of every token**, asking auth-service at most every 30 seconds per session
  (`datamine.gateway.session-check`): the token of an ended session stops working within that time, everywhere.
  When auth-service cannot say, no token is trusted (503, with the reason).
* **Profile: "Where you're signed in"** lists your sessions (browser and system, address, when signed in, last
  active, when it ends), with "Sign out" for one and "Sign out everywhere else". **Users** shows each user's
  sessions, and "Sign out everywhere" ends them.
* API: `POST /api/auth/refresh`, `POST /api/auth/logout`, `GET /api/auth/sessions`, `DELETE
  /api/auth/sessions/{id}`, `DELETE /api/auth/sessions` (everywhere else), `DELETE /api/users/{id}/sessions`, and
  `activeSessions` on a user ([docs/API.md](docs/API.md#sessions-and-tokens-12)).
* The demo mode has sessions too, with three sample ones.
* New end-to-end test `tests/sessions.mjs` (seven parts at the same time, about a minute), in CI on Linux and in
  Docker; the browser test has 87 checks.
* **Fixed: the audit trail recorded the gateway's address** (127.0.0.1, or the gateway's container) for every
  request that came through it, since 1.0: the gateway dropped the browser's address that nginx passes on. The
  services now get the browser's address and protocol (`X-Forwarded-For`, `X-Forwarded-Proto`), and nothing else
  of what the proxies in front say. Without that, the session cookie could not have known it came over HTTPS.
* When auth-service refuses the gateway's internal key (the two read different secrets), requests answer 503 with
  that reason, instead of saying auth-service is not running.
* The audit trail's action filter lists every action the services record (1.1's schedule, webhook, data compare
  and SQL workspace actions were missing).
* The profile page's role chips were drawn as cards (since 1.0).

### UI unit tests (phase 17)

* **The UI has unit and component tests**: 125 of them, run by Angular's unit-test builder with Vitest in Node
  (jsdom, no browser), in about six seconds. `npm test` in `frontend` runs them once, `npm run test:watch` again on
  every change. They cover the formatting helpers, the JDBC URLs, SQL statements and tokens, the password rules,
  sign-in with its interceptor and guards, recent items and the theme, and the components with logic: the
  connection form, the migration wizard and its transform editor, the command palette, the keyboard shortcuts and
  the encryption keys on Settings, System. Components that need data use the demo backend, answering at once.
* CI's UI job runs them, after the formatting check.
* **Fixed: the password strength meter showed nothing** for a short password the rules refuse, such as `abc`
  (in 1.0 and 1.1). It now says "weak".
* Fixed before release: the encryption keys on Settings, System stayed at "Checking…", with errors in the
  browser's console, when connection- or migration-service did not answer. The card now shows the keys of the
  service that answered and why the other is missing.

### Secrets (phase 16)

* **No secret is shared between installations any more.** The JWT secret, the internal key and the encryption key
  come from their environment variable, from a file it names (`DATAMINE_JWT_SECRET_FILE` and so on, for Docker
  and Kubernetes secrets), or else from the installation's key file, which the first service to start makes with
  random values (readable by its owner only) and the others read. The start scripts and Docker set it up: in
  Docker it is the `platform-keys` volume, shared by the gateway and the four services.
* **A service with a development or weak secret does not start.** 1.1's development values are refused, and so
  are a JWT secret under 32 characters and an internal or encryption key under 16. The message says where the
  value came from and what to do. Before, the services only logged a warning.
* **The encryption key can change without losing anything.** Every encrypted value now records the key that
  encrypted it (`v2:<key id>:…`). New values use the current key; the keys listed in
  `DATAMINE_ENCRYPTION_OLD_KEYS` still decrypt; and the saved passwords, driver-property secrets, webhook
  addresses and signing secrets on an older key move to the current one when connection- and migration-service
  start. Values saved by 1.0 and 1.1 are read with every key, and with 1.1's development key last.
* **Settings, System shows the encryption keys**: the current key's id, how many connections and webhooks are on
  it or on an older one, which ones no key here can open, and a "Re-encrypt now" action (permission "Monitor
  system", recorded in the audit trail). It also warns when connection- and migration-service use different
  keys, and says when the older keys are no longer needed.
* New tests: the key file (made once, shared, private, completed when an entry is missing, sixteen services
  starting together agreeing on one set of keys), every source and its order, the refused values with their
  messages (also through a real start), key rotation in the cipher, the encryption endpoints of both services,
  and 1.0.1 and 1.1.0 databases whose passwords and webhooks were saved with the development key.

### Versioned database changes (phase 15)

* **The services' tables come from numbered scripts** (Flyway), for H2 (the default file databases) and for
  PostgreSQL (the `postgres` profile and Docker). A new database gets all of them on the first start; each later
  change to the tables is a new script, run once and in order, and recorded in the database (the table
  `flyway_schema_history`). Spring Batch's tables are part of migration-service's scripts.
* **Databases made by 1.0 and 1.1 upgrade in place.** On the first start of this version such a database is
  recorded as version 0; the first script then adds what it lacks (the tables and columns of 1.1) and leaves
  what it has as it is, and the next step changes the columns that store a choice to text, as 1.1 did. Checked
  on copies of real 1.0.1 and 1.1.0 databases, H2 and PostgreSQL: every row kept, and the same tables, columns,
  keys and indexes as a new database.
* **A service whose tables do not match its code does not start**, and says which table and column differ, and
  what to do. Before, Hibernate changed the tables to fit the code where it could, and quietly left the rest.
* **New tests** start auth-, connection-, schema- and migration-service on databases as 1.0.1 and 1.1.0 left
  them (H2, and PostgreSQL in CI), with rows in them, and check the rows after the upgrade. Another changes a
  table by hand and expects the service to refuse to start, with the message above.

## 1.1.0 (18 December 2026)

Makes everyday work faster, and lets DataMine keep data in step on its own: insert-or-update and incremental
copies, schedules with a run history, notifications and webhooks, a row-by-row data compare, a read-only SQL
workspace, and search, bulk actions, shortcuts and reports. Plan: [docs/PLAN.md](docs/PLAN.md), section 5.

### Upgrading from 1.0.x

* Stop DataMine, `git pull`, then `scripts/start.sh --build` (Windows: `.\scripts\start.ps1 -Build`), or
  `docker compose up -d --build` with Docker ([docs/SETUP.md](docs/SETUP.md)). Each service brings its own
  database up to date when it starts (new tables and columns, and room for the new statuses); your connections,
  migrations, users and history stay.
* Administrators get every new permission. Data engineers get "Run queries" (the SQL workspace) once; if an
  administrator takes it away later, it stays away. Webhooks need the new "Manage integrations" permission,
  which only administrators have at first.
* Fixed: the start scripts now start the newest build of each service. Before, they took the first jar by name,
  so after `--build` an older version's jar, still in `backend/*/target/`, started instead of the new one. This
  also hit upgrades from 1.0.0 to 1.0.1: if that machine still runs 1.0.0, the upgrade to 1.1.0 fixes it.

### Keep targets in sync (phase 9)

* **New load mode "Insert or update"** (`UPSERT`): rows whose primary key is already in the target are updated,
  the others are inserted. It works the same on Oracle, SQL Server, PostgreSQL and Db2, large values included.
  The target needs a primary key (the run stops at once with the reason when it has none).
* **Incremental copies**: choose a column that only grows for a table (an id, or a last-change time) under "New
  or changed rows only" in the table's settings. The first run copies every row; each later run reads only the
  rows after the point the previous run reached. The migration page shows this run's window and where the next
  run starts, and "Read all again" starts over for one table or all of them.
  * With "insert or update" and a last-change time, changed rows are updated in the target; with "append" and an
    id, new rows are added.
  * Rows deleted in the source stay in the target, and rows without a value in that column are copied by the
    first run only.
* **Inserted and updated rows** are counted apart, on the migration page, in the log ("1,000 updated, 2,000
  inserted") and in the API. The row-count check expects the rows before the run plus the rows inserted.
* "Duplicate" keeps a table's incremental setting, and "Run again" says what the next run will do in each load
  mode.
* **Upgrading from 1.0**: when a service starts, columns of its own database that store a choice (such as the
  load mode, a status or a permission) are changed from a fixed list of values to text, so they accept values
  added by new versions. 1.0 databases kept their data in this change (checked on copies of real 1.0
  databases). It can be switched off with `datamine.enum-upkeep.enabled=false`.
* **New test** `tests/incremental.mjs`: a round trip PostgreSQL → each engine → PostgreSQL, where the second run
  of each leg must insert exactly the new rows and update the changed ones. It runs in CI (PostgreSQL) and in the
  Engines workflow (all four engines).

### Schedules and run history (phase 10)

* **Schedules**: a migration can start by itself. On its page, "Add schedule" offers every few hours, every day,
  Monday to Friday, chosen days of the week, a day of the month (or its last day) or a cron rule, in any time
  zone. The next five times show while you choose, in the schedule's zone and in yours. Summer time is followed:
  a time the clocks skip runs right after the change, and a time that comes twice runs once.
  * A scheduled run starts **as the person who saved the schedule**, with their permissions as they are at that
    moment. If that user was removed or disabled, or lost "Run migrations" or "Use connections", the schedule
    switches itself off and says why. Saving it again switches it back on, with you as its owner.
  * A run that is still going is never started twice: that time is skipped and recorded. A time missed while
    DataMine was stopped runs once when it starts again. When a service DataMine needs does not answer, the run
    is tried again for 10 minutes. After three times in a row without a start, the schedule switches itself off.
  * Switch a schedule on or off from the migration page or the new **Schedules** page. That page shows every
    schedule, the runs of the next 24 hours on a time line, and which ones did not start last time.
* **Run history** on every migration page: each run with who or what started it, when, how long it took, the
  rows, and the result. Times a schedule came due without a run are listed with the reason. A chart shows the
  last 30 runs by duration. Migrations that ran before this version start their history with their latest run.
* The migrations list shows when a migration runs next.
* Scheduled starts, skips, refusals and schedule changes are in the audit trail and the migration's log.
* New settings: `DATAMINE_SCHEDULE_POLL` (how often due schedules are looked for, 15 s; `0` switches them off for
  an instance) and `DATAMINE_SCHEDULE_RETRY` (10 minutes).
* **New test** `tests/schedules.mjs`, in CI on Linux and in Docker: a schedule due at the next minute must start
  the copy with nobody signed in and show in the history, and the schedule of a user disabled in the meantime
  must switch itself off with the reason.
* Fixed in the UI along the way: a drawer opened inside a page (such as the schedule editor) no longer slides
  under the top bar, tooltips near the edge of the screen no longer make the page wider, and the left-hand
  buttons of drawer footers (such as "Remove") sit on the left again.

### Notifications and webhooks (phase 11)

* **The bell** in the top bar tells you when a run you started ends (completed, completed with warnings, failed
  or stopped by someone else), and when a schedule you own skipped a time, did not start or was switched off.
  * The count of unread messages is on the bell and in the browser tab's title. New messages also pop up with a
    link to the migration while DataMine is open. Mark them read one by one or all at once, or remove them.
  * **Desktop alerts**, if you want them: switch them on in the bell (your browser asks first), and new messages
    pop up on your desktop while DataMine is in a background tab.
  * Messages are kept for 90 days.
* **Watch** a migration (on its page) to be told about all its runs, whoever starts them. The button shows how
  many people watch it.
* **Webhooks** (Administration → **Integrations**, new permission "Manage integrations", which administrators
  have): send these events to a **Slack** channel, a **Microsoft Teams** channel or **any tool that takes JSON**.
  * Choose the events for each webhook ("Problems only" picks the failures and the schedules that need someone).
    Slack and Teams get a readable message with a link to the migration; JSON tools get the event with the
    migration and the run (rows, duration, who started it).
  * Every message is **signed** with a secret that is shown once, so your tools can check it came from DataMine.
    The Integrations page shows the code to check it in Python and Node.js. "New secret" replaces it at once.
  * **Send test** shows the answer at once. The **delivery log** shows every message, its attempts and the
    answer, and can send one again.
  * A message that cannot be delivered is tried again for about 2.5 hours (after 15 s, 1 min, 5 min, 30 min and
    2 h). After 10 failed messages in a row, DataMine switches the webhook off and tells whoever set it up.
  * Webhook addresses and secrets are stored encrypted. Webhooks may only reach public addresses, so they cannot
    be used to reach the servers around DataMine; `DATAMINE_WEBHOOK_ALLOWED_HOSTS` allows chosen hosts or
    networks, such as a receiver inside the company.
* New settings: `DATAMINE_PUBLIC_URL`, the address people open DataMine at, for the links in messages
  (`http://localhost:4200` by default); `DATAMINE_WEBHOOK_ALLOWED_HOSTS`; and `DATAMINE_ENCRYPTION_KEY`, already
  used for connection passwords, is now also needed by migration-service (set it the same for both).
* Stopping a migration that was still waiting to start now also closes its line in the run history.
* **New test** `tests/notifications.mjs`, in CI on Linux and in Docker: a receiver in the test checks the signed
  messages of a failed run, the bell of the user who started it and of a watcher, the refused addresses and a
  delivery that is tried again. The browser test now also covers watching, the bell and adding a webhook.

### Data compare (phase 12)

* **Compare now** on a migration's page checks the copy row by row. DataMine reads the source rows the way the
  copy reads them (the same filter, row limit and column settings), finds the target row with the same primary
  key, and compares the values as values, not as text: `10.5` and `10.50` are equal, and so is a time that the
  target engine keeps with fewer digits.
  * Per table you see the rows that match, the rows missing on the target, the rows only on the target, and the
    rows that differ, with the column and both values (the first 50 rows; the first 20 keys missing or extra),
    and which columns differ most.
  * Differences between engines that are not changes are not reported: Oracle's empty text is NULL, PostgreSQL
    drops NUL characters, fixed-length text is padded, decimals are rounded to the target column's scale, `REAL`
    numbers keep about seven digits, SQL Server `DATETIME` rounds to 1/300 of a second, and JSON and XML are
    compared by content.
  * Tables without a primary key compare their numbers of rows.
  * The compare runs in the background; the page follows it live, and it can be stopped. The last 20 compares of
    each migration are kept, and an earlier one can be opened again.
* **Compare after each run**, a new option in the wizard: every run ends with a compare, and a run whose compare
  finds differences ends "completed with warnings".
* While a compare runs, the migration cannot be started, resumed or deleted, and a schedule that comes due skips
  that time (recorded as skipped, without counting toward switching the schedule off).
* The keys and values a compare found are shown to people who may use connections; others see the counts.
* New setting `DATAMINE_COMPARE_THREADS`: how many compares may run at the same time (2).
* **Tests**: the browser test changes three rows of the target behind DataMine's back and checks that the next
  compare lists exactly those, with their keys and values. The cross-engine test now compares every copied row
  in all 16 directions.
* Fixed in the UI along the way: the accent colour of the running run in the run history (and of other "live"
  marks) was missing.

### SQL workspace (phase 13)

* **SQL workspace**, a new page (in the sidebar under Data, and in the command palette): pick a connection and a
  schema, and look at the data with SQL.
  * The schema's tables and views on the left, with their columns and types: click a name to put it in the query,
    or ▶ to look at a table.
  * An editor with highlighting (words that change data are underlined), completion of tables, columns (also
    after an alias such as `o.`) and keywords with Ctrl+Space, Ctrl+/ to comment lines, Shift+Alt+F to format,
    and Tab to indent. Ctrl+Enter runs the statement under the cursor (or the selection) when there are several;
    Esc stops a running query. The editor keeps its text when you leave the page.
  * Results in a grid: the column types, numbers aligned right, `NULL` marked, sort by any column, filter, and
    double-click to copy a value. Copy all as tab-separated text (for a spreadsheet), or download CSV (formulas
    cannot sneak into a spreadsheet through it) or JSON. You choose the row limit (100 to 10,000), and a note says
    when there were more rows.
  * **History**: your last 100 queries with their outcome, rows and time, to open or run again.
  * **Saved queries**: a name, a description, and the connection and schema if you want; private, or shared with
    everyone who may run queries (only you can change or delete yours). Ctrl+S saves.
  * The explorer has a **Query** button that opens its table in the workspace.
* **Read-only, checked twice.** Before a query reaches the database, DataMine reads it the way that database would
  (strings, quoted names, comments) and refuses anything but one statement that reads: `SELECT` or `WITH`, and on
  PostgreSQL also `EXPLAIN`, `SHOW`, `TABLE` and `VALUES` (`VALUES` on Db2). Statements that change data or
  objects, a second statement, `SELECT … INTO` and functions that act outside the query (sequences, links to other
  databases, files and network calls) are refused with a message that says why. The query then runs in a
  transaction that is always rolled back, read-only where the database enforces it (PostgreSQL and Oracle), with a
  time limit.
* **New permission "Run queries"**, for administrators and data engineers. Running a query also needs "Use
  connections". On an existing installation the data engineer role gets it once, when the auth service starts;
  if an administrator removes it later, it stays removed.
* Every query is in the audit trail, refused and failed ones as failures. Each person may run 2 queries at a time,
  and a running query can be stopped.
* New settings `DATAMINE_SQL_TIMEOUT` (60 s), `DATAMINE_SQL_MAX_ROWS` (10,000) and `DATAMINE_SQL_MAX_RUNNING` (8).
* Demo mode answers queries on one sample table (with `WHERE`, `GROUP BY`, `HAVING`, `ORDER BY` and each engine's
  row limit) in each engine's own words: names, types and error messages. `SELECT pg_sleep(20)` on a PostgreSQL
  connection gives a query to stop.
* **Tests**: `tests/queries.mjs` runs the workspace on every engine: results, limits, the schema, refusals, a long
  query stopped, the history, saved queries and the permission. In CI on Linux, in Docker and on macOS
  (PostgreSQL), and in the Engines workflow (all four). The browser test grew to 63 checks.
* Fixed along the way:
  * the explorer's schema list could show the first schema instead of the one in use when the page opened on a
    schema;
  * a change of the address's query alone (the explorer's place, the status filter on Migrations) faded the whole
    page out and in again, and clicks went nowhere while it did. Only a new page fades in now.

### Find, act on many, report (phase 14)

* **The command palette searches your data** (Ctrl+K, or "Jump to anything" at the top). Besides pages and
  commands, it finds as you type: migrations (by name, connection or schema), connections, tables of the schemas
  you browsed lately, saved queries and schedules. Enter opens what you chose: a migration's page, a connection or
  a table in the explorer, a saved query in the SQL workspace.
* **Recent items**: with nothing typed, the palette starts with what you opened lately (migrations, connections
  and tables in the explorer, saved queries). The 12 newest are kept, per user, in this browser.
* **Keyboard shortcuts**, listed with `?`: `g` then a letter goes to a page (`g m` Migrations, `g c` Connections,
  `g q` SQL workspace, and so on; only the pages your role opens), `n` then `m` or `c` starts a new migration or
  connection, and `/` goes to the page's search box. Keys typed into a field are left alone.
* **Several migrations at once**: tick migrations, or all of a page, then start, resume, stop or delete them
  together. Each button counts the selected migrations it applies to; starting, stopping and deleting ask first.
  When some cannot be changed, the others still are, and the page lists the ones that were not and why. Esc clears
  the selection. New endpoint `POST /api/migrations/bulk` (`MIGRATION_RUN`; starting and resuming also need "Use
  connections").
* **More filters on Migrations**: the engine and the connection (source or target), besides the status and the
  search, which now also matches connection and schema names. They stay in the address, to bookmark or share a
  filtered list.
* **Migration report**: the new Report button on a migration's page opens a page made for printing or saving as
  PDF. It has the outcome in one sentence, the source and target, the latest run's figures, every table with its
  rows and checks (row count, latest data compare), that compare, the options, the last 10 runs and the warnings
  and errors of the latest run. The tables also download as CSV for a spreadsheet. The page is the same in the
  light and dark themes, and prints without the app around it.
* Demo mode does all of the above.
* **Tests**: a new API test for the bulk endpoint and the new filters. The browser test grew to 78 checks: the
  report and its CSV, the palette's search and recent items, shortcuts, the connection filter, Esc, and a bulk
  delete.
* Fixed along the way: "New connection" in the command palette did nothing when the Connections page was already
  open (the same for opening a connection's settings from the palette).

## 1.0.1 (16 December 2026)

Proves what version 1 does, on every system, and keeps it proven. Also brings the UI refresh and the setup steps
for every system.

### Checked automatically on GitHub

* **[CI workflow](.github/workflows/ci.yml)**, on every push and pull request:
  * the backend tests, with the live PostgreSQL tests switched on, and Java formatting;
  * the UI formatting, production and demo builds;
  * DataMine started with the scripts on Linux (with the sample PostgreSQL), followed by the smoke test, the API
    test and the 40-check browser test;
  * the whole platform in Docker, the same tests, and a restart that must keep the data;
  * the PowerShell scripts on Windows, in Windows PowerShell 5.1 and in PowerShell 7.
* **[macOS workflow](.github/workflows/macos.yml)**: the shell scripts on macOS with the sample PostgreSQL, on an
  Intel Mac. Apple silicon on demand (Actions → macOS → Run workflow), because GitHub often has no such machine
  free and a job that never starts would mark every push as failed.
* **[Engines workflow](.github/workflows/engines.yml)**: the Oracle, SQL Server, PostgreSQL and Db2 samples in
  Docker, and schema sync, full copy, row counts, Unicode text and foreign keys checked in all 16 directions. Runs
  nightly, on demand, and when the engine changes. First full run: 16 of 16 directions pass.
* When a check fails, the reason shows on the run's summary page (no need to open the logs).
* **New test** `tests/smoke.mjs`: the UI answers, sign-in works, all six services are up within a minute (and
  with `--expect-data`, saved data is still there).

### Fixed (found by the new checks)

* **Oracle as a source**: reading a table's columns failed with `ORA-17027: Stream has already been closed`. The
  column default is a `LONG`, which Oracle streams and closes once a later column is read; the columns are now
  read in order.
* **Oracle to PostgreSQL and Oracle to SQL Server**: foreign keys to an identity key could not be created. The
  identity `NUMBER` became `BIGINT` but the referencing `NUMBER(19)` became `NUMERIC(19)`, and the engines refuse
  keys between different types. A column that references a whole-number identity key now takes the key's type,
  with a note in the plan.
* **Windows**:
  * `scripts/build.ps1` called `mvnw.cmd` by its bare name, which PowerShell does not run from the current
    folder: the first start failed at the build step.
  * Windows PowerShell 5.1 stopped on npm's warnings, which npm writes to the error stream.
  * The health checks never saw the services as up: Windows PowerShell returns the health answer as bytes, and
    `localhost` may go to IPv6 first. The scripts now ask for JSON, read the bytes as text and use `127.0.0.1`.
  * Windows PowerShell 5.1's progress bar made every web request very slow; it is turned off in the scripts.
* **Docker**: the UI container did not start. nginx rejected its configuration because a regular expression with
  `{8}` must be quoted. And the image build failed whenever the one download of Maven itself failed; it now tries
  four times.
* **After a restart**, the gateway could not reach a service for up to 30 seconds after it was up (the UI showed
  errors meanwhile): the registry answered from a copy it refreshes every 30 s. It now answers from the live
  registry; measured, a new service is visible after 0.02 s.
* **Intel Macs**: Homebrew no longer has ready-built packages for them, so `brew install` of Git, Node.js and
  PostgreSQL compiles for up to an hour. The setup guide gives other ways for Intel Macs (Apple's command line
  tools, nvm, Postgres.app), and the scripts find Postgres.app.
* `scripts/serve-ui.mjs` crashed when a request arrived while the UI was being rebuilt; it now answers 503
  ("reload in a moment") and keeps running.
* The bash scripts fall back to a plain `sort` where `sort -V` is missing (older macOS).

### UI and setup

* **Overview**:
  * a hero with rolling verbs and the four engines exchanging data around the gem;
  * KPI tiles with a health bar, sparkline, trend and success rate;
  * a "Live now" card for the running migration;
  * a first-run checklist and an activity timeline.
* **Sign-in page**: data beams, counters, a light running around the card, a slight 3D tilt.
* **Every page**: a glass header with the page's icon, sections and table rows that arrive one after another,
  rippling empty states, a new 404 page.
* Cards glow around the mouse pointer, the top bar turns to frosted glass on scroll, and a loading splash shows in
  the saved theme. With the system's reduced-motion setting, the animations are off.
* The rows chart no longer dips below zero between days, and its last date labels no longer overlap.
* [docs/SETUP.md](docs/SETUP.md) (and its PDF): the exact commands to install the tools on Windows (winget),
  macOS (Homebrew) and Linux (apt, nvm), the same commands side by side, and troubleshooting for each system.

## 1.0.0 (December 2026)

The first complete version: phases 0 to 8 in [docs/PHASES.md](docs/PHASES.md). It was not tagged; it is commit
`930aad4`.

* Schema sync and data migration between Oracle, SQL Server, PostgreSQL and Db2, in any direction:
  * type mapping with custom rules;
  * DDL generation and apply with confirmation;
  * parallel Spring Batch copies with stop / resume;
  * row-count validation;
  * 23 data transforms with a preview on real rows.
* Encrypted connection profiles, a metadata explorer, users, roles and permissions, an audit trail, service
  health.
* Six Spring Boot services behind a gateway with Eureka; H2 or PostgreSQL for DataMine's own data.
* The Angular 22 UI:
  * dark and light themes, five accents and a command palette;
  * an overview dashboard and every screen above;
  * a demo mode that runs in the browser.
* Run scripts for Linux, macOS and Windows, Docker Compose for the platform and for sample databases of all four
  engines, end-to-end tests, and a setup guide.

# End-to-end tests

Checks that run against a running DataMine, from the outside, the way a user works with it. Unit and integration
tests of the code are in the backend modules (`backend/mvnw verify`) and next to the UI's code (`npm test` in
`frontend`, see [frontend/README.md](../frontend/README.md#tests)).

| Script | What it checks | Needs |
|---|---|---|
| `smoke.mjs` | The UI answers, sign-in works through the UI's `/api`, all six services are UP. `--expect-data` also requires saved connections and migrations (after a restart) | Node.js 22+ only |
| `sessions.mjs` | Sign-in sessions, with users of its own in seven parts that run at the same time: the session cookie (HttpOnly, SameSite=Strict, `/api/auth` only, never readable by a script), renewing a token with it (a new cookie each time; the one before still works for 30 seconds, then using it ends the session as stolen), the list of sessions and ending one, then signing out everywhere else, everywhere, and at the end. A disabled user and an administrator's "sign out everywhere" end sessions in use, and a new role makes the token from before too old: the gateway must refuse those tokens within its check interval (30 seconds), and after the new role the session goes on, renewed with the new permission. Then the audit trail. About a minute | Node.js 22+ only |
| `passwords.mjs` | Passwords and sign-in protection, with users of its own. A user an administrator created must choose a password first: until then the API refuses everything but that (403, saying why); the built-in password, the same one and a wrong current password are refused; afterwards everything works, the given password does not, and the user's other sessions have ended. The last five passwords are refused, the sixth back is allowed. Wrong passwords: three are free, then even the right one waits at that address (429 with Retry-After) for 1, 2, then 4 seconds, while the same user signs in from another address at once; the Users page counts the address, the audit trail has each failure with how many came in a row, and an administrator's new password ends the waits. The gateway: a script hammering the sign-in gets 429 after about 20 attempts, another address does not, and an address the client writes itself is not believed through the UI's proxy. The addresses are made up and sent to the gateway directly (`DATAMINE_GATEWAY`). About 15 seconds | Node.js 22+ only |
| `headers.mjs` | Security headers and HTTPS as a browser meets them. The UI's pages and files: a Content-Security-Policy that lets only DataMine's own files run (no inline script, no eval, no other site's code) and lets no page frame DataMine, with nosniff, Referrer-Policy, Permissions-Policy and Cross-Origin-Opener-Policy, and a page with no inline script for the policy to refuse. The API's answers, through the UI and from the gateway: `default-src 'none'`, never stored. The session cookie: HttpOnly, SameSite=Strict, `/api/auth` only, Secure over HTTPS and only then. With an `https://` address: TLS 1.2 or later with a trusted certificate, plain HTTP to the same port redirected to the same page, Strict-Transport-Security at a name and not at `localhost`. A few seconds | Node.js 22+ only |
| `retention.mjs` | The clean-ups of old records through the gateway: each service's rules, their settings (`DATAMINE_KEEP_…`) and the nightly time, then a clean-up now that runs each rule without an error (on PostgreSQL in Docker) and is the service's last. Nothing in a test installation is old enough to go. A few seconds | Node.js 22+ only |
| `observability.mjs` | Metrics, references and traces: each service's `/actuator/prometheus` only with the metrics token (`DATAMINE_METRICS_AT`, by default the six on this computer), the trace id in each answer and error and a `traceparent` continued, then a migration made to fail whose run keeps the trace id of its start. `--logs <folder>` or `--logs docker`: migration-service's lines with that id (JSON with `DATAMINE_LOG_FORMAT=json`); `--stack` (`compose.observability.yml`): every service read by Prometheus, the alert `DataMineMigrationFailed`, the run's trace in Jaeger down to the failed connection, Grafana's dashboard and data sources, and the trace found through Grafana. Seconds; up to 2 minutes more with `--stack` | Node.js 22+ only; the PostgreSQL sample; `DATAMINE_METRICS_TOKEN` as DataMine has it |
| `backup.mjs` | A backup and its restore, in two halves around them (they differ by platform): `mark <name>` makes a role, a connection with a password, a type mapping rule and a webhook that is switched off (to the first host of `DATAMINE_WEBHOOK_ALLOWED_HOSTS`); `check <before> <after>`, after the restore, finds the first set back in all four databases and the second gone, every saved password and webhook readable with the restored keys, and removes them | Node.js 22+ only; DataMine started with `DATAMINE_WEBHOOK_ALLOWED_HOSTS` for the webhook |
| `cross-engine.mjs` | Every direction between the running sample databases (PostgreSQL, Oracle, SQL Server, Db2, same engine included): schema sync `shop` → `warehouse`, a full data copy, a data compare after it (every copied row against its source, value by value: it must find them equal, else the first differences are printed), row counts, accents and Japanese text intact. Prints a grid. | Node.js 22+ only (no `npm ci`) |
| `incremental.mjs` | Keeping a target in sync, through every running sample engine X: PostgreSQL → X → PostgreSQL with "insert or update" and incremental copies by a change time. Between two runs the source gains 2,000 rows and 1,000 rows change; the second run of each leg must insert exactly the new rows, update the changed ones, and bring every change back to PostgreSQL. Then long text (CLOB, `NVARCHAR(MAX)`) of 12,000 and 20,000 characters inserted, updated in place and read back | Node.js 22+ only; the PostgreSQL sample always (it holds the feed) |
| `schedules.mjs` | Migrations that start by themselves. The rule checks (the next five times in a zone, a cron rule, the last day of the month, five refused rules), a viewer may not schedule, then two schedules due at the same minute: the administrator's (a daily time in Asia/Kolkata) must start the copy as the administrator and show in the run history as started by its schedule; an operator's, whose user is disabled before it comes due, must not start, show "did not start" and be switched off with the reason. Then a run by hand (run 2) and the audit trail of the tokens DataMine asked for. Takes one to two minutes | Node.js 22+ only; the PostgreSQL sample |
| `notifications.mjs` | The bell and webhooks, with a receiver in the test standing in for Slack and a JSON tool. An operator may not manage webhooks; five addresses are refused (a cloud metadata address, a private network, the IPv6 loopback, `ftp://`, a password in the address); the secret is shown once and the address never again; the test button's message is signed (the test checks the signature) and a new secret replaces the old one. A viewer watches a migration whose run then fails: both webhooks get `run.failed`, the starter and the watcher find it in the bell, an operator does not, and only its owner may read or delete a message. Then a resend that the receiver first answers with 503: tried again 15 seconds later, same event id, delivered at the second attempt. About 30 seconds | Node.js 22+ only; the PostgreSQL sample; DataMine started with `DATAMINE_WEBHOOK_ALLOWED_HOSTS=127.0.0.1` (see below) |
| `queries.mjs` | The read-only SQL workspace on every running sample engine: a count, a row limit of 250 on 100,000 rows, column kinds, the schema a query runs in (unqualified names find `shop`'s tables), the read-only transaction (PostgreSQL), a database error, four refused statements (a `DELETE`, two statements, `SELECT … INTO`, a string never closed), a query of minutes stopped after 2.5 seconds, and the history with every outcome. Then saved queries (shared, a duplicate name refused, made private, deleted), an operator who may not run queries, data engineers who may, and the audit trail | Node.js 22+ only |
| `ui-e2e.mjs` | The UI in headless Chrome against the real backend, 91 checks: sign-in, a connection with test-before-save, the explorer, the SQL workspace (the explorer's table run there, a grouped query whose counts must add up, a refused `DELETE`, history, a saved query), schema sync plan and apply, a migration with transforms and its preview, watching it and the bell, a data compare (equal after the copy; then a price changed, an order line deleted and a product added on the target directly, which the next compare must list with their keys and values), the migration's report and its CSV download, the command palette's search and recent items, keyboard shortcuts, the migrations filtered by connection and two drafts deleted together, users, roles, a webhook added (a private address refused first) and deleted, audit, system health and the encryption keys (passwords and webhooks on one current key, none unreadable), sign-in sessions (a reload keeps you signed in, no script can read the sign-in, the profile lists this browser and the test's API client, signing out everywhere else and then signing out), a new user who must first choose a password of their own (the one an administrator gave refused as the new one), and what a viewer may not see (including the compared keys and values and the SQL workspace) | `npm ci`, Chrome, the sample PostgreSQL |
| `screenshots.mjs` | A tour of every screen in demo mode, saving pictures and any browser errors | `npm ci`, Chrome, demo mode (`cd frontend && npm run start:mock`) |

## Run

```bash
scripts/start.sh                         # DataMine (Windows: .\scripts\start.ps1)
scripts/sample-pg.sh start               # or: docker compose -f compose.samples.yml up -d

node tests/smoke.mjs                     # quick: UI, sign-in, six services UP
node tests/sessions.mjs                  # sign-in sessions: renewing, ending, the gateway noticing (a minute)
node tests/passwords.mjs                 # passwords someone else chose, the last five, waits and limits
node tests/headers.mjs                   # security headers (and HTTPS: DATAMINE_URL=https://..., below)
node tests/cross-engine.mjs              # every sample that answers; others are skipped
node tests/cross-engine.mjs --engines postgresql,sqlserver
node tests/cross-engine.mjs --require    # a sample that does not answer is a failure (as in CI)
node tests/incremental.mjs               # incremental copies through every sample that answers
node tests/incremental.mjs --engines oracle
node tests/schedules.mjs                 # a schedule starts a migration by itself (one to two minutes)
node tests/notifications.mjs             # the bell and webhooks (DataMine started with the setting below)
node tests/queries.mjs                   # the SQL workspace on every sample that answers (read-only)
node tests/retention.mjs                 # the clean-ups: rules, settings, a clean-up now
DATAMINE_METRICS_TOKEN=… node tests/observability.mjs --logs .runtime/logs   # metrics, trace ids, logs
DATAMINE_METRICS_TOKEN=… node tests/observability.mjs --logs docker --stack  # and Prometheus, Jaeger, Grafana

node tests/backup.mjs mark before        # a backup and its restore, around them:
scripts/backup.sh                        #   (Windows: .\scripts\backup.ps1)
node tests/backup.mjs mark after
scripts/stop.sh && scripts/restore.sh latest && scripts/start.sh
node tests/backup.mjs check before after

cd tests && npm ci                       # once, for the browser tests
npm run ui                               # pictures in tests/output/ui
npm run shots -- light                   # demo mode tour; pictures in tests/output/screenshots-light
```

Each run of `cross-engine.mjs` replaces the tables in the `warehouse` schemas through DataMine, in three steps:
schema sync of the tables (drop-and-create with confirmation), a copy that empties each target first, then the
foreign keys, once the data is consistent. `incremental.mjs` builds its feed with DataMine itself
(`public.feed_orders` in the PostgreSQL sample, from `shop.orders`), empties `warehouse.orders_sync` and
`warehouse.customers_sync` in each engine and `public.orders_back` and `public.customers_back` in PostgreSQL with
a copy of no rows, then runs the legs. `schedules.mjs` copies
`shop.customers` and `shop.products` into `warehouse.customers_sched` and `warehouse.products_sched` of the
PostgreSQL sample, and removes its schedules and users at the end. `notifications.mjs` defines a copy of
`shop.products` into `warehouse.products_notify` on a connection of its own, and removes its webhooks, users,
migration and connection at the end. `queries.mjs` only reads (every query is rolled back) and removes its saved
query and user at the end. `sessions.mjs` removes its users and role at the end, `passwords.mjs` its users. `ui-e2e.mjs` empties
the PostgreSQL `warehouse` schema itself before it starts and uses new names every run, so all of them can run
again and again. Migrations they create stay in the list, which makes the dashboard more interesting.

## Settings

| Variable | Default | Meaning |
|---|---|---|
| `DATAMINE_URL` | `http://localhost:4200` | The UI; the API is reached at `<url>/api`. `https://...` with HTTPS on (every test, `ui-e2e.mjs` included) |
| `NODE_EXTRA_CA_CERTS` | none | Over HTTPS with the certificate DataMine made: its authority, `ca.crt` (`.runtime/data/tls/ca.crt`; Docker: `docker compose cp api-gateway:/app/tls/ca.crt .`). Node.js reads it at start |
| `DATAMINE_API` | `<DATAMINE_URL>/api` | The API, when it is reached elsewhere, such as the gateway at `http://localhost:8080/api` |
| `DATAMINE_USER`, `DATAMINE_ADMIN_PASSWORD` | `admin`, `Admin@123` | An administrator. With the built-in `Admin@123` the tests stop at once, since it must be replaced first: sign in and choose a password, then set it here (or start DataMine with `DATAMINE_ADMIN_PASSWORD` set, as CI does) |
| `DATAMINE_GATEWAY` | `http://localhost:8080` | The gateway itself, for `passwords.mjs`, which sends it made-up client addresses |
| `DATAMINE_SIGN_IN_LIMIT`, `DATAMINE_PROXY_HOPS` | 20, 1 | As DataMine was started with them, for `passwords.mjs` (0 skips the checks that need them) |
| `SMOKE_WAIT_SECONDS` | 60 | How long `smoke.mjs` waits for all six services to show UP after a start |
| `DATAMINE_SAMPLE_PASSWORD` | `DataMine2026` | Password of the sample databases |
| `SAMPLE_HOST` | `localhost` | Host of every sample as DataMine's services reach it. With DataMine in Docker: `host.docker.internal` |
| `SAMPLE_PG_HOST`, `SAMPLE_PG_PORT`, `SAMPLE_PG_DB` | `SAMPLE_HOST`, 55432, `sample` | The PostgreSQL sample, as the services reach it |
| `SAMPLE_PG_LOCAL_HOST`, `SAMPLE_PG_LOCAL_PORT` | `localhost`, `SAMPLE_PG_PORT` | The same database as this test process reaches it (`ui-e2e.mjs` checks results directly) |
| `SAMPLE_ORACLE_HOST`, `SAMPLE_ORACLE_PORT`, `SAMPLE_ORACLE_SERVICE` | `SAMPLE_HOST`, 1521, `FREEPDB1` | The Oracle sample |
| `SAMPLE_SQLSERVER_HOST`, `SAMPLE_SQLSERVER_PORT` | `SAMPLE_HOST`, 1433 | The SQL Server sample |
| `SAMPLE_DB2_HOST`, `SAMPLE_DB2_PORT` | `SAMPLE_HOST`, 50000 | The Db2 sample |
| `RECEIVER_HOST` | `127.0.0.1` | Where DataMine's services reach the webhook receiver of `notifications.mjs`, which runs in the test. With DataMine in Docker: `host.docker.internal` |
| `RECEIVER_LISTEN`, `RECEIVER_PORT` | `127.0.0.1` (every interface when `RECEIVER_HOST` is not this machine), a free port | Where the receiver listens |
| `CHROME_PATH` | found automatically | Chrome or Chromium for the browser tests |
| `DATAMINE_TEST_OUTPUT` | `tests/output` | Where pictures go |

`cross-engine.mjs` and `incremental.mjs` create (or update) one saved connection per sample, named `Sample PostgreSQL`,
`Sample Oracle`, `Sample SQL Server` and `Sample Db2`, which you can then use in the UI.

Webhooks may only reach public addresses, and the receiver of `notifications.mjs` runs on this machine. Start
DataMine with it allowed: `DATAMINE_WEBHOOK_ALLOWED_HOSTS=127.0.0.1 scripts/start.sh` (Windows:
`$env:DATAMINE_WEBHOOK_ALLOWED_HOSTS='127.0.0.1'` before `.\scripts\start.ps1`), or with Docker
`DATAMINE_WEBHOOK_ALLOWED_HOSTS=host.docker.internal docker compose up -d` and then
`RECEIVER_HOST=host.docker.internal node tests/notifications.mjs`. Without it the test stops at the first webhook
and says so.

## In CI

The same scripts run on GitHub for every push (see `.github/workflows`):

| Workflow | When | What |
|---|---|---|
| CI | every push and pull request | Backend tests with live PostgreSQL; UI builds; on Linux the scripts, `smoke.mjs`, `sessions.mjs`, `passwords.mjs`, `cross-engine.mjs`, `incremental.mjs`, `schedules.mjs`, `notifications.mjs`, `queries.mjs`, `retention.mjs`, `observability.mjs` (JSON logs), `headers.mjs` and `ui-e2e.mjs`, then `serve-ui.mjs` over HTTPS with a certificate of its own (`headers.mjs`, `smoke.mjs`), then `backup.mjs` around `backup.sh`, `restore.sh` and a restart; the same tests against the Docker platform with `compose.observability.yml` (`observability.mjs --stack`: Prometheus, Jaeger, Grafana), then a backup by the backup service, every volume deleted, the backup restored and DataMine started again with HTTPS at the UI and between the services (`backup.mjs`, `smoke.mjs --expect-data`), `headers.mjs` over HTTPS, and a recording of all the traffic while `sessions.mjs`, `passwords.mjs`, `cross-engine.mjs` and `observability.mjs --stack` run, which must hold no password, token, session cookie, internal key or metrics token (`.github/scripts/wire.sh`; the same recording over plain HTTP must hold them); the PowerShell scripts on Windows (5.1 and 7) with `smoke.mjs`, and `backup.mjs` around `backup.ps1`, `restore.ps1` and a restart |
| Engines | nightly, on demand, when the engine changes | The four sample databases in Docker, `cross-engine.mjs --require` (all 16 directions) and `incremental.mjs --require` (a round trip through each engine) |
| macOS | nightly, on demand, when the scripts change | The shell scripts on an Intel Mac (Apple silicon on demand: Run workflow → "Also on Apple silicon") with the sample PostgreSQL from Postgres.app, `smoke.mjs`, `cross-engine.mjs`, `queries.mjs`, `retention.mjs`, and `backup.mjs` around `backup.sh`, `restore.sh` and a restart |

When a step fails, its last output lines become an annotation on the run (`.github/scripts/noted.sh`); the tests
also annotate their own failures, and `cross-engine.mjs` writes its grid to the run's summary.

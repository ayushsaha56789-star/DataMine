# End-to-end tests

Checks that run against a running DataMine, from the outside, the way a user works with it. Unit and integration
tests of the code are in the backend modules (`backend/mvnw verify`).

| Script | What it checks | Needs |
|---|---|---|
| `smoke.mjs` | The UI answers, sign-in works through the UI's `/api`, all six services are UP. `--expect-data` also requires saved connections and migrations (after a restart) | Node.js 22+ only |
| `cross-engine.mjs` | Every direction between the running sample databases (PostgreSQL, Oracle, SQL Server, Db2, same engine included): schema sync `shop` → `warehouse`, a full data copy, row counts, accents and Japanese text intact. Prints a grid. | Node.js 22+ only (no `npm ci`) |
| `ui-e2e.mjs` | The UI in headless Chrome against the real backend, about 40 checks: sign-in, a connection with test-before-save, the explorer, schema sync plan and apply, a migration with transforms and its preview, users, roles, audit, system health, and what a viewer may not see | `npm ci`, Chrome, the sample PostgreSQL |
| `screenshots.mjs` | A tour of every screen in demo mode, saving pictures and any browser errors | `npm ci`, Chrome, demo mode (`cd frontend && npm run start:mock`) |

## Run

```bash
scripts/start.sh                         # DataMine (Windows: .\scripts\start.ps1)
scripts/sample-pg.sh start               # or: docker compose -f compose.samples.yml up -d

node tests/smoke.mjs                     # quick: UI, sign-in, six services UP
node tests/cross-engine.mjs              # every sample that answers; others are skipped
node tests/cross-engine.mjs --engines postgresql,sqlserver
node tests/cross-engine.mjs --require    # a sample that does not answer is a failure (as in CI)

cd tests && npm ci                       # once, for the browser tests
npm run ui                               # pictures in tests/output/ui
npm run shots -- light                   # demo mode tour; pictures in tests/output/screenshots-light
```

Each run of `cross-engine.mjs` replaces the tables in the `warehouse` schemas through DataMine, in three steps:
schema sync of the tables (drop-and-create with confirmation), a copy that empties each target first, then the
foreign keys, once the data is consistent. `ui-e2e.mjs` empties the PostgreSQL `warehouse`
schema itself before it starts and uses new names every run, so both can run again and again. Migrations they
create stay in the list, which makes the dashboard more interesting.

## Settings

| Variable | Default | Meaning |
|---|---|---|
| `DATAMINE_URL` | `http://localhost:4200` | The UI; the API is reached at `<url>/api` |
| `DATAMINE_USER`, `DATAMINE_ADMIN_PASSWORD` | `admin`, `Admin@123` | An administrator |
| `SMOKE_WAIT_SECONDS` | 60 | How long `smoke.mjs` waits for all six services to show UP after a start |
| `DATAMINE_SAMPLE_PASSWORD` | `DataMine2026` | Password of the sample databases |
| `SAMPLE_HOST` | `localhost` | Host of every sample as DataMine's services reach it. With DataMine in Docker: `host.docker.internal` |
| `SAMPLE_PG_HOST`, `SAMPLE_PG_PORT`, `SAMPLE_PG_DB` | `SAMPLE_HOST`, 55432, `sample` | The PostgreSQL sample, as the services reach it |
| `SAMPLE_PG_LOCAL_HOST`, `SAMPLE_PG_LOCAL_PORT` | `localhost`, `SAMPLE_PG_PORT` | The same database as this test process reaches it (`ui-e2e.mjs` checks results directly) |
| `SAMPLE_ORACLE_HOST`, `SAMPLE_ORACLE_PORT`, `SAMPLE_ORACLE_SERVICE` | `SAMPLE_HOST`, 1521, `FREEPDB1` | The Oracle sample |
| `SAMPLE_SQLSERVER_HOST`, `SAMPLE_SQLSERVER_PORT` | `SAMPLE_HOST`, 1433 | The SQL Server sample |
| `SAMPLE_DB2_HOST`, `SAMPLE_DB2_PORT` | `SAMPLE_HOST`, 50000 | The Db2 sample |
| `CHROME_PATH` | found automatically | Chrome or Chromium for the browser tests |
| `DATAMINE_TEST_OUTPUT` | `tests/output` | Where pictures go |

`cross-engine.mjs` creates (or updates) one saved connection per sample, named `Sample PostgreSQL`,
`Sample Oracle`, `Sample SQL Server` and `Sample Db2`, which you can then use in the UI.

## In CI

The same scripts run on GitHub for every push (see `.github/workflows`):

| Workflow | When | What |
|---|---|---|
| CI | every push and pull request | Backend tests with live PostgreSQL; UI builds; on Linux the scripts, `smoke.mjs`, `cross-engine.mjs` and `ui-e2e.mjs`; the same tests against the Docker platform, plus a restart that keeps the data; the PowerShell scripts on Windows (5.1 and 7) with `smoke.mjs` |
| Engines | nightly, on demand, when the engine changes | The four sample databases in Docker and `cross-engine.mjs --require`: all 16 directions |
| macOS | nightly, on demand, when the scripts change | The shell scripts on an Intel Mac (Apple silicon on demand: Run workflow → "Also on Apple silicon") with the sample PostgreSQL from Postgres.app, `smoke.mjs` and `cross-engine.mjs` |

When a step fails, its last output lines become an annotation on the run (`.github/scripts/noted.sh`); the tests
also annotate their own failures, and `cross-engine.mjs` writes its grid to the run's summary.

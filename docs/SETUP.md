# Setting up DataMine

Three ways to run it. Pick one:

| Way | Good for | You need |
|---|---|---|
| [A. Demo mode](#a-demo-mode) | Looking around in 2 minutes; everything is fake and stays in the browser | Node.js 24 |
| [B. On your machine with the scripts](#b-on-your-machine-with-the-scripts) | Development and real use on one computer | Java 21, Node.js 24 |
| [C. Docker Compose](#c-docker-compose) | A shared server, or no Java/Node on the machine | Docker with Compose v2 |

Then add [sample databases](#sample-databases) to migrate between, [try it](#try-it-in-five-minutes), and
[run the tests](#tests).

```bash
git clone https://github.com/ayushsaha56789-star/DataMine.git
cd DataMine
scripts/check.sh            # Windows: .\scripts\check.ps1   (what is installed, free ports, disk, memory)
```

## A. Demo mode

```bash
cd frontend
npm ci
npm run start:mock          # http://localhost:4200, sign in as admin / Admin@123
```

The UI runs against a fake backend inside the browser: sample Oracle, SQL Server, PostgreSQL and Db2 databases,
a migration that runs live for a few minutes, and every admin screen. Other users show how roles change the app:
`maya` (data engineer), `omar` (operator), `lena` (viewer), password `Demo@1234`. Nothing is sent anywhere;
closing the tab forgets the changes.

## B. On your machine with the scripts

Needs **Java 21** (any distribution, e.g. [Adoptium](https://adoptium.net)) and **Node.js 24 LTS** (or 22.22+).
Maven is not needed (the wrapper downloads it), and nothing else is: DataMine keeps its own data in embedded H2
files.

| Linux / macOS | Windows (PowerShell) | What it does |
|---|---|---|
| `scripts/start.sh` | `.\scripts\start.ps1` | Builds what is missing (first time: a few minutes), starts the six services and the UI in the background, waits until they answer |
| `scripts/status.sh` | `.\scripts\status.ps1` | Each component: port, process, health |
| `scripts/stop.sh` | `.\scripts\stop.ps1` | Stops what start started; the data stays |
| `scripts/build.sh` | `.\scripts\build.ps1` | Builds again (`--backend`, `--ui`, `--tests` / `-Backend`, `-Ui`, `-Tests`) |
| `scripts/check.sh` | `.\scripts\check.ps1` | Checks the machine |
| `scripts/sample-pg.sh` | (use Docker) | A sample PostgreSQL without Docker, see [below](#sample-databases) |

Open **http://localhost:4200** and sign in as **admin / Admin@123** (change the password on the Profile page).

Options of `start`: `--no-ui` (backend only), `--dev-ui` (UI with live reload, for UI work), `--build` (build
again first). On Windows: `-NoUi`, `-DevUi`, `-Build`. If Windows refuses to run scripts:
`powershell -ExecutionPolicy Bypass -File .\scripts\start.ps1`.

What runs where:

| Component | Address |
|---|---|
| UI (with `/api` forwarded to the gateway) | http://localhost:4200 |
| API gateway | http://localhost:8080 |
| Eureka dashboard (registered services) | http://localhost:8761 |
| Swagger UI per service | http://localhost:8081/swagger-ui.html (auth), 8082 (connections), 8083 (schema), 8084 (migrations) |

Files: logs in `.runtime/logs`, process ids in `.runtime/pids`, DataMine's data (H2) in `.runtime/data`. Delete
`.runtime/data` (while stopped) to start from scratch. `DATAMINE_RUNTIME_DIR` moves the whole folder.

**Settings.** Copy [.env.example](../.env.example) to `.env` and fill in what you need; the scripts and Docker
Compose both read it. On your own machine nothing is required. Anywhere else set the three secrets
(`DATAMINE_JWT_SECRET`, `DATAMINE_INTERNAL_KEY`, `DATAMINE_ENCRYPTION_KEY`). All settings:
[README](../README.md#settings).

**DataMine's own data on PostgreSQL** instead of H2 (for a shared setup): create four databases
(`datamine_auth`, `datamine_connections`, `datamine_schema`, `datamine_migrations`), then start with

```bash
export SPRING_PROFILES_ACTIVE=postgres DATAMINE_DB_USER=datamine DATAMINE_DB_PASSWORD=...
export DATAMINE_AUTH_DB_URL=jdbc:postgresql://dbhost:5432/datamine_auth          # and the other three:
export DATAMINE_CONNECTION_DB_URL=... DATAMINE_SCHEMA_DB_URL=... DATAMINE_MIGRATION_DB_URL=...
scripts/start.sh
```

**By hand**, without the scripts: `cd backend && ./mvnw -DskipTests package`, then
`java -jar <module>/target/<module>-1.0.0-SNAPSHOT.jar` for discovery-server first, then auth-service,
connection-service, schema-service, migration-service and api-gateway; and `cd frontend && npm start` for the UI
(development server with live reload, forwards `/api` to the gateway).

## C. Docker Compose

```bash
cp .env.example .env               # optional on your own machine; set real secrets on a server
docker compose up -d --build       # first time: builds six service images and the UI (about 5 minutes)
docker compose ps                  # wait until everything is "healthy"
```

Open **http://localhost:4200**, sign in as **admin / Admin@123**.

[compose.yml](../compose.yml) runs the six services, the UI (nginx, which also forwards `/api` to the gateway) and
a PostgreSQL for DataMine's own data (volume `platform-data`). Published ports: 4200 (UI), 8080 (gateway), 8761
(Eureka); change them in `.env`.

| Task | Command |
|---|---|
| Logs of one service | `docker compose logs -f migration-service` |
| Update after `git pull` | `docker compose up -d --build` |
| Stop (keep data) / start again | `docker compose down` / `docker compose up -d` |
| Delete everything, data included | `docker compose down -v` |

**Reaching your databases from the containers.** Inside a container `localhost` is the container itself. For a
database on the same machine use the host `host.docker.internal` (it works on Linux too: compose.yml maps it).
Databases elsewhere are reached by their usual name or address.

**Linux:** if `docker` says "permission denied", add yourself to the docker group once:
`sudo usermod -aG docker $USER`, then sign out and in again.

## Sample databases

The same shop (4 tables, 142,300 rows) in PostgreSQL, Oracle, SQL Server and Db2, plus an empty `warehouse`
schema in each as a target. Details, logins and what each table shows: [samples/README.md](../samples/README.md).

```bash
docker compose -f compose.samples.yml up -d postgres oracle      # any of: postgres oracle sqlserver db2
scripts/sample-pg.sh start                                       # or PostgreSQL without Docker (Linux/macOS)
```

| Engine | Host | Port | Database | User / password |
|---|---|---|---|---|
| PostgreSQL | `localhost` | 55432 | `sample` | `datamine` / `DataMine2026` |
| Oracle | `localhost` | 1521 | `FREEPDB1` | `datamine` / `DataMine2026` |
| SQL Server | `localhost` | 1433 | `sample` | `datamine` / `DataMine2026` |
| Db2 | `localhost` | 50000 | `SAMPLE` | `db2inst1` / `DataMine2026` |

With DataMine in Docker, use `host.docker.internal` instead of `localhost`. Db2 needs 5 to 10 minutes on its
first start and about 4 GB of memory.

## Try it in five minutes

1. **Connections → New connection**: PostgreSQL, `localhost`, port `55432`, database `sample`, user `datamine`,
   password `DataMine2026`. Press **Test**, then **Save**.
2. **Explorer**: pick the connection, schema `shop`, table `customers`: columns, keys, the first rows, a row count.
3. **Schema sync**: source `shop`, target `warehouse` (same connection, or another engine), all tables,
   **Compare & plan**: the type mapping, warnings and the DDL. **Apply**.
4. **Migrations → New migration**: same source and target, all tables. On `customers` press **Customize**: add
   *Trim spaces* and *lower case* to `email`, *Mask characters* to `phone`, then **Run preview** to see before and
   after on real rows. Create and start: live progress, log, row-count check per table.
5. **Admin**: create a user with the VIEWER role, sign in as them and see what they cannot do; the audit trail
   shows everything you did.

## Tests

| What | How |
|---|---|
| Backend unit and integration tests (about 100) | `cd backend && ./mvnw verify` (or `scripts/build.sh --tests`) |
| Backend tests against a real PostgreSQL too | set `DATAMINE_IT_PG_HOST`, `DATAMINE_IT_PG_PORT`, `DATAMINE_IT_PG_DB`, `DATAMINE_IT_PG_USER`, `DATAMINE_IT_PG_PASSWORD` (e.g. the sample: `localhost`, `55432`, `sample`, `datamine`, `DataMine2026`), then `./mvnw verify` |
| Every engine pair through the API | `node tests/cross-engine.mjs` (DataMine and the samples running) |
| The UI in a real browser | `cd tests && npm ci && npm run ui` |
| Screenshot tour (demo mode) | `cd tests && npm run shots` |
| Formatting | `cd backend && ./mvnw spotless:check`, `cd frontend && npm run format:check` |

More in [tests/README.md](../tests/README.md).

## Troubleshooting

| Problem | What to do |
|---|---|
| `start` says a port is in use | Another program (or an old DataMine) holds it: `scripts/status.sh` shows which; stop it, or change the UI port with `DATAMINE_UI_PORT` |
| "Java 21 or later is needed" | Install a JDK 21 and make sure `java -version` shows it (set `JAVA_HOME` / PATH) |
| "this Node.js cannot build the UI" | Install Node.js 24 LTS. An older Node can still serve a UI that was built elsewhere |
| A page says a service is "not running or not registered yet" (503) | Right after a start the services register with Eureka for up to a minute; `start` waits for this. Later: `scripts/status.sh`, then the service's log in `.runtime/logs` |
| Sign-in fails with "does not accept requests from ..." (403) | You opened the UI from an address the gateway does not know, through the development server (`npm start`). Use `scripts/start.sh` (no such limit), or add the address to `DATAMINE_CORS_ORIGINS` |
| "Enter the password again" on a saved connection | `DATAMINE_ENCRYPTION_KEY` changed since it was saved: edit the connection and type the password |
| Docker: "permission denied ... docker.sock" (Linux) | `sudo usermod -aG docker $USER`, then sign out and in |
| Docker: a sample database stays "starting" | Oracle and SQL Server need 1 to 3 minutes, Db2 5 to 10 (`docker compose -f compose.samples.yml logs -f db2`). SQL Server needs 2 GB of memory for itself |
| Little disk space | A first build needs about 1.5 GB: Maven's files (`~/.m2`, move with `MAVEN_ARGS=-Dmaven.repo.local=/elsewhere`), `frontend/node_modules`, the jars. `DATAMINE_RUNTIME_DIR` moves logs and data |
| Little memory | The six services need about 2 GB together (heaps are capped in the scripts); add `DATAMINE_JAVA_OPTS` to change them |
| Start over completely | `scripts/stop.sh`, delete `.runtime/`, `scripts/start.sh` (Docker: `docker compose down -v`) |

# DataMine

**Move data between worlds.** DataMine is a web platform for moving schemas and data between
**Oracle, SQL Server, PostgreSQL and IBM Db2**, in any direction:

* **Connections**: store database credentials (encrypted), test them, browse schemas, tables and data.
* **Schema sync**: compare a source schema with a target and generate compatible DDL (types, keys,
  indexes, foreign keys, identity columns, defaults), then apply it.
* **Data migration**: Spring Batch jobs that copy tables in parallel chunks, with live progress,
  stop/restart, row-count validation and **optional data transforms** (rename/drop/retype columns,
  trim, case, replace, mask, hash, value maps, date formats, computed columns, row filters).
* **Admin**: users, roles, a permission matrix, an audit trail and microservice health.
* **UI**: Angular 22 with dark/light themes, five accent colours, glass design and floating animations, plus a
  demo mode that runs entirely in the browser.

> Status: built in phases. See [docs/PHASES.md](docs/PHASES.md) for what is done and what is next.

## Documentation

| Document | What's in it |
|---|---|
| [docs/PLAN.md](docs/PLAN.md) · [PDF](docs/PLAN.pdf) | Project plan: scope, architecture, flows, phases, decisions |
| [docs/PHASES.md](docs/PHASES.md) | Delivery phases and their status |
| [docs/API.md](docs/API.md) | REST API contract between the UI and the services |
| [docs/TECH-STACK.md](docs/TECH-STACK.md) · [PDF](docs/TECH-STACK.pdf) | Every framework and library with its version |

## Repository layout

```
DataMine/
├── backend/                     Maven multi-module project (Java 21, Spring Boot 4.2)
│   ├── datamine-dialect/        Framework-free engine: dialects, metadata, type mapping, DDL, transforms
│   ├── datamine-common/         Shared security, errors, token relay, audit client
│   ├── discovery-server/        Eureka registry                 :8761
│   ├── api-gateway/             Spring Cloud Gateway             :8080
│   ├── auth-service/            Users, roles, permissions, JWT   :8081
│   ├── connection-service/      Connection profiles & explorer   :8082
│   ├── schema-service/          Schema compare & DDL             :8083
│   └── migration-service/       Spring Batch migrations          :8084
├── frontend/                    Angular 22 app                   :4200
├── docs/                        Plan, API contract, tech stack (Markdown + PDF)
└── scripts/docs/md2pdf.py       Regenerates the PDFs: python3 scripts/docs/md2pdf.py docs/PLAN.md docs/PLAN.pdf
```

Each service follows the same package layout:
`config` (Spring configuration), `web` (REST controllers), `service` (business logic),
`domain` (JPA entities), `repository` (Spring Data), `dto` (request/response records), `client` (calls to other services).

## Prerequisites

* Java 21 (`java -version`)
* Node.js 24 LTS (or 22.22+) for the frontend
* Nothing else: Maven comes with the wrapper (`backend/mvnw`), and the platform database is embedded (H2) by default.

## Build the backend

```bash
cd backend
./mvnw clean verify        # compile + tests (Windows: mvnw.cmd clean verify)
./mvnw spotless:apply      # format Java code
```

## Run the backend

Build once, then start each service in its own terminal from the `backend` folder, in this order:

```bash
cd backend
./mvnw -DskipTests package

java -jar discovery-server/target/discovery-server-1.0.0-SNAPSHOT.jar       # 1. registry     http://localhost:8761
java -jar auth-service/target/auth-service-1.0.0-SNAPSHOT.jar               # 2. auth         http://localhost:8081
java -jar connection-service/target/connection-service-1.0.0-SNAPSHOT.jar   # 3. connections  http://localhost:8082
java -jar schema-service/target/schema-service-1.0.0-SNAPSHOT.jar           # 4. schema sync  http://localhost:8083
java -jar migration-service/target/migration-service-1.0.0-SNAPSHOT.jar     # 5. migrations   http://localhost:8084
java -jar api-gateway/target/api-gateway-1.0.0-SNAPSHOT.jar                 # 6. gateway      http://localhost:8080
```

Then sign in through the gateway (give the services about 30 seconds to register first) and save a connection:

```bash
TOKEN=$(curl -s -X POST http://localhost:8080/api/auth/login \
     -H 'Content-Type: application/json' -d '{"username":"admin","password":"Admin@123"}' \
     | python3 -c 'import sys, json; print(json.load(sys.stdin)["accessToken"])')

curl -s -X POST http://localhost:8080/api/connections -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -d '{"name":"My PostgreSQL","type":"POSTGRESQL","host":"localhost",
     "port":5432,"database":"postgres","username":"postgres","password":"secret"}'
# then: POST /api/connections/{id}/test, GET /api/connections/{id}/schemas, .../tables?schema=public, ...

# with two saved connections, plan a schema sync and apply it (see docs/API.md, "Schema sync"):
curl -s -X POST http://localhost:8080/api/schema/plan -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -d '{"sourceConnectionId":"<id>","sourceSchema":"public",
     "targetConnectionId":"<id>","targetSchema":"copy"}'

# copy the data (all tables of the schema; see docs/API.md, "Data migration", for transforms and options):
curl -s -X POST http://localhost:8080/api/migrations -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -d '{"name":"First copy","sourceConnectionId":"<id>","sourceSchema":"public",
     "targetConnectionId":"<id>","targetSchema":"copy","startNow":true}'
# then: GET /api/migrations/{id} (progress), GET /api/migrations/{id}/logs, POST .../stop, POST .../restart
```

* Eureka dashboard: http://localhost:8761
* Swagger UI (try every endpoint in the browser; click "Authorize" and paste the token):
  auth http://localhost:8081/swagger-ui.html, connections http://localhost:8082/swagger-ui.html,
  schema sync http://localhost:8083/swagger-ui.html, migrations http://localhost:8084/swagger-ui.html
* Data is kept in `backend/.runtime/data` (H2 files, ignored by git). Delete that folder to start fresh.
* The first start creates the `admin` user with the password `Admin@123`; change it after signing in.

Settings (environment variables, all optional on your own machine):

| Variable | Used by | Default |
|---|---|---|
| `DATAMINE_JWT_SECRET` | all services and the gateway (same value everywhere, 32+ characters) | development value, logged as a warning |
| `DATAMINE_INTERNAL_KEY` | all services (service-to-service calls) | development value, logged as a warning |
| `DATAMINE_ENCRYPTION_KEY` | connection-service: encrypts saved database passwords. A base64 32-byte key (`openssl rand -base64 32`) or a passphrase of 16+ characters. If it changes, saved passwords must be entered again. | development value, logged as a warning |
| `DATAMINE_CONNECTION_TEST_TIMEOUT` / `DATAMINE_CONNECTION_QUERY_TIMEOUT` | connection-service | `10s` / `60s` |
| `DATAMINE_SCHEMA_CONNECT_TIMEOUT` / `DATAMINE_SCHEMA_STATEMENT_TIMEOUT` | schema-service: opening a database / one DDL statement | `10s` / `5m` |
| `DATAMINE_CONNECTION_SERVICE_URL` | schema and migration service: fixed address of connection-service instead of Eureka | empty (Eureka) |
| `DATAMINE_SCHEMA_SERVICE_URL` | migration-service: fixed address of schema-service (custom type rules) | empty (Eureka) |
| `DATAMINE_MIGRATION_MAX_JOBS` | migration-service: migrations running at the same time (others wait as QUEUED) | `4` |
| `DATAMINE_MIGRATION_CONNECT_TIMEOUT` / `DATAMINE_MIGRATION_QUERY_TIMEOUT` | migration-service: opening a database / row counts and finishing statements | `15s` / `30m` |
| `DATAMINE_MIGRATION_DB_POOL` | migration-service: connections to its own database (parallel tables each use one) | `40` |
| `DATAMINE_ADMIN_PASSWORD` | auth-service, first start only | `Admin@123` |
| `DATAMINE_TOKEN_TTL` | auth-service | `8h` |
| `DATAMINE_DATA_DIR` | services using the H2 database | `./.runtime/data` |
| `SPRING_PROFILES_ACTIVE=postgres` with `DATAMINE_AUTH_DB_URL` / `DATAMINE_CONNECTION_DB_URL` / `DATAMINE_SCHEMA_DB_URL` / `DATAMINE_MIGRATION_DB_URL`, `DATAMINE_DB_USER`, `DATAMINE_DB_PASSWORD` | auth / connection / schema / migration service on PostgreSQL | off (H2) |
| `EUREKA_URL` / `DATAMINE_HOST` | all services | `http://localhost:8761/eureka/` / `localhost` |
| `DATAMINE_CORS_ORIGINS` | gateway | `http://localhost:4200,http://127.0.0.1:4200` |

Set real values for the three secrets anywhere other than your own machine.
One-command start scripts (Linux/macOS and Windows), Docker Compose and sample databases arrive in Phase 7.

## Run the UI

```bash
cd frontend
npm ci              # once
npm start           # http://localhost:4200 (forwards /api to the gateway on :8080); sign in as admin / Admin@123
```

No backend at hand? `npm run start:mock` runs the whole app on fake data inside the browser (demo mode),
with sample Oracle, SQL Server, PostgreSQL and Db2 databases, a live migration and every admin screen.
More in [frontend/README.md](frontend/README.md): screens, permissions, code layout.

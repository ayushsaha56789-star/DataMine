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
* **UI**: Angular 22 with dark/light themes and animations.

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

Run scripts for the whole platform, Docker Compose and sample databases arrive in Phase 7.

# DataMine — Technology stack

Versions are the exact ones the build resolves (backend) or pins (frontend). They were the latest stable
releases when the project started (December 2026).

## Runtime & build

| Technology | Version | Used for |
|---|---|---|
| Java (OpenJDK, LTS) | 21 | Backend language and runtime |
| Apache Maven | 3.9.16 (via Maven Wrapper 3.3.4, no install needed) | Backend build |
| Node.js (LTS) | 24.x (≥ 22.22 also works) | Frontend tooling |
| npm | 11.x | Frontend packages |

## Backend frameworks

| Technology | Version | Used for |
|---|---|---|
| Spring Boot | 4.2.0 | Every microservice |
| Spring Framework | 7.1.0 | Core, Web MVC, transactions, `RestClient`, `CronExpression` (schedules) |
| Spring Cloud | 2026.0.0 | Microservice infrastructure |
| ├ Spring Cloud Netflix Eureka | 5.1.0 | Service discovery (`discovery-server`) |
| ├ Spring Cloud Gateway (WebFlux) | 5.1.0 | Single entry point, routing (`api-gateway`) |
| └ Spring Cloud LoadBalancer | 5.1.0 | Client-side load balancing between services |
| Spring Security | 7.2.0 | JWT resource servers, method-level permission checks |
| Spring Security OAuth2 JOSE (Nimbus) | 7.2.0 | Signing and validating JWTs (HS256) |
| Spring Batch | 6.1.0 | Data migration jobs (chunked read → transform → write, restart, skip) |
| Spring Data JPA / Hibernate ORM | 7.4.15.Final | Persistence of the platform's own data; checks the tables against the code at start (`ddl-auto: validate`) |
| Flyway (`flyway-core`, `flyway-database-postgresql`) | 12.11.0 | Creates and upgrades each service's tables from numbered scripts, for H2 and PostgreSQL, at start; databases of 1.0 and 1.1 are taken over in place |
| Jackson | 3.1.8 | JSON |
| HikariCP | 7.1.0 | Connection pools (platform DB and source/target databases) |
| springdoc-openapi | 3.2.1 | OpenAPI docs + Swagger UI per service |
| Caffeine | 3.3.1 | Cache behind Spring Cloud LoadBalancer (service instance lists), the gateway's answers about sign-in sessions (30 seconds), and the gateway's request limits (token buckets per address and per user) |
| Micrometer / Spring Boot Actuator | 1.18.0 / 4.2.0 | Health and metrics endpoints |
| Micrometer Prometheus registry (Prometheus Java client) | 1.18.0 (1.10.0) | `/actuator/prometheus` on every service, behind the metrics token; DataMine's own counters and gauges |
| Micrometer Tracing with the OpenTelemetry bridge, OpenTelemetry SDK (`spring-boot-starter-opentelemetry`) | 1.8.0, 1.68.0 | One trace from the gateway through the services into a migration's job and its database calls (W3C `traceparent`), sent over OTLP/HTTP with the JDK's HTTP client (`opentelemetry-exporter-sender-jdk`); the trace id in logs, answers and runs |
| Spring Boot structured logging | 4.2.0 | JSON log lines (`DATAMINE_LOG_FORMAT`: Elastic Common Schema, Logstash, GELF) with the trace id |
| JDK dynamic proxies (`java.lang.reflect.Proxy`) | 21 | An observation of each call to the databases DataMine migrates and queries (`DbCalls`): its kind, engine, errors, and for migrations its statement |
| Embedded Tomcat | 11.0.27 | Servlet container (MVC services) |
| JDK `java.net.http` and `javax.crypto` | 21 | Webhook delivery (HTTP/1.1, timeouts, no redirects); AES-256-GCM for saved passwords and webhook secrets, each value marked with the id of its key so keys can be rotated; HMAC-SHA256 webhook signatures and session cookies (a session id and generation, signed: nothing secret is stored) |
| JDK `java.nio` file locks and `SecureRandom` | 21 | The key file: random secrets made at the first start, written once by whichever service gets the lock, readable by its owner only (POSIX) |
| JDK `java.security` (EC keys, `Signature`, `CertificateFactory`) and Spring Boot SSL bundles | 21 / 4.2.0 | The installation's own certificate authority and certificates (ECDSA P-256, SHA-256), written as DER by `datamine-keys` (the JDK reads certificates but has no public API to make one) and read by every service from PEM files: Tomcat and Netty serve HTTPS with them, and the service clients (JDK `HttpClient`, Reactor Netty) trust that authority only |
| JDK `java.util.zip` (gzip) and Jackson | 21 / 3 | The archive of the clean-ups: what they remove, as gzip files of JSON lines, one record a line |
| JDK XML (DOM, `javax.xml.parsers`) | 21 | Data compare of XML values by content, parsed securely (no DTDs, no external entities, secure processing) |
| JDBC (each engine's driver) | 21 | SQL workspace: a statement check with each engine's rules (`ReadOnlySql`, in-house), then a read-only transaction that is always rolled back, `setQueryTimeout`, `setMaxRows` and `Statement.cancel` to stop |
| Reactor Netty | 2026.0.0 train (Netty 4.2.20) | Gateway runtime |

## Databases

| Database | Driver (version) | Role |
|---|---|---|
| Oracle Database 12.2+ | `com.oracle.database.jdbc:ojdbc11` 23.26.4.0.0 | Source / target |
| Microsoft SQL Server 2016+ / Azure SQL | `com.microsoft.sqlserver:mssql-jdbc` 13.6.2.jre11 | Source / target |
| PostgreSQL 12+ | `org.postgresql:postgresql` 42.7.14 | Source / target, and the platform DB in production |
| IBM Db2 LUW 11.1+ | `com.ibm.db2:jcc` 12.1.5.0 | Source / target |
| H2 | 2.5.252 | Zero-setup platform DB for local development; its `SCRIPT` export makes the scripts' backups while DataMine runs |

## Frontend

| Technology | Version | Used for |
|---|---|---|
| Angular (standalone components, signals, zoneless) | 22.3.3 (`@angular/build` and CLI 22.3.1) | Single-page app |
| TypeScript | 6.0.3 (Angular 22.3 requires 6.0.x) | Language |
| RxJS | 7.8.2 | HTTP streams, polling |
| tslib | 2.9.1 | TypeScript runtime helpers |
| Material Symbols (self-hosted) | 0.50.0 | Icons |
| Fontsource Space Grotesk / Inter (variable) | 5.3.1 / 5.3.1 | Typography |
| Prettier | 3.10.2 | Frontend code formatting |

Charts, animations and the design system are written in-house (SVG + CSS), so no heavy UI kit is needed. The SQL
workspace's editor is in-house too: a `<textarea>` over a highlighted copy of its text, with completion, so no
editor library is needed and the browser's own undo, selection and accessibility stay. The migration report is a
page styled for print (`@media print`): the browser's own "Save as PDF" makes the PDF, so no PDF library is needed
either. Keyboard shortcuts and the command palette's search use only Angular and RxJS. Sign-in needs no library
either: the token stays in a signal, the browser keeps the HttpOnly session cookie, an app initializer gets a token
with it at start, and a `BroadcastChannel` signs out the other tabs.
Exact versions are pinned in `frontend/package.json` and `package-lock.json`. Demo mode (`npm run start:mock`)
uses an in-browser fake backend that is swapped in at build time and never ships in the production bundle; its
SQL workspace answers with a small SQL engine written for the demo (one table per query, each engine's dialect and
error messages). The UI's unit and component tests use that fake backend too, as their test double, so they need
no mock library: Vitest's own `vi.spyOn` replaces an answer where a test needs one the demo never gives.

## Setup, Docker & sample databases

| Technology | Version | Used for |
|---|---|---|
| Bash scripts | bash 3.2+ (Linux, macOS) | `scripts/start.sh`, `stop`, `status`, `build`, `check`, `sample-pg.sh` |
| PowerShell scripts | Windows PowerShell 5.1 and PowerShell 7 | The same scripts for Windows (`scripts/*.ps1`) |
| Node.js script, no dependencies | Node.js 16+ | `scripts/serve-ui.mjs`: serves the built UI and forwards `/api` to the gateway |
| Docker Compose | v2 (Compose specification) | `compose.yml` (the platform), `compose.observability.yml` (Prometheus, Grafana, Jaeger), `compose.samples.yml` (sample databases) |
| `eclipse-temurin` image | 21-jdk / 21-jre | Builds the backend; runs each service (non-root, healthcheck built in) |
| `node` image | 24-alpine | Builds the UI |
| `nginxinc/nginx-unprivileged` image | stable-alpine | Serves the UI as a non-root user, forwards `/api`; HTTPS (TLS 1.2 and 1.3, HTTP/2, plain HTTP redirected) with `DATAMINE_TLS=on`, and the security headers (Content-Security-Policy and others) |
| `postgres` image | 17-alpine | DataMine's own database in Docker; the PostgreSQL sample; the backup service (`pg_dump`, `pg_restore`, `docker/backup/backup.sh`) |
| `prom/prometheus` image | v3.17.0 | `compose.observability.yml`: reads the services' metrics with the token (over HTTPS with `DATAMINE_INTERNAL_TLS`), DataMine's alert rules |
| `grafana/grafana` image | 13.3.3 | `compose.observability.yml`: the DataMine dashboard, Prometheus and Jaeger data sources, provisioned from files |
| `jaegertracing/jaeger` image | 2.23.0 | `compose.observability.yml`: receives the traces (OTLP), keeps them in memory, finds one by its trace id |
| `gvenzl/oracle-free` image | 23-slim (Oracle Database 23ai Free) | Oracle sample |
| `mcr.microsoft.com/mssql/server` image | 2022-latest (Developer edition) | SQL Server sample |
| `icr.io/db2_community/db2` image | 11.5.9.0 (Db2 Community Edition) | Db2 sample |

## Quality & tooling

| Technology | Version | Used for |
|---|---|---|
| JUnit Jupiter | 6.1.3 | Unit and integration tests |
| AssertJ | 3.27.7 | Test assertions |
| Mockito | 5.24.0 | Mocks in service tests |
| Vitest | 5.1.2 | The UI's unit and component tests, through Angular's unit-test builder (`@angular/build:unit-test`, `npm test` in `frontend`) |
| jsdom | 31.3.0 | A DOM in Node for those tests, in place of a browser: nothing to install, and they take seconds |
| Spotless + Palantir Java Format | 3.12.0 + 2.103.0 | Java formatting (`./mvnw spotless:apply`) |
| Puppeteer Core | 24.43.1 | Drives Chrome for the UI end-to-end test and the screenshot tour (`tests/`) |
| node-postgres (`pg`) | 8.16.3 | The UI test resets and checks the sample PostgreSQL directly |
| EditorConfig | — | Shared editor settings for all file types |
| Git + GitHub | — | Version control, one commit per phase |
| GitHub Actions | `checkout` 7, `setup-java` 6, `setup-node` 7, `upload-artifact` 7 | Checks on every push (`.github/workflows/`): backend, UI, the scripts on Linux, Windows (PowerShell 5.1 and 7) and macOS, the platform in Docker, and nightly all four engines in 16 directions |
| GitHub-hosted runners | `ubuntu-latest`, `windows-latest`, `macos-26-intel`, `macos-latest` (Apple silicon, on demand) | Where those checks run |

## Architecture at a glance

| Service | Port | Responsibility |
|---|---|---|
| `discovery-server` | 8761 | Eureka registry |
| `api-gateway` | 8080 | Routes `/api/**`, validates JWTs and checks their sign-in session, limits sign-ins per address and requests per user, decides the client address, CORS, aggregated health |
| `auth-service` | 8081 | Login, sessions (15-minute tokens, an HttpOnly cookie that renews them), passwords to choose and the last five, sign-in that slows down after wrong passwords, users, roles, permissions, audit trail, one-minute tokens for scheduled runs |
| `connection-service` | 8082 | Encrypted connection profiles, test, metadata explorer |
| `schema-service` | 8083 | Type mapping, schema compare, DDL generation & apply |
| `migration-service` | 8084 | Spring Batch migrations with data transforms, schedules and run history, notifications and webhooks, data compare |
| `frontend` | 4200 | Angular UI, served by `scripts/serve-ui.mjs` or nginx in Docker (both forward `/api` to the gateway, send the security headers and serve HTTPS with `DATAMINE_TLS=on`); `npm start` for UI work |

Shared modules: `datamine-dialect` (framework-free engine: dialects, metadata, type mapping, DDL, value
conversion, transforms), `datamine-keys` (where each secret comes from: a setting, an environment variable, a
`_FILE`, or the key file it makes; refuses development and short values before a service starts; and the
installation's certificate authority and certificates, made the same way, with the SSL bundle a service serves and
calls the others with when TLS is on; used by every service and the gateway) and `datamine-common` (security, including refusing a sign-in that must choose a
password first, errors with `Retry-After`, token relay, audit client, the AES-GCM cipher for secrets with key ids,
older keys and re-encryption).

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
| Spring Framework | 7.1.0 | Core, Web MVC, transactions, `RestClient` |
| Spring Cloud | 2026.0.0 | Microservice infrastructure |
| ├ Spring Cloud Netflix Eureka | 5.1.0 | Service discovery (`discovery-server`) |
| ├ Spring Cloud Gateway (WebFlux) | 5.1.0 | Single entry point, routing (`api-gateway`) |
| └ Spring Cloud LoadBalancer | 5.1.0 | Client-side load balancing between services |
| Spring Security | 7.2.0 | JWT resource servers, method-level permission checks |
| Spring Security OAuth2 JOSE (Nimbus) | 7.2.0 | Signing and validating JWTs (HS256) |
| Spring Batch | 6.1.0 | Data migration jobs (chunked read → transform → write, restart, skip) |
| Spring Data JPA / Hibernate ORM | 7.4.15.Final | Persistence of the platform's own data |
| Jackson | 3.1.8 | JSON |
| HikariCP | 7.1.0 | Connection pools (platform DB and source/target databases) |
| springdoc-openapi | 3.2.1 | OpenAPI docs + Swagger UI per service |
| Caffeine | 3.3.1 | Cache behind Spring Cloud LoadBalancer (service instance lists) |
| Micrometer / Spring Boot Actuator | 1.18.0 / 4.2.0 | Health and metrics endpoints |
| Embedded Tomcat | 11.0.27 | Servlet container (MVC services) |
| Reactor Netty | 2026.0.0 train (Netty 4.2.20) | Gateway runtime |

## Databases

| Database | Driver (version) | Role |
|---|---|---|
| Oracle Database 12.2+ | `com.oracle.database.jdbc:ojdbc11` 23.26.4.0.0 | Source / target |
| Microsoft SQL Server 2016+ / Azure SQL | `com.microsoft.sqlserver:mssql-jdbc` 13.6.2.jre11 | Source / target |
| PostgreSQL 12+ | `org.postgresql:postgresql` 42.7.14 | Source / target, and the platform DB in production |
| IBM Db2 LUW 11.1+ | `com.ibm.db2:jcc` 12.1.5.0 | Source / target |
| H2 | 2.5.252 | Zero-setup platform DB for local development |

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

Charts, animations and the design system are written in-house (SVG + CSS), so no heavy UI kit is needed.
Exact versions are pinned in `frontend/package.json` and `package-lock.json`. Demo mode (`npm run start:mock`)
uses an in-browser fake backend that is swapped in at build time and never ships in the production bundle.

## Quality & tooling

| Technology | Version | Used for |
|---|---|---|
| JUnit Jupiter | 6.1.3 | Unit and integration tests |
| AssertJ | 3.27.7 | Test assertions |
| Mockito | 5.24.0 | Mocks in service tests |
| Spotless + Palantir Java Format | 3.12.0 + 2.103.0 | Java formatting (`./mvnw spotless:apply`) |
| EditorConfig | — | Shared editor settings for all file types |
| Git + GitHub | — | Version control, one commit per phase |

## Architecture at a glance

| Service | Port | Responsibility |
|---|---|---|
| `discovery-server` | 8761 | Eureka registry |
| `api-gateway` | 8080 | Routes `/api/**`, validates JWTs, CORS, aggregated health |
| `auth-service` | 8081 | Login, users, roles, permissions, audit trail |
| `connection-service` | 8082 | Encrypted connection profiles, test, metadata explorer |
| `schema-service` | 8083 | Type mapping, schema compare, DDL generation & apply |
| `migration-service` | 8084 | Spring Batch migrations with data transforms |
| `frontend` | 4200 | Angular UI (dev server proxies `/api` to the gateway) |

Shared modules: `datamine-dialect` (framework-free engine: dialects, metadata, type mapping, DDL, value
conversion, transforms) and `datamine-common` (security, errors, token relay, audit client).

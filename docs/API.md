# DataMine REST API contract

All browser traffic goes through the **API gateway** (`http://localhost:8080`; in Docker published on this
computer only). The UI's address serves the API too, at `/api/**`: nginx in Docker, `scripts/serve-ui.mjs` with
the scripts, the Angular dev server in development. With HTTPS on (`DATAMINE_TLS=on`) that address is
`https://`; with `DATAMINE_INTERNAL_TLS=on` (Docker) the gateway itself answers HTTPS only, with a certificate of
the installation's own authority ([SETUP.md](SETUP.md#encryption-in-transit)). Every endpoint except signing in, renewing and signing out
(`POST /api/auth/login`, `/refresh`, `/logout`) needs `Authorization: Bearer <jwt>`; on those three a token is not
looked at, so an expired one sent along does no harm.

Conventions

* JSON everywhere, timestamps are ISO-8601 instants (`"2026-12-10T14:03:11.120Z"`).
* <a id="errors"></a>Errors are RFC 7807 problem details:
  `{ "type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Human readable message", "instance": "/api/...", "errors": { "field": "message" }, "traceId": "4bf92f3577b34da6a3ce929d0e0e4736" }`
  (`errors` only on validation failures). 401 = not signed in, token expired, or its session ended (renew it, below);
  403 = missing permission, or a password to choose first (below).
* Every answer carries the trace id of its request in `X-Trace-Id` (1.2), errors in `traceId` as well: the reference
  the UI shows with an error, to find the request in the logs and the traces
  ([SETUP.md](SETUP.md#observability)). A request with a W3C `traceparent` header is continued in that trace. An
  unexpected error (500) says only that it happened, and gives the trace id as its reference.
* `429` = too many requests or sign-in attempts: wait the seconds in the `Retry-After` header (also
  `retryAfterSeconds` in the body), then send it again. Nothing was done.
  The gateway answers 503 with a readable `detail` (e.g. "connection-service is not running ...") when the service
  behind a path is not running, and 404 for paths no service owns.
* Paged lists take `?page=0&size=20` and return
  `{ "content": [...], "page": 0, "size": 20, "totalElements": 57, "totalPages": 3 }`.
* `DatabaseType` is one of `ORACLE | SQLSERVER | POSTGRESQL | DB2`.
* Every answer is data a browser must not run, show in a frame or keep: `Content-Security-Policy: default-src
  'none'; frame-ancestors 'none'`, `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`,
  `Cache-Control: no-store`, `Referrer-Policy: no-referrer`, `Cross-Origin-Resource-Policy: same-origin` (1.2).
  Over HTTPS at a name other than `localhost`, the UI's address adds `Strict-Transport-Security: max-age=31536000`.

## Permissions

| Code | Group | Meaning |
|---|---|---|
| `DASHBOARD_VIEW` | Dashboard | See the dashboard |
| `CONNECTION_READ` | Connections | List / view connection profiles |
| `CONNECTION_WRITE` | Connections | Create, edit, delete, test connection profiles |
| `CONNECTION_USE` | Connections | Browse metadata/data, use a connection in sync & migrations |
| `QUERY_RUN` | Connections | Run read-only SQL on a connection in the SQL workspace (with `CONNECTION_USE`) |
| `SCHEMA_READ` | Schema | View type mappings, generate sync plans, view history |
| `SCHEMA_SYNC` | Schema | Apply DDL to a target, manage custom type-mapping rules |
| `MIGRATION_READ` | Migrations | View migration jobs, progress and logs |
| `MIGRATION_RUN` | Migrations | Create, start, stop, restart, delete migration jobs |
| `USER_MANAGE` | Administration | Manage users |
| `ROLE_MANAGE` | Administration | Manage roles and their permissions |
| `AUDIT_READ` | Administration | Read the audit trail |
| `SYSTEM_MONITOR` | Administration | See microservice health |
| `INTEGRATION_MANAGE` | Administration | Create, edit, test and delete webhooks, and read their delivery log |

Seeded roles: `ADMIN` (all, system role), `DATA_ENGINEER`, `OPERATOR`, `VIEWER`. A permission added by a new
version can be given to a system role once, when auth-service starts (`QUERY_RUN` for `DATA_ENGINEER` in 1.1); if an
administrator removes it afterwards, it stays removed.
Seeded user: `admin`, with the password `DATAMINE_ADMIN_PASSWORD` gave on the first start, or else the built-in
`Admin@123`, which must be replaced at the first sign-in (below).

---

## Auth — `auth-service`

### `POST /api/auth/login`
Request `{ "username": "admin", "password": "Admin@123" }`
Response
```json
{ "accessToken": "eyJ...", "tokenType": "Bearer", "expiresIn": 900, "user": UserProfile }
```
plus the session cookie (below):
`Set-Cookie: datamine_session=...; Path=/api/auth; Max-Age=28800; HttpOnly; SameSite=Strict` (and `Secure` over
HTTPS).
`UserProfile`
```json
{ "id": 1, "username": "admin", "fullName": "Platform Admin", "email": "admin@datamine.local",
  "roles": ["ADMIN"], "permissions": ["DASHBOARD_VIEW", "..."],
  "theme": "dark", "accent": "violet", "lastLoginAt": "...", "createdAt": "...", "mustChangePassword": false }
```
`theme` is `dark | light | system`; `accent` is a free string key chosen by the UI (e.g. `violet`, `lime`, `sunset`, `ocean`).
Both are `null` until the user picks one. `mustChangePassword`: the user must choose a password of their own first
(below).

Sign-in rules
* The username is case-insensitive (stored in lower case).
* Wrong username or password → `401` with `detail` "Invalid username or password" (the same answer for both).
* Wrong passwords slow sign-in down for that user name **from that address only** (1.2; no account is locked any
  more). The first 3 in a row are free; then the next attempt waits 1 second, the one after 2, then 4, 8 and so
  on, up to 15 minutes (`DATAMINE_SIGN_IN_FREE_TRIES`, `DATAMINE_SIGN_IN_WAIT_MAX`). An attempt before the wait is
  over is refused without looking at the password: `429` "Too many wrong passwords. Wait N seconds before trying
  again." with `Retry-After`. The right password ends the waits at that address, an administrator's new password
  ends them at every address, and a day without a wrong one forgets them. From other addresses the user signs in
  as usual, so nobody can lock someone else out. Names no account has are slowed down the same way.
* The gateway also limits sign-in attempts per address: [Limits](#limits-at-the-gateway-12).
* A disabled account → `401` "This account is disabled. Ask an administrator to enable it." (only after a correct password).
* Every attempt is written to the audit trail (`action` `LOGIN`, `outcome` `SUCCESS | FAILURE`), except those
  refused while waiting. A failure after the first says how many came in a row from that address and how long the
  next one waits: "Wrong password; 5 in a row from this address; the next attempt waits 4 seconds".

### Passwords someone else chose (1.2)

When an administrator creates a user or sets their password, and when someone signs in with the built-in password
`Admin@123`, the user must choose a password of their own before anything else. The sign-in answers as usual, with
`"mustChangePassword": true` in the profile and the claim `chpw` in the token, but the token works only for
`GET /api/auth/me`, `POST /api/auth/change-password` and `POST /api/auth/logout` (renewing works too). Everything
else answers `403`: "Choose a new password first: until then, your sign-in works only for changing the password."
After the change, renew the token: the next one has no `chpw`.

### Limits at the gateway (1.2)

* `POST /api/auth/login`: 20 attempts a minute per client address (`DATAMINE_SIGN_IN_LIMIT`), whatever the answer.
  Above that: `429` "Too many sign-in attempts from your address. Wait N seconds before trying again."
* Every other request under `/api/`: 1200 a minute per signed-in user, or per address before signing in
  (`DATAMINE_REQUEST_LIMIT`). Above that: `429` "Too many requests. Wait N seconds before trying again."
* That many may come at once, then one more as each share of the minute passes. `0` turns a limit off. Preflight
  requests (`OPTIONS`) are not counted. Each gateway counts its own, in memory.
* The client address is the one the proxy in front of the gateway reports in `X-Forwarded-For` (the UI's nginx, or
  `scripts/serve-ui.mjs`), believed only from this machine and private networks; `DATAMINE_PROXY_HOPS` says how
  many proxies add to it (1; 2 with a load balancer in front, 0 with none). The services get that address too, for
  the audit trail, the sessions list and the waits above.

### Sessions and tokens (1.2)

Signing in starts a **session**. The access token is an HS256 JWT valid for **15 minutes** (`expiresIn`, seconds;
`DATAMINE_TOKEN_TTL`). Claims: `sub` (username), `uid`, `name`, `roles`, `perms`, `sid` (the session) and `ver` (the
user's token version); every service checks the signature, issuer and expiry itself.

The session cookie `datamine_session` gets the next token. It is HttpOnly (no script can read it), `SameSite=Strict`,
sent to `/api/auth/...` only, and `Secure` when the request came over HTTPS (`DATAMINE_COOKIE_SECURE`: `auto`,
`always`, `never`). Its value is a refresh token that names the session and its generation, signed with a key derived
from the JWT secret; nothing secret is stored. A session ends 8 hours after its last renewal
(`DATAMINE_SESSION_IDLE`) and 24 hours after signing in (`DATAMINE_SESSION_MAX`), whichever comes first; a token never
outlives its session.

The gateway lets a token through only while its session is on and the token's `ver` is its user's current one. It
asks auth-service about each session at most every 30 seconds (`datamine.gateway.session-check`), so a session that
ends, and a token made too old, stop working within half a minute. When auth-service cannot answer, the gateway
trusts no token: `503`.

A user's token version goes up, so their tokens must be renewed, when their roles change, when a role they have
gets other permissions or another name, when they change their password, when an administrator resets it, and when
they are disabled. Their sessions end when they sign out, end a session from the sessions list, change their
password (all but the current one), when an administrator resets their password, disables, deletes or signs them out
everywhere, and when a refresh token is used twice (below).

### `POST /api/auth/refresh` → `LoginResponse`
No body; the session cookie is the credential. Answers like `login`, with the profile as it is now (new permissions
show at once) and the next cookie: each renewal replaces the refresh token. The one it replaced, sent again within 30
seconds (two tabs renewing at the same moment, a lost answer), gets the same answer. Sent again later, someone has a
copy of it: the session ends, `SESSION_REUSE` is audited (outcome `FAILURE`), and the answer is `401`. No cookie, an
ended session or a disabled user: `401`, and the cookie is removed.

### `POST /api/auth/logout` → `204`
Ends the session of the cookie (audited as `LOGOUT`) and removes the cookie. Harmless without one.

### `GET /api/auth/sessions` → `SessionDto[]`
The signed-in user's sessions, the most recently used first:
```json
[{ "id": "8d0c...", "current": true, "createdAt": "...", "lastUsedAt": "...", "endsAt": "...",
   "userAgent": "Mozilla/5.0 ...", "address": "10.20.4.17" }]
```
`lastUsedAt` is the last sign-in or renewal; `endsAt` when it ends unless renewed before.
### `DELETE /api/auth/sessions/{id}` → `204`
Ends one of your sessions (`404` for one that is not yours). Audited as `SESSION_END`.
### `DELETE /api/auth/sessions` → `{ "ended": 2 }`
"Sign out everywhere else": every session but the current one. Audited as `SESSIONS_END_OTHERS`.

### `GET /api/auth/me` → `UserProfile`
### `PUT /api/auth/me` → `UserProfile`
Request `{ "fullName": "...", "email": "...", "theme": "light", "accent": "lime" }`
### `POST /api/auth/change-password` → `204`
Request `{ "currentPassword": "...", "newPassword": "..." }`. `400` with the field in `errors`: `currentPassword`
when it is wrong (which counts as a wrong password for the waits above), `newPassword` when it breaks the password
rule, is the current one, is the built-in `Admin@123`, or is one of your last five ("You have used this password
recently. Choose one that is not among your last 5."). Your other sessions end, and the current one must renew its
token.

Password rule (everywhere a password is set): 8 to 128 characters with at least one letter and one number. A
password you choose yourself must also differ from your last five (the current one and the four before it).

## Users — `USER_MANAGE`

* `GET /api/users?search=&page=&size=` → page of `UserDto`
* `GET /api/users/{id}` → `UserDto`
* `POST /api/users` → `201 UserDto` — `{ "username", "fullName", "email", "password", "roleIds": [1,2], "enabled": true }`
* `PUT /api/users/{id}` → `UserDto` — `{ "fullName", "email", "roleIds": [..], "enabled": true }`
* `POST /api/users/{id}/reset-password` → `204` — `{ "newPassword": "..." }` (below)
* `DELETE /api/users/{id}/sessions` → `{ "ended": 2 }` — signs the user out everywhere (`USER_SESSIONS_END`)
* `DELETE /api/users/{id}` → `204` (you cannot delete yourself or the last enabled admin)

Rules: usernames are 3–50 characters (`a-z 0-9 . _ -`, stored in lower case) and unique (`409` when taken).
`email` is optional. `roleIds` may be empty; unknown ids → `400`. You cannot disable yourself. At least one
enabled user must keep the `ADMIN` role, so disabling, demoting or deleting the last one → `409`.
A user you create, and one whose password you set with `reset-password`, must choose a password of their own at
the next sign-in. `reset-password` also ends their sessions and the waits after their wrong passwords (audited as
`USER_PASSWORD_RESET`: "New password set; must choose their own at the next sign-in; signed out of 2 sessions;
sign-in no longer waits at 1 address"). The password you set is not checked against their earlier ones; the one it
replaces joins them.

`UserDto`
```json
{ "id": 2, "username": "maya", "fullName": "Maya R", "email": "maya@corp.io", "enabled": true,
  "mustChangePassword": false, "slowedSignIns": 0,
  "roles": [{ "id": 2, "name": "DATA_ENGINEER", "color": "#22d3ee" }],
  "createdAt": "...", "lastLoginAt": null, "activeSessions": 1 }
```
`mustChangePassword`: they must choose a password of their own at the next sign-in. `slowedSignIns`: at how many
addresses signing in as them waits after wrong passwords (1.1's `locked` is gone). `activeSessions` counts the
sessions that have not ended (browsers where the user is signed in).

## Roles & permissions

* `GET /api/permissions` → `[{ "code": "CONNECTION_READ", "group": "Connections", "label": "View connections", "description": "..." }]` (needs `ROLE_MANAGE` or `USER_MANAGE`)
* `GET /api/roles` → `RoleDto[]` (needs `ROLE_MANAGE` or `USER_MANAGE`)
* `GET /api/roles/{id}` → `RoleDto`
* `POST /api/roles` → `201 RoleDto` — `{ "name": "AUDITOR", "description": "...", "color": "#f472b6", "permissions": ["AUDIT_READ", "DASHBOARD_VIEW"] }` (`ROLE_MANAGE`)
* `PUT /api/roles/{id}` → `RoleDto` — same body (system roles: name is fixed, ADMIN permissions are fixed)
* `DELETE /api/roles/{id}` → `204` (system roles or roles still assigned to users → `409`)

Role names are stored in upper case with `_` for spaces (`"data steward"` → `DATA_STEWARD`), 2–40 characters, unique.
`color` is `#rrggbb`. Unknown permission codes → `400`. The `ADMIN` role always keeps every permission (the list
sent for it is ignored).

`RoleDto`
```json
{ "id": 2, "name": "DATA_ENGINEER", "description": "...", "color": "#22d3ee", "system": true,
  "permissions": ["CONNECTION_READ", "..."], "userCount": 3, "createdAt": "..." }
```

## Audit — `AUDIT_READ`

`GET /api/audit?search=&action=&username=&outcome=&from=&to=&page=&size=` → page of
```json
{ "id": 91, "timestamp": "...", "username": "admin", "service": "migration-service",
  "action": "MIGRATION_START", "target": "Nightly HR copy", "details": "12 tables",
  "outcome": "SUCCESS", "ip": "127.0.0.1" }
```
`from`/`to` are ISO instants. `outcome` is `SUCCESS | FAILURE`.

## Admin stats — `DASHBOARD_VIEW`

`GET /api/admin/stats`
```json
{ "users": 5, "enabledUsers": 4, "roles": 4, "logins24h": 7, "failedLogins24h": 1,
  "recentActivity": [ AuditEventDto, ... ] }
```
`recentActivity` (last 8 events) is empty unless the caller also has `AUDIT_READ`.

---

## Connections — `connection-service`

### `GET /api/connections/types` (any authenticated user)
```json
[{ "type": "ORACLE", "label": "Oracle Database", "defaultPort": 1521,
   "databaseLabel": "Service name / SID", "defaultDatabase": "FREEPDB1",
   "defaultSchemaHint": "Usually the user name in UPPER CASE",
   "urlTemplate": "jdbc:oracle:thin:@//{host}:{port}/{database}" }]
```
| type | defaultPort | databaseLabel | defaultDatabase |
|---|---|---|---|
| ORACLE | 1521 | Service name / SID | FREEPDB1 |
| SQLSERVER | 1433 | Database | master |
| POSTGRESQL | 5432 | Database | postgres |
| DB2 | 50000 | Database | SAMPLE |

### CRUD
* `GET /api/connections?search=&type=&environment=` → `ConnectionDto[]` (`CONNECTION_READ`)
* `GET /api/connections/{id}` → `ConnectionDto` (`CONNECTION_READ`)
* `POST /api/connections` → `201 ConnectionDto` (`CONNECTION_WRITE`)
* `PUT /api/connections/{id}` → `ConnectionDto` (`CONNECTION_WRITE`; blank/absent `password` keeps the stored one)
* `DELETE /api/connections/{id}` → `204` (`CONNECTION_WRITE`)

`ConnectionRequest`
```json
{ "name": "HR prod (Oracle)", "type": "ORACLE", "host": "db.corp.io", "port": 1521,
  "database": "ORCLPDB1", "username": "HR", "password": "secret",
  "defaultSchema": "HR", "environment": "PROD", "ssl": false,
  "oracleConnectMode": "SERVICE_NAME", "jdbcUrlOverride": null,
  "properties": { "oracle.net.CONNECT_TIMEOUT": "5000" },
  "description": "Main HR system", "tags": ["hr", "core"] }
```
`environment` is `DEV | QA | STAGING | PROD`. `oracleConnectMode` is `SERVICE_NAME | SID` (Oracle only).
`jdbcUrlOverride`, when set, replaces the generated URL.

Rules (a broken rule → `400` with one `errors` entry per field):
* `name` 1–100 characters, unique ignoring case (`409` when taken). `type` and `username` are required.
* `host` and `database` are required unless `jdbcUrlOverride` is set. They go into the JDBC URL as they are, so
  only plain names are accepted: host = DNS name, IPv4, `[IPv6]`, or `host\INSTANCE` for SQL Server; database =
  letters, digits and `_ $ # . -`.
* `jdbcUrlOverride` must start with the engine's prefix (`jdbc:oracle:thin:`, `jdbc:sqlserver:`,
  `jdbc:postgresql:`, `jdbc:db2:`) and must not contain credentials.
* Defaults: `port` = the engine's port, `environment` = `DEV`, `oracleConnectMode` = `SERVICE_NAME`.
* `tags`: at most 20, each up to 30 characters, stored in lower case without duplicates.
* `properties` (extra driver properties): at most 50. Refused: `user`/`password` (use the fields) and any name
  containing `factory`, `jndi`, `class`, `callback`, `verifier`, `plugin`, `logger`, `logfile`, `logwriter` or
  `trace`, because such options can load code or write files on the server. The same check runs on custom URLs
  and again every time a connection is opened.
* The password is encrypted with AES-256-GCM (`DATAMINE_ENCRYPTION_KEY`) and never returned. Properties whose name
  contains `password`, `secret`, `passphrase`, `token` or `credential` are encrypted too and returned as
  `********`; sending `********` back keeps the stored value.

`ConnectionDto` = request without `password`, plus
```json
{ "id": "7d6c…uuid", "hasPassword": true, "jdbcUrl": "jdbc:oracle:thin:@//db.corp.io:1521/ORCLPDB1",
  "lastTestStatus": "SUCCESS", "lastTestMessage": "Connected in 182 ms", "lastTestedAt": "...",
  "serverVersion": "Oracle Database 23ai Free 23.0.0.0.0",
  "createdBy": "admin", "createdAt": "...", "updatedBy": "admin", "updatedAt": "..." }
```
`lastTestStatus` is `SUCCESS | FAILED | null` (never tested). Changing anything that decides how the connection
opens (type, host, port, database, user, password, SSL, Oracle mode, URL, properties) clears the last test.
`properties` come back sorted by name, `tags` sorted.

### Testing
* `POST /api/connections/test?connectionId={optionalId}` body `ConnectionRequest` → `TestResult` (`CONNECTION_WRITE`).
  `name` may be empty here. When `connectionId` is given, a blank `password` and `********` property values are
  taken from the saved profile (edit form).
* `POST /api/connections/{id}/test` → `TestResult` (`CONNECTION_USE`), also stores the outcome on the profile.

`TestResult`
```json
{ "success": true, "message": "Connected", "latencyMs": 182,
  "databaseProduct": "PostgreSQL", "databaseVersion": "17.2", "driverVersion": "42.7.14",
  "jdbcUrl": "jdbc:postgresql://localhost:5432/app" }
```
A failed connection is still `200`, with `success: false` and the driver's message (e.g. "Connection to db:5432
refused ..."). Tests time out after `DATAMINE_CONNECTION_TEST_TIMEOUT` (10 s). Every test is in the audit trail.

### Metadata explorer (`CONNECTION_USE`)
* `GET /api/connections/{id}/schemas?includeSystem=false` → `string[]`
* `GET /api/connections/{id}/tables?schema=HR` → `[{ "schema": "HR", "name": "EMPLOYEES", "type": "TABLE", "remarks": null }]` (`type` is `TABLE | VIEW`)
* `GET /api/connections/{id}/tables/detail?schema=HR&table=EMPLOYEES` → `TableDetail`
* `GET /api/connections/{id}/tables/preview?schema=HR&table=EMPLOYEES&limit=50` →
  `{ "columns": ["ID", "NAME"], "rows": [[1, "Ann"], [2, "Bo"]], "truncated": true }` (values are JSON scalars; binary shows as `"<binary 16 bytes>"`)
* `GET /api/connections/{id}/tables/count?schema=HR&table=EMPLOYEES` → `{ "rows": 10734 }`

Explorer behaviour:
* Schema and table names are matched as the database spells them, ignoring case (`hr` finds Oracle's `HR`).
* Preview: `limit` defaults to 50 and is capped at 500. Rows come as the database returns them. Values are JSON
  scalars; numbers JavaScript cannot hold exactly (more than 15 digits, or beyond ±2^53) come as text; text longer
  than 1000 characters is cut with `…`; dates read `2024-01-02 03:04:05.678`.
* Each call opens one short read-only connection; only SQL built by the service (quoted names from the database's
  own metadata) runs. Queries stop after `DATAMINE_CONNECTION_QUERY_TIMEOUT` (60 s).
* Errors: missing `schema`/`table` → `400`; unknown connection, schema or table → `404`; database unreachable or
  failing → `502` with the driver's message; timeout → `504`; stored password unreadable (encryption key changed)
  → `409` asking to enter the password again.

`TableDetail`
```json
{ "schema": "HR", "name": "EMPLOYEES", "type": "TABLE", "remarks": null,
  "columns": [{ "name": "ID", "position": 1, "typeName": "NUMBER", "size": 10, "scale": 0,
                "nullable": false, "defaultValue": null, "autoIncrement": true, "remarks": null,
                "displayType": "NUMBER(10)" }],
  "primaryKey": { "name": "PK_EMP", "columns": ["ID"] },
  "indexes": [{ "name": "IX_EMP_NAME", "unique": false, "columns": ["LAST_NAME", "FIRST_NAME"] }],
  "foreignKeys": [{ "name": "FK_EMP_DEPT", "columns": ["DEPT_ID"], "refSchema": "HR",
                    "refTable": "DEPARTMENTS", "refColumns": ["ID"], "onDelete": "CASCADE" }] }
```
`onDelete` is `NO_ACTION | CASCADE | SET_NULL | RESTRICT | SET_DEFAULT`.

### `GET /api/connections/stats` (`CONNECTION_READ`)
```json
{ "total": 6, "byType": { "ORACLE": 2, "SQLSERVER": 1, "POSTGRESQL": 2, "DB2": 1 },
  "byEnvironment": { "DEV": 3, "PROD": 3 }, "healthy": 4, "failing": 1, "untested": 1 }
```

---

## SQL workspace — `connection-service`, `QUERY_RUN`

Read-only SQL on a saved connection. Every endpoint needs `QUERY_RUN`; running a query also needs `CONNECTION_USE`.

### `POST /api/connections/{id}/query` (`QUERY_RUN` + `CONNECTION_USE`) → `QueryResult`
```json
{ "sql": "SELECT status, COUNT(*) FROM orders GROUP BY status", "schema": "shop", "maxRows": 1000,
  "runId": "q-7f3c1e2b5d1a" }
```
* `schema` (optional): where unqualified names are looked up, matched ignoring case. PostgreSQL runs
  `SET search_path TO "shop", public`, Oracle `ALTER SESSION SET CURRENT_SCHEMA = "SHOP"`, Db2 `SET SCHEMA "SHOP"`;
  SQL Server keeps the login's default schema (qualify names there).
* `maxRows`: from 1, capped at `DATAMINE_SQL_MAX_ROWS` (10,000); 1,000 when left out.
* `runId` (optional, 8 to 64 letters, digits or dashes): chosen by the caller, to stop the query.

```json
{ "columns": [{ "name": "status", "type": "varchar(12)", "kind": "VARCHAR", "numeric": false },
              { "name": "count", "type": "int8", "kind": "BIGINT", "numeric": true }],
  "rows": [["SHIPPED", 13702], ["NEW", 6611]], "rowCount": 2, "truncated": false, "rowLimit": 1000,
  "sizeLimited": false, "durationMs": 41 }
```
* `kind` is the canonical type (as in type mappings); `numeric` tells the UI to align right. `truncated`: there were
  more rows than `rowLimit`. `sizeLimited`: the rows stopped early because the result passed 10 million
  characters. Values are as in the explorer's preview (JSON scalars, large numbers as text, text cut at 1,000
  characters, dates as `2024-01-02 03:04:05.678`).
* **What may run** (checked before the database sees the query, with each engine's rules for strings, quoted names
  and comments; anything that could be read two ways is refused):
  * exactly one statement (a `;` may only end it);
  * it starts with `SELECT` or `WITH`; on PostgreSQL also `EXPLAIN`, `SHOW`, `TABLE` or `VALUES`; on Db2 `VALUES`;
  * none of `INSERT UPDATE DELETE MERGE INTO DROP CREATE ALTER GRANT REVOKE COMMIT ROLLBACK CALL EXEC EXECUTE`
    anywhere (also not `SELECT … INTO` or `FOR UPDATE`), nor `ANALYZE` on PostgreSQL, `TRUNCATE`, `DBCC`,
    `OPENROWSET` and the like on SQL Server, or `NEXT VALUE` (a table or column with such a name works quoted);
  * no function that acts outside the query: `NEXTVAL`, `SETVAL`, and per engine `dblink`, server-file and
    replication functions, `set_config` (PostgreSQL), `UTL_HTTP`, `UTL_FILE`, `DBMS_SQL`, `DBMS_SCHEDULER` and the
    like (Oracle), `HTTPGET` and the like (Db2), also when quoted.
* **How it runs**: a new connection for each query, auto-commit off; on PostgreSQL and Oracle the transaction is
  `READ ONLY`; JDBC escape processing off; `DATAMINE_SQL_TIMEOUT` (60 s); the transaction is always rolled back and
  the connection closed.
* Errors: `400` with the reason for a refused statement ("Only queries that read can run here: start with SELECT
  or WITH (not DELETE)", "Run one statement at a time: a ';' may only end the query", "The query has a string that
  is never closed") or with the database's message; `404` unknown connection or schema; `409` a `runId` already
  in use, or "The query was stopped"; `429` when you have 2 queries running, or the server
  `DATAMINE_SQL_MAX_RUNNING` (8); `502` the database cannot be reached; `504` the time limit.
* Every query, refused and failed ones too, goes into your history and the audit trail (`QUERY_RUN`, target the
  connection's name; details: the schema, the SQL on one line cut to 500 characters, and the rows and time, or
  the outcome and reason).

### `POST /api/queries/running/{runId}/stop` → `204`
Stops one of your queries that is running (the driver's cancel); that query then answers `409` "The query was
stopped". `404` when it is not running (it finished, or it is someone else's).

### History
* `GET /api/queries/history?limit=100` → your queries, newest first:
  `[{ "id": 812, "connectionId": "…", "connectionName": "Sample PostgreSQL", "schema": "shop", "sql": "…",
  "outcome": "SUCCESS", "message": null, "rowCount": 2, "truncated": false, "durationMs": 41,
  "ranAt": "2026-12-18T09:41:07Z" }]`. `outcome` is `SUCCESS | FAILED | REFUSED | STOPPED | TIMEOUT`, with the
  reason in `message`. The newest 100 of each person are kept.
* `DELETE /api/queries/history` → `204`: empties your history.

### Saved queries
* `GET /api/queries/saved` → yours and the shared ones, by name → `SavedQuery[]`
* `POST /api/queries/saved` → `201 SavedQuery`; `PUT /api/queries/saved/{id}` → `SavedQuery`;
  `DELETE /api/queries/saved/{id}` → `204`
* Body: `{ "name": "Orders per status", "description": null, "sql": "…", "connectionId": "…", "schema": "shop",
  "shared": true }`. `SavedQuery` adds `id`, `connectionName` (null once the connection is deleted), `owner`,
  `mine`, `createdAt` and `updatedAt`.
* Names are unique per person, ignoring case (`400` with `errors.name`); at most 200 per person (`409`); an unknown
  `connectionId` → `400`. Only the owner changes or deletes one: someone else's shared query → `403`, someone else's
  private query → `404`. Audited as `SAVED_QUERY_CREATE`, `SAVED_QUERY_UPDATE` and `SAVED_QUERY_DELETE`.

---

## Schema sync — `schema-service`

* `GET /api/schema/dialects` → `[{ "type": "ORACLE", "label": "Oracle Database", "maxIdentifierLength": 128, "identifierCase": "UPPER" }]` (`identifierCase`: `UPPER | LOWER | PRESERVE`)
* `GET /api/schema/type-mappings?source=ORACLE&target=DB2` (`SCHEMA_READ`) →
  `[{ "sourceType": "NUMBER(12,2)", "canonical": "DECIMAL(12,2)", "targetType": "DECIMAL(12,2)", "lossy": false, "note": null, "ruleApplied": false }]`
  — one row per representative native type of the source engine; custom rules are applied (`ruleApplied`).
  Engine names accept aliases (`postgres`, `mssql`); an unknown one → `400` with `errors.source` / `errors.target`.
* Custom type-mapping rules (read `SCHEMA_READ`, write `SCHEMA_SYNC`):
  * `GET /api/schema/mapping-rules` → `MappingRuleDto[]`
  * `POST /api/schema/mapping-rules` → `201 MappingRuleDto`
  * `DELETE /api/schema/mapping-rules/{id}` → `204`

  `MappingRuleDto` `{ "id": 3, "sourceDb": "ORACLE", "sourceTypeName": "NUMBER", "targetDb": "POSTGRESQL", "targetDefinition": "NUMERIC({precision},{scale})", "description": "...", "createdBy": "admin", "createdAt": "..." }`
  `sourceDb`/`targetDb` may be `null` meaning "any". Placeholders: `{length}`, `{precision}`, `{scale}`.
  Rules: `sourceTypeName` is the native type name only (stored in upper case, e.g. `NUMBER`, `VARCHAR2`).
  `targetDefinition` is written into DDL, so it may only contain letters, digits, spaces, `_ , ( )` and the three
  placeholders, with matching parentheses (no quotes, `;` or comments). One rule per source engine + type + target
  engine (`409` for a duplicate). When several rules match, the most specific wins (both engines named, then one,
  then "any to any"), then the oldest. Rules apply to plans and to the type matrix.

### `POST /api/schema/plan` (`SCHEMA_READ` + `CONNECTION_USE`) → `SyncPlan`
`SyncRequest`
```json
{ "sourceConnectionId": "uuid", "sourceSchema": "HR",
  "targetConnectionId": "uuid", "targetSchema": "public",
  "tables": ["EMPLOYEES", "DEPARTMENTS"],
  "options": { "nameCase": "TARGET_DEFAULT", "includePrimaryKeys": true, "includeIndexes": true,
               "includeForeignKeys": true, "includeDefaults": true, "includeIdentity": true,
               "existingTableStrategy": "ALTER_ADD_COLUMNS" } }
```
`tables` empty = every table in the source schema (views only when named; they become tables).
`nameCase`: `TARGET_DEFAULT | PRESERVE | UPPER | LOWER`. `existingTableStrategy`: `SKIP | ALTER_ADD_COLUMNS | DROP_AND_CREATE`.
`options` and each of its fields may be left out; the defaults are the values shown. Schema names are matched
ignoring case. Errors: unknown schema or table names → `400` (`errors.sourceSchema`, `errors.targetSchema`,
`errors.tables`); the same connection and schema on both sides → `400`; a connection the user may not use → `403`;
unknown connection → `404`; a database that cannot be reached → `502`; connection-service down → `503`.

`SyncPlan`
```json
{ "source": { "connectionId": "uuid", "connectionName": "HR prod", "type": "ORACLE", "schema": "HR" },
  "target": { "connectionId": "uuid", "connectionName": "Analytics PG", "type": "POSTGRESQL", "schema": "public" },
  "generatedAt": "...",
  "summary": { "tables": 2, "create": 1, "alter": 1, "recreate": 0, "skip": 0, "unchanged": 0,
               "warnings": 3, "statements": 6 },
  "tables": [{
    "sourceTable": "EMPLOYEES", "targetTable": "employees",
    "targetStatus": "MISSING", "action": "CREATE",
    "columns": [{ "sourceName": "ID", "targetName": "id", "sourceType": "NUMBER(10)", "targetType": "INTEGER",
                  "nullable": false, "primaryKey": true, "identity": true, "defaultValue": null,
                  "warning": null, "ruleApplied": false }],
    "statements": ["CREATE TABLE \"public\".\"employees\" (...)", "CREATE INDEX ..."],
    "warnings": ["Column SALARY: unbounded NUMBER mapped to NUMERIC"],
    "differences": [] }],
  "foreignKeyDropStatements": [],
  "foreignKeyStatements": ["ALTER TABLE \"public\".\"employees\" ADD CONSTRAINT ..."] }
```
`targetStatus`: `MISSING | EXISTS_MATCH | EXISTS_DIFF`. `action`: `CREATE | ALTER | RECREATE | SKIP | NONE`.

How a plan is decided:
* A target table matches a planned name exactly (quoted names are case-sensitive on Oracle, PostgreSQL and Db2);
  on SQL Server, whose default collations ignore case, it matches ignoring case. A same-name table in another
  case gets a warning.
* Columns (type as the target spells it, nullability) and the primary key are compared. `differences` lists what
  differs, including columns that exist only on the target.
* `MISSING` → `CREATE`. `EXISTS_MATCH` → `NONE`. `EXISTS_DIFF` → by strategy: `SKIP` → `SKIP`;
  `ALTER_ADD_COLUMNS` (default) → `ALTER` adding the missing columns (always nullable and without identity, since
  the table may hold rows; types are never changed), or `NONE` when no column is missing; `DROP_AND_CREATE` →
  `RECREATE` (drop, create, indexes).
* Foreign keys are in `foreignKeyStatements`, run after the tables: all keys of created tables, and the keys an
  existing table lacks. A missing foreign key is never a difference, so a "tables now, keys later" sync never
  recreates a table because of it.
* Recreating a table first drops the foreign keys of other tables that point to it (`foreignKeyDropStatements`,
  run before the tables) and adds them again in the key step (keys of tables recreated in the same plan are
  generated with them). Applying the tables and the keys separately in that case means adding those keys yourself.

### `POST /api/schema/apply` (`SCHEMA_SYNC` + `CONNECTION_USE`) → `ApplyResult`
Body = `SyncRequest` plus `"phase": "ALL" | "TABLES" | "FOREIGN_KEYS"` (default `ALL`), `"continueOnError": false`
(default) and `"confirmDropTables": ["employees"]`.
The server regenerates the plan itself (client SQL is never executed).
**Drop confirmation:** every table the plan would recreate must be named in `confirmDropTables` (target names,
any case), otherwise `400` with `errors.confirmDropTables` listing them and nothing runs. Because the plan is
regenerated, a table that started to differ after the user reviewed the plan is never dropped unconfirmed.
```json
{ "runId": 12, "status": "SUCCESS", "executed": 6, "failed": 0, "skipped": 0, "durationMs": 840,
  "statements": [{ "table": "employees", "sql": "CREATE TABLE ...", "success": true, "error": null, "durationMs": 120 }] }
```
`status`: `SUCCESS | PARTIAL | FAILED`. Order: foreign-key drops, each table's statements, foreign keys. When a
statement fails, the rest of that table's statements are skipped; without `continueOnError` everything after it
is skipped too (`skipped` counts them). `table` is the target table the statement changes. Statements stop after
`DATAMINE_SCHEMA_STATEMENT_TIMEOUT` (5 min). Every apply is stored in the history and audited (`SCHEMA_APPLY`).

### `GET /api/schema/history?page=&size=` (`SCHEMA_READ`) → page of
```json
{ "id": 12, "sourceConnectionName": "HR prod", "sourceType": "ORACLE", "sourceSchema": "HR",
  "targetConnectionName": "Analytics PG", "targetType": "POSTGRESQL", "targetSchema": "public",
  "phase": "ALL", "strategy": "ALTER_ADD_COLUMNS", "tables": 2, "executed": 6, "failed": 0, "skipped": 0,
  "status": "SUCCESS", "startedBy": "admin", "startedAt": "...", "durationMs": 840 }
```
Newest first. Connection names are copied when the run happens, so history still reads well after a rename.
`GET /api/schema/history/{id}` → same plus `"statements": [StatementResult]`.

---

## Data migration — `migration-service` (Spring Batch)

* `GET /api/migrations?status=&search=&engine=&connection=&page=&size=` → page of `MigrationSummary`, newest first
  (`MIGRATION_READ`). `search` matches the name, the two connections' names and the two schemas, in any case;
  `engine` (`ORACLE`, `SQLSERVER`, `POSTGRESQL` or `DB2`, else `400`) and `connection` (a connection's id) match the
  source or the target
* `GET /api/migrations/{id}` → `MigrationDetail` (`MIGRATION_READ`)
* `POST /api/migrations` → `201 MigrationDetail` (`MIGRATION_RUN` + `CONNECTION_USE`)
* `POST /api/migrations/{id}/start` → `MigrationDetail` — first run of a draft, or a fresh run (from zero) of a
  migration that is not queued or running (`MIGRATION_RUN` + `CONNECTION_USE`)
* `POST /api/migrations/{id}/stop` → `MigrationDetail` (status becomes `STOPPING`, then `STOPPED`; running tables
  stop after their current chunk) (`MIGRATION_RUN`)
* `POST /api/migrations/{id}/restart` → `MigrationDetail` — resume a `FAILED`/`STOPPED` run where it left off
  (`MIGRATION_RUN` + `CONNECTION_USE`)
* `POST /api/migrations/{id}/reset-incremental?tableId=` → `MigrationDetail` — the next run of the incremental
  tables reads every row again (only the table `tableId` when given; its saved mark is cleared). Not while queued
  or running (`409`); `404` for a `tableId` that is not an incremental table of the migration (`MIGRATION_RUN`)
* `DELETE /api/migrations/{id}` → `204` (not while queued or running; `MIGRATION_RUN`); its schedule and run history
  go with it
* `POST /api/migrations/bulk` → `BulkResult`: start, resume, stop or delete several migrations at once, below
  (`MIGRATION_RUN`; `START` and `RESUME` also need `CONNECTION_USE`)
* `GET /api/migrations/{id}/runs?page=&size=` → page of `Run`, newest first (20 a page; `MIGRATION_READ`), below
* `GET /api/migrations/schedules` → `[ScheduleItem]`, every schedule (`MIGRATION_READ`), below
* `POST /api/migrations/schedules/preview` → `SchedulePreview`: a `ScheduleRequest` checked and put in words, with
  its next five times; nothing is saved (`MIGRATION_READ`)
* `PUT /api/migrations/{id}/schedule` → `Schedule`: adds or changes the migration's schedule; whoever saves it
  becomes its owner (`MIGRATION_RUN` + `CONNECTION_USE`)
* `DELETE /api/migrations/{id}/schedule` → `204` (`404` when it has none; `MIGRATION_RUN`)
* `PUT /api/migrations/{id}/watch` → `{ "watching": true, "watchers": 2 }`: you get a message in the bell whenever
  a run of it ends; `DELETE /api/migrations/{id}/watch` stops that (`MIGRATION_READ`). `MigrationDetail` has
  `watching` (you) and `watchers` (how many). Deleting a migration removes its watchers.
* `POST /api/migrations/{id}/compare` → `202 ComparisonDetail`: compares the source rows with the target rows
  in the background, below (`MIGRATION_RUN` + `CONNECTION_USE`). `409` while the migration is queued, running or
  stopping, while another compare of it runs, or when it has no tables. While a compare runs, `start`, `restart`
  and `DELETE` answer `409`, and a schedule that comes due skips that time.
* `GET /api/migrations/{id}/comparisons?page=&size=` → page of `ComparisonSummary`, newest first (the last 20 are
  kept; `MIGRATION_READ`)
* `GET /api/migrations/{id}/comparisons/{comparisonId}` → `ComparisonDetail` (`MIGRATION_READ`; sample keys and
  values only with `CONNECTION_USE`)
* `POST /api/migrations/{id}/comparisons/{comparisonId}/stop` → `ComparisonDetail`: stops after the current batch
  of rows (`MIGRATION_RUN`). `409` when it is not running, or when it is part of a run (stop the migration then).
* `GET /api/migrations/{id}/logs?afterId=0` → `[{ "id": 5, "timestamp": "...", "level": "INFO", "table": "EMPLOYEES", "message": "..." }]` (`level`: `INFO | WARN | ERROR`; at most 500 per call, oldest first)
* `GET /api/migrations/stats` (`MIGRATION_READ`)
```json
{ "total": 14, "running": 1, "completed": 10, "failed": 2, "stopped": 1,
  "rowsMigrated": 1234567, "successRate": 83.3,
  "rowsPerDay": [{ "date": "2026-11-27", "rows": 0, "jobs": 0 }],
  "byTargetType": { "POSTGRESQL": 6, "DB2": 4 },
  "recent": [ MigrationSummary ] }
```
`rowsPerDay` always has the last 14 days, oldest first (by end date, UTC). `completed` counts `COMPLETED` and
`COMPLETED_WITH_WARNINGS`; `successRate` = completed / (completed + failed + stopped) in percent.

How a migration runs (one Spring Batch job per run):
1. **Prepare**: checks every table; creates missing target tables when `createMissingTables` is on (with the
   column settings applied and custom type rules from schema sync; indexes and foreign keys come later); removes
   foreign keys on, or pointing to, existing target tables (see below); empties targets for `TRUNCATE_INSERT`
   (TRUNCATE, or DELETE when the engine refuses); for `UPSERT`, checks that each existing target has a primary
   key made of copied columns; fixes the window of each incremental table (below); counts the source rows for
   progress.
2. **Copy**: tables in parallel (at most `parallelism`); each is a chunk step: reader (rows in primary-key order)
   → transform processor → writer (JDBC batches, one commit per chunk). Tables with large columns (CLOB, BLOB, JSON,
   XML) use chunks of at most 100 rows.
3. **Finish**: indexes and foreign keys for the tables this run created (`includeIndexes`, `applyForeignKeys`),
   the removed foreign keys added back, identity columns moved past the copied values (`resetIdentity`), row counts
   checked (`validateRowCounts`: the target holds exactly the rows before the run plus the rows inserted). Problems
   here are warnings (`COMPLETED_WITH_WARNINGS`), not failures.
4. **Compare** (only with `compareAfterRun`): a data compare of every table, as below, as part of the run (`afterRun`
   true). Differences, or a compare that fails, are a warning: the run ends `COMPLETED_WITH_WARNINGS`. Stopping the
   run stops the compare.

* **Foreign keys of existing tables** are removed for the load so tables can be copied in parallel and in any order,
  and added back by the finishing step. They are recorded before anything is removed and kept until restored, also
  across failed runs. Until a run finishes they stay removed. Deleting a migration first adds them back; if that
  fails, nothing is deleted and the answer (`409`) lists the statements.
* **Start, stop, restart**: `start` begins run N+1 from zero (`attempt` 1). `stop` ends the current chunks and keeps
  what was written. `restart` continues the same run (`attempt` +1): finished tables stay finished, a stopped or
  failed table continues after the rows already written (its position is saved at every commit).
* **Credentials** are fetched for the user who presses start or restart and are kept in memory only while the job
  runs. If the service stops during a run, the migration becomes `FAILED` ("... use restart to continue") when it
  starts again, and `restart` resumes it. A crash can leave the target a little ahead of the saved position (rows
  are committed to the target before the position is saved); the resumed copy counts the target table and
  continues after those rows, so nothing is copied twice.
* **Bad rows**: a transform or write error fails the table, unless `maxErrorRows` > 0: then up to that many rows per
  table are skipped and logged (the first 20 one by one), and the migration ends `COMPLETED_WITH_WARNINGS`.
* **Checks when a migration is created**: schemas and tables exist (names matched ignoring case), every column
  setting and transform is valid, each `whereClause` runs on the source (on one row), target names are unique and
  fit the target engine. `whereClause` cannot contain `;` or comments. Errors: `400` with `errors` such as
  `tables[1].columns` or `tables[0].whereClause`.
* **Target names** of created tables follow `nameCase`; constraint names that contain the source table's name follow
  a renamed table (`messy_pkey` → `messy_strict_pkey`).

**Load modes** (`options.loadMode`)
* `TRUNCATE_INSERT` (default): the target is emptied first, then filled.
* `APPEND`: rows are inserted after what the target holds.
* `UPSERT` ("insert or update"): rows whose primary key is already in the target are updated, the others are
  inserted, the same way on every engine: per chunk, one batch of `UPDATE ... WHERE key = ?`, then one batch of
  `INSERT` for the rows the update did not find. The target needs a primary key, and all its columns must be among
  the copied columns (else `Prepare` fails with the reason). Identity (generated) columns are not updated. When a
  key appears twice in a chunk, the last row wins. Rows are counted as `rowsUpdated` and `rowsInserted`
  (`rowsWritten` is their sum).

**Incremental tables** (`tables[].incrementalColumn`): each run reads only the rows added or changed since the
last completed run, by a column whose values only grow: a number (an id) or a date or timestamp (a last-change
time). Types: `SMALLINT, INTEGER, BIGINT, DECIMAL, DATE, TIMESTAMP, TIMESTAMP_TZ` (and `TINYINT`).
* The prepare step fixes the window of the run: up to the current maximum of the column (with the table's
  `whereClause`), from the mark saved by the last completed run. The first run (no mark) reads every row up to the
  maximum, plus the rows where the column is null. Later runs read `column > mark` with `APPEND`, and
  `column >= mark` with `UPSERT` (rows that share the mark's value are read again and simply updated).
* When the table completes, its mark moves to the end of the window, even if some rows were skipped as bad rows
  (they are read again only if their value grows). A failed or stopped run keeps the old mark; `restart` continues
  in the same window.
* Rows deleted in the source stay in the target, and rows whose column is null are copied by the first run only.
* Not with `TRUNCATE_INSERT` or a `rowLimit` (`400`, on `tables[i].incrementalColumn`, as for an unknown column or
  a type that cannot grow).
* `POST .../reset-incremental` makes the next run read every row again.

**Schedules** (one per migration). `ScheduleRequest`, the same for the preview and for saving:
```json
{ "enabled": true, "kind": "DAILY", "time": "02:00", "timeZone": "Europe/Berlin" }
```
| `kind` | Fields | Example in words |
|---|---|---|
| `HOURLY` | `everyHours` (1, 2, 3, 4, 6, 8 or 12), `minute` (0 to 59) | Every 6 hours at :20, from 00:20 |
| `DAILY` | `time` (`HH:mm`) | Every day at 02:00 |
| `WEEKDAYS` | `time` | Monday to Friday at 06:30 |
| `WEEKLY` | `time`, `days` (`["MON", "THU"]`, at least one) | Every Monday and Thursday at 22:00 |
| `MONTHLY` | `time`, `dayOfMonth` (1 to 28, or -1 for the last day) | On the last day of every month at 23:30 |
| `CRON` | `cron`: five fields (minute hour day month weekday), six (with seconds first) or a macro such as `@daily` | Custom rule 30 2 * * 1-5 |

* `timeZone` is an IANA name (`UTC` when empty); `enabled` is `true` when left out. Times follow the zone's
  clock, summer time included: a time the clocks skip runs right after the change (02:30 → 03:30), and a time that
  comes twice runs once, the first time.
* Refused with `400` and `errors` on the field: an unknown zone, a value outside the lists above, a rule that never
  comes due (`0 0 30 2 *`), or one that would run more often than once a minute.
* `SchedulePreview`: `{ "expression": "0 0 2 * * *", "description": "Every day at 02:00, Europe/Berlin time",
  "timeZone": "Europe/Berlin", "nextRuns": ["2026-12-18T02:00:00+01:00", ...] }` (five times, ISO with the zone's
  offset).
* `Schedule` (also `MigrationDetail.schedule`, null without one): the request's fields and `expression`,
  `description`, `owner`, `nextRunAt` (null when off), `nextRuns`, `lastRunAt`, `lastResult` (`STARTED`,
  `SKIPPED`, `NOT_STARTED`), `lastMessage`, `pausedReason`, `updatedBy`, `updatedAt`. `MigrationSummary.nextRunAt`
  gives the next time in the list.
* `ScheduleItem`: `{ "migrationId", "migrationName", "status", "sourceType", "sourceConnectionName",
  "targetType", "targetConnectionName", "schedule": Schedule }`.

How a schedule runs (migration-service looks for due schedules every `DATAMINE_SCHEDULE_POLL`, 15 s; `0`
switches schedules off for that instance):
* A due run starts as the owner, through the same start as a person's: auth-service gives a token for one minute
  with the owner's permissions as they are now (`/internal/auth/run-as`, below). The log says "Run N started by its
  schedule, as owner", the audit trail `MIGRATION_START` "..., by its schedule".
* The previous run is still going: this time is skipped (`SKIPPED`, audited `SCHEDULE_SKIP`). Two runs never
  overlap.
* The owner no longer exists, is disabled or has lost `MIGRATION_RUN` or `CONNECTION_USE`, or the run did not start
  three times in a row: the schedule is switched off with the reason in `pausedReason` (audited `SCHEDULE_PAUSE`).
  Saving it again switches it back on, with the new owner.
* auth-service or connection-service does not answer: the run is tried again at every check for up to
  `DATAMINE_SCHEDULE_RETRY` (10 minutes), then that time is `NOT_STARTED` (audited `SCHEDULE_NOT_STARTED`).
* A time missed while migration-service was down runs once, at the first check after it starts.
* Saving and removing are audited as `SCHEDULE_SAVE` and `SCHEDULE_DELETE`, and written to the migration's log.

**Run history** (`Run`): a line for every run, and for every time a schedule came due without a run.
```json
{ "id": 63, "run": 1, "attempts": 1, "trigger": "SCHEDULE", "startedBy": "admin",
  "startedAt": "2026-12-17T09:14:01.53Z", "endedAt": "2026-12-17T09:14:02.00Z", "durationMs": 397,
  "outcome": "COMPLETED", "rowsRead": 2000, "rowsWritten": 2000, "rowsInserted": 2000, "rowsUpdated": 0,
  "rowsSkipped": 0, "tables": 1, "tablesCompleted": 1, "warnings": 0, "message": null,
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736" }
```
`trigger`: `MANUAL | SCHEDULE`. `outcome`: `RUNNING`, `COMPLETED`, `COMPLETED_WITH_WARNINGS`, `FAILED`, `STOPPED`,
or `SKIPPED` and `NOT_STARTED` (then `run` is null and `message` says why). A restart updates the same line
(`attempts` + 1, and the `traceId` of the restart). Migrations that ran before 1.1 start their history with their
latest run. `traceId` (1.2): the trace of the request that started the run, or of the schedule's check; the run's
job, steps and database calls are in that trace ([SETUP.md](SETUP.md#observability)); null for runs before 1.2.

`MigrationRequest`
```json
{ "name": "HR to Postgres", "description": "optional",
  "sourceConnectionId": "uuid", "sourceSchema": "HR",
  "targetConnectionId": "uuid", "targetSchema": "public",
  "tables": [{ "sourceTable": "EMPLOYEES", "targetTable": null, "whereClause": null }],
  "options": { "chunkSize": 1000, "fetchSize": 2000, "parallelism": 4,
               "loadMode": "TRUNCATE_INSERT", "createMissingTables": true, "nameCase": "TARGET_DEFAULT",
               "includeIndexes": true, "applyForeignKeys": true, "resetIdentity": true,
               "validateRowCounts": true, "maxErrorRows": 0, "compareAfterRun": false },
  "startNow": true }
```
`tables` empty = all tables of the source schema. `targetTable` null = derived with `nameCase`.
`loadMode`: `APPEND | TRUNCATE_INSERT | UPSERT`. `maxErrorRows`: rows per table that may be skipped (logged) before
the table fails. A table entry may also name an `incrementalColumn` (above).

### Several migrations at once

`POST /api/migrations/bulk` with `{ "action": "STOP", "ids": [12, 15, 99] }` does what each migration's own endpoint
does, one migration after the other, and says how each went:

| `action` | Same as | For a migration that is |
|---|---|---|
| `START` | `POST /{id}/start` (a fresh run) | not queued, running or stopping |
| `RESUME` | `POST /{id}/restart` | `FAILED` or `STOPPED` |
| `STOP` | `POST /{id}/stop` | `QUEUED` or `RUNNING` |
| `DELETE` | `DELETE /{id}` | not queued, running or stopping |

```json
{
  "action": "STOP",
  "succeeded": 1,
  "failed": 2,
  "results": [
    { "id": 12, "name": "Orders nightly", "ok": true, "status": "STOPPING", "message": null },
    { "id": 15, "name": "Products to Db2", "ok": false, "status": "DRAFT",
      "message": "Only a queued or running migration can be stopped (this one is DRAFT)" },
    { "id": 99, "name": null, "ok": false, "status": null, "message": "Migration 99 was not found" }
  ]
}
```

* 1 to 100 ids (else `400` "Choose 1 to 100 migrations"); an id given twice counts once, and the order is kept.
* A migration that cannot be changed does not hold up the others: it comes back with `ok: false`, its status now
  and the reason (the message its own endpoint gives). The answer is `200` even when some were not changed.
* `START` or `RESUME` without `CONNECTION_USE`: `403` "Starting or resuming migrations also needs the permission to
  use connections", and nothing is done.
* Each change is audited as its own endpoint audits it.

### Transforming data while migrating (optional, per table)

Every table entry (`TableSpec`) may also carry transformation settings. Columns not listed in `columns`
are copied 1:1, so an empty/absent `columns` means "copy as is".
```json
{ "sourceTable": "EMPLOYEES", "targetTable": "STAFF", "whereClause": "STATUS <> 'X'", "rowLimit": 1000,
  "incrementalColumn": null,
  "columns": [
    { "source": "EMAIL", "target": "EMAIL_ADDRESS", "include": true, "targetDataType": "VARCHAR(320)",
      "transforms": [{ "type": "TRIM" }, { "type": "LOWERCASE" }] },
    { "source": "SSN", "transforms": [{ "type": "MASK", "keepLast": 4, "maskChar": "*" }] },
    { "source": "ACTIVE_FLAG", "target": "IS_ACTIVE", "transforms": [{ "type": "TO_BOOLEAN", "trueValues": "Y,YES,1" }] },
    { "source": "LEGACY_NOTES", "include": false }
  ],
  "computedColumns": [
    { "target": "FULL_NAME", "dataType": "VARCHAR(200)", "kind": "TEMPLATE", "value": "{FIRST_NAME} {LAST_NAME}" },
    { "target": "MIGRATED_AT", "dataType": "TIMESTAMP", "kind": "NOW" }
  ] }
```
* `rowLimit` (optional) copies only the first N rows (ordered by primary key), handy for a test run.
* `columns[].target` null = derived name; `include: false` drops the column; `targetDataType` (optional) forces the
  target column type, written in portable form: `BOOLEAN, SMALLINT, INTEGER, BIGINT, DECIMAL(p,s), DECIMAL, REAL, DOUBLE,
  CHAR(n), VARCHAR(n), NCHAR(n), NVARCHAR(n), CLOB, NCLOB, BINARY(n), VARBINARY(n), BLOB, DATE, TIME, TIMESTAMP,
  TIMESTAMP_TZ, UUID, JSON, XML`.
* `transforms` run in order. A transform is `{ "type": "...", ...its parameters }` (flat object). Parameters:
  `value, find, replace, regex, start, length, side, padChar, keepFirst, keepLast, maskChar, salt, scale, operator,
  operand, pattern, outputType, trueValues, fromZone, toZone, mapping, defaultValue`.
* `computedColumns[].kind`: `CONSTANT` (`value`), `NOW` (current timestamp), `UUID` (random), `TEMPLATE`
  (`value` with `{SOURCE_COLUMN}` placeholders, any source column may be referenced).
* When `createMissingTables` is on, the created table follows these settings (renamed, dropped, retyped and computed columns).

`GET /api/migrations/transforms` (`MIGRATION_READ`) — the catalogue the UI renders its forms from:
```json
[{ "type": "MASK", "label": "Mask characters", "category": "Privacy",
   "description": "Hide all but the first/last characters, e.g. ****1234",
   "outputType": null,
   "params": [{ "name": "keepFirst", "label": "Keep first", "kind": "number", "required": false, "defaultValue": "0", "options": null },
              { "name": "keepLast", "label": "Keep last", "kind": "number", "required": false, "defaultValue": "4", "options": null },
              { "name": "maskChar", "label": "Mask character", "kind": "text", "required": false, "defaultValue": "*", "options": null }] }]
```
`kind` is `text | number | boolean | select | mapping` (`mapping` = key/value pairs, sent as a JSON object).
`outputType` is the portable type the transform produces (`null` = keeps the column type).
Transform types: Text `TRIM, UPPERCASE, LOWERCASE, CAPITALIZE, REPLACE, SUBSTRING, TRUNCATE, PAD`;
Null handling `EMPTY_TO_NULL, NULL_IF, DEFAULT_IF_NULL`; Values `CONSTANT, MAP_VALUES`; Privacy `MASK, HASH`;
Numbers `ROUND, MATH, TO_NUMBER`; Dates `FORMAT_DATE, PARSE_DATE, SHIFT_TIMEZONE`; Types `TO_STRING, TO_BOOLEAN`.

`POST /api/migrations/preview` (`MIGRATION_READ` + `CONNECTION_USE`) — before/after on sample rows, nothing is written:
```json
{ "sourceConnectionId": "uuid", "sourceSchema": "HR", "targetType": "POSTGRESQL",
  "table": TableSpec, "limit": 20 }
```
→
```json
{ "sourceTable": "EMPLOYEES", "targetTable": "STAFF",
  "columns": [{ "target": "EMAIL_ADDRESS", "source": "EMAIL", "computed": false,
                "transforms": ["TRIM", "LOWERCASE"], "targetType": "VARCHAR(320)" }],
  "rows": [{ "before": { "EMAIL": "  Ann@X.io " }, "after": { "EMAIL_ADDRESS": "ann@x.io" }, "error": null }] }
```
`targetType` in the response is the DDL type for the request's `targetType` engine (portable form when absent).
`error` is set (and `after` is null) when a transform fails for that row, e.g. `"PARSE_DATE on HIRED: '31/02/2024' does not match dd/MM/yyyy"`.
At run time such rows count against `maxErrorRows`.

`MigrationSummary`
```json
{ "id": 8, "name": "HR to Postgres", "status": "RUNNING",
  "sourceType": "ORACLE", "sourceConnectionName": "HR prod", "sourceSchema": "HR",
  "targetType": "POSTGRESQL", "targetConnectionName": "Analytics PG", "targetSchema": "public",
  "tableCount": 12, "tablesCompleted": 5, "rowsTotal": 100000, "rowsWritten": 45210,
  "progress": 45.2, "attempt": 1, "createdBy": "admin", "createdAt": "...",
  "startedAt": "...", "endedAt": null, "durationMs": 81234 }
```
`status`: `DRAFT | QUEUED | RUNNING | STOPPING | STOPPED | COMPLETED | COMPLETED_WITH_WARNINGS | FAILED`.

`MigrationDetail` = `MigrationSummary` plus
```json
{ "description": null, "sourceConnectionId": "uuid", "targetConnectionId": "uuid",
  "options": MigrationOptions, "run": 1, "startedBy": "admin", "rowsRead": 45300, "rowsSkipped": 0,
  "rowsUpdated": 0, "rowsPerSecond": 5521.4, "warnings": 0, "errorMessage": null,
  "tables": [{ "id": 31, "sourceTable": "EMPLOYEES", "targetTable": "employees", "whereClause": null,
               "rowLimit": null, "columns": [], "computedColumns": [],
               "incrementalColumn": "UPDATED_AT", "lastMark": "2026-12-16T02:00:00",
               "windowFrom": "2026-12-16T02:00:00", "windowTo": "2026-12-17T02:00:00",
               "status": "RUNNING", "rowsTotal": 20000, "rowsRead": 9000, "rowsWritten": 9000,
               "rowsSkipped": 0, "rowsInserted": 8000, "rowsUpdated": 1000, "progress": 45.0,
               "rowsPerSecond": 3000.2,
               "startedAt": "...", "endedAt": null, "durationMs": 3000, "errorMessage": null,
               "validation": null, "targetRowCount": null }] }
```
Table `status`: `PENDING | RUNNING | COMPLETED | FAILED | STOPPED | SKIPPED`;
`validation`: `MATCH | MISMATCH | null`. `rowsInserted` = `rowsWritten` − `rowsUpdated` (updates happen only with
`UPSERT`). `lastMark` is where the next incremental run starts (null: it reads every row). `windowFrom` and
`windowTo` are the window of the latest run of an incremental table (`windowFrom` is null on a run that reads
from the start); both are null for other tables. Marks are text: `2026-12-17T02:00:00` for times, digits for
numbers. `comparison` is the migration's newest data compare (`ComparisonSummary`), or null.

### Data compare

A compare reads each table's source rows the way the copy reads them (the same filter, row limit and primary-key
order; incremental tables in full), applies the column settings, and looks the rows up on the target by primary
key, in batches (at most 500 keys, 100 for tables with large columns). Each value is first converted to the
target column's type the way the copy writes it, then compared as a value:
* numbers by value, rounded to the column's scale (half up, or half even where the copy rounds so); `REAL` with a
  relative tolerance of 10⁻⁶ and `DOUBLE` of 10⁻¹²;
* text exactly, except that fixed-length (`CHAR`) values are compared without their padding, PostgreSQL drops
  NUL characters, and with Oracle on either side `''` and `NULL` are the same (an Oracle `NOT NULL` column holds
  `' '` instead);
* times within one unit of the target column's precision (SQL Server `DATETIME`: 4 ms, `SMALLDATETIME`: 30 s);
  times with a time zone by instant;
* `JSON` by content (key order and number spelling aside), `XML` by content (declaration and whitespace between
  tags aside; read without DTDs or external entities), bytes exactly (trailing zero bytes of fixed-length
  binary aside).

Computed `NOW` and `UUID` columns are not compared. Tables without a primary key, or whose key is not copied in
full, compare their numbers of rows (`method` `COUNT`). Rows the column settings reject are counted as `skipped`
(the copy skips them too). Extra rows are listed with their keys unless the table has a row limit or a key column
is transformed; then they are only counted (`message` says why). Compares run on `DATAMINE_COMPARE_THREADS`
threads (2); at most one per migration.

`ComparisonSummary` (while it runs, the totals add up the tables compared so far)
```json
{ "id": 12, "migrationId": 8, "run": 3, "afterRun": false, "status": "DIFFERENT", "startedBy": "admin",
  "startedAt": "...", "endedAt": "...", "durationMs": 4210, "tableCount": 4, "tablesDone": 4,
  "tablesEqual": 2, "tablesDifferent": 2, "tablesFailed": 0, "rowsCompared": 142300, "rowsMatching": 142298,
  "rowsMissing": 1, "rowsDifferent": 1, "rowsExtra": 1, "rowsSkipped": 0, "progress": 100.0, "message": null }
```
`status`: `PENDING | RUNNING | EQUAL | DIFFERENT | FAILED | STOPPED`. `run` is the run the target was left by (0:
never run). `message`: why a compare failed, or who stopped it (`Stopped by admin`).

`ComparisonDetail`
```json
{ "comparison": ComparisonSummary,
  "valuesHidden": false,
  "tables": [{ "id": 41, "sourceTable": "products", "targetTable": "products", "method": "KEYS",
               "status": "DIFFERENT", "sourceRows": 300, "targetRows": 301, "rowsRead": 300, "matching": 299,
               "missing": 0, "different": 1, "extra": 1, "skipped": 0, "progress": 100.0,
               "columns": { "price": 1 },
               "samples": [{ "kind": "DIFFERENT", "key": "id=7",
                             "columns": [{ "column": "price", "source": "858.28", "target": "859.28" }] },
                           { "kind": "EXTRA", "key": "id=100001", "columns": [] }],
               "message": null, "startedAt": "...", "endedAt": "...", "durationMs": 120 }] }
```
`method`: `KEYS` (row by row) or `COUNT` (numbers of rows), null before the table starts. `columns`: rows that
differ per target column. `samples`: the first 50 different rows (with each differing column and both values:
the source after the column settings, and the target), and the first 20 keys `MISSING` on the target and `EXTRA`
on it. Keys and values are shown as text (bytes in hex, long values cut). Without `CONNECTION_USE`,
`valuesHidden` is true and `key`, `source` and `target` are null.

---

## Notifications — `migration-service` (any signed-in user)

Messages in the bell. Each user sees and changes only their own: another user's id is `404`.
* `GET /api/notifications?unread=&page=&size=` → page of `Notification`, newest first (20 a page, at most 200;
  `unread=true` for unread ones only)
* `GET /api/notifications/summary` → `{ "unread": 3, "latestId": 1042 }` (`latestId` null without messages): cheap,
  the UI asks every 15 s
* `POST /api/notifications/{id}/read` → `Notification`; `POST /api/notifications/read-all` → `{ "read": 3 }`
* `DELETE /api/notifications/{id}` → `204`

`Notification`
```json
{ "id": 1042, "type": "RUN_FAILED", "level": "ERROR", "title": "HR nightly failed",
  "message": "Run 14: ORA-01017: invalid username/password", "migrationId": 42, "run": 14,
  "createdAt": "2026-12-18T07:31:25Z", "read": false }
```
Who gets one:
* a run that ends (`RUN_COMPLETED`, `RUN_COMPLETED_WITH_WARNINGS`, `RUN_FAILED`, `RUN_STOPPED`): whoever started
  it (for a scheduled run, the schedule's owner) and the migration's watchers, but not whoever stopped it;
* a schedule (`SCHEDULE_SKIPPED`, `SCHEDULE_NOT_STARTED`, `SCHEDULE_PAUSED`): its owner and the watchers;
* `WEBHOOK_PAUSED`: whoever last changed the webhook that DataMine switched off.

`level`: `INFO | SUCCESS | WARNING | ERROR`. Messages are kept 90 days.

---

## Integrations (webhooks) — `migration-service`, `INTEGRATION_MANAGE`

* `GET /api/integrations/events` → `[{ "type": "RUN_FAILED", "code": "run.failed", "level": "ERROR",
  "label": "Run failed", "description": "..." }]`: the seven events a webhook can subscribe to (the run and
  schedule events above)
* `GET /api/integrations/webhooks` → `[Webhook]`, by name; `GET /api/integrations/webhooks/{id}` → `Webhook`
* `POST /api/integrations/webhooks` → `201 { "webhook": Webhook, "secret": "whsec_..." }`: the signing secret is
  shown this once
* `PUT /api/integrations/webhooks/{id}` → `Webhook` (a blank `url` keeps the old address; switching a webhook back
  on clears its failures)
* `DELETE /api/integrations/webhooks/{id}` → `204`, its delivery log too
* `POST /api/integrations/webhooks/{id}/secret` → `{ "secret": "whsec_..." }`: a new secret, at once; the old one
  stops working
* `POST /api/integrations/webhooks/{id}/test` → `{ "ok": true, "responseStatus": 200, "error": null,
  "durationMs": 182, "delivery": Delivery }`: sends `webhook.test` now (never retried, never counts as a failure)
* `GET /api/integrations/webhooks/{id}/deliveries?status=&page=&size=` → page of `Delivery`, newest first, 20 a
  page (`status`: `PENDING | RETRYING | DELIVERED | FAILED`)
* `POST /api/integrations/webhooks/{id}/deliveries/{deliveryId}/resend` → `202 Delivery`: a finished delivery
  again, as a new delivery with the same event id. `409` for a test message, one still being sent, or a webhook
  that is switched off.

`WebhookRequest`: `{ "name": "#data-alerts", "kind": "SLACK", "url": "https://hooks.slack.com/services/...",
"events": ["RUN_FAILED", "SCHEDULE_PAUSED"], "enabled": true }`. `kind`: `SLACK | TEAMS | JSON`. Names are unique
(any case), at most 100 characters; at least one event. Changes are audited (`WEBHOOK_CREATE`, `WEBHOOK_UPDATE`,
`WEBHOOK_DELETE`, `WEBHOOK_SECRET`, `WEBHOOK_TEST`, `WEBHOOK_RESEND`).

`Webhook`
```json
{ "id": 3, "name": "#data-alerts", "kind": "SLACK", "urlHint": "https://hooks.slack.com/…o9fA",
  "events": ["RUN_FAILED", "SCHEDULE_PAUSED"], "enabled": true, "pausedReason": null, "failuresInRow": 0,
  "lastDeliveryAt": "...", "lastDeliveryStatus": "DELIVERED", "openDeliveries": 0,
  "createdBy": "admin", "createdAt": "...", "updatedBy": "admin", "updatedAt": "..." }
```
The address and the secret are stored encrypted (`DATAMINE_ENCRYPTION_KEY`) and never returned; `urlHint` shows
the scheme, the host and the last four characters.

`Delivery`: `{ "id", "webhookId", "eventId", "eventType", "eventCode", "title", "status", "attempts",
"createdAt", "nextAttemptAt", "lastAttemptAt", "deliveredAt", "responseStatus", "error", "durationMs",
"payload" }` (`payload`: the event as JSON, below).

**Addresses.** `http` or `https`, without a user name or password, at most 2,000 characters, and every address
the host resolves to must be public: loopback, private, link-local (cloud metadata such as 169.254.169.254),
carrier-grade NAT, multicast, documentation and other special ranges are refused (`400` on `url`), IPv6 and IPv4
inside IPv6 included. `DATAMINE_WEBHOOK_ALLOWED_HOSTS` allows hosts (`hooks.internal`), domains
(`*.corp.example`), addresses or CIDR ranges (`10.20.0.0/16`) anyway. The check runs again before every attempt.
Redirects are not followed (a `3xx` is a failure).

**What is sent.** One `POST` per event and webhook, with a 5 s connect and 10 s answer timeout:
* `SLACK`: `{ "text": "...", "blocks": [...] }`, an incoming-webhook message;
* `TEAMS`: a `message` with an Adaptive Card 1.4 (title, message, facts, "Open in DataMine");
* `JSON`: the event:
```json
{ "id": "b324444c-b926-4413-a1f7-9cdf8318e90c", "type": "run.failed", "occurredAt": "2026-12-18T07:31:25.8Z",
  "level": "ERROR", "title": "HR nightly failed", "message": "Run 14: ...",
  "link": "https://datamine.example.com/migrations/42",
  "migration": { "id": 42, "name": "HR nightly", "source": "HR (Oracle) · HR", "target": "Warehouse · public" },
  "run": { "number": 14, "trigger": "SCHEDULE", "startedBy": "admin", "status": "FAILED", "startedAt": "...",
           "endedAt": "...", "durationMs": 5210, "rowsRead": 0, "rowsWritten": 0, "rowsInserted": 0,
           "rowsUpdated": 0, "rowsSkipped": 0, "tables": 4, "tablesCompleted": 0, "warnings": 0 },
  "schedule": null }
```
`migration`, `run` and `schedule` (`{ "description", "owner", "dueAt" }`) are always there, null when they do not
apply. `link` starts with `DATAMINE_PUBLIC_URL`.

Headers: `Content-Type: application/json; charset=utf-8`, `User-Agent: DataMine-Webhook/1.1`,
`X-DataMine-Event` (the code), `X-DataMine-Event-Id` (the same for every attempt and resend of an event),
`X-DataMine-Delivery`, `X-DataMine-Timestamp` (Unix seconds) and
`X-DataMine-Signature: sha256=<hex HMAC-SHA256 of "<timestamp>.<body>", keyed with the secret>`. A receiver
should check the signature on the raw body and refuse timestamps older than five minutes.

**Retries.** A network error, `5xx`, `408` or `429` is tried again after 15 s, 1 min, 5 min, 30 min and 2 h (a
longer `Retry-After` is honoured, up to the longest wait), then the delivery is `FAILED`. Other answers are final.
After 10 failed deliveries in a row the webhook is switched off with `pausedReason` (audited `WEBHOOK_PAUSE` by
`datamine`, and a `WEBHOOK_PAUSED` message to its last editor); messages waiting for it are closed with the
reason. Finished deliveries are kept 30 days. Settings: `datamine.notify.webhook-*` in migration-service's
`application.yml`.

---

## System — `api-gateway`

`GET /api/system/health` (`SYSTEM_MONITOR`), answered by the gateway itself
```json
{ "status": "UP", "checkedAt": "...",
  "services": [{ "name": "auth-service", "status": "UP",
                 "instances": [{ "instanceId": "...", "host": "localhost", "port": 8081,
                                 "status": "UP", "uri": "http://localhost:8081" }] }] }
```
Lists `discovery-server`, `api-gateway`, `auth-service`, `connection-service`, `schema-service`, `migration-service`;
a service with no registered instance has status `DOWN`. Each instance's status is what its `/actuator/health` reports
(`UP | DOWN | OUT_OF_SERVICE | UNKNOWN`; no answer within 3 s = `DOWN`). The top-level `status` is `UP` only when
every service is `UP`, otherwise `DOWN`.

---

## Retention — auth, connection, schema and migration service, `SYSTEM_MONITOR`

Each service that keeps records answers for its own: `/api/auth/retention`, `/api/connections/retention`,
`/api/schema/retention`, `/api/migrations/retention` ([SETUP.md](SETUP.md#retention-and-archive)).

`GET …/retention` → `RetentionStatus`
```json
{ "service": "migration-service", "at": "03:30", "zone": "UTC", "next": "2026-12-22T03:30:00Z",
  "archive": true, "archiveFolder": "/app/archive/migration-service", "running": false,
  "rules": [{ "name": "logs", "label": "Migration logs", "setting": "DATAMINE_KEEP_LOGS", "keep": "90 days",
              "keepSeconds": 7776000 }],
  "last": RetentionRun }
```
`at` and `next` are `null` when the nightly clean-up is off (`DATAMINE_CLEANUP_AT=off`), `keepSeconds` for a rule
kept for ever, `archiveFolder` when nothing is archived, and `last` before the first clean-up since the service
started.

`POST …/retention/run` → `RetentionRun`: archives, then removes, at once, what is older than each rule allows.
```json
{ "started": "...", "ended": "...", "trigger": "admin", "by": "admin",
  "results": [{ "rule": "logs", "label": "Migration logs", "keep": "90 days", "cutoff": "2026-09-23T10:00:00Z",
                "removed": 2085, "tables": { "migration_log": 2085 },
                "archive": "logs-20261221-100000.jsonl.gz", "error": null }] }
```
`trigger`: `schedule` (each night), `start` (10 minutes after the service started) or `admin`. A rule that fails has
`error` and keeps what it removed until then; the other rules go on. `409` while a clean-up runs already. A clean-up
that removed something is audited `RETENTION_CLEANUP`.

---

## Metrics for Prometheus — every service, the metrics token

`GET /actuator/prometheus` on each service (discovery 8761, gateway 8080, auth 8081, connection 8082, schema 8083,
migration 8084; not through the UI's address) with `Authorization: Bearer <DATAMINE_METRICS_TOKEN>`: the metrics in
Prometheus's text format, each with the service in `application`. 401 with `WWW-Authenticate: Bearer realm="metrics"`
without the token or with another one (a sign-in token included); 404 when DataMine runs without a metrics token. The
metrics DataMine adds are listed in [SETUP.md](SETUP.md#observability). `/actuator/health` stays open, as before.

---

## Internal endpoints (service to service)

Paths under `/internal/**` are never routed by the gateway. Callers must send the shared key in `X-Internal-Key`
(`DATAMINE_INTERNAL_KEY`); without it the answer is `403`. With `DATAMINE_INTERNAL_TLS=on` the services register
their HTTPS port with Eureka and these calls, like the gateway's, go over HTTPS that trusts the installation's own
certificate authority only.

* `POST /internal/backup?name=datamine-20261221-023000` (auth, connection, schema and migration service, on H2) →
  `{ "service", "database": "H2", "folder", "file": "auth.mv.db", "bytes" }`: a copy of the service's database as one
  moment saw it, in `<DATAMINE_BACKUP_DIR>/<name>/`, while the service goes on working. `scripts/backup.sh` and
  `backup.ps1` call it. A name other than letters, digits, `.`, `_` and `-` → `400`; on PostgreSQL → `409` (back it
  up with its own tools). Audited `BACKUP`.
* `POST /internal/audit` (auth-service) → `202` — body `{ "timestamp", "username", "service", "action", "target",
  "details", "outcome", "ip" }`, only `action` is required. Services send this through `AuditLogger` in
  `datamine-common`, in the background; a lost event never fails the user's action.
* `GET /internal/auth/sessions/{id}` (auth-service) → `{ "sessionId", "userId", "tokenVersion" }` while the
  session is on and its user enabled, else `404`. The gateway asks this about the session of each token it sees, at
  most every 30 seconds per session.
* `POST /internal/auth/run-as` (auth-service) → `{ "accessToken", "expiresIn": 60, "username", "permissions" }`,
  body `{ "username", "permissions": ["MIGRATION_RUN", "CONNECTION_USE"], "purpose" }`. A token for one minute, so
  migration-service can start a schedule's run as its owner while nobody is signed in. It holds only the asked
  permissions, and only when the user exists (`404`), is enabled (`409`) and still has every one of them (`403`,
  naming the missing ones); no username or an unknown permission: `400`. Grants and refusals are audited as
  `RUN_AS_TOKEN`. These tokens carry the claim `run_as`: the gateway refuses them (`401`), and a service accepts
  them only on `/internal/**` paths (elsewhere `401`, "This token is only for DataMine's own services").
* `GET /internal/connections/{id}` (connection-service) → full credentials for the schema and migration services:
  `{ "id", "name", "type", "host", "port", "database", "username", "password", "defaultSchema", "ssl",
  "oracleConnectMode", "jdbcUrlOverride", "properties", "jdbcUrl" }` with decrypted values and
  `Cache-Control: no-store`. Besides the internal key it needs the relayed token of the user who asked, with
  `CONNECTION_USE` (`401` without a token, `403` without the permission).

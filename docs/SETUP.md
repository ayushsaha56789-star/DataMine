# Setting up DataMine

Three ways to run it. Pick one:

| Way | Good for | You need |
|---|---|---|
| [A. Demo mode](#a-demo-mode) | Looking around in 2 minutes; everything is fake and stays in the browser | Node.js 24 |
| [B. On your machine with the scripts](#b-on-your-machine-with-the-scripts) | Development and real use on one computer | Java 21, Node.js 24 |
| [C. Docker Compose](#c-docker-compose) | A shared server, or no Java/Node on the machine | Docker with Compose v2 |

Then add [sample databases](#sample-databases) to migrate between, [try it](#try-it-in-five-minutes), and
[run the tests](#tests). On a new computer, start with [Install the tools](#install-the-tools). Where DataMine's
secrets come from and how to change its keys: [Secrets and keys](#secrets-and-keys). Backups and how long old
records are kept: [Backups and restore](#backups-and-restore), [Retention and archive](#retention-and-archive). For a
new version of DataMine, see [Upgrading](#upgrading).

## Install the tools

Java 21 and Node.js 24 (or 26) for ways A and B, Git to get the code, Docker only for way C and the sample
databases. Maven is not needed: the project brings its own wrapper.

### Windows 10 / 11

In PowerShell (winget comes with Windows):

```powershell
winget install --id Git.Git -e
winget install --id EclipseAdoptium.Temurin.21.JDK -e
winget install --id OpenJS.NodeJS.LTS -e
winget install --id Docker.DockerDesktop -e      # optional: way C and the sample databases
```

Close PowerShell and open a new one (so the new programs are on PATH), then:

```powershell
git config --global core.longpaths true          # node_modules has deep folders
mkdir C:\dev; cd C:\dev                           # a short folder keeps paths short
git clone https://github.com/ayushsaha56789-star/DataMine.git
cd DataMine
Set-ExecutionPolicy -Scope CurrentUser RemoteSigned   # once: allow local scripts to run
.\scripts\check.ps1
.\scripts\start.ps1                                 # first time: builds everything (a few minutes)
```

Without changing the policy, run each script as `powershell -ExecutionPolicy Bypass -File .\scripts\start.ps1`.
Keep Git's default line-ending setting: the repository already decides them (`.gitattributes`), so the
Docker scripts stay valid on Windows too. Sample PostgreSQL without Docker (`sample-pg.sh`) is Linux and macOS
only; on Windows use `docker compose -f compose.samples.yml up -d postgres`.

### macOS 13 or later

In Terminal, with [Homebrew](https://brew.sh) (on an Intel Mac, see the note below first):

```bash
brew install git
brew install --cask temurin@21                    # Java 21
brew install node@24                              # Node.js 24 (or use nvm: nvm install 24)
echo 'export PATH="$(brew --prefix node@24)/bin:$PATH"' >> ~/.zprofile && source ~/.zprofile
brew install --cask docker                        # optional: Docker Desktop, for way C and the samples
brew install postgresql@17                        # optional: sample PostgreSQL without Docker
```

Then:

```bash
git clone https://github.com/ayushsaha56789-star/DataMine.git
cd DataMine
scripts/check.sh
scripts/start.sh                                  # first time: builds everything (a few minutes)
scripts/sample-pg.sh start                        # optional: a sample PostgreSQL on port 55432
```

On Apple silicon (M1 and later), the SQL Server and Db2 sample images are built for Intel only: Docker Desktop
runs them through emulation (turn on "Use Rosetta" in its settings), slowly. PostgreSQL and Oracle run natively.

**Intel Mac**: Homebrew no longer has ready-built packages for Intel Macs, so `brew install git`, `node@24` and
`postgresql@17` compile from source, which can take an hour. Install those three another way (the Java and
Docker casks are fine):

```bash
xcode-select --install                            # Git, from Apple's command line tools
# Node.js 24 with nvm: install nvm (github.com/nvm-sh/nvm), open a new Terminal, then:
nvm install 24
```

For the sample PostgreSQL, install [Postgres.app](https://postgresapp.com) (drag it into Applications):
`scripts/sample-pg.sh` finds it. It runs on Apple silicon too.

### Linux (Debian, Ubuntu)

```bash
sudo apt install git openjdk-21-jdk
# Node.js 24 with nvm: install nvm (github.com/nvm-sh/nvm), open a new terminal, then:
nvm install 24
# optional: Docker Engine + compose plugin, then once: sudo usermod -aG docker $USER
# optional: sudo apt install postgresql      (for scripts/sample-pg.sh)
git clone https://github.com/ayushsaha56789-star/DataMine.git
cd DataMine
scripts/check.sh
scripts/start.sh
```

### The same commands on every system

| Linux / macOS | Windows (PowerShell) |
|---|---|
| `scripts/check.sh` | `.\scripts\check.ps1` |
| `scripts/start.sh` (`--no-ui`, `--dev-ui`, `--build`) | `.\scripts\start.ps1` (`-NoUi`, `-DevUi`, `-Build`) |
| `scripts/status.sh` | `.\scripts\status.ps1` |
| `scripts/stop.sh` | `.\scripts\stop.ps1` |
| `scripts/build.sh` (`--backend`, `--ui`, `--tests`) | `.\scripts\build.ps1` (`-Backend`, `-Ui`, `-Tests`) |
| `cd backend && ./mvnw verify` | `cd backend; .\mvnw.cmd verify` |
| `node tests/cross-engine.mjs` | `node tests\cross-engine.mjs` |

Docker commands (`docker compose ...`) and the `npm` commands are the same everywhere.

**Getting a newer version** on a machine that already has DataMine: `git pull`, then `scripts/start.sh --build`
(Windows: `.\scripts\start.ps1 -Build`), or `docker compose up -d --build` for way C. Your data stays.

## A. Demo mode

```bash
cd frontend
npm ci
npm run start:mock          # http://localhost:4200, sign in as admin / Admin@123
```

The UI runs against a fake backend inside the browser: sample Oracle, SQL Server, PostgreSQL and Db2 databases,
a migration that runs live for a few minutes, and every admin screen. Other users show how roles change the app:
`maya` (data engineer), `omar` (operator), `lena` (viewer), password `Demo@1234`. Signing in as `priya` (same
password) shows the page that asks for a password of one's own, as after an administrator set one. Nothing is sent
anywhere; closing the tab forgets the changes.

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

Open **http://localhost:4200** and sign in as **admin / Admin@123**: DataMine then asks for a password of your own.
To choose it beforehand, set `DATAMINE_ADMIN_PASSWORD` in `.env` before the first start.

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

Files: logs in `.runtime/logs`, process ids in `.runtime/pids`, DataMine's data (H2) and its keys
(`datamine.keys`) in `.runtime/data`. Delete `.runtime/data` (while stopped) to start from scratch.
`DATAMINE_RUNTIME_DIR` moves the whole folder.

**Settings.** Copy [.env.example](../.env.example) to `.env` and fill in what you need; the scripts and Docker
Compose both read it. Nothing is required: DataMine makes its own secrets on the first start
([Secrets and keys](#secrets-and-keys)). All settings: [README](../README.md#settings).

**DataMine's own data on PostgreSQL** instead of H2 (for a shared setup): create four databases
(`datamine_auth`, `datamine_connections`, `datamine_schema`, `datamine_migrations`), then start with

```bash
export SPRING_PROFILES_ACTIVE=postgres DATAMINE_DB_USER=datamine DATAMINE_DB_PASSWORD=...
export DATAMINE_AUTH_DB_URL=jdbc:postgresql://dbhost:5432/datamine_auth          # and the other three:
export DATAMINE_CONNECTION_DB_URL=... DATAMINE_SCHEMA_DB_URL=... DATAMINE_MIGRATION_DB_URL=...
scripts/start.sh
```

**By hand**, without the scripts: `cd backend && ./mvnw -DskipTests package`, then
`java -jar <module>/target/<module>-1.1.0.jar` for discovery-server first, then auth-service,
connection-service, schema-service, migration-service and api-gateway; and `cd frontend && npm start` for the UI
(development server with live reload, forwards `/api` to the gateway).

## C. Docker Compose

```bash
cp .env.example .env               # optional: your own settings
docker compose up -d --build       # first time: builds six service images and the UI (about 5 minutes)
docker compose ps                  # wait until everything is "healthy"
```

Open **http://localhost:4200**, sign in as **admin / Admin@123** and choose a password of your own (or set
`DATAMINE_ADMIN_PASSWORD` in `.env` before the first start).

[compose.yml](../compose.yml) runs the six services, the UI (nginx, which also forwards `/api` to the gateway) and
a PostgreSQL for DataMine's own data (volume `platform-data`). The installation's keys are in the volume
`platform-keys`, made on the first start and shared by the gateway and the services. Published ports: 4200 (UI),
8080 (gateway), 8761 (Eureka); change them in `.env`.

| Task | Command |
|---|---|
| Logs of one service | `docker compose logs -f migration-service` |
| Update after `git pull` | `docker compose up -d --build` |
| Stop (keep data) / start again | `docker compose down` / `docker compose up -d` |
| Delete everything, data and keys included | `docker compose down -v` |

**Reaching your databases from the containers.** Inside a container `localhost` is the container itself. For a
database on the same machine use the host `host.docker.internal` (it works on Linux too: compose.yml maps it).
Databases elsewhere are reached by their usual name or address.

**Linux:** if `docker` says "permission denied", add yourself to the docker group once:
`sudo usermod -aG docker $USER`, then sign out and in again.

## Secrets and keys

DataMine has three secrets: the **JWT secret** signs sign-in tokens and session cookies, the **internal key** lets
the services call each other (and the gateway ask auth-service about sign-in sessions), and the **encryption key** encrypts saved database passwords and webhook addresses and secrets
(AES-256-GCM). Every service and the gateway need the same values. For each one, the first of these wins:

1. its environment variable: `DATAMINE_JWT_SECRET`, `DATAMINE_INTERNAL_KEY`, `DATAMINE_ENCRYPTION_KEY`;
2. a file named by the same variable with `_FILE` added, such as `DATAMINE_JWT_SECRET_FILE=/run/secrets/jwt`
   (Docker and Kubernetes secrets);
3. the installation's **key file**, `datamine.keys` in the data folder (`.runtime/data` with the scripts, the
   volume `platform-keys` in Docker; `DATAMINE_KEY_FILE` moves it). The first service to start makes it with
   random values, readable by its owner only, and the others read it. So nothing needs to be set, and two
   installations never share a key.

DataMine 1.1's development values (`dev-only-…`) are refused, and so are a JWT secret under 32 characters and an
internal or encryption key under 16: the service stops and its log says where the value came from and what to
do. Each service logs where its secrets came from, never the values.

**Keep the key file with the data.** Without its encryption key, saved passwords and webhooks cannot be read:
back it up whenever you back up the data (see [Upgrading](#upgrading)), and keep the copy private.

**Changing the encryption key.** Every encrypted value records the id of the key that encrypted it, so the key can
change without losing anything:

1. Make a new key: `openssl rand -base64 32`.
2. In the key file, move the value of `encryption-key` to `encryption-old-keys` (separate several with commas) and
   put the new key in `encryption-key`. With variables instead: set `DATAMINE_ENCRYPTION_KEY` to the new key and
   `DATAMINE_ENCRYPTION_OLD_KEYS` to the old one (a key file's own key counts as an old key by itself).
3. Restart DataMine. connection-service and migration-service move every saved value to the new key at start.
4. Settings, System, "Encryption keys" shows how many connections and webhooks are on the current key and on an
   older one; "Re-encrypt now" moves what is left. When nothing is on an older key, remove the old keys.

A value saved with a key DataMine no longer has cannot be read: Settings, System names the connections and webhooks
concerned. Add that key to the old keys and restart, or enter those passwords and addresses again.

Changing the **JWT secret** (in the key file or the variable, then restart everything) signs everyone out.
Changing the **internal key** needs a restart of every service and the gateway.

## Sign-in sessions

Signing in gives two things: a **token** for 15 minutes, which the UI keeps in memory only and sends with each
request, and a **session cookie**, `datamine_session`, which gets the next token. No script in the page can read
either: the cookie is HttpOnly, SameSite=Strict and sent only to `/api/auth`. The UI renews its token a minute
before it ends, so you stay signed in while you work, across reloads and tabs. Each renewal gives a new cookie too.

A session ends:

* when you sign out (in one tab, and the other tabs of that browser with it);
* after 8 hours without use, and a day after signing in, whatever happens (`DATAMINE_SESSION_IDLE`,
  `DATAMINE_SESSION_MAX`);
* when you sign out of it on your profile ("Where you're signed in"), or change your password (your other
  sessions end);
* when an administrator disables or deletes you, sets a new password for you, or uses "Sign out everywhere" on the
  Users page;
* when a cookie that was already replaced is used again, after the 30 seconds two tabs renewing at once may take:
  someone has a copy of it. The audit trail records `SESSION_REUSE`.

A new role or a role's changed permissions make the tokens from before too old: the UI renews its token and goes
on with the new permissions. The gateway asks auth-service about a session at most every 30 seconds
(`datamine.gateway.session-check`), so the token of an ended session stops working within that time, and renewing
stops at once.

**API clients** (scripts, curl) sign in the same way: keep the cookie and `POST /api/auth/refresh` with it for the
next token, or sign in again ([README](../README.md#using-the-api), [API.md](API.md#sessions-and-tokens-12)).

**Behind HTTPS.** The cookie is `Secure` when the request reached DataMine over HTTPS (`DATAMINE_COOKIE_SECURE=auto`).
When HTTPS ends at a proxy or load balancer in front of DataMine's own nginx, set `DATAMINE_COOKIE_SECURE=always`.
Over plain HTTP from another machine, leave it at `auto`: browsers drop a `Secure` cookie that comes over HTTP, and
every reload would sign you out.

## Passwords and sign-in protection

**Passwords someone else chose** must be replaced at the next sign-in: the first administrator's built-in
`Admin@123`, and every password an administrator gives (a new user, "Reset password"). Until then DataMine shows
only "Choose your password", and the API refuses everything else. The Users page marks those users "New password".
To give the first administrator a password of your own from the start, set `DATAMINE_ADMIN_PASSWORD` before the
first start. A password you choose yourself must differ from your last five.

**Wrong passwords slow sign-in down** for that user name from that address only: the first 3 in a row are free,
then each attempt waits longer (1, 2, 4… seconds, up to 15 minutes). The right password ends the waits, and so
does a new password from an administrator; while they last, the Users page marks the user "Slowed". Nobody is
locked out by someone else's guesses: from other addresses the user signs in as usual. Each wrong password is in the
audit trail, with how many came in a row.

**The gateway limits** sign-in attempts per address and requests per user, a minute at a time. Above that the
answer is `429` with the seconds to wait, and the UI says "Slow down".

| Setting | Default | What it does |
|---|---|---|
| `DATAMINE_ADMIN_PASSWORD` | `Admin@123` | The first administrator's password (first start only) |
| `DATAMINE_SIGN_IN_FREE_TRIES` | `3` | Wrong passwords in a row from one address before sign-in waits |
| `DATAMINE_SIGN_IN_WAIT_MAX` | `15m` | The longest wait |
| `DATAMINE_SIGN_IN_LIMIT` | `20` | Sign-in attempts a minute per address at the gateway (`0`: no limit) |
| `DATAMINE_REQUEST_LIMIT` | `1200` | Other requests a minute per user, or per address before signing in (`0`: no limit) |
| `DATAMINE_PROXY_HOPS` | `1` | Proxies in front of the gateway that report the browser's address |

**Which address.** The waits and limits go by the browser's address, as the proxy in front of the gateway reports
it in `X-Forwarded-For`: the UI's nginx, or `scripts/serve-ui.mjs`. The gateway believes that only from this
machine and private networks, and takes the address the outermost of the last `DATAMINE_PROXY_HOPS` proxies saw:
with a load balancer in front of DataMine's nginx, set `2`; with nothing in front of the gateway, `0`. On a shared
network, let people reach DataMine through the UI's address only: a program that reaches the gateway's port (8080)
or a service's port directly from a private network can claim any address. Docker publishes the gateway's port on
this machine only (`127.0.0.1:8080`; the UI's address serves `/api` too); with the scripts, close ports 8080–8084
and 8761 in the firewall.

## Encryption in transit

Out of the box DataMine answers plain HTTP. On a network other people share, turn on HTTPS, so that passwords,
sign-in tokens and saved database passwords never cross it unencrypted.

**HTTPS at the UI's address.** Set `DATAMINE_TLS=on` (in `.env` or the environment) and start DataMine. The UI's
port then answers HTTPS, and plain HTTP sent to it is redirected: open `https://localhost:4200`. In Docker the UI's
nginx does this; with the scripts, `scripts/serve-ui.mjs`. The certificate is:

- **Your own**, best for a server people use. Docker: put `tls.crt` (followed by any intermediate certificates) and
  `tls.key` in `docker/tls`, or set `DATAMINE_TLS_CERTS` to their folder, and let user 101 read the key
  ([docker/tls/README.md](../docker/tls/README.md)). The scripts: set `DATAMINE_TLS_CERT` and `DATAMINE_TLS_KEY` to
  the two PEM files.
- **Made by DataMine**, without one of yours. The services make a certificate for the names in `DATAMINE_TLS_HOSTS`
  (by default `localhost,127.0.0.1`; list every name and address people open DataMine at, such as
  `datamine.example.com,10.0.0.5`), signed by the installation's own certificate authority. Browsers warn until they
  trust that authority: import its `ca.crt` as a trusted certificate authority. Docker:
  `docker compose cp api-gateway:/app/tls/ca.crt datamine-ca.crt`; the scripts: `.runtime/data/tls/ca.crt`. The
  authority lasts 10 years and the certificate 825 days. Each is made again at a start when its end is near (60
  days; for the authority a year), and the certificate when `DATAMINE_TLS_HOSTS` changes; restart the UI then.

**Between the services (Docker).** `DATAMINE_INTERNAL_TLS=on` makes every service answer HTTPS only, with a
certificate from the same authority, and the UI's nginx, the gateway and the services check each other's
certificates against it. The service registry (Eureka, 8761) stays plain HTTP: it carries the services' addresses,
no credentials. DataMine's own PostgreSQL in Docker checks passwords without receiving them (SCRAM). With the
scripts every service runs on one computer and they talk over its loopback interface, which no network reaches: the
scripts do not use this setting.

CI starts DataMine in Docker with both settings on and records all the traffic while the tests sign in, renew and end
sessions, change passwords and copy data. The recording has none of the administrator's password, the tokens, the
session cookie, the services' internal key or the saved database password.

**Security headers.** Each page of the UI tells the browser to run scripts only from DataMine itself (a
Content-Security-Policy: no inline script, no code from other sites), never to show DataMine inside another site's
frame, not to tell other sites which DataMine page linked to them, and to give pages no camera, microphone or
location. API answers are data that nothing may run or frame, and are never stored. Over HTTPS at a name other
than this computer's own (`localhost`), the browser is told to use only HTTPS for that name for a year
(Strict-Transport-Security): once you turn HTTPS on for a name, keep it on.

| Setting | Default | What it does |
|---|---|---|
| `DATAMINE_TLS` | `off` | HTTPS at the UI's address |
| `DATAMINE_TLS_HOSTS` | `localhost,127.0.0.1` | The names and addresses in the certificate DataMine makes |
| `DATAMINE_TLS_CERTS` | `./docker/tls` | Docker: the folder with your `tls.crt` and `tls.key` |
| `DATAMINE_TLS_CERT`, `DATAMINE_TLS_KEY` | (none) | The scripts: your certificate and its key (PEM files) |
| `DATAMINE_INTERNAL_TLS` | `off` | Docker: HTTPS between the services |
| `DATAMINE_INTERNAL_TLS_HOSTS` | (none) | More names for the services' certificate, for services run outside `compose.yml` |
| `DATAMINE_TLS_DIR` | `tls` in the data folder (Docker: `/app/tls`, the `platform-tls` volume) | Where the certificates DataMine makes are kept |

With HTTPS on, set `DATAMINE_PUBLIC_URL` to the `https://` address, for the links in Slack, Teams and webhook
messages. Behind a load balancer of your own that ends HTTPS, leave `DATAMINE_TLS` off and set
`DATAMINE_COOKIE_SECURE=always` and `DATAMINE_PROXY_HOPS=2`; the balancer sends Strict-Transport-Security.

## Retention and archive

Without limits DataMine's own databases only grow: every sign-in, query and copied table leaves a record. Each
service therefore removes the records older than their setting allows, each night at 03:30 (`DATAMINE_CLEANUP_AT`;
`off` for none) and 10 minutes after it starts, and writes them to an archive first.

| Records | Setting | Kept | Service |
|---|---|---|---|
| The audit trail | `DATAMINE_KEEP_AUDIT` | 365 days | auth |
| The SQL workspace's history (each query run) | `DATAMINE_KEEP_QUERIES` | 90 days | connection |
| Schema sync history, with each sync's statements | `DATAMINE_KEEP_RUNS` | 365 days | schema |
| Migration logs | `DATAMINE_KEEP_LOGS` | 90 days | migration |
| Runs and data compares (each migration keeps its last run) | `DATAMINE_KEEP_RUNS` | 365 days | migration |
| Spring Batch's records of finished jobs (not one a migration still points to) | `DATAMINE_KEEP_BATCH` | 30 days | migration |
| Webhook deliveries that ended (delivered or failed) | `DATAMINE_KEEP_DELIVERIES` | 30 days | migration |
| Notifications | `DATAMINE_KEEP_NOTIFICATIONS` | 90 days | migration |

A value is days (`365` or `365d`), hours (`12h`), minutes (`30m`), or `forever`. Connections, migrations, schedules,
saved queries, rules, users, roles and webhooks are never removed by a clean-up; sign-in sessions end by themselves
([Sign-in sessions](#sign-in-sessions)). The time is the machine's time zone; in Docker the containers' `TZ` (UTC
when unset).

**The archive.** The removed records go to a gzip file of JSON lines, one record a line with its table
(`{"table":"audit_event","row":{"id":1,…}}`), in `<archive>/<service>/<rule>-<date>-<time>.jsonl.gz`, which only
DataMine's user may read. With the scripts the archive is `.runtime/data/archive` (`DATAMINE_ARCHIVE_DIR`), in Docker
the `platform-archive` volume; backups collect it in `backups/archive`. Read one with `zcat file.jsonl.gz | head`, or
any program that opens gzip files. `DATAMINE_ARCHIVE=off` removes without archiving.

**Settings > System** shows each service's rules, how long each keeps, what the last clean-up removed and when the
next one runs; **Clean up now** runs one at once (permission `SYSTEM_MONITOR`). A clean-up removes in batches (500
records, 100 with their children), each in a transaction of its own, so the services go on working meanwhile; a
service runs one clean-up at a time. Each one that removed something is in the audit trail (`RETENTION_CLEANUP`).

## Backups and restore

A backup is a folder `datamine-<date>-<time>` in `backups` (`DATAMINE_BACKUP_DIR`): DataMine's four databases, its key
file `datamine.keys` and a `README.txt`. The newest 7 are kept (`DATAMINE_BACKUP_KEEP`). The key file decrypts the
saved database passwords and webhooks: whoever has a backup has them, so keep backups where only you can read them
(the folders are made readable by their owner only).

**With the scripts**, while DataMine runs: `scripts/backup.sh` (Windows: `.\scripts\backup.ps1`). Each service
writes a copy of its database as one moment saw it, so nothing stops and nobody waits, and the key file goes beside
them. `scripts/backup.sh --list` (`-List`) shows the backups. Each night, with cron:
`30 2 * * * /path/to/DataMine/scripts/backup.sh >> /tmp/datamine-backup.log 2>&1`; on Windows, with Task Scheduler:
`schtasks /Create /TN "DataMine backup" /SC DAILY /ST 02:30 /TR "powershell -ExecutionPolicy Bypass -File
C:\path\to\DataMine\scripts\backup.ps1"`.

To restore, stop DataMine (`scripts/stop.sh`), then `scripts/restore.sh latest` or
`scripts/restore.sh backups/datamine-20261221-023000` (Windows: `.\scripts\restore.ps1 latest`), and start it. The
backup's files are copied in first; only then does what was in the data folder move to
`.runtime/data/before-restore-<date>-<time>`, which is never deleted.

**With Docker**, the `backup` service of `compose.yml` makes one each night at 02:30 (`DATAMINE_BACKUP_AT`, in `TZ`;
`off` for none): `pg_dump` of the four databases, the key file, and the archive into `backups/archive`. The files
belong to whoever owns `backups` (on Linux, the person who cloned DataMine). One now:
`docker compose exec backup sh /datamine/backup.sh now`; the list: `… backup.sh list`.

To restore on the same machine:

```bash
docker compose stop ui api-gateway auth-service connection-service schema-service migration-service
docker compose exec backup sh /datamine/backup.sh restore latest      # or the backup's folder name
docker compose up -d
```

On a new machine (DataMine cloned, the backup copied into `backups`), or after `docker compose down -v`:

```bash
docker compose up -d --wait platform-db backup
docker compose exec backup sh /datamine/backup.sh restore latest
docker compose up -d --wait
```

The restore makes each database anew (`dropdb`, `createdb`, `pg_restore`), so no table a later version added stays
behind, and puts the key file back. On a new machine the services make new certificates for HTTPS: browsers must
then trust the new `ca.crt` ([Encryption in transit](#encryption-in-transit)). A backup of an older version is brought
up to date when the services start ([Upgrading](#upgrading)).

Backups of the scripts (H2 files) and of Docker (PostgreSQL dumps) do not mix: each restores where it was made. CI
makes a backup on every push, on Linux, macOS, Windows and in Docker (where every volume is deleted before the
restore), and checks that what came before the backup is back and what came after is not. Try a restore yourself
once, too.

## Observability

DataMine tells how it is doing in three ways (logs, metrics, traces), and the trace id of a request leads from one to
the others.

**The reference.** Every answer of the API carries the trace id of its request in the `X-Trace-Id` header, and an
error's body in `traceId` ([API](API.md#errors)). When something fails on the server, the UI shows it as the error's
**reference**, with a button to copy it, and each run in a migration's history has the reference of the request that
started it. Whoever runs DataMine finds the request with it in the logs and in the traces. A request that comes with a
W3C `traceparent` header (from a tool of your own) is continued in that trace.

**Logs.** Each line names its service, the trace id and the span id (`[migration-service,4bf92f35…,00f067aa…]`).
`DATAMINE_LOG_FORMAT=json` writes JSON lines instead (Elastic Common Schema, with `traceId` and `spanId`), for Loki,
Elasticsearch, Splunk or any tool that reads them; `logstash` and `gelf` are the other formats, `text` the default.

**Metrics.** Each service serves its metrics for Prometheus at `/actuator/prometheus`, only to whoever sends the
metrics token: `Authorization: Bearer <DATAMINE_METRICS_TOKEN>`. Make one with `openssl rand -hex 32` (16 characters
at least) and put it in `.env`; without it the metrics are not served (404), and a sign-in token is never accepted
there. The ports: discovery 8761, gateway 8080, auth 8081, connection 8082, schema 8083, migration 8084 (with the
scripts, on this computer). Each metric names its service in `application`. Beside the JVM, HTTP and connection pool
metrics, DataMine's own:

| Metric | What |
|---|---|
| `datamine_migration_runs_total{outcome, trigger}` | Runs that ended (each attempt): completed, completed_with_warnings, stopped or failed; started by hand (manual) or by a schedule |
| `datamine_migrations{status}` | Migrations in each status |
| `datamine_rows_copied_total{source, target}` | Rows written to target databases, by engine |
| `datamine_db_seconds{db_system, db_operation, error}` | Calls to the databases DataMine migrates and queries (not its own): connecting, reading, writing, changing tables |
| `datamine_compares_total{outcome}`, `datamine_compare_differences_total` | Data compares, and the differences they found |
| `datamine_queries_total{outcome, db_system}` | SQL workspace queries |
| `datamine_schema_applies_total{outcome}` | Schema syncs applied |
| `datamine_webhook_attempts_total{outcome}` | Attempts to deliver webhook messages: delivered, retrying or failed |
| `datamine_sign_in_failures_total{reason}` | Refused sign-ins: wrong_password, unknown_user, disabled, waiting |
| `datamine_retention_removed_total{rule}` | Records the clean-ups removed |

**Traces.** With `DATAMINE_OTLP_ENDPOINT` set to an OpenTelemetry collector (OTLP over HTTP, `http://collector:4318`),
the gateway and the services send a trace of each request: the gateway, the service, its calls to other services, a
migration's job and steps in the background, and each call to a database (connect, select, insert…, with the
statement for migrations and schema syncs; never with the SQL workspace's queries, whose values may be private).
`DATAMINE_TRACE_SAMPLING` is the share of requests traced (1.0: all). Without an endpoint the trace ids are made and
shown all the same; nothing is sent.

**With Docker: Prometheus, Grafana and Jaeger.** `compose.observability.yml` adds them:

```bash
openssl rand -hex 32        # into .env: DATAMINE_METRICS_TOKEN=…
docker compose -f compose.yml -f compose.observability.yml up -d --build
```

| | Address | |
|---|---|---|
| Grafana | http://localhost:3000 | `admin` and `DATAMINE_GRAFANA_PASSWORD` (with the default, `admin`, Grafana asks for a new password at the first sign-in). The DataMine dashboard: the services, the alerts firing, requests, errors, answer times, migrations, rows copied, database calls, sign-ins, webhooks, memory |
| Jaeger | http://localhost:16686 | The traces: paste a reference in the search box at the top. Grafana shows one too (Explore, Jaeger, TraceID); searching for traces is on Jaeger's page |
| Prometheus | http://localhost:9090 | The metrics, and the alerts |

The three are on this computer only (`DATAMINE_GRAFANA_PORT`, `DATAMINE_JAEGER_PORT`, `DATAMINE_PROMETHEUS_PORT`, like
`DATAMINE_GATEWAY_PORT`). `COMPOSE_FILE=compose.yml:compose.observability.yml` in `.env` (with `;` on Windows) makes
every `docker compose` command use both files. Prometheus keeps 15 days (`DATAMINE_METRICS_KEEP`); Jaeger keeps the
traces in memory, until it restarts. With `DATAMINE_INTERNAL_TLS=on` Prometheus reads the services over HTTPS, checking
them against the installation's certificate authority, and does not read the registry, which answers HTTP only: the
token never travels unencrypted.

The alerts (`docker/observability/prometheus/alerts.yml`):

| Alert | When |
|---|---|
| `DataMineServiceDown` | Prometheus has not been able to read a service for a minute |
| `DataMineMigrationFailed` | A migration run failed in the last 10 minutes |
| `DataMineServerErrors` | More than 5% of a service's requests have failed with a server error for 5 minutes |
| `DataMineSignInFailures` | More than 50 wrong passwords or unknown users in 15 minutes |
| `DataMineWebhooksFailing` | A webhook message was given up in the last 30 minutes |

They show in Prometheus and on the dashboard. To be told by mail, Slack or a pager, add an Alertmanager and an
`alerting:` section to the configuration that `docker/observability/prometheus/start.sh` writes.

**Your own tools.** Prometheus elsewhere: a scrape job with `metrics_path: /actuator/prometheus` and
`authorization: { credentials_file: <a file with the token> }`, over HTTPS with `ca.crt` when the services use it.
Traces: `DATAMINE_OTLP_ENDPOINT` to your collector, or to Tempo, Jaeger, Honeycomb, Datadog… (OTLP over HTTP). Logs:
`DATAMINE_LOG_FORMAT=json` and your log shipper.

CI checks on every push, with the scripts (JSON logs) and in Docker, over HTTP and then HTTPS: the metrics only with
the token, the reference in answers and errors, a failed run's reference in its history, its log lines and its trace
(the gateway, migration-service and the failed connection), the alert it raises, and the dashboard's data sources;
and, in a recording of the network, that the token never crosses it unencrypted.

## Upgrading

First **back up DataMine** ([Backups and restore](#backups-and-restore)): `scripts/backup.sh` (Windows:
`.\scripts\backup.ps1`), or with Docker `docker compose exec backup sh /datamine/backup.sh now`. Before 1.2 there is
neither: stop DataMine and copy the folder `.runtime/data` (the key file is in it), or with Docker, while it runs:

```bash
for db in auth connections schema migrations; do
  docker compose exec -T platform-db pg_dump -U datamine -Fc "datamine_$db" > "datamine_$db.dump"
done
docker compose exec -T auth-service cat /app/keys/datamine.keys > datamine.keys && chmod 600 datamine.keys
```

Then `git pull`, and `scripts/start.sh --build` (Windows: `.\scripts\start.ps1 -Build`) or
`docker compose up -d --build`.

Each service brings its own database up to date when it starts. It runs, in order, the numbered scripts it has
not run yet (Flyway), and records each one in the database's table `flyway_schema_history`. A database made by
1.0 or 1.1, before these scripts, is recorded as version 0 first; the first script then adds what it lacks and
leaves what it has. A service whose tables do not match its code does not start: its log says "The tables of
… do not match this version of DataMine", with the table and the column.

To go back to an earlier version, restore the backup with DataMine's services stopped: `scripts/restore.sh`, the
backup service's `restore`, or the copied folder put back. For the dumps above, for each database
`docker compose exec -T platform-db pg_restore -U datamine --clean --if-exists -d datamine_<name> <
datamine_<name>.dump`, and the keys with `docker compose exec -T auth-service sh -c 'umask 077 && cat >
/app/keys/datamine.keys' < datamine.keys`, then restart the services. A database a newer version has changed is not
meant for an older one.

**From 1.1 to 1.2.** 1.1's development secrets are refused: remove any `dev-only-…` value from `.env` or the
environment (with nothing set, DataMine makes its own keys). Saved passwords and webhooks encrypted with the
development key move to the new key at the first start, and everyone signs in again once. Tokens now last 15
minutes instead of 8 hours: scripts that call the API keep the session cookie and renew with it ([Sign-in
sessions](#sign-in-sessions)). If `.env` still sets `DATAMINE_TOKEN_TTL=8h` from 1.1, remove it: it works, but
short tokens are the point. The gateway now needs the internal key too: the scripts and
`compose.yml` give it the key file; if you set `DATAMINE_INTERNAL_KEY` yourself, give it to the gateway as well.
Signing in with the built-in `Admin@123` now asks for a new password first, as do the passwords administrators
give from now on. No account is locked after wrong passwords any more: sign-in waits at that address instead
([Passwords and sign-in protection](#passwords-and-sign-in-protection)); 1.1's settings
`datamine.auth.max-failed-logins` and `lock-duration` are gone. Scripts that call the API may get `429`: wait the
`Retry-After` seconds and send again. With a load balancer in front of DataMine's nginx, set `DATAMINE_PROXY_HOPS=2`.
Docker now publishes the gateway (8080) and the service registry (8761) on this machine only: set
`DATAMINE_GATEWAY_PORT=8080` to publish the gateway to the network as before. The UI image's nginx site moved to
`frontend/nginx/` (`default.conf` instead of a template), and the image's health check uses port 8081 inside the
container. The UI's page now loads its theme from `theme.js`: a proxy of your own in front of DataMine must pass it
like the other files. HTTPS is new and off until you turn it on ([Encryption in transit](#encryption-in-transit)).
From 10 minutes after the first start, and then each night, records older than their settings allow are archived and
removed: an audit trail older than a year, migration logs older than 90 days, and the rest of
[Retention and archive](#retention-and-archive). To keep everything, set those `DATAMINE_KEEP_…` settings to
`forever` before the upgrade. Docker has a new `backup` service, which writes to `./backups`, a `platform-archive`
volume, and runs its containers in `TZ` (UTC when unset).

**Changing DataMine's tables** (for developers). The tables of auth-, connection-, schema- and
migration-service come only from the scripts in `backend/<service>/src/main/resources/db/migration/`, one
folder per database: `h2` and `postgresql`. Hibernate does not change tables; it checks them at start.

* A change is a new script in both folders, with the next number and the same name, for example
  `V2__saved_query_folder.sql`.
* Never edit a script once it is released: Flyway keeps a checksum of each script it ran and stops the service
  when one has changed.
* Each service's `UpgradeTest` runs every script on databases as 1.0.1 and 1.1.0 left them. Run
  `cd backend && ./mvnw verify` before you commit a script; with `DATAMINE_IT_PG_HOST` (and `_PORT`, `_DB`,
  `_USER`, `_PASSWORD`) set to a PostgreSQL where that user may create databases, the PostgreSQL variants run too.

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
| Backend unit and integration tests (about 300) | `cd backend && ./mvnw verify` (or `scripts/build.sh --tests`) |
| UI unit and component tests (170, a few seconds) | `cd frontend && npm test` (`npm run test:watch` while you work) |
| Backend tests against a real PostgreSQL too | set `DATAMINE_IT_PG_HOST`, `DATAMINE_IT_PG_PORT`, `DATAMINE_IT_PG_DB`, `DATAMINE_IT_PG_USER`, `DATAMINE_IT_PG_PASSWORD` (e.g. the sample: `localhost`, `55432`, `sample`, `datamine`, `DataMine2026`), then `./mvnw verify` |
| Every engine pair through the API | `node tests/cross-engine.mjs` (DataMine and the samples running) |
| Sign-in sessions through the API | `node tests/sessions.mjs` (DataMine running; about a minute) |
| Passwords and sign-in protection | `node tests/passwords.mjs` (DataMine running; about 15 seconds) |
| Security headers, and HTTPS when the address is `https://` | `node tests/headers.mjs` (DataMine running; a few seconds) |
| The clean-ups of old records | `node tests/retention.mjs` (DataMine running; a few seconds) |
| Metrics, trace ids and logs | `DATAMINE_METRICS_TOKEN=… node tests/observability.mjs --logs .runtime/logs` (DataMine started with the same token; `--logs docker --stack` with `compose.observability.yml`) |
| A backup and its restore | `node tests/backup.mjs mark before`, `scripts/backup.sh`, `… mark after`, stop, `scripts/restore.sh latest`, start, `… check before after` ([tests/README.md](../tests/README.md)) |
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
| A service stops: "… is DataMine 1.1's development value" or "… is too short" | Remove that value from `.env` or the environment, so that DataMine uses its key file, or set a longer one (`openssl rand -base64 48`). The message says where the value came from |
| "Enter the password again" on a saved connection | It was saved with an encryption key this installation does not have: add that key to `DATAMINE_ENCRYPTION_OLD_KEYS` and restart, or edit the connection and type the password ([Secrets and keys](#secrets-and-keys)) |
| A webhook's deliveries fail with "cannot be read" | The same for a webhook: add the old key and restart, or edit the webhook, enter its address again and make a new secret |
| Every request answers 503 "auth-service refused the gateway's internal key" | The gateway and auth-service read different internal keys: give the gateway the same `DATAMINE_INTERNAL_KEY`, or the same key file, and restart it |
| A reload signs you out | The browser does not keep the session cookie. `DATAMINE_COOKIE_SECURE=always` over plain HTTP: use `auto`. Or the UI reaches the API at another site: open the UI's own address, which passes `/api` to the gateway (the scripts, Docker and `npm start` do) |
| "Your session has ended" | Someone signed you out (an administrator, your other sign-in, a new password), the session was unused for 8 hours or is a day old, or its cookie was used twice (see the audit trail: `SESSION_REUSE`). Sign in again |
| After signing in, only "Choose your password" shows | Someone else chose your password (an administrator, or it is the built-in `Admin@123`): choose your own to go on. Forgot the one you were given? "Sign out instead", and ask an administrator for a new one |
| "Too many wrong passwords. Wait …" | Wrong passwords were typed for that name from your address. Wait, or have an administrator set a new password (Users, "Reset password"), which ends the waits. Other addresses are not slowed |
| "Too many sign-in attempts from your address" or "Too many requests" (429) | The gateway's limits a minute (`DATAMINE_SIGN_IN_LIMIT`, `DATAMINE_REQUEST_LIMIT`). When everyone seems to share one address, see the next row |
| The audit trail shows one address for everyone (a proxy's), and their sign-ins wait together | A load balancer or proxy in front of DataMine's nginx: set `DATAMINE_PROXY_HOPS=2` on the gateway (one more for each proxy that adds to `X-Forwarded-For`), and restart it |
| A test stops: "admin still has DataMine's built-in password" | Sign in once and choose a password, then run the tests with `DATAMINE_ADMIN_PASSWORD` set to it; or start a new DataMine with `DATAMINE_ADMIN_PASSWORD` set |
| Every request answers 401 after a restart, or Settings, System shows "Two different encryption keys" | The gateway and the services do not read the same secrets: give them the same `DATAMINE_DATA_DIR` or `DATAMINE_KEY_FILE` (the scripts do), or the same variables |
| A webhook address is refused: "on a private or local network" | Webhooks may only reach public addresses. For a receiver inside your network, list its host or range in `DATAMINE_WEBHOOK_ALLOWED_HOSTS` (for example `hooks.corp.example,10.20.0.0/16`) and restart migration-service |
| Links in Slack or Teams messages point to `localhost` | Set `DATAMINE_PUBLIC_URL` to the address people open DataMine at |
| The browser warns about the certificate: "not private", `NET::ERR_CERT_AUTHORITY_INVALID` | The certificate DataMine made is signed by the installation's own authority: import `ca.crt` into the browser or the system as a trusted authority ([Encryption in transit](#encryption-in-transit)), or use a certificate of your own |
| The browser says the certificate is for another name (`ERR_CERT_COMMON_NAME_INVALID`) | Add the name or address you open DataMine at to `DATAMINE_TLS_HOSTS` and restart DataMine (Docker: `docker compose up -d`) |
| Docker: the UI stops with "HTTPS needs …, which this container cannot read" | Your `tls.key` in `docker/tls`: let user 101 read it (`sudo chown 101:101 docker/tls/tls.key`). No certificate of yours: the services make one when they start with `DATAMINE_TLS=on`, which `compose.yml` passes them from `.env` |
| The scripts: the UI stops with "HTTPS needs a certificate" | Set `DATAMINE_TLS_CERT` and `DATAMINE_TLS_KEY`, or keep `DATAMINE_TLS=on` for the services too: they make one at their start (`scripts/start.sh` starts them first) |
| HTTPS is off again, but the browser still opens `https://` | The browser was told to use only HTTPS for that name (Strict-Transport-Security), for a year. Turn HTTPS back on, or remove the name in the browser's settings (Chrome: `chrome://net-internals/#hsts`) |
| Docker: a program elsewhere cannot reach the gateway at port 8080 any more | From 1.2 Docker publishes it on this machine only. Use the UI's address (`/api`), or set `DATAMINE_GATEWAY_PORT=8080` |
| Docker: "permission denied ... docker.sock" (Linux) | `sudo usermod -aG docker $USER`, then sign out and in |
| Docker: a sample database stays "starting" | Oracle and SQL Server need 1 to 3 minutes, Db2 5 to 10 (`docker compose -f compose.samples.yml logs -f db2`). SQL Server needs 2 GB of memory for itself |
| Little disk space | A first build needs about 1.5 GB: Maven's files (`~/.m2`, move with `MAVEN_ARGS=-Dmaven.repo.local=/elsewhere`), `frontend/node_modules`, the jars. `DATAMINE_RUNTIME_DIR` moves logs and data |
| Little memory | The six services need about 2 GB together (heaps are capped in the scripts); add `DATAMINE_JAVA_OPTS` to change them |
| Start over completely | `scripts/stop.sh`, delete `.runtime/`, `scripts/start.sh` (Docker: `docker compose down -v`) |
| Windows: "running scripts is disabled on this system" | `Set-ExecutionPolicy -Scope CurrentUser RemoteSigned` once, or `powershell -ExecutionPolicy Bypass -File .\scripts\start.ps1` |
| Windows: `npm ci` fails with "path too long" | `git config --global core.longpaths true`, and keep the project in a short folder such as `C:\dev\DataMine` |
| Windows: the services stop when you close the PowerShell window that started them | Leave that window open (minimised is fine), or use Docker (way C) |
| A `.ps1` script fails | The manual steps work on every system: section B, "By hand" (`backend\mvnw.cmd -DskipTests package`, then `java -jar ...` per service, and `npm start` in `frontend`) |
| macOS: `java` or `node` not found after installing | Open a new Terminal; for Homebrew's `node@24` add it to PATH as shown in "Install the tools" |
| macOS: `brew install` compiles for a long time | An Intel Mac: Homebrew builds from source there. Use the Intel Mac steps in "Install the tools" (nvm, Postgres.app) |
| macOS / Linux: "permission denied" when running a script | The execute bit was lost (for example with a ZIP download instead of `git clone`): `chmod +x scripts/*.sh backend/mvnw`, or run it as `bash scripts/start.sh` |

# DataMine UI (Angular 22)

The browser app for DataMine: connections, explorer, schema sync, type mappings, migrations with a transform
editor, and the admin area. It talks only to the API gateway (`/api/**`), as described in [`docs/API.md`](../docs/API.md).

## Run it

Needs Node.js 24 LTS (22.22+ also works).

```bash
cd frontend
npm ci                 # install the pinned packages
npm start              # http://localhost:4200 — the dev server forwards /api to the gateway on :8080
npm run start:mock     # demo mode: no backend at all, believable fake data inside the browser
npm run build          # production build → dist/datamine-ui/browser
npm run build:mock     # the demo as static files (e.g. to show it anywhere)
npm test               # the unit and component tests, once (npm run test:watch: again on every change)
npm run format         # Prettier; npm run format:check only checks
```

* **Real backend**: `scripts/start.sh` (Windows `scripts\start.ps1`) builds this app and serves the bundle on
  :4200 together with the six services (`scripts/serve-ui.mjs`, like nginx in Docker: `/api` goes to the gateway).
  For work on the UI, `scripts/start.sh --dev-ui`, or start the services with `--no-ui` and run `npm start` here
  (live reload). Sign in as `admin` / `Admin@123` and choose a password of your own (or use the one
  `DATAMINE_ADMIN_PASSWORD` gave on the first start).
  With the development server, open the app at `http://localhost:4200` or `http://127.0.0.1:4200`: the gateway
  only accepts calls from the addresses in `DATAMINE_CORS_ORIGINS`.
* **Docker**: [Dockerfile](Dockerfile) builds the bundle and serves it with nginx ([nginx/](nginx): the site, the
  security headers, and the start script that sets up HTTP or HTTPS),
  which forwards `/api` to `DATAMINE_GATEWAY_URL`.
* **Demo mode**: sign in as `admin` / `Admin@123`. Other demo users (`maya` data engineer, `omar` operator,
  `lena` viewer, password `Demo@1234`) show how roles change the app; `priya` (same password) must first choose a
  password of their own, and the Users page shows where someone's wrong guesses slowed down `sam`'s sign-in. One
  migration runs live for about six minutes; everything you change is kept until the browser tab is closed
  (sessionStorage).

## Screens

| Route | Screen | Permission |
|---|---|---|
| `/login` | Sign in | — |
| `/change-password` | Choose your password: the only page for someone whose password an administrator set (or the built-in one), until they choose their own | — |
| `/` | Overview: greeting with live data-flow scene, KPIs with mini charts, the live migration (per-table progress, speed, time left), a first-run checklist, rows per day, targets, recent migrations, engines and environments, activity timeline, services | `DASHBOARD_VIEW` |
| `/connections` | Connection cards, create/edit drawer with live JDBC URL and "test before save" | `CONNECTION_READ` |
| `/explorer` | Schemas → tables → columns, keys, indexes, sample rows, row count | `CONNECTION_USE` |
| `/schema-sync` | Wizard: source → target → tables → options → plan (per-table SQL, warnings) → apply | `SCHEMA_READ` (apply: `SCHEMA_SYNC`) |
| `/schema-sync/history` | Past applies with every statement | `SCHEMA_READ` |
| `/type-mappings` | Type matrix between two engines, custom mapping rules | `SCHEMA_READ` (rules: `SCHEMA_SYNC`) |
| `/migrations` | All migrations with live progress and filters | `MIGRATION_READ` |
| `/migrations/new` | Wizard with the per-table transform editor and before/after preview | `MIGRATION_RUN` |
| `/migrations/:id` | Live detail: progress ring, per-table status, job log, stop / resume / run again | `MIGRATION_READ` |
| `/admin/users` · `/admin/roles` · `/admin/audit` · `/admin/system` | Users (who must choose a new password, where wrong passwords slowed someone's sign-in), roles & permission matrix, audit trail, service health | `USER_MANAGE` · `ROLE_MANAGE` · `AUDIT_READ` · `SYSTEM_MONITOR` |
| `/profile` | Name, email, theme and accent, password, own permissions, where you are signed in (sign out one or everywhere else) | — |

Menu entries, buttons and routes follow the signed-in user's permissions; the services check them again.
`Ctrl K` (`⌘ K`) opens the command palette.

## Tests

`npm test` runs the unit and component tests: Angular's unit-test builder with Vitest, in Node with jsdom instead
of a browser, in a few seconds. Each `*.spec.ts` sits next to the file it tests, and
[`src/testing/`](src/testing) holds what they share:

* `setup.ts` runs before every test: empty `localStorage` and `sessionStorage`, and a `matchMedia` for jsdom.
* `demo.ts`: `demoBackend()` gives a test the app's HTTP set-up with the demo backend behind it (the one demo mode
  runs on, answering at once) and a router, and sets the demo back to how it starts, so no test sees what another
  changed. (The Angular builder runs Vitest without isolation: test files that share a worker share the demo's
  state, and a machine with few cores, such as CI's, puts several files in one worker.) `signIn('maya')` signs in
  as one of the demo users; `settle(fixture)` waits until the backend has answered and the page shows it.
* `dom.ts`: `type`, `press`, `key` and `text`, to use a component as a person would.
* `profiles.ts`: a user's profile with the permissions a test needs; `tokenFor(user)` builds the answer of a sign-in
  for it, and `signInWith(backend, user)` signs it in through a test's HTTP stand-in (for tests of the sign-in code
  and the guards, with no backend).

Tests use the demo backend wherever a component needs data, so they see what the demo shows: its connections, its
migrations and its users. For answers the demo never gives (a service that is down, values on an older key),
a test replaces one API method with `vi.spyOn`. The browser tests against the real backend are in
[`tests/`](../tests).

## Code layout

```
src/
├── styles/            design system: tokens (dark/light, 5 accents), base, components, forms, animations, utilities
├── environments/      environment.ts (real) / environment.mock.ts; backend.ts / backend.mock.ts (extra interceptors)
├── testing/           what the unit tests share (the specs sit next to the code they test)
└── app/
    ├── core/          models (mirror docs/API.md), API services, auth + guards + error interceptor, theme, formatting
    ├── shared/        UI building blocks: icons, badges, charts, pickers, drawer, dialogs, toasts, SQL viewer, palette;
    │                  fx.ts (rotating headline word, data-flow scene, 3D tilt), spotlight.ts (cards glow under the mouse),
    │                  page-art.ts (the animated art of every page header)
    ├── layout/        the signed-in shell (sidebar, top bar)
    ├── features/      one folder per area: auth, dashboard, connections, explorer, schema, migrations, admin, profile
    └── mock/          the demo backend: sample catalogue, transforms in TypeScript, state, request router
```

Conventions:

* Standalone components, `OnPush`, signals for state, no Zone.js (zoneless change detection).
* Every page is lazy-loaded (`app.routes.ts`); guards check sign-in and permissions.
* Sign-in (`core/auth.service.ts`): the token lives only in memory, never in `localStorage`, so no script in the
  page can take it. Signing in also sets the session cookie (HttpOnly, sent only to `/api/auth`); at start the app
  asks for a token with it (`restore()`, run before the first route), so a reload keeps you signed in. The token
  lasts 15 minutes and is renewed a minute before it ends; a request answered 401 is renewed once and sent again
  (`core/http.ts`), which also picks up permissions changed by an administrator. Signing out in one tab signs out
  the others (a `BroadcastChannel`); a session that ended elsewhere (signed out everywhere, the user disabled)
  shows a message and the sign-in page.
* Server errors are RFC 7807 problems: field errors are shown next to the fields, other errors as toasts
  (`core/http.ts`); background polling uses the `silent()` context so it never raises toasts.
* Live screens poll: migration detail every 2 s while a run is active (logs with `afterId`), lists every 3 s while
  something runs, system health every 15 s. Polling pauses while the tab is hidden.
* The demo backend is swapped in at build time (`fileReplacements` in `angular.json`), so it is not part of the
  production bundle.
* Formatting: Prettier (`.prettierrc`: single quotes, 120 columns); TypeScript and templates are strict.

Motion and effects:

* Animations use CSS (transforms, `offset-path`, opacity), so they cost no JavaScript per frame: the data packets of
  the overview's scene travel along CSS motion paths, charts draw themselves in, numbers count up.
* `prefers-reduced-motion: reduce` switches them off: the global rule in `styles/_base.scss` shortens every CSS
  animation, and the JavaScript-driven ones (rotating word, data packets, tilt, count-up) check
  `prefersReducedMotion()` from `shared/spotlight.ts`.
* The card glow follows the mouse through one passive listener for the whole app (`installSpotlight`), and only
  on devices that can hover. Nothing runs on touch screens.
* Every page header (`header.page-head`, styled in `styles/_components.scss`) is a glass banner; its first child
  `<dm-page-art icon="…" />` adds drifting aurora colours, a floating gradient tile with the page's icon and a large
  faded watermark. The sections of a page, and the first rows of every table, arrive one after another.
* `index.html` shows a small branded splash until the app has started, and applies the saved theme before the
  first paint (no dark flash for light-theme users) with `public/theme.js`.
* **Content-Security-Policy**: nginx and `scripts/serve-ui.mjs` let pages run scripts only from DataMine itself
  (`script-src 'self'`), so `index.html` has no inline script (the theme is a file), and the production build does
  not inline its critical CSS (`inlineCritical: false` in `angular.json`: that adds an inline script). Styles may be
  inline (Angular adds component styles to the page); images and fonts come from DataMine or `data:`. Code that
  needs `eval`, another site's script or font, or a frame would be refused: the browser test fails on any such error.
* Overview polling: every 3 s while a migration is live (stats and the live migration's tables), the clock for
  elapsed time and time left every second. Both pause while the tab is hidden.

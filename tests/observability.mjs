// Observability end to end, through the DataMine API and the services:
//
//   - the metrics: each service serves /actuator/prometheus only with the metrics token (401 without it, with a
//     wrong one, and with a sign-in token), with the service's name on every metric and DataMine's own metrics;
//   - the reference: each answer carries its trace id (X-Trace-Id), an error's body as well (traceId), and a request
//     that comes with a W3C traceparent is continued in the same trace;
//   - a migration that fails (the password of its source connection was changed after it was defined): its run in
//     the history keeps the trace id of the request that started it, the reference shown in the UI;
//   - with --logs <folder> (the scripts' .runtime/logs) or --logs docker (docker compose logs): migration-service's
//     log lines about that run carry the trace id, and are JSON when DATAMINE_LOG_FORMAT=json;
//   - with --stack (compose.observability.yml): Prometheus reads every service and raises DataMineMigrationFailed;
//     Jaeger has the run's trace, with spans of the gateway and of migration-service and the failed connection to
//     the database; Grafana has DataMine's dashboard, both its data sources answer, and it finds the trace by its id.
//
// DataMine must run with DATAMINE_METRICS_TOKEN set, and this script with the same value. The metrics are read at
// DATAMINE_METRICS_AT (addresses separated by commas; by default the six services on this computer, as the scripts
// start them). Everything made here is removed at the end. Needs Node.js 22+ (no npm install) and the PostgreSQL
// sample. Takes about 30 seconds, and up to 2 minutes more with --stack.
//
//   DATAMINE_METRICS_TOKEN=… node tests/observability.mjs [--logs .runtime/logs | --logs docker] [--stack]
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { annotate, Api, API_URL, checker, GATEWAY_URL, SAMPLES, sampleConnections, sleep } from './lib/common.mjs';

const TERMINAL = new Set(['COMPLETED', 'COMPLETED_WITH_WARNINGS', 'FAILED', 'STOPPED']);
const TRACE_ID = /^[0-9a-f]{32}$/;
const run = Date.now().toString(36).slice(-4);
const began = Date.now();
const { check, failures } = checker();

const args = process.argv.slice(2);
const LOGS = args.includes('--logs') ? args[args.indexOf('--logs') + 1] : null;
const STACK = args.includes('--stack');
const TOKEN = process.env.DATAMINE_METRICS_TOKEN ?? '';
const METRICS_AT = (
  process.env.DATAMINE_METRICS_AT ??
  ['http://localhost:8761', GATEWAY_URL, ...[8081, 8082, 8083, 8084].map((p) => `http://localhost:${p}`)].join(',')
)
  .split(',')
  .map((a) => a.trim().replace(/\/$/, ''))
  .filter(Boolean);
const PROMETHEUS = (process.env.PROMETHEUS_URL ?? 'http://localhost:9090').replace(/\/$/, '');
const JAEGER = (process.env.JAEGER_URL ?? 'http://localhost:16686').replace(/\/$/, '');
const GRAFANA = (process.env.GRAFANA_URL ?? 'http://localhost:3000').replace(/\/$/, '');
const GRAFANA_AUTH = `Basic ${Buffer.from(`admin:${process.env.DATAMINE_GRAFANA_PASSWORD || 'admin'}`).toString('base64')}`;

if (!TOKEN) {
  console.log('Set DATAMINE_METRICS_TOKEN to the value DataMine was started with (docs/SETUP.md, Observability).');
  annotate('error', 'Observability', 'DATAMINE_METRICS_TOKEN is not set');
  process.exit(1);
}

/** The first truthy answer of `what`, asked again every `step` ms until `ms` have passed (then the last answer). */
async function until(what, ms, step = 1000) {
  const end = Date.now() + ms;
  for (;;) {
    const answer = await what().catch(() => null);
    if (answer || Date.now() > end) return answer;
    await sleep(step);
  }
}

/** A request with fetch, for its status and headers; the body as JSON when it is JSON. */
async function request(url, headers = {}, method = 'GET', json = undefined) {
  const res = await fetch(url, {
    method,
    headers: json === undefined ? headers : { ...headers, 'Content-Type': 'application/json' },
    body: json === undefined ? undefined : JSON.stringify(json),
  });
  const text = await res.text();
  let body = null;
  try {
    body = JSON.parse(text);
  } catch {
    body = null;
  }
  return { status: res.status, headers: res.headers, text, body };
}

/** A new W3C trace id, and the traceparent header that starts a request in it. */
function newTrace() {
  const hex = (n) =>
    [...crypto.getRandomValues(new Uint8Array(n))].map((b) => b.toString(16).padStart(2, '0')).join('');
  const id = hex(16);
  return { id, traceparent: `00-${id}-${hex(8)}-01` };
}

const api = new Api();
await api.login();
console.log(`DataMine at ${api.base}, signed in.\n\nSample database`);
const [pg] = await sampleConnections(api, ['postgresql'], { required: true });
if (!pg) {
  console.log('\nThe PostgreSQL sample does not answer: scripts/sample-pg.sh start.');
  annotate('error', 'Observability', 'The PostgreSQL sample does not answer');
  process.exit(1);
}

let source;
let migration;
let trace;
try {
  console.log('\nThe metrics, for Prometheus only');
  for (const at of METRICS_AT) {
    const url = `${at}/actuator/prometheus`;
    const none = await request(url);
    if (none.status === 404) {
      check(`${at}: the metrics are served`, false, 'not served: start DataMine with DATAMINE_METRICS_TOKEN set');
      continue;
    }
    const wrong = await request(url, { Authorization: `Bearer ${TOKEN}x` });
    const signIn = await request(url, { Authorization: `Bearer ${api.token}` });
    check(
      `${at}: refused without the metrics token, with a wrong one, and with a sign-in token`,
      none.status === 401 &&
        wrong.status === 401 &&
        signIn.status === 401 &&
        /Bearer/.test(none.headers.get('www-authenticate') ?? ''),
      `${none.status}, ${wrong.status}, ${signIn.status}: ${String(none.body?.detail ?? none.text).slice(0, 120)}`,
    );
    const scrape = await request(url, { Authorization: `Bearer ${TOKEN}` });
    const name = scrape.text.match(/application="([^"]+)"/)?.[1];
    check(
      `${at}: the metrics with the token, named after the service`,
      scrape.status === 200 && Boolean(name) && scrape.text.includes('jvm_memory_used_bytes'),
      `${scrape.status}, ${name ?? 'no application label'}, ${scrape.text.split('\n').length} lines`,
    );
    if (name === 'migration-service') {
      check(
        'migration-service: the migrations by status, and the ended runs from 0',
        scrape.text.includes('datamine_migrations{') &&
          /datamine_migration_runs_total\{[^}]*outcome="failed"/.test(scrape.text),
      );
    }
  }

  console.log('\nThe reference of each answer');
  const me = await request(`${API_URL}/auth/me`, { Authorization: `Bearer ${api.token}` });
  const meId = me.headers.get('x-trace-id') ?? '';
  check('An answer through the UI carries its trace id (X-Trace-Id)', me.status === 200 && TRACE_ID.test(meId), meId);
  const missing = await request(`${API_URL}/migrations/987654321`, { Authorization: `Bearer ${api.token}` });
  const missingId = missing.headers.get('x-trace-id') ?? '';
  check(
    'An error carries it in its body as well (traceId), the same',
    missing.status === 404 && TRACE_ID.test(missingId) && missing.body?.traceId === missingId,
    `${missing.status}: header ${missingId}, body ${missing.body?.traceId}`,
  );
  const given = newTrace();
  const continued = await request(`${GATEWAY_URL}/api/auth/me`, {
    Authorization: `Bearer ${api.token}`,
    traceparent: given.traceparent,
  });
  check(
    'A request that comes with a traceparent is continued in its trace',
    continued.headers.get('x-trace-id') === given.id,
    `${given.id} → ${continued.headers.get('x-trace-id')}`,
  );

  console.log('\nA migration that fails');
  const connection = {
    name: `Observability test ${run}`,
    environment: 'DEV',
    description: 'tests/observability.mjs',
    tags: ['test'],
    ...SAMPLES.postgresql.request,
  };
  source = await api.post('/connections', connection);
  migration = await api.post('/migrations', {
    name: `Observability test ${run}`,
    description: 'tests/observability.mjs',
    sourceConnectionId: source.id,
    sourceSchema: 'shop',
    targetConnectionId: pg.conn.id,
    targetSchema: 'warehouse',
    tables: [{ sourceTable: 'products', targetTable: 'products_observed' }],
    options: { includeIndexes: false, applyForeignKeys: false, parallelism: 1, loadMode: 'TRUNCATE_INSERT' },
  });
  await api.put(`/connections/${source.id}`, { ...connection, password: `not-the-password-${run}` });
  trace = newTrace();
  const start = await request(
    `${GATEWAY_URL}/api/migrations/${migration.id}/start`,
    {
      Authorization: `Bearer ${api.token}`,
      traceparent: trace.traceparent,
    },
    'POST',
  );
  check('Started, in a trace of its own', start.status < 300 && start.headers.get('x-trace-id') === trace.id, trace.id);
  const ended = await until(async () => {
    const m = await api.get(`/migrations/${migration.id}`);
    return TERMINAL.has(m.status) ? m : null;
  }, 120_000);
  check(
    'The run failed: the source refuses the password',
    ended?.status === 'FAILED',
    ended ? `${ended.status}: ${String(ended.errorMessage).slice(0, 120)}` : 'it did not end within 2 minutes',
  );
  const runs = await api.get(`/migrations/${migration.id}/runs`);
  const last = (runs.content ?? runs)[0];
  check(
    'Its run keeps the trace id of the request that started it: the reference to look it up by',
    last?.outcome === 'FAILED' && last?.traceId === trace.id,
    `run ${last?.run}: ${last?.outcome}, ${last?.traceId}`,
  );

  if (LOGS) await logs(trace.id);
  if (STACK) await stack(trace.id);
} finally {
  if (migration) await api.del(`/migrations/${migration.id}`).catch(() => {});
  if (source) await api.del(`/connections/${source.id}`).catch(() => {});
}

/** The log lines of migration-service that carry the trace id. */
async function logs(id) {
  console.log(`\nThe logs (${LOGS})`);
  const read = () => {
    if (LOGS === 'docker') {
      const out = execFileSync('docker', ['compose', 'logs', '--no-color', '--no-log-prefix', 'migration-service'], {
        encoding: 'utf8',
        maxBuffer: 64 * 1024 * 1024,
      });
      return out.split('\n');
    }
    return fs.readFileSync(path.join(LOGS, 'migration-service.log'), 'utf8').split('\n');
  };
  const lines = await until(async () => {
    const found = read().filter((l) => l.includes(id));
    return found.length ? found : null;
  }, 15_000);
  check(
    "migration-service's lines about the run carry its trace id",
    Boolean(lines?.length),
    lines ? `${lines.length} line(s): ${lines.at(-1).slice(0, 160)}` : 'none',
  );
  if (lines?.length && (process.env.DATAMINE_LOG_FORMAT ?? '').toLowerCase() === 'json') {
    const parsed = lines.map((l) => {
      try {
        return JSON.parse(l);
      } catch {
        return null;
      }
    });
    check(
      'As JSON lines (DATAMINE_LOG_FORMAT=json), each with the trace id as a field',
      parsed.every((p) => p && JSON.stringify(p).includes(`"${id}"`)),
      Object.keys(parsed[0] ?? {})
        .join(', ')
        .slice(0, 160),
    );
  }
}

/** Prometheus, Jaeger and Grafana of compose.observability.yml. */
async function stack(id) {
  console.log('\nPrometheus');
  const targets = await until(async () => {
    const t = (await request(`${PROMETHEUS}/api/v1/targets?state=active`)).body?.data?.activeTargets ?? [];
    return t.length >= 5 && t.every((x) => x.health === 'up') ? t : null;
  }, 90_000);
  const seen = targets ?? (await request(`${PROMETHEUS}/api/v1/targets?state=active`)).body?.data?.activeTargets ?? [];
  check(
    'Prometheus reads every service, with the metrics token',
    Boolean(targets),
    seen.map((t) => `${t.labels.instance} ${t.health}${t.lastError ? ` (${t.lastError})` : ''}`).join(', '),
  );
  const alert = await until(
    async () => {
      const alerts = (await request(`${PROMETHEUS}/api/v1/alerts`)).body?.data?.alerts ?? [];
      return alerts.find((a) => a.labels.alertname === 'DataMineMigrationFailed' && a.state === 'firing');
    },
    120_000,
    3000,
  );
  check(
    'The failed run raises the alert DataMineMigrationFailed',
    Boolean(alert),
    alert ? alert.annotations.summary : 'not firing within 2 minutes',
  );

  console.log('\nJaeger');
  const found = await until(
    async () => {
      const t = (await request(`${JAEGER}/api/traces/${id}`)).body?.data?.[0];
      if (!t) return null;
      const services = new Set(t.spans.map((s) => t.processes[s.processID]?.serviceName));
      const failed = t.spans.find(
        (s) =>
          s.operationName === 'connect postgresql' &&
          s.tags.some(
            (g) => (g.key === 'error' && g.value === true) || (g.key === 'otel.status_code' && g.value === 'ERROR'),
          ),
      );
      return services.has('api-gateway') && services.has('migration-service') && failed
        ? { t, services, failed }
        : null;
    },
    60_000,
    2000,
  );
  const any = found?.t ?? (await request(`${JAEGER}/api/traces/${id}`)).body?.data?.[0];
  check(
    "The run's trace: the gateway, migration-service, and the failed connection to the source",
    Boolean(found),
    any
      ? `${any.spans.length} spans: ${[...new Set(any.spans.map((s) => s.operationName))].slice(0, 12).join(', ')}`
      : 'no trace',
  );

  console.log('\nGrafana');
  const healthy = await until(async () => (await request(`${GRAFANA}/api/health`)).status === 200, 60_000);
  const search = await request(`${GRAFANA}/api/search?query=DataMine`, { Authorization: GRAFANA_AUTH });
  check(
    "Grafana has DataMine's dashboard",
    Boolean(healthy) && Array.isArray(search.body) && search.body.some((d) => d.uid === 'datamine'),
    `${search.status}: ${JSON.stringify(search.body).slice(0, 160)}`,
  );
  for (const uid of ['datamine-prometheus', 'datamine-jaeger']) {
    const h = await request(`${GRAFANA}/api/datasources/uid/${uid}/health`, { Authorization: GRAFANA_AUTH });
    check(
      `Its data source ${uid} answers`,
      h.status === 200 && h.body?.status === 'OK',
      `${h.status}: ${h.body?.message}`,
    );
  }
  // what an administrator does with a reference: the trace, found through Grafana by its id
  const now = Date.now();
  const looked = await request(`${GRAFANA}/api/ds/query`, { Authorization: GRAFANA_AUTH }, 'POST', {
    from: String(now - 3_600_000),
    to: String(now + 60_000),
    queries: [{ refId: 'A', datasource: { uid: 'datamine-jaeger', type: 'jaeger' }, query: id }],
  });
  const frame = looked.body?.results?.A?.frames?.[0];
  const spans = frame?.data?.values?.[0]?.length ?? 0;
  check(
    "Grafana finds the run's trace by its reference",
    looked.status === 200 && spans > 0,
    `${looked.status}: ${spans} spans${looked.body?.results?.A?.error ? `, ${looked.body.results.A.error}` : ''}`,
  );
}

const seconds = ((Date.now() - began) / 1000).toFixed(0);
console.log(failures() ? `\n${failures()} check(s) failed (${seconds} s).` : `\nAll checks passed (${seconds} s).`);
process.exit(failures() ? 1 : 0);

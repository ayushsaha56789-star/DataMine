// Schedules end to end, through the DataMine API. Two copies inside the PostgreSQL sample get a schedule due at
// the same minute:
//
//   - one saved by the administrator, a daily time in Asia/Kolkata (UTC+05:30): it must start by itself, as the
//     administrator, copy every row, and show in its run history as started by its schedule;
//   - one saved by an operator who is disabled before it comes due: it must not start, show "did not start" in
//     its history, and be switched off with the reason.
//
// Before that, the rule checks (the preview) and who may save a schedule (a viewer may not). After it, a run by
// hand (numbered after the scheduled one) and the audit trail of the tokens DataMine asked for on the owners'
// behalf. The schedules and users made here are removed at the end; the migrations stay, like those of the other
// tests. Needs Node.js 22+ (no npm install) and the PostgreSQL sample. Takes one to two minutes: schedules come
// due on whole minutes, and DataMine looks for due ones every 15 seconds (DATAMINE_SCHEDULE_POLL).
//
//   node tests/schedules.mjs
import { ADMIN, annotate, Api, checker, EXPECTED_ROWS, sampleConnections, sleep, summary } from './lib/common.mjs';

const TERMINAL = new Set(['COMPLETED', 'COMPLETED_WITH_WARNINGS', 'FAILED', 'STOPPED']);
const ZONE = 'Asia/Kolkata';
const DAY = 86_400_000;
const run = Date.now().toString(36).slice(-4);
const password = `Sched-${run}-2026`;
const began = Date.now();
const { check, failures } = checker();

const api = new Api();
await api.login();
console.log(`DataMine at ${api.base}, signed in.\n\nSample database`);
const [pg] = await sampleConnections(api, ['postgresql'], { required: true });
if (!pg) {
  console.log('\nThe PostgreSQL sample does not answer: scripts/sample-pg.sh start.');
  annotate('error', 'Schedules', 'The PostgreSQL sample does not answer');
  process.exit(1);
}

/** The status and message of a request that must fail (status 200 when it did not). */
async function failure(request) {
  try {
    await request;
    return { status: 200, text: 'it was accepted' };
  } catch (e) {
    return { status: e.status, text: e.message };
  }
}

/** HH:mm of an instant in a time zone. */
const clock = (t, zone) =>
  new Intl.DateTimeFormat('en-GB', { timeZone: zone, hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).format(t);
const gaps = (times) => times.slice(1).map((t, i) => Date.parse(t) - Date.parse(times[i]));

console.log('\nRules (preview)');
const preview = (body) => api.post('/migrations/schedules/preview', body);
const daily = await preview({ kind: 'DAILY', time: '02:00', timeZone: 'Europe/Berlin' });
check(
  'Every day at 02:00 in Berlin: the next five, each at 02:00 there',
  daily.nextRuns.length === 5 && daily.nextRuns.every((t) => /T02:00:00\+0[12]:00$/.test(t)),
  `${daily.description}: ${daily.nextRuns[0]}`,
);
const quarter = await preview({ kind: 'CRON', cron: '*/15 * * * *', timeZone: 'UTC' });
check(
  'A cron rule, every 15 minutes',
  quarter.nextRuns.every((t) => /:(00|15|30|45):00Z$/.test(t)) && gaps(quarter.nextRuns).every((g) => g === 900_000),
  `${quarter.expression}: ${quarter.nextRuns.slice(0, 2).join(', ')}`,
);
const monthEnd = await preview({ kind: 'MONTHLY', time: '23:30', dayOfMonth: -1, timeZone: ZONE });
const lastDay = (t) => {
  const [y, m, d] = t.slice(0, 10).split('-').map(Number);
  return new Date(Date.UTC(y, m - 1, d + 1)).getUTCDate() === 1;
};
check(
  'The last day of every month, in Asia/Kolkata',
  monthEnd.nextRuns.every((t) => lastDay(t) && t.endsWith('T23:30:00+05:30')),
  `${monthEnd.description}: ${monthEnd.nextRuns.slice(0, 3).join(', ')}`,
);
for (const [what, body, text] of [
  ['every second', { kind: 'CRON', cron: '* * * * * *' }, 'at most once a minute'],
  ['30 February', { kind: 'CRON', cron: '0 0 30 2 *' }, 'never comes due'],
  ['every 5 hours', { kind: 'HOURLY', everyHours: 5, minute: 0 }, 'Choose 1, 2, 3, 4, 6, 8 or 12 hours'],
  ['weekly without days', { kind: 'WEEKLY', time: '08:00', days: [] }, 'Choose at least one day'],
  ['an unknown time zone', { kind: 'DAILY', time: '08:00', timeZone: 'Mars/Olympus' }, 'Unknown time zone'],
]) {
  const r = await failure(preview(body));
  check(`Refused: ${what}`, r.status === 400 && r.text.includes(text), r.text.slice(0, 150));
}

const users = [];
const migrations = [];
try {
  console.log('\nWho may schedule');
  const roles = await api.get('/roles');
  async function user(name, role) {
    const username = `${name}-${run}`;
    const u = await api.post('/users', {
      username,
      fullName: `Schedules test ${name}`,
      email: `${username}@example.com`,
      password,
      roleIds: [roles.find((r) => r.name === role).id],
      enabled: true,
    });
    users.push(u);
    const client = new Api();
    await client.login({ username, password });
    return { u, client };
  }
  const operator = await user('sched-op', 'OPERATOR');
  const viewer = await user('sched-view', 'VIEWER');

  const define = async (table) => {
    const m = await api.post('/migrations', {
      name: `${table} on a schedule (schedules test ${run})`,
      description: 'tests/schedules.mjs',
      sourceConnectionId: pg.conn.id,
      sourceSchema: 'shop',
      targetConnectionId: pg.conn.id,
      targetSchema: 'warehouse',
      tables: [{ sourceTable: table, targetTable: `${table}_sched` }],
      options: { includeIndexes: false, applyForeignKeys: false, parallelism: 1, loadMode: 'TRUNCATE_INSERT' },
    });
    migrations.push(m);
    return m;
  };
  const a = await define('customers');
  const b = await define('products');

  const byViewer = await failure(viewer.client.put(`/migrations/${a.id}/schedule`, { kind: 'DAILY', time: '08:00' }));
  check('A viewer may not schedule a migration', byViewer.status === 403, byViewer.text.slice(0, 150));
  check('A viewer sees the schedules', Array.isArray(await viewer.client.get('/migrations/schedules')));

  // Due at the next whole minute, or the one after when it is less than 20 seconds away.
  let due = Math.ceil(Date.now() / 60_000) * 60_000;
  if (due - Date.now() < 20_000) due += 60_000;
  const utc = new Date(due);
  const sa = await api.put(`/migrations/${a.id}/schedule`, {
    enabled: true,
    kind: 'DAILY',
    time: clock(due, ZONE),
    timeZone: ZONE,
  });
  const sb = await operator.client.put(`/migrations/${b.id}/schedule`, {
    enabled: true,
    kind: 'CRON',
    cron: `${utc.getUTCMinutes()} ${utc.getUTCHours()} * * *`,
    timeZone: 'UTC',
  });
  check(
    `Saved: every day at ${clock(due, ZONE)} in ${ZONE}, next at ${utc.toISOString().slice(11, 16)} UTC, as the administrator`,
    Date.parse(sa.nextRunAt) === due && sa.owner === ADMIN.username,
    `${sa.description}; next ${sa.nextRunAt}; owner ${sa.owner}`,
  );
  check(
    'Saved: a cron rule by the operator, due at the same minute',
    Date.parse(sb.nextRunAt) === due && sb.owner === operator.u.username,
    `${sb.description}; next ${sb.nextRunAt}; owner ${sb.owner}`,
  );
  const listed = (await api.get('/migrations/schedules')).filter(
    (i) => i.migrationId === a.id || i.migrationId === b.id,
  );
  check('Both are on the schedules page, switched on', listed.length === 2 && listed.every((i) => i.schedule.enabled));

  // The operator leaves before the schedule comes due.
  await api.put(`/users/${operator.u.id}`, {
    fullName: operator.u.fullName,
    email: operator.u.email,
    roleIds: operator.u.roles.map((r) => r.id),
    enabled: false,
  });

  console.log(`\nWaiting for ${utc.toISOString().slice(11, 16)} UTC (${clock(due, ZONE)} in ${ZONE})`);
  let ma;
  let mb;
  for (;;) {
    [ma, mb] = await Promise.all([api.get(`/migrations/${a.id}`), api.get(`/migrations/${b.id}`)]);
    const aDone = ma.schedule?.lastResult && (ma.schedule.lastResult !== 'STARTED' || TERMINAL.has(ma.status));
    if ((aDone && mb.schedule?.lastResult) || Date.now() > due + 150_000) break;
    await sleep(2000);
  }
  console.log(`  after ${Math.round((Date.now() - due) / 1000)} s\n\nThe administrator's schedule`);

  const sched = ma.schedule ?? {};
  check(
    'It started the migration',
    sched.lastResult === 'STARTED',
    sched.lastResult
      ? `${sched.lastResult}: ${sched.lastMessage}`
      : 'nothing happened: are schedules switched off (DATAMINE_SCHEDULE_POLL=0)?',
  );
  const rows = EXPECTED_ROWS.customers;
  check(
    `The copy completed: ${rows.toLocaleString('en-US')} rows`,
    ma.status === 'COMPLETED' && ma.rowsWritten === rows,
    `${ma.status}, ${ma.rowsWritten} rows${ma.errorMessage ? `: ${ma.errorMessage}` : ''}`,
  );
  check('Next time: the same time tomorrow', Date.parse(sched.nextRunAt) === due + DAY, sched.nextRunAt);
  const runsA = (await api.get(`/migrations/${a.id}/runs`)).content;
  const first = runsA[0] ?? {};
  const late = (Date.parse(first.startedAt) - due) / 1000;
  check(
    'History: run 1, by its schedule, as the administrator',
    runsA.length === 1 &&
      first.run === 1 &&
      first.trigger === 'SCHEDULE' &&
      first.startedBy === ADMIN.username &&
      first.outcome === 'COMPLETED' &&
      first.rowsWritten === rows,
    JSON.stringify(first).slice(0, 220),
  );
  check('It started within a minute of its time', late >= 0 && late < 60, `${late} s after`);
  const logs = await api.get(`/migrations/${a.id}/logs`);
  const startLine = logs.find((l) => l.message.startsWith('Run 1 started by'))?.message;
  check(
    'The log says so',
    startLine?.startsWith(`Run 1 started by its schedule, as ${ADMIN.username}`),
    startLine ?? 'no start line',
  );

  console.log("\nThe disabled operator's schedule");
  const paused = mb.schedule ?? {};
  check(
    'It did not start',
    paused.lastResult === 'NOT_STARTED' && mb.status === 'DRAFT' && mb.run === 0,
    `${paused.lastResult ?? 'nothing yet'}; migration ${mb.status}, run ${mb.run}`,
  );
  check(
    'It was switched off, with the reason',
    paused.enabled === false && paused.nextRunAt == null && /is disabled/.test(paused.pausedReason ?? ''),
    paused.pausedReason,
  );
  const runsB = (await api.get(`/migrations/${b.id}/runs`)).content;
  check(
    'History: "did not start", without a run',
    runsB.length === 1 &&
      runsB[0].run == null &&
      runsB[0].trigger === 'SCHEDULE' &&
      runsB[0].outcome === 'NOT_STARTED' &&
      /is disabled/.test(runsB[0].message ?? ''),
    JSON.stringify(runsB[0]).slice(0, 220),
  );

  console.log('\nAfterwards');
  let m = await api.post(`/migrations/${a.id}/start`);
  const deadline = Date.now() + 5 * 60_000;
  while (!TERMINAL.has(m.status) && Date.now() < deadline) {
    await sleep(1000);
    m = await api.get(`/migrations/${a.id}`);
  }
  const runsA2 = (await api.get(`/migrations/${a.id}/runs`)).content;
  check(
    'A run by hand is run 2, newest first',
    runsA2.length === 2 &&
      runsA2[0].run === 2 &&
      runsA2[0].trigger === 'MANUAL' &&
      runsA2[0].outcome === 'COMPLETED' &&
      runsA2[1].run === 1,
    runsA2.map((r) => `#${r.run} ${r.trigger} ${r.outcome}`).join(', '),
  );
  const audit = async (username) =>
    (await api.get(`/audit?action=RUN_AS_TOKEN&username=${username}&size=50`)).content.filter(
      (e) => Date.parse(e.timestamp) >= began - 60_000,
    );
  check(
    "Audit: a token to start the administrator's schedule",
    (await audit(ADMIN.username)).some((e) => e.outcome === 'SUCCESS'),
  );
  const refused = await audit(operator.u.username);
  check(
    'Audit: none for the disabled operator',
    refused.some((e) => e.outcome === 'FAILURE' && /is disabled/.test(e.details ?? '')) &&
      !refused.some((e) => e.outcome === 'SUCCESS'),
    refused[0]?.details,
  );
} finally {
  // Removed even when a check stopped the script: a schedule left behind would run again tomorrow.
  for (const m of migrations) await api.del(`/migrations/${m.id}/schedule`, { allow: [404] }).catch(() => undefined);
  for (const u of users) await api.del(`/users/${u.id}`).catch(() => undefined);
}

const seconds = Math.round((Date.now() - began) / 1000);
console.log(`\n${failures() ? `${failures()} check(s) failed` : 'All checks passed'} in ${seconds} s.`);
summary(`### Schedules\n\n${failures() ? `${failures()} check(s) failed` : 'All checks passed'} in ${seconds} s.`);
process.exit(failures() ? 1 : 0);

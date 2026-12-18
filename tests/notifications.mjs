// Notifications and webhooks end to end, through the DataMine API, with a small receiver in this process standing
// in for Slack and for a tool that takes JSON:
//
//   - who may manage webhooks (an operator may not), and the addresses DataMine refuses to post to: a cloud
//     metadata address, a private network, the IPv6 loopback, ftp://, a user name and password in the address;
//   - a JSON webhook and a Slack one to the receiver: the secret is shown once and the address never again; the
//     test button signs its message (X-DataMine-Signature, checked here with the secret); a new secret replaces
//     the old one at once;
//   - a viewer watches a migration, then the administrator starts it and it fails (the password of its source
//     connection was changed after it was defined): both webhooks get "run.failed", signed, with the migration
//     and the run; the administrator (who started it) and the watcher find it in the bell, an operator does not;
//     reading and deleting a message are for its owner only;
//   - the delivery log, and a resend that the receiver answers first with 503: DataMine tries again 15 seconds
//     later, with the same event id, and the delivery shows two attempts.
//
// DataMine must be allowed to post to the receiver, which runs on this machine: start DataMine with
// DATAMINE_WEBHOOK_ALLOWED_HOSTS=127.0.0.1 (scripts/start.sh). With the platform in Docker, start it with
// DATAMINE_WEBHOOK_ALLOWED_HOSTS=host.docker.internal and run this script with RECEIVER_HOST=host.docker.internal.
// Everything made here is removed at the end. Needs Node.js 22+ (no npm install) and the PostgreSQL sample. Takes
// about 30 seconds.
//
//   node tests/notifications.mjs
import crypto from 'node:crypto';
import http from 'node:http';
import { ADMIN, annotate, Api, checker, SAMPLES, sampleConnections, sleep, summary } from './lib/common.mjs';

const TERMINAL = new Set(['COMPLETED', 'COMPLETED_WITH_WARNINGS', 'FAILED', 'STOPPED']);
const run = Date.now().toString(36).slice(-4);
const password = `Notify-${run}-2026`;
const began = Date.now();
const { check, failures } = checker();

/** Where DataMine's services reach the receiver, and where it listens (every interface when that is not here). */
const RECEIVER_HOST = process.env.RECEIVER_HOST ?? '127.0.0.1';
const LOOPBACK = ['127.0.0.1', 'localhost', '::1'].includes(RECEIVER_HOST);
const LISTEN = process.env.RECEIVER_LISTEN ?? (LOOPBACK ? '127.0.0.1' : '0.0.0.0');

/** A stand-in for Slack and for a JSON tool: keeps every request and answers 200, unless told to answer otherwise. */
function receiver() {
  const received = [];
  const answers = new Map(); // path → the statuses to answer next
  const server = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      received.push({ path: req.url, headers: req.headers, raw: Buffer.concat(chunks), at: Date.now() });
      const status = answers.get(req.url)?.shift() ?? 200;
      res.writeHead(status, { 'Content-Type': 'text/plain' });
      res.end(status === 200 ? 'ok' : 'busy, try again');
    });
  });
  return {
    answer: (path, ...statuses) => answers.set(path, statuses),
    on: (path) => received.filter((r) => r.path === path),
    listen: () =>
      new Promise((resolve, reject) => {
        server.once('error', reject);
        server.listen(Number(process.env.RECEIVER_PORT ?? 0), LISTEN, () => resolve(server.address().port));
      }),
    close: () =>
      new Promise((resolve) => {
        server.closeAllConnections();
        server.close(() => resolve());
      }),
  };
}

/** What a receiver should check: the signature over "<timestamp>.<body>" with the secret, and a recent timestamp. */
function signed(request, secret) {
  if (!request) return false;
  const timestamp = request.headers['x-datamine-timestamp'];
  const age = Math.abs(Date.now() / 1000 - Number(timestamp));
  const hmac = crypto.createHmac('sha256', secret);
  hmac.update(`${timestamp}.`);
  hmac.update(request.raw);
  return age <= 300 && request.headers['x-datamine-signature'] === `sha256=${hmac.digest('hex')}`;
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

/** The first truthy answer of `what`, asked again every `step` ms until `ms` have passed (then the last answer). */
async function until(what, ms, step = 500) {
  const end = Date.now() + ms;
  for (;;) {
    const answer = await what();
    if (answer || Date.now() > end) return answer;
    await sleep(step);
  }
}

const json = (request) => {
  try {
    return JSON.parse(request.raw.toString('utf8'));
  } catch {
    return {};
  }
};

const api = new Api();
await api.login();
console.log(`DataMine at ${api.base}, signed in.\n\nSample database`);
const [pg] = await sampleConnections(api, ['postgresql'], { required: true });
if (!pg) {
  console.log('\nThe PostgreSQL sample does not answer: scripts/sample-pg.sh start.');
  annotate('error', 'Notifications', 'The PostgreSQL sample does not answer');
  process.exit(1);
}

const hooks = receiver();
const port = await hooks.listen();
const base = `http://${RECEIVER_HOST.includes(':') ? `[${RECEIVER_HOST}]` : RECEIVER_HOST}:${port}`;
const JSON_PATH = `/json-${run}`;
const SLACK_PATH = `/slack-${run}`;
console.log(`  Receiver at ${base}, listening on ${LISTEN}`);

const users = [];
const webhooks = [];
let source;
let migration;
try {
  console.log('\nWho may manage webhooks');
  const roles = await api.get('/roles');
  async function user(name, role) {
    const username = `${name}-${run}`;
    const u = await api.post('/users', {
      username,
      fullName: `Notifications test ${name}`,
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
  const viewer = await user('notify-view', 'VIEWER');
  const operator = await user('notify-op', 'OPERATOR');
  const add = (body, client = api) =>
    client.post('/integrations/webhooks', { kind: 'JSON', events: ['RUN_FAILED'], enabled: true, ...body });

  const listByOperator = await failure(operator.client.get('/integrations/webhooks'));
  const addByOperator = await failure(
    add({ name: `operator ${run}`, url: 'https://example.com/hook' }, operator.client),
  );
  check(
    'An operator may not see or add webhooks',
    listByOperator.status === 403 && addByOperator.status === 403,
    `${listByOperator.status}, ${addByOperator.status}`,
  );
  const events = await api.get('/integrations/events');
  check(
    'Seven events to choose from',
    events.length === 7 &&
      events.some((e) => e.type === 'RUN_FAILED' && e.code === 'run.failed' && e.level === 'ERROR'),
    events.map((e) => e.code).join(', '),
  );

  console.log('\nAddresses DataMine will not post to');
  for (const [what, url, text] of [
    ['a cloud metadata address', 'http://169.254.169.254/latest/meta-data/', 'private or local network'],
    ['a private network', 'http://10.20.30.40/hook', 'private or local network'],
    ['the IPv6 loopback', 'http://[::1]:8080/hook', 'private or local network'],
    ['ftp://', 'ftp://example.com/hook', 'starts with https://'],
    ['a user name and password in the address', 'https://user:secret@example.com/hook', 'user name and password'],
  ]) {
    const r = await failure(add({ name: `refused ${run}`, url }));
    check(`Refused: ${what}`, r.status === 400 && r.text.includes(text), r.text.slice(0, 170));
  }

  console.log('\nTwo webhooks to the receiver');
  const made = await add({
    name: `JSON receiver ${run}`,
    url: `${base}${JSON_PATH}`,
    events: ['RUN_FAILED', 'RUN_COMPLETED', 'RUN_STOPPED'],
  }).catch((e) => {
    if (/private or local network/.test(e.message)) {
      console.log(
        `\nDataMine may not post to ${RECEIVER_HOST}: start it with DATAMINE_WEBHOOK_ALLOWED_HOSTS=${RECEIVER_HOST}` +
          ' (with the platform in Docker: host.docker.internal, and RECEIVER_HOST=host.docker.internal here).',
      );
    }
    throw e;
  });
  webhooks.push(made.webhook);
  let secret = made.secret;
  check(
    'Added; the signing secret is shown once: whsec_ and 43 characters',
    /^whsec_[A-Za-z0-9_-]{43}$/.test(secret ?? ''),
    `${String(secret).slice(0, 9)}…`,
  );
  const listed = (await api.get('/integrations/webhooks')).find((w) => w.id === made.webhook.id);
  check(
    'Afterwards only a hint of the address is shown, and never the secret',
    listed && !('url' in listed) && !('secret' in listed) && listed.urlHint.startsWith(base),
    listed?.urlHint,
  );
  const slack = await add({ name: `Slack receiver ${run}`, kind: 'SLACK', url: `${base}${SLACK_PATH}` });
  webhooks.push(slack.webhook);
  const twice = await failure(add({ name: `json RECEIVER ${run}`, url: `${base}${JSON_PATH}` }));
  check(
    'Names are unique, whatever the case',
    twice.status === 400 && twice.text.includes('Another webhook has this name'),
    twice.text.slice(0, 150),
  );

  console.log('\nThe test button');
  const test = await api.post(`/integrations/webhooks/${made.webhook.id}/test`);
  check(
    'Delivered: the receiver answered 200',
    test.ok && test.responseStatus === 200,
    JSON.stringify({ ok: test.ok, status: test.responseStatus, error: test.error }),
  );
  const first = hooks.on(JSON_PATH).at(-1);
  const h = first?.headers ?? {};
  check(
    'Signed with the secret over the timestamp and the body',
    signed(first, secret),
    `${h['x-datamine-timestamp']} ${String(h['x-datamine-signature']).slice(0, 22)}…`,
  );
  check(
    'Headers: the event, its id, the delivery, the user agent, JSON',
    h['x-datamine-event'] === 'webhook.test' &&
      /^[0-9a-f-]{36}$/.test(h['x-datamine-event-id'] ?? '') &&
      /^\d+$/.test(h['x-datamine-delivery'] ?? '') &&
      /^DataMine-Webhook\//.test(h['user-agent'] ?? '') &&
      (h['content-type'] ?? '').startsWith('application/json'),
    JSON.stringify(Object.fromEntries(Object.entries(h).filter(([k]) => /datamine|agent|type/.test(k)))).slice(0, 260),
  );
  const testEvent = first ? json(first) : {};
  check(
    'The body is the event, with the same id',
    testEvent.type === 'webhook.test' && testEvent.id === h['x-datamine-event-id'] && testEvent.level === 'INFO',
    JSON.stringify(testEvent).slice(0, 200),
  );
  const renewed = await api.post(`/integrations/webhooks/${made.webhook.id}/secret`);
  await api.post(`/integrations/webhooks/${made.webhook.id}/test`);
  const second = hooks.on(JSON_PATH).at(-1);
  check(
    'A new secret replaces the old one at once',
    renewed.secret !== secret && signed(second, renewed.secret) && !signed(second, secret),
  );
  secret = renewed.secret;

  console.log('\nA migration that fails, watched by a viewer');
  // A connection of its own to the sample, so that its password can be broken once the migration is defined.
  const connection = {
    name: `Notifications test ${run}`,
    environment: 'DEV',
    description: 'tests/notifications.mjs',
    tags: ['test'],
    ...SAMPLES.postgresql.request,
  };
  source = await api.post('/connections', connection);
  migration = await api.post('/migrations', {
    name: `Notifications test ${run}`,
    description: 'tests/notifications.mjs',
    sourceConnectionId: source.id,
    sourceSchema: 'shop',
    targetConnectionId: pg.conn.id,
    targetSchema: 'warehouse',
    tables: [{ sourceTable: 'products', targetTable: 'products_notify' }],
    options: { includeIndexes: false, applyForeignKeys: false, parallelism: 1, loadMode: 'TRUNCATE_INSERT' },
  });
  const watched = await viewer.client.put(`/migrations/${migration.id}/watch`);
  const seen = await api.get(`/migrations/${migration.id}`);
  check(
    'The viewer watches it; the administrator sees one watcher',
    watched.watching === true && watched.watchers === 1 && seen.watching === false && seen.watchers === 1,
    `${JSON.stringify(watched)}; administrator: watching ${seen.watching}, ${seen.watchers} watcher(s)`,
  );
  await api.put(`/connections/${source.id}`, { ...connection, password: `not-the-password-${run}` });
  await api.post(`/migrations/${migration.id}/start`);
  const ended = await until(
    async () => {
      const m = await api.get(`/migrations/${migration.id}`);
      return TERMINAL.has(m.status) ? m : null;
    },
    120_000,
    1000,
  );
  check(
    'The run failed: the source refuses the password',
    ended?.status === 'FAILED',
    ended ? `${ended.status}: ${String(ended.errorMessage).slice(0, 150)}` : 'it did not end within 2 minutes',
  );

  console.log('\nThe webhooks');
  const runFailed = (path) => () => hooks.on(path).find((r) => r.headers['x-datamine-event'] === 'run.failed');
  const sent = await until(runFailed(JSON_PATH), 30_000);
  const event = sent ? json(sent) : {};
  check('The JSON webhook got run.failed, signed', signed(sent, secret), sent ? 'signature checked' : 'nothing came');
  check(
    'With the migration, the run and a link to it',
    event.type === 'run.failed' &&
      event.level === 'ERROR' &&
      event.title === `${migration.name} failed` &&
      event.migration?.id === migration.id &&
      event.migration?.name === migration.name &&
      event.run?.number === 1 &&
      event.run?.startedBy === ADMIN.username &&
      String(event.link).endsWith(`/migrations/${migration.id}`),
    JSON.stringify(event).slice(0, 300),
  );
  const toSlack = await until(runFailed(SLACK_PATH), 30_000);
  const message = toSlack ? json(toSlack) : {};
  check(
    'The Slack webhook got a message with blocks',
    String(message.text).includes(migration.name) && Array.isArray(message.blocks) && message.blocks.length > 0,
    JSON.stringify(message).slice(0, 200),
  );

  console.log('\nThe bell');
  const about = async (client) =>
    (await client.get('/notifications?size=100')).content.filter((n) => n.migrationId === migration.id);
  const [mine, theirs, none] = await Promise.all([about(api), about(viewer.client), about(operator.client)]);
  check(
    'The administrator, who started the run, has the message, unread',
    mine.length === 1 && mine[0].type === 'RUN_FAILED' && mine[0].run === 1 && !mine[0].read,
    JSON.stringify(mine[0] ?? {}).slice(0, 220),
  );
  check('So has the watcher', theirs.length === 1 && theirs[0].type === 'RUN_FAILED', `${theirs.length} message(s)`);
  check('The operator, who neither started nor watches it, has none', none.length === 0, `${none.length} message(s)`);
  const count = await viewer.client.get('/notifications/summary');
  check(
    "The watcher's bell: one unread, the newest",
    count.unread === 1 && count.latestId === theirs[0]?.id,
    JSON.stringify(count),
  );
  const notTheirs = await failure(viewer.client.del(`/notifications/${mine[0]?.id}`));
  check("Nobody can delete someone else's message", notTheirs.status === 404, notTheirs.text.slice(0, 120));
  const read = await viewer.client.post(`/notifications/${theirs[0]?.id}/read`);
  const after = await viewer.client.get('/notifications/summary');
  check('Read: nothing unread left', read.read === true && after.unread === 0, JSON.stringify(after));
  await api.del(`/notifications/${mine[0]?.id}`);
  check('Deleted by its owner', (await about(api)).length === 0);

  console.log('\nThe delivery log and a resend');
  const log = async () => (await api.get(`/integrations/webhooks/${made.webhook.id}/deliveries?size=50`)).content;
  const entries = await log();
  const original = entries.find((d) => d.eventCode === 'run.failed');
  check(
    'The log: run.failed delivered at the first try, and the two tests',
    original?.status === 'DELIVERED' &&
      original.attempts === 1 &&
      original.responseStatus === 200 &&
      original.title === `${migration.name} failed` &&
      entries.filter((d) => d.eventCode === 'webhook.test').length === 2,
    entries.map((d) => `${d.eventCode} ${d.status} ×${d.attempts}`).join(', '),
  );
  hooks.answer(JSON_PATH, 503);
  const before = hooks.on(JSON_PATH).length;
  const again = await api.post(`/integrations/webhooks/${made.webhook.id}/deliveries/${original?.id}/resend`);
  const done = await until(
    async () => {
      const d = (await log()).find((x) => x.id === again.id);
      return d && (d.status === 'DELIVERED' || d.status === 'FAILED') ? d : null;
    },
    60_000,
    1000,
  );
  const tries = hooks.on(JSON_PATH).slice(before);
  const gap = tries.length === 2 ? Math.round((tries[1].at - tries[0].at) / 1000) : null;
  check(
    'Resent: the receiver answered 503, DataMine tried again and it was delivered',
    done?.status === 'DELIVERED' && done.attempts === 2 && tries.length === 2,
    done ? `${done.status} after ${done.attempts} attempt(s), ${tries.length} request(s)` : 'not finished in a minute',
  );
  check(
    'The same event id and delivery id both times, about 15 seconds apart',
    tries.length === 2 &&
      tries.every((r) => r.headers['x-datamine-event-id'] === sent?.headers['x-datamine-event-id']) &&
      tries[0].headers['x-datamine-delivery'] === tries[1].headers['x-datamine-delivery'] &&
      gap >= 14 &&
      gap <= 30,
    `${gap} s apart`,
  );

  console.log('\nAudit');
  const audited = async (action) =>
    (await api.get(`/audit?action=${action}&username=${ADMIN.username}&size=50`)).content.filter(
      (e) => Date.parse(e.timestamp) >= began - 60_000 && String(e.target).includes(run),
    ).length;
  const actions = ['WEBHOOK_CREATE', 'WEBHOOK_TEST', 'WEBHOOK_SECRET', 'WEBHOOK_RESEND'];
  const counts = await Promise.all(actions.map(audited));
  check(
    'Webhooks added, tested, given a new secret and resent, by the administrator',
    counts.every((n) => n > 0),
    actions.map((a, i) => `${a} ${counts[i]}`).join(', '),
  );
} finally {
  for (const w of webhooks) await api.del(`/integrations/webhooks/${w.id}`).catch(() => undefined);
  if (migration) await api.del(`/migrations/${migration.id}`).catch(() => undefined);
  if (source) await api.del(`/connections/${source.id}`).catch(() => undefined);
  for (const u of users) await api.del(`/users/${u.id}`).catch(() => undefined);
  await hooks.close();
}

const seconds = Math.round((Date.now() - began) / 1000);
console.log(`\n${failures() ? `${failures()} check(s) failed` : 'All checks passed'} in ${seconds} s.`);
summary(`### Notifications\n\n${failures() ? `${failures()} check(s) failed` : 'All checks passed'} in ${seconds} s.`);
process.exit(failures() ? 1 : 0);

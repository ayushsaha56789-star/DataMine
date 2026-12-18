// The SQL workspace through the DataMine API, for every reachable sample engine: read-only queries on the shop
// schema (counts, a row limit, column kinds, the schema a query runs in), a database error, the statements the
// server refuses, a long query stopped half way, and the history of all of it. Then, once: saved queries (shared,
// changed, deleted), what an operator (no "Run queries") may not do, and the audit trail.
// Needs only Node.js 22+ (no npm install).
//
//   node tests/queries.mjs                       every sample that answers (others are skipped)
//   node tests/queries.mjs --engines postgresql  only these
//   node tests/queries.mjs --require             a sample that does not answer is a failure (CI)
//
// Nothing is written to the samples: every query only reads, and the server rolls each one back.
import { ADMIN, annotate, Api, SAMPLES, sampleConnections, sleep, summary, checker } from './lib/common.mjs';

const arg = (name) => {
  const i = process.argv.indexOf(`--${name}`);
  return i > 0 ? process.argv[i + 1] : undefined;
};
const wanted = (arg('engines') ?? Object.keys(SAMPLES).join(',')).split(',').map((s) => s.trim().toLowerCase());
const unknown = wanted.filter((k) => !SAMPLES[k]);
if (unknown.length) {
  console.error(`Unknown engine(s): ${unknown.join(', ')}. Use: ${Object.keys(SAMPLES).join(', ')}`);
  process.exit(2);
}
const required = process.argv.includes('--require');
const run = Date.now().toString(36).slice(-4);
const password = `Query-${run}-2026`;
const began = Date.now();
const { check, failures } = checker();

const api = new Api();
await api.login();
console.log(`DataMine at ${api.base}, signed in.\n\nSample databases`);
const engines = await sampleConnections(api, wanted, { required });
if (!engines.length) {
  console.log('\nNo sample answers: scripts/sample-pg.sh start, or see samples/README.md.');
  annotate('error', 'Queries', 'No sample database answers');
  process.exit(1);
}

/** Runs a query; a refusal or an error comes back as { status, detail } instead of a result. */
async function query(conn, sql, extra = {}, client = api) {
  const r = await client.post(
    `/connections/${conn.id}/query`,
    { sql, schema: 'shop', ...extra },
    { allow: [400, 403, 404, 409, 429, 502, 504] },
  );
  return r?.columns ? r : { status: r?.status, detail: r?.detail ?? '' };
}
const value = (r) => r.rows?.[0]?.[0];
const id = () => `qt-${run}-${Math.random().toString(36).slice(2, 10)}`;

/** The schema a query runs in, as each database tells it (SQL Server keeps the login's default schema). */
const CURRENT_SCHEMA = {
  postgresql: 'SELECT current_schema()',
  oracle: "SELECT SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA') FROM DUAL",
  db2: 'SELECT CURRENT SCHEMA FROM SYSIBM.SYSDUMMY1',
};

const users = [];
const saved = [];
try {
  for (const x of engines) {
    console.log(`\n${x.label}`);
    const count = await query(x.conn, 'SELECT COUNT(*) AS n FROM shop.orders');
    check(
      `${x.label}: SELECT COUNT(*) FROM shop.orders`,
      Number(value(count)) === 40000 && count.columns?.[0]?.name.toLowerCase() === 'n' && count.columns[0].numeric,
      count.columns ? `${value(count)} (${count.columns[0].type})` : count.detail,
    );

    const limited = await query(x.conn, 'SELECT order_id, line_no FROM shop.order_items ORDER BY order_id, line_no', {
      maxRows: 250,
    });
    const ids = limited.rows?.map((r) => Number(r[0])) ?? [];
    check(
      `${x.label}: a row limit of 250 on 100,000 rows`,
      limited.rows?.length === 250 &&
        limited.truncated === true &&
        limited.rowLimit === 250 &&
        limited.rowCount === 250 &&
        ids.every((v, i) => i === 0 || v >= ids[i - 1]),
      limited.rows ? `${limited.rows.length} rows, truncated ${limited.truncated}` : limited.detail,
    );

    const typed = await query(x.conn, 'SELECT id, first_name, country FROM shop.customers WHERE id = 7');
    check(
      `${x.label}: column kinds (a number, then text)`,
      typed.rows?.length === 1 &&
        Number(value(typed)) === 7 &&
        typed.columns[0].numeric === true &&
        typed.columns[1].numeric === false &&
        typeof typed.rows[0][1] === 'string',
      typed.columns ? typed.columns.map((c) => `${c.name} ${c.type} ${c.kind}`).join(', ') : typed.detail,
    );

    if (CURRENT_SCHEMA[x.key]) {
      const where = await query(x.conn, CURRENT_SCHEMA[x.key]);
      const plain = await query(x.conn, 'SELECT COUNT(*) FROM customers');
      check(
        `${x.label}: runs in the schema asked for (unqualified names find shop's tables)`,
        // Db2 gives CURRENT SCHEMA blank-padded ("SHOP    "); the workspace shows values as the database returns them
        String(value(where)).trim().toLowerCase() === 'shop' && Number(value(plain)) === 2000,
        `current schema ${value(where) ?? where.detail}, customers ${value(plain) ?? plain.detail}`,
      );
    }

    if (x.key === 'postgresql') {
      const ro = await query(x.conn, 'SHOW transaction_read_only');
      check(`${x.label}: the transaction is read-only`, value(ro) === 'on', String(value(ro) ?? ro.detail));
    }

    const wrong = await query(x.conn, 'SELECT no_such_column FROM shop.customers');
    check(
      `${x.label}: a database error comes back as 400 with the database's message`,
      wrong.status === 400 && wrong.detail.length > 10 && !wrong.detail.startsWith('Only queries'),
      wrong.detail.split('\n')[0].slice(0, 120),
    );

    const refusals = [
      ['DELETE FROM shop.orders', 'Only queries that read can run here: start with'],
      [
        'SELECT 1 FROM shop.orders; DELETE FROM shop.orders',
        "Run one statement at a time: a ';' may only end the query",
      ],
      ['SELECT * INTO shop.copy FROM shop.orders', 'Only queries that read can run here: INTO is not allowed'],
      ["SELECT * FROM shop.orders WHERE status = 'open", 'The query has a string that is never closed'],
    ];
    for (const [sql, expected] of refusals) {
      const r = await query(x.conn, sql);
      check(`${x.label}: refused, ${sql.slice(0, 48)}`, r.status === 400 && r.detail.startsWith(expected), r.detail);
    }

    // a query that runs for minutes, stopped after a moment
    const runId = id();
    const long = query(
      x.conn,
      'SELECT COUNT(*) FROM shop.order_items a, shop.order_items b WHERE a.order_id <> b.order_id',
      { runId },
    );
    await sleep(2500);
    const stopStatus = await api
      .post(`/queries/running/${runId}/stop`, undefined, { allow: [404] })
      .then((r) => (r?.status === 404 ? 404 : 204));
    const t0 = Date.now();
    const stopped = await long;
    const took = ((Date.now() - t0) / 1000).toFixed(1);
    check(
      `${x.label}: a long query stops when asked`,
      stopStatus === 204 && stopped.status === 409 && stopped.detail === 'The query was stopped',
      `stop ${stopStatus}, then ${stopped.status ?? 200} ${stopped.detail ?? ''} after ${took} s`,
    );

    const mine = (await api.get('/queries/history?limit=100')).filter(
      (h) => h.connectionId === x.conn.id && Date.parse(h.ranAt) >= began - 5000,
    );
    const outcomes = new Set(mine.map((h) => h.outcome));
    check(
      `${x.label}: the history holds every query, refused and stopped ones too`,
      ['SUCCESS', 'FAILED', 'REFUSED', 'STOPPED'].every((o) => outcomes.has(o)) &&
        mine.some((h) => h.outcome === 'REFUSED' && h.message?.startsWith('Only queries that read')),
      `${mine.length} entries: ${[...outcomes].join(', ')}`,
    );
  }

  console.log('\nSaved queries');
  const first = engines[0];
  const body = {
    name: `Orders per status (query test ${run})`,
    description: 'tests/queries.mjs',
    sql: 'SELECT status, COUNT(*) FROM shop.orders GROUP BY status',
    connectionId: first.conn.id,
    schema: 'shop',
    shared: true,
  };
  const s = await api.post('/queries/saved', body);
  saved.push(s);
  check(
    'Saved, shared, with its connection',
    s.mine === true && s.shared === true && s.owner === ADMIN.username && s.connectionName === first.conn.name,
    `${s.name} by ${s.owner}`,
  );
  const twice = await api.post('/queries/saved', body, { allow: [400] });
  check(
    'A second query with the same name is refused',
    twice?.errors?.name?.startsWith('You already have'),
    twice?.errors?.name,
  );
  const changed = await api.put(`/queries/saved/${s.id}`, { ...body, description: 'changed', shared: false });
  check('Changed and made private', changed.description === 'changed' && changed.shared === false);

  console.log('\nWho may run queries');
  const roles = await api.get('/roles');
  const username = `query-op-${run}`;
  users.push(
    await api.post('/users', {
      username,
      fullName: 'Query test operator',
      email: `${username}@example.com`,
      password,
      roleIds: [roles.find((r) => r.name === 'OPERATOR').id],
      enabled: true,
    }),
  );
  const operator = new Api();
  await operator.login({ username, password });
  const denied = await query(first.conn, 'SELECT COUNT(*) FROM shop.orders', {}, operator);
  const deniedList = await operator.get('/queries/saved', { allow: [403] });
  check(
    'An operator (no "Run queries") may not run or list queries',
    denied.status === 403 && deniedList?.status === 403,
    `run ${denied.status}, saved ${deniedList?.status}`,
  );
  const engineer = roles.find((r) => r.name === 'DATA_ENGINEER');
  check('Data engineers may run queries by default', engineer?.permissions.includes('QUERY_RUN') === true);

  await api.del(`/queries/saved/${s.id}`);
  saved.length = 0;
  const gone = (await api.get('/queries/saved')).every((q) => q.id !== s.id);
  check('Deleted', gone);

  console.log('\nAudit');
  let audited = [];
  for (let i = 0; i < 10 && audited.length < 3; i++) {
    audited = (await api.get(`/audit?action=QUERY_RUN&username=${ADMIN.username}&size=100`)).content.filter(
      (e) => Date.parse(e.timestamp) >= began - 60_000,
    );
    if (audited.length < 3) await sleep(1000);
  }
  check(
    'Every query is in the audit trail, refused ones as failures',
    audited.some((e) => e.outcome === 'SUCCESS' && /rows in \d+ ms/.test(e.details ?? '')) &&
      audited.some((e) => e.outcome === 'FAILURE' && (e.details ?? '').startsWith('Refused: ')),
    `${audited.length} QUERY_RUN entries`,
  );
} finally {
  for (const q of saved) await api.del(`/queries/saved/${q.id}`).catch(() => undefined);
  for (const u of users) await api.del(`/users/${u.id}`).catch(() => undefined);
}

const seconds = Math.round((Date.now() - began) / 1000);
const skipped = wanted.length - engines.length;
const verdict = failures() ? `${failures()} check(s) failed` : 'All checks passed';
console.log(`\n${verdict} in ${seconds} s${skipped ? ` (${skipped} engine(s) skipped)` : ''}.`);
summary(`### SQL workspace\n\n${verdict} on ${engines.map((x) => x.label).join(', ')} in ${seconds} s.`);
process.exit(failures() ? 1 : 0);

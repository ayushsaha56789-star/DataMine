// Incremental "insert or update" copies through the DataMine API, for every reachable sample engine X:
//
//   PostgreSQL public.feed_orders  →  X warehouse.orders_sync  →  PostgreSQL public.orders_back
//
// Both legs copy only rows whose change time (changed_at) moved since their last run. Between the two runs the
// feed changes: 1,000 rows are updated and 2,000 added. The second run of each leg must insert exactly the new
// rows and update the changed ones (plus the few rows at the previous mark, read again on purpose), and what comes
// back to PostgreSQL must hold every change. So each engine is checked as the target and as the source of an
// incremental copy, including the windows with bound timestamps. Then long text (CLOB, NVARCHAR(MAX)) the same
// way: shop.customers with notes padded to 12,000 characters, then 20,000 (about 40 KB, past Oracle's 4,000 and
// 32,767 byte limits for text binds), inserted, updated in place and read back.
// Needs only Node.js 22+ (no npm install).
//
//   node tests/incremental.mjs                       every sample that answers (others are skipped)
//   node tests/incremental.mjs --engines oracle      (PostgreSQL is always needed: it holds the feed)
//   node tests/incremental.mjs --require             a sample that does not answer is a failure (CI)
//
// The feed is built from shop.orders by DataMine itself (a computed column stamps each copied row with the copy
// time), so no database client is needed. Tables are emptied and refilled at every run; shop is only read.
import { annotate, Api, SAMPLES, sampleConnections, sleep, summary } from './lib/common.mjs';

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
const TERMINAL = new Set(['COMPLETED', 'COMPLETED_WITH_WARNINGS', 'FAILED', 'STOPPED']);
const fmt = (n) => Number(n).toLocaleString('en-US');
const run = Date.now().toString(36).slice(-4);

const FIRST = 30000; // rows in the feed at first
const UPDATED = 1000; // ids 29,001 to 30,000 change
const ADDED = 2000; // ids 30,001 to 32,000 are new
const CUSTOMERS = 2000; // shop.customers; every 25th has notes
const LONG = [12000, 20000]; // characters of the notes, first and second copy
// no indexes or foreign keys: other tests own those names in the warehouse schemas
const QUIET = { includeIndexes: false, applyForeignKeys: false, parallelism: 1 };
const STAMP = [{ target: 'changed_at', dataType: 'TIMESTAMP', kind: 'NOW', value: null }];

const api = new Api();
await api.login();
console.log(`DataMine at ${api.base}, signed in.\n\nSample databases`);
const keys = wanted.includes('postgresql') ? wanted : ['postgresql', ...wanted];
const ready = await sampleConnections(api, keys, { required });
const pg = ready.find((r) => r.key === 'postgresql');
if (!pg) {
  console.log('\nThe PostgreSQL sample holds the feed and does not answer: scripts/sample-pg.sh start.');
  annotate('error', 'Incremental', 'The PostgreSQL sample does not answer');
  process.exit(1);
}
const engines = ready.filter((r) => wanted.includes(r.key));
const skipped = wanted.length - engines.length;

/** Creates a migration and returns its id (not started). */
async function define(name, body) {
  const m = await api.post('/migrations', {
    name: `${name} (incremental test ${run})`,
    description: 'tests/incremental.mjs',
    ...body,
  });
  return m.id;
}

/** Starts a new run and waits for it: the migration when it completed, else an error. */
async function runToEnd(id) {
  let m = await api.post(`/migrations/${id}/start`);
  const deadline = Date.now() + 10 * 60_000;
  while (!TERMINAL.has(m.status)) {
    if (Date.now() > deadline) throw new Error(`migration ${id} still ${m.status} after 10 minutes`);
    await sleep(1000);
    m = await api.get(`/migrations/${id}`);
  }
  if (m.status !== 'COMPLETED') {
    const bad = m.tables.filter((t) => t.errorMessage || t.validation === 'MISMATCH');
    const why = bad.map((t) => `${t.sourceTable}: ${t.errorMessage ?? `target holds ${t.targetRowCount} rows`}`);
    throw new Error(`"${m.name}" ${m.status}: ${m.errorMessage ?? why.join('; ')}`);
  }
  return m;
}

const leg = (from, fromSchema, table, to, toSchema, target, extra = {}) => ({
  sourceConnectionId: from.conn.id,
  sourceSchema: fromSchema,
  targetConnectionId: to.conn.id,
  targetSchema: toSchema,
  tables: [{ sourceTable: table, targetTable: target, ...extra }],
});

// The feed: the first 30,000 orders, then 1,000 of them changed (status in lower case) and 2,000 more.
const feedFirst = await define('Feed: first orders', {
  ...leg(pg, 'shop', 'orders', pg, 'public', 'feed_orders', { whereClause: `id <= ${FIRST}`, computedColumns: STAMP }),
  options: { ...QUIET, loadMode: 'TRUNCATE_INSERT' },
});
const feedChange = await define('Feed: changes', {
  ...leg(pg, 'shop', 'orders', pg, 'public', 'feed_orders', {
    whereClause: `id > ${FIRST - UPDATED} AND id <= ${FIRST + ADDED}`,
    columns: [{ source: 'status', transforms: [{ type: 'LOWERCASE' }] }],
    computedColumns: STAMP,
  }),
  options: { ...QUIET, loadMode: 'UPSERT' },
});

async function roundTrip(x) {
  const started = Date.now();
  await runToEnd(feedFirst);
  // empty the tables of earlier runs: a copy of no rows into an emptied table
  const none = { whereClause: '1 = 0' };
  await runToEnd(
    await define(`Empty ${x.label} sync`, {
      ...leg(pg, 'public', 'feed_orders', x, 'warehouse', 'orders_sync', none),
      options: { ...QUIET, loadMode: 'TRUNCATE_INSERT' },
    }),
  );
  await runToEnd(
    await define(`Empty ${x.label} back`, {
      ...leg(x, 'warehouse', 'orders_sync', pg, 'public', 'orders_back', none),
      options: { ...QUIET, loadMode: 'TRUNCATE_INSERT' },
    }),
  );
  const incremental = { incrementalColumn: 'changed_at' };
  const out = await define(`To ${x.label}`, {
    ...leg(pg, 'public', 'feed_orders', x, 'warehouse', 'orders_sync', incremental),
    options: { ...QUIET, loadMode: 'UPSERT' },
  });
  const back = await define(`Back from ${x.label}`, {
    ...leg(x, 'warehouse', 'orders_sync', pg, 'public', 'orders_back', incremental),
    options: { ...QUIET, loadMode: 'UPSERT' },
  });

  const problems = [];
  const expect = (what, ok, detail) => ok || problems.push(`${what}: ${detail}`);
  const firstCopy = (m, what) => {
    const t = m.tables[0];
    expect(
      what,
      t.rowsWritten === FIRST && t.rowsInserted === FIRST,
      `${t.rowsWritten} written, ${t.rowsInserted} inserted`,
    );
    expect(`${what} mark`, !!t.lastMark, 'no mark saved');
  };
  firstCopy(await runToEnd(out), `first copy to ${x.label}`);
  firstCopy(await runToEnd(back), `first copy back from ${x.label}`);

  await runToEnd(feedChange);
  const changes = (m, what) => {
    const t = m.tables[0];
    expect(`${what} inserted`, t.rowsInserted === ADDED, `${t.rowsInserted}, expected ${ADDED}`);
    // the rows at the previous mark are read again on purpose (insert or update makes that harmless)
    expect(`${what} updated`, t.rowsUpdated >= UPDATED && t.rowsUpdated < UPDATED + 500, `${t.rowsUpdated}`);
    expect(
      `${what} window`,
      t.windowFrom && t.windowTo && t.windowFrom < t.windowTo,
      `${t.windowFrom} .. ${t.windowTo}`,
    );
    return t;
  };
  const second = changes(await runToEnd(out), `second copy to ${x.label}`);
  changes(await runToEnd(back), `second copy back from ${x.label}`);

  // everything came back: every row, and every change (the lower-case status of the 3,000 changed rows)
  const { rows } = await api.get(`/connections/${pg.conn.id}/tables/count?schema=public&table=orders_back`);
  expect('rows back in PostgreSQL', rows === FIRST + ADDED, `${fmt(rows)}, expected ${fmt(FIRST + ADDED)}`);
  const check = await runToEnd(
    await define(`Check ${x.label}`, {
      ...leg(pg, 'public', 'orders_back', pg, 'warehouse', 'incremental_check', {
        whereClause: 'status = lower(status)',
      }),
      options: { ...QUIET, loadMode: 'TRUNCATE_INSERT' },
    }),
  );
  expect(
    'changed rows back in PostgreSQL',
    check.rowsWritten === UPDATED + ADDED,
    `${fmt(check.rowsWritten)} have the change`,
  );

  // long text: inserted, then half of it updated in place, then read back from the engine
  const pad = (length, padChar, first = []) => ({
    columns: [{ source: 'notes', transforms: [...first, { type: 'PAD', length, padChar, side: 'RIGHT' }] }],
  });
  await runToEnd(
    await define(`Empty ${x.label} customers`, {
      ...leg(pg, 'shop', 'customers', x, 'warehouse', 'customers_sync', none),
      options: { ...QUIET, loadMode: 'TRUNCATE_INSERT' },
    }),
  );
  await runToEnd(
    await define(`Empty ${x.label} customers back`, {
      ...leg(x, 'warehouse', 'customers_sync', pg, 'public', 'customers_back', none),
      options: { ...QUIET, loadMode: 'TRUNCATE_INSERT' },
    }),
  );
  const longIn = (
    await runToEnd(
      await define(`Long text to ${x.label}`, {
        ...leg(pg, 'shop', 'customers', x, 'warehouse', 'customers_sync', pad(LONG[0], '.')),
        options: { ...QUIET, loadMode: 'UPSERT' },
      }),
    )
  ).tables[0];
  expect('long text inserted', longIn.rowsInserted === CUSTOMERS, `${longIn.rowsInserted}`);
  const longUp = (
    await runToEnd(
      await define(`Long text changed in ${x.label}`, {
        ...leg(pg, 'shop', 'customers', x, 'warehouse', 'customers_sync', {
          whereClause: `id <= ${CUSTOMERS / 2}`,
          ...pad(LONG[1], 'ü', [{ type: 'UPPERCASE' }]),
        }),
        options: { ...QUIET, loadMode: 'UPSERT' },
      }),
    )
  ).tables[0];
  expect(
    'long text updated',
    longUp.rowsUpdated === CUSTOMERS / 2 && longUp.rowsInserted === 0,
    `${longUp.rowsUpdated} updated, ${longUp.rowsInserted} inserted`,
  );
  await runToEnd(
    await define(`Long text back from ${x.label}`, {
      ...leg(x, 'warehouse', 'customers_sync', pg, 'public', 'customers_back'),
      options: { ...QUIET, loadMode: 'UPSERT' },
    }),
  );
  // 80 customers have notes: 40 changed (upper case, 20,000 characters) and 40 as first copied (12,000)
  const longCheck = await runToEnd(
    await define(`Check long text ${x.label}`, {
      ...leg(pg, 'public', 'customers_back', pg, 'warehouse', 'incremental_check_notes', {
        whereClause:
          `(id <= ${CUSTOMERS / 2} AND length(notes) = ${LONG[1]} AND notes LIKE 'CALLED SUPPORT%ü') OR ` +
          `(id > ${CUSTOMERS / 2} AND length(notes) = ${LONG[0]} AND notes LIKE 'Called support%.')`,
      }),
      options: { ...QUIET, loadMode: 'TRUNCATE_INSERT' },
    }),
  );
  expect(
    'long text back in PostgreSQL',
    longCheck.rowsWritten === CUSTOMERS / 25,
    `${longCheck.rowsWritten} of ${CUSTOMERS / 25} notes intact`,
  );
  if (problems.length) throw new Error(problems.join('; '));
  return { seconds: (Date.now() - started) / 1000, updated: second.rowsUpdated };
}

console.log(`\nRound trips (${engines.length})`);
const results = [];
for (const x of engines) {
  const label = `PostgreSQL → ${x.label} → PostgreSQL`;
  try {
    const r = await roundTrip(x);
    results.push({ x, ok: true, ...r });
    console.log(
      `  PASS  ${label.padEnd(36)} ${fmt(FIRST)} rows, then ${fmt(ADDED)} inserted and ${fmt(r.updated)} updated` +
        ` each way, long text intact, in ${r.seconds.toFixed(0)} s`,
    );
  } catch (e) {
    results.push({ x, ok: false, error: e.message });
    console.log(`  FAIL  ${label.padEnd(36)} ${e.message}`);
    annotate('error', `Incremental ${label}`, e.message);
  }
}

const failed = results.filter((r) => !r.ok).length;
console.log(`\n${results.length - failed}/${results.length} round trips passed.`);
summary(
  [
    `### Incremental copies: ${results.length - failed}/${results.length} round trips passed`,
    '',
    '| PostgreSQL → engine → PostgreSQL | result |',
    '|---|---|',
    ...results.map(
      (r) => `| ${r.x.label} | ${r.ok ? `✅ ${r.seconds.toFixed(0)} s` : `❌ ${r.error.slice(0, 120)}`} |`,
    ),
  ].join('\n'),
);
annotate(
  failed || (required && skipped) ? 'error' : 'notice',
  'Incremental',
  `${results.length - failed}/${results.length} round trips passed` +
    (skipped ? `, ${skipped} sample(s) not answering` : ''),
);
process.exit(failed || (required && skipped) || !results.length ? 1 : 0);

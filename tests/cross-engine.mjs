// Cross-engine check through the DataMine API: for every pair of reachable sample databases (PostgreSQL, Oracle,
// SQL Server, Db2, same engine included) it syncs the schema shop → warehouse, copies the data, compares every
// copied row with its source (the migration's data compare after the run, which must find them equal), and checks
// the row counts and that text with accents and Japanese survived. Needs only Node.js 22+ (no npm install).
//
//   node tests/cross-engine.mjs                       every sample that answers (others are skipped)
//   node tests/cross-engine.mjs --engines postgresql,oracle
//   node tests/cross-engine.mjs --require       a sample that does not answer is a failure, not a skip (CI)
//
// Start DataMine first (scripts/start.sh, or docker compose up) and the samples (scripts/sample-pg.sh start,
// or docker compose -f compose.samples.yml up -d). Settings: tests/README.md. Each run replaces the tables in
// the warehouse schemas; the source schema shop is only read.
import { annotate, Api, EXPECTED_ROWS, SAMPLES, sampleConnections, sleep, summary } from './lib/common.mjs';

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

const api = new Api();
await api.login();
console.log(`DataMine at ${api.base}, signed in.\n\nSample databases`);

// ---- 1. one saved connection per sample ("Sample PostgreSQL", ...), kept up to date and tested
const ready = await sampleConnections(api, wanted, { required, checkShop: true });
if (!ready.length) {
  console.log('\nNo sample database answers. Start one: scripts/sample-pg.sh start, or see samples/README.md.');
  process.exit(1);
}
const skipped = wanted.length - ready.length;

// ---- 2. every direction: sync the schema, copy the data, check it
async function direction(src, tgt) {
  const started = Date.now();
  const base = {
    sourceConnectionId: src.conn.id,
    sourceSchema: 'shop',
    targetConnectionId: tgt.conn.id,
    targetSchema: 'warehouse',
    tables: [],
  };
  // Tables now, keys later: the target may still hold another direction's rows, so the foreign keys are added
  // once the copy has replaced them (a recreated parent table would otherwise orphan the old child rows).
  const request = { ...base, options: { existingTableStrategy: 'DROP_AND_CREATE' } };
  const plan = await api.post('/schema/plan', request);
  const recreate = plan.tables.filter((t) => t.action === 'RECREATE').map((t) => t.targetTable);
  const apply = async (phase, what) => {
    const applied = await api.post('/schema/apply', { ...request, phase, confirmDropTables: recreate });
    if (applied.status !== 'SUCCESS') {
      const bad = applied.statements.find((s) => !s.success);
      throw new Error(`${what} ${applied.status}: ${bad?.error ?? ''}\n        ${bad?.sql ?? ''}`.trim());
    }
  };
  await apply('TABLES', 'schema apply (tables)');

  const created = await api.post('/migrations', {
    ...base,
    name: `Cross-engine ${src.label} → ${tgt.label} (${run})`,
    description: 'tests/cross-engine.mjs',
    options: { loadMode: 'TRUNCATE_INSERT', parallelism: 4, compareAfterRun: true },
    startNow: true,
  });
  let m = created;
  const deadline = Date.now() + 15 * 60_000;
  while (!TERMINAL.has(m.status)) {
    if (Date.now() > deadline) throw new Error(`migration ${m.id} still ${m.status} after 15 minutes`);
    await sleep(1500);
    m = await api.get(`/migrations/${created.id}`);
  }
  const compared = await compareFindings(m);
  if (m.status !== 'COMPLETED' || compared.problem) {
    const failed = m.tables.filter((t) => t.errorMessage || t.validation === 'MISMATCH');
    const why = [m.errorMessage, ...failed.map((t) => `${t.sourceTable}: ${t.errorMessage ?? t.validation}`)];
    throw new Error(`migration ${m.id} ${m.status}: ${[...why, compared.problem].filter(Boolean).join('; ')}`);
  }

  await apply('FOREIGN_KEYS', 'schema apply (foreign keys)');

  const problems = [];
  for (const [table, n] of Object.entries(EXPECTED_ROWS)) {
    const { rows } = await api.get(`/connections/${tgt.conn.id}/tables/count?schema=warehouse&table=${table}`);
    if (rows !== n) problems.push(`${table} has ${fmt(rows)} rows, expected ${fmt(n)}`);
  }
  const preview = await api.get(`/connections/${tgt.conn.id}/tables/preview?schema=warehouse&table=customers&limit=60`);
  const col = (name) => preview.columns.findIndex((c) => c.toLowerCase() === name);
  const cities = new Set(preview.rows.map((r) => r[col('city')]));
  const names = new Set(preview.rows.map((r) => r[col('last_name')]));
  for (const text of ['München', 'São Paulo', '東京', 'Kraków'])
    if (!cities.has(text)) problems.push(`city "${text}" missing or changed`);
  if (!names.has('Müller')) problems.push('last name "Müller" missing or changed');
  if (problems.length) throw new Error(problems.join('; '));

  return {
    seconds: (Date.now() - started) / 1000,
    rows: m.rowsWritten,
    rate: m.rowsPerSecond,
    warnings: plan.summary.warnings,
    compareSeconds: compared.seconds,
  };
}

/** What the data compare after the run found: a problem (a line) unless every row matches its source. */
async function compareFindings(m) {
  const c = m.comparison;
  if (!c) return { problem: 'no data compare after the run' };
  const seconds = (c.durationMs ?? 0) / 1000;
  if (c.status === 'EQUAL') return { seconds };
  const d = await api.get(`/migrations/${m.id}/comparisons/${c.id}`);
  const tables = d.tables
    .filter((t) => t.status !== 'EQUAL')
    .map((t) => {
      const counts = `${fmt(t.missing)} missing, ${fmt(t.different)} different, ${fmt(t.extra)} extra`;
      const first = t.samples.find((x) => x.kind === 'DIFFERENT') ?? t.samples[0];
      const example = !first
        ? ''
        : first.columns.length
          ? `, e.g. ${first.key}: ${first.columns.map((x) => `${x.column} ${JSON.stringify(x.source)} → ${JSON.stringify(x.target)}`).join(', ')}`
          : `, e.g. ${first.kind.toLowerCase()} ${first.key}`;
      const columns = Object.keys(t.columns).length ? ` [columns: ${Object.keys(t.columns).join(', ')}]` : '';
      return `${t.sourceTable} ${t.status}${t.message ? ` (${t.message})` : ''}: ${counts}${columns}${example}`;
    });
  return { seconds, problem: `data compare ${c.status}${c.message ? ` (${c.message})` : ''}: ${tables.join('; ')}` };
}

console.log(`\nDirections (${ready.length * ready.length})`);
const results = [];
for (const src of ready) {
  for (const tgt of ready) {
    const label = `${src.label} → ${tgt.label}`;
    try {
      const r = await direction(src, tgt);
      results.push({ src, tgt, ok: true, ...r });
      console.log(
        `  PASS  ${label.padEnd(26)} ${fmt(r.rows)} rows in ${r.seconds.toFixed(1)} s ` +
          `(copy ${fmt(Math.round(r.rate))} rows/s, every row compared equal in ${r.compareSeconds.toFixed(1)} s), ` +
          `${r.warnings} type-mapping note(s)`,
      );
    } catch (e) {
      results.push({ src, tgt, ok: false, error: e.message });
      console.log(`  FAIL  ${label.padEnd(26)} ${e.message}`);
      annotate('error', label, e.message);
    }
  }
}

// ---- 3. summary grid
const w = Math.max(...ready.map((r) => r.label.length)) + 2;
console.log(`\n${'from \\ to'.padEnd(w)}${ready.map((r) => r.label.padEnd(w)).join('')}`);
for (const src of ready) {
  const cells = ready.map((tgt) => {
    const r = results.find((x) => x.src === src && x.tgt === tgt);
    return (r.ok ? `ok ${r.seconds.toFixed(0)}s` : 'FAIL').padEnd(w);
  });
  console.log(`${src.label.padEnd(w)}${cells.join('')}`);
}
const failed = results.filter((r) => !r.ok).length;
console.log(`\n${results.length - failed}/${results.length} directions passed.`);

// On GitHub: the grid on the run's summary page, and the outcome as a notice.
const cell = (src, tgt) => {
  const r = results.find((x) => x.src === src && x.tgt === tgt);
  return r.ok ? `✅ ${r.seconds.toFixed(0)} s` : '❌';
};
summary(
  [
    `### Cross-engine: ${results.length - failed}/${results.length} directions passed`,
    '',
    `| from \\ to | ${ready.map((r) => r.label).join(' | ')} |`,
    `|---|${ready.map(() => '---').join('|')}|`,
    ...ready.map((src) => `| **${src.label}** | ${ready.map((tgt) => cell(src, tgt)).join(' | ')} |`),
  ].join('\n'),
);
// every direction in one annotation (GitHub shows at most ten error annotations per step)
annotate(
  'notice',
  'Cross-engine results',
  results
    .map((r) =>
      r.ok
        ? `PASS ${r.src.label} → ${r.tgt.label} (${r.seconds.toFixed(0)} s)`
        : `FAIL ${r.src.label} → ${r.tgt.label}: ${r.error.split('\n')[0].slice(0, 160)}`,
    )
    .join('\n'),
);
annotate(
  failed || (required && skipped) ? 'error' : 'notice',
  'Cross-engine',
  `${results.length - failed}/${results.length} directions passed` +
    (skipped ? `, ${skipped} sample(s) not answering` : ''),
);
process.exit(failed || (required && skipped) ? 1 : 0);

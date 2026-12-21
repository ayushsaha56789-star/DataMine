// End-to-end check of the DataMine UI in a real browser (headless Chrome) against the real backend and the sample
// PostgreSQL: sign-in, a connection, the explorer, the SQL workspace, schema sync, a migration with transforms and its
// preview, watching it and the bell, a data compare (equal, then three rows changed on the target), users, roles, a
// webhook, audit, system health and the encryption keys, sessions (a reload keeps the sign-in, which no script can
// read; signing out everywhere else; signing out), a new user choosing a password of their own, and what a viewer
// may not see. 91 checks; screenshots go to tests/output/ui.
//
//   cd tests && npm ci && npm run ui
//
// Needs: DataMine (scripts/start.sh), the sample PostgreSQL (scripts/sample-pg.sh start) and Chrome. The page runs
// under DataMine's Content-Security-Policy: a script or style it refuses is an error in the console, and fails the
// test. DATAMINE_URL=https://... runs it over HTTPS.
// Each run empties the warehouse schema of the sample first and uses new names, so it can run again and again.
import fs from 'node:fs';
import path from 'node:path';
import pg from 'pg';
import puppeteer from 'puppeteer-core';
import {
  ADMIN,
  Api,
  BASE_URL,
  OUTPUT_DIR,
  SAMPLES,
  SAMPLE_PG_DIRECT,
  checker,
  findChrome,
  sleep,
} from './lib/common.mjs';

const out = path.join(OUTPUT_DIR, 'ui');
fs.mkdirSync(out, { recursive: true });
const db = new pg.Client(SAMPLE_PG_DIRECT);
await db.connect().catch((e) => {
  console.error(
    `Cannot reach the sample PostgreSQL at ${SAMPLE_PG_DIRECT.host}:${SAMPLE_PG_DIRECT.port} (${e.message}).`,
  );
  console.error('Start it with scripts/sample-pg.sh start (or see tests/README.md).');
  process.exit(2);
});
const sql = async (text) => (await db.query(text)).rows;
const scalar = async (text) => Object.values((await sql(text))[0] ?? {})[0];

const SAMPLE = SAMPLES.postgresql.request;
const run = Date.now().toString(36).slice(-5);
const CONN = `Sample PostgreSQL (ui test ${run})`;
const VIEWER = `ui.viewer.${run}`;
const MIGRATION = `Shop to warehouse (ui test ${run})`;
const WEBHOOK = `#ui-test-${run}`;
const SAVED_QUERY = `Customers per country (ui test ${run})`;
const { check, failures } = checker();

await sql('DROP SCHEMA IF EXISTS warehouse CASCADE; CREATE SCHEMA warehouse');

const browser = await puppeteer.launch({
  executablePath: findChrome(),
  headless: true,
  args: ['--no-sandbox', '--window-size=1440,900'],
  // over HTTPS with the certificate of DataMine's own authority, which this Chrome does not know
  acceptInsecureCerts: BASE_URL.startsWith('https:'),
});
const page = await browser.newPage();
await page.setViewport({ width: 1440, height: 900 });
const problems = [];
page.on('pageerror', (e) => problems.push(`[pageerror] ${e.message}`));
page.on('console', (m) => m.type() === 'error' && problems.push(`[console] ${m.text()} ${m.location()?.url ?? ''}`));
page.on('response', (r) => {
  if (r.url().includes('/api/') && r.status() >= 500)
    problems.push(`[http ${r.status()}] ${r.request().method()} ${r.url()}`);
});

const text = () => page.evaluate(() => document.body.innerText);
async function waitText(t, timeout = 15000) {
  try {
    await page.waitForFunction((t) => document.body.innerText.includes(t), { timeout }, t);
    return true;
  } catch {
    return false;
  }
}
async function click(label, selector = 'button, a', exact = false) {
  const ok = await page.evaluate(
    (label, selector, exact) => {
      const els = [...document.querySelectorAll(selector)].filter((e) => e.offsetParent !== null && !e.disabled);
      const norm = (e) => e.textContent.replace(/\s+/g, ' ').trim();
      const el = els.find((e) => (exact ? norm(e) === label : norm(e).includes(label)));
      el?.click();
      return !!el;
    },
    label,
    selector,
    exact,
  );
  if (!ok) problems.push(`[test] nothing to click: "${label}" (${selector})`);
  await sleep(500);
  return ok;
}
async function fill(selector, value) {
  if (!(await page.$(selector))) return problems.push(`[test] missing field ${selector}`);
  await page.click(selector, { clickCount: 3 });
  await page.keyboard.press('Backspace');
  await page.type(selector, value);
}
const shot = (name) => page.screenshot({ path: path.join(out, `${name}.png`), fullPage: true });
/** Whether a condition in the page comes true in time. */
const becomes = (fn, timeout, ...args) =>
  page.waitForFunction(fn, { timeout }, ...args).then(
    () => true,
    () => false,
  );
async function onCard(name, button) {
  await page.evaluate(
    (name, button) => {
      const card = [...document.querySelectorAll('article.conn')].find((c) => c.textContent.includes(name));
      [...(card?.querySelectorAll('button') ?? [])].find((b) => b.textContent.includes(button))?.click();
    },
    name,
    button,
  );
  await sleep(500);
}
async function pickSourceAndTarget() {
  await click(CONN, 'button.tile');
  await sleep(1200);
  await click('folder shop', 'button.chip', true);
  await click('Next', 'button');
  await click(CONN, 'button.tile');
  await sleep(1200);
  await click('folder warehouse', 'button.chip', true);
  await click('Next', 'button');
  await sleep(1200);
  await click('Select all', 'button');
  await click('Next', 'button');
}

// 1. Sign in
await page.goto(`${BASE_URL}/login`, { waitUntil: 'networkidle2' });
await page.type('#username', ADMIN.username);
await page.type('#password', 'wrong-password');
await page.keyboard.press('Enter');
check('a wrong password is refused with the server message', await waitText('Invalid username or password'));
await fill('#password', ADMIN.password);
await page.keyboard.press('Enter');
check('admin signs in and lands on the dashboard', await waitText('move some data', 15000));
await sleep(1500);
await shot('01-dashboard');

// 2. A connection: fill the form, test it before saving, save, test the saved one
await page.goto(`${BASE_URL}/connections?new=1`, { waitUntil: 'networkidle2' });
await sleep(800);
await click('PostgreSQL', 'button.engine');
await fill('#cf-name', CONN);
await fill('#cf-host', SAMPLE.host);
await fill('#cf-port', String(SAMPLE.port));
await fill('#cf-db', SAMPLE.database);
await fill('#cf-user', SAMPLE.username);
await fill('#cf-pass', SAMPLE.password);
await click('Test', '.drawer-foot button');
check('testing the unsaved connection succeeds', await waitText('Connected in', 20000));
await shot('02-connection-form');
await click('Save connection', 'button');
check(
  'the connection is saved and listed',
  (await waitText(CONN, 10000)) && (await waitText('Connection saved', 5000)),
);
await sleep(800);
await onCard(CONN, 'Test');
check('testing the saved connection updates its card', await waitText('is reachable', 15000));
await sleep(1500);
check('the card shows the server version', /PostgreSQL \d+/.test(await text()));
await shot('03-connections');

// 3. Explorer
await onCard(CONN, 'Explore');
await sleep(1500);
await page.select('select.schema-select', 'shop');
await sleep(1500);
await click('customers', 'button.titem');
check('the explorer shows the columns', await waitText('credit_limit', 10000));
await click('Data', '.seg button');
check('the explorer shows rows', await waitText('rows shown', 10000));
check('the rows hold the sample data', (await text()).includes('@Example.COM'));
await click('Count rows', 'button');
check('counting rows works', await waitText('2,000 rows', 10000));
await shot('04-explorer');

// 3b. SQL workspace: the explorer hands its table over; a grouped query, a refused one, history and a saved query
/** A page that has just arrived fades in (a view transition), and until it has, clicks reach no element. */
const settled = () => becomes(() => !document.activeViewTransition, 5000);
async function typeQuery(sql) {
  await settled();
  await page.click('dm-sql-editor textarea');
  await page.keyboard.down('Control');
  await page.keyboard.press('a');
  await page.keyboard.up('Control');
  await page.keyboard.press('Backspace');
  await page.keyboard.type(sql);
  await page.keyboard.press('Escape'); // closes the completion list, if it opened
}
async function runQuery() {
  await settled();
  await page.click('dm-sql-editor textarea');
  await page.keyboard.down('Control');
  await page.keyboard.press('Enter');
  await page.keyboard.up('Control');
}
await click('Query', 'a.btn');
check('the explorer opens its table in the SQL workspace and runs it', await waitText('first 1,000 rows', 20000));
await typeQuery('SELECT country, COUNT(*) AS customers FROM shop.customers GROUP BY country ORDER BY customers DESC');
await runQuery();
await becomes(() => document.querySelector('.rgrid th:nth-child(3)')?.textContent.includes('customers'), 15000);
const perCountry = await page.evaluate(() =>
  [...document.querySelectorAll('.rgrid tbody tr td:nth-child(3)')].map((td) => Number(td.textContent.trim())),
);
check(
  'a grouped query: the counts per country add up to 2,000',
  perCountry.length > 1 && perCountry.reduce((a, b) => a + b, 0) === 2000,
  `${perCountry.length} countries`,
);
await shot('04b-sql-workspace');
await typeQuery('DELETE FROM shop.customers');
await runQuery();
check('a DELETE is refused: only reading is allowed', await waitText('Only reading is allowed here', 15000));
await click('History', '.out-tabs button');
check(
  'the history lists the query that ran and the refused one',
  await becomes(
    () => /Ran[\s\S]*Refused|Refused[\s\S]*Ran/.test(document.querySelector('.entries')?.innerText ?? ''),
    10000,
  ),
);
await typeQuery('SELECT country, COUNT(*) AS customers FROM shop.customers GROUP BY country');
await page.keyboard.down('Control');
await page.keyboard.press('s');
await page.keyboard.up('Control');
await sleep(800);
await fill('#sq-name', SAVED_QUERY);
await click('Save', 'dm-drawer button.btn-primary');
await click('Saved', '.out-tabs button');
check('a query is saved and listed', await waitText(SAVED_QUERY, 10000));

// 4. Schema sync shop → warehouse
await page.goto(`${BASE_URL}/schema-sync`, { waitUntil: 'networkidle2' });
await sleep(1000);
await pickSourceAndTarget();
await click('Compare & plan', 'button');
check('the plan is built', await waitText('Full script', 20000));
const plan = await text();
check('the plan creates the four tables', /CREATE\s*\n?\s*4/.test(plan) || plan.includes('Create 4'));
await shot('05-sync-plan');
await click('Apply', '.apply button.btn-primary');
await sleep(600);
await click('Apply now', '.dialog button');
check('applying succeeds', await waitText('The target schema is in sync', 30000));
check(
  'the four tables exist in the target',
  Number(await scalar("select count(*) from information_schema.tables where table_schema = 'warehouse'")) === 4,
);
const fkCount = () =>
  scalar(
    "select count(*) from information_schema.table_constraints where table_schema = 'warehouse' and constraint_type = 'FOREIGN KEY'",
  );
check('the three foreign keys were added', Number(await fkCount()) === 3);
await shot('06-sync-result');
await click('Compare again', 'button');
check(
  'a second compare finds everything up to date',
  (await waitText('Already in sync', 20000)) || (await waitText('Up to date', 5000)),
);
await page.goto(`${BASE_URL}/schema-sync/history`, { waitUntil: 'networkidle2' });
check('the history lists the run', await waitText('Success', 10000));

// 5. Migration with transforms, checked in the preview first
await page.goto(`${BASE_URL}/migrations/new`, { waitUntil: 'networkidle2' });
await sleep(1000);
await pickSourceAndTarget();
await page.evaluate(() => {
  const item = [...document.querySelectorAll('.titem')].find((e) => e.textContent.includes('customers'));
  item?.querySelector('button.btn-primary')?.click();
});
await sleep(2000);
async function addTransform(column, label) {
  await page.evaluate((column) => {
    const row = [...document.querySelectorAll('.crow')].find((r) =>
      r.querySelector('.src')?.textContent.trim().startsWith(column),
    );
    row?.querySelector('button.add')?.click();
  }, column);
  await sleep(400);
  await click(label, 'button.tcard');
}
await addTransform('email', 'Trim spaces');
await addTransform('email', 'lower case');
await addTransform('phone', 'Mask characters');
await click('Run preview', 'button');
check('the transform preview runs on real rows', await waitText('TRIM → LOWERCASE', 15000));
await sleep(1500);
const preview = await text();
check('the preview shows trimmed, lower-case e-mails', /shopper\d+@example\.com/.test(preview));
check('the preview shows masked phone numbers', /\*{6,}\d{4}/.test(preview));
await shot('07-transform-preview');
await click('Use these settings', 'button');
await click('Next', 'button');
await click('Next', 'button');
await fill('#m-name', MIGRATION);
await click('Create & start', 'button');
check('the migration starts and opens its page', await waitText(MIGRATION, 20000));
check('the migration completes', await waitText('Completed', 120000));
await sleep(2500);
await shot('08-migration-done');
const detail = await text();
check('every table matches its row count', (detail.match(/match/g) ?? []).length >= 4);
check('the log shows the run finishing', /finished/i.test(detail));
check('100,000 order lines copied', Number(await scalar('select count(*) from warehouse.order_items')) === 100000);
check(
  'order totals copied exactly',
  (await scalar('select sum(total)::text from warehouse.orders')) === '149702994.00',
);
check(
  'e-mails trimmed and lower-cased',
  (await scalar('select email from warehouse.customers where id = 1')) === 'shopper1@example.com',
);
check('phone numbers masked', /^\*+\d{4}$/.test(await scalar('select phone from warehouse.customers where id = 1')));
check(
  'accents and Japanese kept',
  (await scalar("select string_agg(city, ',' order by id) from warehouse.customers where id in (1, 4)")) ===
    'München,東京',
);
check('foreign keys restored after the load', Number(await fkCount()) === 3);

// 6. Watching the migration, and the bell: the run that just ended is there (it checks every 15 seconds)
await click('Watch', 'button.watch');
check('watching the migration', await waitText('Watching', 5000));
const rang = await becomes(() => document.querySelector('dm-notification-bell .badge'), 25000);
await page.click('dm-notification-bell button.bell');
check('the bell has the finished run', rang && (await waitText(`${MIGRATION} completed`, 5000)));
await shot('09-bell');
await page.click('dm-notification-bell button[aria-label="Mark all read"]');
check(
  'mark all read clears the badge',
  await becomes(() => !document.querySelector('dm-notification-bell .badge'), 5000),
);
await page.keyboard.press('Escape');

// 6b. Data compare: the copy matches its source (after the column settings); then three rows changed on the target
// behind DataMine's back are found, with their keys and values
const migrationUrl = page.url();
await click('Compare now', 'dm-data-compare button');
check('a data compare finds the copy equal to its source', await waitText('Source and target match', 90000));
await shot('09b-compare-equal');
const priceBefore = await scalar('select price::text from warehouse.products where id = 7');
await sql('update warehouse.products set price = price + 1 where id = 7');
const priceAfter = await scalar('select price::text from warehouse.products where id = 7');
const [gone] = await sql(
  'delete from warehouse.order_items where (order_id, line_no) = ' +
    '(select order_id, line_no from warehouse.order_items order by order_id, line_no limit 1) returning order_id, line_no',
);
await sql(
  "insert into warehouse.products (id, sku, name, category, price, in_stock) values (100001, 'UI-EXTRA', 'Extra', 'Test', 1.00, true)",
);
await click('Compare again', 'dm-data-compare button');
check('a second compare finds two tables different', await waitText('2 tables of 4 differ', 90000));
check(
  'it counts one row different, one missing and one extra',
  await waitText('Rows: 1 different, 1 missing on the target, 1 extra on the target.', 5000),
);
await click('products', 'dm-data-compare button.thead');
await click('order_items', 'dm-data-compare button.thead');
await sleep(800);
const found = await page.evaluate(() => document.querySelector('dm-data-compare')?.innerText ?? '');
check(
  'the changed price shows with both values',
  found.includes('id=7') && found.includes(priceBefore) && found.includes(priceAfter),
  `${priceBefore} → ${priceAfter}`,
);
check(
  'the deleted line shows as missing, the added product as extra',
  found.includes(`order_id=${gone.order_id}, line_no=${gone.line_no}`) && found.includes('id=100001'),
);
check('the log has the compare', await waitText('Data compare finished', 10000));
await shot('09c-compare-different');

// 6c. The migration's report: a page to print or save as PDF, and its tables as CSV
await click('Report', 'a.btn');
check(
  'the report shows the migration, its tables and the latest compare',
  (await waitText('Latest data compare', 15000)) && (await text()).includes(MIGRATION),
);
check(
  'the report is ready to print',
  await becomes(() => document.querySelector('.report-bar .btn-primary')?.disabled === false, 15000),
);
const report = await text();
check(
  'it lists the four tables, every row count matching',
  ['customers', 'products', 'orders', 'order_items'].every((t) => report.includes(t)) &&
    (report.match(/\bmatch\b/g) ?? []).length >= 4 &&
    report.includes('100,000'),
);
check('it says the compare found two tables different', report.includes('2 of 4 tables were different'));
await settled();
await shot('09d-report');
const downloads = path.join(out, 'downloads');
fs.rmSync(downloads, { recursive: true, force: true });
fs.mkdirSync(downloads, { recursive: true });
const cdp = await page.createCDPSession();
await cdp.send('Browser.setDownloadBehavior', { behavior: 'allow', downloadPath: downloads });
await click('Download CSV', '.report-bar button');
let csvLines = [];
for (let i = 0; i < 20 && !csvLines.length; i++) {
  await sleep(250);
  const file = fs.readdirSync(downloads).find((f) => f.endsWith('-report.csv'));
  if (file) csvLines = fs.readFileSync(path.join(downloads, file), 'utf8').trim().split(/\r?\n/);
}
check(
  'its tables download as CSV, one line each',
  csvLines.length === 5 &&
    csvLines[0].includes('Source table,Target table,Status') &&
    csvLines.some((l) => l.startsWith('order_items,order_items,Done,100000,100000,100000')),
  csvLines.slice(0, 2).join(' / '),
);

// 6d. The command palette finds things by name, and keeps what was opened among the recent items
await page.goto(`${BASE_URL}/connections`, { waitUntil: 'networkidle2' });
await sleep(800);
await page.keyboard.down('Control');
await page.keyboard.press('k');
await page.keyboard.up('Control');
await page.keyboard.type(`ui test ${run}`);
check(
  'the command palette finds the migration, the connection and the saved query',
  await becomes((names) => names.every((n) => document.querySelector('.cp-list')?.innerText.includes(n)), 10000, [
    MIGRATION,
    CONN,
    SAVED_QUERY,
  ]),
);
await shot('09e-palette');
await page.evaluate(
  (name) => [...document.querySelectorAll('.cp-list [role=option]')].find((o) => o.innerText.includes(name))?.click(),
  MIGRATION,
);
check('choosing the migration opens it', await becomes((url) => location.href === url, 10000, migrationUrl));
await page.keyboard.down('Control');
await page.keyboard.press('k');
await page.keyboard.up('Control');
check(
  'the palette lists it among the recent items',
  await becomes((name) => document.querySelector('.cp-list [role=option]')?.innerText.includes(name), 5000, MIGRATION),
);
await page.keyboard.press('Escape');
await sleep(400);

// 6e. Keyboard shortcuts: g then m goes to the migrations, ? lists every shortcut
await page.keyboard.press('g');
await page.keyboard.press('m');
check('g then m opens the migrations', await becomes(() => location.pathname === '/migrations', 8000));
await sleep(800);
await page.keyboard.type('?');
check('? lists the keyboard shortcuts', await becomes(() => !!document.querySelector('.dialog.keys'), 5000));
await page.keyboard.press('Escape');
await becomes(() => !document.querySelector('.dialog.keys'), 3000);

// 6f. Bulk actions: two drafts (made through the API) are deleted together, from the list filtered by connection
const api = new Api();
await api.login(ADMIN);
const copied = await api.get(`/migrations/${migrationUrl.split('/').pop()}`);
const drafts = [];
for (const n of [1, 2]) {
  drafts.push(
    await api.post('/migrations', {
      name: `Bulk draft ${n} (ui test ${run})`,
      description: 'tests/ui-e2e.mjs',
      sourceConnectionId: copied.sourceConnectionId,
      sourceSchema: copied.sourceSchema,
      targetConnectionId: copied.targetConnectionId,
      targetSchema: copied.targetSchema,
      tables: [{ sourceTable: 'products', targetTable: 'products_bulk' }],
    }),
  );
}
await page.goto(`${BASE_URL}/migrations`, { waitUntil: 'networkidle2' });
await sleep(800);
await page.select('select.pick-conn', copied.sourceConnectionId);
check(
  'filtering by connection lists the three migrations of this test',
  await becomes(
    (n) => document.querySelectorAll('.mig-row').length === 3 && location.search.includes('connection='),
    10000,
  ),
);
const pick = (name) =>
  page.evaluate((name) => {
    const row = [...document.querySelectorAll('.mig-row')].find((r) => r.innerText.includes(name));
    row?.querySelector('input[type=checkbox]')?.click();
    return !!row;
  }, name);
await pick(drafts[0].name);
await page.evaluate(() => document.activeElement?.blur());
await page.keyboard.press('Escape');
check('Esc clears the selection', await becomes(() => !document.querySelector('.bulk-bar'), 3000));
await pick(drafts[0].name);
await pick(drafts[1].name);
await click('Delete', '.bulk-bar button');
await click('Delete 2', '.dialog button', true);
check(
  'both drafts are deleted together',
  (await waitText('2 deleted', 10000)) &&
    (await becomes((name) => !document.body.innerText.includes(name), 10000, `Bulk draft 1 (ui test ${run})`)),
);
await settled();
await shot('09f-bulk-deleted');
const left = await Promise.all(drafts.map((d) => api.get(`/migrations/${d.id}`, { allow: [404] }).catch(() => null)));
check(
  'and are gone on the server',
  left.every((m) => m?.status === 404 || m?.detail?.includes('was not found')),
  JSON.stringify(left.map((m) => m?.status ?? m?.detail)),
);

// 7. Administration: create a viewer, look at roles, add and delete a webhook, audit and system health
await page.goto(`${BASE_URL}/admin/users`, { waitUntil: 'networkidle2' });
await sleep(800);
await click('New user', 'button');
await fill('#u-name', VIEWER);
await fill('#u-full', 'UI Test Viewer');
await fill('#u-pass', 'Viewer123x');
await click('Create user', 'button');
check('a user is created', await waitText(`@${VIEWER}`, 10000));
check(
  '... who must choose a password of their own at the first sign-in',
  await becomes(
    (name) =>
      [...document.querySelectorAll('tbody tr')].some(
        (tr) => tr.textContent.includes(`@${name}`) && tr.querySelector('[data-test=must-change]'),
      ),
    5000,
    VIEWER,
  ),
);
await page.goto(`${BASE_URL}/admin/roles`, { waitUntil: 'networkidle2' });
check('roles and the permission matrix load', await waitText('Permission matrix', 10000));
await page.goto(`${BASE_URL}/admin/integrations`, { waitUntil: 'networkidle2' });
check(
  'the integrations page loads',
  (await waitText('Where should DataMine report?', 10000)) || (await waitText('webhook', 2000)),
);
await click('New webhook', 'button');
await click('Slack', 'button.kind-pick');
await fill('#h-name', WEBHOOK);
await fill('#h-url', 'http://169.254.169.254/latest/meta-data/');
await click('Add webhook', '.drawer-foot button');
check('a webhook to a private address is refused', await waitText('private or local network', 10000));
await fill('#h-url', `https://hooks.slack.com/services/T00000000/B00000000/ui${run}`);
await click('Add webhook', '.drawer-foot button');
check(
  'a webhook is added and its signing secret shown once',
  (await waitText('is ready', 10000)) && /whsec_[A-Za-z0-9_-]{43}/.test(await text()),
);
await shot('10-webhook-secret');
await click('Done', '.drawer-foot button');
check('the webhook is listed, with only a hint of its address', await waitText('https://hooks.slack.com/…', 5000));
await page.evaluate((name) => {
  const card = [...document.querySelectorAll('article.hook')].find((a) => a.textContent.includes(name));
  card?.querySelector('button[aria-label="Delete webhook"]')?.click();
}, WEBHOOK);
await sleep(500);
await click('Delete webhook', 'dm-confirm-host button');
check('and deleted', await becomes((name) => !document.body.innerText.includes(name), 8000, WEBHOOK));
await page.goto(`${BASE_URL}/admin/audit`, { waitUntil: 'networkidle2' });
check(
  'the audit trail shows the schema apply and the migration',
  (await waitText('schema apply', 10000)) && (await waitText('migration start', 5000)),
);
await page.goto(`${BASE_URL}/admin/system`, { waitUntil: 'networkidle2' });
check('system health: all six services up', await waitText('All systems go', 15000));
check(
  'the encryption keys: passwords and webhooks on one current key, none unreadable',
  await becomes(() => {
    const t = document.querySelector('section.keys')?.innerText ?? '';
    return (
      (t.match(/current key [A-Za-z0-9_-]{8}/g) ?? []).length === 2 &&
      t.includes('Saved database passwords') &&
      t.includes('Webhook addresses and secrets') &&
      !t.includes('cannot be read') &&
      !t.includes('Two different')
    );
  }, 10000),
);
await shot('11-system');

// 7b. Sessions: a reload keeps the sign-in, which no script in the page can read; the profile lists where you are
// signed in and signs out everywhere else (here: this test's API client); signing out ends the session
await page.reload({ waitUntil: 'networkidle2' });
check(
  'a reload keeps you signed in',
  (await waitText('Saved database passwords', 15000)) && page.url().includes('/admin/system'),
  page.url(),
);
const readable = await page.evaluate(() => ({
  tokens: [...Object.values(localStorage), ...Object.values(sessionStorage)].filter((v) => /eyJ[\w-]+\.eyJ/.test(v))
    .length,
  cookie: document.cookie,
}));
check(
  'no script in the page can read the sign-in: no token stored, and the session cookie is HttpOnly',
  readable.tokens === 0 && !readable.cookie.includes('datamine_session'),
  `${readable.tokens} token(s); document.cookie: "${readable.cookie}"`,
);
await page.goto(`${BASE_URL}/profile`, { waitUntil: 'networkidle2' });
check(
  'the profile lists where you are signed in: this browser, and this test’s API client',
  (await waitText('this browser', 15000)) && (await text()).includes('Node.js'),
);
const badge = await page.evaluate(() => {
  const chip = document.querySelector('[data-test=sessions] .chip');
  return chip ? Math.round(chip.getBoundingClientRect().width) : 0;
});
check('... with "this browser" as a small badge beside the name', badge > 0 && badge < 160, `${badge} px wide`);
await click('Sign out everywhere else', '[data-test=sessions] button');
await click('Sign out everywhere else', 'dm-confirm-host button');
check(
  'signing out everywhere else keeps this browser signed in',
  (await waitText('Signed out everywhere else', 10000)) && !page.url().includes('/login'),
);
const apiRenewal = await api.renew().catch(() => null);
check('... and the API client can no longer renew its token', apiRenewal === null);
await shot('11b-sessions');
await page.click('button[aria-label="Account menu"]');
await page.waitForSelector('.menu-item.danger', { visible: true, timeout: 5000 }); // the menu opens a frame later
await click('Sign out', '.menu-item');
check('signing out goes to the sign-in page', await becomes(() => location.pathname === '/login', 10000));
await page.goto(`${BASE_URL}/`, { waitUntil: 'networkidle2' });
check(
  '... and a reload stays there: the session has ended',
  await becomes(() => location.pathname === '/login', 10000),
);

// 8. Roles: the viewer sees and may do less. An administrator chose their password, so first they choose their own.
await page.goto(`${BASE_URL}/login`, { waitUntil: 'networkidle2' });
await page.type('#username', VIEWER);
await page.type('#password', 'Viewer123x');
await page.keyboard.press('Enter');
check(
  'the viewer must first choose a password of their own',
  await becomes(() => location.pathname === '/change-password', 15000),
);
check('... asked only for the new one: the one they signed in with is known', !(await page.$('#cp-current')));
await fill('#cp-next', 'Viewer123x');
await fill('#cp-confirm', 'Viewer123x');
await click('Save and continue', 'button[type=submit]');
check(
  '... and will not take the one the administrator chose',
  await waitText('Choose a password other than the one you were given', 10000),
);
await shot('12a-choose-password');
await fill('#cp-next', 'Viewer-own-123x');
await fill('#cp-confirm', 'Viewer-own-123x');
await click('Save and continue', 'button[type=submit]');
check('the viewer signs in', await waitText('move some data', 15000));
await sleep(1500);
const nav = await page.evaluate(() => document.querySelector('.sidebar')?.innerText ?? '');
check(
  'the viewer sees no admin pages',
  !nav.includes('Users') && !nav.includes('Audit trail') && !nav.includes('Integrations'),
);
check('the viewer sees no explorer (it needs CONNECTION_USE)', !nav.includes('Explorer'));
check('the viewer sees no SQL workspace (it needs QUERY_RUN)', !nav.includes('SQL workspace'));
await page.goto(`${BASE_URL}/sql`, { waitUntil: 'networkidle2' });
await sleep(1200);
check('the viewer is sent away from the SQL workspace', !page.url().includes('/sql'), page.url());
await page.goto(`${BASE_URL}/migrations`, { waitUntil: 'networkidle2' });
await sleep(1200);
check('the viewer cannot create migrations', !(await text()).includes('New migration'));
check(
  'nor select migrations for bulk actions (they need MIGRATION_RUN)',
  (await page.$$('.mig-row')).length > 0 && !(await page.$('.mig-row input[type=checkbox]')),
);
await page.goto(`${BASE_URL}/admin/users`, { waitUntil: 'networkidle2' });
await sleep(1200);
check('the viewer is sent away from an admin address', !page.url().includes('/admin/users'), page.url());
await page.goto(migrationUrl, { waitUntil: 'networkidle2' });
check('the viewer sees the data compare', await waitText('2 tables of 4 differ', 15000));
await click('products', 'dm-data-compare button.thead');
await sleep(800);
const hidden = await page.evaluate(() => document.querySelector('dm-data-compare')?.innerText ?? '');
check(
  'but not its keys and values (they need the permission to use connections)',
  hidden.includes('Keys and values are hidden') && !hidden.includes('id=7') && !hidden.includes('Compare again'),
);
await shot('12-viewer');

await browser.close();
await db.end();
// Expected in the browser console: the wrong password (401), the webhook to a private address and the refused
// DELETE in the SQL workspace (400 each).
const expected = (p) =>
  p.includes('401') ||
  (p.includes('status of 400') &&
    (p.includes('/api/integrations/webhooks') || /\/api\/connections\/[^/]+\/query/.test(p)));
const unexpected = problems.filter((p) => !expected(p));
fs.writeFileSync(path.join(out, 'problems.txt'), `${problems.join('\n')}\n`);
check('no unexpected browser errors', unexpected.length === 0, unexpected.slice(0, 3).join(' | '));
console.log(`\n${failures()} failure(s). Screenshots and problems.txt in ${out}`);
process.exit(failures() ? 1 : 0);

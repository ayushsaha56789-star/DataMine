// Screenshot tour of every DataMine screen in demo mode (the UI's built-in fake backend), for reviewing the look.
//
//   cd frontend && npm run start:mock          (demo mode on http://localhost:4200)
//   cd tests && npm ci && npm run shots -- [dark|light] [only,these,shots]
//
// Pictures go to tests/output/screenshots-<theme>, with problems.txt listing browser errors and warnings.
// The tour uses the demo data (its connection ids and table names), so it does not fit a real backend.
import fs from 'node:fs';
import path from 'node:path';
import puppeteer from 'puppeteer-core';
import { BASE_URL, OUTPUT_DIR, findChrome } from './lib/common.mjs';

const base = BASE_URL;
const theme = process.argv[2] ?? 'dark';
const only = process.argv[3] ? process.argv[3].split(',') : null;
const out = path.join(OUTPUT_DIR, `screenshots-${theme}`);
fs.mkdirSync(out, { recursive: true });

const browser = await puppeteer.launch({
  executablePath: findChrome(),
  headless: true,
  args: ['--no-sandbox', '--disable-gpu', '--window-size=1440,900'],
});
const page = await browser.newPage();
await page.setViewport({ width: 1440, height: 900, deviceScaleFactor: 1 });
const problems = [];
page.on('console', (m) => {
  if (m.type() === 'error' || m.type() === 'warning') problems.push(`[${m.type()}] ${m.text()}`);
});
page.on('pageerror', (e) => problems.push(`[pageerror] ${e.message}`));

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function clickText(text, selector = 'button, a') {
  const ok = await page.evaluate(
    (text, selector) => {
      const els = [...document.querySelectorAll(selector)].filter((e) => e.offsetParent !== null);
      const el = els.find((e) => e.textContent.replace(/\s+/g, ' ').trim().includes(text));
      if (el) {
        el.click();
        return true;
      }
      return false;
    },
    text,
    selector,
  );
  if (!ok) problems.push(`[tour] could not click "${text}"`);
  await sleep(450);
  return ok;
}
async function shot(name, full = true) {
  if (only && !only.includes(name)) return;
  await sleep(900);
  await page.screenshot({ path: path.join(out, `${name}.png`), fullPage: full });
  console.log('shot', name);
}
async function go(path, wait = 1400) {
  await page.goto(base + path, { waitUntil: 'networkidle2' }).catch(() => undefined);
  await sleep(wait);
}

// Theme before anything renders.
await page.evaluateOnNewDocument((t) => {
  localStorage.setItem('dm.theme', t);
}, theme);
// No scrollbars: a full-page capture otherwise widens the page by the scrollbar's width at the last moment, and
// charts that redraw for the new width are caught half-drawn (the real page is fine).
await page.evaluateOnNewDocument(() => {
  document.addEventListener('DOMContentLoaded', () => {
    const style = document.createElement('style');
    style.textContent = 'html { scrollbar-width: none } ::-webkit-scrollbar { display: none }';
    document.head.appendChild(style);
  });
});

await go('/login', 1500);
await shot('01-login', false);
await page.type('#username', 'admin');
await page.type('#password', 'Admin@123');
await page.keyboard.press('Enter');
await sleep(2500);
await shot('02-dashboard');

await go('/connections');
await shot('03-connections');
await clickText('New connection', 'button');
await sleep(700);
await shot('04-connection-form', false);

await go('/explorer?connection=c-ora-hr&schema=HR&table=EMPLOYEES', 2200);
await shot('05-explorer-columns');
await clickText('Data', 'button');
await sleep(1500);
await shot('06-explorer-data');

await go('/schema-sync');
await clickText('Analytics warehouse', 'button'); // not on step 0: source must be HR prod
await go('/schema-sync?source=c-ora-hr&schema=HR');
await shot('07-sync-source');
await clickText('Next', 'button');
await clickText('Analytics warehouse', 'button');
await sleep(900);
await clickText('public', 'button');
await shot('08-sync-target');
await clickText('Next', 'button');
await sleep(900);
await clickText('Select all', 'button');
await shot('09-sync-tables');
await clickText('Next', 'button');
await shot('10-sync-options');
await clickText('Compare & plan', 'button');
await sleep(2500);
await shot('11-sync-plan');

await go('/type-mappings', 1800);
await shot('12-type-mappings');

await go('/migrations', 1800);
await shot('13-migrations');

// The live one is the newest.
const liveId = await page.evaluate(() => document.querySelector('a.mig')?.getAttribute('href'));
await go(liveId ?? '/migrations', 3500);
await shot('14-migration-live');

await go('/migrations/new?source=c-mss-sales&schema=dbo&tables=Customers,Orders', 1500);
await clickText('Next', 'button');
await clickText('Analytics warehouse', 'button');
await sleep(800);
await clickText('staging', 'button');
await clickText('Next', 'button');
await sleep(800);
await shot('15-mig-tables');
await clickText('Next', 'button');
await shot('16-mig-transform-list');
await clickText('Customize', 'button');
await sleep(1500);
// Add TRIM + LOWERCASE on the Email column, then preview.
await page.evaluate(() => {
  const rows = [...document.querySelectorAll('.crow')];
  const email = rows.find((r) => r.textContent.includes('Email'));
  email?.querySelector('button.add')?.click();
});
await sleep(600);
await shot('17-transform-picker', false);
await clickText('Trim spaces', 'button.tcard');
await page.evaluate(() => {
  const rows = [...document.querySelectorAll('.crow')];
  const email = rows.find((r) => r.textContent.includes('Email'));
  email?.querySelector('button.add')?.click();
});
await sleep(400);
await clickText('lower case', 'button.tcard');
await page.evaluate(() => {
  const rows = [...document.querySelectorAll('.crow')];
  const seg = rows.find((r) => r.textContent.includes('Segment'));
  seg?.querySelector('button.add')?.click();
});
await sleep(400);
await clickText('Map values', 'button.tcard');
await clickText('Run preview', 'button');
await sleep(2000);
await shot('18-transform-editor');
await page.evaluate(() => document.querySelector('.drawer-body')?.scrollTo(0, 99999));
await sleep(500);
await page.screenshot({ path: path.join(out, '19-transform-preview.png') });
await clickText('Use these settings', 'button');
await clickText('Next', 'button');
await shot('20-mig-options');
await clickText('Next', 'button');
await shot('21-mig-review');
await clickText('Create & start', 'button');
await sleep(4000);
await shot('22-mig-created');

await go('/admin/users');
await shot('23-users');
await go('/admin/roles');
await shot('24-roles');
await go('/admin/audit');
await shot('25-audit');
await go('/admin/system');
await shot('26-system');
await go('/profile');
await shot('27-profile');
await go('/schema-sync/history');
await shot('28-sync-history');
await go('/nope');
await shot('29-not-found', false);

await page.setViewport({ width: 390, height: 844, deviceScaleFactor: 1 });
await go('/', 2000);
await shot('30-mobile-dashboard', false);

fs.writeFileSync(path.join(out, 'problems.txt'), `${problems.join('\n')}\n`);
console.log(`${problems.length} problem(s); pictures in ${out}`);
await browser.close();

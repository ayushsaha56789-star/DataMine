// Quick check that a running DataMine works: the UI page answers, sign-in works through the UI's /api, and all
// six services report UP. Needs only Node.js 22+ (no npm install). Used by CI on Linux, Windows and macOS.
//
//   node tests/smoke.mjs                  (DataMine at http://localhost:4200, see tests/README.md for settings)
//   node tests/smoke.mjs --expect-data    also require saved connections and migrations (after a restart)
//
// Right after a start, the gateway may not have the newest registry yet: the services get SMOKE_WAIT_SECONDS
// (default 60) to show UP.
import { Api, BASE_URL, checker } from './lib/common.mjs';

const expectData = process.argv.includes('--expect-data');
const waitSeconds = Number(process.env.SMOKE_WAIT_SECONDS ?? 60);
const { check, failures } = checker();

const page = await fetch(`${BASE_URL}/`).catch((e) => ({ ok: false, status: e.cause?.code ?? e.message }));
const html = page.ok ? await page.text() : '';
check('the UI page answers', page.ok && html.includes('<dm-root'), `${BASE_URL} → ${page.status}`);

const api = new Api();
let signedIn = false;
try {
  const r = await api.login();
  signedIn = !!r.accessToken;
} catch (e) {
  check('signing in through /api', false, e.message);
}
if (signedIn) {
  check('signing in through /api', true);
  const started = Date.now();
  let allUp = false;
  let detail = '';
  for (;;) {
    try {
      const health = await api.get('/system/health');
      const up = health.services.filter((s) => s.status === 'UP').map((s) => s.name);
      // what the gateway saw: no instance in the registry, or each instance's answer to /actuator/health
      const seen = (s) =>
        s.instances?.length ? s.instances.map((i) => `${i.uri} ${i.status}`).join(', ') : 'not in the registry';
      const down = health.services.filter((s) => s.status !== 'UP').map((s) => `${s.name} ${s.status} (${seen(s)})`);
      allUp = health.status === 'UP' && up.length === 6;
      detail = down.join(', ') || up.join(', ');
    } catch (e) {
      detail = e.message;
    }
    if (allUp || Date.now() - started > waitSeconds * 1000) break;
    await new Promise((resolve) => setTimeout(resolve, 2000));
  }
  const waited = Math.round((Date.now() - started) / 1000);
  check('all six services are UP', allUp, detail + (waited ? ` (after ${waited} s)` : ''));
  if (expectData) {
    const connections = await api.get('/connections');
    const migrations = await api.get('/migrations?size=1');
    check(
      'saved data is still there',
      connections.length > 0 && migrations.totalElements > 0,
      `${connections.length} connection(s), ${migrations.totalElements} migration(s)`,
    );
  }
}

console.log(`\n${failures()} failure(s).`);
process.exit(failures() ? 1 : 0);

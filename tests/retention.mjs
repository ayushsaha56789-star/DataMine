// The clean-ups of old records through the gateway, as the System page uses them: each service that keeps records
// says what it keeps and for how long, and a clean-up now runs each of its rules without an error, on the database
// DataMine runs on (H2 with the scripts, PostgreSQL in Docker). What a clean-up removes and archives is tested with
// the services themselves (RetentionTest, RetentionApiTest); here nothing is old enough to go. Needs Node.js 22+
// (no npm install).
//
//   node tests/retention.mjs
import { ADMIN, Api, checker } from './lib/common.mjs';

const RULES = {
  auth: ['audit'],
  connections: ['queries'],
  schema: ['runs'],
  migrations: ['logs', 'runs', 'batch', 'deliveries', 'notifications'],
};

const { check, failures } = checker();
const api = new Api();
await api.login();

for (const [service, rules] of Object.entries(RULES)) {
  const status = await api.get(`/${service}/retention`);
  check(
    `${status.service}: its rules`,
    JSON.stringify(status.rules.map((r) => r.name)) === JSON.stringify(rules),
    status.rules.map((r) => `${r.name} kept ${r.keep}`).join(', '),
  );
  check(
    `${status.service}: each rule's setting is named after it`,
    status.rules.every((r) => r.setting === `DATAMINE_KEEP_${r.name.toUpperCase()}`),
  );
  check(
    `${status.service}: a nightly clean-up, archived in a folder of its own`,
    /^\d\d:\d\d$/.test(status.at ?? '') && status.archive && status.archiveFolder?.endsWith(status.service),
    `at ${status.at} (${status.zone}), next ${status.next}, archive ${status.archiveFolder}`,
  );

  const run = await api.post(`/${service}/retention/run`);
  const stopped = run.results.filter((r) => r.error);
  check(
    `${status.service}: a clean-up now runs every rule`,
    run.results.length === rules.length && !stopped.length,
    stopped.map((r) => `${r.rule}: ${r.error}`).join('; ') ||
      run.results.map((r) => `${r.rule} removed ${r.removed}`).join(', '),
  );
  const after = await api.get(`/${service}/retention`);
  check(
    `${status.service}: the clean-up is its last, by ${ADMIN.username}`,
    after.last?.trigger === 'admin' && after.last?.by === ADMIN.username && !after.running,
    `${after.last?.trigger} by ${after.last?.by}`,
  );
}

console.log(`\n${failures()} failure(s).`);
process.exit(failures() ? 1 : 0);

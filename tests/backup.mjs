// A restore brings back what the backup holds, in all four databases, and nothing made after it; the saved secrets
// open with the restored keys. The backup and the restore differ by platform (scripts/backup.sh and restore.sh, the
// PowerShell ones, the backup service of compose.yml), so this test runs in two halves around them:
//
//   node tests/backup.mjs mark before          a record named "before" in each database
//   (back up, then)
//   node tests/backup.mjs mark after           the same, named "after"
//   (stop DataMine, restore that backup, start DataMine, then)
//   node tests/backup.mjs check before after   "before" is back in each database, "after" in none, every saved
//                                              password and webhook address opens; then the markers are removed
//
// The records: a role (auth-service), a connection with a password (connection-service), a type mapping rule
// (schema-service) and a webhook that is switched off, so it sends nothing (migration-service; its address is the
// first host of DATAMINE_WEBHOOK_ALLOWED_HOSTS, as webhooks may not reach this computer otherwise). Needs Node.js 22+
// (no npm install).
import { Api, checker } from './lib/common.mjs';

const [command, ...tags] = process.argv.slice(2);
const usage = 'node tests/backup.mjs mark <name> | check <name that must be there> <name that must not>';
if (!['mark', 'check'].includes(command) || tags.length !== (command === 'mark' ? 1 : 2)) {
  console.error(usage);
  process.exit(2);
}
for (const tag of tags) {
  if (!/^[a-z][a-z0-9]{0,19}$/.test(tag)) {
    console.error(`"${tag}": a name is lower-case letters and digits (${usage})`);
    process.exit(2);
  }
}

const { check, failures } = checker();
const api = new Api();
await api.login();

const hookHost = (process.env.DATAMINE_WEBHOOK_ALLOWED_HOSTS ?? '')
  .split(',')
  .map((h) => h.trim())
  .find((h) => h && !h.includes('/') && !h.includes(':'));

/** Each database's marker: how to make it, find it, and remove it. */
const KINDS = [
  {
    service: 'auth-service',
    what: 'role',
    name: (tag) => `BACKUP_MARKER_${tag.toUpperCase()}`,
    list: () => api.get('/roles'),
    make: (name) =>
      api.post('/roles', { name, description: 'tests/backup.mjs', color: '#22d3ee', permissions: ['DASHBOARD_VIEW'] }),
    remove: (r) => api.del(`/roles/${r.id}`),
  },
  {
    service: 'connection-service',
    what: 'connection',
    name: (tag) => `Backup marker ${tag}`,
    list: () => api.get(`/connections?search=${encodeURIComponent('Backup marker')}`),
    make: (name, tag) =>
      api.post('/connections', {
        name,
        environment: 'DEV',
        description: 'tests/backup.mjs (never connected to)',
        tags: ['test'],
        type: 'POSTGRESQL',
        host: 'backup-marker.invalid',
        port: 5432,
        database: 'none',
        username: 'nobody',
        password: `fixture-backup-${tag}`,
      }),
    remove: (c) => api.del(`/connections/${c.id}`),
    encryption: '/connections/encryption',
  },
  {
    service: 'schema-service',
    what: 'type mapping rule',
    name: (tag) => `BACKUP_MARKER_${tag.toUpperCase()}`,
    list: () => api.get('/schema/mapping-rules'),
    key: (r) => r.sourceTypeName,
    make: (name) =>
      api.post('/schema/mapping-rules', {
        sourceDb: 'POSTGRESQL',
        sourceTypeName: name,
        targetDb: 'ORACLE',
        targetDefinition: 'VARCHAR2(10)',
        description: 'tests/backup.mjs',
      }),
    remove: (r) => api.del(`/schema/mapping-rules/${r.id}`),
  },
  {
    service: 'migration-service',
    what: 'webhook (switched off)',
    name: (tag) => `Backup marker ${tag}`,
    skip: hookHost ? null : 'no DATAMINE_WEBHOOK_ALLOWED_HOSTS: a webhook could not be saved',
    list: () => api.get('/integrations/webhooks'),
    make: (name) =>
      api.post('/integrations/webhooks', {
        name,
        kind: 'JSON',
        url: `http://${hookHost}:9/datamine-backup-marker`,
        events: ['RUN_FAILED'],
        enabled: false,
      }),
    remove: (w) => api.del(`/integrations/webhooks/${w.id}`),
    encryption: '/integrations/encryption',
  },
];

const find = async (kind, tag) => {
  const wanted = kind.name(tag).toLowerCase();
  return (await kind.list()).find((x) => (kind.key ? kind.key(x) : x.name).toLowerCase() === wanted) ?? null;
};

for (const kind of KINDS) {
  const label = `${kind.service}: the ${kind.what}`;
  if (kind.skip) {
    console.log(`skip  ${label}  · ${kind.skip}`);
    continue;
  }
  if (command === 'mark') {
    const [tag] = tags;
    // a mark left by an earlier run goes first, so the record is new
    const old = await find(kind, tag);
    if (old) await kind.remove(old);
    await kind.make(kind.name(tag), tag);
    check(`${label} "${kind.name(tag)}" made`, !!(await find(kind, tag)));
  } else {
    const [present, absent] = tags;
    const back = await find(kind, present);
    const gone = !(await find(kind, absent));
    check(`${label} "${kind.name(present)}", from before the backup, is back`, !!back);
    check(`${label} "${kind.name(absent)}", made after the backup, is not`, gone);
    if (kind.encryption) {
      const keys = await api.get(kind.encryption);
      check(
        `${kind.service}: every saved secret opens with the restored keys`,
        keys.unreadable === 0,
        `${keys.current} on the current key, ${keys.older} on an older one, ${keys.unreadable} unreadable` +
          (keys.unreadableNames?.length ? ` (${keys.unreadableNames.join(', ')})` : ''),
      );
    }
    for (const tag of tags) {
      const left = await find(kind, tag);
      if (left) await kind.remove(left);
    }
  }
}

console.log(`\n${failures()} failure(s).`);
process.exit(failures() ? 1 : 0);

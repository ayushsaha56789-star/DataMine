// Sign-in sessions end to end, through the gateway, the way a browser and the UI use them:
//
//   - signing in sets the session cookie (HttpOnly, SameSite=Strict, sent to /api/auth only, Secure over HTTPS) and
//     gives a token for 15 minutes; nothing is cached;
//   - renewing gives a new token and the next cookie. The cookie it replaced, sent again at once (another tab
//     renewing at the same moment), gets the same answer; sent again half a minute later it is refused and the
//     session ends, since someone must have a copy of it;
//   - the sessions list, ending one session, and "everywhere else"; the Users page's count of sessions;
//   - what ends a session or makes its tokens too old takes effect at once for renewing, and within half a minute
//     at the gateway: signing out, an administrator disabling the user or signing them out everywhere, a new role
//     (after which the session goes on, renewed with the new permissions);
//   - the audit trail has all of it.
//
// Each part has a user of its own, made for the run and removed at the end; the parts run at the same time, so the
// waits for the gateway's half minute overlap. Needs Node.js 22+ (no npm install). Takes about a minute.
//
//   node tests/sessions.mjs
import { ADMIN, API_URL, Api, checker, SESSION_COOKIE, sleep, summary } from './lib/common.mjs';

const run = Date.now().toString(36).slice(-4);
const password = `Session-${run}-2026`;
const began = Date.now();
const { check, failures } = checker();
/** The gateway keeps what auth-service said about a session for 30 seconds; this allows for a slow machine. */
const GATEWAY_LIMIT_S = 40;

/** The claims of a token (it is signed, not encrypted). */
const claims = (token) => JSON.parse(Buffer.from(token.split('.')[1], 'base64url').toString());

/** The status of a request with this token alone: 200 while the gateway lets it through, 401 once it does not. */
async function statusWith(token) {
  return (await fetch(`${API_URL}/auth/me`, { headers: { Authorization: `Bearer ${token}` } })).status;
}

/** Seconds until the gateway refuses this token, or null when it still lets it through after a minute. */
async function refusedAfter(token) {
  const start = Date.now();
  while (Date.now() - start < 60_000) {
    if ((await statusWith(token)) === 401) return Math.round((Date.now() - start) / 1000);
    await sleep(1000);
  }
  return null;
}

const withinHalfAMinute = (seconds) => seconds !== null && seconds <= GATEWAY_LIMIT_S;

/**
 * Uses the token once, so the gateway keeps its session as on (the case to check: a page in use), then ends the
 * session with `end` and measures until the gateway refuses the token.
 */
async function endedWhileInUse(token, end) {
  const before = await statusWith(token);
  await end();
  const seconds = await refusedAfter(token);
  return [before === 200 && withinHalfAMinute(seconds), `${before}, then refused after ${seconds} s`];
}

/** A renewal with this client's cookie that may be refused: its status. */
async function renewal(api) {
  const answer = await api.call('POST', '/auth/refresh', undefined, { auth: false, allow: [401] });
  return answer?.status === 401 ? 401 : 200;
}

const admin = new Api();
await admin.login(ADMIN);
const roles = await admin.get('/roles');
const viewer = roles.find((r) => r.name === 'VIEWER').id;
const users = {};
let auditRole = null;

/** Signs in as this part's user with a client of its own: another browser. */
async function browser(part) {
  const api = new Api();
  await api.login({ username: users[part].username, password });
  return api;
}

const update = (part, more) =>
  admin.put(`/users/${users[part].id}`, {
    fullName: users[part].fullName,
    email: null,
    roleIds: [viewer],
    enabled: true,
    ...more,
  });

// ── The parts: each returns its checks, printed in order at the end ───────────────────────────────────────────

async function signingIn() {
  const res = await fetch(`${API_URL}/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: users.cookie.username, password }),
  });
  const body = await res.json();
  const cookie = res.headers.getSetCookie().find((c) => c.startsWith(`${SESSION_COOKIE}=`)) ?? '';
  const https = API_URL.startsWith('https:');
  return [
    [
      'Signing in sets the session cookie: HttpOnly, SameSite=Strict, for /api/auth only',
      /;\s*HttpOnly/i.test(cookie) && /;\s*SameSite=Strict/i.test(cookie) && /;\s*Path=\/api\/auth(;|$)/i.test(cookie),
      cookie.replace(/=[^;]+/, '=…'),
    ],
    [`... Secure over HTTPS only (${https ? 'HTTPS' : 'HTTP'} here)`, /;\s*Secure/i.test(cookie) === https],
    [
      'The token lasts 15 minutes and the answer carries no other credential, and is not cached',
      body.expiresIn > 800 &&
        body.expiresIn <= 900 &&
        Object.keys(body).sort().join() === 'accessToken,expiresIn,tokenType,user' &&
        /no-store/.test(res.headers.get('cache-control') ?? ''),
      `expires in ${body.expiresIn} s`,
    ],
  ];
}

async function renewing() {
  const out = [];
  const a = await browser('renew');
  const firstCookie = a.session;
  const firstToken = a.token;
  await a.renew();
  out.push([
    'Renewing gives a new token and the next cookie',
    a.token !== firstToken && !!a.session && a.session !== firstCookie,
  ]);

  const tab = new Api();
  tab.session = firstCookie;
  await tab.renew();
  out.push([
    'The cookie it replaced, sent again at once (another tab), gets the same answer',
    tab.session === a.session && (await statusWith(tab.token)) === 200,
  ]);

  await sleep(31_000);
  let stolen = null;
  const [stopped, after] = await endedWhileInUse(a.token, async () => {
    const copy = new Api();
    copy.session = firstCookie;
    stolen = await copy.call('POST', '/auth/refresh', undefined, { auth: false, allow: [401] });
  });
  out.push([
    'Sent again half a minute later, it is refused: someone has a copy',
    stolen?.status === 401 && /used twice/i.test(stolen?.detail ?? ''),
    stolen?.detail,
  ]);
  out.push(['... and the session ends: the newest cookie no longer renews', (await renewal(a)) === 401]);
  out.push(['... and its token, in use until then, stops working within half a minute', stopped, after]);
  return out;
}

async function elsewhere() {
  const out = [];
  const here = await browser('list');
  const there = await browser('list');
  const third = await browser('list');

  const listed = (await admin.get(`/users?search=${users.list.username}`)).content[0];
  out.push([
    'The Users page counts the sessions that are on',
    listed?.activeSessions === 3,
    `${listed?.activeSessions}`,
  ]);
  const list = await here.get('/auth/sessions');
  const current = list.filter((s) => s.current);
  out.push([
    'The sessions list: this one marked, every one with its browser, address and end',
    list.length === 3 &&
      current.length === 1 &&
      current[0].id === claims(here.token).sid &&
      list.every((s) => s.userAgent && s.address && Date.parse(s.endsAt) > Date.now()),
    `${list.length} sessions; this one: ${current[0]?.userAgent} at ${current[0]?.address}`,
  ]);

  await here.del(`/auth/sessions/${claims(there.token).sid}`);
  out.push(['Ending one session: its cookie no longer renews', (await renewal(there)) === 401]);
  let ended = null;
  const [stopped, after] = await endedWhileInUse(third.token, async () => (ended = await here.del('/auth/sessions')));
  out.push([
    '"Everywhere else" ends the rest, and this one goes on',
    ended?.ended === 1 && (await renewal(third)) === 401 && (await renewal(here)) === 200,
    `${ended?.ended} ended`,
  ]);
  out.push(['... and their tokens, in use until then, stop working within half a minute', stopped, after]);
  return out;
}

async function disabled() {
  const out = [];
  const user = await browser('disable');
  const [stopped, after] = await endedWhileInUse(user.token, () => update('disable', { enabled: false }));
  out.push(['Disabled by an administrator: the session ends at once', (await renewal(user)) === 401]);
  out.push(['... and the token, in use until then, stops working within half a minute', stopped, after]);
  return out;
}

async function everywhere() {
  const out = [];
  const one = await browser('everywhere');
  const two = await browser('everywhere');
  let ended = null;
  const [stopped, after] = await endedWhileInUse(
    two.token,
    async () => (ended = await admin.del(`/users/${users.everywhere.id}/sessions`)),
  );
  out.push([
    'Signed out everywhere by an administrator: no session renews',
    ended?.ended === 2 && (await renewal(one)) === 401 && (await renewal(two)) === 401,
    `${ended?.ended} ended`,
  ]);
  out.push(['... and the tokens, in use until then, stop working within half a minute', stopped, after]);
  return out;
}

async function newRole() {
  const out = [];
  const user = await browser('role');
  const before = await user.call('GET', '/audit?size=1', undefined, { allow: [403] });
  const oldToken = user.token;
  const [stopped, after] = await endedWhileInUse(oldToken, () => update('role', { roleIds: [viewer, auditRole.id] }));
  out.push([
    'A new role: the token from before, in use until then, stops working within half a minute',
    before?.status === 403 && stopped,
    after,
  ]);
  const audit = await user.get('/audit?size=1'); // refused, renewed, sent again
  out.push([
    '... and the session goes on: renewed, its token has the new permission',
    Array.isArray(audit?.content) && user.token !== oldToken && claims(user.token).perms.includes('AUDIT_READ'),
  ]);
  return out;
}

async function signingOut() {
  const out = [];
  const user = await browser('logout');
  const { token, session } = user;
  let res = null;
  const [stopped, after] = await endedWhileInUse(token, async () => {
    res = await fetch(`${API_URL}/auth/logout`, {
      method: 'POST',
      headers: { Cookie: `${SESSION_COOKIE}=${session}` },
    });
  });
  const cleared = res.headers.getSetCookie().find((c) => c.startsWith(`${SESSION_COOKIE}=`)) ?? '';
  out.push(['Signing out answers 204 and removes the cookie', res.status === 204 && /max-age=0/i.test(cleared)]);
  const again = new Api();
  again.session = session;
  out.push(['... its cookie no longer renews', (await renewal(again)) === 401]);
  out.push(['... and its token, in use until then, stops working within half a minute', stopped, after]);
  return out;
}

const PARTS = {
  cookie: ['Signing in', signingIn],
  renew: ['Renewing', renewing],
  list: ['Sessions list', elsewhere],
  disable: ['Disabled', disabled],
  everywhere: ['Signed out everywhere', everywhere],
  role: ['New role', newRole],
  logout: ['Signing out', signingOut],
};

try {
  auditRole = await admin.post('/roles', {
    name: `SESSIONS_${run}`.toUpperCase(),
    description: 'Made by tests/sessions.mjs',
    color: '#22d3ee',
    permissions: ['DASHBOARD_VIEW', 'AUDIT_READ'],
  });
  for (const part of Object.keys(PARTS)) {
    users[part] = await admin.post('/users', {
      username: `sess-${part}-${run}`,
      fullName: `Sessions ${part} ${run}`,
      password,
      roleIds: [viewer],
      enabled: true,
    });
  }

  const results = await Promise.all(
    Object.values(PARTS).map(([, part]) => part().catch((e) => [[`${part.name} ran to the end`, false, e.message]])),
  );
  Object.values(PARTS).forEach(([title], i) => {
    console.log(`\n${title}`);
    for (const [name, ok, extra] of results[i]) check(name, ok, extra);
  });

  console.log('\nAudit');
  const audited = async (action) =>
    (await admin.get(`/audit?action=${action}&size=100`)).content.filter(
      (e) =>
        Date.parse(e.timestamp) >= began - 60_000 &&
        (String(e.username ?? '').includes(run) || String(e.target ?? '').includes(run)),
    ).length;
  const actions = ['LOGIN', 'LOGOUT', 'SESSION_END', 'SESSIONS_END_OTHERS', 'SESSION_REUSE', 'USER_SESSIONS_END'];
  const counts = await Promise.all(actions.map(audited));
  check(
    'Signing in and out, ending sessions, and a cookie used twice are in the audit trail',
    counts.every((n) => n > 0),
    actions.map((a, i) => `${a} ${counts[i]}`).join(', '),
  );
} finally {
  for (const user of Object.values(users)) await admin.del(`/users/${user.id}`).catch(() => undefined);
  if (auditRole) await admin.del(`/roles/${auditRole.id}`).catch(() => undefined);
}

const seconds = Math.round((Date.now() - began) / 1000);
console.log(`\n${failures() ? `${failures()} check(s) failed` : 'All checks passed'} in ${seconds} s.`);
summary(`### Sessions\n\n${failures() ? `${failures()} check(s) failed` : 'All checks passed'} in ${seconds} s.`);
process.exit(failures() ? 1 : 0);

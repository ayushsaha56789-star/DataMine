// Passwords and sign-in protection end to end, against the real stack:
//
//   - a user an administrator created must choose a password of their own: until then their sign-in works for
//     that, for their profile and for signing out, and the API refuses everything else; afterwards everything
//     works, the password they were given does not, and their other sessions have ended;
//   - the built-in password, the current one and the last five are refused as a new password;
//   - wrong passwords: three are free, then each attempt from that address waits longer (429 with Retry-After),
//     while the same user signs in from another address at once. The Users page shows it, the audit trail has each
//     failure with how many came in a row, and a new password from an administrator ends the waits;
//   - the gateway: sign-ins per address are limited, so a script that hammers the sign-in gets 429 quickly and
//     another address does not; and an address the client writes itself is not believed through the UI's proxy.
//
// The addresses are made up (203.0.113.0/24, kept for documentation) and go to the gateway directly in
// X-Forwarded-For, which it believes from this machine and private networks. Needs Node.js 22+ (no npm install).
// Takes about 15 seconds.
//
//   node tests/passwords.mjs
//
// DATAMINE_GATEWAY (http://localhost:8080) is the gateway; DATAMINE_SIGN_IN_LIMIT and DATAMINE_PROXY_HOPS say how
// DataMine was started, if not with the defaults (20 and 1).
import {
  ADMIN,
  API_URL,
  Api,
  BUILT_IN_PASSWORD,
  GATEWAY_URL,
  checker,
  ownPassword,
  sleep,
  summary,
} from './lib/common.mjs';

const run = Date.now().toString(36).slice(-4);
const given = `Given-${run}-2026`;
const began = Date.now();
const { check, failures } = checker();
const SIGN_IN_LIMIT = Number(process.env.DATAMINE_SIGN_IN_LIMIT ?? 20);
const ADDRESSES_BELIEVED = Number(process.env.DATAMINE_PROXY_HOPS ?? 1) > 0;
const address = (n) => `203.0.113.${n}`;

/** The claims of a token (it is signed, not encrypted). */
const claims = (token) => JSON.parse(Buffer.from(token.split('.')[1], 'base64url').toString());

/** A sign-in sent to `base` as if from `from` (X-Forwarded-For): its status, Retry-After and answer. */
async function signIn(username, password, from, base = GATEWAY_URL + '/api') {
  const res = await fetch(`${base}/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...(from ? { 'X-Forwarded-For': from } : {}) },
    body: JSON.stringify({ username, password }),
  }).catch((e) => {
    throw new Error(`${base}: ${e.cause?.code ?? e.message} (is DataMine running? Is DATAMINE_GATEWAY right?)`);
  });
  const text = await res.text();
  let body = null;
  try {
    body = text ? JSON.parse(text) : null;
  } catch {
    body = { detail: text.slice(0, 200) };
  }
  return { status: res.status, retryAfter: Number(res.headers.get('retry-after') ?? NaN), body };
}

/** A password change with this client: "changed", or the status and DataMine's message for the field it refused. */
async function change(client, currentPassword, newPassword) {
  const answer = await client.post(
    '/auth/change-password',
    { currentPassword, newPassword },
    { allow: [400, 401, 403] },
  );
  return answer?.status ? `${answer.status} ${Object.values(answer.errors ?? {})[0] ?? answer.detail}` : 'changed';
}

const admin = new Api();
await admin.login(ADMIN);
const viewer = (await admin.get('/roles')).find((r) => r.name === 'VIEWER').id;
const made = [];

async function newUser(name) {
  const user = await admin.post('/users', {
    username: `pw-${name}-${run}`,
    fullName: `Passwords ${name} ${run}`,
    password: given,
    roleIds: [viewer],
    enabled: true,
  });
  made.push(user);
  return user;
}

try {
  console.log('A password someone else chose');
  const first = await newUser('first');
  const one = new Api();
  const signedIn = await one.login({ username: first.username, password: given }, { choose: false });
  check(
    'A user an administrator created must choose a password first: the sign-in says so, and so does its token',
    signedIn.user.mustChangePassword === true && claims(signedIn.accessToken).chpw === true,
  );
  const me = await one.get('/auth/me', { allow: [403] });
  const refused = await one.get('/auth/sessions', { allow: [403] });
  const elsewhere = await one.get('/migrations?size=1', { allow: [403] });
  check(
    '... until then the profile works, and the API refuses everything else, in every service, saying why',
    me?.mustChangePassword === true &&
      [refused, elsewhere].every((r) => r?.status === 403 && r.detail?.startsWith('Choose a new password first')),
    refused?.detail,
  );
  const two = new Api();
  await two.login({ username: first.username, password: given }, { choose: false });
  const answers = [
    await change(one, given, BUILT_IN_PASSWORD),
    await change(one, given, given),
    await change(one, 'Not-the-one-1', ownPassword(given)),
  ];
  check(
    "The built-in password, the same password and a wrong current password don't do",
    answers[0].startsWith("400 This is DataMine's built-in password") &&
      answers[1].startsWith('400 The new password must be different') &&
      answers[2].startsWith('400 Your current password is not this one'),
    answers.join(' | '),
  );
  check('A password of their own does', (await change(one, given, ownPassword(given))) === 'changed');
  await one.renew();
  const after = await one.get('/auth/sessions', { allow: [403] });
  check(
    '... then the renewed token asks for nothing and everything works',
    claims(one.token).chpw === undefined && Array.isArray(after) && after.length === 1,
    `${after?.length ?? after?.status} session(s)`,
  );
  const ended = await two.call('POST', '/auth/refresh', undefined, { auth: false, allow: [401] });
  check("... the user's other sessions have ended", ended?.status === 401);
  const old = await signIn(first.username, given, address(1));
  const own = await signIn(first.username, ownPassword(given), address(1));
  check(
    '... and the password they were given no longer signs in; their own does, asking nothing',
    old.status === 401 && own.status === 200 && own.body.user.mustChangePassword === false,
    `${old.status}, then ${own.status}`,
  );

  console.log('\nThe last five passwords');
  const next = (n) => `${ownPassword(given)}-${n}`;
  let current = ownPassword(given);
  for (const n of [2, 3, 4, 5, 6]) {
    const answer = await change(one, current, next(n));
    if (answer !== 'changed') throw new Error(`changing to password ${n}: ${answer}`);
    current = next(n);
    await one.renew();
  }
  const recent = await change(one, current, next(2));
  check('One of the last five is refused', recent.startsWith('400 You have used this password recently'), recent);
  check('The sixth one back may be used again', (await change(one, current, ownPassword(given))) === 'changed');

  if (!ADDRESSES_BELIEVED) {
    console.log('\nDATAMINE_PROXY_HOPS=0: the gateway believes no address, so the made-up ones cannot be checked');
  } else {
    console.log('\nWrong passwords');
    const slow = await newUser('slow');
    const at = address(10);
    const wrong = [];
    for (let i = 0; i < 3; i++) wrong.push((await signIn(slow.username, 'Wrong-pass-1', at)).status);
    const waits = [];
    let rightButTooSoon = null;
    for (const step of [0, 1, 2]) {
      const early = await signIn(slow.username, given, at);
      rightButTooSoon ??= early;
      waits.push(early.retryAfter);
      if (early.status !== 429) break;
      if (step < 2) {
        await sleep(early.retryAfter * 1000 + 150);
        wrong.push((await signIn(slow.username, 'Wrong-pass-1', at)).status);
      }
    }
    check('Three wrong passwords are free', wrong.slice(0, 3).join() === '401,401,401', wrong.join());
    check(
      '... then even the right one waits at that address (429 with Retry-After), and the waits grow',
      rightButTooSoon.status === 429 &&
        rightButTooSoon.body?.detail?.startsWith('Too many wrong passwords. Wait 1 second') &&
        waits.join() === '1,2,4',
      `${rightButTooSoon.status}, waits ${waits.join(', ')} s`,
    );
    const otherAddress = await signIn(slow.username, given, address(11));
    check(
      'The same user signs in from another address at once: nobody locks anyone out',
      otherAddress.status === 200,
      String(otherAddress.status),
    );
    const listed = (await admin.get(`/users?search=${slow.username}`)).content.find((u) => u.id === slow.id);
    check(
      'The Users page shows the address where signing in waits',
      listed?.slowedSignIns === 1,
      `${listed?.slowedSignIns}`,
    );
    const failed = (await admin.get(`/audit?action=LOGIN&outcome=FAILURE&username=${slow.username}&size=20`)).content;
    check(
      'The audit trail has each failure, and how many came in a row',
      failed.length === 5 &&
        failed.some(
          (e) => e.details === 'Wrong password; 5 in a row from this address; the next attempt waits 4 seconds',
        ),
      failed.map((e) => e.details).join(' | '),
    );
    await admin.post(`/users/${slow.id}/reset-password`, { newPassword: `Reset-${run}-2026` });
    const afterReset = await signIn(slow.username, `Reset-${run}-2026`, at);
    const reset = (await admin.get(`/audit?action=USER_PASSWORD_RESET&search=${slow.username}&size=5`)).content[0];
    check(
      'A new password from an administrator ends the waits, and must be replaced at the next sign-in',
      afterReset.status === 200 &&
        afterReset.body.user.mustChangePassword === true &&
        reset?.details?.endsWith('sign-in no longer waits at 1 address'),
      `${afterReset.status}; audit: ${reset?.details}`,
    );

    console.log('\nThe gateway');
    if (SIGN_IN_LIMIT > 0) {
      const hammer = address(20);
      let letThrough = 0;
      let refusal = null;
      for (let i = 0; i < SIGN_IN_LIMIT * 2 + 10 && !refusal; i++) {
        const answer = await signIn(`nobody-${run}-${i}`, 'Wrong-pass-1', hammer);
        if (answer.status === 429) refusal = answer;
        else letThrough++;
      }
      check(
        `A script that hammers the sign-in gets 429 quickly: after about ${SIGN_IN_LIMIT} attempts a minute`,
        refusal !== null &&
          letThrough >= SIGN_IN_LIMIT &&
          letThrough <= SIGN_IN_LIMIT + 3 &&
          refusal.retryAfter > 0 &&
          refusal.body?.detail?.startsWith('Too many sign-in attempts from your address'),
        `${letThrough} let through; ${refusal?.body?.detail}`,
      );
      const neighbour = await signIn(`nobody-${run}-x`, 'Wrong-pass-1', address(21));
      check('... and another address is not slowed by it', neighbour.status === 401, String(neighbour.status));
      if (new URL(API_URL).origin === new URL(GATEWAY_URL).origin) {
        console.log('(DATAMINE_API is the gateway itself: no proxy in front to check)');
      } else {
        const throughProxy = await signIn(`nobody-${run}-y`, 'Wrong-pass-1', hammer, API_URL);
        check(
          'Through the UI, an address the client writes itself is not believed',
          throughProxy.status === 401,
          String(throughProxy.status),
        );
      }
    } else {
      console.log('DATAMINE_SIGN_IN_LIMIT=0: the gateway does not limit sign-ins');
    }
  }
} finally {
  for (const user of made) await admin.del(`/users/${user.id}`).catch(() => undefined);
}

const seconds = Math.round((Date.now() - began) / 1000);
console.log(`\n${failures() ? `${failures()} check(s) failed` : 'All checks passed'} in ${seconds} s.`);
summary(`### Passwords\n\n${failures() ? `${failures()} check(s) failed` : 'All checks passed'} in ${seconds} s.`);
process.exit(failures() ? 1 : 0);

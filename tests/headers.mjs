// Security headers and HTTPS, as a browser meets them, against the running stack:
//
//   - the UI's pages and files: a Content-Security-Policy that lets only DataMine's own files run (no inline script,
//     no eval) and no page frame DataMine, with nosniff, Referrer-Policy, Permissions-Policy and
//     Cross-Origin-Opener-Policy; the page itself has no inline script for the policy to refuse;
//   - the API's answers, through the UI's address and from the gateway itself: data that nothing may run or frame
//     (default-src 'none'), never stored;
//   - the session cookie: HttpOnly, SameSite=Strict, only for /api/auth, and Secure over HTTPS;
//   - over HTTPS (DATAMINE_URL starting with https://): TLS 1.2 or later with a certificate the client trusts, plain
//     HTTP to the same port redirected to HTTPS, and Strict-Transport-Security for any name but this computer's own.
//
// Needs Node.js 22+ (no npm install). Takes a few seconds.
//
//   node tests/headers.mjs
//   DATAMINE_URL=https://datamine.test:4200 NODE_EXTRA_CA_CERTS=ca.crt node tests/headers.mjs
//
// DATAMINE_GATEWAY (http://localhost:8080) is the gateway; NODE_EXTRA_CA_CERTS names the certificate authority to
// trust for HTTPS (for example DataMine's own: ca.crt in the platform-tls volume or .runtime/data/tls).
import tls from 'node:tls';
import { ADMIN, BASE_URL, GATEWAY_URL, SESSION_COOKIE, checker, summary } from './lib/common.mjs';

const began = Date.now();
const { check, failures } = checker();
const ui = new URL(BASE_URL);
const https = ui.protocol === 'https:';
const ownName = ['localhost', '127.0.0.1', '[::1]'].includes(ui.hostname);
const expectHsts = https && !ownName;

async function get(url, init = {}) {
  return fetch(url, { redirect: 'manual', ...init }).catch((e) => {
    throw new Error(`${url}: ${e.cause?.code ?? e.cause?.message ?? e.message} (is DataMine running at this address?)`);
  });
}

/** The policy's directives, by name. */
function directives(policy) {
  const map = new Map();
  for (const part of (policy ?? '').split(';')) {
    const [name, ...values] = part.trim().split(/\s+/);
    if (name) map.set(name.toLowerCase(), values);
  }
  return map;
}

function hstsOk(res, where) {
  const value = res.headers.get('strict-transport-security');
  if (expectHsts) {
    const maxAge = Number(/max-age=(\d+)/.exec(value ?? '')?.[1] ?? 0);
    return check(`${where}: Strict-Transport-Security for a year or more`, maxAge >= 31536000, String(value));
  }
  return check(
    `${where}: no Strict-Transport-Security ${https ? "for this computer's own name" : 'over plain HTTP'}`,
    value === null,
    String(value),
  );
}

function pageHeadersOk(res, where) {
  const csp = directives(res.headers.get('content-security-policy'));
  const scripts = csp.get('script-src') ?? csp.get('default-src') ?? [];
  check(
    `${where}: scripts only from DataMine itself (no inline script, no eval)`,
    scripts.length === 1 && scripts[0] === "'self'",
    res.headers.get('content-security-policy') ?? 'no Content-Security-Policy',
  );
  check(
    `${where}: no page may frame it, no plugins, no other base address or form target`,
    csp.get('frame-ancestors')?.join(' ') === "'none'" &&
      csp.get('object-src')?.join(' ') === "'none'" &&
      csp.get('base-uri')?.join(' ') === "'self'" &&
      csp.get('form-action')?.join(' ') === "'self'" &&
      res.headers.get('x-frame-options') === 'DENY',
  );
  check(
    `${where}: requests, fonts and images only to and from DataMine itself`,
    csp.get('connect-src')?.join(' ') === "'self'" &&
      csp.get('default-src')?.join(' ') === "'self'" &&
      !(csp.get('img-src') ?? []).some((v) => /^https?:|^\*/.test(v)) &&
      !(csp.get('font-src') ?? []).some((v) => /^https?:|^\*/.test(v)),
  );
  check(
    `${where}: nosniff, Referrer-Policy, Permissions-Policy and Cross-Origin-Opener-Policy`,
    res.headers.get('x-content-type-options') === 'nosniff' &&
      res.headers.get('referrer-policy') === 'same-origin' &&
      /camera=\(\)/.test(res.headers.get('permissions-policy') ?? '') &&
      /microphone=\(\)/.test(res.headers.get('permissions-policy') ?? '') &&
      res.headers.get('cross-origin-opener-policy') === 'same-origin',
    [
      res.headers.get('x-content-type-options'),
      res.headers.get('referrer-policy'),
      res.headers.get('permissions-policy'),
      res.headers.get('cross-origin-opener-policy'),
    ].join(' | '),
  );
  hstsOk(res, where);
}

function apiHeadersOk(res, where) {
  check(
    `${where}: an API answer is data nothing may run or frame, never stored`,
    res.headers.get('content-security-policy') === "default-src 'none'; frame-ancestors 'none'" &&
      res.headers.get('x-content-type-options') === 'nosniff' &&
      res.headers.get('x-frame-options') === 'DENY' &&
      /no-store/.test(res.headers.get('cache-control') ?? '') &&
      res.headers.get('cross-origin-resource-policy') === 'same-origin',
    [
      res.headers.get('content-security-policy'),
      res.headers.get('x-content-type-options'),
      res.headers.get('x-frame-options'),
      res.headers.get('cache-control'),
      res.headers.get('cross-origin-resource-policy'),
    ].join(' | '),
  );
}

console.log(`UI at ${BASE_URL}${https ? ' (HTTPS)' : ''}, gateway at ${GATEWAY_URL}\n`);

// ---- the UI
const page = await get(`${BASE_URL}/`);
const html = await page.text();
check('The UI page answers', page.status === 200, String(page.status));
pageHeadersOk(page, 'The UI page');
check('... and is checked again each time (no-cache)', page.headers.get('cache-control') === 'no-cache');
const scripts = [...html.matchAll(/<script\b([^>]*)>/gi)].map((m) => m[1]);
check(
  "The page has no inline script for the policy to refuse: each one is a file of DataMine's",
  scripts.length > 0 && scripts.every((attrs) => /\bsrc=["'](?!https?:|\/\/)[^"']+["']/i.test(attrs)),
  scripts.join(' | '),
);
check(
  'The page has no inline event handlers or javascript: links',
  !/\son[a-z]+\s*=/i.test(html.replace(/<style[\s\S]*?<\/style>/gi, '')) && !/javascript:/i.test(html),
);
const bundle = /src=["']([^"']*main-[A-Z0-9]{8}\.js)["']/.exec(html)?.[1];
if (check('The page loads its code from a hashed file', Boolean(bundle), bundle ?? 'no main-*.js')) {
  const file = await get(new URL(bundle, `${BASE_URL}/`));
  await file.arrayBuffer();
  check(
    '... which is kept a year (immutable) and gets the same headers',
    file.status === 200 &&
      /immutable/.test(file.headers.get('cache-control') ?? '') &&
      file.headers.get('x-content-type-options') === 'nosniff' &&
      Boolean(file.headers.get('content-security-policy')),
    `${file.status} ${file.headers.get('cache-control')}`,
  );
}
const route = await get(`${BASE_URL}/connections`);
await route.text();
check('An app route (/connections) is the page, with its headers', route.status === 200);
pageHeadersOk(route, 'An app route');

// ---- the API
const throughUi = await get(`${BASE_URL}/api/auth/me`);
await throughUi.text();
check('Through the UI, the API asks for a sign-in', throughUi.status === 401, String(throughUi.status));
apiHeadersOk(throughUi, 'Through the UI');
hstsOk(throughUi, 'The API through the UI');
const direct = await get(`${GATEWAY_URL}/api/auth/me`).catch((e) => e);
if (direct instanceof Error) {
  console.log(`(the gateway itself is not reachable from here: ${direct.message})`);
} else {
  await direct.text();
  apiHeadersOk(direct, 'From the gateway itself');
}

// ---- the session cookie
const signIn = await get(`${BASE_URL}/api/auth/login`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(ADMIN),
});
const signedIn = await signIn.json().catch(() => ({}));
check('The administrator signs in through the UI', signIn.status === 200, `${signIn.status} ${signedIn.detail ?? ''}`);
const cookie = signIn.headers.getSetCookie().find((c) => c.startsWith(`${SESSION_COOKIE}=`)) ?? '';
const attributes = cookie
  .split(';')
  .slice(1)
  .map((a) => a.trim().toLowerCase());
check(
  'The session cookie: no script reads it, no other site sends it, only to /api/auth',
  attributes.includes('httponly') && attributes.includes('samesite=strict') && attributes.includes('path=/api/auth'),
  cookie.replace(/=[^;]+/, '=…'),
);
check(
  https
    ? '... and it travels only over HTTPS (Secure)'
    : '... and is not Secure over plain HTTP, or it would not come back',
  attributes.includes('secure') === https,
);
if (signedIn.accessToken) {
  await get(`${BASE_URL}/api/auth/logout`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${signedIn.accessToken}`, Cookie: cookie.split(';')[0] },
  }).then((r) => r.text());
}

// ---- HTTPS
if (https) {
  const port = Number(ui.port || 443);
  const protocol = await new Promise((resolve, reject) => {
    const socket = tls.connect({ host: ui.hostname, port, servername: ownName ? undefined : ui.hostname }, () => {
      resolve({ version: socket.getProtocol(), trusted: socket.authorized });
      socket.end();
    });
    socket.on('error', reject);
  }).catch((e) => ({ error: e.message }));
  check(
    'HTTPS: TLS 1.2 or later, with a certificate this client trusts for the name',
    ['TLSv1.2', 'TLSv1.3'].includes(protocol.version) && protocol.trusted,
    JSON.stringify(protocol),
  );
  const plain = new URL(`${BASE_URL}/connections?from=plain`);
  plain.protocol = 'http:';
  const redirect = await get(plain).catch((e) => e);
  const location = redirect instanceof Error ? redirect.message : redirect.headers.get('location');
  check(
    'Plain HTTP to the same port is sent to HTTPS, to the same page',
    !(redirect instanceof Error) &&
      [301, 308].includes(redirect.status) &&
      location === `${BASE_URL}/connections?from=plain`,
    redirect instanceof Error ? location : `${redirect.status} → ${location}`,
  );
}

const seconds = Math.round((Date.now() - began) / 1000);
console.log(`\n${failures() ? `${failures()} check(s) failed` : 'All checks passed'} in ${seconds} s.`);
summary(
  `### Security headers${https ? ' and HTTPS' : ''}\n\n${failures() ? `${failures()} check(s) failed` : 'All checks passed'} in ${seconds} s.`,
);
process.exit(failures() ? 1 : 0);

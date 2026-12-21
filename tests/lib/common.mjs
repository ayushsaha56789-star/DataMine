// Settings and helpers shared by the DataMine end-to-end tests. Everything is read from environment variables,
// with defaults that match scripts/start.sh, scripts/sample-pg.sh and compose.samples.yml on one machine.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const env = (name, fallback) => process.env[name] ?? fallback;
const password = env('DATAMINE_SAMPLE_PASSWORD', 'DataMine2026');

/** Where the UI (and, under /api, the gateway) answers. */
export const BASE_URL = env('DATAMINE_URL', 'http://localhost:4200').replace(/\/$/, '');
export const API_URL = env('DATAMINE_API', `${BASE_URL}/api`).replace(/\/$/, '');
export const ADMIN = { username: env('DATAMINE_USER', 'admin'), password: env('DATAMINE_ADMIN_PASSWORD', 'Admin@123') };
/** The gateway itself, for the tests that need to talk to it without the UI's proxy (tests/passwords.mjs). */
export const GATEWAY_URL = env('DATAMINE_GATEWAY', 'http://localhost:8080').replace(/\/$/, '');
/** The first administrator's password when DATAMINE_ADMIN_PASSWORD was not set: it must be changed at first. */
export const BUILT_IN_PASSWORD = 'Admin@123';

/**
 * The sample databases as DataMine's services reach them. With the platform in Docker (compose.yml) the services
 * reach them by container name: set SAMPLE_HOST=host.docker.internal, or per engine SAMPLE_PG_HOST=sample-postgres
 * and SAMPLE_PG_PORT=5432 (and so on).
 */
const host = env('SAMPLE_HOST', 'localhost');
export const SAMPLES = {
  postgresql: {
    label: 'PostgreSQL',
    request: {
      type: 'POSTGRESQL',
      host: env('SAMPLE_PG_HOST', host),
      port: Number(env('SAMPLE_PG_PORT', 55432)),
      database: env('SAMPLE_PG_DB', 'sample'),
      username: 'datamine',
      password,
    },
  },
  oracle: {
    label: 'Oracle',
    request: {
      type: 'ORACLE',
      host: env('SAMPLE_ORACLE_HOST', host),
      port: Number(env('SAMPLE_ORACLE_PORT', 1521)),
      database: env('SAMPLE_ORACLE_SERVICE', 'FREEPDB1'),
      username: 'datamine',
      password,
      oracleConnectMode: 'SERVICE_NAME',
    },
  },
  sqlserver: {
    label: 'SQL Server',
    request: {
      type: 'SQLSERVER',
      host: env('SAMPLE_SQLSERVER_HOST', host),
      port: Number(env('SAMPLE_SQLSERVER_PORT', 1433)),
      database: 'sample',
      username: 'datamine',
      password,
    },
  },
  db2: {
    label: 'Db2',
    request: {
      type: 'DB2',
      host: env('SAMPLE_DB2_HOST', host),
      port: Number(env('SAMPLE_DB2_PORT', 50000)),
      database: 'SAMPLE',
      username: 'db2inst1',
      password,
    },
  },
};

/** What every sample holds (samples/README.md). */
export const EXPECTED_ROWS = { customers: 2000, products: 300, orders: 40000, order_items: 100000 };

/** The sample PostgreSQL as this test process reaches it directly (to reset the target and check results). */
export const SAMPLE_PG_DIRECT = {
  host: env('SAMPLE_PG_LOCAL_HOST', 'localhost'),
  port: Number(env('SAMPLE_PG_LOCAL_PORT', env('SAMPLE_PG_PORT', 55432))),
  database: env('SAMPLE_PG_DB', 'sample'),
  user: 'datamine',
  password,
};

export const OUTPUT_DIR = path.resolve(
  env('DATAMINE_TEST_OUTPUT', fileURLToPath(new URL('../output', import.meta.url))),
);

/** A Chrome or Chromium to drive (puppeteer-core does not download one). */
export function findChrome() {
  const candidates = [
    process.env.CHROME_PATH,
    '/usr/bin/google-chrome',
    '/usr/bin/google-chrome-stable',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
    '/snap/bin/chromium',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
    'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
    `${process.env.LOCALAPPDATA}\\Google\\Chrome\\Application\\chrome.exe`,
  ].filter(Boolean);
  const found = candidates.find((p) => fs.existsSync(p));
  if (!found)
    throw new Error('Chrome not found. Install Google Chrome or set CHROME_PATH to a Chrome/Chromium binary.');
  return found;
}

export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** The session cookie auth-service sets at sign-in (HttpOnly, Path=/api/auth). */
export const SESSION_COOKIE = 'datamine_session';

/** The longest wait the client accepts when DataMine says to slow down (429): a test waits, a user would too. */
const LONGEST_WAIT_S = 30;

/**
 * Passwords this run chose for users whose password an administrator set: user name → { given, own }. Signing in
 * again with the given one uses the own one, so tests can go on using the password they created the user with.
 */
const ownPasswords = new Map();

/** A password of one's own instead of the one an administrator set: the same rules, and different. */
export const ownPassword = (given) => `${given}-own`;

/**
 * A small client for the DataMine API. Like the UI, it keeps the session cookie of its sign-in, sends it to /auth/...
 * only (its Path), and renews its 15-minute token with it once when a request is refused with 401.
 */
export class Api {
  constructor(base = API_URL) {
    this.base = base;
    this.token = null;
    /** The session cookie's value; null when there is none. */
    this.session = null;
    this.renewal = null;
  }

  /**
   * Signs in. A user whose password an administrator set must choose their own before anything else works: unless
   * `choose` is false, this client does it at once (ownPassword) and goes on with a renewed token, and signs in
   * with that password whenever the given one is used again. The first administrator with the built-in password
   * stops the test instead: someone has to choose that password.
   */
  async login(user = ADMIN, { choose = true } = {}) {
    const known = ownPasswords.get(user.username);
    const password = known?.given === user.password ? known.own : user.password;
    const r = await this.call('POST', '/auth/login', { username: user.username, password }, { auth: false });
    this.token = r.accessToken;
    if (!r.user?.mustChangePassword || !choose) return r;
    if (password === BUILT_IN_PASSWORD) {
      throw new Error(
        `${user.username} still has DataMine's built-in password, which must be changed before anything else works. ` +
          `Sign in at ${BASE_URL} and choose one, then run the tests with DATAMINE_ADMIN_PASSWORD set to it ` +
          '(or start a new DataMine with DATAMINE_ADMIN_PASSWORD set: tests/README.md).',
      );
    }
    const own = ownPassword(password);
    await this.post('/auth/change-password', { currentPassword: password, newPassword: own });
    ownPasswords.set(user.username, { given: user.password, own });
    const renewed = await this.renew();
    return { ...r, ...renewed };
  }

  /** A new token from the session cookie; calls that need one at the same time share it. */
  renew() {
    this.renewal ??= this.call('POST', '/auth/refresh', undefined, { auth: false })
      .then((r) => {
        this.token = r.accessToken;
        return r;
      })
      .finally(() => (this.renewal = null));
    return this.renewal;
  }

  /** Signs out: the session ends, and its cookie goes. */
  async logout() {
    await this.call('POST', '/auth/logout', undefined, { auth: false });
    this.token = null;
  }

  async call(method, url, body, { auth = true, allow = [] } = {}) {
    // Right after a start, services find each other within seconds; until then the answer is a 503 saying a
    // service is "not registered" or has "no instances". Nothing has run at that point, so it is safe to retry.
    let renewed = false;
    for (let attempt = 1; ; attempt++) {
      try {
        return await this.once(method, url, body, { auth, allow });
      } catch (e) {
        // The token expired, or a change to its user made it too old: renew once and send again, as the UI does
        if (e.status === 401 && auth && this.token && this.session && !renewed) {
          renewed = true;
          await this.renew();
          continue;
        }
        // Too many requests or sign-ins at once: refused before anything ran, so wait as asked and send it again
        if (e.status === 429 && e.retryAfter <= LONGEST_WAIT_S && attempt < 5) {
          await sleep(e.retryAfter * 1000);
          continue;
        }
        const starting = e.status === 503 && /not registered|no instances|not running/i.test(e.message);
        if (!starting || attempt >= 20) throw e;
        await sleep(2000);
      }
    }
  }

  async once(method, url, body, { auth, allow }) {
    const headers = {
      'Content-Type': 'application/json',
      ...(auth && this.token ? { Authorization: `Bearer ${this.token}` } : {}),
      ...(this.session && url.startsWith('/auth/') ? { Cookie: `${SESSION_COOKIE}=${this.session}` } : {}),
    };
    const res = await fetch(this.base + url, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
    }).catch((e) => {
      throw new Error(
        `${method} ${this.base + url}: ${e.cause?.code ?? e.message} (is DataMine running? scripts/status.sh)`,
      );
    });
    this.keepCookie(res);
    const text = await res.text();
    let data = null;
    try {
      data = text ? JSON.parse(text) : null;
    } catch {
      data = null; // not JSON, e.g. a proxy's error page: the status and the text say what happened
    }
    if (!res.ok && !allow.includes(res.status)) {
      const detail = data?.detail ?? text.slice(0, 300);
      const fields = data?.errors ? ` ${JSON.stringify(data.errors)}` : '';
      const err = new Error(`${method} ${url} → ${res.status}: ${detail}${fields}`);
      err.status = res.status;
      err.retryAfter = Number(res.headers.get('retry-after') ?? NaN);
      throw err;
    }
    return data;
  }

  /** Keeps the session cookie an answer sets, and forgets it when the answer removes it. */
  keepCookie(res) {
    for (const cookie of res.headers.getSetCookie()) {
      const [pair, ...attributes] = cookie.split(';');
      const at = pair.indexOf('=');
      if (pair.slice(0, at).trim() !== SESSION_COOKIE) continue;
      const value = pair.slice(at + 1).trim();
      const removed = !value || attributes.some((a) => /^\s*max-age\s*=\s*0\s*$/i.test(a));
      this.session = removed ? null : value;
    }
  }

  get = (url, opts) => this.call('GET', url, undefined, opts);
  post = (url, body, opts) => this.call('POST', url, body, opts);
  put = (url, body, opts) => this.call('PUT', url, body, opts);
  del = (url, opts) => this.call('DELETE', url, undefined, opts);
}

/**
 * One saved connection per sample ("Sample PostgreSQL", ...), created or brought up to date, then tested.
 * Prints a line per sample and returns the ones that answer: [{ key, label, conn }]. With `required`, a sample that
 * does not answer is annotated as an error (CI); with `checkShop`, the row counts of the shop schema are checked.
 */
export async function sampleConnections(api, keys, { required = false, checkShop = false } = {}) {
  const ready = [];
  for (const key of keys) {
    const sample = SAMPLES[key];
    const name = `Sample ${sample.label}`;
    const body = {
      name,
      environment: 'DEV',
      description: 'DataMine sample database (samples/README.md)',
      tags: ['sample'],
      ...sample.request,
    };
    const found = (await api.get(`/connections?search=${encodeURIComponent(name)}`)).find(
      (c) => c.name.toLowerCase() === name.toLowerCase(),
    );
    const conn = found ? await api.put(`/connections/${found.id}`, body) : await api.post('/connections', body);
    const test = await api.post(`/connections/${conn.id}/test`);
    const where = `${sample.request.host}:${sample.request.port}/${sample.request.database}`;
    if (!test.success) {
      console.log(`  skip  ${sample.label.padEnd(11)} ${where}  (${test.message.split('\n')[0].slice(0, 110)})`);
      if (required) annotate('error', `${sample.label} sample does not answer`, test.message);
      continue;
    }
    let note = '';
    if (checkShop) {
      const counts = {};
      for (const table of Object.keys(EXPECTED_ROWS)) {
        counts[table] = (await api.get(`/connections/${conn.id}/tables/count?schema=shop&table=${table}`)).rows;
      }
      if (!Object.entries(EXPECTED_ROWS).every(([t, n]) => counts[t] === n)) {
        annotate('warning', `${sample.label}: shop differs from the sample`, JSON.stringify(counts));
        note = `  (shop differs from the sample: ${JSON.stringify(counts)})`;
      }
    }
    console.log(`  ok    ${sample.label.padEnd(11)} ${where}  ${test.databaseProduct} ${test.databaseVersion}${note}`);
    ready.push({ key, label: sample.label, conn });
  }
  return ready;
}

/** PASS/FAIL lines and a total, for scripts that check many things. Failures are annotated in GitHub Actions. */
export function checker() {
  let failures = 0;
  const check = (name, ok, extra = '') => {
    console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? `  · ${extra}` : ''}`);
    if (!ok) {
      failures++;
      annotate('error', name, extra || 'failed');
    }
    return ok;
  };
  return { check, failures: () => failures };
}

const inActions = () => process.env.GITHUB_ACTIONS === 'true';
const escapeData = (s) => String(s).replace(/%/g, '%25').replace(/\r/g, '%0D').replace(/\n/g, '%0A');
const escapeProperty = (s) => escapeData(s).replace(/:/g, '%3A').replace(/,/g, '%2C');

/**
 * In GitHub Actions, an annotation on the run (shown on the run page, and readable through the API without
 * signing in for a public repository). Does nothing elsewhere.
 */
export function annotate(level, title, message) {
  if (inActions()) console.log(`::${level} title=${escapeProperty(title)}::${escapeData(message)}`);
}

/** In GitHub Actions, Markdown added to the run's summary page. Does nothing elsewhere. */
export function summary(markdown) {
  if (inActions() && process.env.GITHUB_STEP_SUMMARY)
    fs.appendFileSync(process.env.GITHUB_STEP_SUMMARY, `${markdown}\n`);
}

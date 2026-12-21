#!/usr/bin/env node
// Serves the built DataMine UI and forwards /api to the API gateway, the way nginx does it in Docker.
// No dependencies; any Node.js from 16 on (building the UI needs Node.js 22.22+ or 24.15+, serving it does not).
//
//   node scripts/serve-ui.mjs [--root frontend/dist/datamine-ui/browser] [--port 4200]
//                             [--api http://127.0.0.1:8080] [--host 127.0.0.1]
//
// The browser sees the UI and the API on one address, so its Origin header is not passed on: the gateway's CORS
// list only matters for pages served from somewhere else.
//
// With DATAMINE_TLS=on the port answers HTTPS, and plain HTTP sent to it is redirected there. The certificate is
// DATAMINE_TLS_CERT with its key DATAMINE_TLS_KEY (PEM files), or else the one DataMine's services make for
// DATAMINE_TLS_HOSTS when they start with DATAMINE_TLS=on: edge.crt and edge.key in DATAMINE_TLS_DIR (by default
// .runtime/data/tls). The headers every answer gets are the ones nginx sends (frontend/nginx/headers.conf).
import fs from 'node:fs';
import http from 'node:http';
import net from 'node:net';
import path from 'node:path';
import tls from 'node:tls';
import { fileURLToPath } from 'node:url';

const args = {};
for (let i = 2; i < process.argv.length; i++) {
  const m = /^--([a-z]+)(?:=(.*))?$/.exec(process.argv[i]);
  if (!m) continue;
  args[m[1]] = m[2] ?? process.argv[++i];
}
const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(args.root ?? path.join(here, '..', 'frontend', 'dist', 'datamine-ui', 'browser'));
const port = Number(args.port ?? process.env.DATAMINE_UI_PORT ?? 4200);
const api = new URL(args.api ?? process.env.DATAMINE_GATEWAY_URL ?? 'http://127.0.0.1:8080');
const index = path.join(root, 'index.html');
const secure = /^(on|true|yes|1)$/i.test(process.env.DATAMINE_TLS ?? '');

if (!fs.existsSync(index)) {
  console.error(`No UI bundle in ${root}. Build it first: scripts/build.sh --ui`);
  process.exit(1);
}

const TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
  '.webmanifest': 'application/manifest+json',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
  '.txt': 'text/plain; charset=utf-8',
};
// Not forwarded: connection-level headers, and Origin (see above).
const SKIP = new Set(['connection', 'keep-alive', 'proxy-connection', 'te', 'trailer', 'upgrade', 'host', 'origin']);

// What a page of DataMine may do: scripts, styles, fonts and requests only from DataMine itself (styles also inline:
// Angular adds its components' styles to the page), no frames of it anywhere, no plugins.
const PAGE_HEADERS = {
  'content-security-policy':
    "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; " +
    "font-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; " +
    "frame-ancestors 'none'",
  'x-content-type-options': 'nosniff',
  'x-frame-options': 'DENY',
  'referrer-policy': 'same-origin',
  'permissions-policy': 'camera=(), microphone=(), geolocation=(), payment=(), usb=()',
  'cross-origin-opener-policy': 'same-origin',
};

// Strict-Transport-Security only over HTTPS, and never for this computer's own names: a browser would then insist on
// HTTPS for every program on localhost.
function hsts(req) {
  if (!secure) return {};
  const host = (req.headers.host ?? '').replace(/:\d+$/, '').toLowerCase();
  return ['localhost', '127.0.0.1', '[::1]'].includes(host) ? {} : { 'strict-transport-security': 'max-age=31536000' };
}

/** Headers for an answer served from here (a file, or an error page). */
const page = (req, headers) => ({ ...headers, ...PAGE_HEADERS, ...hsts(req) });

function proxy(req, res) {
  const headers = {};
  for (const [name, value] of Object.entries(req.headers)) if (!SKIP.has(name)) headers[name] = value;
  headers.host = api.host;
  const client = req.socket.remoteAddress ?? '';
  headers['x-forwarded-for'] = req.headers['x-forwarded-for'] ? `${req.headers['x-forwarded-for']}, ${client}` : client;
  headers['x-forwarded-proto'] = secure ? 'https' : 'http';
  headers['x-forwarded-host'] = req.headers.host ?? '';

  const upstream = http.request(
    { hostname: api.hostname, port: api.port || 80, path: req.url, method: req.method, headers },
    (answer) => {
      // the gateway's answers have security headers of their own; Strict-Transport-Security is decided here
      const { 'strict-transport-security': _, ...answerHeaders } = answer.headers;
      res.writeHead(answer.statusCode ?? 502, { ...answerHeaders, ...hsts(req) });
      answer.pipe(res);
    },
  );
  upstream.on('error', (e) => {
    if (res.headersSent) return res.destroy();
    res.writeHead(502, page(req, { 'content-type': 'application/problem+json' }));
    res.end(
      JSON.stringify({
        title: 'Bad Gateway',
        status: 502,
        detail: `The API gateway at ${api.origin} does not answer (${e.code ?? e.message}). Is the backend running? See scripts/status.sh.`,
      }),
    );
  });
  req.pipe(upstream);
}

function serveFile(req, res) {
  if (req.method !== 'GET' && req.method !== 'HEAD') {
    res.writeHead(405, page(req, { allow: 'GET, HEAD' }));
    return res.end();
  }
  let rel;
  try {
    rel = decodeURIComponent(new URL(req.url, 'http://localhost').pathname);
  } catch {
    res.writeHead(400, page(req, {}));
    return res.end();
  }
  let file = path.join(root, path.normalize(rel));
  if (file !== root && !file.startsWith(root + path.sep)) file = index;
  let stat = fs.statSync(file, { throwIfNoEntry: false });
  if (!stat || stat.isDirectory()) {
    // Unknown asset → 404; anything else is an app route (/connections, /migrations/12) → index.html.
    if (path.extname(rel)) {
      res.writeHead(404, page(req, { 'content-type': 'text/plain; charset=utf-8' }));
      return res.end('Not found');
    }
    file = index;
    stat = fs.statSync(file, { throwIfNoEntry: false });
    if (!stat) {
      // The bundle is being rebuilt (or was deleted): answer instead of crashing, the page can simply be reloaded.
      res.writeHead(503, page(req, { 'content-type': 'text/plain; charset=utf-8', 'retry-after': '3' }));
      return res.end('The DataMine UI is being built. Reload in a moment (or build it: scripts/build.sh --ui).');
    }
  }
  const hashed = /-[A-Z0-9]{8}\.[a-z0-9]+$/.test(file);
  res.writeHead(
    200,
    page(req, {
      'content-type': TYPES[path.extname(file).toLowerCase()] ?? 'application/octet-stream',
      'content-length': stat.size,
      'cache-control': hashed ? 'public, max-age=31536000, immutable' : 'no-cache',
    }),
  );
  if (req.method === 'HEAD') return res.end();
  // The file can vanish between stat and read during a rebuild: end the response, keep the server up.
  fs.createReadStream(file)
    .on('error', () => res.destroy())
    .pipe(res);
}

function handle(req, res) {
  try {
    if (req.url === '/api' || req.url.startsWith('/api/')) proxy(req, res);
    else serveFile(req, res);
  } catch (e) {
    console.error(`${req.method} ${req.url}: ${e.message}`);
    if (!res.headersSent) res.writeHead(500, page(req, { 'content-type': 'text/plain; charset=utf-8' }));
    res.end('Internal error');
  }
}

/** The certificate and key for HTTPS: given, or the one DataMine's services made. */
function certificate() {
  const given = process.env.DATAMINE_TLS_CERT;
  const folder =
    process.env.DATAMINE_TLS_DIR ??
    path.join(process.env.DATAMINE_DATA_DIR ?? path.join(here, '..', '.runtime', 'data'), 'tls');
  const cert = given ?? path.join(folder, 'edge.crt');
  const key = given ? process.env.DATAMINE_TLS_KEY : path.join(folder, 'edge.key');
  for (const [file, what] of [
    [cert, 'certificate'],
    [key, 'key'],
  ]) {
    if (!file || !fs.existsSync(file)) {
      console.error(
        given
          ? `DATAMINE_TLS_CERT is set, so HTTPS needs its key: set DATAMINE_TLS_KEY to the key's PEM file.`
          : `HTTPS needs a ${what}, and ${file} does not exist. Set DATAMINE_TLS_CERT and DATAMINE_TLS_KEY to your ` +
              `certificate's PEM files, or start DataMine's services with DATAMINE_TLS=on: they make one in ${folder}.`,
      );
      process.exit(1);
    }
  }
  return { cert: fs.readFileSync(cert), key: fs.readFileSync(key), file: cert };
}

let server;
let scheme = 'http';
if (secure) {
  scheme = 'https';
  const { cert, key, file } = certificate();
  const https = http.createServer(handle);
  const tlsServer = tls.createServer({ cert, key, minVersion: 'TLSv1.2', ALPNProtocols: ['http/1.1'] }, (socket) =>
    https.emit('connection', socket),
  );
  tlsServer.on('tlsClientError', () => {});
  // plain HTTP sent to the HTTPS port: to the same address over HTTPS
  const redirect = http.createServer((req, res) => {
    res.writeHead(301, {
      location: `https://${req.headers.host ?? `localhost:${port}`}${req.url}`,
      'content-length': 0,
    });
    res.end();
  });
  // One port for both: a TLS connection starts with a handshake record (byte 22), anything else is plain HTTP.
  server = net.createServer((socket) => {
    socket.on('error', () => socket.destroy());
    socket.once('data', (first) => {
      socket.pause();
      socket.unshift(first);
      (first[0] === 22 ? tlsServer : redirect).emit('connection', socket);
      process.nextTick(() => socket.resume());
    });
  });
  console.log(`HTTPS with ${file}`);
} else {
  server = http.createServer(handle);
}
server.on('error', (e) => {
  console.error(e.code === 'EADDRINUSE' ? `Port ${port} is already in use.` : e.message);
  process.exit(1);
});
server.listen(port, args.host, () =>
  console.log(`DataMine UI on ${scheme}://localhost:${port}  (files: ${root}; /api → ${api.origin})`),
);
for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => {
    server.close(() => process.exit(0));
    server.closeAllConnections?.();
    if (secure) setTimeout(() => process.exit(0), 200).unref();
    setTimeout(() => process.exit(0), 2000).unref();
  });
}

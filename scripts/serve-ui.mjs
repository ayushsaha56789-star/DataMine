#!/usr/bin/env node
// Serves the built DataMine UI and forwards /api to the API gateway, the way nginx does it in Docker.
// No dependencies; any Node.js from 16 on (building the UI needs Node.js 22.22+ or 24.15+, serving it does not).
//
//   node scripts/serve-ui.mjs [--root frontend/dist/datamine-ui/browser] [--port 4200]
//                             [--api http://127.0.0.1:8080] [--host 127.0.0.1]
//
// The browser sees the UI and the API on one address, so its Origin header is not passed on: the gateway's CORS
// list only matters for pages served from somewhere else.
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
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

function proxy(req, res) {
  const headers = {};
  for (const [name, value] of Object.entries(req.headers)) if (!SKIP.has(name)) headers[name] = value;
  headers.host = api.host;
  const client = req.socket.remoteAddress ?? '';
  headers['x-forwarded-for'] = req.headers['x-forwarded-for'] ? `${req.headers['x-forwarded-for']}, ${client}` : client;
  headers['x-forwarded-proto'] = 'http';
  headers['x-forwarded-host'] = req.headers.host ?? '';

  const upstream = http.request(
    { hostname: api.hostname, port: api.port || 80, path: req.url, method: req.method, headers },
    (answer) => {
      res.writeHead(answer.statusCode ?? 502, answer.headers);
      answer.pipe(res);
    },
  );
  upstream.on('error', (e) => {
    if (res.headersSent) return res.destroy();
    res.writeHead(502, { 'content-type': 'application/problem+json' });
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
    res.writeHead(405, { allow: 'GET, HEAD' });
    return res.end();
  }
  let rel;
  try {
    rel = decodeURIComponent(new URL(req.url, 'http://localhost').pathname);
  } catch {
    res.writeHead(400);
    return res.end();
  }
  let file = path.join(root, path.normalize(rel));
  if (file !== root && !file.startsWith(root + path.sep)) file = index;
  let stat = fs.statSync(file, { throwIfNoEntry: false });
  if (!stat || stat.isDirectory()) {
    // Unknown asset → 404; anything else is an app route (/connections, /migrations/12) → index.html.
    if (path.extname(rel)) {
      res.writeHead(404, { 'content-type': 'text/plain; charset=utf-8' });
      return res.end('Not found');
    }
    file = index;
    stat = fs.statSync(file, { throwIfNoEntry: false });
    if (!stat) {
      // The bundle is being rebuilt (or was deleted): answer instead of crashing, the page can simply be reloaded.
      res.writeHead(503, { 'content-type': 'text/plain; charset=utf-8', 'retry-after': '3' });
      return res.end('The DataMine UI is being built. Reload in a moment (or build it: scripts/build.sh --ui).');
    }
  }
  const hashed = /-[A-Z0-9]{8}\.[a-z0-9]+$/.test(file);
  res.writeHead(200, {
    'content-type': TYPES[path.extname(file).toLowerCase()] ?? 'application/octet-stream',
    'content-length': stat.size,
    'cache-control': hashed ? 'public, max-age=31536000, immutable' : 'no-cache',
    'x-content-type-options': 'nosniff',
  });
  if (req.method === 'HEAD') return res.end();
  // The file can vanish between stat and read during a rebuild: end the response, keep the server up.
  fs.createReadStream(file)
    .on('error', () => res.destroy())
    .pipe(res);
}

const server = http.createServer((req, res) => {
  try {
    if (req.url === '/api' || req.url.startsWith('/api/')) proxy(req, res);
    else serveFile(req, res);
  } catch (e) {
    console.error(`${req.method} ${req.url}: ${e.message}`);
    if (!res.headersSent) res.writeHead(500, { 'content-type': 'text/plain; charset=utf-8' });
    res.end('Internal error');
  }
});
server.on('error', (e) => {
  console.error(e.code === 'EADDRINUSE' ? `Port ${port} is already in use.` : e.message);
  process.exit(1);
});
server.listen(port, args.host, () =>
  console.log(`DataMine UI on http://localhost:${port}  (files: ${root}; /api → ${api.origin})`),
);
for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => {
    server.close(() => process.exit(0));
    server.closeAllConnections?.();
    setTimeout(() => process.exit(0), 2000).unref();
  });
}

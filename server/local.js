// Runs worker.js on this computer for testing (Node 22.13 or newer): UPLOAD_KEY=<secret> node local.js
// SQLite and a folder stand in for Cloudflare's D1 and KV.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { Readable } from 'node:stream';
import { fileURLToPath } from 'node:url';
import worker from './worker.js';

function database(file) {
  const db = new DatabaseSync(file);
  const statement = (sql, args = []) => ({
    bind: (...values) => statement(sql, values),
    first: async () => db.prepare(sql).get(...args) ?? null,
    all: async () => ({ results: db.prepare(sql).all(...args) }),
    run: async () => { db.prepare(sql).run(...args); }
  });
  return {
    prepare: (sql) => statement(sql),
    batch: async (statements) => {
      db.exec('BEGIN');
      try { for (const s of statements) await s.run(); db.exec('COMMIT'); } catch (e) { db.exec('ROLLBACK'); throw e; }
    },
    close: () => db.close()
  };
}

function files(dir) {
  const file = (key) => path.join(dir, key.replace('/', '_'));
  return {
    put: async (key, bytes) => fs.writeFileSync(file(key), bytes),
    get: async (key) => (fs.existsSync(file(key)) ? Readable.toWeb(fs.createReadStream(file(key))) : null),
    delete: async (key) => fs.rmSync(file(key), { force: true })
  };
}

export function createServer({ dataDir, ...settings }) {
  const photos = path.join(dataDir, 'photos');
  fs.mkdirSync(photos, { recursive: true });
  const env = { ...settings, DB: database(path.join(dataDir, 'data.sqlite')), PHOTOS: files(photos) };
  const server = http.createServer(async (req, res) => {
    const pending = [];
    const headers = new Headers(Object.entries(req.headers).map(([k, v]) => [k, String(v)]));
    headers.set('cf-connecting-ip', req.socket.remoteAddress);
    const body = ['GET', 'HEAD'].includes(req.method) ? undefined : Readable.toWeb(req);
    const response = await worker.fetch(new Request(`http://localhost${req.url}`, { method: req.method, headers, body, duplex: 'half' }),
      env, { waitUntil: (promise) => pending.push(promise) });
    res.writeHead(response.status, Object.fromEntries(response.headers));
    res.end(Buffer.from(await response.arrayBuffer()));
    await Promise.all(pending);
  });
  server.on('close', () => env.DB.close());
  return server;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const { PORT = 8080, DATA_DIR, ...settings } = process.env;
  createServer({ ...settings, dataDir: DATA_DIR || fileURLToPath(new URL('data', import.meta.url)) })
    .listen(Number(PORT), () => console.log(`Listening on :${PORT}`));
}

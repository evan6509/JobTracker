// Job progress server: the app uploads daily logs, clients read them at /j/<token> with no login.
// It also takes estimate requests from the website and notifies phones (estimates.js, push.js).
// No dependencies. Run: UPLOAD_KEY=<secret> node server.js  (put HTTPS in front, e.g. Caddy or Fly.io).
'use strict';
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const { createEstimates } = require('./estimates');
const { createPush } = require('./push');

const TOKEN = /^[A-Za-z0-9_-]{22,64}$/;
const DATE = /^\d{4}-\d{2}-\d{2}$/;
const PHOTO = /^\d{4}-\d{2}-\d{2}-\d{1,2}-[a-f0-9]{8}\.jpg$/;
const MAX_BODY = 60 * 1024 * 1024;
const MAX_FORM = 64 * 1024;
const MAX_PHOTOS = 10;
const MAX_PHOTO_BYTES = 8 * 1024 * 1024;

function createServer({ uploadKey, dataDir, ...estimateOptions }) {
  if (!uploadKey || uploadKey.length < 16) throw new Error('UPLOAD_KEY must be at least 16 characters');
  const keyHash = crypto.createHash('sha256').update(uploadKey).digest();
  const hasKey = (req) => crypto.timingSafeEqual(
    crypto.createHash('sha256').update(String(req.headers['x-upload-key'] || '')).digest(), keyHash);
  const estimates = createEstimates({ dataDir, ...estimateOptions });
  const jobDir = (token) => path.join(dataDir, 'jobs', token);
  const readJob = (token) => {
    try { return JSON.parse(fs.readFileSync(path.join(jobDir(token), 'job.json'), 'utf8')); }
    catch (e) { if (e.code === 'ENOENT') return null; throw e; }
  };
  // Uploads for one job run one at a time so two posts can't interleave their read-modify-write.
  const queues = new Map();
  const serialize = (token, fn) => {
    const next = (queues.get(token) || Promise.resolve()).then(fn, fn);
    queues.set(token, next.catch(() => {}));
    return next;
  };

  async function upload(req, res, token) {
    if (!hasKey(req)) return send(res, 401, 'Wrong upload key');
    let body;
    try { body = JSON.parse((await readBody(req, MAX_BODY)).toString('utf8')); } catch (e) { return send(res, e.status || 400, e.message || 'Bad JSON'); }
    const log = body && body.log;
    const title = String(body && body.jobTitle || '').slice(0, 200);
    if (!log || !DATE.test(log.date) || !Number.isInteger(log.percent) || log.percent < 0 || log.percent > 100 ||
        typeof log.notes !== 'string' || log.notes.length > 5000 || !Array.isArray(log.photos) || log.photos.length > MAX_PHOTOS) {
      return send(res, 400, 'Invalid log');
    }
    const photos = [];
    for (const encoded of log.photos) {
      const bytes = typeof encoded === 'string' ? Buffer.from(encoded, 'base64') : Buffer.alloc(0);
      if (bytes.length < 4 || bytes.length > MAX_PHOTO_BYTES || bytes[0] !== 0xff || bytes[1] !== 0xd8) return send(res, 400, 'Photos must be JPEG');
      photos.push(bytes);
    }
    await serialize(token, () => {
      const dir = jobDir(token);
      fs.mkdirSync(dir, { recursive: true });
      const job = readJob(token) || { logs: [] };
      const old = job.logs.find((l) => l.date === log.date);
      const names = photos.map((bytes, i) => {
        const name = `${log.date}-${i}-${crypto.randomBytes(4).toString('hex')}.jpg`;
        fs.writeFileSync(path.join(dir, name), bytes);
        return name;
      });
      job.title = title || job.title || 'Job';
      job.logs = job.logs.filter((l) => l.date !== log.date)
        .concat({ date: log.date, percent: log.percent, notes: log.notes, photos: names, postedAt: Date.now() })
        .sort((a, b) => b.date.localeCompare(a.date));
      const tmp = path.join(dir, 'job.json.tmp');
      fs.writeFileSync(tmp, JSON.stringify(job));
      fs.renameSync(tmp, path.join(dir, 'job.json'));
      // Old photos go only after the new record is saved, so a crash never leaves a log pointing at nothing.
      if (old) old.photos.forEach((name) => fs.rmSync(path.join(dir, name), { force: true }));
    });
    send(res, 200, JSON.stringify({ ok: true }), 'application/json');
  }

  // The only route that takes data from the public web: the website's estimate form.
  async function submitEstimate(req, res) {
    const origin = estimates.allowedOrigin(req.headers.origin);
    if (!origin) return send(res, 403, 'Unknown site');
    res.setHeader('Access-Control-Allow-Origin', origin);
    res.setHeader('Vary', 'Origin');
    let body;
    try { body = await readBody(req, MAX_FORM); } catch (e) { return send(res, e.status || 400, e.message); }
    const status = await estimates.submit(body, req.headers['content-type'], estimates.clientIp(req));
    send(res, status, JSON.stringify({ ok: status === 200 }), 'application/json');
  }

  // Everything here needs the upload key.
  async function appRequest(req, res, url, parts) {
    if (!hasKey(req)) return send(res, 401, 'Wrong upload key');
    const json = (value) => send(res, 200, JSON.stringify(value), 'application/json');
    const route = `${req.method} ${parts[1]}`;
    if (route === 'GET estimates' && parts.length === 2) return json({ estimates: estimates.list() });
    if (route === 'DELETE estimates' && parts.length === 3 && estimates.remove(parts[2])) return json({ ok: true });
    if (route === 'GET push-config' && parts.length === 2) {
      const config = estimates.pushConfig(url.searchParams.get('app'));
      return config ? json(config) : send(res, 404, 'Notifications are not set up');
    }
    if (route === 'POST devices' && parts.length === 2) {
      let token;
      try { token = JSON.parse(await readBody(req, MAX_FORM)).token; } catch (e) { return send(res, e.status || 400, 'Bad JSON'); }
      return estimates.addDevice(token) ? json({ ok: true }) : send(res, 400, 'Invalid device');
    }
    send(res, 404, 'Not found');
  }

  return http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url, 'http://x');
      const parts = url.pathname.split('/').filter(Boolean);
      if (req.method === 'POST' && parts.length === 4 && parts[0] === 'api' && parts[1] === 'jobs' &&
          TOKEN.test(parts[2]) && parts[3] === 'logs') return await upload(req, res, parts[2]);
      if (req.method === 'POST' && url.pathname === '/api/estimates') return await submitEstimate(req, res);
      if (parts[0] === 'api' && ['estimates', 'devices', 'push-config'].includes(parts[1])) return await appRequest(req, res, url, parts);
      if (req.method !== 'GET' || parts[0] !== 'j' || !TOKEN.test(parts[1] || '')) return send(res, 404, 'Not found');
      if (parts.length === 4 && parts[2] === 'p' && PHOTO.test(parts[3])) {
        const file = path.join(jobDir(parts[1]), parts[3]);
        if (!fs.existsSync(file)) return send(res, 404, 'Not found');
        res.writeHead(200, { 'Content-Type': 'image/jpeg', 'Cache-Control': 'public, max-age=31536000, immutable' });
        return fs.createReadStream(file).pipe(res);
      }
      if (parts.length !== 2) return send(res, 404, 'Not found');
      const job = readJob(parts[1]);
      res.writeHead(job ? 200 : 404, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store',
        'Referrer-Policy': 'no-referrer', 'X-Robots-Tag': 'noindex' });
      res.end(page(job, parts[1]));
    } catch (e) {
      console.error(e);
      if (!res.headersSent) send(res, 500, 'Server error'); else res.destroy();
    }
  });
}

function readBody(req, limit) {
  return new Promise((resolve, reject) => {
    const chunks = []; let size = 0;
    req.on('data', (c) => {
      size += c.length;
      // Keep reading without storing, so the sender gets the 413 instead of a dropped connection.
      if (size > limit) { chunks.length = 0; reject(Object.assign(new Error('Upload too large'), { status: 413 })); }
      else chunks.push(c);
    });
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
}

function send(res, status, text, type = 'text/plain; charset=utf-8') {
  res.writeHead(status, { 'Content-Type': type }); res.end(text);
}

const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const day = (d) => new Date(d + 'T12:00:00Z').toLocaleDateString('en-US', { weekday: 'long', month: 'long', day: 'numeric', year: 'numeric', timeZone: 'UTC' });

function entry(log, token, latest) {
  return `<section class="${latest ? 'card latest' : 'card'}">
<div class="row"><h${latest ? 2 : 3}>${latest ? 'Latest update · ' : ''}${esc(day(log.date))}</h${latest ? 2 : 3}><b>${log.percent}%</b></div>
<div class="bar" role="progressbar" aria-valuenow="${log.percent}" aria-valuemin="0" aria-valuemax="100"><span style="width:${log.percent}%"></span></div>
${log.notes ? `<p>${esc(log.notes).replace(/\n/g, '<br>')}</p>` : ''}
${log.photos.length ? `<div class="photos">${log.photos.map((p, i) =>
    `<a href="/j/${token}/p/${p}"><img src="/j/${token}/p/${p}" alt="Progress photo ${i + 1}, ${esc(day(log.date))}" loading="lazy"></a>`).join('')}</div>` : ''}
</section>`;
}

function page(job, token) {
  const title = job ? esc(job.title) : 'Job not found';
  const [latest, ...history] = job ? job.logs : [];
  return `<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex"><title>${title}</title><style>
body{margin:0;font:16px/1.5 system-ui,sans-serif;background:#f4f1ea;color:#1d1d1b}
main{max-width:720px;margin:auto;padding:24px 16px}h1{margin:0 0 4px}.muted{color:#5e5a52}
.card{background:#fff;border-radius:12px;padding:16px;margin:16px 0}.latest{border:2px solid #2f6b3d}
.row{display:flex;justify-content:space-between;align-items:baseline;gap:12px}h2,h3{margin:0;font-size:1.05rem}
.bar{height:10px;background:#e3ded3;border-radius:5px;margin:8px 0;overflow:hidden}.bar span{display:block;height:100%;background:#2f6b3d}
.photos{display:grid;grid-template-columns:repeat(auto-fill,minmax(140px,1fr));gap:8px}.photos img{width:100%;aspect-ratio:1;object-fit:cover;border-radius:8px}
@media(prefers-color-scheme:dark){body{background:#151513;color:#eee}.card{background:#23231f}.muted{color:#aaa49a}.bar{background:#3a3832}}
</style></head><body><main><h1>${title}</h1>
${!job ? '<p class="muted">This link has no updates yet. Check back soon.</p>'
    : `<p class="muted">Daily progress from your contractor. This page updates when a new log is posted.</p>
${entry(latest, token, true)}${history.length ? `<h2>Job history</h2>${history.map((l) => entry(l, token, false)).join('')}` : ''}`}
</main></body></html>`;
}

module.exports = { createServer };

if (require.main === module) {
  const port = Number(process.env.PORT || 8080);
  const env = process.env;
  // Hosts with secret settings but no secret files can hold the JSON itself.
  const readJson = (value) => JSON.parse(value.trim().startsWith('{') ? value : fs.readFileSync(value, 'utf8'));
  const push = env.FIREBASE_SERVICE_ACCOUNT && env.GOOGLE_SERVICES
    ? createPush({ account: readJson(env.FIREBASE_SERVICE_ACCOUNT), services: readJson(env.GOOGLE_SERVICES) }) : null;
  createServer({ uploadKey: env.UPLOAD_KEY, dataDir: env.DATA_DIR || path.join(__dirname, 'data'), push,
    siteOrigins: (env.SITE_ORIGIN || '').split(',').map((s) => s.trim()).filter(Boolean),
    turnstileSecret: env.TURNSTILE_SECRET, clientIpHeader: env.CLIENT_IP_HEADER })
    .listen(port, () => console.log(`Listening on :${port}`));
}

// Job Tracker server, a Cloudflare Worker that fits the free plan.
// - The app uploads daily logs, and clients read them at /j/<token> with no login.
// - The website's estimate form posts to /api/estimates; the app lists the requests and phones get a push.
// Bindings: DB (D1), PHOTOS (KV). Settings are listed in the README. Run it on a computer with local.js.

const TOKEN = /^[A-Za-z0-9_-]{22,64}$/;
const DATE = /^\d{4}-\d{2}-\d{2}$/;
const PHOTO = /^\d{4}-\d{2}-\d{2}-\d{1,2}-[a-f0-9]{8}\.jpg$/;
const ESTIMATE_ID = /^\d{13}-[a-f0-9]{16}$/;
const DEVICE = /^[\w:.-]{20,4096}$/;
const MAX_TEXT = 64 * 1024;
const MAX_PHOTOS = 10;
const MAX_PHOTO_BYTES = 8 * 1024 * 1024;
const FORM_LIMITS = { name: 120, phone: 40, email: 200, address: 300, project: 80, timing: 80, details: 5000 };
const FORM_REQUIRED = ['name', 'phone', 'address', 'project', 'details'];
const REQUESTS_PER_HOUR = 10;
const MAX_DEVICES = 40; // Free Workers may make 50 outgoing requests each time they run.

class HttpError extends Error {
  constructor(status, message) { super(message); this.status = status; }
}

export default {
  async fetch(request, env, ctx) {
    try {
      return await route(request, env, ctx);
    } catch (e) {
      if (e instanceof HttpError) return text(e.status, e.message);
      console.error(e);
      return text(500, 'Server error');
    }
  }
};

async function route(request, env, ctx) {
  if (!env.UPLOAD_KEY || env.UPLOAD_KEY.length < 16) throw new Error('UPLOAD_KEY must be at least 16 characters');
  const url = new URL(request.url);
  const parts = url.pathname.split('/').filter(Boolean);
  const { method } = request;
  if (parts[0] === 'j' && method === 'GET' && TOKEN.test(parts[1] || '')) return clientPage(env, parts);
  if (parts[0] !== 'api') throw new HttpError(404, 'Not found');
  if (method === 'POST' && url.pathname === '/api/estimates') return submitEstimate(request, env, ctx);

  // Everything below needs the upload key.
  if (!await sameSecret(request.headers.get('x-upload-key') || '', env.UPLOAD_KEY)) throw new HttpError(401, 'Wrong upload key');
  await ready(env);
  if (parts[1] === 'jobs' && TOKEN.test(parts[2] || '')) {
    if (method === 'PUT' && parts[3] === 'photos' && parts.length === 5) return savePhoto(request, env, parts[2], parts[4]);
    if (method === 'POST' && parts[3] === 'logs' && parts.length === 4) return saveLog(request, env, parts[2]);
  }
  if (parts[1] === 'estimates' && method === 'GET' && parts.length === 2) {
    const { results } = await env.DB.prepare('SELECT id, received_at, data FROM estimates ORDER BY id DESC LIMIT 200').all();
    return json({ estimates: results.map((r) => ({ id: r.id, receivedAt: r.received_at, ...JSON.parse(r.data) })) });
  }
  if (parts[1] === 'estimates' && method === 'DELETE' && parts.length === 3 && ESTIMATE_ID.test(parts[2])) {
    await env.DB.prepare('DELETE FROM estimates WHERE id = ?').bind(parts[2]).run();
    return json({ ok: true });
  }
  if (parts[1] === 'push-config' && method === 'GET' && parts.length === 2) {
    const config = pushConfig(env, url.searchParams.get('app'));
    if (!config) throw new HttpError(404, 'Notifications are not set up');
    return json(config);
  }
  if (parts[1] === 'devices' && method === 'POST' && parts.length === 2) {
    const token = (await readJson(request)).token;
    if (typeof token !== 'string' || !DEVICE.test(token)) throw new HttpError(400, 'Invalid device');
    await env.DB.batch([
      env.DB.prepare('INSERT INTO devices (token, seen_at) VALUES (?, ?) ON CONFLICT (token) DO UPDATE SET seen_at = excluded.seen_at').bind(token, Date.now()),
      env.DB.prepare('DELETE FROM devices WHERE token NOT IN (SELECT token FROM devices ORDER BY seen_at DESC LIMIT ?)').bind(MAX_DEVICES)
    ]);
    return json({ ok: true });
  }
  throw new HttpError(404, 'Not found');
}

// ---- Storage ----

const SCHEMA = [
  'CREATE TABLE IF NOT EXISTS jobs (token TEXT PRIMARY KEY, title TEXT NOT NULL)',
  `CREATE TABLE IF NOT EXISTS logs (token TEXT NOT NULL, date TEXT NOT NULL, percent INTEGER NOT NULL, notes TEXT NOT NULL,
    photos TEXT NOT NULL, posted_at INTEGER NOT NULL, PRIMARY KEY (token, date))`,
  'CREATE TABLE IF NOT EXISTS estimates (id TEXT PRIMARY KEY, received_at INTEGER NOT NULL, sender TEXT NOT NULL, data TEXT NOT NULL)',
  'CREATE INDEX IF NOT EXISTS estimates_sender ON estimates (sender, received_at)',
  'CREATE TABLE IF NOT EXISTS devices (token TEXT PRIMARY KEY, seen_at INTEGER NOT NULL)'
];
const prepared = new WeakSet();

/** Creates the tables the first time each copy of the Worker runs, so there is no separate setup step. */
async function ready(env) {
  if (prepared.has(env.DB)) return;
  await env.DB.batch(SCHEMA.map((sql) => env.DB.prepare(sql)));
  prepared.add(env.DB);
}

const photoKey = (token, name) => `${token}/${name}`;

// ---- Daily logs ----

// Photos arrive one at a time as plain JPEG bytes: unpacking them from one big upload would pass the free plan's CPU limit.
async function savePhoto(request, env, token, name) {
  if (!PHOTO.test(name)) throw new HttpError(400, 'Invalid photo name');
  const bytes = await readBody(request, MAX_PHOTO_BYTES);
  if (bytes.length < 4 || bytes[0] !== 0xff || bytes[1] !== 0xd8) throw new HttpError(400, 'Photos must be JPEG');
  await env.PHOTOS.put(photoKey(token, name), bytes);
  return json({ ok: true });
}

async function saveLog(request, env, token) {
  const body = await readJson(request);
  const log = body.log;
  const title = String(body.jobTitle || '').slice(0, 200);
  if (!log || !DATE.test(log.date) || !Number.isInteger(log.percent) || log.percent < 0 || log.percent > 100 ||
      typeof log.notes !== 'string' || log.notes.length > 5000 || !Array.isArray(log.photos) || log.photos.length > MAX_PHOTOS ||
      !log.photos.every((name) => typeof name === 'string' && PHOTO.test(name) && name.startsWith(log.date))) {
    throw new HttpError(400, 'Invalid log');
  }
  const old = await env.DB.prepare('SELECT photos FROM logs WHERE token = ? AND date = ?').bind(token, log.date).first();
  await env.DB.batch([
    env.DB.prepare(`INSERT INTO jobs (token, title) VALUES (?1, ?2)
      ON CONFLICT (token) DO UPDATE SET title = excluded.title WHERE ?3 = 1`).bind(token, title || 'Job', title ? 1 : 0),
    env.DB.prepare('INSERT OR REPLACE INTO logs (token, date, percent, notes, photos, posted_at) VALUES (?, ?, ?, ?, ?, ?)')
      .bind(token, log.date, log.percent, log.notes, JSON.stringify(log.photos), Date.now())
  ]);
  // Old photos go only after the new record is saved, so a failure never leaves a log pointing at nothing.
  const dropped = old ? JSON.parse(old.photos).filter((name) => !log.photos.includes(name)) : [];
  await Promise.all(dropped.map((name) => env.PHOTOS.delete(photoKey(token, name))));
  return json({ ok: true });
}

async function clientPage(env, parts) {
  const token = parts[1];
  if (parts.length === 4 && parts[2] === 'p' && PHOTO.test(parts[3])) {
    const photo = await env.PHOTOS.get(photoKey(token, parts[3]), 'stream');
    if (!photo) throw new HttpError(404, 'Not found');
    return new Response(photo, { headers: { 'Content-Type': 'image/jpeg', 'Cache-Control': 'public, max-age=31536000, immutable' } });
  }
  if (parts.length !== 2) throw new HttpError(404, 'Not found');
  await ready(env);
  const found = await env.DB.prepare('SELECT title FROM jobs WHERE token = ?').bind(token).first();
  const logs = found ? (await env.DB.prepare('SELECT date, percent, notes, photos FROM logs WHERE token = ? ORDER BY date DESC').bind(token).all()).results : [];
  const job = found && { title: found.title, logs: logs.map((l) => ({ ...l, photos: JSON.parse(l.photos) })) };
  return new Response(page(job, token), { status: job ? 200 : 404, headers: { 'Content-Type': 'text/html; charset=utf-8',
    'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer', 'X-Robots-Tag': 'noindex' } });
}

// ---- Estimate requests ----

/** The only route that takes data from the public web. */
async function submitEstimate(request, env, ctx) {
  const origin = request.headers.get('origin');
  if (!origin || !(env.SITE_ORIGIN || '').split(',').map((s) => s.trim()).includes(origin)) throw new HttpError(403, 'Unknown site');
  let status = 200;
  try {
    const bytes = await readBody(request, MAX_TEXT);
    let form;
    try { form = await new Response(bytes, { headers: { 'content-type': request.headers.get('content-type') || '' } }).formData(); }
    catch { throw new HttpError(400, 'Invalid form'); }
    const fields = cleanEstimate(form);
    if (!fields) throw new HttpError(400, 'Invalid form');
    await ready(env);
    const now = Date.now();
    // A keyed hash is enough to limit repeat senders without storing visitors' addresses.
    const sender = (await sha256(`${env.UPLOAD_KEY}|${request.headers.get('cf-connecting-ip') || ''}`)).slice(0, 16);
    const { sent } = await env.DB.prepare('SELECT COUNT(*) AS sent FROM estimates WHERE sender = ? AND received_at > ?').bind(sender, now - 3600_000).first();
    if (sent >= REQUESTS_PER_HOUR) throw new HttpError(429, 'Too many requests');
    if (!await isHuman(env, form.get('cf-turnstile-response'))) throw new HttpError(403, 'Spam check failed');
    const id = `${now}-${hex(crypto.getRandomValues(new Uint8Array(8)))}`;
    await env.DB.prepare('INSERT INTO estimates (id, received_at, sender, data) VALUES (?, ?, ?, ?)').bind(id, now, sender, JSON.stringify(fields)).run();
    // Saved first. The visitor's answer never waits on the push, and a failed push loses nothing.
    ctx.waitUntil(notify(env, id, fields.project).catch((e) => console.error('Push failed:', e.message)));
  } catch (e) {
    if (!(e instanceof HttpError)) console.error(e);
    status = e instanceof HttpError ? e.status : 500;
  }
  return json({ ok: status === 200 }, status, { 'Access-Control-Allow-Origin': origin, Vary: 'Origin' });
}

/** Checks and trims the form's fields. Returns null when something required is missing or a value is too long. */
function cleanEstimate(form) {
  const out = {};
  for (const [field, limit] of Object.entries(FORM_LIMITS)) {
    const value = form.get(field);
    if (value !== null && typeof value !== 'string') return null;
    out[field] = (value || '').trim();
    if (out[field].length > limit) return null;
  }
  if (FORM_REQUIRED.some((field) => !out[field]) || out.phone.replace(/\D/g, '').length < 10) return null;
  return out;
}

async function isHuman(env, token) {
  if (!env.TURNSTILE_SECRET) return true;
  if (typeof token !== 'string' || !token) return false;
  const res = await fetch('https://challenges.cloudflare.com/turnstile/v0/siteverify', {
    method: 'POST', body: new URLSearchParams({ secret: env.TURNSTILE_SECRET, response: token }) });
  return (await res.json()).success === true;
}

// ---- Push notifications (Firebase Cloud Messaging) ----

let access = null;

async function googleToken(account) {
  if (access && access.email === account.client_email && access.expires > Date.now() + 60_000) return access.token;
  const iat = Math.floor(Date.now() / 1000);
  const encode = (value) => base64url(new TextEncoder().encode(JSON.stringify(value)));
  const unsigned = `${encode({ alg: 'RS256', typ: 'JWT' })}.${encode({ iss: account.client_email,
    scope: 'https://www.googleapis.com/auth/firebase.messaging', aud: 'https://oauth2.googleapis.com/token', iat, exp: iat + 3600 })}`;
  const der = Uint8Array.from(atob(account.private_key.replace(/-----[^-]+-----|\s/g, '')), (c) => c.charCodeAt(0));
  const algorithm = { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' };
  const key = await crypto.subtle.importKey('pkcs8', der, algorithm, false, ['sign']);
  const signature = base64url(new Uint8Array(await crypto.subtle.sign(algorithm, key, new TextEncoder().encode(unsigned))));
  const res = await fetch('https://oauth2.googleapis.com/token', { method: 'POST',
    body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion: `${unsigned}.${signature}` }) });
  if (!res.ok) throw new Error(`Google sign-in returned ${res.status}`);
  const body = await res.json();
  access = { email: account.client_email, token: body.access_token, expires: Date.now() + body.expires_in * 1000 };
  return access.token;
}

/** Only the project type goes in the push. Customer details stay here until the app asks for them. */
async function notify(env, id, project) {
  if (!env.FIREBASE_SERVICE_ACCOUNT) return;
  const { results } = await env.DB.prepare('SELECT token FROM devices').all();
  if (!results.length) return;
  const account = JSON.parse(env.FIREBASE_SERVICE_ACCOUNT);
  const authorization = `Bearer ${await googleToken(account)}`;
  await Promise.all(results.map(async ({ token }) => {
    try {
      const res = await fetch(`https://fcm.googleapis.com/v1/projects/${account.project_id}/messages:send`, { method: 'POST',
        headers: { authorization, 'content-type': 'application/json' },
        body: JSON.stringify({ message: { token, data: { type: 'estimate', id, project }, android: { priority: 'HIGH' } } }) });
      if (res.ok) return;
      // That phone no longer has the app.
      if (res.status === 404 && (await res.text()).includes('UNREGISTERED')) await env.DB.prepare('DELETE FROM devices WHERE token = ?').bind(token).run();
      else console.error(`Push failed: Firebase returned ${res.status}`);
    } catch (e) { console.error('Push failed:', e.message); }
  }));
}

/** The app's part of google-services.json. These values are not secret. */
function pushConfig(env, packageName) {
  if (!env.GOOGLE_SERVICES || !env.FIREBASE_SERVICE_ACCOUNT) return null;
  const services = JSON.parse(env.GOOGLE_SERVICES);
  const client = services.client.find((c) => c.client_info.android_client_info.package_name === packageName);
  return client ? { projectId: services.project_info.project_id, senderId: services.project_info.project_number,
    appId: client.client_info.mobilesdk_app_id, apiKey: client.api_key[0].current_key } : null;
}

// ---- Helpers ----

const text = (status, body) => new Response(body, { status, headers: { 'Content-Type': 'text/plain; charset=utf-8' } });
const json = (value, status = 200, headers = {}) => new Response(JSON.stringify(value), { status, headers: { 'Content-Type': 'application/json', ...headers } });
const hex = (bytes) => [...bytes].map((b) => b.toString(16).padStart(2, '0')).join('');
const base64url = (bytes) => btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=/g, '');
const sha256 = async (value) => hex(new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(value))));

async function sameSecret(given, expected) {
  const [a, b] = await Promise.all([sha256(given), sha256(expected)]);
  let different = 0;
  for (let i = 0; i < a.length; i++) different |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return different === 0;
}

async function readBody(request, limit) {
  if (Number(request.headers.get('content-length')) > limit) throw new HttpError(413, 'Upload too large');
  const chunks = [];
  let size = 0;
  if (request.body) for await (const chunk of request.body) {
    size += chunk.length;
    if (size > limit) throw new HttpError(413, 'Upload too large');
    chunks.push(chunk);
  }
  const out = new Uint8Array(size);
  let at = 0;
  for (const chunk of chunks) { out.set(chunk, at); at += chunk.length; }
  return out;
}

async function readJson(request) {
  const bytes = await readBody(request, MAX_TEXT);
  let value;
  try { value = JSON.parse(new TextDecoder().decode(bytes)); } catch { throw new HttpError(400, 'Bad JSON'); }
  if (!value || typeof value !== 'object') throw new HttpError(400, 'Bad JSON');
  return value;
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


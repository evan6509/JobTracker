// Estimate requests: the website's form posts here, and the app lists them and gets a push notification.
'use strict';
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

const ID = /^\d{13}-[a-f0-9]{16}$/;
const LIMITS = { name: 120, phone: 40, email: 200, address: 300, project: 80, timing: 80, details: 5000 };
const REQUIRED = ['name', 'phone', 'address', 'project', 'details'];
const PER_HOUR = 10;
const MAX_DEVICES = 50;

/** Checks and trims the form's fields. Returns null when something required is missing or a value is too long. */
function cleanEstimate(form) {
  const out = {};
  for (const [field, limit] of Object.entries(LIMITS)) {
    const value = form.get(field);
    if (value !== null && typeof value !== 'string') return null;
    out[field] = (value || '').trim();
    if (out[field].length > limit) return null;
  }
  if (REQUIRED.some((field) => !out[field])) return null;
  if (out.phone.replace(/\D/g, '').length < 10) return null;
  return out;
}

function createEstimates({ dataDir, siteOrigins = [], turnstileSecret, clientIpHeader, push, fetchImpl = fetch, now = Date.now }) {
  const dir = path.join(dataDir, 'estimates');
  const devicesFile = path.join(dataDir, 'devices.json');
  const recent = new Map();

  const writeJson = (file, value) => {
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(`${file}.tmp`, JSON.stringify(value), { mode: 0o600 });
    fs.renameSync(`${file}.tmp`, file);
  };
  const devices = () => {
    try { return JSON.parse(fs.readFileSync(devicesFile, 'utf8')); }
    catch (e) { if (e.code === 'ENOENT') return []; throw e; }
  };

  function tooMany(ip) {
    const cutoff = now() - 3600_000;
    for (const [key, times] of recent) if (times[times.length - 1] < cutoff) recent.delete(key);
    const times = (recent.get(ip) || []).filter((t) => t > cutoff);
    if (times.length >= PER_HOUR) return true;
    recent.set(ip, [...times, now()]);
    return false;
  }

  async function isHuman(token) {
    if (!turnstileSecret) return true;
    if (typeof token !== 'string' || !token) return false;
    const res = await fetchImpl('https://challenges.cloudflare.com/turnstile/v0/siteverify', {
      method: 'POST', body: new URLSearchParams({ secret: turnstileSecret, response: token }), signal: AbortSignal.timeout(10_000) });
    return (await res.json()).success === true;
  }

  async function notify(estimate) {
    if (!push) return;
    // Only the project type goes in the push. Customer details stay on this server until the app asks for them.
    const dead = [];
    await Promise.all(devices().map(async (token) => {
      try { if (await push.send(token, { type: 'estimate', id: estimate.id, project: estimate.project }) === 'gone') dead.push(token); }
      catch (e) { console.error('Push failed:', e.message); }
    }));
    if (dead.length) writeJson(devicesFile, devices().filter((token) => !dead.includes(token)));
  }

  return {
    allowedOrigin: (origin) => (siteOrigins.includes(origin) ? origin : null),
    clientIp: (req) => String((clientIpHeader && req.headers[clientIpHeader.toLowerCase()]) || req.socket.remoteAddress),

    /** Saves a request, then notifies phones in the background. The visitor's answer never waits on the push. */
    async submit(body, contentType, ip) {
      let form;
      try { form = await new Response(body, { headers: { 'content-type': contentType || '' } }).formData(); }
      catch { return 400; }
      const fields = cleanEstimate(form);
      if (!fields) return 400;
      if (tooMany(ip)) return 429;
      if (!await isHuman(form.get('cf-turnstile-response'))) return 403;
      const receivedAt = now();
      const estimate = { id: `${receivedAt}-${crypto.randomBytes(8).toString('hex')}`, receivedAt, ...fields };
      writeJson(path.join(dir, `${estimate.id}.json`), estimate);
      notify(estimate).catch((e) => console.error('Push failed:', e.message));
      return 200;
    },

    list() {
      let names;
      try { names = fs.readdirSync(dir); } catch (e) { if (e.code === 'ENOENT') return []; throw e; }
      return names.filter((n) => n.endsWith('.json') && ID.test(n.slice(0, -5))).sort().reverse().slice(0, 200)
        .map((n) => JSON.parse(fs.readFileSync(path.join(dir, n), 'utf8')));
    },

    remove(id) {
      if (!ID.test(id)) return false;
      fs.rmSync(path.join(dir, `${id}.json`), { force: true });
      return true;
    },

    addDevice(token) {
      if (typeof token !== 'string' || !/^[\w:.-]{20,4096}$/.test(token)) return false;
      writeJson(devicesFile, [...devices().filter((t) => t !== token), token].slice(-MAX_DEVICES));
      return true;
    },

    pushConfig: (packageName) => (push ? push.config(packageName) : null)
  };
}

module.exports = { createEstimates };

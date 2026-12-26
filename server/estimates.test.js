'use strict';
const test = require('node:test');
const assert = require('node:assert');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { createServer } = require('./server');
const { createPush } = require('./push');

const KEY = 'test-upload-key-123456';
const SITE = 'https://site.example';
const PHONE_A = 'phone-a-token-1234567890';
const PHONE_B = 'phone-b-token-1234567890';
const FIELDS = { name: 'Pat Doe', phone: '(219) 555-0100', email: '', address: '1 Main St', project: 'Deck', timing: 'Flexible', details: '12x16 deck' };
const SERVICES = { project_info: { project_id: 'demo', project_number: '42' }, client: [{ api_key: [{ current_key: 'public-key' }],
  client_info: { mobilesdk_app_id: '1:42:android:abc', android_client_info: { package_name: 'com.cjm.jobtracker' } } }] };

function start(t, options = {}) {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'estimates-'));
  const server = createServer({ uploadKey: KEY, dataDir, siteOrigins: [SITE], ...options }).listen(0);
  t.after(() => { server.close(); server.closeAllConnections(); fs.rmSync(dataDir, { recursive: true, force: true }); });
  const base = `http://127.0.0.1:${server.address().port}`;
  const form = (fields) => { const f = new FormData(); Object.entries(fields).forEach(([k, v]) => f.append(k, v)); return f; };
  return {
    base, dataDir,
    submit: (fields = FIELDS, headers = {}) => fetch(`${base}/api/estimates`, { method: 'POST', headers: { origin: SITE, ...headers }, body: form(fields) }),
    app: (method, url, body, key = KEY) => fetch(base + url, { method, headers: { 'x-upload-key': key }, body: body && JSON.stringify(body) })
  };
}

test('the form saves a request that only the app can read and remove', async (t) => {
  const { submit, app } = start(t);
  const sent = await submit();
  assert.equal(sent.status, 200);
  assert.equal(sent.headers.get('access-control-allow-origin'), SITE);

  assert.equal((await app('GET', '/api/estimates', undefined, 'wrong')).status, 401);
  const { estimates } = await (await app('GET', '/api/estimates')).json();
  assert.equal(estimates.length, 1);
  const { id, receivedAt, ...fields } = estimates[0];
  assert.deepEqual(fields, FIELDS);
  assert.ok(receivedAt > 0);

  assert.equal((await app('DELETE', `/api/estimates/${id}`, undefined, 'wrong')).status, 401);
  assert.equal((await app('DELETE', '/api/estimates/..%2F..%2Fdevices')).status, 404);
  assert.equal((await app('DELETE', `/api/estimates/${id}`)).status, 200);
  assert.deepEqual((await (await app('GET', '/api/estimates')).json()).estimates, []);
});

test('bad, foreign and repeated submissions are refused', async (t) => {
  const { submit, app, base } = start(t);
  assert.equal((await submit({ ...FIELDS, name: ' ' })).status, 400);
  assert.equal((await submit({ ...FIELDS, phone: '555' })).status, 400);
  assert.equal((await submit({ ...FIELDS, details: 'x'.repeat(5001) })).status, 400);
  assert.equal((await submit({ ...FIELDS, details: 'x'.repeat(70000) })).status, 413);
  assert.equal((await submit(FIELDS, { origin: 'https://other.example' })).status, 403);
  assert.equal((await fetch(`${base}/api/estimates`, { method: 'POST', headers: { origin: SITE }, body: 'junk' })).status, 400);
  for (let i = 0; i < 10; i++) assert.equal((await submit()).status, 200);
  const blocked = await submit();
  assert.equal(blocked.status, 429);
  assert.equal(blocked.headers.get('access-control-allow-origin'), SITE);
  assert.equal((await (await app('GET', '/api/estimates')).json()).estimates.length, 10);
});

test('the spam check must pass when it is turned on', async (t) => {
  const fetchImpl = async (url, init) => ({ json: async () => ({ success: init.body.get('secret') === 's' && init.body.get('response') === 'good' }) });
  const { submit } = start(t, { turnstileSecret: 's', fetchImpl });
  assert.equal((await submit()).status, 403);
  assert.equal((await submit({ ...FIELDS, 'cf-turnstile-response': 'bad' })).status, 403);
  assert.equal((await submit({ ...FIELDS, 'cf-turnstile-response': 'good' })).status, 200);
});

test('phones are notified without customer details, and removed apps are forgotten', async (t) => {
  const { privateKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048, privateKeyEncoding: { type: 'pkcs8', format: 'pem' }, publicKeyEncoding: { type: 'spki', format: 'pem' } });
  const sent = [];
  const fetchImpl = async (url, init) => {
    if (url.includes('oauth2')) return { ok: true, json: async () => ({ access_token: 'access', expires_in: 3600 }) };
    const { message } = JSON.parse(init.body);
    sent.push({ url, auth: init.headers.authorization, message });
    return message.token === PHONE_B ? { ok: false, status: 404, text: async () => '{"errorCode":"UNREGISTERED"}' } : { ok: true };
  };
  const push = createPush({ account: { project_id: 'demo', client_email: 'x@demo', private_key: privateKey }, services: SERVICES, fetchImpl });
  const { submit, app, dataDir } = start(t, { push });

  assert.equal((await app('POST', '/api/devices', { token: PHONE_A }, 'wrong')).status, 401);
  assert.equal((await app('POST', '/api/devices', { token: 'x' })).status, 400);
  for (const token of [PHONE_A, PHONE_A, PHONE_B]) assert.equal((await app('POST', '/api/devices', { token })).status, 200);
  assert.deepEqual(await (await app('GET', '/api/push-config?app=com.cjm.jobtracker')).json(),
    { projectId: 'demo', senderId: '42', appId: '1:42:android:abc', apiKey: 'public-key' });
  assert.equal((await app('GET', '/api/push-config?app=other')).status, 404);

  assert.equal((await submit()).status, 200);
  const deadline = Date.now() + 3000;
  const saved = () => JSON.parse(fs.readFileSync(path.join(dataDir, 'devices.json'), 'utf8'));
  while (saved().length > 1 && Date.now() < deadline) await new Promise((r) => setTimeout(r, 10));
  assert.deepEqual(saved(), [PHONE_A]);
  assert.equal(sent.length, 2);
  assert.equal(sent[0].auth, 'Bearer access');
  assert.deepEqual(Object.keys(sent[0].message.data).sort(), ['id', 'project', 'type']);
  assert.equal(sent[0].message.data.project, 'Deck');
  assert.doesNotMatch(JSON.stringify(sent), /Pat Doe|555|Main St/);
});

test('a failing push never loses the request', async (t) => {
  const push = { send: async () => { throw new Error('offline'); }, config: () => null };
  const { submit, app } = start(t, { push });
  await app('POST', '/api/devices', { token: PHONE_A });
  assert.equal((await submit()).status, 200);
  assert.equal((await (await app('GET', '/api/estimates')).json()).estimates.length, 1);
});

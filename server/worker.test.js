import test from 'node:test';
import assert from 'node:assert';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createServer } from './local.js';

const KEY = 'test-upload-key-123456';
const TOKEN = 'abcdefghijklmnopqrstuv';
const SITE = 'https://site.example';
const PHONE_A = 'phone-a-token-1234567890';
const PHONE_B = 'phone-b-token-1234567890';
const JPEG = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3]);
const FIELDS = { name: 'Pat Doe', phone: '(219) 555-0100', email: '', address: '1 Main St', project: 'Deck', timing: 'Flexible', details: '12x16 deck' };
const SERVICES = { project_info: { project_id: 'demo', project_number: '42' }, client: [{ api_key: [{ current_key: 'public-key' }],
  client_info: { mobilesdk_app_id: '1:42:android:abc', android_client_info: { package_name: 'com.cjm.jobtracker' } } }] };

const realFetch = globalThis.fetch;

function start(t, settings = {}, outside) {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'jobtracker-'));
  const server = createServer({ UPLOAD_KEY: KEY, SITE_ORIGIN: `https://other-allowed.example, ${SITE}`, dataDir, ...settings }).listen(0);
  const base = `http://127.0.0.1:${server.address().port}`;
  // Calls to Google and Cloudflare go to the stand-in; calls to the test server are real.
  globalThis.fetch = (url, init) => (String(url).startsWith(base) ? realFetch(url, init) : outside(String(url), init));
  t.after(async () => {
    globalThis.fetch = realFetch;
    server.closeAllConnections();
    await new Promise((done) => server.close(done));
    fs.rmSync(dataDir, { recursive: true, force: true });
  });
  const form = (fields) => { const f = new FormData(); Object.entries(fields).forEach(([k, v]) => f.append(k, v)); return f; };
  return {
    base, photos: () => fs.readdirSync(path.join(dataDir, 'photos')).length,
    submit: (fields = FIELDS, headers = {}) => fetch(`${base}/api/estimates`, { method: 'POST', headers: { origin: SITE, ...headers }, body: form(fields) }),
    app: (method, url, body, key = KEY) => fetch(base + url, { method, headers: { 'x-upload-key': key },
      body: body === undefined || Buffer.isBuffer(body) ? body : JSON.stringify(body) })
  };
}

test('daily logs: upload, replace the same day, and the public page', async (t) => {
  const { app, base, photos } = start(t);
  const post = (log, jobTitle = 'Kitchen', key = KEY) => app('POST', `/api/jobs/${TOKEN}/logs`, { jobTitle, log }, key);
  const photo = (name, bytes = JPEG, key = KEY) => app('PUT', `/api/jobs/${TOKEN}/photos/${name}`, bytes, key);

  assert.equal((await fetch(`${base}/j/${TOKEN}`)).status, 404);
  assert.equal((await post({ date: '2026-12-12', percent: 10, notes: 'x', photos: [] }, 'Kitchen', 'wrong')).status, 401);
  assert.equal((await post({ date: '2026-12-12', percent: 101, notes: '', photos: [] })).status, 400);
  assert.equal((await post({ date: '2026-12-12', percent: 5, notes: '', photos: ['../x.jpg'] })).status, 400);
  assert.equal((await photo('2026-12-12-0-aaaaaaaa.jpg', JPEG, 'wrong')).status, 401);
  assert.equal((await photo('2026-12-12-0-aaaaaaaa.jpg', Buffer.from('hello'))).status, 400);
  assert.equal((await photo('data.sqlite')).status, 400);

  for (const name of ['2026-12-12-0-aaaaaaaa.jpg', '2026-12-13-0-bbbbbbbb.jpg', '2026-12-13-1-cccccccc.jpg']) assert.equal((await photo(name)).status, 200);
  assert.equal((await post({ date: '2026-12-12', percent: 20, notes: 'Demo <done>', photos: ['2026-12-12-0-aaaaaaaa.jpg'] })).status, 200);
  assert.equal((await post({ date: '2026-12-13', percent: 30, notes: 'old', photos: ['2026-12-13-0-bbbbbbbb.jpg', '2026-12-13-1-cccccccc.jpg'] })).status, 200);
  assert.equal((await post({ date: '2026-12-13', percent: 45, notes: 'Cabinets in', photos: ['2026-12-13-0-bbbbbbbb.jpg'] }, 'Kitchen remodel')).status, 200);
  assert.equal(photos(), 2, 'photos dropped from a replaced log are removed, kept ones stay');

  const html = await (await fetch(`${base}/j/${TOKEN}`)).text();
  assert.match(html, /Kitchen remodel/);
  assert.match(html, /Latest update · Sunday, December 13, 2026/);
  assert.match(html, /Cabinets in/);
  assert.match(html, /Job history/);
  assert.match(html, /Demo &lt;done&gt;/);
  assert.doesNotMatch(html, /old/);
  const image = await fetch(`${base}/j/${TOKEN}/p/2026-12-13-0-bbbbbbbb.jpg`);
  assert.equal(image.headers.get('content-type'), 'image/jpeg');
  assert.deepEqual(Buffer.from(await image.arrayBuffer()), JPEG);
  assert.equal((await fetch(`${base}/j/${TOKEN}/p/..%2Fdata.sqlite`)).status, 404);
});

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
  assert.equal((await app('DELETE', '/api/estimates/nope')).status, 404);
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
  const { submit } = start(t, { TURNSTILE_SECRET: 's' }, async (url, init) =>
    Response.json({ success: init.body.get('secret') === 's' && init.body.get('response') === 'good' }));
  assert.equal((await submit()).status, 403);
  assert.equal((await submit({ ...FIELDS, 'cf-turnstile-response': 'bad' })).status, 403);
  assert.equal((await submit({ ...FIELDS, 'cf-turnstile-response': 'good' })).status, 200);
});

test('phones are notified without customer details, and removed apps are forgotten', async (t) => {
  const { privateKey, publicKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048,
    privateKeyEncoding: { type: 'pkcs8', format: 'pem' }, publicKeyEncoding: { type: 'spki', format: 'pem' } });
  const sent = [];
  let signedIn = 0;
  const { submit, app } = start(t, {
    FIREBASE_SERVICE_ACCOUNT: JSON.stringify({ project_id: 'demo', client_email: 'x@demo', private_key: privateKey }), GOOGLE_SERVICES: JSON.stringify(SERVICES)
  }, async (url, init) => {
    if (url.includes('oauth2')) {
      const [head, claims, signature] = init.body.get('assertion').split('.');
      assert.ok(crypto.verify('RSA-SHA256', Buffer.from(`${head}.${claims}`), publicKey, Buffer.from(signature, 'base64url')));
      signedIn++;
      return Response.json({ access_token: 'access', expires_in: 3600 });
    }
    const { message } = JSON.parse(init.body);
    sent.push({ url, auth: init.headers.authorization, message });
    return message.token === PHONE_B ? new Response('{"errorCode":"UNREGISTERED"}', { status: 404 }) : Response.json({});
  });
  const waitFor = async (count) => {
    for (let i = 0; i < 300 && sent.length < count; i++) await new Promise((r) => setTimeout(r, 10));
    await new Promise((r) => setTimeout(r, 30));
    assert.equal(sent.length, count);
  };

  assert.equal((await app('POST', '/api/devices', { token: PHONE_A }, 'wrong')).status, 401);
  assert.equal((await app('POST', '/api/devices', { token: 'x' })).status, 400);
  for (const token of [PHONE_A, PHONE_A, PHONE_B]) assert.equal((await app('POST', '/api/devices', { token })).status, 200);
  assert.deepEqual(await (await app('GET', '/api/push-config?app=com.cjm.jobtracker')).json(),
    { projectId: 'demo', senderId: '42', appId: '1:42:android:abc', apiKey: 'public-key' });
  assert.equal((await app('GET', '/api/push-config?app=other')).status, 404);

  assert.equal((await submit()).status, 200);
  await waitFor(2);
  assert.equal(sent[0].auth, 'Bearer access');
  assert.deepEqual(Object.keys(sent[0].message.data).sort(), ['id', 'project', 'type']);
  assert.equal(sent[0].message.data.project, 'Deck');
  assert.doesNotMatch(JSON.stringify(sent), /Pat Doe|555|Main St/);

  assert.equal((await submit()).status, 200);
  await waitFor(3);
  assert.equal(sent[2].message.token, PHONE_A);
  assert.equal(signedIn, 1, 'the Google sign-in is reused');
});

test('a failing push never loses the request', async (t) => {
  const { submit, app } = start(t, { FIREBASE_SERVICE_ACCOUNT: '{"private_key":"bad"}', GOOGLE_SERVICES: JSON.stringify(SERVICES) });
  await app('POST', '/api/devices', { token: PHONE_A });
  assert.equal((await submit()).status, 200);
  assert.equal((await (await app('GET', '/api/estimates')).json()).estimates.length, 1);
});

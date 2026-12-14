'use strict';
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { createServer } = require('./server');

const KEY = 'test-upload-key-123456';
const TOKEN = 'abcdefghijklmnopqrstuv';
const JPEG = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3]).toString('base64');

test('upload, replace same day, and public page', async (t) => {
  const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'progress-'));
  const server = createServer({ uploadKey: KEY, dataDir }).listen(0);
  t.after(() => { server.close(); fs.rmSync(dataDir, { recursive: true, force: true }); });
  const base = `http://127.0.0.1:${server.address().port}`;
  const post = (body, key = KEY) => fetch(`${base}/api/jobs/${TOKEN}/logs`, {
    method: 'POST', headers: { 'x-upload-key': key, 'content-type': 'application/json' }, body: JSON.stringify(body) });

  assert.equal((await fetch(`${base}/j/${TOKEN}`)).status, 404);
  assert.equal((await post({ jobTitle: 'Kitchen', log: { date: '2026-12-12', percent: 10, notes: 'x', photos: [] } }, 'wrong')).status, 401);
  assert.equal((await post({ jobTitle: 'Kitchen', log: { date: '2026-12-12', percent: 101, notes: '', photos: [] } })).status, 400);
  assert.equal((await post({ jobTitle: 'Kitchen', log: { date: '2026-12-12', percent: 5, notes: '', photos: ['aGVsbG8='] } })).status, 400);

  assert.equal((await post({ jobTitle: 'Kitchen', log: { date: '2026-12-12', percent: 20, notes: 'Demo <done>', photos: [JPEG] } })).status, 200);
  assert.equal((await post({ jobTitle: 'Kitchen', log: { date: '2026-12-13', percent: 30, notes: 'old', photos: [JPEG] } })).status, 200);
  assert.equal((await post({ jobTitle: 'Kitchen remodel', log: { date: '2026-12-13', percent: 45, notes: 'Cabinets in', photos: [JPEG, JPEG] } })).status, 200);

  const job = JSON.parse(fs.readFileSync(path.join(dataDir, 'jobs', TOKEN, 'job.json'), 'utf8'));
  assert.deepEqual(job.logs.map((l) => [l.date, l.percent]), [['2026-12-13', 45], ['2026-12-12', 20]]);
  assert.equal(fs.readdirSync(path.join(dataDir, 'jobs', TOKEN)).filter((f) => f.endsWith('.jpg')).length, 3, 'replaced photos are removed');

  const html = await (await fetch(`${base}/j/${TOKEN}`)).text();
  assert.match(html, /Kitchen remodel/);
  assert.match(html, /Latest update · Sunday, December 13, 2026/);
  assert.match(html, /Cabinets in/);
  assert.match(html, /Job history/);
  assert.match(html, /Demo &lt;done&gt;/);
  assert.doesNotMatch(html, /old/);

  const photo = await fetch(`${base}/j/${TOKEN}/p/${job.logs[0].photos[0]}`);
  assert.equal(photo.headers.get('content-type'), 'image/jpeg');
  assert.equal((await fetch(`${base}/j/${TOKEN}/p/..%2Fjob.json`)).status, 404);
});

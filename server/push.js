// Sends Firebase Cloud Messaging pushes with a service account. No dependencies.
'use strict';
const crypto = require('node:crypto');

const b64 = (value) => Buffer.from(value).toString('base64url');

/** [account] is the service account key (secret). [services] is google-services.json (not secret; the app gets its part). */
function createPush({ account, services, fetchImpl = fetch, now = Date.now }) {
  let access = null;

  async function accessToken() {
    if (access && access.expires > now() + 60_000) return access.token;
    const iat = Math.floor(now() / 1000);
    const unsigned = `${b64(JSON.stringify({ alg: 'RS256', typ: 'JWT' }))}.${b64(JSON.stringify({
      iss: account.client_email, scope: 'https://www.googleapis.com/auth/firebase.messaging',
      aud: 'https://oauth2.googleapis.com/token', iat, exp: iat + 3600 }))}`;
    const signature = crypto.sign('RSA-SHA256', Buffer.from(unsigned), account.private_key).toString('base64url');
    const res = await fetchImpl('https://oauth2.googleapis.com/token', { method: 'POST', signal: AbortSignal.timeout(10_000),
      body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion: `${unsigned}.${signature}` }) });
    if (!res.ok) throw new Error(`Google sign-in returned ${res.status}`);
    const body = await res.json();
    access = { token: body.access_token, expires: now() + body.expires_in * 1000 };
    return access.token;
  }

  return {
    /** Returns 'sent', or 'gone' when that phone no longer has the app. */
    async send(token, data) {
      const res = await fetchImpl(`https://fcm.googleapis.com/v1/projects/${account.project_id}/messages:send`, {
        method: 'POST', signal: AbortSignal.timeout(10_000),
        headers: { authorization: `Bearer ${await accessToken()}`, 'content-type': 'application/json' },
        body: JSON.stringify({ message: { token, data, android: { priority: 'HIGH' } } }) });
      if (res.ok) return 'sent';
      const text = await res.text();
      if (res.status === 404 && text.includes('UNREGISTERED')) return 'gone';
      throw new Error(`Firebase returned ${res.status}`);
    },

    config(packageName) {
      const client = services.client.find((c) => c.client_info.android_client_info.package_name === packageName);
      return client ? { projectId: services.project_info.project_id, senderId: services.project_info.project_number,
        appId: client.client_info.mobilesdk_app_id, apiKey: client.api_key[0].current_key } : null;
    }
  };
}

module.exports = { createPush };

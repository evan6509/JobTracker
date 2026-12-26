# CJM Job Tracker

CJM Job Tracker is an Android app for organizing jobs, from planning through completion. It is a fork of [JobTracker](https://github.com/evan6509/JobTracker) with the same screens and features, plus daily progress logs and a client share link.

## What it does

- Plan upcoming work, prioritize jobs, and track progress through completion.
- Keep client details, materials with optional prices, worker assignments, and photos together for each job.
- Save unfinished job entries as drafts and review completed work in History.
- Export job PDFs with your choice of details and prices, and add job dates to your calendar.
- Share jobs by QR code or sync them directly between phones.
- Post a daily progress update for each job (notes, photos, percent complete) and send clients one permanent link to follow along.

## Install

Build the APK (below) and install it on an Android 7.0 or newer device. It uses the app ID `com.cjm.jobtracker`, so it installs alongside the original JobTracker. The original's in-app update checker is turned off, because it would install the original author's releases.

To build a development copy, run:

```sh
./gradlew :app:assembleLocalDebug
```

Install `app/build/outputs/apk/local/debug/app-local-debug.apk`. This **CJM Job Tracker Local** app has separate storage and can be installed alongside the published app. It does not receive published updates.

## Share and sync

**QR sharing** creates a one-time text copy of a job. It includes job and client details, materials, and worker assignments. Photos are excluded, and material prices are off unless you choose to include them. Anyone who scans the code can read its contents; codes do not expire. Later edits do not sync to the imported copy.

**Sync phones** lets each phone choose which jobs and drafts to send, and which details to include for each one. Material prices are excluded unless you select them for that job or draft. On both phones, open **Sync phones**, choose what to share, allow nearby access, and compare the six-digit codes before confirming. Keep both phones on the sync screen until they show **Sync complete**. Transfers are encrypted and checked for tampering after you confirm matching codes. Both phones must use a version that supports encrypted sync; older versions use a different sync format. No internet connection or account is needed.

Deleted jobs and drafts stay in the Recycle bin until restored or deleted forever. Their photos, materials, and prices are kept for restoration, and bin contents are not synced. Restoring an active job returns it to Planning. The optional **Skip confirmation for long swipes** setting moves a job or draft straight to the bin when swiped more than 70% to the left; shorter swipes still ask first.

## Daily progress and client links

On a job, tap **Post today's update** to write notes, set percent complete, and add up to 10 photos. Posting again the same day replaces that day's update. Updates are saved on the phone first, then sent to your progress server; if sending fails, tap **Retry upload** on the job.

**Share job → Client link** sends a permanent link for that job. Clients open it in any browser with no login and see the latest update at the top, then every earlier day. Anyone with the link can view it, so send it only to the client. The link never changes. Progress logs are not included in phone sync, QR codes, or PDFs.

### Progress server

The server is `server/server.js` and the files beside it, with no dependencies (Node 18.2 or newer). It stores updates and photos under `server/data/`.

```sh
UPLOAD_KEY="$(openssl rand -hex 24)" PORT=8080 node server/server.js
```

For local testing, run `server/start-local.sh`: it serves plain http on port 8080 and prints the address and upload key to enter in the app. Only the **Local** build can use an `http://` address.

For real clients, host it behind HTTPS (for example Caddy, or Fly.io with a volume mounted at `DATA_DIR`); the published build only sends to `https://` addresses. In the app, open **Settings → Client updates** and enter the server address and the same upload key. Back up the data folder: it is the only copy of what clients see. Run the server tests with `node --test server/server.test.js server/estimates.test.js`.

### Host it on Fly.io

`server/fly.toml` and `server/Dockerfile` are ready to use. With a Fly.io account and its command line tool, run these from `server/`:

```sh
fly apps create cjm-job-tracker
fly secrets set UPLOAD_KEY=<a long random key>
fly deploy --ha=false
```

If the app name is taken, choose another and change it in `fly.toml`. Data is on one 3 GB disk with daily snapshots kept for 14 days, so keep a single machine.

## Estimate requests from your website

When a customer sends the website's free-estimate form, the progress server saves it and notifies each phone that turned notifications on. In the app, open **Estimate requests** to call the customer, start a draft job with their answers, or delete the request. The notification only names the type of project; customer details stay on the server until the app opens them.

The app uses the server address and upload key from **Settings → Client updates**. Anyone with that key can read the requests. Add these when starting the server:

| Setting | What it is |
| --- | --- |
| `SITE_ORIGIN` | The website's address, such as `https://example.com`. Separate several with commas. The form is refused from anywhere else. |
| `TURNSTILE_SECRET` | Secret key for the Cloudflare Turnstile spam check on the form. Without it there is no spam check. |
| `CLIENT_IP_HEADER` | The header your host puts the visitor's address in, such as `fly-client-ip`. Needed behind a proxy; otherwise all visitors share one limit of 10 requests an hour. |
| `FIREBASE_SERVICE_ACCOUNT` | Firebase service account key: a file path, or the JSON itself. Keep it secret. |
| `GOOGLE_SERVICES` | `google-services.json` (a file path, or the JSON itself) from the same Firebase project, with an Android app added for each app ID you use (`com.cjm.jobtracker`, `com.cjm.jobtracker.local`). |

Without the two Firebase settings, requests are still saved and listed, but no notifications are sent. The website form should send its answers to `https://<your server>/api/estimates`.

## Job site addresses

Start typing in **Street address** to see matching streets and addresses, then tap a suggestion to fill the field. Add a city for better matches. Manual address entry always remains available.

Suggestions are limited to your current country, using the mobile network’s country or the phone’s region setting when that is unavailable. If you allow approximate location while entering an address, nearby matches are shown first; the app still searches the whole country. You can scroll the suggestion list. Numbered addresses are checked with the phone’s address service first, with [Photon](https://github.com/komoot/photon) and OpenStreetMap data as a fallback. Matching house numbers appear before street-only results. If only a street is found, the suggestion keeps the number you typed and says that the house number is not confirmed. Add a city and state to distinguish streets with the same name.

Common street abbreviations, directions, and US highway names are recognized. If a numbered lookup finds nothing, the app tries the street separately and keeps your entered number with an unconfirmed label.

Address lookup requires internet. Search text is sent to the phone’s address service and/or Photon; when location is allowed, Photon also receives approximate coordinates to prioritize nearby results. Suggestions wait briefly until typing pauses, and repeated searches are cached. Coverage varies, and the public service may be unavailable or limit requests. No Google Maps key or billing account is required. Saved jobs and phone-to-phone sync still work offline.

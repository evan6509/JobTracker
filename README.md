# JobTracker

JobTracker is an offline Android app for organizing jobs, from planning through completion.

## What it does

- Plan upcoming work, prioritize jobs, and track progress through completion.
- Keep client details, materials with optional prices, contractor assignments, and photos together for each job.
- Save unfinished job entries as drafts and review completed work in History.
- Export job PDFs with your choice of details and prices, and add job dates to your calendar.
- Share jobs by QR code or sync them directly between phones.

## Install

Download the latest APK from [GitHub Releases](https://github.com/evan6509/JobTracker/releases) and install it on an Android 7.0 or newer device. The published app checks silently for updates when opened; failed checks wait until the next opening. You can also use **Home menu → Check for updates**. Checking and downloading updates requires internet access; your jobs remain available offline.

To build a development copy, run:

```sh
./gradlew :app:assembleLocalDebug
```

Install `app/build/outputs/apk/local/debug/app-local-debug.apk`. This **Job Tracker Local** app has separate storage and can be installed alongside the published app. It does not receive published updates.

## Share and sync

**QR sharing** creates a one-time text copy of a job. It includes job and client details, materials, and contractor assignments. Photos are excluded, and material prices are off unless you choose to include them. Anyone who scans the code can read its contents; codes do not expire. Later edits do not sync to the imported copy.

**Sync phones** lets each phone choose which jobs and drafts to send, and which details to include for each one. Material prices are excluded unless you select them for that job or draft. On both phones, open **Sync phones**, choose what to share, allow nearby access, and compare the six-digit codes before confirming. Keep both phones on the sync screen until they show **Sync complete**. Transfers are encrypted and checked for tampering after you confirm matching codes. Both phones must use a version that supports encrypted sync; older versions use a different sync format. No internet connection or account is needed.

Deleted jobs and drafts stay in the Recycle bin until restored or deleted forever. Their photos, materials, and prices are kept for restoration, and bin contents are not synced. Restoring an active job returns it to Planning. The optional **Skip confirmation for long swipes** setting moves a job or draft straight to the bin when swiped more than 70% to the left; shorter swipes still ask first.

## Company phones

**Company phones** keeps shared jobs in step between phones through your own server. A boss phone chooses which jobs and details each phone sees, and whether it can edit. Set one up with the server address and password from Settings, then use **Add a phone** to show a code that the next phone scans or types in. Phones refresh about once a minute while the app is open. Edits made offline are sent later, and if two people change the same detail, the app asks which version to keep. Jobs stay **Only on this phone** until you share them, and the phone's jobs, drafts, and photos are copied before it is first linked. Videos are not shared.

To try it with made-up jobs, run `./gradlew :app:assembleTrialDebug`. **Job Tracker Trial** installs beside the other apps with its own storage. The company tests run against a local copy of the server, and are skipped unless `COMPANY_SERVER` is its folder and `COMPANY_NODE` is Node 22 or newer.

## Estimate requests from a website

This is optional and stays hidden until it is set up. When a customer sends the free-estimate form on your website, your server saves it. In the app, open **Estimate requests** to call the customer, start a draft job with their answers, or delete the request.

Enter the server's `https://` address and password in **Settings → Website requests**. Anyone with that password can read and delete the requests. Tap **Turn on** to get notifications: the app checks the server about every 15 minutes, and Android can make that longer while the phone is idle. A notification names only the type of project.

The app sends the password in an `X-Upload-Key` header with `GET /api/estimates`, which lists the requests, and `DELETE /api/estimates/<id>`, which deletes one.

## Client updates

With the same server set up in **Settings → Website**, each job has a **Client updates** card. **New update** sends the percent done, notes, and up to 25 photos and videos, new or already saved in the job. Every update stays on the client's page, even several from one day; **Edit** corrects one and **Delete** removes it. Updates are saved on the phone first, and **Retry upload** sends any that failed.

**Send client link** shares a private web page for that job. Clients need no login, so anyone with the link can open it. The page shows the job's name and the updates you post, and never prices, materials, or other job details. **Turn off client link** closes the page, and sending the link again reopens it. Deleting a job from the Recycle bin closes its page too.

Updates stay on the phone that posted them and are not part of phone sync, QR codes, or PDFs.

## Tools

Open **Tools** on the home screen to keep track of what's where. Each tool has a name, a description, and a picture, which is picked from the name until you choose one yourself. You can also take a photo of the tool or choose one from the phone. Places start as a house, a storage unit, and a truck; tap **Edit places** to rename them or add more. Jobs that aren't completed are always in the list as places.

Tap **Move** next to a tool and then the place it's going. To move several, hold one, tap the others, and tap **Move**. **Undo** puts them back. A job's page lists the tools there, and **Bring tools here** sends more. Opening a tool shows its last 20 stops. Tools at a completed or deleted job stay on the Tools screen until you move them.

Tools stay on this phone and are not part of phone sync, QR codes, or PDFs. The pictures are drawn by `scripts/tool_art.py`, which also writes SVG copies to `artwork/tools`.

## Job videos

In a job's **Photos and videos** step, record a video or choose some from the phone, then tap one to play it. The app keeps a copy shrunk to 720p with its location removed. Videos stay on this phone and are not part of phone sync, QR codes, or PDFs. A client sees one only when you add it to an update.

## Job site addresses

Start typing in **Street address** to see matching streets and addresses, then tap a suggestion to fill the field. Add a city for better matches. Manual address entry always remains available.

Suggestions are limited to your current country, using the mobile network’s country or the phone’s region setting when that is unavailable. If you allow approximate location while entering an address, nearby matches are shown first; the app still searches the whole country. You can scroll the suggestion list. Numbered addresses are checked with the phone’s address service first, with [Photon](https://github.com/komoot/photon) and OpenStreetMap data as a fallback. Matching house numbers appear before street-only results. If only a street is found, the suggestion keeps the number you typed and says that the house number is not confirmed. Add a city and state to distinguish streets with the same name.

Common street abbreviations, directions, and US highway names are recognized. If a numbered lookup finds nothing, the app tries the street separately and keeps your entered number with an unconfirmed label.

Address lookup requires internet. Search text is sent to the phone’s address service and/or Photon; when location is allowed, Photon also receives approximate coordinates to prioritize nearby results. Suggestions wait briefly until typing pauses, and repeated searches are cached. Coverage varies, and the public service may be unavailable or limit requests. No Google Maps key or billing account is required. Saved jobs and phone-to-phone sync still work offline.

## Look and color themes

Settings has Automatic, Light, Dark, and five color themes. Colors live in `ui/theme/Look.kt`; `LookTest` fails if any text becomes hard to read. Use `GlassCard`, `MainButton`, and `GlassButton` from `Glass.kt` instead of the Material versions.

# Drive-test uploads → team Google Drive

Testers' phones upload each drive test straight into the owner's Drive:

| File | Folder |
|---|---|
| `<name>.csv` (sensors, GPS, app output) | DATA_CSV — `1D6sWtYYlxct3V1wmz4xdlp2LnRwqhoXq` |
| `<name>.mp4` (screen recording, proof) | videos — `1kTS4ETNgo2hid7VQ-r7QOmXSAgWsFfo3` |

Nobody signs in on the phone and nobody gets access to the account: this
Apps Script runs *as the owner* and only hands out one-file upload links
into those two folders. It cannot list, read or delete anything.

## One-time setup (Drive owner, ~5 min)

1. Signed in as the folder owner, open <https://script.google.com> → **New project**.
2. Replace `Code.gs` with this folder's `Code.gs`.
3. Project Settings (gear) → tick **Show "appsscript.json"** → back in the
   editor, replace `appsscript.json` with this folder's copy.
4. Project Settings → **Script properties** → Add: `UPLOAD_TOKEN` = the
   value of `DRIVE_UPLOAD_TOKEN` in `dhruva-kotlin/local.properties`.
5. Editor: choose `checkSetup` → **Run** → allow the permissions (your own
   script; "unverified app" → Advanced → Go to project). The log should show
   both folder names and `token set: true`.
6. **Deploy → New deployment** → type **Web app** → Execute as **Me**,
   Who has access **Anyone** → Deploy → copy the **Web app URL**
   (`https://script.google.com/macros/s/…/exec`).
7. Put it in `dhruva-kotlin/local.properties` as `DRIVE_UPLOAD_URL=…` and
   rebuild the app. Opening the URL in a browser shows `{"ok":true,…}`.

`local.properties` is gitignored: the URL + token never go to GitHub.
Share the built APK (or those two lines, privately) with testers.

After editing `Code.gs` later: Deploy → Manage deployments → edit →
Version **New version** (keeps the same URL).

## Revoking

Change `UPLOAD_TOKEN` (and rebuild the app), or archive the deployment.

## On the phone

⏺ Rec → name the test → keep "Also record the screen" ticked → allow
"Share entire screen" → drive → ■ Stop. The CSV and MP4 upload in the
background (resumable; waits for a connection) and a notification says
when each is in Drive. Local copies stay in
`Android/data/com.dhruvaapp.kt/files/drives/`.

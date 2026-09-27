/**
 * DHRUVA drive-recording upload endpoint (Google Apps Script web app).
 *
 * Runs as the Drive owner, so testers' phones can put files into the team
 * folders without anyone else getting access to the account. The app POSTs
 * {token, kind, name, size}; this creates a Drive *resumable upload session*
 * in the right folder and returns its URL. The phone then PUTs the file bytes
 * straight to Google (any size, resumable) - they never pass through here.
 *
 * Callers can only add files to these two folders; they cannot list, read or
 * delete anything. Setup: see README.md next to this file.
 */

const FOLDERS = {
  csv: '1D6sWtYYlxct3V1wmz4xdlp2LnRwqhoXq',   // DATA_CSV: sensor/GPS logs
  video: '1kTS4ETNgo2hid7VQ-r7QOmXSAgWsFfo3', // screen recordings (proof)
};
const MIME = { csv: 'text/csv', video: 'video/mp4' };
const MAX_BYTES = 2 * 1024 * 1024 * 1024; // 2 GB

function doPost(e) {
  let req;
  try {
    req = JSON.parse(e.postData.contents);
  } catch (err) {
    return json_({ error: 'bad json' });
  }
  const token = PropertiesService.getScriptProperties().getProperty('UPLOAD_TOKEN');
  if (!token || req.token !== token) return json_({ error: 'unauthorized' });

  const folder = FOLDERS[req.kind];
  if (!folder) return json_({ error: 'bad kind' });
  const size = Number(req.size);
  if (!(size > 0 && size <= MAX_BYTES)) return json_({ error: 'bad size' });
  const name = String(req.name || 'upload').replace(/[^\w .\-]/g, '_').slice(0, 150);
  const mime = MIME[req.kind];

  // Already uploaded (same name and size)? A phone that retried after a
  // finished upload used to create "name (1)", "name (2)" copies.
  const existing = DriveApp.getFolderById(folder).getFilesByName(name);
  while (existing.hasNext()) {
    const f = existing.next();
    if (!f.isTrashed() && f.getSize() === size) return json_({ exists: true, fileId: f.getId() });
  }

  const res = UrlFetchApp.fetch(
    'https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&supportsAllDrives=true',
    {
      method: 'post',
      contentType: 'application/json; charset=UTF-8',
      headers: {
        Authorization: 'Bearer ' + ScriptApp.getOAuthToken(),
        'X-Upload-Content-Type': mime,
        'X-Upload-Content-Length': String(size),
      },
      payload: JSON.stringify({
        name: name,
        parents: [folder],
        mimeType: mime,
        description: String(req.description || '').slice(0, 500),
      }),
      muteHttpExceptions: true,
    });
  if (res.getResponseCode() !== 200) {
    return json_({ error: 'drive ' + res.getResponseCode() + ': ' + res.getContentText().slice(0, 300) });
  }
  const headers = res.getHeaders();
  const uploadUrl = headers.Location || headers.location;
  if (!uploadUrl) return json_({ error: 'no upload url' });
  return json_({ uploadUrl: uploadUrl });
}

/** Opening the URL in a browser shows this: a quick "is it deployed" check. */
function doGet() {
  return json_({ ok: true, service: 'dhruva-drive-upload' });
}

/** Run once from the editor (select it, press Run) to grant Drive access
 * and check both folders are reachable. */
function checkSetup() {
  Object.keys(FOLDERS).forEach(function (k) {
    Logger.log(k + ' -> ' + DriveApp.getFolderById(FOLDERS[k]).getName());
  });
  Logger.log('token set: ' + !!PropertiesService.getScriptProperties().getProperty('UPLOAD_TOKEN'));
}

function json_(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}

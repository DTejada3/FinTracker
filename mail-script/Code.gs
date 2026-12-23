/**
 * Sends the Finance Tracker's emails from the account that owns this script (fintrackforsuccess@gmail.com).
 * The tracker's own script (apps-script/Code.gs, sendMail_) is the only caller. It proves itself with MAIL_KEY,
 * which is kept only in the Script Properties of the two projects. See "Email sender" in Claude.md.
 */
const SENDER_NAME = 'Finance Tracker';
const REPLY_TO = 'fintrackforsuccess@gmail.com';

/** Run this once in the editor. It approves sending email and makes the key. It never shows the key. */
function setup() {
  const props = PropertiesService.getScriptProperties();
  if (!props.getProperty('MAIL_KEY')) {
    props.setProperty('MAIL_KEY', (Utilities.getUuid() + Utilities.getUuid()).replace(/-/g, ''));
  }
  console.log('Ready. Emails left today: ' + MailApp.getRemainingDailyQuota() +
    '. Copy MAIL_KEY from Project Settings, Script Properties, to the tracker’s script.');
}

function doPost(e) {
  let res;
  try { res = send_(JSON.parse(e.postData.contents)); }
  catch (err) {
    console.error('Not sent: ' + (err && err.message || err));
    res = { ok: false, code: 'failed' };
  }
  return ContentService.createTextOutput(JSON.stringify(res)).setMimeType(ContentService.MimeType.JSON);
}

function send_(req) {
  const key = PropertiesService.getScriptProperties().getProperty('MAIL_KEY');
  if (!key || !req || typeof req.key !== 'string' || req.key !== key) return { ok: false, code: 'key' };
  const to = String(req.to || ''), subject = String(req.subject || '').replace(/[\r\n]+/g, ' ').slice(0, 200), body = String(req.body || '').slice(0, 20000);
  // One plain address only, so a request can never reach a list of people.
  if (!/^[^\s@,;<>"]+@[^\s@,;<>"]+\.[^\s@,;<>"]+$/.test(to) || !subject || !body) return { ok: false, code: 'bad' };
  if (MailApp.getRemainingDailyQuota() < 1) return { ok: false, code: 'limit' };
  MailApp.sendEmail({ to, subject, body, name: SENDER_NAME, replyTo: REPLY_TO });
  return { ok: true };
}

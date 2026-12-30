// Binge Pilot: the Google Apps Script web app the apps talk to (BuildConfig.REPORT_URL).
// Reports (POST): each is e-mailed to the script's owner as a .txt attachment. Only "send mail" permission, no Drive.
// Developer tools (GET ?tester=<a device's code>): answers true or false, whether that code is in the owner's list.
// Deploy: script.google.com › New project › paste › Deploy › New deployment › Web app,
// Execute as: Me, Who has access: Anyone. The /exec URL goes into bp.reportUrl (and the REPORT_URL secret).
// After editing: run doGet once here (Google asks if a permission is missing), then
// Deploy › Manage deployments › edit › Version: New version (same URL).
// The list is not in this file, which is public: Project Settings › Script properties, a row for each device.
// Property: its code (K7QF-2MXP). Value: whose it is, for the owner only. It counts at once, with no new version.
const MAX = 2000000; // chars kept per report

function doPost(e) {
  const text = ((e.postData && e.postData.contents) || '').slice(0, MAX);
  if (!text.startsWith('Binge Pilot report')) return ContentService.createTextOutput('ignored');
  const first = text.split('\n')[0];
  const when = Utilities.formatDate(new Date(), Session.getScriptTimeZone(), 'yyyy-MM-dd HH-mm-ss');
  const name = when + ' ' + first.replace('Binge Pilot report ', '') + '.txt';
  MailApp.sendEmail(Session.getEffectiveUser().getEmail(), 'Binge Pilot crash: ' + first, text.slice(0, 4000),
    { attachments: [Utilities.newBlob(text, 'text/plain', name)] });
  return ContentService.createTextOutput('ok');
}

function doGet(e) {
  const bare = (s) => String(s || '').toUpperCase().replace(/[^A-Z0-9]/g, '');
  const code = bare(e && e.parameter && e.parameter.tester);
  const listed = code !== '' && PropertiesService.getScriptProperties().getKeys().some((k) => bare(k) === code);
  return ContentService.createTextOutput(String(listed));
}

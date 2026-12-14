// Binge Pilot reports: the Google Apps Script web app the apps POST to (BuildConfig.REPORT_URL).
// Each report is e-mailed to the script's owner as a .txt attachment. Only "send mail" permission, no Drive.
// Deploy: script.google.com › New project › paste › Deploy › New deployment › Web app,
// Execute as: Me, Who has access: Anyone. The /exec URL goes into bp.reportUrl (and the REPORT_URL secret).
// After editing: Deploy › Manage deployments › edit › Version: New version (same URL).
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

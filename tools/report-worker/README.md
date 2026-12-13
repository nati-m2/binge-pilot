# Report service (`bp-report`): not deployed yet

**For later (2026-12-13):** today the PC app only *saves* the report to a file (Settings › Diagnostics › Save a report,
unlocked by pressing the version 7 times), and the user sends it by hand. The TV app has no report button. When
automatic sending is wanted, the app POSTs the same plain-text report to this Cloudflare Worker, which sends it to the
developer's Telegram as a file, with the summary as caption. Its address and key then go into the app (`BugReport`).

- **Secrets, set in Cloudflare only** (Workers › bp-report › Settings › Variables and Secrets): `TELEGRAM_TOKEN`
  (from @BotFather) and `CHAT_ID` (the developer's, from @userinfobot).
- **Guards:** the app's header key (`X-BP-Key`, not a secret), 1 MB at most, a report must start with
  "Binge Pilot report", and 5 reports a minute per address.
- **Deploy:** `npx wrangler deploy` in this folder (needs a Cloudflare API token with "Edit Cloudflare Workers").
  The address it prints goes into the app.
- What the report holds and what it leaves out: `core/.../BugReport.kt` (scrub) and `desktop/.../data/Reports.kt`.

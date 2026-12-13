// Binge Pilot bug reports: the app POSTs a plain-text report; this forwards it to the developer's Telegram.
// Secrets (set in Cloudflare, never in the repo): TELEGRAM_TOKEN, CHAT_ID. Binding: LIMIT (rate limit per IP).
const KEY = 'bp-report-1';           // the app will send it (not a secret): keeps random traffic out
const MAX_BYTES = 1_000_000;          // the app sends ~300 KB at most

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (req.method !== 'POST' || url.pathname !== '/report') return new Response('Not found', { status: 404 });
    if (req.headers.get('X-BP-Key') !== KEY) return new Response('Forbidden', { status: 403 });
    const ip = req.headers.get('CF-Connecting-IP') || 'unknown';
    if (env.LIMIT) {
      const { success } = await env.LIMIT.limit({ key: ip });
      if (!success) return new Response('Too many reports, try later', { status: 429 });
    }
    const len = Number(req.headers.get('Content-Length') || 0);
    if (len > MAX_BYTES) return new Response('Too large', { status: 413 });
    const text = await req.text();
    if (text.length > MAX_BYTES || !text.startsWith('Binge Pilot report ')) return new Response('Bad report', { status: 400 });

    const code = (req.headers.get('X-BP-Code') || '').replace(/[^A-Z0-9-]/g, '').slice(0, 12) || 'BP-????';
    // Caption: the summary lines and the user's words (Telegram allows 1024 characters)
    const head = text.split('\n== Log ==')[0].split('\n== Last crash ==')[0];
    const crashed = text.includes('\n== Last crash ==') ? '\n💥 With a crash' : '';
    const caption = (head.split('\n').filter(l => !l.startsWith('Settings:')).join('\n') + crashed).slice(0, 1000);

    const form = new FormData();
    form.append('chat_id', env.CHAT_ID);
    form.append('caption', caption);
    form.append('document', new Blob([text], { type: 'text/plain' }), `${code}.txt`);
    const r = await fetch(`https://api.telegram.org/bot${env.TELEGRAM_TOKEN}/sendDocument`, { method: 'POST', body: form });
    if (!r.ok) return new Response('Could not deliver', { status: 502 });
    return new Response(JSON.stringify({ code }), { headers: { 'Content-Type': 'application/json' } });
  },
};

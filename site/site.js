// Latest release from GitHub (public API, no token); the page works without it
(async () => {
  const has = s => document.querySelector(s);
  if (!has('[data-ver], [data-latest-line], [data-mob]')) return;
  try {
    const r = await fetch('https://api.github.com/repos/nati-m2/binge-pilot/releases?per_page=30');
    if (!r.ok) return;
    // App versions only (v<version>); opus-mt-* hold translation models
    const all = (await r.json()).filter(x => !x.draft && !x.prerelease && /^v\d/.test(x.tag_name));
    if (!all.length) return;
    const fmt = d => new Date(d).toLocaleDateString('en', { year: 'numeric', month: 'short', day: 'numeric' });
    const latest = all.find(r => /^v\d/.test(r.tag_name)) || all[0];
    const apk = latest.assets.find(a => a.name === 'binge-pilot.apk') || latest.assets.find(a => a.name.endsWith('.apk'));
    const v = latest.tag_name.replace(/^v/, '');
    if (has('[data-ver]')) has('[data-ver]').innerHTML = `Version ${v} · ${fmt(latest.published_at)} <span class="badge new">LATEST</span>`;
    if (has('[data-latest-line]')) has('[data-latest-line]').textContent = `Version ${v} · Free and open source · Android TV and phones, 11 and later · Windows 10 and 11`;
    if (apk && has('[data-apk]')) {
      const a = document.querySelector('[data-apk]');
      a.href = apk.browser_download_url;
      a.lastChild.textContent = `Download APK · ${(apk.size / 1048576).toFixed(0)} MB`;
    }
    // The phone app, from the newest release that has it
    const mobIn = all.find(x => x.assets.some(a => a.name === 'bingepilot-mobile.apk'));
    const mob = mobIn && mobIn.assets.find(a => a.name === 'bingepilot-mobile.apk');
    if (mob) {
      if (has('[data-ver-mob]')) has('[data-ver-mob]').innerHTML = `Version ${mobIn.tag_name.replace(/^v/, '')} · ${fmt(mobIn.published_at)} <span class="badge beta">BETA</span>`;
      document.querySelectorAll('[data-mob]').forEach(a => {
        a.href = mob.browser_download_url;
        a.lastChild.textContent = `Download ${a.closest('.plat') ? 'APK' : 'for Android phone'} · ${(mob.size / 1048576).toFixed(0)} MB`;
      });
    }
    // Windows: the newest release that has the setup (it joins the release a few minutes after the APK)
    const win = all.find(x => x.assets.some(a => /\.exe$/i.test(a.name)));
    const exe = win && win.assets.find(a => /\.exe$/i.test(a.name));
    if (exe && has('[data-exe]')) {
      document.querySelector('[data-ver-win]').innerHTML = `Version ${win.tag_name.replace(/^v/, '')} · ${fmt(win.published_at)} <span class="badge new">NEW</span>`;
      const a = document.querySelector('[data-exe]');
      a.href = exe.browser_download_url;
      a.lastChild.textContent = `Download setup · ${(exe.size / 1048576).toFixed(0)} MB`;
    }
    const list = has('[data-history]');
    if (!list) return;
    const esc = s => s.replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
    const headline = b => ((b || '').split('\n').find(l => /^##\s/.test(l)) || '').replace(/^##\s*/, '');
    list.insertAdjacentHTML('afterbegin', all.slice(0, 5).map(x =>
      `<a href="${esc(x.html_url)}"><span class="v">${esc(x.tag_name)}</span><span class="d">${fmt(x.published_at)}</span>` +
      `<span class="n">${esc(headline(x.body) || x.name)}</span><span class="go">Notes ›</span></a>`).join(''));
  } catch (e) { /* offline: keep the static links */ }
})();

// Translation demo: the violet ring fills, then the line appears in the next language (real opus-mt output)
(() => {
  const L = [
    ['עברית', 'לאן אתה חושב שאתה הולך?', 'rtl'], ['Español', '¿Adónde crees que vas?'], ['Français', 'Où tu vas, à ton avis ?'],
    ['Deutsch', 'Wo willst du hin?'], ['Português', 'Aonde pensa que vai?'], ['Русский', 'Куда ты собрался?'], ['العربية', 'أين تعتقد أنك ذاهب؟', 'rtl'],
  ];
  const $ = s => document.querySelector(s);
  const arc = $('[data-arc]'), pct = $('[data-pct]'), spin = $('[data-spin]'), line = $('[data-line]'), note = $('[data-note]'), chips = $('[data-chips]');
  if (!arc) return;
  chips.innerHTML = L.map(l => `<span class="chip">${l[0]}</span>`).join('');
  const C = 106.8, still = matchMedia('(prefers-reduced-motion: reduce)').matches;
  const ring = (p, done) => {
    arc.setAttribute('stroke-dasharray', `${(p * C).toFixed(1)} ${C}`);
    spin.style.display = done ? 'none' : '';
    pct.textContent = done ? '✓' : Math.round(p * 100) + '%';
    pct.setAttribute('font-size', done ? 17 : 10); pct.setAttribute('y', done ? 29 : 27);
    pct.setAttribute('fill', done ? '#B388FF' : '#EDEDED');
  };
  const mark = i => [...chips.children].forEach((c, k) => c.classList.toggle('on', k === i));
  const show = i => {
    mark(i);
    line.textContent = L[i][1]; line.dir = L[i][2] || 'ltr'; line.classList.remove('out');
  };
  if (still) { ring(1, true); show(0); note.textContent = 'Translated · opus-mt'; return; }
  let i = 0, t0 = 0, phase = 0; const RUN = 2200, HOLD = 2600;
  const tick = t => {
    if (!t0) t0 = t;
    const e = t - t0;
    if (phase === 0) {
      const p = Math.min(1, e / RUN), eased = 1 - Math.pow(1 - p, 2);
      ring(eased, false); mark(i); note.textContent = `Translating · ${L[i][0]}`;
      if (p >= 1) { phase = 1; t0 = t; ring(1, true); note.textContent = 'Translated · opus-mt'; show(i); }
    } else if (e > HOLD) {
      line.classList.add('out'); phase = 0; t0 = t; i = (i + 1) % L.length;
    }
    requestAnimationFrame(tick);
  };
  const go = new IntersectionObserver(es => es.forEach(x => { if (x.isIntersecting) { requestAnimationFrame(tick); go.disconnect(); } }));
  go.observe($('.demo'));
})();

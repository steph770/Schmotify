/* =========================================================
   Updates: Die Oberfläche erneuert sich von selbst. Für alles andere lädt die App hier ihre neue APK und installiert sie.
   ========================================================= */
const U = { name: '', state: '', later: false };
document.head.insertAdjacentHTML('beforeend', `<style>
  #upd { position:fixed; left:8px; right:8px; bottom:calc(76px + var(--safeb)); z-index:24; display:none; align-items:center; gap:10px; padding:10px 10px 10px 16px; border-radius:14px; background:#2a2c31; box-shadow:0 6px 24px rgba(0,0,0,.5); font-size:14px; }
  #upd.on { display:flex; } #upd p { flex:1; margin:0; }
</style>`);
document.body.insertAdjacentHTML('beforeend', `<div id="upd" role="status"><p></p><button class="btn small" id="updGo">Installieren</button><button class="ib" id="updNo" aria-label="Später"><svg viewBox="0 0 24 24"><path d="M6 6l12 12M18 6L6 18"/></svg></button></div>`);
$('updNo').onclick = () => { U.later = true; showUpdate(); };
$('updGo').onclick = () => APP.installUpdate();
function showUpdate() {
  const txt = { neu: `Update ${U.name} ist da`, laedt: `Update wird geladen … ${U.p || 0} %`, installiert: 'Android installiert das Update. Schmotify schließt sich dabei, danach einfach neu öffnen.' }[U.state];
  $('upd').classList.toggle('on', !!txt && !(U.later && U.state === 'neu'));
  $('upd').querySelector('p').textContent = txt || '';
  $('updGo').style.display = $('updNo').style.display = U.state === 'neu' ? '' : 'none';
  const s = $('setUpd'); if (s) s.textContent = U.name && U.state !== 'aktuell' ? `Update ${U.name} installieren` : 'Nach Updates sehen';
}
const devSchmo = window.__schmo;
window.__schmo = (e) => {
  if (!e.upd) return devSchmo(e);
  const { state, value } = e.upd;
  if (state === 'fehler') { toast(value); U.state = U.name ? 'neu' : ''; }
  else { U.state = state; if (state === 'neu') U.name = value; if (state === 'laedt') U.p = value; if (state === 'aktuell') { U.name = ''; if (U.asked) toast(`Schmotify ist aktuell (${value})`); } }
  U.asked = false;
  showUpdate();
};
try { const o = JSON.parse(APP.update()); if (o && o.name) { U.name = o.name; U.state = 'neu'; } } catch {}
const updRender = renderSettings;
renderSettings = () => {
  updRender();
  $('settingsBody').insertAdjacentHTML('beforeend', '<div class="btnrow"><button class="btn sec small" id="setUpd"></button></div>');
  $('setUpd').onclick = () => { if (U.name && U.state === 'neu') return APP.installUpdate(); U.asked = true; APP.checkUpdate(); };
  showUpdate();
};
showUpdate();
/* ---------- Ende der Updates ---------- */

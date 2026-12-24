/* =========================================================
   Abspielgerät: Musik am Handy oder an einem Netzwerkplayer wie dem WiiM. Der WiiM holt die Lieder selbst von der NAS,
   die App schickt ihm nur die Links. Die Lautstärke geht bewusst nur schrittweise, damit es nie aus Versehen laut wird.
   ========================================================= */
const ICON_SPEAKER = '<svg viewBox="0 0 24 24"><rect x="6" y="2.5" width="12" height="19" rx="2.5"/><circle cx="12" cy="14.5" r="3.6"/><circle cx="12" cy="7" r="1.1" style="fill:currentColor"/></svg>';
const ICON_PHONE = '<svg viewBox="0 0 24 24"><rect x="7" y="2.5" width="10" height="19" rx="2.5"/><path d="M11 18.5h2"/></svg>';
const D = { name: '', id: '', vol: -1, found: new Map(), search: false, wish: '' };

document.head.insertAdjacentHTML('beforeend', `<style>
  #mini { gap:8px; } #mini .ib { width:36px; }
  .ib.an, .an > svg { color:var(--acc); } #miniArtist.an { color:var(--acc); }
  .geraet { display:flex; align-items:center; gap:14px; width:100%; padding:13px 4px; background:none; border:0; border-bottom:1px solid var(--line); color:var(--fg); font:inherit; text-align:left; }
  .geraet svg { width:24px; height:24px; flex:none; fill:none; stroke:currentColor; stroke-width:1.8; stroke-linecap:round; stroke-linejoin:round; }
  .geraet b { display:block; font-size:16px; font-weight:600; } .geraet span { font-size:13px; color:var(--mut); }
  .geraet.an, .geraet.an span { color:var(--acc); }
  .laut { display:flex; align-items:center; justify-content:center; gap:22px; padding:16px 0 6px; }
  .laut .btn { width:64px; height:48px; font-size:26px; line-height:1; padding:0; justify-content:center; }
  .laut output { min-width:64px; text-align:center; font-size:26px; font-weight:600; font-variant-numeric:tabular-nums; }
  .laut-t { text-align:center; margin:0; }
  #devIp { flex:1; min-width:0; height:40px; padding:0 12px; border:1px solid var(--line); border-radius:10px; background:var(--panel2); }
  #plDev svg { fill:none; stroke:currentColor; stroke-width:1.8; }
  #plDev { display:flex; align-items:center; gap:8px; margin:14px auto 0; } #plDev svg { width:20px; height:20px; }
</style>`);

$('playerSheet').insertAdjacentHTML('beforebegin', `<section class="sheet" id="devSheet"><div class="grip"></div>
  <div class="sh-head"><h2>Abspielen auf</h2><button class="ib" id="devClose" aria-label="Schließen"><svg viewBox="0 0 24 24"><path d="M6 6l12 12M18 6L6 18"/></svg></button></div>
  <div class="sh-body"><div id="devVol"></div><div id="devList"></div><p class="note" id="devMsg"></p>
    <div class="btnrow"><button class="btn sec small" id="devAgain">Noch einmal suchen</button><button class="btn sec small" id="devManual">Adresse eintragen</button></div>
    <div id="devForm" style="display:none"><p class="note">IP-Adresse des Geräts im Heimnetz, sie steht in der WiiM-App bei den Geräteinfos.</p>
      <div class="btnrow"><input id="devIp" inputmode="decimal" autocomplete="off" placeholder="192.168.x.x" aria-label="IP-Adresse"><button class="btn small" id="devIpOk">Suchen</button></div></div>
  </div></section>`);
$('devClose').onclick = closeSheet;
$('miniPrev').insertAdjacentHTML('beforebegin', `<button class="ib" id="miniDev" aria-label="Abspielgerät">${ICON_SPEAKER}</button>`);
$('miniList').before($('miniDev'));
$('plQueue').insertAdjacentHTML('beforebegin', `<button class="btn sec small" id="plDev">${ICON_SPEAKER}<span></span></button>`);

function openDevices(e) { if (e) e.stopPropagation(); renderDevices(); openSheet('devSheet'); searchDevices(); }
$('miniDev').onclick = $('plDev').onclick = openDevices;
function searchDevices(extra) { if (D.search) return; D.search = true; D.seen = new Set(); APP.findDevices(extra || ''); renderDevices(); }
$('devAgain').onclick = () => searchDevices();
$('devManual').onclick = () => { const f = $('devForm'); f.style.display = f.style.display === 'none' ? '' : 'none'; if (!f.style.display) $('devIp').focus(); };
$('devIpOk').onclick = () => { const v = $('devIp').value.trim(); if (!v) return; $('devIp').blur(); D.search = false; searchDevices(v); };

function renderDevices() {
  const row = (id, icon, name, sub, on) => `<button class="geraet${on ? ' an' : ''}" data-id="${esc(id)}"${on ? ' aria-current="true"' : ''}>${icon}<div><b>${esc(name)}</b><span>${esc(sub)}</span></div></button>`;
  const l = [...D.found.values()].sort((a, b) => (b.wiim - a.wiim) || a.name.localeCompare(b.name));
  if (D.name && !D.found.has(D.id)) l.unshift({ id: D.id, name: D.name, model: '' });
  $('devList').innerHTML = row('', ICON_PHONE, 'Dieses Handy', D.name ? 'Auch Kopfhörer und Bluetooth' : 'Spielt hier', !D.name && !D.wish)
    + l.map(d => row(d.id, ICON_SPEAKER, d.name, d.id === D.id && D.name ? 'Spielt hier' : D.wish === d.id ? 'Verbinde …' : d.model && d.model !== d.name ? d.model : 'Im WLAN', d.id === D.id && !!D.name)).join('');
  $('devList').querySelectorAll('.geraet').forEach(b => b.onclick = () => pickDevice(b.dataset.id));
  $('devMsg').textContent = D.search ? 'Suche im WLAN …' : l.length ? '' : 'Kein Gerät gefunden. Handy und WiiM müssen im selben WLAN sein.';
  $('devVol').innerHTML = D.name && D.vol >= 0 ? `<p class="note laut-t">Lautstärke ${esc(D.name)}</p><div class="laut"><button class="btn sec" id="devMinus" aria-label="Leiser">−</button><output>${D.vol}</output><button class="btn sec" id="devPlus" aria-label="Lauter">+</button></div>` : '';
  if ($('devMinus')) { $('devMinus').onclick = () => APP.volume(-1); $('devPlus').onclick = () => APP.volume(1); }
}
function pickDevice(id) {
  if (id === (D.name ? D.id : '')) return;
  if (!id) { APP.output(''); return; }
  const d = D.found.get(id); if (!d) return;
  D.wish = id; renderDevices(); APP.output(d.loc);
  setTimeout(() => { if (D.wish === id) { D.wish = ''; renderDevices(); } }, 9000);
}
function showDevice() {
  $('miniDev').classList.toggle('an', !!D.name);
  $('plDev').classList.toggle('an', !!D.name);
  $('plDev').querySelector('span').textContent = D.name || 'Dieses Handy';
  const m = $('miniArtist'); m.classList.toggle('an', !!D.name);
  if (P.cur) m.textContent = D.name ? D.name : (P.cur.track.a || P.cur.album.aa) + ' · ' + P.cur.album.al;
  if (stack.includes('devSheet')) renderDevices();
}
const listPlayerUI = updatePlayerUI;
updatePlayerUI = () => { listPlayerUI(); showDevice(); };

const baseSchmo = window.__schmo;
window.__schmo = (e) => {
  if (e.dev) { D.found.set(e.dev.id, e.dev); renderDevices(); return; }
  if (e.devEnd) { D.search = false; renderDevices(); return; }
  if ('out' in e) {
    const was = D.name + D.id + D.vol;
    D.name = e.out || ''; D.id = e.outId || ''; D.vol = e.vol;
    if (D.name) D.wish = '';
    if (was !== D.name + D.id + D.vol) showDevice();
  }
  if (e.err) { D.wish = ''; if (stack.includes('devSheet')) renderDevices(); }
  baseSchmo(e);
};
/* ---------- Ende der Abspielgeräte ---------- */

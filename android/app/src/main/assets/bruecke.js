/* =========================================================
   Brücke zur Android-App. Die App setzt diesen Teil beim Laden vor dem Start der Web-App ein.
   Die Web-App bleibt unverändert: Ihr <audio>-Element spricht hier mit dem Android-Player, der die Musik abspielt,
   die ganze Warteschlange kennt und auch bei geschlossener Oberfläche weiterläuft.
   ========================================================= */
const APP = window.SchmotifyApp;
const N = {
  on: false,       // spielt der Android-Player (sonst das Audio-Element selbst, etwa bei der Demo)
  url: '', fresh: false,
  qid: 0, seq: 0, blocks: [], idx: -1, // blocks: [{q, start}], q im Format von P.queue; ein Block ist die Playlist, die folgenden sind Alben der Auswahl
  pos: 0, at: 0, dur: 0, play: false, run: false, where: 'none', pack: null
};
const MAX_TRACKS = 700, MAX_ALBUMS = 60;
const M = HTMLMediaElement.prototype, MP = (k) => Object.getOwnPropertyDescriptor(M, k);
const isNasUrl = (u) => typeof u === 'string' && u.startsWith(location.origin + '/musik/');
const posMs = () => N.run ? Math.min(N.dur || Infinity, N.pos + Date.now() - N.at) : N.pos;

/* ---------- Audio-Element ersetzen ---------- */
Object.defineProperties(audio, {
  src: {
    get: () => N.on ? N.url : MP('src').get.call(audio),
    set: (u) => {
      if (isNasUrl(u)) { if (!N.on) { M.pause.call(audio); N.on = true; } N.url = u; N.fresh = true; return; }
      if (N.on) { N.on = false; N.blocks = []; APP.pause(); }
      MP('src').set.call(audio, u);
    }
  },
  paused: { get: () => N.on ? !N.play : MP('paused').get.call(audio) },
  duration: { get: () => N.on ? (N.dur || (P.cur && P.cur.track.s * 1000) || 0) / 1000 : MP('duration').get.call(audio) },
  currentTime: {
    get: () => N.on ? posMs() / 1000 : MP('currentTime').get.call(audio),
    set: (s) => { if (!N.on) { MP('currentTime').set.call(audio, s); return; } N.pos = s * 1000; N.at = Date.now(); APP.seek(N.pos); fire('timeupdate'); }
  }
});
audio.play = () => {
  if (!N.on) return M.play.call(audio);
  if (N.fresh) { N.fresh = false; return startNative(); }
  N.play = true; APP.resume(); fire('play');
  return Promise.resolve();
};
audio.pause = () => { if (!N.on) return M.pause.call(audio); N.pos = posMs(); N.play = N.run = false; APP.pause(); fire('pause'); };
const fire = (t) => audio.dispatchEvent(new Event(t));

/* ---------- Warteschlange ---------- */
const coverKey = (a) => a.id + '_' + ((st.lib && st.lib.created) || 0);
const sent = new Set();
async function sendCover(a) {
  const c = st.covers.get(a.id), k = coverKey(a);
  if (!(c instanceof Blob) || sent.has(k)) return;
  try {
    const d = await new Promise((res, rej) => { const r = new FileReader(); r.onload = () => res(r.result); r.onerror = rej; r.readAsDataURL(c); });
    APP.cover(k, d.slice(d.indexOf(',') + 1)); sent.add(k);
    if (sent.size > 140) sent.delete(sent.values().next().value); // die App hebt nur die letzten Cover auf
  } catch {}
}
let coverRun = 0;
async function sendCovers(blocks) { const no = ++coverRun; for (const b of blocks) for (const a of new Set(b.q.map(x => x.album))) { if (no !== coverRun) return; await sendCover(a); } }

const block = (a) => ({ q: a.tr.map(t => ({ album: a, track: t })), start: 0 });
// Die Alben, die nach diesem in der aktuellen Auswahl kommen
function albumsAfter(a, used) {
  const k = st.view.findIndex(x => x.id === a.id), out = [];
  if (k < 0) return null;
  for (let i = k + 1, n = used; i < st.view.length && out.length < MAX_ALBUMS && n < MAX_TRACKS; i++) { out.push(st.view[i]); n += st.view[i].tr.length; }
  return out;
}
function number(blocks) { let n = 0; for (const b of blocks) { b.start = n; n += b.q.length; } return blocks; }
function toItems(blocks) {
  const out = [];
  for (const b of blocks) for (const x of b.q) {
    const t = x.track;
    out.push({ p: nasURL(t.p).slice(location.origin.length), r: t.p, t: t.t, a: t.a || x.album.aa, l: x.album.al, ck: coverKey(x.album), s: t.s || 0, b: b.start });
  }
  return out;
}
const lastAlbum = (b) => b.q[b.q.length - 1].album;
const curBlock = () => N.blocks.findIndex(b => b.q === P.queue);

async function startNative() {
  const q = P.queue, i = P.i;
  N.pos = 0; N.at = Date.now(); N.dur = (P.cur.track.s || 0) * 1000; N.play = true; N.run = false;
  const known = N.blocks.find(b => b.q === q);
  const seq = N.seq = Math.max(Date.now(), N.seq + 1);
  fire('play'); fire('timeupdate');
  if (known) { N.idx = known.start + i; APP.jump(N.idx, seq); syncTail(); return; }
  const a = P.cur.album;
  const blocks = number([{ q, start: 0 }, ...(albumsAfter(lastAlbum({ q }), q.length) || []).map(block)]);
  await sendCover(a);
  if (seq !== N.seq) return; // inzwischen wurde etwas anderes gewählt
  N.blocks = blocks; N.qid = seq; N.idx = i;
  APP.play(JSON.stringify({ qid: seq, items: toItems(blocks) }), i, seq);
  sendCovers(blocks);
}

// Andere Auswahl im Raster: nach dem laufenden Album geht es mit der neuen Auswahl weiter
let tailT = 0;
function syncTail() { clearTimeout(tailT); tailT = setTimeout(syncTailNow, 1200); }
function syncTailNow() {
  const k = curBlock();
  if (!N.on || k < 0 || !st.lib || st.lib.demo) return;
  const b = N.blocks[k], next = albumsAfter(lastAlbum(b), b.q.length);
  if (!next) return; // laufendes Album ist nicht in der Auswahl, dann bleibt es bei der bisherigen Reihenfolge
  const had = N.blocks.slice(k + 1);
  const enough = had.length >= Math.min(next.length, 15) && had.every((h, i) => next[i] && next[i].id === h.q[0].album.id);
  if (enough) return;
  const fresh = next.map(block);
  const blocks = number([...N.blocks.slice(0, k + 1), ...fresh]);
  N.blocks = blocks;
  APP.tail(N.qid, b.start + b.q.length - 1, JSON.stringify(toItems(fresh)));
  sendCovers(fresh);
  if (stack.includes('playerSheet')) renderQueue();
}
const webApplyFilters = applyFilters;
applyFilters = (keep) => { webApplyFilters(keep); if (N.on) syncTail(); };

const webNextAlbum = nextAlbum, webNext = next;
nextAlbum = () => {
  if (!N.on) return webNextAlbum();
  const k = curBlock(); return k >= 0 && N.blocks[k + 1] ? N.blocks[k + 1].q[0].album : null;
};
next = () => {
  if (!N.on) return webNext();
  if (P.i + 1 < P.queue.length) return playIndex(P.i + 1);
  const k = curBlock(), b = k >= 0 && N.blocks[k + 1];
  if (b) { P.queue = b.q; return playIndex(0); }
};

/* ---------- Meldungen vom Android-Player ---------- */
function follow(idx) {
  const b = N.blocks.find(x => idx >= x.start && idx < x.start + x.q.length);
  if (!b) return;
  const moved = P.queue !== b.q;
  N.idx = idx; P.queue = b.q; P.i = idx - b.start; P.cur = b.q[P.i];
  N.url = nasURL(P.cur.track.p);
  updatePlayerUI(); markPlaying();
  if (shownAlbum && stack.includes('albumSheet')) renderAlbum();
  if (moved) syncTail();
}
window.__schmo = (e) => {
  if (e.pack) { if (N.pack) N.pack(e.pack); return; }
  if (e.where && e.where !== N.where) { N.where = e.where; showWhere(); }
  if (e.err) toast(e.err);
  if (!N.on || e.qid !== N.qid || e.seq < N.seq) return;
  const was = N.play;
  N.play = e.play; N.run = e.run; N.pos = e.pos; N.at = Date.now(); N.dur = e.dur || (P.cur ? (P.cur.track.s || 0) * 1000 : 0);
  if (e.idx !== N.idx) { follow(e.idx); N.dur = e.dur || (P.cur.track.s || 0) * 1000; }
  if (was !== N.play) fire(N.play ? 'play' : 'pause');
  fire('timeupdate');
};
setInterval(() => { if (N.on && N.run && !document.hidden) fire('timeupdate'); }, 500);

// Oberfläche neu geöffnet: anzeigen, was der Player gerade spielt oder zuletzt gespielt hat
function restore() {
  if (!st.lib || st.lib.demo) return;
  let q, s;
  try { q = JSON.parse(APP.queue()); s = JSON.parse(APP.state()); } catch { return; }
  if (!q || !s || !q.items || !q.items.length || (N.on && N.fresh)) return;
  const need = new Set(q.items.map(x => x.r)), at = new Map();
  for (const a of st.lib.albums) for (const t of a.tr) if (need.has(t.p) && !at.has(t.p)) at.set(t.p, { album: a, track: t });
  const blocks = [];
  for (const x of q.items) {
    let b = blocks[blocks.length - 1];
    if (!b || b.no !== x.b) blocks.push(b = { no: x.b, q: [], start: 0 });
    const hit = at.get(x.r) || { album: { id: 'alt', al: x.l, aa: x.a, ar: [x.a], g: [], y: 0, tr: [] }, track: { p: x.r, t: x.t, a: x.a, n: 0, d: 0, s: x.s } };
    b.q.push(hit);
  }
  N.on = true; N.fresh = false; N.blocks = number(blocks); N.qid = q.qid; N.seq = s.seq || 0; N.idx = -1;
  window.__schmo(s);
}
const webPrepare = prepareLibrary;
prepareLibrary = (lib) => { webPrepare(lib); setTimeout(restore, 0); };

/* ---------- Bibliothek laden: Android lädt die Datei, hier wird sie stückweise gelesen ---------- */
function packBlob(size) {
  const W = 4 << 20, win = new Map();
  const part = (i) => {
    let p = win.get(i);
    if (!p) {
      p = fetch('/__app/pack', { headers: { Range: `bytes=${i * W}-${Math.min(size, (i + 1) * W) - 1}` }, cache: 'no-store' }).then(r => { if (r.status !== 206) throw new Error('Bibliotheksdatei nicht lesbar'); return r.arrayBuffer(); });
      win.set(i, p);
      if (win.size > 4) win.delete(win.keys().next().value);
    }
    return p;
  };
  const read = async (a, b) => {
    b = Math.min(b, size);
    const out = new Uint8Array(Math.max(0, b - a));
    for (let i = Math.floor(a / W); i * W < b; i++) {
      const w = new Uint8Array(await part(i)), from = Math.max(a, i * W), to = Math.min(b, (i + 1) * W);
      out.set(w.subarray(from - i * W, to - i * W), from - a);
    }
    return out;
  };
  return { size, slice: (a, b) => ({ arrayBuffer: async () => (await read(a, b)).buffer, text: async () => new TextDecoder().decode(await read(a, b)) }) };
}
nasHead = async (key) => {
  const r = await fetch(nasURL(NAS_LIB, key), { method: 'HEAD', cache: 'no-store' });
  if (r.status === 504) throw new Error('NAS nicht erreichbar');
  return { status: r.status, size: +r.headers.get('X-Size') || 0, mod: Date.parse(r.headers.get('Last-Modified') || '') || 0 };
};
downloadPackFromNAS = async (onProg) => {
  const h = await nasHead();
  if (h.status !== 200) throw Object.assign(new Error(nasStatusText(h)), { code: h.status === 403 ? 'auth' : '' });
  onProg(0.02, 'Lade Bibliothek von der NAS …');
  const size = await new Promise((res, rej) => {
    N.pack = (m) => {
      if (m.err) rej(new Error(m.err)); else if (m.size) res(m.size);
      else onProg(m.total > 0 ? m.got / m.total * 0.5 : 0.25, m.total > 0 ? `Lade ${fmtMB(m.got)} / ${fmtMB(m.total)}` : `Lade … ${fmtMB(m.got)}`);
    };
    APP.loadPack(nasURL(NAS_LIB).slice(location.origin.length));
  }).finally(() => { N.pack = null; });
  const blob = packBlob(size);
  blob.meta = { fileMod: h.mod, fileSize: size };
  return blob;
};
const webImport = runImport;
runImport = async (get, opts) => {
  if (IMP.running) return;
  const t = setInterval(showImport, 250);
  try { await webImport(get, opts); } finally { clearInterval(t); APP.dropPack(); showImport(); }
};
// Neue Bibliothek: zuhause von selbst laden, unterwegs bleibt es beim Hinweis (Datenvolumen)
const webCheck = checkNASUpdate;
let checkedAt = 0;
checkNASUpdate = async () => {
  checkedAt = Date.now();
  await webCheck();
  if (!st.lib && !IMP.running) { showImport(); $('apMsg').textContent = !S.key ? 'Trage zuerst die Verbindung zu deiner NAS ein.' : 'Die NAS antwortet gerade nicht oder die Bibliothek fehlt dort. Prüfe die Verbindung und versuche es noch einmal.'; }
  try { N.where = JSON.parse(APP.state()).where || N.where; showWhere(); } catch {}
  if (NAS.newer && !IMP.running && st.lib && N.where === 'home') runImport(downloadPackFromNAS, { quiet: true });
};

// Die App bleibt oft tagelang offen, deshalb beim Zurückkommen ab und zu wieder nachsehen
document.addEventListener('visibilitychange', () => { if (!document.hidden && Date.now() - checkedAt > 3 * 3600e3) checkNASUpdate(); });

/* ---------- Kleine Anpassungen der Oberfläche ---------- */
S.src = 'nas';
const welcome = document.querySelector('#empty .welcome');
welcome.innerHTML = `<h1>Schmo<span>tify</span></h1><p id="apMsg">Verbinde mit der NAS …</p><div class="progress" id="apBar"><i></i></div>
  <div class="btnrow"><button class="btn" id="apLoad">Bibliothek laden</button><button class="btn sec" id="apSetup">Verbindung</button></div>`;
$('apLoad').onclick = () => {
  if (!S.key) return APP.openSetup();
  $('apMsg').textContent = 'Verbinde mit der NAS …'; runImport(downloadPackFromNAS); };
$('apSetup').onclick = () => APP.openSetup();
function showImport() {
  const m = $('apMsg'), b = $('apBar');
  if (st.lib || !m) return;
  b.classList.toggle('on', IMP.running); b.firstChild.style.width = (IMP.p * 100) + '%';
  if (IMP.running) m.textContent = IMP.text || 'Verbinde mit der NAS …';
  else m.textContent = 'Noch keine Bibliothek am Handy.';
  $('apLoad').disabled = IMP.running;
}
const whereText = () => N.where === 'home' ? 'zuhause (Heimnetz)' : N.where === 'web' ? 'unterwegs (Internet)' : 'noch keine Verbindung';
function showWhere() { const el = $('apWhere'); if (el) el.textContent = whereText(); }
const webRender = renderSettings;
renderSettings = () => {
  webRender();
  const hide = (el) => { if (el) el.style.display = 'none'; };
  const nas = $('sSrcNas');
  if (nas) { const row = nas.closest('.btnrow'); hide(row); hide(row.previousElementSibling); hide(row.nextElementSibling); }
  hide($('sFull') && $('sFull').closest('.set-row'));
  hide($('sDemo'));
  $('settingsBody').querySelectorAll('a[href="indexer.html"]').forEach(a => a.replaceWith('indexer.html'));
  const form = $('sKeyForm');
  if (form) {
    hide(form.previousElementSibling);
    let ad = {}; try { ad = JSON.parse(APP.addresses()); } catch {}
    const box = document.createElement('div');
    box.innerHTML = `<p class="note">Gerade: <span class="ok" id="apWhere">${whereText()}</span></p>
      <p class="note">Zuhause: ${esc(ad.home || 'nicht eingetragen')}<br>Unterwegs: ${esc(ad.web || 'nicht eingetragen')}</p>
      <div class="btnrow"><button class="btn small" id="apEdit">Adressen und Schlüssel</button><button class="btn sec small" id="apWidget">Widget hinzufügen</button></div>`;
    form.after(box); hide(form);
    $('apEdit').onclick = () => APP.openSetup();
    $('apWidget').onclick = () => { if (!APP.addWidget()) toast('Bitte über den Startbildschirm hinzufügen: lange drücken, dann „Widgets“'); };
  }
  const v = document.createElement('p'); v.className = 'note'; v.textContent = 'Schmotify für Android, Version ' + APP.version(); $('settingsBody').append(v);
};
/* ---------- Ende der Brücke ---------- */

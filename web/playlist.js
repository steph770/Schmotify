/* =========================================================
   Playlist: Songs und Alben hinten anhängen, die Liste ansehen, leeren. Wird nicht gespeichert.
   Die Playlist ist P.queue, also dieselbe Liste, die der Android-Player abspielt. Ein Album abspielen beginnt eine
   neue Playlist. Ist sie zu Ende, geht es wie bisher mit dem nächsten Album der Auswahl weiter.
   ========================================================= */
const ICON_ADD = '<svg viewBox="0 0 24 24"><path d="M12 5v14M5 12h14"/></svg>';
const ICON_LIST = '<svg viewBox="0 0 24 24"><path d="M4 6h16M4 11h16M4 16h9"/><path d="M17 14.5v6l4.5-3z" style="fill:currentColor"/></svg>';

function enqueue(items, what) {
  if (!items.length || !st.lib || st.lib.demo) return;
  const k = N.on ? curBlock() : -1;
  if (k < 0) { // noch nichts geladen: Playlist beginnen, aber nicht ungefragt losspielen
    const seq = N.seq = Math.max(Date.now(), N.seq + 1);
    if (!N.on) { M.pause.call(audio); N.on = true; }
    P.queue = items.slice(); P.i = 0; P.cur = P.queue[0];
    N.blocks = number([{ q: P.queue, start: 0 }]); N.qid = seq; N.idx = 0; N.url = nasURL(P.cur.track.p); N.fresh = false;
    N.play = N.run = false; N.pos = 0; N.dur = (P.cur.track.s || 0) * 1000;
    sendCover(P.cur.album).then(() => { APP.load(JSON.stringify({ qid: seq, items: toItems(N.blocks) }), seq); updatePlayerUI(); });
  } else {
    const b = N.blocks[k], at = b.start + b.q.length;
    const json = JSON.stringify(toItems([{ q: items, start: b.start }]));
    b.q.push(...items); number(N.blocks);
    APP.insert(N.qid, at, json);
    updatePlayerUI();
  }
  sendCovers([{ q: items }]);
  syncTail();
  toast(`Zur Playlist hinzugefügt: ${what}`);
}

function clearPlaylist() {
  const seq = N.seq = Math.max(Date.now(), N.seq + 1), keep = N.on && N.play && P.cur;
  APP.clear(seq);
  if (keep) { P.queue = [P.cur]; P.i = 0; N.blocks = number([{ q: P.queue, start: 0 }]); N.idx = 0; updatePlayerUI(); syncTail(); return; }
  P.queue = []; P.i = -1; P.cur = null; N.blocks = []; N.on = false; N.play = N.run = false;
  updatePlayerUI(); markPlaying(); layout(); updatePlayIcons();
  closeSheet();
}

/* ---------- Ansicht ---------- */
document.head.insertAdjacentHTML('beforeend', `<style>
  .trk .addq { margin:-8px -8px -8px 0; color:var(--mut); } .trk .addq svg { width:20px; height:20px; }
  #listBody .trk .no { width:28px; } #listInfo { margin:0 0 4px; }
</style>`);
$('playerSheet').insertAdjacentHTML('beforebegin', `<section class="sheet" id="listSheet"><div class="grip"></div>
  <div class="sh-head"><h2>Playlist</h2><button class="btn sec small" id="listClear">Leeren</button><button class="ib" id="listClose" aria-label="Schließen"><svg viewBox="0 0 24 24"><path d="M6 6l12 12M18 6L6 18"/></svg></button></div>
  <div class="sh-body" id="listBody"></div></section>`);
$('listClose').onclick = closeSheet;
$('listClear').onclick = clearPlaylist;
$('miniPrev').insertAdjacentHTML('beforebegin', `<button class="ib" id="miniList" aria-label="Playlist anzeigen">${ICON_LIST}</button>`);
$('miniList').onclick = (e) => {
  e.stopPropagation(); renderList(); openSheet('listSheet');
  const cur = $('listBody').querySelector('.cur'); if (cur) $('listBody').scrollTop = Math.max(0, cur.offsetTop - 160);
};
function renderList() {
  const secs = P.queue.reduce((s, x) => s + (x.track.s || 0), 0), na = nextAlbum();
  $('listBody').innerHTML = `<p class="note" id="listInfo">${P.queue.length} Titel · ${fmtTime(secs)}</p>`
    + P.queue.map((x, i) => `<div class="trk${i === P.i ? ' cur' : ''}" data-i="${i}"><span class="no">${i + 1}</span><div class="tt"><b>${esc(x.track.t)}</b><span>${esc(x.track.a || x.album.aa)} · ${esc(x.album.al)}</span></div><span class="du">${x.track.s ? fmtTime(x.track.s) : ''}</span></div>`).join('')
    + (na ? `<p class="note">Danach geht es weiter mit: ${esc(na.al)} (${esc(na.aa)})</p>` : '');
}
$('listBody').addEventListener('click', (e) => { const r = e.target.closest('.trk'); if (r) playIndex(+r.dataset.i); });

const webPlayerUI = updatePlayerUI;
updatePlayerUI = () => { webPlayerUI(); if (stack.includes('listSheet')) renderList(); };
const webRenderQueue = renderQueue;
renderQueue = () => { webRenderQueue(); if (stack.includes('listSheet')) renderList(); };

const webRenderAlbum = renderAlbum;
renderAlbum = () => {
  webRenderAlbum();
  const a = shownAlbum; if (!a || (st.lib && st.lib.demo)) return;
  $('alShuffle').insertAdjacentHTML('afterend', `<button class="btn sec" id="alAdd" aria-label="Album zur Playlist">${ICON_ADD} Playlist</button>`);
  $('alAdd').onclick = () => enqueue(a.tr.map(t => ({ album: a, track: t })), a.al);
  $('albumBody').querySelectorAll('.trk').forEach(r => {
    const t = a.tr[+r.dataset.i];
    r.insertAdjacentHTML('beforeend', `<button class="ib addq" aria-label="Zur Playlist: ${esc(t.t)}">${ICON_ADD}</button>`);
    r.lastElementChild.onclick = (e) => { e.stopPropagation(); enqueue([{ album: a, track: t }], t.t); };
  });
};
/* ---------- Ende der Playlist ---------- */

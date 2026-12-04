// Schmotify-Vermittler für Cloudflare Workers
// Holt bei pCloud den Download-Link und reicht die Datei direkt weiter.
// Aufruf: https://<dein-worker>.workers.dev/stream?host=eapi.pcloud.com&path=/Musik/...mp3&t=<pCloud-Token>
const HOSTS = ['api.pcloud.com', 'eapi.pcloud.com'];
const CORS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Headers': 'Range',
  'Access-Control-Expose-Headers': 'Content-Length, Content-Range, Accept-Ranges',
};
const fail = (status, msg) => new Response(JSON.stringify({ error: msg }), { status, headers: { ...CORS, 'Content-Type': 'application/json; charset=utf-8' } });

export default {
  async fetch(request) {
    if (request.method === 'OPTIONS') return new Response(null, { headers: { ...CORS, 'Access-Control-Allow-Methods': 'GET, HEAD, OPTIONS' } });
    const url = new URL(request.url);
    if (url.pathname === '/') return new Response('Schmotify-Vermittler läuft ✓', { headers: { ...CORS, 'Content-Type': 'text/plain; charset=utf-8' } });
    if (url.pathname !== '/stream') return fail(404, 'Unbekannte Adresse');
    const host = url.searchParams.get('host') || 'eapi.pcloud.com';
    const path = url.searchParams.get('path');
    const token = url.searchParams.get('t');
    if (!HOSTS.includes(host)) return fail(400, 'Unbekannter pCloud-Server');
    if (!path || !token) return fail(400, 'path oder Token fehlt');

    // pCloud bindet jeden Link an die IP, die ihn angefordert hat. Cloudflare wechselt die
    // ausgehende IP aber manchmal, deshalb: mehrere Versuche und alle angebotenen Server.
    const fwd = {};
    const range = request.headers.get('Range');
    if (range) fwd.Range = range;
    let res, ct = '', last = '';
    outer: for (let attempt = 0; attempt < 4; attempt++) {
      let link;
      try {
        const r = await fetch(`https://${host}/getfilelink`, { method: 'POST', body: new URLSearchParams({ access_token: token, path }) });
        link = await r.json();
      } catch (e) { last = 'pCloud nicht erreichbar: ' + e.message; continue; }
      if (link.result !== 0) return fail(link.result === 2009 ? 404 : 502, `pCloud ${link.result}: ${link.error}`);
      for (const cHost of link.hosts) {
        try { res = await fetch(`https://${cHost}${link.path}`, { headers: fwd }); }
        catch (e) { last = 'Download fehlgeschlagen: ' + e.message; continue; }
        ct = res.headers.get('Content-Type') || '';
        if (res.ok && !ct.startsWith('text/html')) break outer;
        const txt = (await res.text()).replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 160);
        last = `pCloud-Download ${res.status}: ${txt}`;
        res = null;
      }
    }
    if (!res) return fail(502, last + ' (nach 4 Versuchen)');
    const h = new Headers(CORS);
    for (const k of ['Content-Length', 'Content-Range', 'Accept-Ranges', 'Last-Modified', 'ETag']) { const v = res.headers.get(k); if (v) h.set(k, v); }
    h.set('Content-Type', /\.mp3$/i.test(path) ? 'audio/mpeg' : (ct || 'application/octet-stream'));
    h.set('Cache-Control', 'private, max-age=3600');
    return new Response(request.method === 'HEAD' ? null : res.body, { status: res.status, headers: h });
  },
};

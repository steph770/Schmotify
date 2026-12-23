"""Nachbau der NAS für Tests: erzeugt Musik und Bibliothek und liefert sie wie der nginx-Container aus.
Aufruf: python3 nas.py <Ordner> <Port zuhause> <Port unterwegs>   (Protokoll in <Ordner>/log.txt)"""
import http.server, json, os, struct, subprocess, sys, threading, time, urllib.parse, email.utils
KEY = 'test-schluessel-1234567890'
D = os.path.abspath(sys.argv[1]); MUSIK = os.path.join(D, 'Musik')
LIB = 'schmotify-bibliothek.pwb'
SECS = int(os.environ.get('SECS', '40'))

def build():
    from PIL import Image, ImageDraw
    import io, colorsys
    os.makedirs(MUSIK, exist_ok=True)
    names = [('Blaue Stunde', 'Die Leuchten', 'mp3'), ('Glas & Asche', 'Mira Ohm', 'mp3'), ('Später Sommer?', 'Köter #5', 'flac'), ('Nordlicht', 'Tal Verde', 'mp3'), ('Funken', 'Zora', 'ogg')]
    albums, blob = [], b''
    for i, (al, aa, ext) in enumerate(names):
        os.makedirs(os.path.join(MUSIK, aa, al), exist_ok=True); tr = []
        for n in range(1, 4):
            rel = f'{aa}/{al}/{n:02d} Titel {n}.{ext}'; f = os.path.join(MUSIK, rel)
            if not os.path.exists(f):
                fr = 180 + 40 * i + 25 * n
                codec = {'mp3': ['-c:a', 'libmp3lame', '-b:a', '192k'], 'flac': ['-c:a', 'flac'], 'ogg': ['-c:a', 'libvorbis']}[ext]
                subprocess.run(['ffmpeg', '-v', 'error', '-y', '-f', 'lavfi', '-i', f'sine=frequency={fr}:duration={SECS}:sample_rate=44100', '-ac', '2', *codec, f], check=True)
            tr.append({'p': rel, 't': f'{al} - Lied {n}', 'a': aa, 'n': n, 'd': 0, 's': SECS})
        im = Image.new('RGB', (400, 400), tuple(int(255 * x) for x in colorsys.hsv_to_rgb(i / 5 + 0.05, 0.75, 0.75))); d = ImageDraw.Draw(im)
        for k in range(6): d.ellipse([40 + 25 * k, 40 + 25 * k, 360 - 25 * k, 360 - 25 * k], fill=tuple(int(255 * x) for x in colorsys.hsv_to_rgb((i / 5 + 0.05 + k * 0.03) % 1, 0.7, 0.95 - k * 0.12)))
        o = io.BytesIO(); im.save(o, 'JPEG', quality=88); c = o.getvalue()
        albums.append({'id': f'a{i}', 'al': al, 'aa': aa, 'y': 1990 + i, 'g': ['Test'], 'ar': [aa], 'm': 1.7e12 + i, 'tr': tr, 'c': {'o': len(blob), 'l': len(c), 't': 'image/jpeg'}}); blob += c
    j = json.dumps({'v': 1, 'created': int(time.time() * 1000), 'basePath': '/', 'coverSize': 400, 'albums': albums}).encode()
    open(os.path.join(MUSIK, LIB), 'wb').write(b'PWB1' + struct.pack('<I', len(j)) + j + blob)

os.makedirs(D, exist_ok=True)
def gross(n=4000):
    """Bibliothek in echter Größe: n Alben mit je 12 Titeln und rund 30 KB Cover (die Titel zeigen auf vorhandene Dateien)."""
    import io, random
    from PIL import Image
    files = [os.path.relpath(os.path.join(r, f), MUSIK) for r, _, fs in os.walk(MUSIK) for f in fs if f.endswith('.mp3')]
    covers = []
    for k in range(24):
        im = Image.effect_noise((400, 400), 60).convert('RGB').resize((60, 60)).resize((400, 400)); im = Image.blend(im, Image.new('RGB', im.size, (random.randrange(256), random.randrange(256), random.randrange(256))), 0.6)
        o = io.BytesIO(); im.save(o, 'JPEG', quality=93); covers.append(o.getvalue() + b'\0' * max(0, 30000 - o.tell()))
    albums, o = [], 0
    for i in range(n):
        c = covers[i % 24]; aa = f'Artist {i // 4:04d}'
        tr = [{'p': files[(i + t) % len(files)] if i < 3 else f'{aa}/Album {i}/{t + 1:02d} Titel.mp3', 't': f'Großes Lied {t + 1}', 'a': aa, 'n': t + 1, 'd': 0, 's': 240} for t in range(12)]
        albums.append({'id': f'a{i}', 'al': f'Album {i:04d}', 'aa': aa, 'y': 1960 + i % 65, 'g': [f'Genre {i % 30}'], 'ar': [aa], 'm': 1.7e12 + i, 'tr': tr, 'c': {'o': o, 'l': len(c), 't': 'image/jpeg'}}); o += len(c)
    j = json.dumps({'v': 1, 'created': int(time.time() * 1000), 'basePath': '/', 'coverSize': 400, 'albums': albums}).encode()
    t = os.path.join(MUSIK, 'neu.tmp')
    with open(t, 'wb') as f:
        f.write(b'PWB1' + struct.pack('<I', len(j)) + j)
        for i in range(n): f.write(covers[i % 24])
    os.replace(t, os.path.join(MUSIK, LIB))

log = open(os.path.join(D, 'log.txt'), 'a', buffering=1)
class H(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    def log_message(self, *a): pass
    def do_HEAD(self): self.go(False)
    def do_GET(self): self.go(True)
    def deny(self, code):
        self.send_response(code); self.send_header('Content-Length', '3'); self.end_headers()
        if self.command != 'HEAD': self.wfile.write(b'nix')
    def go(self, body):
        u = urllib.parse.urlsplit(self.path); path = urllib.parse.unquote(u.path); ort = self.server.ort
        rng = self.headers.get('Range'); key = urllib.parse.parse_qs(u.query).get('k', [''])[0]
        log.write(f'{time.time():.1f} {ort} {self.command} {path} {rng or "-"} {"mit" if key else "ohne"} Schlüssel\n')
        if not path.startswith('/musik/'): return self.deny(404)
        if key != KEY: return self.deny(403)
        f = os.path.join(MUSIK, path[7:])
        if not os.path.isfile(f): return self.deny(404)
        n = os.path.getsize(f); a, b = 0, n - 1
        if rng: x, y = rng.split('=')[1].split('-'); a = int(x); b = min(int(y), b) if y else b
        self.send_response(206 if rng else 200)
        if rng: self.send_header('Content-Range', f'bytes {a}-{b}/{n}')
        self.send_header('Content-Length', str(b - a + 1)); self.send_header('Accept-Ranges', 'bytes')
        self.send_header('Last-Modified', email.utils.formatdate(int(os.path.getmtime(f)), usegmt=True)); self.end_headers()
        if not body: return
        with open(f, 'rb') as h:
            h.seek(a); left = b - a + 1
            try:
                while left > 0:
                    if self.server.aus: self.connection.close(); return
                    c = h.read(min(16384, left)); self.wfile.write(c); left -= len(c)
                    if self.server.bremse: time.sleep(len(c) / self.server.bremse)
            except OSError: pass
class S(http.server.ThreadingHTTPServer):
    daemon_threads = True; aus = False
    def verify_request(self, r, c): return not self.aus  # "aus": nimmt Verbindungen an und schließt sie sofort
if __name__ == '__main__':
    build()
    srv = {}
    for ort, port in (('zuhause', sys.argv[2]), ('unterwegs', sys.argv[3])):
        s = S(('0.0.0.0', int(port)), H); s.ort = ort; s.bremse = int(os.environ.get('BREMSE', '0')); srv[ort] = s
        threading.Thread(target=s.serve_forever, daemon=True).start()
    print('bereit', flush=True)
    # Steuerung über Dateien: <Ordner>/zuhause.aus schaltet den Zugang ab
    while True:
        if os.path.exists(os.path.join(D, 'gross')): os.remove(os.path.join(D, 'gross')); gross(); [setattr(s, 'bremse', 0) for s in srv.values()]; open(os.path.join(D, 'gross.fertig'), 'w').close()
        for ort, s in srv.items(): s.aus = os.path.exists(os.path.join(D, ort + '.aus'))
        time.sleep(0.2)

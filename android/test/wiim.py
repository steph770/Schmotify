"""Nachbau eines WiiM für Tests (UPnP-Player): python3 wiim.py <Ordner> <eigene Adresse aus Sicht des Handys> [Port]
Holt jedes Lied wirklich ab, spielt nach der Uhr und schreibt alles nach <Ordner>/wiim.txt. Steuerung über Dateien:
wiim.fremd (jemand spielt etwas anderes), wiim.pause / wiim.weiter (Tasten am Gerät), wiim.aus (vom Netz)."""
import html, http.server, os, re, socket, sys, threading, time, urllib.request
D, ICH = sys.argv[1], sys.argv[2]; PORT = int(sys.argv[3]) if len(sys.argv) > 3 else 49152
logf = open(os.path.join(D, 'wiim.txt'), 'a', buffering=1)
def log(*a): logf.write(f'{time.time():.1f} ' + ' '.join(map(str, a)) + '\n')
class Geraet:
    lock = threading.RLock(); state = 'STOPPED'; uri = meta = nuri = nmeta = ''; pos = 0.0; at = 0.0; dur = 0.0; vol = 24; ab = 0.0; aus = False
    def now(s): return s.pos + (time.time() - s.at if s.state == 'PLAYING' else 0)
    def lade(s, uri, meta):
        s.uri, s.meta = uri, meta; s.pos = 0; m = re.search(r'duration="(\d+):(\d+):([\d.]+)"', meta); s.dur = int(m[1]) * 3600 + int(m[2]) * 60 + float(m[3]) if m else 60
        t = html.unescape(re.search(r'<dc:title>(.*?)</dc:title>', meta)[1]) if '<dc:title>' in meta else '?'
        # Der WiiM holt sich die Datei selbst, "10.0.2.2" ist der Testrechner aus Sicht des Emulators
        try: r = urllib.request.urlopen(urllib.request.Request(uri.replace('10.0.2.2', '127.0.0.1'), headers={'Range': 'bytes=0-99'}), timeout=5); ok = r.status
        except Exception as e: ok = e
        log('LADE', t, '| Datei:', ok, '| Endung:', uri[-5:]); return ok in (200, 206)
G = Geraet()
def uhr():
    while True:
        time.sleep(0.2)
        with G.lock:
            G.aus = os.path.exists(D + '/wiim.aus')
            if G.state == 'TRANSITIONING' and time.time() > G.ab: G.state = 'PLAYING'; G.at = time.time(); log('SPIELT ab', round(G.pos))
            if G.state == 'PLAYING' and G.now() >= G.dur:
                if G.nuri: log('WEITER von selbst'); G.lade(G.nuri, G.nmeta); G.nuri = ''; G.at = time.time()
                else: G.state = 'STOPPED'; G.pos = 0; log('ENDE')
            for n, f in (('fremd', lambda: (setattr(G, 'uri', 'http://radio.example/oe1.mp3'), setattr(G, 'meta', ''), setattr(G, 'nuri', ''), setattr(G, 'state', 'PLAYING'), setattr(G, 'dur', 9999), setattr(G, 'pos', 0), setattr(G, 'at', time.time()))),
                         ('pause', lambda: (setattr(G, 'pos', G.now()), setattr(G, 'state', 'PAUSED_PLAYBACK'))), ('weiter', lambda: (setattr(G, 'at', time.time()), setattr(G, 'state', 'PLAYING')))):
                if os.path.exists(f'{D}/wiim.{n}'): os.remove(f'{D}/wiim.{n}'); f(); log('AM GERÄT:', n)
t = lambda s: f'{int(s) // 3600:02d}:{int(s) // 60 % 60:02d}:{int(s) % 60:02d}'
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def out(self, code, body):
        b = body.encode(); self.send_response(code); self.send_header('Content-Type', 'text/xml; charset="utf-8"'); self.send_header('Content-Length', str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        if G.aus: self.connection.close(); return
        if self.path != '/description.xml': return self.out(404, '')
        self.out(200, '''<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>WiiM Wohnzimmer</friendlyName><manufacturer>Linkplay Technology Inc.</manufacturer><modelName>WiiM Amp</modelName><UDN>uuid:FF98F09C-TEST</UDN><serviceList>
<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><serviceId>urn:upnp-org:serviceId:AVTransport</serviceId><SCPDURL>/a.xml</SCPDURL><controlURL>/upnp/control/rendertransport1</controlURL></service>
<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId><SCPDURL>/r.xml</SCPDURL><controlURL>/upnp/control/rendercontrol1</controlURL></service></serviceList></device></root>''')
    def do_POST(self):
        if G.aus: self.connection.close(); return
        b = self.rfile.read(int(self.headers['Content-Length'])).decode(); act = self.headers['SOAPACTION'].strip('"').split('#')[1]
        arg = lambda n: html.unescape((re.search(f'<{n}>(.*?)</{n}>', b, re.S) or ['', ''])[1])
        r = {}
        with G.lock:
            if act == 'SetAVTransportURI': G.state = 'STOPPED'; G.nuri = ''; G.gut = G.lade(arg('CurrentURI'), arg('CurrentURIMetaData'))
            elif act == 'SetNextAVTransportURI': G.nuri, G.nmeta = arg('NextURI'), arg('NextURIMetaData'); m = re.search(r'<dc:title>(.*?)</dc:title>', G.nmeta); log('DANACH', html.unescape(m[1]) if m else '-')
            elif act == 'Play':
                log('PLAY')
                if G.state != 'PLAYING' and G.gut: G.state = 'TRANSITIONING'; G.ab = time.time() + 1.2
            elif act == 'Pause': G.pos = G.now(); G.state = 'PAUSED_PLAYBACK'; log('PAUSE bei', round(G.pos))
            elif act == 'Stop': G.state = 'STOPPED'; log('STOP')
            elif act == 'Seek':
                if G.state not in ('PLAYING', 'PAUSED_PLAYBACK'): return self.out(500, '<s:Envelope xmlns:s="x"><s:Body><s:Fault><detail><UPnPError><errorCode>701</errorCode><errorDescription>Transition not available</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>')
                h, m, s = map(float, arg('Target').split(':')); G.pos = h * 3600 + m * 60 + s; G.at = time.time(); log('SPRINGT auf', round(G.pos))
            elif act == 'GetTransportInfo': r = {'CurrentTransportState': G.state, 'CurrentTransportStatus': 'OK', 'CurrentSpeed': '1'}
            elif act == 'GetPositionInfo': r = {'Track': 1, 'TrackDuration': t(G.dur), 'TrackMetaData': html.escape(G.meta), 'TrackURI': html.escape(G.uri), 'RelTime': t(G.now()), 'AbsTime': 'NOT_IMPLEMENTED'}
            elif act == 'GetVolume': r = {'CurrentVolume': G.vol}
            elif act == 'SetVolume': G.vol = int(arg('DesiredVolume')); log('LAUTSTÄRKE', G.vol)
            else: return self.out(500, '')
        self.out(200, f'<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:{act}Response xmlns:u="x">' + ''.join(f'<{k}>{v}</{k}>' for k, v in r.items()) + f'</u:{act}Response></s:Body></s:Envelope>')
def ssdp():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind(('0.0.0.0', 1900))
    while True:
        d, a = s.recvfrom(2048)
        if b'M-SEARCH' in d and b'MediaRenderer' in d and not G.aus: log('GESUCHT'); s.sendto(f'HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLOCATION: http://{ICH}:{PORT}/description.xml\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\nUSN: uuid:FF98F09C-TEST\r\n\r\n'.encode(), a)
if __name__ == '__main__':
    threading.Thread(target=uhr, daemon=True).start(); threading.Thread(target=ssdp, daemon=True).start()
    print('bereit', flush=True); http.server.ThreadingHTTPServer(('0.0.0.0', PORT), H).serve_forever()

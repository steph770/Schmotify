"""Prüft die App auf einem Android-Emulator: Einrichten, Abspielen, Hintergrund, Widget, Wechsel zuhause/unterwegs."""
import os, re, subprocess, sys, time, xml.etree.ElementTree as ET
OUT = os.path.abspath(sys.argv[1]); NASD = os.path.join(OUT, 'nas'); APK = sys.argv[2]; DEBUG = sys.argv[3]; PLUS = sys.argv[4]; HIER = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, HIER)
class Fertig(Exception): pass
PKG = 'io.github.steph770.schmotify'; KEY = 'test-schluessel-1234567890'
os.makedirs(OUT, exist_ok=True)
rep = open(os.path.join(OUT, 'ergebnis.txt'), 'w', buffering=1); bad = 0
def say(*a): t = ' '.join(str(x) for x in a); print(t, flush=True); rep.write(t + '\n')
def check(name, ok, info=''):
    global bad; bad += not ok; say('OK    ' if ok else 'FEHLER', name, info)
def adb(*a, t=60):
    try: return subprocess.run(['adb', *a], capture_output=True, text=True, timeout=t, errors='replace').stdout
    except subprocess.TimeoutExpired: return ''
def sh(c, t=60): return adb('shell', c, t=t)
n = 0
def shot(name):
    global n; n += 1
    with open(os.path.join(OUT, f'{n:02d}-{name}.png'), 'wb') as f: f.write(subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True, timeout=60).stdout)
def nodes():
    for _ in range(4):
        sh('uiautomator dump /sdcard/u.xml'); x = adb('exec-out', 'cat', '/sdcard/u.xml')
        try: return [e.attrib for e in ET.fromstring(x[x.index('<?xml'):]).iter('node')]
        except Exception: time.sleep(1)
    return []
def mid(a): x = list(map(int, re.findall(r'\d+', a['bounds']))); return (x[0] + x[2]) // 2, (x[1] + x[3]) // 2
def find(pred, wait=15):
    end = time.time() + wait
    while time.time() < end:
        l = nodes()
        for a in l:
            if pred(a): return a
        # Hängt sich im Emulator der Startbildschirm auf, legt Android eine Meldung über alles
        for a in l:
            if a['text'] == 'Wait' and any('responding' in x['text'] for x in l): x, y = mid(a); sh(f'input tap {x} {y}')
        time.sleep(0.5)
def tap(pred, wait=15, what=''):
    a = find(pred, wait)
    if not a: check('gefunden: ' + what, False); return False
    x, y = mid(a); sh(f'input tap {x} {y}'); time.sleep(0.8); return True
text = lambda s: (lambda a: s.lower() in (a['text'] + ' ' + a['content-desc']).lower())
exact = lambda s: (lambda a: s in (a['text'], a['content-desc']))
rid = lambda s: (lambda a: a['resource-id'].endswith('/' + s))
def session():
    d = sh('dumpsys media_session'); i = d.find(PKG + '/'); d = d[i:] if i >= 0 else ''
    m = re.search(r'state=PlaybackState \{state=(\w+)(?:\((\d)\))?, position=(\d+)', d); t = re.search(r'description=([^\n]*)', d)
    return (m.group(1) if m else '-', int(m.group(3)) if m else -1, t.group(1) if t else '')
def playing(): return session()[0] in ('PLAYING', '3')
def wait(f, s=20):
    end = time.time() + s
    while time.time() < end:
        if f(): return True
        time.sleep(0.5)
    return False
def log(): return open(os.path.join(NASD, 'log.txt')).read().splitlines()
def widget():
    """Zur Startbildschirmseite mit dem Widget."""
    sh('input keyevent 3'); time.sleep(1.5)
    if find(rid('play'), 4): return
    w, h = map(int, re.search(r'(\d+)x(\d+)', sh('wm size')).groups()); sh(f'input swipe {int(w * .9)} {h // 2} {int(w * .1)} {h // 2} 200'); time.sleep(1.5)
def audio(ort, since): return [l for l in log()[since:] if f' {ort} GET ' in l and '.pwb' not in l and 'mit Schl' in l]

def gross():
    """Bibliothek in echter Größe: kommt beim Öffnen von selbst."""
    w, h = map(int, re.search(r'(\d+)x(\d+)', sh('wm size')).groups())
    sh(f'am force-stop {PKG}'); open(os.path.join(NASD, 'gross'), 'w').close(); wait(lambda: os.path.exists(os.path.join(NASD, 'gross.fertig')), 90)
    say(f"       große Bibliothek: {os.path.getsize(os.path.join(NASD, 'Musik', 'schmotify-bibliothek.pwb')) / 1e6:.0f} MB"); t0 = time.time(); sh(f'am start -n {PKG}/.MainActivity')
    for i in range(4): time.sleep(4); shot(f'gross-laden-{i}')
    check('4000 Alben geladen', bool(find(text('4000 Alben'), 240)), f'{time.time() - t0:.0f} s'); time.sleep(4); shot('gross')
    say('       Speicher:', ' '.join(re.findall(r'TOTAL PSS:\s+\d+', sh(f'dumpsys meminfo {PKG}'))))
    sh(f'input tap {w // 6} {int(h * 0.2)}'); time.sleep(2); tap(exact('Abspielen'), what='Abspielen'); check('Spielt aus der großen Bibliothek', wait(lambda: playing() and 'Großes Lied' in session()[2], 25), session()); time.sleep(2); shot('gross-spielt')
    sh(f'am force-stop {PKG}'); t0 = time.time(); sh(f'am start -n {PKG}/.MainActivity'); check('Neustart mit 4000 Alben', bool(find(text('4000 Alben'), 60)), f'{time.time() - t0:.0f} s')

def add_widget():
    w, h = map(int, re.search(r'(\d+)x(\d+)', sh('wm size')).groups())
    sh(f'am start -n {PKG}/.MainActivity'); time.sleep(1.5); tap(exact('Einstellungen'), what='Einstellungen'); time.sleep(1)
    for _ in range(3):
        sh(f'input swipe {w // 2} {int(h * .8)} {w // 2} {int(h * .45)} 300'); time.sleep(0.8)
        if find(exact('Widget hinzufügen'), 2): break
    shot('einstellungen'); tap(exact('Widget hinzufügen'), what='Widget hinzufügen'); time.sleep(2); shot('widget-dialog')
    tap(lambda a: a['text'].lower() in ('add to home screen', 'add', 'add automatically'), what='Dialog'); time.sleep(2); widget()

extra = []
def spawn(*a):
    p = subprocess.Popen(a, stdout=subprocess.DEVNULL, stderr=open(os.path.join(OUT, 'neben.txt'), 'a')); extra.append(p); return p
def app(): sh(f'am start -n {PKG}/.MainActivity'); time.sleep(2)

def wiim():
    """Abspielen über einen nachgebauten WiiM."""
    wl = lambda: open(os.path.join(NASD, 'wiim.txt')).read().splitlines() if os.path.exists(os.path.join(NASD, 'wiim.txt')) else []
    seen = lambda what, since: [l for l in wl()[since:] if what in l]
    key = lambda n: open(os.path.join(NASD, 'wiim.' + n), 'w').close()
    spawn(sys.executable, os.path.join(HIER, 'wiim.py'), NASD, '10.0.2.2'); time.sleep(2)
    tap(exact('Abspielgerät'), what='Abspielgerät'); check('Suche ohne Treffer sagt es', bool(find(text('Kein Gerät gefunden'), 25))); shot('geraete-leer')
    tap(exact('Adresse eintragen'), what='Adresse'); time.sleep(1); sh('input text 10.0.2.2'); time.sleep(1); tap(exact('Suchen'), what='Suchen')
    ok = bool(find(text('WiiM Wohnzimmer'), 20)); check('WiiM über seine Adresse gefunden', ok); check('… und er antwortet auf die Suche', wait(lambda: seen('GESUCHT', 0), 8)); shot('geraete')
    if not ok: raise RuntimeError('kein WiiM')
    p0 = session(); tap(text('WiiM Wohnzimmer'), what='WiiM wählen')
    check('Lied wandert zum WiiM', wait(lambda: seen('SPIELT', 0), 20), seen('LADE', 0)); check('WiiM bekommt die Datei von der NAS', bool(seen('Datei: 206', 0)))
    check('… an derselben Stelle', wait(lambda: seen('SPRINGT', 0), 12), f'{p0} / {seen("SPRINGT", 0)}'); check('… und kennt den nächsten Titel', wait(lambda: seen('DANACH', 0), 10), seen('DANACH', 0)[:1])
    time.sleep(3); check('App zeigt die Wiedergabe am WiiM', playing() and bool(find(text('Lautstärke WiiM Wohnzimmer'), 8)), session()); shot('wiim-spielt')
    tap(exact('Lauter'), what='Lauter'); check('Lauter in Dreierschritten', wait(lambda: seen('LAUTSTÄRKE 27', 0), 8)); sh('input keyevent 25'); check('Lautstärketaste am Handy steuert den WiiM', wait(lambda: seen('LAUTSTÄRKE 24', 0), 8), seen('LAUTSTÄRKE', 0)); time.sleep(1); shot('lautstaerke')
    sh('input keyevent 4'); time.sleep(1); add_widget(); check('Widget zeigt den WiiM', bool(find(text('läuft am WiiM'), 8))); shot('widget-wiim')
    t1 = session()[2]; i = len(wl()); tap(exact('Weiter'), what='Weiter'); check('Widget: Weiter am WiiM', wait(lambda: seen('SPIELT', i) and session()[2] != t1, 15), session())
    # Handy schläft, der WiiM geht selbst zum nächsten Titel und bekommt den übernächsten
    wait(lambda: seen('DANACH', i), 10); i = len(wl()); t1 = session()[2]; sh('input keyevent 223'); check('Bildschirm aus: WiiM spielt den nächsten Titel', wait(lambda: seen('WEITER von selbst', i), 90)); check('… und die App schickt den übernächsten', wait(lambda: seen('DANACH', i), 20), seen('DANACH', i)); check('… und zeigt den richtigen Titel', wait(lambda: session()[2] != t1, 10), session())
    sh('input keyevent 224'); sh('wm dismiss-keyguard'); time.sleep(1); widget()
    tap(exact('Pause'), what='Pause'); check('Widget: Pause am WiiM', wait(lambda: seen('PAUSE', i), 8) and wait(lambda: not playing(), 8), session())
    tap(exact('Abspielen'), what='Play'); check('Widget: Play am WiiM', wait(lambda: seen('PLAY', i), 8) and wait(playing, 10)); time.sleep(5)
    key('pause'); check('Pause am Gerät selbst kommt in der App an', wait(lambda: not playing(), 20), session()); key('weiter'); check('Weiterspielen am Gerät auch', wait(playing, 30), session())
    i = len(wl()); key('fremd'); check('Spielt der WiiM etwas anderes, hält sich die App heraus', wait(lambda: not playing(), 30) and not seen('STOP', i) and not seen('LADE', i), wl()[i:]); time.sleep(2)
    app()
    if find(exact('Widget hinzufügen'), 3): sh('input keyevent 4'); time.sleep(1)
    tap(exact('Abspielen'), what='Play'); check('… und übernimmt erst auf Wunsch wieder', wait(lambda: seen('SPIELT', i), 15), session()); time.sleep(6)
    i = len(wl()); tap(exact('Abspielgerät'), what='Abspielgerät'); time.sleep(1); p0 = session(); a = len(log()); tap(exact('Dieses Handy'), what='Dieses Handy') if find(exact('Dieses Handy'), 3) else tap(text('Dieses Handy'), what='Dieses Handy')
    check('Zurück am Handy: Musik läuft dort weiter', wait(lambda: audio('zuhause', a) and playing(), 20), f'{p0} -> {session()}'); check('… und der WiiM ist still', wait(lambda: seen('STOP', i) or seen('PAUSE', i), 8), wl()[i:])
    i = len(wl()); tap(text('WiiM Wohnzimmer'), what='WiiM wählen'); check('Noch einmal zum WiiM', wait(lambda: seen('SPIELT', i), 20)); time.sleep(4)
    sh(f'am force-stop {PKG}'); time.sleep(1); app(); check('Nach dem Neustart ist der WiiM noch gewählt', bool(find(text('WiiM Wohnzimmer'), 25))); shot('neustart-wiim')
    i = len(wl()); tap(exact('Abspielen'), what='Play'); check('… und spielt', wait(lambda: seen('SPIELT', i), 20), session()); time.sleep(3)
    key('aus'); check('WiiM vom Netz: Musik ist pausiert wieder am Handy', wait(lambda: not playing(), 90) and wait(lambda: not find(exact('WiiM Wohnzimmer'), 1), 20), session()); time.sleep(1); shot('wiim-weg'); os.remove(os.path.join(NASD, 'wiim.aus'))

def updates():
    """Oberfläche und App erneuern sich aus dem Update-Kanal."""
    import kanal
    K = os.path.join(OUT, 'kanal'); code = lambda: int(re.search(r'versionCode=(\d+)', sh(f'dumpsys package {PKG}')).group(1)); alt = code()
    def anders(w): p = os.path.join(w, 'geraete.js'); t = open(p, encoding='utf-8').read(); open(p, 'w', encoding='utf-8').write(t.replace('<h2>Abspielen auf</h2>', '<h2>Neue Fassung</h2>'))
    def kaputt(w): p = os.path.join(w, 'playlist.js'); open(p, 'a', encoding='utf-8').write("\nthrow new Error('absichtlich');\n")
    kanal.version(K, PLUS, alt + 1); kanal.web(K, anders); spawn(sys.executable, '-m', 'http.server', '4536', '-d', K)
    say(adb('install', '-r', DEBUG, t=180).strip()); app(); check('App meldet das Update', bool(find(text(f'Update 1.{alt + 1} ist da'), 40))); shot('update')
    def neu(): sh(f'am force-stop {PKG}'); time.sleep(1); app(); return bool(find(text('5 Alben'), 40))
    time.sleep(3); neu(); tap(exact('Abspielgerät'), what='Abspielgerät'); check('Neue Oberfläche ist ohne neue APK da', bool(find(exact('Neue Fassung'), 10))); shot('neue-oberflaeche')
    kanal.web(K, kaputt); neu(); time.sleep(6); a, b, c = neu(), neu(), neu(); check('Kaputte Oberfläche: App fängt sich selbst wieder', c, (a, b, c)); shot('kaputt-gefangen')
    tap(exact('Installieren'), 40, 'Installieren'); time.sleep(3); shot('erlaubnis'); check('Android fragt nach der Erlaubnis', PKG not in (sh('dumpsys activity activities | grep -m1 topResumedActivity') or PKG))
    sh(f'appops set {PKG} REQUEST_INSTALL_PACKAGES allow'); sh('input keyevent 4'); time.sleep(2); app(); tap(exact('Installieren'), what='Installieren')
    a = find(lambda a: a['text'].lower() == 'update', 40); shot('update-dialog')
    if a: x, y = mid(a); sh(f'input tap {x} {y}')
    check('App hat sich selbst erneuert', wait(lambda: code() == alt + 1, 60), f'{alt} -> {code()}'); time.sleep(3)
    app(); check('… und startet mit Bibliothek und Einstellungen', bool(find(text('5 Alben'), 40))); shot('nach-update'); kanal.version(K, PLUS, alt + 1); check('… und meldet kein weiteres Update', not find(text('ist da'), 6))

nas = subprocess.Popen([sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), 'nas.py'), NASD, '4534', '4535'], stdout=subprocess.PIPE, text=True, env=dict(os.environ, SECS='60', BREMSE='45000'))
nas.stdout.readline()
try:
    time.sleep(40); sh('settings put global hide_error_dialogs 1; settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0')
    say('Android', sh('getprop ro.build.version.release').strip(), '· WebView', re.search(r'versionName=(\S+)', sh('dumpsys package com.google.android.webview') + 'versionName=?').group(1))
    adb('logcat', '-c'); say(adb('install', '-r', APK, t=180).strip())
    sh(f'am start -n {PKG}/.MainActivity'); time.sleep(4)
    # Der Emulator ist kurz nach dem Start überlastet: warten, bis die Seite wirklich lesbar ist
    if not find(rid('home'), 150): raise RuntimeError('Verbindungsseite erscheint nicht')
    # Zurück ohne Eingabe darf nicht ins Leere führen
    sh('input keyevent 4'); check('Zurück ohne Eingabe: Hinweis statt leerer Seite', bool(find(text('Trage zuerst'), 40))); shot('ohne-verbindung'); tap(exact('Verbindung'), 20, 'Verbindung')
    def fill(f, v):
        for _ in range(6):
            tap(rid(f), 30, 'Feld ' + f); sh('input keyevent 123'); sh('input keyevent ' + ' '.join(['67'] * 45)); sh(f"input text '{v}'"); sh('input keyevent 111'); time.sleep(1)
            a = find(rid(f), 15)
            if a and a['text'] == v: return
        raise RuntimeError('Feld lässt sich nicht ausfüllen: ' + f)
    for f, v in (('home', '10.0.2.2:4534'), ('web', 'http://10.0.2.2:4535'), ('key', 'falscher-schluessel-0000')):
        fill(f, v)
    shot('verbindung'); tap(rid('save'), what='Speichern'); check('Falscher Schlüssel wird erkannt', bool(find(text('passt nicht'), 15))); shot('falscher-schluessel')
    fill('key', KEY)
    tap(rid('save'), what='Speichern')
    ok = bool(find(text('5 Alben'), 60)); check('Bibliothek geladen', ok); time.sleep(3); shot('alben')
    if not ok: raise RuntimeError('ohne Bibliothek hat der Rest keinen Sinn')
    # Abspielen: erstes Cover antippen
    w, h = map(int, re.search(r'(\d+)x(\d+)', sh('wm size')).groups())
    a0 = len(log()); sh(f'input tap {w // 6} {int(h * 0.2)}'); time.sleep(1.5); shot('album')
    tap(exact('Abspielen'), what='Abspielen'); ok = wait(playing, 30); check('Spielt', ok, session())
    if not ok: raise RuntimeError('spielt nicht')
    check('Musik kommt von zuhause', wait(lambda: audio('zuhause', a0), 10) and not audio('unterwegs', a0)); time.sleep(2); shot('spielt')
    # Playlist: vom nächsten Album einen Song und dann das ganze Album anhängen
    sh('input keyevent 4'); time.sleep(1); shot('raster-mit-player'); sh(f'input tap {w // 2} {int(h * 0.2)}'); time.sleep(1.5)
    tap(text('Zur Playlist: Blaue Stunde - Lied 2'), what='Song anhängen'); tap(exact('Album zur Playlist'), what='Album anhängen'); time.sleep(2); sh('input keyevent 4'); time.sleep(1)
    tap(exact('Playlist anzeigen'), what='Playlist öffnen'); time.sleep(1.5); shot('playlist'); check('Playlist zeigt 3 + 1 + 3 Titel', bool(find(text('7 Titel'), 8)), session()); tap(exact('Leeren'), what='Leeren'); time.sleep(1.5); check('Leeren lässt nur den laufenden Titel übrig', bool(find(text('1 Titel'), 8)) and playing(), session()); sh('input keyevent 4'); time.sleep(1)
    if os.environ.get('TEIL') == 'neu': wiim(); updates(); raise Fertig
    # Hintergrund und Benachrichtigung
    sh('input keyevent 3'); time.sleep(6); p1 = session(); time.sleep(3); p2 = session(); check('Spielt im Hintergrund weiter', playing(), p2)
    sh('cmd statusbar expand-notifications'); time.sleep(2); shot('benachrichtigung'); check('Player in der Benachrichtigung', bool(find(lambda a: 'Lied' in a['text'], 8))); sh('cmd statusbar collapse')
    # Widget
    add_widget()
    shot('widget'); a = find(rid('play'), 3); say('       Widget:', re.findall(r'appWidgetMinWidth=\S+|appWidgetM\w+=\S+', sh('dumpsys appwidget'))[:4]); check('Widget zeigt Titel und Pause', bool(find(exact('Pause'), 8)) and bool(find(lambda a: 'Lied' in a['text'], 5)))
    tap(exact('Pause'), what='Pause'); check('Widget: Pause', wait(lambda: not playing(), 8), session()); time.sleep(1); shot('widget-pause')
    tap(exact('Abspielen'), what='Play'); check('Widget: Play', wait(playing, 10), session())
    t1 = session()[2]; tap(exact('Weiter'), what='Weiter'); check('Widget: Weiter', wait(lambda: session()[2] != t1, 10), f'{t1} -> {session()[2]}'); time.sleep(4); shot('widget-weiter')
    # Unterwegs: WLAN aus, mitten im Lied
    t0 = session()[2]; a1 = len(log()); sh('svc wifi disable'); time.sleep(1)
    ok = wait(lambda: audio('unterwegs', a1), 40); first = (audio('unterwegs', a1) or ['-'])[0]; check('WLAN weg: Musik kommt jetzt über die Adresse für unterwegs', ok, first)
    check('… und setzt an derselben Stelle fort', bool(re.search(r'bytes=[1-9]', first)), first)
    time.sleep(3); q1 = session(); time.sleep(4); q2 = session(); check('… und spielt weiter', playing() and q2[1:] != q1[1:], q2); shot('widget-unterwegs')
    check('Widget zeigt „unterwegs“', bool(find(text('über das Internet'), 8)))
    a2 = len(log()); sh('svc wifi enable'); check('WLAN da: Widget zeigt wieder „zuhause“', bool(find(text('aus dem Heimnetz'), 40)))
    sh('true'); tap(exact('Weiter'), what='Weiter'); check('Musik kommt wieder von zuhause', wait(lambda: audio('zuhause', a2), 40)); time.sleep(2); shot('widget-zuhause')
    # NAS-Adresse zuhause fällt aus, während gespielt wird
    a3 = len(log()); open(os.path.join(NASD, 'zuhause.aus'), 'w').close(); check('Adresse zuhause fällt aus: Wechsel nach unterwegs', wait(lambda: audio('unterwegs', a3), 40)); time.sleep(3); check('… spielt weiter', playing(), session())
    # beide weg, dann wieder da
    open(os.path.join(NASD, 'unterwegs.aus'), 'w').close(); t9 = time.time(); leer = wait(lambda: not playing(), 200); s1 = session(); say(f'       beide Adressen weg, nach {time.time() - t9:.0f} s ist der Vorrat leer:', leer, s1); time.sleep(30); shot('widget-ohne-nas')
    os.remove(os.path.join(NASD, 'unterwegs.aus')); check('NAS wieder da: spielt von selbst weiter', wait(playing, 60), session()); os.remove(os.path.join(NASD, 'zuhause.aus'))
    # App wegwischen
    sh('input keyevent 187'); time.sleep(2); sh(f'input swipe {w // 2} {h // 2} {w // 2} 10 120'); time.sleep(3); check('App weggewischt: Musik läuft weiter', playing(), session()); widget()
    # Prozess beendet, Neustart über das Widget
    tap(exact('Pause'), what='Pause'); time.sleep(2); t2 = session(); adb('root'); time.sleep(3); adb('wait-for-device'); sh('input keyevent 3'); time.sleep(12); sh(f'kill -9 $(pidof {PKG})'); time.sleep(3)
    say('       Prozess nach dem Beenden:', sh(f'pidof {PKG}').strip() or 'weg'); widget(); shot('widget-prozess-weg')
    tap(exact('Abspielen'), 15, 'Play'); check('Widget startet die Musik nach dem Beenden neu', wait(playing, 20), f'{t2} -> {session()}'); time.sleep(2)
    sh(f'am start -n {PKG}/.MainActivity'); time.sleep(5); shot('app-neu'); check('App zeigt nach dem Neustart den laufenden Titel', bool(find(lambda a: 'Lied' in a['text'], 10)))
    # Alle Widget-Größen
    say(adb('install', '-r', DEBUG, t=180).strip()); sh(f'am start -n {PKG}/.MainActivity'); time.sleep(4); sh(f'am start -n {PKG}/.WidgetSchau'); time.sleep(9); shot('widget-groessen')
    say(adb('install', '-r', APK, t=180).strip()); gross()
except Fertig: pass
except Exception as e:
    import traceback; say('ABBRUCH', traceback.format_exc()); bad += 1; shot('abbruch')
finally:
    lc = adb('logcat', '-d', '-v', 'time', t=120); open(os.path.join(OUT, 'logcat.txt'), 'w').write(lc)
    # Nur Abstürze der App selbst zählen, nicht die des Testwerkzeugs
    z = lc.splitlines(); crash = [l for i, l in enumerate(z) if ('AndroidRuntime' in l and 'Process: ' + PKG in l) or 'ANR in ' + PKG in l or 'ForegroundServiceDid' in l or ('CONSOLE' in l and 'Uncaught' in l and 'absichtlich' not in l)]
    check('Keine Abstürze', not crash, '\n'.join(crash[:40])); nas.kill(); [x.kill() for x in extra]; open(os.path.join(OUT, 'nas-log.txt'), 'w').write('\n'.join(log()))
say('Fehler:', bad); sys.exit(1 if bad else 0)

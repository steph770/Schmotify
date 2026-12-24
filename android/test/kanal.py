"""Baut den Update-Kanal (Zweig android-apk): kanal.py <Zielordner> <Schmotify.apk> <Versionsnummer> [--kern=<Prüfsumme der App ohne Oberfläche>]
Inhalt: Schmotify.apk, version.json und unter web/ die Oberfläche mit Prüfsummen."""
import hashlib, json, os, shutil, sys
R = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))); A = os.path.join(R, 'android/app/src/main/assets')
sha = lambda p: hashlib.sha256(open(p, 'rb').read()).hexdigest()
def web(ziel, aendern=None):
    w = os.path.join(ziel, 'web'); shutil.rmtree(w, ignore_errors=True); os.makedirs(w)
    t = json.load(open(os.path.join(A, 'teile.json')))
    shutil.copy(os.path.join(R, 'index.html'), w)
    for n in t['teile']: shutil.copy(os.path.join(A, n), w)
    if aendern: aendern(w)
    t['pruefsummen'] = {n: sha(os.path.join(w, n)) for n in ['index.html'] + t['teile']}
    t['stand'] = hashlib.sha256(json.dumps(t, sort_keys=True).encode()).hexdigest()[:16]
    json.dump(t, open(os.path.join(w, 'teile.json'), 'w'), indent=1)
def version(ziel, apk, code, kern=''):
    os.makedirs(ziel, exist_ok=True); shutil.copy(apk, os.path.join(ziel, 'Schmotify.apk'))
    json.dump({'code': code, 'name': f'1.{code}', 'size': os.path.getsize(apk), 'sha256': sha(apk), 'kern': kern}, open(os.path.join(ziel, 'version.json'), 'w'), indent=1)
if __name__ == '__main__':
    z, apk, code = sys.argv[1:4]; kern = next((a[7:] for a in sys.argv if a.startswith('--kern=')), '')
    version(z, apk, int(code), kern); web(z)

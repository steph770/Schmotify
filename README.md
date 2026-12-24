# Schmotify

Albumcover-Wand für die eigene Musiksammlung. Die App zeigt nur Alben als Cover-Raster, mit frei wählbarer Spaltenzahl (auch per Zwei-Finger-Zoom) und Filtern nach Genre, Jahr und Artist.

Die Bibliothek (Tags und verkleinerte Cover) liest ein PC-Programm (`indexer.html`) einmal aus und packt sie in eine Bibliotheksdatei `schmotify-bibliothek.pwb`. Die App speichert die Cover am Handy und holt nur noch die Musik. Musikquelle ist die eigene NAS, die pCloud-Variante gibt es weiterhin als zweite Quelle. Beide nutzen dieselbe Bibliotheksdatei.

## NAS (empfohlen)

Ein kleiner nginx-Container auf der NAS liefert die App aus (von GitHub Pages durchgereicht) und unter `/musik/` die Musikdateien direkt aus dem Musikordner, nur lesend. Es läuft kein Musikserver mit, die NAS wird kaum belastet. Zugriff auf die Musik gibt es nur mit einem Schlüssel.

- zuhause: `http://<NAS>:4534`
- unterwegs: `https://musik.<domain>` (Reverse-Proxy auf Port 4534)

### Einrichtung
1. Auf der NAS den Ordner `docker/schmotify` anlegen und `nas/schmotify.conf.template` hineinlegen.
2. Im Container Manager ein Projekt `schmotify` mit Pfad `/volume1/docker/schmotify` anlegen, als Compose-Datei `nas/docker-compose.yml`. Dort bei `SCHMOTIFY_KEY` einen eigenen Schlüssel eintragen (mindestens 16 Zeichen, nur a-z, A-Z, 0-9 und Bindestrich) und den Musikordner prüfen.
3. Indexer am PC über den Musikordner laufen lassen (siehe unten, Schritt 3) und `schmotify-bibliothek.pwb` direkt in den Musikordner speichern, sodass sie auf der NAS landet.
4. Schmotify über die Adresse der NAS öffnen, als App installieren, unter Einstellungen → NAS den Schlüssel eintragen. Die Bibliothek lädt von selbst.

### Neue Alben
Indexer erneut laufen lassen und die neue `.pwb` wieder in den Musikordner legen. Schmotify prüft beim Öffnen, ob die Datei auf der NAS neuer ist. Zuhause (http) lädt es sie von selbst, unterwegs gibt es einen Hinweis und den Knopf „Von der NAS laden“.

### Hinweise
- Die Pfade in der Bibliotheksdatei sind relativ zum gewählten Musikordner. Der Ordner auf der NAS muss gleich aufgebaut sein.
- Die Dateien gehen in Originalqualität raus, es wird nichts umgerechnet. FLAC braucht unterwegs etwa fünfmal so viel Datenvolumen wie MP3.
- Der Schlüssel steht im Link jeder Musikdatei (`?k=…`), deshalb nur über https von außen zugreifen.

## pCloud-Variante: Einrichtung (einmalig)

### 1. Auf GitHub Pages stellen
1. Neues Repository anlegen, z. B. `schmotify`.
2. Alle Dateien aus diesem Ordner hochladen.
3. Settings → Pages → Branch `main`, Ordner `/ (root)` → Save.
4. Nach ca. 1 Minute läuft die App unter `https://<github-name>.github.io/schmotify/`.

### 2. pCloud-App registrieren
Die App braucht eine eigene „Client-ID“, damit du dich mit dem offiziellen pCloud-Login anmelden kannst. Dein Passwort sieht die App dabei nie.
1. Im Browser bei pCloud anmelden und https://docs.pcloud.com/my_apps/ öffnen.
2. Neue App anlegen, Name z. B. „Schmotify“, Zugriff auf deine Dateien erlauben (Lesen reicht).
3. Bei **Redirect URIs** genau die Adresse eintragen, die die Schmotify unter Einstellungen → pCloud anzeigt (z. B. `https://<github-name>.github.io/schmotify/`).
4. Die **Client-ID** kopieren.

### 3. Bibliothek am PC einlesen
1. Am PC in Chrome oder Edge `https://<github-name>.github.io/schmotify/indexer.html` öffnen.
2. Den Musikordner über das pCloud-Laufwerk wählen (z. B. `P:\Musik`). Der Pfad in pCloud (`/Musik`) wird vorgeschlagen, bitte prüfen.
3. Zuerst den **Probelauf** machen: Er zeigt nach den ersten 400 Titeln, ob Cover in den Musikdateien stecken oder als `folder.jpg` daneben liegen.
4. Dann komplett einlesen. Bei ca. 500 GB über das pCloud-Laufwerk kann das eine bis mehrere Stunden dauern, weil von jeder Datei der Anfang geladen wird.
5. Die Datei `schmotify-bibliothek.pwb` in den pCloud-Musikordner speichern.

### 4. Am Handy
1. Die App-Adresse in Chrome öffnen → Menü → „App installieren“ bzw. „Zum Startbildschirm hinzufügen“.
2. Einstellungen (⋮) → Client-ID eintragen → „Mit pCloud verbinden“.
3. „Aus pCloud laden“ tippen. Falls das blockiert wird: die `.pwb`-Datei in der pCloud-App aufs Handy laden und „Datei wählen …“ nehmen.

### 5. Vermittler bei Cloudflare (nötig zum Abspielen)
pCloud erlaubt Web-Apps nicht, Musik-Links abzurufen, und bindet jeden Link an die IP-Adresse, die ihn angefordert hat. Ein kleiner, kostenloser Cloudflare Worker holt deshalb den Link und reicht die Musik direkt weiter.
1. Auf https://dash.cloudflare.com ein kostenloses Konto anlegen.
2. **Workers & Pages** → **Create** → **Create Worker** (Vorlage „Hello World“), Name `schmotify` → **Deploy**.
3. **Edit code** → den gesamten Inhalt durch `worker.js` aus diesem Repo ersetzen → **Deploy**.
4. Die Adresse des Workers kopieren (z. B. `https://schmotify.DEINNAME.workers.dev`).
5. In Schmotify unter Einstellungen → pCloud bei „Vermittler“ einfügen → **Vermittler testen** sollte „läuft ✓“ zeigen.

Der Worker speichert nichts. Dein pCloud-Zugang wird bei jedem Abruf mitgeschickt und nur an pCloud weitergegeben.

## Bedienung
- **Zwei Finger** auf dem Raster: Spalten mehr oder weniger (1 bis 12). Alternativ die beiden Raster-Knöpfe oben.
- **Filter-Knopf** (links oben): Sortierung, Genre, Jahrzehnt bzw. Jahr von/bis, Artist. Aktive Filter erscheinen als Chips und lassen sich mit × entfernen.
- **Lupe**: Suche nach Album oder Artist.
- **Cover antippen**: Albumansicht mit Titelliste. Artist, Jahr und Genre dort antippen filtert direkt danach.
- Steuerung beim Abspielen: Mini-Player unten, Benachrichtigung und Sperrbildschirm (Media Session), Kopfhörertasten.
- Einstellungen: Abstand zwischen Covern, Titel auf den Covern, runde Ecken, Vollbild.

## Bibliothek aktualisieren
Nach neuen Alben den Indexer erneut laufen lassen und die neue `.pwb` in den Musikordner legen. Mit der NAS als Quelle merkt die App das von selbst, bei pCloud unter Einstellungen neu laden.

## Grenzen
- Formate: MP3, FLAC, M4A (AAC), OGG/Opus und WAV. WMA, Musepack (MPC), APE und Apple Lossless (ALAC) spielt Chrome am Handy nicht ab. Der Indexer zählt sie und überspringt sie. Tags aus JRiver-Begleitdateien (`*_JRSidecar.xml`) werden mitgelesen.
- Kein Homescreen-Widget (geht mit Web-Apps nicht), Steuerung über Benachrichtigung und Sperrbildschirm.
- Musik wird gestreamt, unterwegs fallen also mobile Daten an.

## Dateien
- `index.html` - die App
- `indexer.html` - Bibliothek einlesen (am PC)
- `worker.js` - Vermittler für Cloudflare Workers (nur pCloud)
- `nas/` - Webserver-Container für die NAS (Compose-Datei und nginx-Vorlage)
- `sw.js`, `manifest.webmanifest`, `icon-*.png` - Installation als App und Offline-Start
- `manifest-mobil.webmanifest`, `icon-mobil-*.png` - Symbol mit Globus für den Zugang von unterwegs (https)

## Android-App

Im Ordner `android/` liegt eine kleine Android-App, die diese Web-App einpackt und das Abspielen übernimmt. Sie bringt ein Player-Widget (5 x 1 Kacheln, in der Größe veränderbar), spielt auch bei weggewischter Oberfläche weiter und wählt die Adresse der NAS von selbst: im Heimnetz die eine, unterwegs die andere, auch mitten im Lied. Dazu kommt eine einfache Playlist, an die sich Songs und Alben anhängen lassen.

- **Einrichten:** APK installieren, Adresse zuhause (`http://<NAS>:4534`), Adresse unterwegs (`https://musik.<domain>`) und Schlüssel eintragen. Die Angaben bleiben am Handy.
- **WiiM und andere Netzwerkplayer:** Das Lautsprecher-Symbol zeigt die Geräte im WLAN (UPnP). Der Player holt jedes Lied selbst von der NAS, das Handy schickt nur Links und Befehle. Die Lautstärke geht nur schrittweise.
- **Updates:** Der Zweig `android-apk` ist der Update-Kanal. Er enthält die letzte geprüfte APK, `version.json` und unter `web/` die Oberfläche. Die Oberfläche samt Playlist erneuert sich von selbst, für eine neue APK zeigt die App einen Hinweis und installiert sie auf Tipp.
- **Bauen:** GitHub Actions (`.github/workflows/android.yml`) baut bei jeder Änderung, prüft auf einem Emulator mit nachgebauter NAS und nachgebautem WiiM und veröffentlicht nur, wenn alles klappt. Ändert sich nur die Oberfläche, bleibt die Versionsnummer der APK gleich.
- **Aufbau:** `index.html` bleibt unverändert die Web-App. Die Teile aus `android/app/src/main/assets/teile.json` werden vor der Zeile `(async function init() {` eingesetzt, diese Zeile muss also bleiben. Braucht ein Teil eine neue Funktion der App, muss die Zahl `api` dort und `API` in `android/app/build.gradle` steigen, sonst bekämen ältere Apps eine Oberfläche, die sie nicht bedienen können.
- **Signatur:** Der Schlüssel `android/app/schmotify.keystore` liegt offen im Repo, damit sich jede neue APK über die alte installieren lässt. Installiere deshalb nur APKs aus diesem Repo.

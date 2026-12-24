#!/bin/bash
# Legt App und Oberfläche in den Zweig android-apk, von dort holen sich die Handys ihre Updates.
# Hat sich nur die Oberfläche geändert, bleibt die bisherige APK samt Versionsnummer, damit niemand unnötig installieren muss.
set -e
kern=$(git ls-tree -r HEAD android/app android/build.gradle android/settings.gradle android/gradle.properties | grep -v 'src/main/assets/\|src/debug/' | sha256sum | cut -c1-16)
apk=aus/Schmotify.apk; code=$GITHUB_RUN_NUMBER
if git fetch -q --depth=1 origin android-apk && git show FETCH_HEAD:version.json > /tmp/alt.json 2>/dev/null && [ "$(python3 -c "import json;print(json.load(open('/tmp/alt.json'))['kern'])")" = "$kern" ]; then
  git show FETCH_HEAD:Schmotify.apk > /tmp/Schmotify.apk; apk=/tmp/Schmotify.apk; code=$(python3 -c "import json;print(json.load(open('/tmp/alt.json'))['code'])"); echo "App unverändert, es bleibt bei 1.$code"
fi
python3 android/test/kanal.py kanal "$apk" "$code" "--kern=$kern"
bash android/test/ablegen.sh android-apk kanal/*
# Arbeitszweige aufräumen
for z in android-app android-pruefung; do git push -q "https://x-access-token:$GH_TOKEN@github.com/$GITHUB_REPOSITORY.git" --delete $z 2>/dev/null || true; done

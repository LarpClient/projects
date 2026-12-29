#!/bin/sh
# Test protokołu na komputerze (bez Androida).
set -eu
cd "$(dirname "$0")"
OUT=$(mktemp -d)
# apt install libandroid-json-org-java (albo JSON_JAR=/sciezka/do/org.json.jar)
JSON=${JSON_JAR:-/usr/share/java/json-android.jar}
javac -nowarn -encoding utf-8 -cp "$JSON" -d "$OUT" android/util/Base64.java ProtocolTest.java \
    ../src/pl/larp/pilottv/SamsungTv.java ../src/pl/larp/pilottv/MiniWebSocket.java \
    ../src/pl/larp/pilottv/YouTubeLounge.java ../src/pl/larp/pilottv/SponsorBlock.java \
    ../src/pl/larp/pilottv/Apps.java LoungeTest.java
python3 fake_tv.py "$OUT:$JSON"
python3 fake_youtube.py "$OUT:$JSON"
rm -rf "$OUT"

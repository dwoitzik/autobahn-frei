# Autobahn frei

**Android-App, die dir zeigt und sagt, wie lange die Autobahn noch ohne Tempolimit ist. Mit Kachel in Android Auto.**

[![Tests](https://github.com/dwoitzik/autobahn-frei/actions/workflows/ci.yml/badge.svg)](https://github.com/dwoitzik/autobahn-frei/actions/workflows/ci.yml)
[![Kartendaten](https://github.com/dwoitzik/autobahn-frei/actions/workflows/data.yml/badge.svg)](https://github.com/dwoitzik/autobahn-frei/actions/workflows/data.yml)

> „Frei für 14 Kilometer“ … „Gleich 120“

Du startest die App, steckst das Handy weg und fährst. Sie läuft mit ausgeschaltetem Display und stellt Musik nur für die Ansage kurz leiser.

**[APK herunterladen](https://github.com/dwoitzik/autobahn-frei/releases/latest)** (ab Android 10, kostenlos, ohne Werbung, ohne Konto)

## Was sie kann

- Alle deutschen Autobahnen in beiden Richtungen, Kartendaten offline in der App
- Ansage am Anfang eines freien Abschnitts ab 3 km und 2 km vor dem Ende
- Limits mit Uhrzeit, zum Beispiel 130 von 6 bis 20 Uhr: es zählt die Zeit, zu der du dort ankommst
- Baustellen live von der Autobahn GmbH, auch wenn sie ein bestehendes Limit weiter senken
- Läuft los, sobald du sie öffnest, oder ganz von selbst, wenn sich das Handy per Bluetooth mit deinem Auto verbindet, und endet beim Trennen
- **Android Auto:** Kachel mit Verkehrszeichen neben Karte und Musik, zählt die Kilometer live herunter. Bei Tempolimit oder dynamischer Anzeige steht dort, wann es wieder frei wird: „120, in 4 km frei“. Nur einmal pro Fahrt gibt es einmal eine Einblendung über der Karte, die verlangt Android Auto
- Abseits der Autobahn bleibt sie still und unsichtbar, bis auf den Eintrag in den Benachrichtigungen, den Android vorschreibt
- Über 135 km/h wird das Zeichen zum Regenbogen, nur zum Spaß
- **Art der Ansage wählbar:** nur Anzeige, Anzeige und Sprache, oder nur Sprache
- **Route aus Google Maps:** fährst du vorher ab, zählt sie nur bis zur Abfahrt
- **Blitzer.de Plus:** zeigt dessen Warnungen auf Wunsch in derselben Kachel
- Schließt sich selbst, wenn Android Auto oder das Bluetooth deines Autos getrennt wird
- Widget für den Startbildschirm und Benachrichtigung zum Umschalten und Beenden
- Stimme wählbar: die des Handys oder drei mitgelieferte
- Sparsam: weit weg von jeder Autobahn fragt sie den Standort nur alle 10 bis 60 Sekunden ab
- Neue Kartendaten holt sie sich beim Start selbst, rund 2 MB und nur bei Änderungen

## Was du wissen musst

**Es gelten immer die Verkehrszeichen, nie die App.** Die Limits stammen aus OpenStreetMap und können falsch oder veraltet sein.

- Dynamische Anzeigen und unbekannte Abschnitte werden nie als frei angesagt. Die Kachel zeigt dort „Anzeige gilt“ oder „Limit unbekannt“.
- **Limits bei Nässe sagt die App nicht an.** Solche Abschnitte zählen als frei.
- Wochentage werden ignoriert: ein Limit „Mo-Fr“ gilt in der App täglich.
- Ohne Internet fehlen neue Baustellen. Baustellen neben der Fahrbahn, bei denen alle Spuren samt Standstreifen offen sind und kein Limit genannt ist, zählen nicht.
- Route und Blitzer-Warnungen liest die App aus den Benachrichtigungen von Google Maps und Blitzer.de Plus. Ändern die ihren Text, fällt das aus, bis die App angepasst ist.
- **Blitzer-Warnungen darfst du als Fahrer in Deutschland während der Fahrt nicht benutzen** (§ 23 Abs. 1c StVO). Die Funktion ist deshalb ab Werk aus.
- Die App ist neu und bisher vor allem mit simulierten Fahrten getestet.
- Richtgeschwindigkeit bleibt 130 km/h.

## Installieren

1. Auf dem Handy die [neueste Version](https://github.com/dwoitzik/autobahn-frei/releases/latest) öffnen und die Datei `autobahn-frei.apk` laden.
2. Datei öffnen und die Installation aus dieser Quelle erlauben.
3. App öffnen, „Ansage testen“ drücken. Kommt nichts, in den Android-Einstellungen eine deutsche Sprachausgabe installieren.
4. Den genauen Standort erlauben. Die App läuft dann bei jedem Öffnen sofort los.
5. Optional „Mit dem Auto starten“ drücken, dein Auto wählen und beim Standort „Immer zulassen“ einstellen.
6. Für Android Auto: in dessen Einstellungen zehnmal auf die Version tippen, dann unter „Entwicklereinstellungen“ die Option „Unbekannte Quellen“ einschalten. Sonst zeigt Android Auto nur Apps aus dem Play Store.
7. Wer beim Fahren „Bitte nicht stören“ nutzt, drückt in der App „Auch bei "Bitte nicht stören" anzeigen“ und erlaubt es dort. Ohne das bleibt die Kachel weg, solange „Bitte nicht stören“ an ist. Wer Schritt 8 macht, braucht es nicht.

8. Optional „Route aus Google Maps beachten“ und „Warnungen von Blitzer.de übernehmen“ drücken und den Zugriff auf Benachrichtigungen erlauben. In Blitzer.de Plus muss „Benachrichtigungen für Warnungen“ an sein. Sperrt Android den Zugriff, erst in den App-Infos oben rechts „Eingeschränkte Einstellungen zulassen“ wählen.

### Stimmen

Die mitgelieferten Stimmen sind künstlich und mit [Qwen3-TTS](https://github.com/QwenLM/Qwen3-TTS) (Apache 2.0) nach einer Beschreibung erzeugt, keine echte Person wurde kopiert. Jede Aufnahme ist per Spracherkennung geprüft (`tools/voices.py`).

## Datenschutz

Dein Standort verlässt das Handy nicht. Die App fragt nur zwei Dinge aus dem Netz ab: bei GitHub, ob es neue Kartendaten gibt, und bei der Autobahn GmbH die Baustellen der Autobahn, auf der du gerade bist (zum Beispiel „A7“). Aufgezeichnet wird nichts, außer du schaltest „Diagnose“ ein. Dann speichert die App jede Fahrt auf dem Handy, bis du sie selbst teilst oder löschst. Der Zugriff auf Benachrichtigungen ist freiwillig: Android erlaubt ihn nur für alle Apps auf einmal, ausgewertet werden aber nur Google Maps und Blitzer.de Plus, gespeichert wird davon nur mit Diagnose etwas, und zwar die Anweisungen von Google Maps auf der Autobahn.

## Limit falsch?

Am besten direkt in [OpenStreetMap](https://www.openstreetmap.org) korrigieren, dann hat es am nächsten Tag jeder. Oder [hier melden](https://github.com/dwoitzik/autobahn-frei/issues/new/choose).

Alle Abschnitte zum Nachlesen: [sections.md](https://github.com/dwoitzik/autobahn-frei/releases/download/data/sections.md)

## Wie es funktioniert

Einmal am Tag lädt GitHub Actions Autobahnen, Rampen und Schilder aus OpenStreetMap und baut daraus eine kompakte Datei. Sie wird nur veröffentlicht, wenn alles plausibel ist und simulierte Fahrten über das ganze Netz die richtigen Ansagen liefern. Gesperrt, also nie als frei angesagt, wird unter anderem:

- bis zu 2 km ab einem eingetragenen Verkehrsschild, das dem Limit der Straße widerspricht (Schilder unter 80 an Ausfahrten zählen nicht, die gelten der Abfahrt)
- ein kurzes „freies“ Stück zwischen zwei Abschnitten mit dynamischer Anzeige

| Pfad | Inhalt |
|---|---|
| `core/` | Kartendaten, Zuordnung zur Fahrbahn, Ansagen, Baustellen. Reines Kotlin, ohne Android testbar |
| `app/` | Dienst mit GPS, Sprachausgabe, Fahrtenlog, Kartenupdate |
| `tools/fetch_geofabrik.sh` | lädt die Rohdaten täglich aus dem OpenStreetMap-Auszug von Geofabrik |
| `tools/fetch.py` | dasselbe über Overpass, kleiner und ohne Zusatzprogramme |
| `tools/build.py` | prüft die Limits, schreibt die Kartendatei und die lesbare Liste |

Getestet wird jede Autobahn in beiden Richtungen, jedes Autobahnkreuz, und dazu 15.000 zufällige Fahrten mit Stau, Stillstand, Funklöchern, springendem GPS, plötzlichen Baustellen und geänderten Routen.

### Selbst bauen

JDK 17 und Android SDK nötig:

```bash
./gradlew :core:test :app:assembleDebug
```

Kartendaten neu bauen:

```bash
python3 tools/fetch.py
python3 tools/build.py roads.bin.gz
cp roads.bin.gz app/src/main/assets/roads.bin
```

### Echte Fahrt als Test

In der App „Diagnose“ einschalten, fahren, dann „Letzte Fahrt teilen“ (oder alle per USB: `adb pull /sdcard/Android/data/de.woitzik.autobahnfrei/files/drives`) und die Datei nach `core/src/test/resources/drives/` legen. Die `A`-Zeilen sind die erwarteten Ansagen. War eine falsch, dort korrigieren: der Test schlägt fehl, bis die App es richtig macht. Vor dem Veröffentlichen Anfang und Ende der Fahrt herauskürzen.

## Lizenz

Code: [MIT](LICENSE). Kartendaten: © [OpenStreetMap-Mitwirkende](https://www.openstreetmap.org/copyright), [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Baustellen: Autobahn GmbH des Bundes. Dieses Projekt gehört nicht zur Autobahn GmbH oder zu OpenStreetMap.

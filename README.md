# Autobahn frei

**Android-App, die dir per Sprache sagt, wie lange die Autobahn noch ohne Tempolimit ist.**

[![Tests](https://github.com/dwoitzik/autobahn-frei/actions/workflows/ci.yml/badge.svg)](https://github.com/dwoitzik/autobahn-frei/actions/workflows/ci.yml)
[![Kartendaten](https://github.com/dwoitzik/autobahn-frei/actions/workflows/data.yml/badge.svg)](https://github.com/dwoitzik/autobahn-frei/actions/workflows/data.yml)

> „Frei für 14 Kilometer“ … „Gleich 120“

Du startest die App, steckst das Handy weg und fährst. Sie läuft mit ausgeschaltetem Display und stellt Musik nur für die Ansage kurz leiser.

**[APK herunterladen](https://github.com/dwoitzik/autobahn-frei/releases/latest)** (ab Android 10, kostenlos, ohne Werbung, ohne Konto)

## Was sie kann

- Alle deutschen Autobahnen in beiden Richtungen, Kartendaten offline in der App
- Ansage am Anfang eines freien Abschnitts ab 3 km und 2 km vor dem Ende
- Limits mit Uhrzeit, zum Beispiel 130 von 6 bis 20 Uhr: es zählt die Zeit, zu der du dort ankommst
- Baustellen live von der Autobahn GmbH
- Läuft los, sobald du sie öffnest, oder ganz von selbst, wenn sich das Handy per Bluetooth mit deinem Auto verbindet, und endet beim Trennen
- Neue Kartendaten holt sie sich beim Start selbst, rund 2 MB und nur bei Änderungen

## Was du wissen musst

**Es gelten immer die Verkehrszeichen, nie die App.** Die Limits stammen aus OpenStreetMap und können falsch oder veraltet sein.

- Dynamische Anzeigen und unbekannte Abschnitte werden nie als frei angesagt.
- **Limits bei Nässe sagt die App nicht an.** Solche Abschnitte zählen als frei.
- Wochentage werden ignoriert: ein Limit „Mo-Fr“ gilt in der App täglich.
- Ohne Internet fehlen neue Baustellen.
- Die App ist neu und bisher vor allem mit simulierten Fahrten getestet.
- Richtgeschwindigkeit bleibt 130 km/h.

## Installieren

1. Auf dem Handy die [neueste Version](https://github.com/dwoitzik/autobahn-frei/releases/latest) öffnen und die Datei `autobahn-frei.apk` laden.
2. Datei öffnen und die Installation aus dieser Quelle erlauben.
3. App öffnen, „Ansage testen“ drücken. Kommt nichts, in den Android-Einstellungen eine deutsche Sprachausgabe installieren.
4. Den genauen Standort erlauben. Die App läuft dann bei jedem Öffnen sofort los.
5. Optional „Mit dem Auto starten“ drücken, dein Auto wählen und beim Standort „Immer zulassen“ einstellen.

## Datenschutz

Dein Standort verlässt das Handy nicht. Die App fragt nur zwei Dinge aus dem Netz ab: bei GitHub, ob es neue Kartendaten gibt, und bei der Autobahn GmbH die Baustellen der Autobahn, auf der du gerade bist (zum Beispiel „A7“). Jede Fahrt wird nur auf dem Handy aufgezeichnet, bis du sie selbst teilst.

## Limit falsch?

Am besten direkt in [OpenStreetMap](https://www.openstreetmap.org) korrigieren, dann hat es am nächsten Tag jeder. Oder [hier melden](https://github.com/dwoitzik/autobahn-frei/issues/new/choose).

Alle Abschnitte zum Nachlesen: [sections.md](https://github.com/dwoitzik/autobahn-frei/releases/download/data/sections.md)

## Wie es funktioniert

Einmal am Tag lädt GitHub Actions Autobahnen, Rampen und Schilder aus OpenStreetMap und baut daraus eine kompakte Datei. Sie wird nur veröffentlicht, wenn alles plausibel ist und simulierte Fahrten über das ganze Netz die richtigen Ansagen liefern. Gesperrt, also nie als frei angesagt, wird unter anderem:

- wo ein eingetragenes Verkehrsschild dem Limit der Straße widerspricht
- ein kurzes „freies“ Stück zwischen zwei Abschnitten mit dynamischer Anzeige

| Pfad | Inhalt |
|---|---|
| `core/` | Kartendaten, Zuordnung zur Fahrbahn, Ansagen, Baustellen. Reines Kotlin, ohne Android testbar |
| `app/` | Dienst mit GPS, Sprachausgabe, Fahrtenlog, Kartenupdate |
| `tools/fetch_geofabrik.sh` | lädt die Rohdaten täglich aus dem OpenStreetMap-Auszug von Geofabrik |
| `tools/fetch.py` | dasselbe über Overpass, kleiner und ohne Zusatzprogramme |
| `tools/build.py` | prüft die Limits, schreibt die Kartendatei und die lesbare Liste |

Getestet wird mit verrauschtem GPS, Signalverlust, Ausfahrten und Autobahnkreuzen.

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

In der App „Letzte Fahrt teilen“ und die Datei nach `core/src/test/resources/drives/` legen. Die `A`-Zeilen sind die erwarteten Ansagen. War eine falsch, dort korrigieren: der Test schlägt fehl, bis die App es richtig macht. Vor dem Veröffentlichen Anfang und Ende der Fahrt herauskürzen.

## Lizenz

Code: [MIT](LICENSE). Kartendaten: © [OpenStreetMap-Mitwirkende](https://www.openstreetmap.org/copyright), [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Baustellen: Autobahn GmbH des Bundes. Dieses Projekt gehört nicht zur Autobahn GmbH oder zu OpenStreetMap.

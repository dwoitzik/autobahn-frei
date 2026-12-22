#!/usr/bin/env bash
# Takes motorways, ramps and speed signs from the daily Geofabrik extract of Germany. Same output as fetch.py,
# but without the public Overpass servers, which throttle shared addresses. Needs osmium-tool, about 6 GB of disk.
set -euo pipefail
out=${1:-data/raw}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$out"
curl -fsSL --retry 5 -o "$tmp/de.pbf" https://download.geofabrik.de/europe/germany-latest.osm.pbf
osmium tags-filter "$tmp/de.pbf" w/highway=motorway,motorway_link n/traffic_sign -o "$tmp/roads.pbf"
# The extract reaches a little across the border, so cut it at the real one (relation 51477).
osmium getid -r "$tmp/de.pbf" r51477 -o "$tmp/border.pbf"
osmium export --geometry-types=polygon "$tmp/border.pbf" -o "$tmp/border.geojson"
python3 -I - "$tmp/border.geojson" <<'P'
import json, sys
d = json.load(open(sys.argv[1]))
d["features"] = [f for f in d["features"] if f["properties"].get("ISO3166-1") == "DE" or f["properties"].get("ISO3166-1:alpha2") == "DE"]
assert len(d["features"]) == 1, "border of Germany not found"
json.dump(d, open(sys.argv[1], "w"))
P
osmium extract -p "$tmp/border.geojson" --strategy=complete_ways "$tmp/roads.pbf" -o "$tmp/cut.pbf"
osmium cat "$tmp/cut.pbf" -f opl,locations_on_ways=false -o "$tmp/cut.opl"
python3 -I "$(dirname "$0")/opl_to_json.py" "$tmp/cut.opl" "$out/germany.json.gz"

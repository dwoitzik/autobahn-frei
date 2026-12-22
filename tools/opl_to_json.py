"""Convert an OPL file (osmium text format) to the JSON that build.py reads."""
import gzip, json, re, sys


def text(s):
    return re.sub(r"%([0-9a-fA-F]+)%", lambda m: chr(int(m.group(1), 16)), s)


pos, res = {}, []
for line in open(sys.argv[1], encoding="utf-8"):
    f = {p[0]: p[1:] for p in line.rstrip("\n").split(" ")}
    kind = line[0]
    if kind not in "nw":
        continue
    # The first field is the id; a way also has an N field, never an n field.
    tags = dict(map(text, t.split("=", 1)) for t in f.get("T", "").split(",") if t)
    if kind == "n":
        if not f.get("x"):
            continue
        lat, lon = float(f["y"]), float(f["x"])
        pos[int(f["n"])] = (lat, lon)
        if re.search("274|278|282", tags.get("traffic_sign", "")):
            res.append({"type": "node", "id": int(f["n"]), "lat": lat, "lon": lon, "tags": tags})
    elif tags.get("highway") in ("motorway", "motorway_link"):
        nodes = [int(re.match(r"n(\d+)", n).group(1)) for n in f["N"].split(",")]
        nodes = [n for n in nodes if n in pos]
        res.append({"type": "way", "id": int(f["w"]), "nodes": nodes, "tags": tags,
                    "geometry": [{"lat": pos[n][0], "lon": pos[n][1]} for n in nodes]})
ways = sum(e["type"] == "way" for e in res)
print("%d ways, %d signs" % (ways, len(res) - ways))
if ways < 50000:
    raise SystemExit("too few ways")
with gzip.open(sys.argv[2], "wt") as f:
    json.dump({"elements": res}, f)

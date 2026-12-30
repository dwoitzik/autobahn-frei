"""Turn raw Overpass data into the compact road file used by the app.

usage: build.py [--ref "A 7"] [--previous old.bin.gz] [--raw data/raw] OUT.bin.gz

Next to OUT a report (.md) lists every section and every tag that failed a plausibility check.

File format (gzip, big endian, see RoadData.kt):
  "ABF2", int yyyymmdd, int chainCount, chains, int otherCount, others
  chain:  UTF ref, UTF direction, int n, n * (int lat e6, int lon e6, int metres), int m, m * (int endMetre, byte kind, short limit,
          short from, short to)     minutes of the day for time-dependent limits, -1 = always
  other:  int n, n * (int lat e6, int lon e6)      ramps and motorways that belong to no chain
"""
import argparse, collections, datetime, glob, gzip, io, json, math, os, re, struct, sys

FREE, LIMIT, DYNAMIC, UNKNOWN, TIMED = range(5)
NAMES = ["frei", "Limit", "dynamisch", "unbekannt", "zeitabhängig"]
MIN_FREE = 3000
MIN_CHAIN = 3000
GAP = 3000
SIGN_REACH = 2000  # metres of free road that one contradicting speed sign can block
RAMP_ZONE = 700    # metres around an exit where low limits are meant for the ramp


def dist(a, b):
    p = math.pi / 180
    return 6371008.8 * math.hypot((b[1] - a[1]) * p * math.cos((a[0] + b[0]) / 2 * p), (b[0] - a[0]) * p)


def heading(a, b):
    return math.degrees(math.atan2((b[1] - a[1]) * math.cos(math.radians(a[0])), b[0] - a[0]))


def angle(x, y):
    return abs((x - y + 180) % 360 - 180)


def turn(w, v):
    return angle(heading(*v["pts"][:2]), heading(*w["pts"][-2:]))


def refs(tags):
    found = re.findall(r"A ?(\d+)(?![\d])", tags.get("ref", ""))
    return {"A " + n for n in found}


def window(cond):
    """Minutes of the day (from, to) in which a condition may apply; (-1, -1) when it cannot be read safely.

    Weekdays are ignored, so the limit counts on every day. to < from means past midnight.
    """
    m = re.fullmatch(r"\s*\d+\s*@\s*\(?\s*(?:(?:Mo|Tu|We|Th|Fr|Sa|Su)(?:-(?:Mo|Tu|We|Th|Fr|Sa|Su))?\s+)?"
                     r"(\d\d?):(\d\d)\s*-\s*(\d\d?):(\d\d)(?:\s*,\s*(\d\d?):(\d\d)\s*-\s*(\d\d?):(\d\d))?\s*\)?\s*", cond)
    if not m:
        return -1, -1
    v = [int(x) for x in m.groups() if x is not None]
    v = [v[i] * 60 + v[i + 1] for i in range(0, len(v), 2)]
    if len(v) == 4:
        if v[0] or v[3] != 1440:
            return -1, -1
        v = [v[2], v[1]]
    return (v[0], v[1]) if v[0] != v[1] else (-1, -1)


def classify(t):
    """Only FREE may ever be announced as free. Limits that apply only when wet count as free."""
    ms = t.get("maxspeed")
    if t.get("maxspeed:variable", "no") != "no" or ms in ("signals", "variable"):
        return DYNAMIC, 0
    if ms is None:
        return UNKNOWN, 0
    if ms != "none":
        return (LIMIT, int(ms)) if ms.isdigit() else (UNKNOWN, 0)
    if t.get("maxspeed:lanes") and not re.search("none", t["maxspeed:lanes"]):
        return UNKNOWN, 0
    conds = [c for c in t.get("maxspeed:conditional", "").split(";")
             if c.strip() and not re.search(r"@\s*\(?\s*wet\s*\)?\s*$", c)]
    if conds:
        m = re.match(r"\s*(\d+)", conds[0])
        return TIMED, (int(m.group(1)) if m else 0, *(window(conds[0]) if len(conds) == 1 else (-1, -1)))
    return FREE, 0


def sign_limit(text):
    """Speed a sign imposes on cars in dry weather, or None."""
    for part in re.split(r";(?=DE:)|;(?=27\d)", text):
        m = re.search(r"\b274(?:-|\[|:)(\d+)", part)
        if m and not re.search(r"1052-36|1053-35|1048|1049|1010-5|1024|7\.5|7,5", part):
            return int(m.group(1))
    return None


def load(raw):
    ways, signs = {}, {}
    for p in glob.glob(raw + "/*.json.gz"):
        for e in json.load(gzip.open(p))["elements"]:
            if e["type"] == "way" and len(e["nodes"]) > 1:
                e["pts"] = [(g["lat"], g["lon"]) for g in e["geometry"]]
                ways[e["id"]] = e
            elif e["type"] == "node":
                signs[e["id"]] = e
    return ways, signs


def directed(ways):
    res = []
    for w in ways:
        w["key"] = (w["id"], 0)
        res.append(w)
        if w["tags"].get("oneway") == "no":
            res.append({**w, "key": (w["id"], 1), "nodes": w["nodes"][::-1], "pts": w["pts"][::-1]})
    return res


class Net:
    def __init__(self, ways):
        self.main = directed([w for w in ways.values() if w["tags"]["highway"] == "motorway"])
        self.out = collections.defaultdict(list)
        self.into = collections.defaultdict(list)
        for w in self.main:
            w["refs"] = refs(w["tags"])
            w["len"] = sum(dist(a, b) for a, b in zip(w["pts"], w["pts"][1:]))
            self.out[w["nodes"][0]].append(w)
            self.into[w["nodes"][-1]].append(w)

    def bridge(self, w, ref):
        """Way list across a short stretch that does not carry the ref."""
        stack = [(w, [], 0)]
        while stack:
            cur, path, length = stack.pop(0)
            for v in self.out[cur["nodes"][-1]]:
                if v["id"] == w["id"] or any(v is x for x in path) or turn(cur, v) > 30:
                    continue
                if ref in v["refs"]:
                    if path:
                        return path + [v]
                elif length + v["len"] < GAP:
                    stack.append((v, path + [v], length + v["len"]))
        return []

    def chain(self, first, ref, stop=()):
        path, seen = [first], {first["key"]}
        while True:
            w = path[-1]
            nxt = [v for v in self.out[w["nodes"][-1]] if ref in v["refs"] and turn(w, v) < 90]
            if nxt:
                nxt = [max(nxt, key=lambda v: (int(re.match(r"\d*", v["tags"].get("lanes", "0")).group() or 0), -turn(w, v)))]
            else:
                nxt = self.bridge(w, ref)
            for v in nxt:
                if v["key"] in seen or v["key"] in stop:
                    return path
                path.append(v)
                seen.add(v["key"])
            if not nxt:
                return path

    def chains(self, ref):
        ways = [w for w in self.main if ref in w["refs"]]
        heads = [w for w in ways if not any(ref in v["refs"] and v["id"] != w["id"] and turn(v, w) < 90
                                            for v in self.into[w["nodes"][0]])]
        size = lambda p: sum(w["len"] for w in p)
        todo = sorted((self.chain(h, ref) for h in heads), key=size, reverse=True)
        used, res = set(), []
        for path in todo:
            if path[0]["key"] in used:
                continue
            path = self.chain(path[0], ref, used)
            if size(path) >= MIN_CHAIN:
                res.append(path)
                used |= {w["key"] for w in path}
        # Rings have no head: start at a way that is not free, so no free run is cut.
        while True:
            left = [w for w in ways if w["key"] not in used]
            left.sort(key=lambda w: classify(w["tags"])[0] == FREE)
            for w in left:
                path = self.chain(w, ref, used)
                if size(path) >= MIN_CHAIN:
                    break
            else:
                return res
            res.append(path)
            used |= {w["key"] for w in path}


class Grid:
    def __init__(self):
        self.cells = collections.defaultdict(list)

    def add(self, a, b, item):
        n = max(1, int(dist(a, b) // 15))
        for i in range(n + 1):
            f = i / n
            p = (a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f)
            self.cells[int(p[0] * 1000), int(p[1] * 1000)].append((p, f, item))

    def hits(self, p, limit):
        y, x = int(p[0] * 1000), int(p[1] * 1000)
        res = ((dist(q, p), f, it) for i in (-1, 0, 1) for j in (-1, 0, 1)
               for q, f, it in self.cells.get((y + i, x + j), ()))
        return sorted((h for h in res if h[0] <= limit), key=lambda h: h[0])

    def near(self, p, limit):
        return next(iter(self.hits(p, limit)), None)


def simplify(pts, tol=2.5):
    """Douglas-Peucker on (lat, lon, metres)."""
    keep = {0, len(pts) - 1}
    stack = [(0, len(pts) - 1)]
    while stack:
        a, b = stack.pop()
        if b - a < 2:
            continue
        k = math.cos(math.radians(pts[a][0])) * 111195
        ax, ay = pts[a][1] * k, pts[a][0] * 111195
        dx, dy = pts[b][1] * k - ax, pts[b][0] * 111195 - ay
        n = dx * dx + dy * dy or 1e-9
        best, at = 0, a
        for i in range(a + 1, b):
            px, py = pts[i][1] * k - ax, pts[i][0] * 111195 - ay
            t = max(0, min(1, (px * dx + py * dy) / n))
            d = math.hypot(px - t * dx, py - t * dy)
            if d > best:
                best, at = d, i
        if best > tol:
            keep.add(at)
            stack += [(a, at), (at, b)]
    return [pts[i] for i in sorted(keep)]


def merge(items):
    res = []
    for a, b, kind, limit, why, wid in items:
        if res and res[-1][2:5] == [kind, limit, why]:
            res[-1][1] = b
        else:
            res.append([a, b, kind, limit, why, wid])
    return res


def compass(pts):
    dy = pts[-1][0] - pts[0][0]
    dx = (pts[-1][1] - pts[0][1]) * 0.63
    if dist(pts[0], pts[-1]) < 5000:
        return "Ring"
    return ("Nord" if dy > 0 else "Süd") if abs(dy) > abs(dx) else ("Ost" if dx > 0 else "West")


def section(path):
    s, pts, items = 0.0, [], []
    for w in path:
        a = s
        for i, p in enumerate(w["pts"]):
            if i:
                s += dist(w["pts"][i - 1], p)
            if i or not pts:
                pts.append((p[0], p[1], s))
        items.append([a, s, *classify(w["tags"]), "", w["id"]])
    return pts, items


def check(items, signs):
    """Downgrade tags to UNKNOWN when something contradicts "no limit"."""
    # Rule 1: a mapped speed sign inside a free stretch: blocked until a sign lifts the limit or the tag changes, but not
    # for long. One old sign at an exit once hid 18 km of the A 3 that have no limit.
    for pos, limit, lifts in sorted(signs, key=lambda x: x[0]):
        if limit is None:
            continue
        around = {(k, l) for a, b, k, l, *_ in items if a < pos + 150 and b > pos - 150}
        if any(k in (DYNAMIC, TIMED) or (k == LIMIT and l == limit) for k, l in around):
            continue
        until = min([p for p, _, up in signs if up and p > pos] + [pos + SIGN_REACH])
        res = []
        blocked = True
        for a, b, k, l, why, wid in items:
            if b <= pos or not blocked or a >= until:
                res.append([a, b, k, l, why, wid])
            elif k != FREE:
                if a > pos:
                    blocked = False
                res.append([a, b, k, l, why, wid])
            else:
                x, y = max(a, pos), min(b, until)
                if x > a:
                    res.append([a, x, k, l, why, wid])
                res.append([x, y, UNKNOWN, 0, "Schild %d widerspricht" % limit, wid])
                if y < b:
                    res.append([y, b, k, l, why, wid])
        items = res
    # Rule 2: short free stretch between two dynamic ones: the tag for the gantries is probably missing.
    runs = merge(items)
    for p, r, n in zip(runs, runs[1:], runs[2:]):
        if r[2] == FREE and p[2] == n[2] == DYNAMIC and r[1] - r[0] < 5000:
            for it in items:
                if it[0] >= r[0] and it[1] <= r[1]:
                    it[2:5] = [DYNAMIC, 0, "zwischen zwei dynamischen Abschnitten"]
    return items


def label(kind, limit):
    if kind == LIMIT:
        return limit
    if kind == TIMED:
        v, a, b = limit
        return "%s %s" % (v or "Limit", "zeitabhängig" if a < 0 else "%02d:%02d-%02d:%02d" % (a // 60, a % 60, b // 60, b % 60))
    return NAMES[kind]


def free_km(chains):
    return sum(b - a for c in chains for a, b, k, *_ in c["runs"] if k == FREE and b - a >= MIN_FREE) / 1000


def read_free_km(path):
    f = io.BytesIO(gzip.open(path).read())
    get = lambda fmt: struct.unpack(">" + fmt, f.read(struct.calcsize(">" + fmt)))
    if f.read(4) != b"ABF2":
        raise SystemExit("previous file has wrong format")
    get("i")
    total = 0
    for _ in range(get("i")[0]):
        for _ in range(2):
            f.read(get("H")[0])
        f.seek(12 * get("i")[0], 1)
        start = 0
        for _ in range(get("i")[0]):
            end, kind, *_ = get("ibhhh")
            if kind == FREE and end - start >= MIN_FREE:
                total += end - start
            start = end
    return total / 1000


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--ref")
    ap.add_argument("--raw", default="data/raw")
    ap.add_argument("--previous")
    ap.add_argument("--max-change", type=float, default=0.05)
    ap.add_argument("out")
    o = ap.parse_args()
    ways, signs = load(o.raw)
    net = Net(ways)
    all_refs = sorted({r for w in net.main for r in w["refs"]}, key=lambda r: int(r[2:]))
    chains, covered = [], set()
    for ref in all_refs:
        if o.ref and ref != o.ref:
            continue
        for path in net.chains(ref):
            pts, items = section(path)
            chains.append({"ref": ref, "dir": compass(pts), "pts": pts, "items": items, "signs": []})
            covered |= {w["id"] for w in path}

    grid = Grid()
    for c in chains:
        for a, b in zip(c["pts"], c["pts"][1:]):
            grid.add(a, b, (c, a[2], b[2]))
    chain_refs = {c["ref"] for c in chains}
    others = [w for w in ways.values() if w["id"] not in covered and not refs(w["tags"]) & chain_refs]
    ramps = Grid()
    for w in others:
        for a, b in zip(w["pts"], w["pts"][1:]):
            ramps.add(a, b, None)
    if o.ref:  # keep only ramps close to the selected motorway
        others = [w for w in others if any(grid.near(p, 60) for p in (w["pts"][0], w["pts"][-1]))]
    ends = Grid()  # where ramps leave or join
    for w in others:
        for p in (w["pts"][0], w["pts"][-1]):
            ends.cells[int(p[0] * 1000), int(p[1] * 1000)].append((p, 0, None))
    exits = {id(c): sorted(s for la, lo, s in c["pts"] if ends.near((la, lo), 3)) for c in chains}
    for e in signs.values():
        p = (e["lat"], e["lon"])
        text = e["tags"]["traffic_sign"]
        lifts = bool(re.search(r"\b(278|282)", text))
        limit = None if lifts else sign_limit(text)
        ramp = ramps.near(p, 18)
        hits = grid.hits(p, 18)
        if not hits or not (limit or lifts) or (ramp and ramp[0] < hits[0][0] + 4):
            continue
        done = set()  # a carriageway shared by two Autobahnen is part of two chains
        for d, f, (c, a, b) in hits:
            if d < hits[0][0] + 0.5 and id(c) not in done:
                done.add(id(c))
                at = a + (b - a) * f
                if limit and limit < 80 and any(abs(s - at) < RAMP_ZONE for s in exits[id(c)]):
                    continue
                c["signs"].append((at, limit, lifts))
    for c in chains:
        c["runs"] = merge(check(c["items"], c["signs"]))

    km = free_km(chains)
    if o.previous and os.path.exists(o.previous):
        old = read_free_km(o.previous)
        if old and abs(km - old) / old > o.max_change:
            raise SystemExit("refusing to publish: free kilometres changed from %.0f to %.0f" % (old, km))

    buf = io.BytesIO()
    put = lambda fmt, *v: buf.write(struct.pack(">" + fmt, *v))
    utf = lambda t: (put("H", len(t.encode())), buf.write(t.encode()))
    buf.write(b"ABF2")
    put("i", int(datetime.date.today().strftime("%Y%m%d")))
    put("i", len(chains))
    e6 = lambda x: round(x * 1e6)
    points = 0
    for c in chains:
        utf(c["ref"]); utf(c["dir"])
        pts = simplify(c["pts"])
        points += len(pts)
        put("i", len(pts))
        for la, lo, s in pts:
            put("iii", e6(la), e6(lo), round(s))
        put("i", len(c["runs"]))
        for a, b, k, l, *_ in c["runs"]:
            put("ibhhh", round(b), k, *(l if k == TIMED else (l, -1, -1)))
    put("i", len(others))
    for w in others:
        pts = simplify([(*p, 0) for p in w["pts"]])
        points += len(pts)
        put("i", len(pts))
        for la, lo, _ in pts:
            put("ii", e6(la), e6(lo))
    with open(o.out + ".tmp", "wb") as f:
        f.write(gzip.compress(buf.getvalue(), 9, mtime=0))
    os.replace(o.out + ".tmp", o.out)

    with open(re.sub(r"\.bin\.gz$", "", o.out) + ".md", "w") as f:
        f.write("# Abschnitte, Stand %s (© OpenStreetMap contributors, ODbL)\n" % datetime.date.today())
        for c in chains:
            f.write("\n## %s Richtung %s (%.0f km)\n\n| km | Länge | Limit | Hinweis | OSM |\n|---|---|---|---|---|\n"
                    % (c["ref"], c["dir"], c["pts"][-1][2] / 1000))
            for a, b, k, l, why, wid in c["runs"]:
                f.write("| %.1f | %.2f | %s | %s | [%d](https://www.openstreetmap.org/way/%d) |\n" % (
                    a / 1000, (b - a) / 1000, label(k, l), why, wid, wid))
    why = collections.Counter()
    for c in chains:
        for r in c["runs"]:
            if r[4]:
                why[re.sub(r"\d+", "N", r[4])] += (r[1] - r[0]) / 1000
    print("%d chains, %d refs, %.0f km, %.0f km free, %d others, %d points, %d bytes" % (
        len(chains), len(chain_refs), sum(c["pts"][-1][2] for c in chains) / 1000, km, len(others), points,
        os.path.getsize(o.out)))
    print("blocked by checks (km):", {k: round(v) for k, v in why.items()})


if __name__ == "__main__":
    main()

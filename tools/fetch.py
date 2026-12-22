"""Download motorways, ramps and speed signs of Germany from Overpass into data/raw (gzip JSON per strip).

usage: fetch.py [OUTDIR]     Existing files younger than 24 h are kept, so an aborted run can be resumed.
"""
import concurrent.futures as cf, gzip, json, os, sys, time, urllib.parse, urllib.request

HOSTS = ["https://overpass-api.de/api/interpreter",
         "https://maps.mail.ru/osm/tools/overpass/api/interpreter"]
LATS = [47.2, 48.2, 49.0, 49.8, 50.6, 51.2, 51.8, 52.6, 53.6, 55.1]
AREA = 'area["ISO3166-1"="DE"][admin_level=2]->.de;'


def jobs():
    for a, b in zip(LATS, LATS[1:]):
        box = "(%s,5.8,%s,15.1)" % (a, b)
        head = "[out:json][timeout:90]" + "[bbox:%s];" % box[1:-1]
        yield "ways_%s" % a, head + AREA + 'way["highway"~"^motorway(_link)?$"](area.de);out body geom qt;'
        yield "signs_%s" % a, head + ('way["highway"="motorway"]->.m;'
                                      'node["traffic_sign"~"(274|278|282)"](around.m:25);out body qt;')


def fetch(job, out):
    name, query = job
    path = os.path.join(out, name + ".json.gz")
    if os.path.exists(path) and time.time() - os.path.getmtime(path) < 86400:
        return name, "cached"
    err = None
    for attempt in range(20):
        host = HOSTS[(attempt + hash(name)) % len(HOSTS)]
        try:
            req = urllib.request.Request(host, urllib.parse.urlencode({"data": query}).encode(),
                                         {"User-Agent": "autobahn-frei-data/1.0"})
            doc = json.load(urllib.request.urlopen(req, timeout=110))
            if "remark" in doc:
                raise ValueError(doc["remark"][:120])
            if name.startswith("ways") and not doc["elements"]:
                raise ValueError("empty result")
            with gzip.open(path + ".tmp", "wt") as f:
                json.dump(doc, f)
            os.replace(path + ".tmp", path)
            return name, "%d elements, %s" % (len(doc["elements"]), host.split("/")[2])
        except Exception as e:
            err = "%s: %s" % (host.split("/")[2], e)
            print("  retry", name, err, flush=True)
            time.sleep(min(5 + 5 * attempt, 40))
    raise SystemExit("download failed: %s (%s)" % (name, err))


if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else "data/raw"
    os.makedirs(out, exist_ok=True)
    with cf.ThreadPoolExecutor(2) as pool:
        for r in pool.map(lambda j: fetch(j, out), list(jobs())):
            print(*r, flush=True)

"""Drive along a chain on a running emulator: emulate.py roads.bin.gz REF DIRECTION FROM_KM TO_KM KMH

Positions are sent in real time through the emulator console, so the app gets them from the normal GPS provider.
"""
import bisect, gzip, io, math, os, socket, struct, sys, time

path, ref, direction, a, b, kmh = sys.argv[1:]
f = io.BytesIO(gzip.open(path).read())
get = lambda fmt: struct.unpack(">" + fmt, f.read(struct.calcsize(">" + fmt)))
assert f.read(4) == b"ABF2"
get("i")
best = None
for _ in range(get("i")[0]):
    r, d = (f.read(get("H")[0]).decode() for _ in range(2))
    pts = [get("iii") for _ in range(get("i")[0])]
    f.seek(11 * get("i")[0], 1)
    if (r, d) == (ref, direction) and (not best or pts[-1][2] > best[-1][2]):
        best = pts
at = [p[2] for p in best]
s = socket.create_connection(("localhost", 5554))
s.settimeout(5)


def reply():
    t = b""
    while not (t.endswith(b"OK\r\n") or b"KO" in t):
        t += s.recv(4096)
    return t


reply()
token = open(os.path.expanduser("~/.emulator_console_auth_token")).read()
s.sendall(("auth %s\n" % token).encode())
reply()
v = float(kmh) / 3.6
t0 = time.time()
while True:
    m = float(a) * 1000 + (time.time() - t0) * v
    if m > float(b) * 1000:
        break
    i = max(0, min(bisect.bisect(at, m) - 1, len(at) - 2))
    q = (m - at[i]) / max(1, at[i + 1] - at[i])
    la, lo = (best[i][k] + (best[i + 1][k] - best[i][k]) * q for k in (0, 1))
    s.sendall(("geo fix %.6f %.6f 50 12 %.1f\n" % (lo / 1e6, la / 1e6, v * 1.94384)).encode())
    reply()
    time.sleep(max(0, 1 - (time.time() - t0) % 1))
print("done after %.0f s" % (time.time() - t0))

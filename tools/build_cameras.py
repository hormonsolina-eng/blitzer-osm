#!/usr/bin/env python3
"""Buduje bazę fotoradarów do APK: OpenStreetMap (Overpass) + MapAtlas (CC BY 4.0).

Wynik: app/src/main/assets/cameras.json  [{i,a,o,m,c}]
       app/src/main/assets/cameras_info.txt
Jeśli dla kraju nic nie da się pobrać, bierze dane z poprzedniej bazy (prev.json).
"""
import datetime
import json
import math
import os
import re
import sys
import time
import urllib.parse
import urllib.request

COUNTRIES = ["DE", "PL", "CZ", "AT", "NL", "FR"]
SERVERS = [
    "https://overpass-api.de/api/interpreter",
    "https://overpass.private.coffee/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
    "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
]
UA = "BlitzerOSM-build/1.0 (private app; github actions)"
OUT = "app/src/main/assets/cameras.json"
INFO = "app/src/main/assets/cameras_info.txt"


def parse_speed(v):
    if v is None:
        return 0
    m = re.match(r"\s*(\d+)", str(v))
    if not m:
        return 0
    n = int(m.group(1))
    if "mph" in str(v):
        n = int(n * 1.609)
    return n if 5 <= n <= 200 else 0


def http(url, data=None, timeout=420):
    headers = {"User-Agent": UA, "Accept": "application/json, */*"}
    body = urllib.parse.urlencode({"data": data}).encode() if data else None
    req = urllib.request.Request(url, data=body, headers=headers)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def overpass(cc):
    q = (
        '[out:json][timeout:300];'
        f'area["ISO3166-1"="{cc}"][admin_level=2]->.a;'
        'node["highway"="speed_camera"](area.a);'
        'out body;'
    )
    for attempt in range(3):
        for s in SERVERS:
            try:
                raw = http(s, q)
                j = json.loads(raw)
                out = []
                for e in j.get("elements", []):
                    if e.get("type") != "node":
                        continue
                    t = e.get("tags", {})
                    out.append({"i": e["id"], "a": round(e["lat"], 6), "o": round(e["lon"], 6),
                                "m": parse_speed(t.get("maxspeed")), "c": cc})
                if out:
                    print(f"OSM {cc}: {len(out)} z {s}")
                    return out
                print(f"OSM {cc}: pusto z {s}")
            except Exception as ex:
                print(f"OSM {cc}: {s} -> {str(ex)[:120]}")
        time.sleep(20)
    return None


def mapatlas(cc):
    for name in (cc.lower(), cc.upper()):
        for url in (f"https://mapatlas.eu/data/camera-index/{name}.geojson",):
            try:
                j = json.loads(http(url, timeout=60))
                out = []
                for k, f in enumerate(j.get("features", [])):
                    g = f.get("geometry") or {}
                    if g.get("type") != "Point":
                        continue
                    lon, lat = g["coordinates"][:2]
                    p = f.get("properties") or {}
                    sp = 0
                    for key in ("maxspeed", "speed_limit", "speedLimit", "limit", "speed"):
                        if key in p:
                            sp = parse_speed(p[key])
                            if sp:
                                break
                    out.append({"a": round(lat, 6), "o": round(lon, 6), "m": sp, "c": cc})
                print(f"MapAtlas {cc}: {len(out)} z {url}")
                return out
            except Exception as ex:
                print(f"MapAtlas {cc}: {url} -> {str(ex)[:120]}")
    return []


def cell(lat, lon):
    return (int(lat * 1000), int(lon * 1000))


def near(lat1, lon1, lat2, lon2):
    dy = (lat2 - lat1) * 111000
    dx = (lon2 - lon1) * 111000 * math.cos(math.radians(lat1))
    return dx * dx + dy * dy < 50 * 50


def main():
    prev = []
    if os.path.exists("prev.json"):
        try:
            prev = json.load(open("prev.json"))
        except Exception:
            prev = []

    result = []
    stats = []
    next_id = 9_000_000_000_000
    for cc in COUNTRIES:
        osm = overpass(cc)
        src = "OSM"
        if osm is None:
            osm = [c for c in prev if c.get("c") == cc and c["i"] < 9_000_000_000_000]
            src = "OSM (stare dane)"
        grid = {}
        for c in osm:
            grid.setdefault(cell(c["a"], c["o"]), []).append(c)
        added = 0
        for p in mapatlas(cc):
            ci, cj = cell(p["a"], p["o"])
            dup = False
            for di in (-1, 0, 1):
                for dj in (-1, 0, 1):
                    for c in grid.get((ci + di, cj + dj), []):
                        if near(p["a"], p["o"], c["a"], c["o"]):
                            dup = True
                            if not c["m"] and p["m"]:
                                c["m"] = p["m"]
            if not dup:
                p["i"] = next_id
                next_id += 1
                osm.append(p)
                grid.setdefault((ci, cj), []).append(p)
                added += 1
        stats.append(f"{cc}: {len(osm)} ({src} + {added} MapAtlas)")
        result.extend(osm)

    if not result:
        print("Brak danych – przerywam")
        sys.exit(1)
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w") as f:
        json.dump(result, f, separators=(",", ":"))
    date = datetime.date.today().isoformat()
    info = f"Baza z {date}: " + ", ".join(stats)
    with open(INFO, "w") as f:
        f.write(info)
    print(info)


if __name__ == "__main__":
    main()

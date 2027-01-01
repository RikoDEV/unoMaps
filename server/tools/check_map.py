"""Looks a freshly built map of Poland over before it is published: .github/workflows/map.yml stops where it fails.

    check_map.py <router address> <map folder>
"""

import json
import sys
import urllib.request
from pathlib import Path

# Short drives between public places, far apart, so that a hole in one part of the country shows.
DRIVES = {
    "Kraków to Wieliczka": ((50.0617, 19.9373), (49.9870, 20.0647)),
    "Gdańsk to Sopot": ((54.3486, 18.6532), (54.4416, 18.5601)),
    "Wrocław to its airport": ((51.1100, 17.0320), (51.1093, 16.8800)),
}


def ask(router, path, body):
    request = urllib.request.Request(f"{router}/{path}", json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=60) as answer:
        return json.load(answer)


def faults(router, folder):
    for name, ends in DRIVES.items():
        try:
            locations = [{"lat": lat, "lon": lon} for lat, lon in ends]
            route = ask(router, "route", {"locations": locations, "costing": "auto", "format": "osrm"})["routes"][0]
            traced = ask(router, "trace_attributes",
                         {"encoded_polyline": route["geometry"], "shape_match": "walk_or_snap", "costing": "auto"})
        except (OSError, KeyError, IndexError, ValueError) as failed:
            yield f"{name}: no route ({failed})"
            continue
        # Tiles built without country data say that Poland drives on the left, and count roundabout exits wrong.
        if not all(edge.get("drive_on_right") for edge in traced["edges"]):
            yield f"{name}: traffic drives on the left"
    for file in ("cameras.json", "restrictions.json"):
        path = folder / file
        if not path.is_file() or path.stat().st_size < 10_000:
            yield f"{file} is missing or nearly empty"
    if not any((folder / "places").rglob("*.*")):
        yield "there are no place lists"


if __name__ == "__main__":
    found = list(faults(sys.argv[1].rstrip("/"), Path(sys.argv[2])))
    print("\n".join(found) or "the map is in order")
    sys.exit(1 if found else 0)

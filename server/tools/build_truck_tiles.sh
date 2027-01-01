#!/usr/bin/env bash
# Builds routing tiles that keep lorries off roads signed against them, from an OpenStreetMap extract.
#
#   build_truck_tiles.sh <extract.osm.pbf> <output folder>
#
# Needs `valhalla_build_config`, `valhalla_build_admins`, `valhalla_build_tiles` and Python with `osmium` (`pip install pyvalhalla osmium`
# brings all three). PYTHON names another interpreter; THREADS defaults to 4, as more has crashed on Windows.
set -euo pipefail

[ $# -eq 2 ] || { echo "usage: $0 <extract.osm.pbf> <output folder>" >&2; exit 2; }
extract=$1
out=$2
here=$(cd "$(dirname "$0")" && pwd)
python=${PYTHON:-python}

mkdir -p "$out"
# Paths as this system's own programs read them: Git Bash on Windows writes them differently.
full=$(cd "$out" && { pwd -W 2>/dev/null || pwd; })
# Old tiles left behind would be mixed with the new.
rm -rf "$full/tiles"

"$python" "$here/truck_tags.py" "$extract" "$full/extract-trucks.osm.pbf"
valhalla_build_config --mjolnir-tile-dir "$full/tiles" --mjolnir-tile-extract "" --mjolnir-admin "$full/admins.sqlite" \
    > "$full/valhalla.json"
# Which side each country drives on. Without it the tiles say left everywhere, and roundabout exits are counted wrong.
rm -f "$full/admins.sqlite"
valhalla_build_admins -c "$full/valhalla.json" "$extract" > "$full/admins.log" 2>&1 && [ -s "$full/admins.sqlite" ] \
    || { echo "country data build failed: see $full/admins.log" >&2; exit 1; }
valhalla_build_tiles -c "$full/valhalla.json" -j "${THREADS:-4}" "$full/extract-trucks.osm.pbf" > "$full/build.log" 2>&1 \
    || { echo "tile build failed: see $full/build.log" >&2; exit 1; }
rm "$full/extract-trucks.osm.pbf"
echo "tiles built; run: valhalla_service $full/valhalla.json 1"

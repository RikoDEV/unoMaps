#!/usr/bin/env bash
# Downloads the extract at MAP_EXTRACT_URL and builds routing tiles from it in /map. Run by docker-compose.map.yml.
# Does nothing when that is done already; `rebuild` takes a newer extract.
set -euo pipefail

if [ "${1:-}" != rebuild ] && [ "$(cat /map/built 2>/dev/null)" = "$MAP_EXTRACT_URL" ]; then
    echo "the map is built already"
    exit 0
fi
# Until both steps are through, neither counts as done.
rm -f /map/built /map/imported
curl -fL --retry 3 -o /map/extract.new "$MAP_EXTRACT_URL"
mv /map/extract.new /map/extract.osm.pbf
bash /opt/unomaps/build_truck_tiles.sh /map/extract.osm.pbf /map
echo "$MAP_EXTRACT_URL" > /map/built

#!/usr/bin/env bash
# Makes the road data in /map. Run by docker-compose.map.yml.
#
#   build_map.sh            downloads the extract at MAP_EXTRACT_URL and builds routing tiles, unless that is done
#   build_map.sh rebuild    the same from a newer extract
#   build_map.sh export     writes what a server needs, all but the extract, to /copy/unomaps-map.tar.gz
set -euo pipefail

copy=/copy/unomaps-map.tar.gz

case "${1:-}" in
export)
    [ -e /map/built ] && [ -e /map/imported ] || { echo "nothing to export: run the import service first" >&2; exit 1; }
    # The two marks come last, so that a copy cut short does not count as done.
    tar -C /map -czf "$copy.part" tiles valhalla.json cameras.json restrictions.json places built imported
    mv "$copy.part" "$copy"
    echo "wrote unomaps-map.tar.gz"
    exit 0
    ;;
rebuild) ;;
"")
    if [ "$(cat /map/built 2>/dev/null)" = "$MAP_EXTRACT_URL" ]; then
        echo "the map is built already"
        exit 0
    fi
    ;;
*)
    echo "usage: $0 [rebuild|export]" >&2
    exit 2
    ;;
esac

# Until both steps are through, neither counts as done.
rm -f /map/built /map/imported
curl -fL --retry 3 -o /map/extract.new "$MAP_EXTRACT_URL"
mv /map/extract.new /map/extract.osm.pbf
bash /opt/unomaps/build_truck_tiles.sh /map/extract.osm.pbf /map
echo "$MAP_EXTRACT_URL" > /map/built

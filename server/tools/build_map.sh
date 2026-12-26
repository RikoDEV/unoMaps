#!/usr/bin/env bash
# Makes the road data in /map. Run by docker-compose.map.yml and docker-compose.lite.yml.
#
#   build_map.sh            downloads the extract at MAP_EXTRACT_URL and builds routing tiles, unless that is done
#   build_map.sh rebuild    the same from a newer extract
#   build_map.sh export     writes what a server needs, all but the extract, to /copy/unomaps-map.tar.gz
#   build_map.sh unpack     takes that file in place of building, unless it has been taken already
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
unpack)
    if [ ! -e "$copy" ]; then
        [ -e /map/imported ] && { echo "no newer map to unpack"; exit 0; }
        echo "no map: put unomaps-map.tar.gz, built on another computer, beside docker-compose.lite.yml" >&2
        exit 1
    fi
    # Size and time tell one file from the next.
    this=$(stat -c '%s %Y' "$copy")
    if [ -e /map/imported ] && [ "$(cat /map/unpacked 2>/dev/null)" = "$this" ]; then
        echo "the map is unpacked already"
        exit 0
    fi
    # A copy still on its way must not cost the map that is here.
    gzip -t "$copy"
    rm -rf /map/unpacked /map/built /map/imported /map/tiles /map/places
    tar -C /map --no-same-owner -xzf "$copy"
    echo "$this" > /map/unpacked
    echo "the map is unpacked"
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
    echo "usage: $0 [rebuild|export|unpack]" >&2
    exit 2
    ;;
esac

# Until both steps are through, neither counts as done.
rm -f /map/built /map/imported
curl -fL --retry 3 -o /map/extract.new "$MAP_EXTRACT_URL"
mv /map/extract.new /map/extract.osm.pbf
bash /opt/unomaps/build_truck_tiles.sh /map/extract.osm.pbf /map
echo "$MAP_EXTRACT_URL" > /map/built

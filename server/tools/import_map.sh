#!/bin/sh
# Makes the node's files from the extract that build_map.sh left in /map. Run by docker-compose.map.yml.
# Does nothing when that is done already. The router at $1 gives the roads of the average-speed sections.
set -eu

if [ -e /map/imported ]; then
    echo "the map is imported already"
    exit 0
fi
unomaps-importer /map/extract.osm.pbf /map/cameras.json "$1"
unomaps-importer --restrictions /map/extract.osm.pbf /map/restrictions.json
unomaps-importer --places /map/extract.osm.pbf /map/places
touch /map/imported

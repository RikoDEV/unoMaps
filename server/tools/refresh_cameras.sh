#!/bin/sh
# Brings /map/cameras.json up to date with OpenStreetMap once a day, without building the map again. The node reads the
# new file by itself. The router at $1 gives the roads of the average-speed sections.
set -u

while :; do
    if unomaps-importer --refresh /map/cameras.json "$1"; then
        sleep 86400
    else
        echo "the cameras stay as they were; trying again in an hour" >&2
        sleep 3600
    fi
done

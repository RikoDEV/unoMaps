#!/bin/sh
# The index is built once, from GraphHopper's dump of the country. To take a newer one, delete the volume.
set -eu
if [ ! -e /data/imported ]; then
    rm -rf /data/photon_data /data/dump.zst
    curl -fL --retry 3 -o /data/dump.zst "$PHOTON_DUMP_URL"
    zstd -dc /data/dump.zst | java $JAVA_OPTS -jar /photon.jar import -import-file -
    rm /data/dump.zst
    touch /data/imported
fi
exec java $JAVA_OPTS -jar /photon.jar serve -listen-ip 0.0.0.0

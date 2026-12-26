# The router, and what builds its tiles. Used by docker-compose.map.yml; built from the repository root.
FROM python:3.13-slim-bookworm
RUN apt-get update && apt-get install -y --no-install-recommends curl libexpat1 && rm -rf /var/lib/apt/lists/* \
    && pip install --no-cache-dir pyvalhalla osmium
COPY server/tools/build_truck_tiles.sh server/tools/truck_tags.py server/tools/build_map.sh /opt/unomaps/

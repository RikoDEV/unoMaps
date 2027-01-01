# The built map as an image, for deploy/docker-compose.yml to unpack. Made by .github/workflows/map.yml from a folder
# holding unomaps-map.tar.gz and a file `version`. Map data is © OpenStreetMap contributors, ODbL.
FROM busybox:1.37
LABEL org.opencontainers.image.source=https://github.com/RikoDEV/unoMaps
LABEL org.opencontainers.image.licenses=ODbL-1.0
# ADD unpacks the archive.
ADD unomaps-map.tar.gz /data/
COPY version /data/version

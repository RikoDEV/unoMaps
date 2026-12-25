# Photon, the place search, with a ready-made index of one country. Used by docker-compose.search.yml.
FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl zstd && rm -rf /var/lib/apt/lists/*
ADD --checksum=sha256:a89707c0045e4807b2a1180e132e68e108d998709f48b6c94b98a6e281f571a5 \
    https://github.com/komoot/photon/releases/download/1.3.0/photon-1.3.0.jar /photon.jar
RUN chmod 644 /photon.jar
COPY --chmod=755 run.sh /run.sh
WORKDIR /data
VOLUME /data
EXPOSE 2322
ENTRYPOINT ["/run.sh"]

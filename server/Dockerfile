# The node, the token issuer, the relay and the importer in one image. Build from the repository root:
#   docker build -f server/Dockerfile -t unomaps .
# CI publishes it as ghcr.io/rikodev/unomaps-server.
FROM rust:1-bookworm AS build
RUN apt-get update && apt-get install -y --no-install-recommends cmake
WORKDIR /src
COPY Cargo.toml Cargo.lock ./
COPY core core
COPY server server
RUN cargo build --release --locked -p unomaps-node -p unomaps-issuer -p unomaps-relay -p unomaps-importer

FROM debian:bookworm-slim
LABEL org.opencontainers.image.source="https://github.com/RikoDEV/unoMaps" \
      org.opencontainers.image.description="unoMaps node, token issuer, relay and importer" \
      org.opencontainers.image.licenses="AGPL-3.0-or-later"
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 unomaps && mkdir /data && chown unomaps /data
COPY --from=build /src/target/release/unomaps-node /src/target/release/unomaps-issuer \
    /src/target/release/unomaps-relay /src/target/release/unomaps-importer /usr/local/bin/
COPY --chmod=755 server/tools/import_map.sh /usr/local/bin/import-map
COPY --chmod=755 server/tools/refresh_cameras.sh /usr/local/bin/refresh-cameras
USER unomaps
VOLUME /data

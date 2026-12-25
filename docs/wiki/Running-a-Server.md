# Running a server

> **Do not put this on the internet yet.** Attestation has never met a real phone, and the cryptography has not been
> audited. See the [server notes](../../server/README.md#do-not-put-this-on-the-internet-yet).

## The parts

| Part | Does | Default port |
|---|---|---|
| Node | Takes reports and votes, serves warnings by map cell, asks the router and search for phones | 8787 |
| Issuer | Gives each attested phone a day's anonymous tokens | 8788 |
| Relay | Carries sealed requests, so that the node never sees the phone's address | |
| Importer | Makes camera, section, lorry limit and place files from OpenStreetMap | |

## Try it with Docker

```sh
git clone https://github.com/RikoDEV/unoMaps && cd unoMaps
cp .env.example .env          # and fill in UNOMAPS_CONTACT
docker compose up -d --build
```

This starts a node and an issuer on ports 8787 and 8788, with no TLS, no attestation and no router: enough to try
reports with a debug build of the app, not for drivers.

## Set up a server, step by step

For a node and an issuer on your own domain, over HTTPS, behind [Traefik](https://traefik.io/traefik/).

### 1. What you need

- A Linux machine (amd64) with Docker Engine and Compose 2.24 or newer. For all of Poland, allow tens of GB of disk and
  at least 8 GB of memory to build the map.
- Traefik already running there, on a Docker network, with an HTTPS entry point and a certificate resolver.
- Two names that point to the machine, for example `node.example.org` and `issuer.example.org`.
- A signing key for your own build of the app. Attestation accepts only the app signed with it.

### 2. Get the code and settings

```sh
git clone https://github.com/RikoDEV/unoMaps && cd unoMaps
cp .env.example .env
```

Make a signing key, on the computer that builds the app, and read its digest (the line `SHA256:`):

```sh
keytool -genkeypair -keystore app/release.jks -alias unomaps -keyalg RSA -keysize 4096 -validity 10000
keytool -list -v -keystore app/release.jks
```

Keep the key and its password safe: an app signed with another key cannot update this one.

In `.env` on the server set:

| Setting | Value |
|---|---|
| `UNOMAPS_CONTACT` | an address you read; the app shows it |
| `UNOMAPS_NODE_HOST`, `UNOMAPS_ISSUER_HOST` | your two names |
| `UNOMAPS_APP_DIGEST` | the digest of your signing key |
| `TRAEFIK_NETWORK`, `TRAEFIK_ENTRYPOINT`, `TRAEFIK_CERTRESOLVER` | as your Traefik calls them, if not `traefik`, `websecure`, `letsencrypt` |

So that every command reads all three files, add this line to `.env` too:

```sh
COMPOSE_FILE=docker-compose.yml:docker-compose.map.yml:docker-compose.traefik.yml
```

### 3. Fetch the attestation status list

```sh
mkdir -p config
curl -fo config/status.json https://android.googleapis.com/attestation/status
```

It lists keys that are no longer to be trusted. Run the `curl` once a day, from cron for example; the issuer reads a
newer file within a minute.

### 4. Build the images and the map

```sh
docker compose build
docker compose run --rm tiles     # downloads the extract and builds routing tiles; hours for a whole country
docker compose run --rm import    # cameras, average-speed sections, lorry limits, offline places
```

To build from the published image instead of your own, use `docker compose pull node issuer`. To try the steps quickly,
set `MAP_EXTRACT_URL` to a small extract first.

### 5. Start

```sh
docker compose up -d
docker compose logs node issuer
```

Each prints `listening on …` and the fingerprint of its key (`oblivious HTTP key …`).

### 6. Check

```sh
curl https://node.example.org/v1/contact       # your address
curl https://node.example.org/v1/trust         # the fingerprint of your issuer's key
curl -o /dev/null -w '%{http_code}\n' https://issuer.example.org/ohttp/keys      # 200
```

### 7. Build the app for your server

Put the key in `app/keystore.properties` (see [the app notes](../../app/README.md)), then:

```sh
cd app
./gradlew assembleRelease \
  -PnodeUrl=https://node.example.org/ohttp \
  -PissuerUrl=https://issuer.example.org/ohttp
```

Install `androidApp/build/outputs/apk/release/androidApp-release.apk`. Drivers with another build of the app cannot get
tokens from your issuer.

### Keeping it current

```sh
git pull && docker compose build && docker compose up -d
docker compose run --rm tiles && docker compose run --rm import && docker compose restart valhalla node   # a newer map
```

Back up the `issuer` and `node` volumes: they hold the keys and the reports.

### About the proxy

- Leave Traefik's access log off for these names, or the addresses of drivers are written down.
- A proxy of yours is not a relay. It sees who asks, and it is run by you.
- A relay limits requests by the caller's address. Behind a proxy every phone has the proxy's address, so raise
  `--per-second` and limit floods in Traefik instead.

### Search and places nearby

Without your own Photon and Overpass the node has no place search online. Add
[docker-compose.search.yml](../../server/README.md#our-own-search-and-map-database) to `COMPOSE_FILE`.

## What is still missing

- A relay run by somebody else. Run by the same people as the node, it hides nothing from them.
- Attestation has never met a real phone. If yours gets no tokens, the issuer's log is the place to look, and a report
  of it is welcome.

## Letting drivers find it

Nothing discovers servers by itself. Drivers type the addresses, open a link, or pick from a signed list that a build of
the app points at. See [how drivers find a server](../../server/README.md#how-drivers-find-a-server).

Nodes that name each other with `--peer` share reports. A node takes reports only from phones whose issuer it trusts.

## Looking after it

- [Takedown](../../server/README.md#takedown): hide a marker.
- [Trouble](../../server/README.md#trouble): a stolen issuer key, withdrawing keys.
- [Attackers](../../server/README.md#attackers): what fake reports the rules do and do not stop.

If you change the code and run it for others, the AGPL asks you to offer them your changes.

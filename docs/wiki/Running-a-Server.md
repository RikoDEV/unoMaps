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
docker compose up -d
```

This starts a node and an issuer on ports 8787 and 8788, with no TLS, no attestation and no router: enough to try
reports with a debug build of the app, not for drivers.

## Set up a server, step by step

For a node and an issuer on your own domain, over HTTPS, behind [Traefik](https://traefik.io/traefik/). This builds the
map on the server; [a small server](#a-small-server) is simpler and takes far less.

### 1. What you need

- A Linux machine (amd64) with Docker Engine 25 and Compose 2.24, or newer. Building all of Poland took 12 GB of memory
  with 8 threads; allow tens of GB of disk.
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

and choose what to run, in the same file:

```sh
COMPOSE_FILE=docker-compose.yml:docker-compose.map.yml:docker-compose.traefik.yml
```

### 3. Start

```sh
docker compose up -d
```

The first start downloads the map and builds it, hours for a whole country, and the command waits for that; follow it
from another terminal with `docker compose logs -f tiles import`. If it is interrupted, run it again. To try the steps
quickly, set `MAP_EXTRACT_URL` in `.env` to a small extract first; when you change it, the map is built again. Google's
list of attestation keys no longer to be trusted is fetched by the issuer, once a day.

To run your own build of the server instead of the published image, run `docker compose build` first.

```sh
docker compose logs node issuer
```

Each prints `listening on …` and the fingerprint of its key (`oblivious HTTP key …`).

### 4. Check

```sh
curl https://node.example.org/v1/contact       # your address
curl https://node.example.org/v1/trust         # the fingerprint of your issuer's key
curl -o /dev/null -w '%{http_code}\n' https://issuer.example.org/ohttp/keys      # 200
```

### 5. Build the app for your server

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
git pull && docker compose pull node issuer && docker compose up -d                  # a newer server
docker compose run --rm tiles rebuild && docker compose up -d --force-recreate      # a newer map
```

Cameras and average-speed sections need neither: the node asks a public Overpass server for them once a day and keeps
them among its own data. An answer that is cut short, or that lacks most of what was there before, is thrown away and
asked for again an hour later; `docker compose logs node` tells how it went. For a country other than Poland set
`MAP_COUNTRY` too. `UNOMAPS_CAMERAS_OVERPASS=off` switches it off. In Poland the inspectorate's open list
of cameras is read along with them, to add those missing and mark those it does not know.

Back up the `issuer` and `node` volumes: they hold the keys and the reports.

### About the proxy

- Leave Traefik's access log off for these names, or the addresses of drivers are written down.
- A proxy of yours is not a relay. It sees who asks, and it is run by you.
- A relay limits requests by the caller's address. Behind a proxy every phone has the proxy's address, so raise
  `--per-second` and limit floods in Traefik instead.

### A small server

[deploy/docker-compose.yml](../../deploy/docker-compose.yml) is a whole server in one file, without a copy of this
repository. It takes road data built on another computer, and asks public services for search. They see your server and
what is searched for, never the phones. The node keeps answers for a while and limits how often it asks, but their
fair-use rules apply, so this is for a small number of users. With all of Poland it wants 4 GB of memory and 20 GB of
disk, Docker Engine 25 and Compose 2.24 or newer, and Traefik already running.

Build the road data on a computer with Docker (Linux containers), 16 GB of memory and a copy of this repository. In
`.env` there set `COMPOSE_FILE=docker-compose.yml:docker-compose.map.yml` and `UNOMAPS_CONTACT`, then:

```sh
docker compose run --rm import                                 # builds the road data
docker compose run --rm -v "${PWD}:/copy" tiles export         # writes unomaps-map.tar.gz here
docker compose stop valhalla
```

On the server, in a folder of its own:

```sh
curl -fO https://raw.githubusercontent.com/RikoDEV/unoMaps/main/deploy/docker-compose.yml
```

Change the settings at the top of that file, copy `unomaps-map.tar.gz` beside it, and start:

```sh
docker compose up -d
```

For a newer server, `docker compose pull node issuer && docker compose up -d`. For a newer map, run
`docker compose run --rm tiles rebuild` on the computer, then the three commands above; replace the file on the server and
run `docker compose up -d --force-recreate`.

### Search and places nearby

Except on a small server, which asks public services, the node needs its own Photon and Overpass for these: add
`:docker-compose.search.yml` to `COMPOSE_FILE` and run `docker compose up -d` again
([more about it](../../server/README.md#our-own-search-and-map-database)).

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

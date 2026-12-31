# unoMaps server

Runs on a development computer only; nothing is deployed.

| Part | What it does |
|---|---|
| `issuer` | Signs each attested phone a day's tokens (10 reports, 40 votes, 100 speed samples) that it cannot later recognise |
| `node` | Takes reports, votes and speed samples, shares them with other nodes, serves markers, cameras, sections and traffic by map cell, and asks the router and search for phones |
| `relay` | Carries sealed requests to a node or issuer, so that they never see the phone's address |
| `importer` | Turns an OpenStreetMap extract into the camera and section file a node serves |

## Drivers around

A driving phone adds `&here=<its cell>` to one `/v1/cells` request a minute. The node counts these marks over three
minutes, without anything that ties one to another, and answers with `drivers`, which the app shows now and then on its
report button. It counts only the phones of this node, not of its peers, and anyone can inflate it.

## Deploy

`Dockerfile` builds one image with all the programs, and [docker-compose.yml](../docker-compose.yml) starts a node and
an issuer from it to try out. From the repository root:

    cp .env.example .env          # and fill in UNOMAPS_CONTACT
    docker compose up -d          # or add --build to build from this source

CI publishes the image as `ghcr.io/rikodev/unomaps-server` (amd64): `edge` from every push to `main`, and `latest` and
the version number from each release. For a server drivers can use, follow
[Running a server](../docs/wiki/Running-a-Server.md). Most options can also be set in the environment, lists with commas
between: see `--help`.

`tools/build_truck_tiles.sh <extract.osm.pbf> <folder>` builds the routing tiles a lorry can be sent along.

## Run
From the repository root:

Every server must be told whom to write to, with `--contact` (or `UNOMAPS_CONTACT`), and will not start without it. The
app shows that address with its privacy policy, so give one that is read.

    cargo build --release
    unomaps-importer <poland.osm.pbf> cameras.json http://127.0.0.1:8002
    unomaps-importer --restrictions <poland.osm.pbf> restrictions.json
    unomaps-importer --places <poland.osm.pbf> places
    unomaps-issuer --data data/issuer --contact privacy@your.domain
    unomaps-node --contact privacy@your.domain --data data/node1 --cameras cameras.json --valhalla http://127.0.0.1:8002 \
        --photon <Photon address> --overpass <Overpass endpoint> \
        --reviews https://api.mangrove.reviews
    unomaps-node --contact privacy@your.domain --listen 127.0.0.1:8789 --data data/node2 --peer http://127.0.0.1:8787
    unomaps-relay --contact privacy@your.domain --target node=http://127.0.0.1:8787 --target issuer=http://127.0.0.1:8788

`--incidents https://kpd.gddkia.gov.pl/amp/api/waypoints/situations.json` adds the road authority's closures and
narrowings on national roads, read every quarter of an hour (a saved copy of the file works too). This is the feed
behind GDDKiA's public road map: it needs no registration, but it is not a documented interface and may change. It gives
no direction of travel, so an incident warns both ways, and only its starting point, so a long stretch of works is
marked at one end. Works that only lower the speed limit are left out. The documented route is registering with the
[National Access Point](https://kpd.gddkia.gov.pl); reuse asks that it be named as the source.

With `--cameras` and `--valhalla` the node also asks `--cameras-overpass`, the public server unless told otherwise, once
a day for the cameras and sections of `--country` as they are now. It keeps them in its data folder and serves whichever
is newer, that list or the importer's file. `--cameras-overpass off` leaves only the file.

For Poland it also reads the inspectorate's own list of cameras (GITD's CANARD, [open data](https://dane.gov.pl/pl/dataset/4364)
under CC0, renewed twice a year). Official cameras missing from OpenStreetMap are added, for both directions, as the list
does not say which way they look. Those it does not have are kept but marked as doubtful, and the app calls them
possible. `--cameras-official off` leaves this out.

The importer asks the router for the road between the two ends of each section. `--valhalla` also makes a node refuse
reports that are not near a road. A second node needs only the address of the first: messages travel by gossip, and each
node fetches its peers' messages every 30 seconds to fill gaps.

The issuer asks its `--node` (by default the local one) whether a report was confirmed before it gives trust stamps
for it. Nodes read the stamp keys from every issuer they trust.

The issuer above takes any device. To require attestation:

    unomaps-issuer --contact privacy@your.domain --data data/issuer --require-attestation --app-digest <SHA-256 of the app's signing certificate>

- The digest: `keytool -list -v -keystore <keystore>`, the line `SHA256:`.
- Google's list of keys no longer to be trusted (<https://android.googleapis.com/attestation/status>) is downloaded on
  start and once a day, and the last good copy kept in the data folder. Without either the issuer does not start. To
  fetch it yourself, give a file with `--revocation-list status.json`; a newer one in its place is read within a minute.
- `--allow-software-attestation` also takes emulators. For development only: such a key proves nothing.
- Certificates for keys put in at the factory are accepted after their dates run out, as Google asks
  ([key attestation](https://developer.android.com/privacy-and-security/security-key-attestation)); the revocation list
  is what stops those.

To act as another phone, against an issuer that does not require attestation:

    cargo run --release -p unomaps-node --example phone -- report <node> <issuer> police <lat> <lon> [bearing]
    cargo run --release -p unomaps-node --example phone -- confirm <node> <issuer> <id>

`--route-tiles <folder>` hands out the router's tile folder (`tile_dir` in its settings) to phones that download an area,
so that they can route with no connection. It is bulky: about 200 MB for the area around Warsaw. Replace the tiles all
at once; a phone that sees a newer build fetches every area's tiles again.

`--places <folder>` hands out the lists written by `unomaps-importer --places` to the same phones, so that they can
search. About 115 MB for Poland.

`--restrictions restrictions.json` serves lorry limits by map cell, `--flights flights.json` declared drone flights and
`--hidden hidden.txt` takes markers down; the last two files are read again when they change.

### Truck routing
Build the router's tiles from an extract prepared by [tools/truck_tags.py](tools/truck_tags.py). Without it the router
ignores `maxweightrating` and `maxweight:hgv`, which is how Polish lorry weight signs are mapped, and sends 40 t trucks
past them.

    python server/tools/truck_tags.py poland.osm.pbf poland-trucks.osm.pbf

On Windows `valhalla_build_tiles` has crashed when it reached its tile enhancement stage on 16 threads; `-j 4` built.

The acceptance test asks the router for many routes as a 40 t truck and checks each against the limits:

    cargo run --release -p unomaps-core --example truck_routes -- restrictions.json http://127.0.0.1:8002 500

### Declared drone flights
A JSON list of `{"id", "lat", "lon", "radius_m", "from", "until"}`, times in Unix seconds. Other fields are dropped, so
that nothing about a pilot is passed on. Whatever converts a source into it needs that source's permission.

## Route, search and nearby places
A node asks them for the phone: `/v1/route` and `/v1/match` go to `--valhalla`, `/v1/search` and `/v1/reverse` to
`--photon`, `/v1/nearby` to `--overpass`, `/v1/reviews` (read by small area; a signed review to
publish) to `--reviews`. `/v1/wiki?page=pl:Title&lang=en` and
`/v1/wiki/picture` pass to `--wikipedia`. With that set, `/v1/photo?of=File:Name.jpg`, or `of=Q42` for a Wikidata item,
finds a place's photo on Wikimedia Commons with its author and licence. `/v1/charging?at=lat,lon` asks Open Charge Map what is at a charging station,
with your own key (free from openchargemap.org) in `UNOMAPS_OPENCHARGEMAP_KEY`; `?near=lat,lon` asks for those within
10 km, to mark a search's results in one question. Answers are cut to what the app shows and held for a day. It is
optional: without a key the node answers 501, the app asks its other nodes, and if none offers it shows the station
without these details. Their data carries each provider's licence, which the app shows beside it, and their fair-use
rules apply. `/v1/listed?at=lat,lon;…` answers from the `--places` lists with the places by those points that have
opening hours, a phone, a website or other details. Without the flag it answers 501. The services see the node, not the phone;
sealed through a relay, the node does not see the phone either. Questions and answers are not logged. A released app
asks only its nodes; a debug build falls back to the services themselves.

So that many users are not many questions to those services, a node holds their answers in memory, under a digest of the
question: routes 30 s, reviews 5 min (dropped when one is published), nearby places 1 h, search and charging stations a
day, Wikipedia a week. The same question asked by many at once goes out once. Each outside service also has a ceiling in
questions a minute from all phones together (photon 600, overpass 60, reviews 120, wikipedia 600, charging 60), set with
`--limit name=N`, 0 for none. Past it, or when a service fails, an older answer is given if there is one. Map matching is
not kept: no two traces are alike.

### Our own search and map database
`docker-compose.search.yml` adds Photon and Overpass beside the node, so that no public server is asked and no ceiling is
needed. In `.env`:

    COMPOSE_FILE=docker-compose.yml:docker-compose.search.yml

The first start downloads Poland (GraphHopper's Photon dump, 0.9 GB; Geofabrik's extract, 2 GB) and builds both
indexes; expect it to take hours and tens of GB. Other countries: `PHOTON_DUMP_URL`, `OVERPASS_PLANET_URL` and
`OVERPASS_DIFF_URL`. Overpass follows Geofabrik's daily changes; Photon's index stays as built until its volume is
deleted. They need Linux containers. Not yet run end to end.

## Traffic
Phones that opt in send pieces of road, each a message of its own under its own token: the way, the points driven
(within one H3 cell of resolution 8), the speed to 5 km/h and the minute. The first and last 300 m of a trip are not
sent, and pieces wait up to two minutes, shuffled. A queue (under 15 km/h) is news that cannot wait so long: on a
motorway or expressway it is sent within half a minute even from a standstill, on a main road once the car is 50 m on.
A node takes a piece only if its router puts it on the way named, so a node without `--valhalla` takes none, and draws
the road's shape as the router has it. A road is shown once `--min-samples` phones (3) have driven it in the same
quarter of an hour, at their median speed; one phone counts once. It goes once nothing is newer than 15 minutes, or
those passing since are clearly faster. Samples are held in memory and dropped after half an hour.
`GET /v1/traffic?c=<cells>` gives the roads with a level (0 free to 3 standing) against the router's usual speed, more
leniently on roads of up to 60 km/h.

To route by these speeds, give Valhalla a live-traffic file and the node the same one:

    valhalla_build_extract -c valhalla.json --with-traffic     # makes tiles.tar and an empty traffic.tar
    unomaps-node ... --valhalla http://127.0.0.1:8002 --traffic-tar traffic.tar

The node owns that file: it empties it when it starts. Valhalla keeps the last speeds written while the node is stopped.

To make a jam by hand (three runs make a road show):

    cargo run --release -p unomaps-node --example phone -- drive <node> <issuer> <valhalla> <km/h> <lat> <lon> <lat> <lon>

## Relay
Node and issuer each accept Oblivious HTTP (RFC 9458) at `/ohttp` and publish their key at `/ohttp/keys`; each prints the
key's fingerprint on start. A phone pointed at `<relay>/node` seals its request for the node, so the relay sees who asks
but not what, and the node sees what but not who. That holds only if different people run the two. A client can pin the
key by adding `#<fingerprint>` to the address.

## Trouble
- A stolen or misused issuer key: `unomaps-issuer --contact privacy@your.domain --data data/issuer --revoke-today`, then start the issuer again. Nodes
  drop the old key and what was accepted under it.
- A node that no longer trusts a key: `--distrust <fingerprint>`.
- Withdrawing keys even if the issuer's server is taken over: beforehand, on another machine, run
  `unomaps-issuer --new-revocation-key revoke.secret` and give the printed public key to nodes as `--revoker`. When needed,
  `unomaps-issuer --revoke <fingerprint> --revocation-key revoke.secret` prints a signed withdrawal; post it to any
  node's `/v1/revocations`. Nodes check the signature, drop the keys and what was sent under them, and pass it on.
- A node covers Poland by default; `--region <H3 cell, resolution 2>` changes that, and each region has its own gossip.

## How drivers find a server
Nothing finds servers by itself. A driver types the addresses in, opens a link, or picks from a published list.

- **A link:** `unomaps://server?node=<address>&issuer=<address>`, each address percent-encoded. The app's Servers page
  makes one from the servers in use. The driver is asked before it is used.
- **A list:** a signed file on any web host. Write `servers.json`:

      {"updated": 1766666666, "servers": [{"name": "…", "region": "…", "contact": "…",
        "node": "https://node.example/ohttp", "issuer": "https://issuer.example/ohttp"}]}

  `updated` is the time in Unix seconds; raise it each time, as the app refuses a list older than one it has seen. Sign
  it with a key kept off the web host, and build the app with the address of the file and the public key:

      cargo run -p unomaps-core --example server_list -- new-key list.secret
      cargo run -p unomaps-core --example server_list -- sign list.secret servers.json > servers.signed.json
      ./gradlew assembleRelease -PserversUrl=https://…/servers.signed.json -PserversKey=<public key>

A released app takes only `https` addresses, and a relayed one only with the key pinned. A node answers `/v1/trust` with
the fingerprints of the issuer keys it takes, so that the app can warn that reports would be refused.

A node answers `/v1/info`, and an issuer `/issuer/info`, with its `version`, the protocol number `api` and, for a
node, what it `offers`. The app's Servers page shows these and says when the two do not go together. The version is the
release's in the published image; in your own build set `UNOMAPS_VERSION`.

## Takedown
Every marker has an id in `/v1/cells`. Put it on a line of the `--hidden` file, with the reason after `#`, and the node
stops handing it out. It acts on this node only. `/v1/review` lists what drivers reported as wrong on the map.

## Load
    cargo run --release -p unomaps-node --example load -- <node> <issuer> 2000 30 100

On the development computer, 2,000 phones asking every four seconds (441 reads a second) got every answer, half within
2 ms and 99% within 10 ms; accepted reports took 21 ms (p50). Made-up places away from roads are refused, as they should
be. This is one machine on loopback: it says nothing about a real network or a month of data.

## Attackers
`cargo test -p unomaps-core --test simulator -- --nocapture` runs 1, 5 and 50 attacking phones against the real merging
rules, each using its whole budget:

| Phones | Fake markers | Of them confirmed | True reports removed, of 200, with 0 / 1 / 3 confirmations |
|---|---|---|---|
| 1 | 10 | 0 | 0 / 0 / 0 |
| 5 | 50 | 50 | 40 / 40 / 0 |
| 50 | 500 | 500 | 200 / 200 / 200 |

One phone can do little. Damage grows with the number of real phones an attacker holds, and fifty can fill a town with
confirmed fakes: the thresholds do not stop that, only the cost of the phones does.

## Tests
    cargo test --workspace

Two nodes staying in sync, a late node catching up, reading and reporting through the relay, withdrawn keys, camera
reports and far-away places, no self-confirmation, one vote per phone, merging, and the attestation checks.

## TLS and floods
All three take `--tls-cert chain.pem --tls-key key.pem` and then serve HTTPS; without them, plain HTTP. Each works on at
most 256 requests at once, and drops one not finished in 30 seconds. The relay, which alone sees phones' addresses, also lets one address (one /64 for IPv6) send
`--per-second` requests for good (20) and ten times as many at once; more are answered 429. It is kept in memory only.
A node or issuer open to phones without a relay has no per-address limit: put one in front.

A released build of the app takes a relayed address only with the server's key pinned (`#<fingerprint>`), since a relay
could otherwise hand out its own key and read everything.

## Security review
One review by a reader who did not write the code, of the design and code (not of the cryptographic libraries). Fixed
since: a phone confirming its own report with yesterday's tokens (a vote now counts only if signed with the credential
of the report's day); gossip and catching up skipping the road, cell and date checks; unlimited snapshots from a peer;
messages under withdrawn keys surviving a restart; the app throwing its tokens away when one node refused them;
attestation running without a revocation list.

A second pass over the servers, by their own author and so no more than that, fixed: requests that never finished
sending held their places for good; `/v1/snapshot` gave out single speed samples, which the traffic view hides until
enough phones have driven there; key files were readable by other users of the machine, and the issuer's could be left
half written.

Still open:
- **Trust stamps can be farmed** by two phones confirming each other; the daily token budgets are the only limit, and
  the cap of 5 held is kept by the app alone. The issuer takes a node's word on what was confirmed (`--node`), and
  could link a claim to the report it pays for, though not to a phone or to the stamps' later use.
- **A false report is still shown**, quietly, until it is denied or expires. Stamps decide who is believed at once,
  not who may speak.
- **Gossip takes connections from anyone.** Every message is checked like one from a phone, but a token holder can
  inject there without the relay's limit. Whoever joins also hears single speed samples as they pass.
- **One flooder can keep the routing proxy busy.** It passes on 32 questions at once and has no share per address.
- **What waits for review is public** (`/v1/review`): map errors with their place and time, though no name.
- **The issuer could mark a phone by giving it a key of its own.** The app does not compare the issuer's keys with
  what others see. It matters when the issuer and a node are run by the same people, as they are at first.
- **Speed samples say something.** A node that keeps what it gets could try to join neighbouring pieces by their times
  and places into a drive, more easily where few drive. Without a relay it also sees which address sent them.
- **Made-up traffic.** Three phones can colour a road, and with `--traffic-tar` turn routes away from it.
- **A second user or app clone on one phone may get a second day's tokens**, where attestation passes there.

## Do not put this on the internet yet
- **Attestation has never met a real phone.** It passes built test chains and an emulator (in the lenient mode).
- The review above is not an audit of the cryptography.

## Simplifications
- Traffic is asked for by map cell as JSON, not served as vector tiles
- No licensed traffic layer yet
- Every trusted issuer weighs the same, and an issuer a node was not told of is refused outright, not weighed low
- One "gone" shortens a marker's life but never removes it at once
- No Play Integrity check beside attestation
- Merging uses straight-line distance, not distance along the road, so that every node merges alike without a router
- Drivers who pass a report without answering count against it only if they switched that on, and only while nobody has
  confirmed it

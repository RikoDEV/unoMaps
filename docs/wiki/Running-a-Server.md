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
UNOMAPS_CONTACT=you@your.domain docker compose -f server/compose.yaml up --build
```

This starts a node and an issuer. It has no TLS and no attestation, so anyone can take any number of tokens. To add your
own search and map database, see
[compose.search.yaml](../../server/README.md#our-own-search-and-map-database).

## What a real one needs

1. `--require-attestation` on the issuer, with your app's signing digest and a revocation list.
2. TLS: `--tls-cert` and `--tls-key`.
3. A relay run by somebody else. Run by the same people as the node, it hides nothing from them.
4. A router (`--valhalla`), so that reports away from roads are refused.
5. A contact address that is read.

Every flag is explained in [server/README.md](../../server/README.md).

## Letting drivers find it

Nothing discovers servers by itself. Drivers type the addresses, open a link, or pick from a signed list that a build of
the app points at. See [how drivers find a server](../../server/README.md#how-drivers-find-a-server).

Nodes that name each other with `--peer` share reports. A node takes reports only from phones whose issuer it trusts.

## Looking after it

- [Takedown](../../server/README.md#takedown): hide a marker.
- [Trouble](../../server/README.md#trouble): a stolen issuer key, withdrawing keys.
- [Attackers](../../server/README.md#attackers): what fake reports the rules do and do not stop.

If you change the code and run it for others, the AGPL asks you to offer them your changes.

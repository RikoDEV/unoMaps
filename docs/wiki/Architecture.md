# Architecture

```mermaid
flowchart LR
    app[Android app<br/>+ Rust core]
    plugin[Plugins<br/>other apps] <--> app
    app -- sealed --> relay[Relay]
    relay --> node[Node]
    relay --> issuer[Issuer]
    node <--> peers[Other nodes]
    node --> services[Router, search,<br/>places, reviews]
    app --> tiles[Map tiles]
```

## The pieces

- **App** ([app](../../app/README.md)): Kotlin and Compose, with Android Auto.
- **Core** ([core](../../core)): Rust, shared by app and servers. It decides what to warn of, merges reports into markers
  and checks signatures, so that every node and phone agree.
- **Node, issuer, relay, importer** ([server](../../server/README.md)).

## Reports without accounts

1. The phone proves it is a real device and gets a day's tokens from the issuer. The issuer signs them blind, so it
   cannot recognise them later.
2. A report or vote spends a token. The node checks the signature, not who you are.
3. Nodes pass messages to each other, and each merges them by the same rules.
4. Phones read markers by map cell (H3).

The budgets and expiry times are what hold back spam. [What they do not stop](../../server/README.md#attackers) is
written down.

## Who sees what

Requests are sealed with Oblivious HTTP (RFC 9458). Through a relay run by somebody else, the relay sees who asks but not
what, and the node sees what but not who. Map tiles are fetched directly, so their provider sees the area you look at.

## Decentralised, and what that does not mean

Anyone can run a node and an issuer, and nodes that peer share reports. There is no automatic discovery: drivers are
[told about servers](../../server/README.md#how-drivers-find-a-server).

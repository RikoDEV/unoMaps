# Contributing

[Getting started](docs/wiki/Getting-Started.md) gets you building.

## Before a pull request

```sh
cargo test --workspace --locked
cargo clippy --workspace --all-targets --locked -- -D warnings
cd app && ./gradlew testDebugUnitTest assembleDebug assembleRelease
python .github/wiki.py check
```

## How the code is written

- What decides what a driver is told goes in `core`, so that every platform behaves the same.
- Every string the app shows is in both `values/strings.xml` and `values-pl/strings.xml`.
- A thing shown in one place (map, list, card, car screen, floating bubble) looks the same in all of them.
- A change to what data leaves the phone also changes the [privacy policy](docs/privacy-policy.md) and the privacy screen.
- Say what you checked and how, and what you did not.

## Documentation

Wiki pages are in [docs/wiki](docs/wiki). Link between pages with `[text](Page-Name.md)` and to other files of the
repository with `../../path`; publishing rewrites both.

## Commits and releases

Commit messages follow [Conventional Commits](https://www.conventionalcommits.org): the release is made from them.

| Message starts with | Release |
|---|---|
| `fix:` or `perf:` | patch, 0.1.0 to 0.1.1 |
| `feat:` | minor, 0.1.0 to 0.2.0 |
| `feat!:`, or a `BREAKING CHANGE:` footer | major, 0.1.0 to 1.0.0 |
| `docs:`, `chore:`, `ci:`, `test:`, `refactor:` | none |

A push to `main` that passes CI is released by [semantic-release](https://semantic-release.gitbook.io) as set in
`.releaserc.json`: a tag and a GitHub release with notes. The version is worked out first, so that the release is built while
the tests run; it is published only when they have all passed. It carries signed APKs if the repository has these secrets:

| Secret | What |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | the keystore file, in Base64 |
| `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` | as in `keystore.properties` |

Set the repository variables `NODE_URL`, `ISSUER_URL` and `VALHALLA_URL` to the HTTPS servers the app is built for.
Without them it looks for servers on a development computer and finds none.

## Licence

Contributions are under the licence of the part you change: AGPL-3.0-or-later, or Apache-2.0 for `app/plugin-api`.

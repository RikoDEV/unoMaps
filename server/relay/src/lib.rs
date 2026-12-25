//! Oblivious HTTP (RFC 9458) on the server side.
//!
//! `gateway` puts it in front of a node or issuer: requests arrive sealed, so whatever carried them could not read
//! them. `relay` is what someone else runs in between: it sees a phone's address and sealed bytes, and passes the
//! bytes on. Neither keeps any log. The privacy rests on the two not being run by the same people.

pub mod serve;

use std::collections::HashMap;
use std::io::Cursor;
use std::path::PathBuf;
use std::sync::Arc;

use axum::body::{Body, Bytes, to_bytes};
use axum::extract::{DefaultBodyLimit, Path, State};
use axum::http::{Request, StatusCode, header};
use axum::response::IntoResponse;
use axum::{Router, routing};
use ohttp::hpke::{Aead, Kdf, Kem};
use ohttp::{KeyConfig, Server, SymmetricSuite};
use tower::ServiceExt;

pub const REQUEST: &str = "message/ohttp-req";
pub const RESPONSE: &str = "message/ohttp-res";
/// A day's blinded tokens and a stretch of road to be matched are the largest things sent; a long route with its
/// alternatives the largest returned.
const LARGEST_REQUEST: usize = 256 * 1024;
const LARGEST_RESPONSE: usize = 32 * 1024 * 1024;

/// Writes a key or other secret, for its owner alone to read, and whole or not at all.
pub fn write_secret(file: &std::path::Path, bytes: &[u8]) -> std::io::Result<()> {
    use std::io::Write;
    let fresh = file.with_extension("new");
    let mut options = std::fs::OpenOptions::new();
    options.write(true).create(true).truncate(true);
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600);
    let mut written = options.open(&fresh)?;
    written.write_all(bytes)?;
    written.sync_all()?;
    std::fs::rename(fresh, file)
}

struct Gateway {
    server: Server,
    config: Vec<u8>,
    app: Router,
}

/// Adds `/ohttp/keys` and `/ohttp` to `app`. The key is derived from a secret kept in `secret_file`, so that it
/// stays the same over restarts and phones can pin it.
pub fn gateway(app: Router, secret_file: Option<PathBuf>) -> anyhow::Result<(Router, Vec<u8>)> {
    let secret: Vec<u8> = match &secret_file {
        Some(file) if file.exists() => std::fs::read(file)?,
        _ => {
            let fresh: Vec<u8> = (0..32).map(|_| rand::random()).collect();
            if let Some(file) = &secret_file {
                if let Some(parent) = file.parent() {
                    std::fs::create_dir_all(parent)?;
                }
                write_secret(file, &fresh)?;
            }
            fresh
        }
    };
    let suite = SymmetricSuite::new(Kdf::HkdfSha256, Aead::Aes128Gcm);
    let key = KeyConfig::derive(1, Kem::X25519Sha256, vec![suite], &secret)?;
    let server = Server::new(key)?;
    let config = server.config().encode()?;
    let state = Arc::new(Gateway { server, config: config.clone(), app: app.clone() });
    let sealed = Router::new()
        .route("/ohttp/keys", routing::get(|State(g): State<Arc<Gateway>>| async move { g.config.clone() }))
        .route("/ohttp", routing::post(open))
        .layer(DefaultBodyLimit::max(LARGEST_REQUEST))
        .with_state(state);
    Ok((app.merge(sealed), config))
}

async fn open(State(gateway): State<Arc<Gateway>>, sealed: Bytes) -> Result<impl IntoResponse, StatusCode> {
    let (plain, reply) = gateway.server.decapsulate(&sealed).map_err(|_| StatusCode::BAD_REQUEST)?;
    let inner = bhttp::Message::read_bhttp(&mut Cursor::new(&plain[..])).map_err(|_| StatusCode::BAD_REQUEST)?;
    let text = |bytes: Option<&[u8]>| bytes.and_then(|b| String::from_utf8(b.to_vec()).ok());
    let method = text(inner.control().method()).ok_or(StatusCode::BAD_REQUEST)?;
    let path = text(inner.control().path()).filter(|p| p.starts_with('/')).ok_or(StatusCode::BAD_REQUEST)?;
    let mut request = Request::builder().method(method.as_str()).uri(path);
    if let Some(kind) = text(inner.header().get(b"content-type")) {
        request = request.header(header::CONTENT_TYPE, kind);
    }
    let request = request.body(Body::from(inner.content().to_vec())).map_err(|_| StatusCode::BAD_REQUEST)?;
    let Ok(answer) = gateway.app.clone().oneshot(request).await;

    let status = bhttp::StatusCode::try_from(answer.status().as_u16()).map_err(|_| StatusCode::BAD_GATEWAY)?;
    let body = to_bytes(answer.into_body(), LARGEST_RESPONSE).await.map_err(|_| StatusCode::BAD_GATEWAY)?;
    let mut outer = bhttp::Message::response(status);
    outer.write_content(&body);
    let mut plain = Vec::new();
    outer.write_bhttp(bhttp::Mode::KnownLength, &mut plain).map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
    unomaps_core::oblivious::pad(&mut plain, unomaps_core::oblivious::ANSWER_BLOCK);
    let sealed = reply.encapsulate(&plain).map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
    Ok(([(header::CONTENT_TYPE, RESPONSE)], sealed))
}

struct Relay {
    /// By the name in the path: where that gateway is.
    targets: HashMap<String, String>,
    http: reqwest::Client,
}

/// `POST /{name}` carries a sealed request to that gateway; `GET /{name}/keys` fetches its key. Nothing else of the
/// phone's request goes on: no headers, no address.
pub fn relay(targets: HashMap<String, String>) -> anyhow::Result<Router> {
    let http = reqwest::Client::builder().timeout(std::time::Duration::from_secs(20)).build()?;
    Ok(Router::new()
        .route(
            "/{name}/keys",
            routing::get(|State(r): State<Arc<Relay>>, Path(name): Path<String>| async move {
                let target = r.targets.get(&name).ok_or(StatusCode::NOT_FOUND)?;
                pass(r.http.get(format!("{target}/ohttp/keys"))).await
            }),
        )
        .route(
            "/{name}",
            routing::post(|State(r): State<Arc<Relay>>, Path(name): Path<String>, sealed: Bytes| async move {
                let target = r.targets.get(&name).ok_or(StatusCode::NOT_FOUND)?;
                pass(r.http.post(format!("{target}/ohttp")).header(header::CONTENT_TYPE, REQUEST).body(sealed)).await
            }),
        )
        .layer(DefaultBodyLimit::max(LARGEST_REQUEST))
        .with_state(Arc::new(Relay { targets, http })))
}

async fn pass(request: reqwest::RequestBuilder) -> Result<Vec<u8>, StatusCode> {
    let answer = request.send().await.map_err(|_| StatusCode::BAD_GATEWAY)?;
    if !answer.status().is_success() {
        return Err(StatusCode::BAD_GATEWAY);
    }
    Ok(answer.bytes().await.map_err(|_| StatusCode::BAD_GATEWAY)?.to_vec())
}

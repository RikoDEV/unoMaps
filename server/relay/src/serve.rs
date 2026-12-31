//! Listening, the same for the relay, a node and an issuer: TLS if a certificate is given, a cap on requests in
//! hand, and for the relay, which alone sees phones' addresses, a limit on each address.

use std::collections::HashMap;
use std::net::{IpAddr, Ipv6Addr, SocketAddr};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use axum::Router;
use axum::extract::{ConnectInfo, Request, State};
use axum::http::StatusCode;
use axum::middleware::{Next, from_fn_with_state};
use axum::response::Response;
use axum_server::tls_rustls::RustlsConfig;
use tower::limit::GlobalConcurrencyLimitLayer;

/// Requests being worked on at once; the rest wait.
const AT_ONCE: usize = 256;
/// A request not done by now is dropped, or a few hundred that never finish sending would hold every place.
const PATIENCE: Duration = Duration::from_secs(30);
/// Addresses remembered. When full, those not heard from lately are forgotten.
const REMEMBERED: usize = 100_000;

/// A certificate chain and its key, PEM files.
pub struct Tls {
    pub certificate: PathBuf,
    pub key: PathBuf,
}

/// Each address may send `burst` requests at once and `per_second` for good. Many phones can share one address behind
/// a mobile carrier, so these are for stopping floods, not for rationing. Kept in memory only, never written down.
pub struct Limit {
    per_second: f64,
    burst: f64,
    seen: Mutex<HashMap<IpAddr, (f64, Instant)>>,
}

impl Limit {
    pub fn new(per_second: u32) -> Arc<Limit> {
        let per_second = f64::from(per_second.max(1));
        Arc::new(Limit { per_second, burst: per_second * 10.0, seen: Mutex::default() })
    }

    pub fn allows(&self, address: IpAddr, now: Instant) -> bool {
        // One household or phone has a whole IPv6 /64 to pick addresses from.
        let address = match address {
            IpAddr::V6(v6) => IpAddr::V6(Ipv6Addr::from_bits(v6.to_bits() & (u128::MAX << 64))),
            v4 => v4,
        };
        let mut seen = self.seen.lock().unwrap();
        if seen.len() >= REMEMBERED && !seen.contains_key(&address) {
            seen.retain(|_, (_, at)| now.duration_since(*at).as_secs_f64() * self.per_second < self.burst);
            if seen.len() >= REMEMBERED {
                seen.clear();
            }
        }
        let (left, at) = seen.entry(address).or_insert((self.burst, now));
        *left = (*left + now.duration_since(*at).as_secs_f64() * self.per_second).min(self.burst);
        *at = now;
        let allowed = *left >= 1.0;
        if allowed {
            *left -= 1.0;
        }
        allowed
    }
}

async fn limited(
    State(limit): State<Arc<Limit>>,
    ConnectInfo(from): ConnectInfo<SocketAddr>,
    request: Request,
    next: Next,
) -> Result<Response, StatusCode> {
    match limit.allows(from.ip(), Instant::now()) {
        true => Ok(next.run(request).await),
        false => Err(StatusCode::TOO_MANY_REQUESTS),
    }
}

async fn timely(State(patience): State<Duration>, request: Request, next: Next) -> Result<Response, StatusCode> {
    tokio::time::timeout(patience, next.run(request)).await.map_err(|_| StatusCode::REQUEST_TIMEOUT)
}

/// The e-mail address of whoever runs a server, which each must declare and the app shows with its privacy policy.
pub fn contact_address(text: &str) -> Result<String, String> {
    let good = |(name, host): (&str, &str)| {
        !name.is_empty() && !host.contains('@') && host.split('.').count() > 1 && host.split('.').all(|p| !p.is_empty())
    };
    let plain = text.len() <= 254 && text.chars().all(|c| c.is_ascii_graphic() && !"<>()[],;:\\\"".contains(c));
    match plain && text.split_once('@').is_some_and(good) {
        true => Ok(text.to_string()),
        false => Err("an e-mail address people can write to, such as privacy@your.domain".to_string()),
    }
}

/// The protocol between the app and these servers. Raised when one could no longer work with the other as it was.
pub const API: u32 = 1;

/// What a server is, so that the app can say whether the two go together.
#[derive(Clone, serde::Serialize)]
pub struct Info {
    /// The release this was built as.
    pub version: &'static str,
    pub api: u32,
    /// The optional things this one has been set up to do.
    pub offers: Vec<&'static str>,
}

/// Answers `path` with what this server is.
pub fn info_route(path: &str, offers: Vec<&'static str>) -> Router {
    // A release's image is built with its number; anything else is what the sources say.
    let version = option_env!("UNOMAPS_VERSION").filter(|v| !v.is_empty()).unwrap_or(env!("CARGO_PKG_VERSION"));
    let answer = axum::Json(Info { version, api: API, offers });
    Router::new().route(path, axum::routing::get(move || std::future::ready(answer.clone())))
}

/// Answers `path` with the operator's address.
pub fn contact_route(path: &str, contact: String) -> Router {
    let answer = axum::Json(std::collections::HashMap::from([("contact", contact)]));
    Router::new().route(path, axum::routing::get(move || std::future::ready(answer.clone())))
}

pub async fn serve(listen: &str, app: Router, tls: Option<Tls>, limit: Option<Arc<Limit>>) -> anyhow::Result<()> {
    // The limit goes outside: a request is timed once it has a place.
    let mut app = app.layer(from_fn_with_state(PATIENCE, timely)).layer(GlobalConcurrencyLimitLayer::new(AT_ONCE));
    if let Some(limit) = limit {
        app = app.layer(from_fn_with_state(limit, limited));
    }
    let service = app.into_make_service_with_connect_info::<SocketAddr>();
    let listener = std::net::TcpListener::bind(listen)?;
    listener.set_nonblocking(true)?;
    println!("listening on {}{}", listener.local_addr()?, if tls.is_some() { " with TLS" } else { "" });
    match tls {
        Some(tls) => {
            // Two libraries bring two sets of cryptography; say which.
            let _ = rustls::crypto::aws_lc_rs::default_provider().install_default();
            let config = RustlsConfig::from_pem_file(&tls.certificate, &tls.key).await?;
            axum_server::from_tcp_rustls(listener, config)?.serve(service).await?;
        }
        None => axum_server::from_tcp(listener)?.serve(service).await?,
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use tower::ServiceExt;

    #[tokio::test]
    async fn a_request_that_never_finishes_is_dropped() {
        let stuck = Router::new()
            .route("/", axum::routing::get(std::future::pending::<()>))
            .layer(from_fn_with_state(Duration::from_millis(20), timely));
        let request = Request::builder().uri("/").body(axum::body::Body::empty()).unwrap();
        assert_eq!(stuck.oneshot(request).await.unwrap().status(), StatusCode::REQUEST_TIMEOUT);
    }

    #[test]
    fn only_an_address_that_can_be_written_to_is_taken() {
        assert!(contact_address("privacy@example.org").is_ok());
        for bad in ["", "privacy", "@example.org", "a@b", "a@b.", "a b@example.org", "a@b@example.org", "<a@example.org>"] {
            assert!(contact_address(bad).is_err(), "{bad}");
        }
    }

    #[test]
    fn a_flood_from_one_address_is_stopped_and_others_are_not() {
        let limit = Limit::new(2);
        let now = Instant::now();
        let one: IpAddr = "10.0.0.1".parse().unwrap();
        assert!((0..20).all(|_| limit.allows(one, now)));
        assert!(!limit.allows(one, now));
        assert!(limit.allows("10.0.0.2".parse().unwrap(), now));
        assert!(limit.allows(one, now + Duration::from_secs(1)));
        // The same /64 is the same sender.
        let v6 = |end| format!("2001:db8::{end}").parse::<IpAddr>().unwrap();
        assert!((0..20).all(|_| limit.allows(v6(1), now)));
        assert!(!limit.allows(v6(2), now));
    }
}

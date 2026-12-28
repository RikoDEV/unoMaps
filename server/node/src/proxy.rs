//! Route, map matching, search, nearby places, reviews, Wikipedia, photos and charging stations on a phone's behalf, so
//! that the services behind them see the node and never the phone. Sealed through a relay, the node in turn sees the question but
//! not who asked. Nothing of a question or an answer is written down or logged; answers are held in memory for a while
//! (see `answers`), so that a service is not asked twice what it has just said.

use std::collections::HashMap;
use std::sync::Arc;

use axum::body::Bytes;
use axum::extract::{Query, RawQuery, State};
use axum::http::{StatusCode, header};
use axum::{Router, routing};
use tokio::sync::Semaphore;

use crate::Node;
use crate::answers::{self, Answers, Service};

/// Questions passed on at once, so that this node cannot be used to flood the services behind it.
const AT_ONCE: usize = 32;
/// The largest answer passed back: a long route with its alternatives.
const LARGEST: usize = 24 * 1024 * 1024;
const LONGEST_QUERY: usize = 2_000;
/// A signed review: 1000 letters of opinion, its key twice over and the signature fit well within this.
const LONGEST_REVIEW: usize = 12_000;
/// The widest and tallest area reviews may be asked for, in degrees.
const WIDEST: f64 = 0.25;
/// Where Wikipedia's pictures are; nothing else is fetched for a phone by its address.
const PICTURES: [&str; 2] = ["upload.wikimedia.org", "thumb.wikimedia.org"];
/// An answer on its way back to the phone.
type Passed = ([(header::HeaderName, &'static str); 1], Vec<u8>);

struct Proxy {
    node: Arc<Node>,
    busy: Semaphore,
    http: reqwest::Client,
    answers: Answers,
}

pub fn router(node: Arc<Node>) -> Router {
    let http = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(20))
        // No name that says which app or which node: the services learn no more than they must.
        .user_agent("maps-node")
        .build()
        .expect("HTTP client");
    let proxy = Arc::new(Proxy { answers: Answers::new(node.config().limits.clone()), node, busy: Semaphore::new(AT_ONCE), http });
    Router::new()
        .route("/v1/route", routing::post(|State(p): State<Arc<Proxy>>, body: Bytes| async move {
            p.route(body).await
        }))
        .route("/v1/match", routing::post(|State(p): State<Arc<Proxy>>, body: Bytes| async move {
            p.matched(body).await
        }))
        .route("/v1/search", routing::get(|State(p): State<Arc<Proxy>>, RawQuery(q): RawQuery| async move {
            p.photon("api", q).await
        }))
        .route("/v1/reverse", routing::get(|State(p): State<Arc<Proxy>>, RawQuery(q): RawQuery| async move {
            p.photon("reverse", q).await
        }))
        .route("/v1/nearby", routing::post(|State(p): State<Arc<Proxy>>, body: Bytes| async move {
            let url = p.node.config().overpass.clone().ok_or(StatusCode::NOT_IMPLEMENTED)?;
            // Only the small kind of question the app asks.
            if body.len() > LONGEST_QUERY || !body.starts_with(b"data=%5Bout%3Ajson%5D") {
                return Err(StatusCode::BAD_REQUEST);
            }
            let request = p.http.post(url).header(header::CONTENT_TYPE, "application/x-www-form-urlencoded").body(body);
            p.kept(answers::NEARBY, request).await
        }))
        .route(
            "/v1/reviews",
            routing::get(|State(p): State<Arc<Proxy>>, RawQuery(q): RawQuery| async move {
                let base = p.node.config().reviews.clone().ok_or(StatusCode::NOT_IMPLEMENTED)?;
                let [w, s, e, n] = q.as_deref().and_then(area).ok_or(StatusCode::BAD_REQUEST)?;
                let url = format!("{base}/reviews?bbox={w},{s},{e},{n}&latest_edits_only=true&limit=1000");
                p.kept(answers::REVIEWS, p.http.get(url)).await
            })
            // Signed by the phone, so the node can neither change it nor say who else wrote what.
            .post(|State(p): State<Arc<Proxy>>, body: Bytes| async move {
                let base = p.node.config().reviews.clone().ok_or(StatusCode::NOT_IMPLEMENTED)?;
                if !signed_token(&body) {
                    return Err(StatusCode::BAD_REQUEST);
                }
                let request = p.http.post(format!("{base}/submit")).header(header::CONTENT_TYPE, "text/plain").body(body);
                let answer = p.pass(request).await?;
                // So that what was just written is there to be read.
                p.answers.forget(answers::REVIEWS);
                Ok(answer)
            }),
        )
        // `page` as OpenStreetMap writes it, `pl:Zamek Królewski`; `lang` is the reader's, taken if there is such a page.
        .route("/v1/wiki", routing::get(|State(p): State<Arc<Proxy>>, Query(q): Query<HashMap<String, String>>| async move {
            let base = p.node.config().wikipedia.clone().ok_or(StatusCode::NOT_IMPLEMENTED)?;
            let (lang, title) = q.get("page").and_then(|page| page.split_once(':')).ok_or(StatusCode::BAD_REQUEST)?;
            if !language(lang) || title.is_empty() || title.len() > 255 || title == "." || title == ".." {
                return Err(StatusCode::BAD_REQUEST);
            }
            let (mut lang, mut title) = (lang.to_string(), title.to_string());
            if let Some(wanted) = q.get("lang").filter(|w| language(w) && **w != lang)
                && let Some(other) = p.translated(&base, &lang, &title, wanted).await
            {
                (lang, title) = (wanted.clone(), other);
            }
            let mut url = site(&base, &lang)?;
            url.path_segments_mut()
                .map_err(|_| StatusCode::BAD_GATEWAY)?
                .pop_if_empty()
                .extend(["api", "rest_v1", "page", "summary", &title.replace(' ', "_")]);
            p.kept(answers::WIKIPEDIA, p.http.get(url)).await
        }))
        .route("/v1/wiki/picture", routing::get(|State(p): State<Arc<Proxy>>, Query(q): Query<HashMap<String, String>>| async move {
            p.node.config().wikipedia.as_ref().ok_or(StatusCode::NOT_IMPLEMENTED)?;
            let url = q.get("url").and_then(|u| picture(u)).ok_or(StatusCode::BAD_REQUEST)?;
            let (_, bytes) = p.kept(answers::WIKIPEDIA, p.http.get(url)).await?;
            Ok::<_, StatusCode>(([(header::CONTENT_TYPE, "application/octet-stream")], bytes))
        }))
        // `of` as OpenStreetMap writes it: `File:Zamek.jpg` of Wikimedia Commons, or the place's Wikidata item, `Q42`.
        .route("/v1/photo", routing::get(|State(p): State<Arc<Proxy>>, Query(q): Query<HashMap<String, String>>| async move {
            p.photo(q.get("of").ok_or(StatusCode::BAD_REQUEST)?).await
        }))
        .route("/v1/charging", routing::get(|State(p): State<Arc<Proxy>>, Query(q): Query<HashMap<String, String>>| async move {
            p.charging(q.get("at").map(String::as_str), q.get("near").map(String::as_str)).await
        }))
        .with_state(proxy)
}

/// `lat,lon` rounded to so many places: four is about ten metres, two about a kilometre.
fn spot(at: &str, places: usize) -> Option<(String, String)> {
    let (lat, lon) = at.split_once(',')?;
    let (lat, lon): (f64, f64) = (lat.parse().ok()?, lon.parse().ok()?);
    ((-90.0..=90.0).contains(&lat) && (-180.0..=180.0).contains(&lon)).then(|| (format!("{lat:.places$}"), format!("{lon:.places$}")))
}

/// Of each station, only what the app shows: an area's worth of the whole record is a megabyte over a phone line.
fn trimmed(body: &[u8]) -> Option<Vec<u8>> {
    let stations: Vec<serde_json::Value> = serde_json::from_slice(body).ok()?;
    let only = |from: &serde_json::Value, keys: &[&str]| -> serde_json::Value {
        keys.iter().filter_map(|&key| Some((key.to_string(), from.get(key)?.clone()))).collect::<serde_json::Map<_, _>>().into()
    };
    let stations: Vec<serde_json::Value> = stations
        .iter()
        .map(|station| {
            let mut short = only(station, &["ID", "NumberOfPoints", "UsageCost", "DateLastVerified"]);
            for (part, keys) in [
                ("AddressInfo", &["Latitude", "Longitude"][..]),
                ("OperatorInfo", &["Title"]),
                ("StatusType", &["IsOperational"]),
                ("DataProvider", &["Title", "License"]),
            ] {
                if let Some(of) = station.get(part) {
                    short[part] = only(of, keys);
                }
            }
            if let Some(plugs) = station.get("Connections").and_then(|c| c.as_array()) {
                short["Connections"] = plugs
                    .iter()
                    .map(|plug| {
                        let mut short = only(plug, &["PowerKW", "Quantity"]);
                        if let Some(kind) = plug.get("ConnectionType") {
                            short["ConnectionType"] = only(kind, &["Title"]);
                        }
                        short
                    })
                    .collect();
            }
            short
        })
        .collect();
    serde_json::to_vec(&stations).ok()
}

/// A language's part of Wikipedia's address: letters and dashes, so that it cannot name another host.
fn language(code: &str) -> bool {
    (2..=12).contains(&code.len()) && code.bytes().all(|b| b.is_ascii_lowercase() || b == b'-') && !code.starts_with('-')
}

fn site(base: &str, lang: &str) -> Result<reqwest::Url, StatusCode> {
    reqwest::Url::parse(&base.replace("{lang}", lang)).map_err(|_| StatusCode::BAD_GATEWAY)
}

/// Wikipedia's sister `commons.wikimedia.org` or `www.wikidata.org`, asked the way all of them are.
fn sister(base: &str, name: &str, query: &[(&str, &str)]) -> Result<reqwest::Url, StatusCode> {
    let mut url = match base.contains("{lang}.wikipedia.org") {
        true => reqwest::Url::parse(&format!("https://{name}")).map_err(|_| StatusCode::BAD_GATEWAY)?,
        false => site(base, name)?,
    };
    url.path_segments_mut().map_err(|_| StatusCode::BAD_GATEWAY)?.pop_if_empty().extend(["w", "api.php"]);
    url.query_pairs_mut().extend_pairs([("format", "json"), ("formatversion", "2")]).extend_pairs(query);
    Ok(url)
}

/// The words of a scrap of HTML, as authors sign themselves on Commons.
fn plain(html: &str) -> String {
    let mut words = String::new();
    let mut inside = false;
    for c in html.chars() {
        match c {
            '<' => inside = true,
            '>' if inside => {
                inside = false;
                words.push(' ');
            }
            _ if !inside => words.push(c),
            _ => {}
        }
    }
    for (code, letter) in [("&nbsp;", " "), ("&quot;", "\""), ("&#39;", "'"), ("&#039;", "'"), ("&lt;", "<"), ("&gt;", ">"), ("&amp;", "&")] {
        words = words.replace(code, letter);
    }
    words.split_whitespace().collect::<Vec<_>>().join(" ").chars().take(100).collect()
}

/// The picture Wikidata has of an item: the one marked as best, else the first.
fn pictured(claims: &serde_json::Value) -> Option<String> {
    let all = claims["claims"]["P18"].as_array()?;
    let best = all.iter().find(|claim| claim["rank"] == "preferred").or(all.first())?;
    best["mainsnak"]["datavalue"]["value"].as_str().map(String::from)
}

/// Where a photo is, and whose: its licence asks for the author's name, so without a licence there is no photo.
fn credited(answer: &serde_json::Value) -> Option<serde_json::Value> {
    let info = &answer["query"]["pages"][0]["imageinfo"][0];
    let about = |key: &str| info["extmetadata"][key]["value"].as_str().map(plain).filter(|s| !s.is_empty());
    Some(serde_json::json!({
        "url": info["thumburl"].as_str()?,
        "page": info["descriptionurl"].as_str()?,
        "author": about("Artist"),
        "licence": about("LicenseShortName")?,
    }))
}

/// The address to fetch a picture from, without the tracking that comes attached to it.
fn picture(url: &str) -> Option<reqwest::Url> {
    let mut url = reqwest::Url::parse(url).ok().filter(|_| url.len() <= LONGEST_QUERY)?;
    let ours = url.scheme() == "https"
        && url.port().is_none()
        && url.host_str().is_some_and(|host| PICTURES.contains(&host))
        // Parsing has already worked out any `..`.
        && url.path().starts_with("/wikipedia/");
    url.set_query(None);
    url.set_fragment(None);
    ours.then_some(url)
}

/// `bbox=west,south,east,north`, if that is all the question holds and the area is a small one.
fn area(query: &str) -> Option<[f64; 4]> {
    let sides: Vec<f64> = query.strip_prefix("bbox=")?.split(',').map(|s| s.parse().ok()).collect::<Option<_>>()?;
    let [west, south, east, north] = sides[..] else { return None };
    let on_earth = west >= -180.0 && east <= 180.0 && south >= -90.0 && north <= 90.0;
    let small = (0.0..=WIDEST).contains(&(east - west)) && (0.0..=WIDEST).contains(&(north - south));
    (on_earth && small).then_some([west, south, east, north])
}

/// Three dot-separated parts of base64url: a signed token and nothing else.
fn signed_token(body: &[u8]) -> bool {
    body.len() <= LONGEST_REVIEW
        && body.split(|&b| b == b'.').count() == 3
        && body.split(|&b| b == b'.').all(|part| {
            !part.is_empty() && part.iter().all(|b| b.is_ascii_alphanumeric() || *b == b'-' || *b == b'_')
        })
}

impl Proxy {
    /// What the page is called on the reader's Wikipedia, if it has one there.
    async fn translated(&self, base: &str, lang: &str, title: &str, wanted: &str) -> Option<String> {
        let mut url = site(base, lang).ok()?;
        url.path_segments_mut().ok()?.pop_if_empty().extend(["w", "api.php"]);
        url.query_pairs_mut().extend_pairs([
            ("action", "query"),
            ("format", "json"),
            ("formatversion", "2"),
            ("prop", "langlinks"),
            ("redirects", "1"),
            ("lllang", wanted),
            ("titles", title),
        ]);
        let (_, body) = self.kept(answers::WIKIPEDIA, self.http.get(url)).await.ok()?;
        let answer: serde_json::Value = serde_json::from_slice(&body).ok()?;
        answer["query"]["pages"][0]["langlinks"][0]["title"].as_str().map(String::from)
    }

    /// A photo of a place, with its author and licence. The phone fetches it as it does Wikipedia's pictures.
    async fn photo(&self, of: &str) -> Result<Passed, StatusCode> {
        let base = self.node.config().wikipedia.as_ref().ok_or(StatusCode::NOT_IMPLEMENTED)?;
        let ask = async |url| -> Result<serde_json::Value, StatusCode> {
            let (_, body) = self.kept(answers::WIKIPEDIA, self.http.get(url)).await?;
            serde_json::from_slice(&body).map_err(|_| StatusCode::BAD_GATEWAY)
        };
        let item = of.strip_prefix('Q').is_some_and(|n| (1..=12).contains(&n.len()) && n.bytes().all(|b| b.is_ascii_digit()));
        let file = if item {
            let claims = ask(sister(base, "www.wikidata.org", &[("action", "wbgetclaims"), ("entity", of), ("property", "P18")])?);
            pictured(&claims.await?).ok_or(StatusCode::NOT_FOUND)?
        } else {
            of.strip_prefix("File:").ok_or(StatusCode::BAD_REQUEST)?.to_string()
        };
        // A bar would ask for several files at once.
        if file.is_empty() || file.len() > 255 || file.contains('|') {
            return Err(StatusCode::BAD_REQUEST);
        }
        let title = format!("File:{file}");
        let answer = ask(sister(base, "commons.wikimedia.org", &[
            ("action", "query"),
            ("prop", "imageinfo"),
            ("iiprop", "url|extmetadata"),
            // One of the widths Wikimedia keeps ready.
            ("iiurlwidth", "960"),
            ("iiextmetadatafilter", "Artist|LicenseShortName"),
            ("titles", &title),
        ])?);
        let photo = credited(&answer.await?).ok_or(StatusCode::NOT_FOUND)?;
        Ok(([(header::CONTENT_TYPE, "application/json")], photo.to_string().into_bytes()))
    }

    /// The stations Open Charge Map has `at` a spot, or `near` it for marking a whole search's results at once. The
    /// size of either question is set here, not by the phone, and the wider one is asked from a rougher spot.
    async fn charging(&self, at: Option<&str>, near: Option<&str>) -> Result<Passed, StatusCode> {
        let config = self.node.config();
        let (base, key) = config.charging.as_ref().zip(config.charging_key.as_ref()).ok_or(StatusCode::NOT_IMPLEMENTED)?;
        let (spot, distance, most) = match (at, near) {
            (Some(at), None) => (spot(at, 4), "0.15", "10"),
            (None, Some(near)) => (spot(near, 2), "10", "500"),
            _ => (None, "", ""),
        };
        let (lat, lon) = spot.ok_or(StatusCode::BAD_REQUEST)?;
        let mut url = reqwest::Url::parse(&format!("{base}/poi")).map_err(|_| StatusCode::BAD_GATEWAY)?;
        url.query_pairs_mut().extend_pairs([
            ("latitude", lat.as_str()),
            ("longitude", lon.as_str()),
            ("distance", distance),
            ("distanceunit", "km"),
            ("maxresults", most),
            ("compact", "false"),
            ("verbose", "false"),
        ]);
        // In a header, not the address, which is what gets written into logs along the way.
        let request = self.http.get(url).header("X-API-Key", key);
        self.kept_as(answers::CHARGING, request, |body| trimmed(&body)).await
    }

    /// The same route asked for again within moments, as a preview and then the drive do, is worked out once.
    async fn route(&self, body: Bytes) -> Result<Passed, StatusCode> {
        self.kept(answers::ROUTES, self.valhalla("route", body)?).await
    }

    /// A trip's own trace: no two are alike, so none is kept.
    async fn matched(&self, body: Bytes) -> Result<Passed, StatusCode> {
        self.pass(self.valhalla("trace_attributes", body)?).await
    }

    fn valhalla(&self, what: &str, body: Bytes) -> Result<reqwest::RequestBuilder, StatusCode> {
        let base = self.node.config().valhalla.as_ref().ok_or(StatusCode::NOT_IMPLEMENTED)?;
        Ok(self.http.post(format!("{base}/{what}")).header(header::CONTENT_TYPE, "application/json").body(body))
    }

    async fn photon(&self, what: &str, query: Option<String>) -> Result<Passed, StatusCode> {
        let base = self.node.config().photon.as_ref().ok_or(StatusCode::NOT_IMPLEMENTED)?;
        let query = query.filter(|q| q.len() <= LONGEST_QUERY).ok_or(StatusCode::BAD_REQUEST)?;
        self.kept(answers::SEARCH, self.http.get(format!("{base}/{what}?{query}"))).await
    }

    /// `pass`, unless the same was answered lately.
    async fn kept(&self, service: Service, request: reqwest::RequestBuilder) -> Result<Passed, StatusCode> {
        self.kept_as(service, request, Some).await
    }

    /// The same, with the answer made over by `shape` before it is kept.
    async fn kept_as(
        &self, service: Service, request: reqwest::RequestBuilder, shape: fn(Vec<u8>) -> Option<Vec<u8>>,
    ) -> Result<Passed, StatusCode> {
        let asked = request.try_clone().and_then(|r| r.build().ok()).ok_or(StatusCode::BAD_GATEWAY)?;
        let key = answers::key(&[
            asked.method().as_str().as_bytes(),
            asked.url().as_str().as_bytes(),
            asked.body().and_then(|body| body.as_bytes()).unwrap_or_default(),
        ]);
        let ask = async { shape(self.pass(request).await?.1).ok_or(StatusCode::BAD_GATEWAY) };
        let body = self.answers.get(service, key, ask).await?;
        Ok(([(header::CONTENT_TYPE, "application/json")], body.to_vec()))
    }

    async fn pass(&self, request: reqwest::RequestBuilder) -> Result<Passed, StatusCode> {
        let _room = self.busy.try_acquire().map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
        let mut response = request.send().await.map_err(|_| StatusCode::BAD_GATEWAY)?;
        let status = response.status().as_u16();
        let mut body = Vec::new();
        while let Some(chunk) = response.chunk().await.map_err(|_| StatusCode::BAD_GATEWAY)? {
            if body.len() + chunk.len() > LARGEST {
                return Err(StatusCode::BAD_GATEWAY);
            }
            body.extend_from_slice(&chunk);
        }
        // "No route there" and the like are answers for the phone to read; anything else is this side's trouble.
        match status {
            200 => Ok(([(header::CONTENT_TYPE, "application/json")], body)),
            400 => Err(StatusCode::BAD_REQUEST),
            429 => Err(StatusCode::TOO_MANY_REQUESTS),
            _ => Err(StatusCode::BAD_GATEWAY),
        }
    }
}

//! A unoMaps node: takes reports and votes, shares them with other nodes, and serves the markers.
//!
//! Sharing is iroh gossip for speed, and a periodic fetch of each known peer's messages so that a node that was away
//! or missed a message still ends up with the same set.

pub mod incidents;
mod flights;
mod hidden;
mod presence;
mod tiles;
mod limits;
pub mod live;
mod answers;
pub use answers::NAMES as SERVICES;
pub mod proxy;
pub mod store;
pub mod traffic;

use std::collections::{BTreeMap, HashSet};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::body::Bytes;
use axum::{Json, Router, extract::Path, extract::Query, extract::RawQuery, extract::State, http::StatusCode, http::header, routing};
use futures_lite::StreamExt;
use iroh::{Endpoint, EndpointAddr, address_lookup::memory::MemoryLookup, endpoint::presets, protocol};
use iroh_gossip::{Event, Gossip, GossipSender, TopicId};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use unomaps_core::revocation::Revocation;
use unomaps_core::cameras::{Camera, Cameras};
use unomaps_core::crypto::{IssuerKeys, verify};
use unomaps_core::geo::{cell_of, metres, region_of, regions_in, turn};
use unomaps_core::merge::Marker;
use unomaps_core::stamp::{StampKey, stamped};
use unomaps_core::message::{Batch, Body, Kind, Message, Report};

use store::{Insert, Store};

/// Launch is Poland only: the box whose regions a node covers unless told otherwise.
const POLAND: (f64, f64, f64, f64) = (49.0, 14.1, 54.9, 24.2);
/// A reported camera this near an imported one is the same camera.
const SAME_CAMERA: f64 = 300.0;
/// A phone's clock may be this far out.
const CLOCK_SLACK: u64 = 600;
const REPORTS_PER_CELL: usize = 500;
/// What a peer may send in one catching up.
const LARGEST_SNAPSHOT: usize = 32 * 1024 * 1024;
/// How many refused messages are remembered, so that they are not checked over and over.
const REFUSED_KEPT: usize = 100_000;
const REVOCATIONS: &str = "revocations.json";

pub fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_secs()
}

fn today() -> u32 {
    (now() / 86_400) as u32
}

#[derive(Default, Clone)]
pub struct Config {
    /// Issuers whose tokens this node takes.
    pub issuers: Vec<String>,
    /// Other nodes, by their HTTP address.
    pub peers: Vec<String>,
    pub data: Option<PathBuf>,
    pub cameras: Option<PathBuf>,
    /// The importer's lorry limits.
    pub restrictions: Option<PathBuf>,
    /// The router's tile folder, handed to phones that route by themselves offline.
    pub route_tiles: Option<PathBuf>,
    /// The importer's lists of places, handed to phones that search by themselves offline.
    pub places: Option<PathBuf>,
    /// Declared drone flights, in the format of `flights`.
    pub flights: Option<PathBuf>,
    /// Markers taken down, in the format of `hidden`.
    pub hidden: Option<PathBuf>,
    /// The road authority's incidents: the feed's address, or a saved copy.
    pub incidents: Option<String>,
    /// Used to refuse reports that are nowhere near a road, and to route for phones.
    pub valhalla: Option<String>,
    /// Place search (Photon) and nearby places (Overpass), passed on for phones.
    pub photon: Option<String>,
    pub overpass: Option<String>,
    /// The Mangrove Reviews API, where reviews of places are read and published.
    pub reviews: Option<String>,
    /// Wikipedia, with `{lang}` where the language goes, for a few words and a picture about places.
    pub wikipedia: Option<String>,
    /// Open Charge Map's API and this operator's key to it, for what is at a charging station. Without the key the node
    /// does not offer it.
    pub charging: Option<String>,
    pub charging_key: Option<String>,
    /// Questions a minute a service behind the node may be asked, by its name, in place of the usual.
    pub limits: std::collections::HashMap<String, u32>,
    /// Phones that must have driven a piece of road before its traffic is shown; 0 means the usual.
    pub min_samples: usize,
    /// Valhalla's live-traffic file, to write what is learnt into.
    pub traffic_tar: Option<PathBuf>,
    pub sync_seconds: u64,
    /// H3 cells of resolution 2 this node takes reports for; none means Poland.
    pub regions: Vec<String>,
    /// Fingerprints of issuer keys this operator no longer trusts.
    pub distrust: Vec<String>,
    /// Public keys whose signed revocations this node obeys.
    pub revokers: Vec<String>,
}

pub struct Node {
    config: Config,
    store: Mutex<Store>,
    /// By issuer, then day.
    keys: RwLock<BTreeMap<(String, u32), IssuerKeys>>,
    /// Each issuer's keys for trust stamps.
    stamps: RwLock<BTreeMap<String, Vec<StampKey>>>,
    cameras: RwLock<Cameras>,
    /// When the camera file read last was written.
    cameras_of: Mutex<Option<SystemTime>>,
    limits: limits::Limits,
    flights: flights::Flights,
    hidden: hidden::Hidden,
    presence: presence::Presence,
    incidents: RwLock<incidents::Incidents>,
    endpoint: Endpoint,
    lookup: MemoryLookup,
    regions: HashSet<String>,
    /// One gossip topic for each region.
    gossip: Mutex<BTreeMap<String, GossipSender>>,
    http: reqwest::Client,
    refused: Mutex<HashSet<String>>,
    traffic: traffic::Traffic,
    /// Signed withdrawals of keys, kept and passed on to peers.
    revocations: RwLock<Vec<Revocation>>,
    /// Whether what was on disk has been checked against the keys as they are now.
    checked: std::sync::atomic::AtomicBool,
    _router: protocol::Router,
}

impl Node {
    pub async fn start(config: Config) -> anyhow::Result<Arc<Node>> {
        // Taken before reading, so that a file replaced meanwhile is read again.
        let cameras_of = config.cameras.as_deref().and_then(written);
        let cameras = match &config.cameras {
            Some(file) => serde_json::from_slice(&std::fs::read(file)?)?,
            None => Cameras::default(),
        };
        let limits = config.restrictions.as_deref().map(limits::Limits::read).transpose()?.unwrap_or_default();
        let flights = flights::Flights::new(config.flights.clone());
        let hidden = hidden::Hidden::new(config.hidden.clone());
        let store = Store::open(config.data.clone(), today().saturating_sub(1))?;
        let config_traffic = config.traffic_tar.as_deref().map(live::LiveTraffic::open).transpose()?;
        // No relay and no public address book: nodes find each other through the peers they are given, so starting
        // one tells nobody else that it exists.
        let lookup = MemoryLookup::new();
        // The same identity over restarts, so that peers that knew this node find it again.
        let mut builder = Endpoint::builder(presets::Minimal).address_lookup(lookup.clone());
        if let Some(data) = &config.data {
            builder = builder.secret_key(identity(&data.join("iroh.secret"))?);
        }
        let endpoint = builder.bind().await?;
        let gossip = Gossip::builder().spawn(endpoint.clone());
        let router = protocol::Router::builder(endpoint.clone()).accept(iroh_gossip::ALPN, gossip.clone()).spawn();
        let regions = match config.regions.is_empty() {
            true => regions_in(POLAND.0, POLAND.1, POLAND.2, POLAND.3).into_iter().collect(),
            false => config.regions.iter().cloned().collect(),
        };
        // Checked again on reading: the operator may have stopped trusting whoever signed one.
        let revocations = config.data.as_ref().and_then(|d| std::fs::read(d.join(REVOCATIONS)).ok());
        let mut revocations: Vec<Revocation> =
            revocations.and_then(|bytes| serde_json::from_slice(&bytes).ok()).unwrap_or_default();
        revocations.retain(|r| r.signed_by(&config.revokers));
        let node = Arc::new(Node {
            regions,
            revocations: RwLock::new(revocations),
            config,
            store: Mutex::new(store),
            keys: RwLock::default(),
            stamps: RwLock::default(),
            cameras: RwLock::new(cameras),
            cameras_of: Mutex::new(cameras_of),
            limits,
            flights,
            hidden,
            presence: Default::default(),
            incidents: RwLock::default(),
            endpoint,
            lookup,
            gossip: Mutex::default(),
            http: reqwest::Client::builder().timeout(Duration::from_secs(10)).build()?,
            refused: Mutex::default(),
            traffic: traffic::Traffic {
                live: Mutex::new(config_traffic),
                ..traffic::Traffic::default()
            },
            checked: Default::default(),
            _router: router,
        });
        node.refresh_keys().await;
        node.join(gossip).await?;
        let running = node.clone();
        tokio::spawn(async move {
            let every = Duration::from_secs(running.config.sync_seconds.max(1));
            loop {
                running.refresh_keys().await;
                running.rejoin().await;
                running.hear_revocations().await;
                running.catch_up().await;
                running.tend_traffic();
                running.tend_incidents().await;
                running.tend_cameras();
                running.store.lock().unwrap().forget_before(today().saturating_sub(1));
                running.store.lock().unwrap().forget_errors(now());
                tokio::time::sleep(every).await;
            }
        });
        Ok(node)
    }

    async fn join(self: &Arc<Self>, gossip: Gossip) -> anyhow::Result<()> {
        let mut bootstrap = Vec::new();
        for peer in &self.config.peers {
            match self.get::<EndpointAddr>(&format!("{peer}/v1/id")).await {
                Ok(address) => {
                    bootstrap.push(address.id);
                    self.lookup.add_endpoint_info(address);
                }
                Err(error) => eprintln!("peer {peer} did not answer: {error}"),
            }
        }
        for region in &self.regions {
            let topic = TopicId::from_bytes(Sha256::digest(format!("unomaps/v1/region/{region}").as_bytes()).into());
            let (sender, mut receiver) = gossip.subscribe(topic, bootstrap.clone()).await?.split();
            self.gossip.lock().unwrap().insert(region.clone(), sender);
            let node = self.clone();
            tokio::spawn(async move {
                while let Some(event) = receiver.next().await {
                    if let Ok(Event::Received(received)) = event
                        && let Some(message) = Message::decode(&received.content)
                    {
                        node.receive(message).await;
                    }
                }
            });
        }
        Ok(())
    }

    /// Finds the peers again: one that restarted, or started late, is joined.
    async fn rejoin(&self) {
        let mut found = Vec::new();
        for peer in &self.config.peers {
            if let Ok(address) = self.get::<EndpointAddr>(&format!("{peer}/v1/id")).await {
                found.push(address.id);
                self.lookup.add_endpoint_info(address);
            }
        }
        if found.is_empty() {
            return;
        }
        let senders: Vec<GossipSender> = self.gossip.lock().unwrap().values().cloned().collect();
        for sender in senders {
            if let Err(error) = sender.join_peers(found.clone()).await {
                eprintln!("could not join a peer: {error}");
            }
        }
    }

    /// A message passed on by a peer: held to the same checks as one from a phone, apart from its age.
    async fn receive(&self, message: Message) {
        let id = message.id();
        if self.store.lock().unwrap().knows(&id) || self.refused.lock().unwrap().contains(&id) {
            return;
        }
        let taken = match self.check(&message) {
            Ok(body) => match self.vet(&body).await {
                Ok(()) => self.keep(message, body),
                Err(refused) => Err(refused),
            },
            Err(refused) => Err(refused),
        };
        // Unknown keys or a full cell may pass; what is wrong with the message itself does not change.
        if matches!(taken, Err(StatusCode::BAD_REQUEST | StatusCode::UNPROCESSABLE_ENTITY | StatusCode::GONE)) {
            let mut refused = self.refused.lock().unwrap();
            if refused.len() >= REFUSED_KEPT {
                refused.clear();
            }
            refused.insert(id);
        }
    }

    async fn get<T: serde::de::DeserializeOwned>(&self, url: &str) -> reqwest::Result<T> {
        self.http.get(url).send().await?.error_for_status()?.json().await
    }

    /// Whether a message's trust stamp is signed by an issuer this node trusts.
    fn genuine(&self) -> impl Fn(&Message) -> bool {
        let keys: Vec<StampKey> = self.stamps.read().unwrap().values().flatten().cloned().collect();
        move |message| stamped(message, &keys)
    }

    fn trusted(&self) -> Trust {
        let day = today();
        let keys = self.keys.read().unwrap();
        Trust { keys: keys.values().filter(|k| k.day == day).map(IssuerKeys::fingerprint).collect() }
    }

    fn revoked(&self, fingerprint: &str) -> bool {
        self.revocations.read().unwrap().iter().any(|r| r.fingerprint == fingerprint)
    }

    /// Takes a signed withdrawal: the keys go, and everything accepted under them. False if nobody trusted signed it.
    fn accept(&self, revocation: Revocation) -> bool {
        if !revocation.signed_by(&self.config.revokers) {
            return false;
        }
        let fingerprint = revocation.fingerprint.clone();
        {
            let mut all = self.revocations.write().unwrap();
            if all.iter().any(|r| r.fingerprint == fingerprint) {
                return true;
            }
            all.push(revocation);
            if let Some(data) = &self.config.data {
                let kept = serde_json::to_vec(&*all).map_err(std::io::Error::other);
                if let Err(error) = kept.and_then(|bytes| std::fs::write(data.join(REVOCATIONS), bytes)) {
                    eprintln!("could not keep a revocation: {error}");
                }
            }
        }
        let known = {
            let mut keys = self.keys.write().unwrap();
            let before = keys.len();
            keys.retain(|_, key| key.fingerprint() != fingerprint);
            if keys.len() == before {
                return true;
            }
            keys.clone()
        };
        self.store.lock().unwrap().retain(|m| known.values().any(|k| k.day == m.day && verify(m, k).is_ok()));
        true
    }

    /// What peers know to be withdrawn; each is checked here like any other.
    async fn hear_revocations(&self) {
        for peer in &self.config.peers {
            if let Ok(heard) = self.get::<Vec<Revocation>>(&format!("{peer}/v1/revocations")).await {
                for revocation in heard.into_iter().take(1_000) {
                    self.accept(revocation);
                }
            }
        }
    }

    async fn refresh_keys(&self) {
        let mut withdrawn = false;
        let mut answered = true;
        for issuer in &self.config.issuers {
            if let Ok(stamps) = self.get::<Vec<StampKey>>(&format!("{issuer}/issuer/stamp-keys")).await {
                self.stamps.write().unwrap().insert(issuer.clone(), stamps);
            }
            let keys = self.get::<Vec<IssuerKeys>>(&format!("{issuer}/issuer/keys")).await;
            let revoked = self.get::<HashSet<String>>(&format!("{issuer}/issuer/revoked")).await;
            match (keys, revoked) {
                (Ok(keys), Ok(revoked)) => {
                    let trusted = |k: &IssuerKeys| {
                        let name = k.fingerprint();
                        !revoked.contains(&name) && !self.config.distrust.contains(&name) && !self.revoked(&name)
                    };
                    let mut known = self.keys.write().unwrap();
                    known.retain(|(from, day), key| {
                        let keep = *day + 1 >= today() && (from != issuer || trusted(key));
                        withdrawn |= !keep && *day + 1 >= today();
                        keep
                    });
                    for key in keys.into_iter().filter(trusted) {
                        known.insert((issuer.clone(), key.day), key);
                    }
                }
                (Err(error), _) | (_, Err(error)) => {
                    answered = false;
                    eprintln!("issuer {issuer} did not answer: {error}");
                }
            }
        }
        // What was accepted under keys now withdrawn goes too, also if it was withdrawn while this node was down.
        let first = answered && !self.checked.swap(true, std::sync::atomic::Ordering::Relaxed);
        if withdrawn || first {
            let known = self.keys.read().unwrap().clone();
            self.store.lock().unwrap().retain(|m| known.values().any(|k| k.day == m.day && verify(m, k).is_ok()));
        }
    }

    async fn catch_up(&self) {
        for peer in &self.config.peers {
            let answer = async {
                let mut response = self.http.get(format!("{peer}/v1/snapshot")).send().await?.error_for_status()?;
                let mut bytes = Vec::new();
                while let Some(chunk) = response.chunk().await? {
                    anyhow::ensure!(bytes.len() + chunk.len() <= LARGEST_SNAPSHOT, "its snapshot is too large");
                    bytes.extend_from_slice(&chunk);
                }
                anyhow::Ok(<Batch as prost::Message>::decode(bytes.as_slice())?)
            };
            match answer.await {
                Ok(batch) => {
                    for wire in batch.messages {
                        self.receive(Message::from_wire(wire)).await;
                        tokio::task::yield_now().await;
                    }
                }
                Err(error) => eprintln!("could not catch up from {peer}: {error}"),
            }
        }
    }

    /// Checks a message's signatures and what it says.
    fn check(&self, message: &Message) -> Result<Body, StatusCode> {
        if message.day + 1 < today() || message.day > today() {
            return Err(StatusCode::GONE);
        }
        let keys: Vec<IssuerKeys> =
            self.keys.read().unwrap().iter().filter(|((_, d), _)| *d == message.day).map(|(_, k)| k.clone()).collect();
        let body = keys.iter().find_map(|k| verify(message, k).ok()).ok_or(StatusCode::UNAUTHORIZED)?;
        let (time, place) = match &body {
            Body::Report(r) => (r.time, Some((r.lat, r.lon))),
            Body::Vote(v) => (v.time, None),
            Body::Probe(p) => (p.time, p.points().first().copied()),
        };
        if time > now() + CLOCK_SLACK || place.is_some_and(|(a, o)| !(-90.0..=90.0).contains(&a) || !(-180.0..=180.0).contains(&o)) {
            return Err(StatusCode::BAD_REQUEST);
        }
        // A limit goes only with a wrong one, and is a number a road sign can show.
        if let Body::Report(r) = &body
            && r.limit.is_some_and(|kmh| r.kind != Kind::WrongLimit || !(5..=140).contains(&kmh))
        {
            return Err(StatusCode::BAD_REQUEST);
        }
        if place.is_some_and(|(a, o)| !self.regions.contains(&region_of(a, o))) {
            return Err(StatusCode::MISDIRECTED_REQUEST);
        }
        // A report belongs to the day whose credential signed it, give or take a clock's error at midnight.
        if matches!(body, Body::Report(_) | Body::Probe(_))
            && !(time.saturating_sub(CLOCK_SLACK) / 86_400..=(time + CLOCK_SLACK) / 86_400).contains(&u64::from(message.day))
        {
            return Err(StatusCode::BAD_REQUEST);
        }
        Ok(body)
    }

    /// Keeps a checked message, unless its cell is full.
    fn keep(&self, message: Message, body: Body) -> Result<Insert, StatusCode> {
        let mut store = self.store.lock().unwrap();
        if let Body::Report(report) = &body
            && store.reports_in(&cell_of(report.lat, report.lon), now()) >= REPORTS_PER_CELL
        {
            return Err(StatusCode::TOO_MANY_REQUESTS);
        }
        Ok(store.insert(message, body))
    }

    /// False only when the router is there and says no road is near.
    async fn near_a_road(&self, report: &Report) -> bool {
        let Some(valhalla) = &self.config.valhalla else { return true };
        if report.kind == Kind::Drone {
            return true;
        }
        let request = serde_json::json!({ "locations": [{ "lat": report.lat, "lon": report.lon }], "costing": "auto" });
        let answer = async {
            let response = self.http.post(format!("{valhalla}/locate")).json(&request).send().await?;
            response.error_for_status()?.json::<serde_json::Value>().await
        };
        let Ok(answer) = answer.await else { return true };
        answer[0]["edges"].as_array().is_some_and(|edges| {
            edges.iter().any(|e| {
                let (Some(lat), Some(lon)) = (e["correlated_lat"].as_f64(), e["correlated_lon"].as_f64()) else {
                    return false;
                };
                metres(report.lat, report.lon, lat, lon) <= 60.0
            })
        })
    }

    /// What needs the router to tell: that a report is by a road, and a speed sample on the road it names.
    async fn vet(&self, body: &Body) -> Result<(), StatusCode> {
        match body {
            Body::Report(report) if !self.near_a_road(report).await => Err(StatusCode::UNPROCESSABLE_ENTITY),
            Body::Probe(probe) => self.vet_probe(probe).await,
            _ => Ok(()),
        }
    }

    /// A message straight from a phone: held to more than one passed on by a peer.
    pub async fn submit(&self, message: Message) -> Result<(), StatusCode> {
        let body: Body = serde_json::from_str(&message.body).map_err(|_| StatusCode::BAD_REQUEST)?;
        // A speed sample waits on the phone until the car is well past: up to a window or two.
        let (time, late) = match &body {
            Body::Report(r) => (r.time, CLOCK_SLACK),
            Body::Vote(v) => (v.time, CLOCK_SLACK),
            Body::Probe(p) => (p.time, 2 * unomaps_core::traffic::WINDOW_SECONDS),
        };
        if time + late < now() {
            return Err(StatusCode::GONE);
        }
        if self.store.lock().unwrap().knows(&message.id()) {
            return Ok(());
        }
        let body = self.check(&message)?;
        self.vet(&body).await?;
        let wire = message.encode();
        // A vote goes where its report is; if that is not known here, everywhere this node talks.
        let place = match &body {
            Body::Report(r) => Some((r.lat, r.lon)),
            Body::Vote(v) => self.store.lock().unwrap().place_of(&v.report),
            Body::Probe(p) => p.points().first().copied(),
        };
        match self.keep(message, body.clone())? {
            Insert::Spent => Err(StatusCode::CONFLICT),
            Insert::Known => Ok(()),
            Insert::New => {
                let region = place.map(|(a, o)| region_of(a, o));
                let senders: Vec<GossipSender> = self
                    .gossip
                    .lock()
                    .unwrap()
                    .iter()
                    .filter(|(r, _)| region.as_ref().is_none_or(|wanted| wanted == *r))
                    .map(|(_, s)| s.clone())
                    .collect();
                for sender in senders {
                    if let Err(error) = sender.broadcast(wire.clone().into()).await {
                        eprintln!("could not gossip: {error}");
                    }
                }
                Ok(())
            }
        }
    }

    async fn tend_incidents(&self) {
        let Some(source) = &self.config.incidents else { return };
        if !self.incidents.read().unwrap().due() {
            return;
        }
        let text = async {
            anyhow::Ok(match source.starts_with("http") {
                true => self.http.get(source).send().await?.error_for_status()?.text().await?,
                false => std::fs::read_to_string(source)?,
            })
        }
        .await;
        if let Err(error) = self.incidents.write().unwrap().read(text, now()) {
            eprintln!("could not read the incidents: {error}");
        }
    }

    /// Reads the cameras again when the importer has written newer ones.
    fn tend_cameras(&self) {
        let Some(file) = &self.config.cameras else { return };
        let Some(now) = written(file) else { return };
        if self.cameras_of.lock().unwrap().replace(now) == Some(now) {
            return;
        }
        let read = std::fs::read(file).map_err(anyhow::Error::from);
        match read.and_then(|bytes| Ok(serde_json::from_slice::<Cameras>(&bytes)?)) {
            Ok(cameras) => {
                println!("read {} cameras and {} sections", cameras.cameras.len(), cameras.sections.len());
                *self.cameras.write().unwrap() = cameras;
            }
            Err(error) => eprintln!("could not read the new cameras, keeping the old: {error}"),
        }
    }

    pub(crate) fn config(&self) -> &Config {
        &self.config
    }

    pub fn area(&self, cells: &HashSet<&str>) -> Area {
        let markers = self.store.lock().unwrap().markers(now(), &self.genuine());
        let inside = |lat: f64, lon: f64| cells.contains(cell_of(lat, lon).as_str());
        let known = self.cameras.read().unwrap();
        let mut cameras: Vec<Camera> =
            known.cameras.iter().filter(|c| inside(c.lat, c.lon)).cloned().collect();
        // A report of a camera where the map has one confirms it, and is not a second marker.
        let markers: Vec<Marker> = markers
            .into_iter()
            .filter(|m| inside(m.lat, m.lon))
            .filter(|m| {
                let known = (m.kind == Kind::SpeedCamera).then(|| {
                    cameras.iter_mut().find(|c| {
                        metres(c.lat, c.lon, m.lat, m.lon) <= SAME_CAMERA
                            && !matches!((c.bearing, m.bearing), (Some(a), Some(b)) if turn(a, b) > 60.0)
                    })
                });
                match known.flatten() {
                    Some(camera) => {
                        camera.reports += m.reports;
                        false
                    }
                    None => true,
                }
            })
            .chain(self.incidents.read().unwrap().at(now()).filter(|m| inside(m.lat, m.lon)).cloned())
            .collect();
        let hidden = self.hidden.ids();
        Area {
            drivers: self.presence.count(cells.iter().copied(), now()),
            markers: markers.into_iter().filter(|m| !hidden.contains(&m.id)).collect(),
            cameras,
            sections: known
                .sections
                .iter()
                .filter(|s| s.shape.iter().any(|p| inside(p[0], p[1])))
                .cloned()
                .collect(),
        }
    }

    /// Cameras whose direction the map does not give: they warn both ways until someone looks.
    fn cameras_to_review(&self) -> Vec<Camera> {
        self.cameras.read().unwrap().cameras.iter().filter(|c| c.bearing.is_none()).cloned().collect()
    }
}

fn written(file: &std::path::Path) -> Option<SystemTime> {
    std::fs::metadata(file).and_then(|m| m.modified()).ok()
}

/// The node's key for gossip, kept in `file`.
fn identity(file: &std::path::Path) -> anyhow::Result<iroh::SecretKey> {
    if let Ok(bytes) = std::fs::read(file) {
        let bytes: [u8; 32] = bytes.as_slice().try_into().map_err(|_| anyhow::anyhow!("{} is damaged", file.display()))?;
        return Ok(iroh::SecretKey::from_bytes(&bytes));
    }
    let key = iroh::SecretKey::generate();
    if let Some(parent) = file.parent() {
        std::fs::create_dir_all(parent)?;
    }
    unomaps_relay::write_secret(file, &key.to_bytes())?;
    Ok(key)
}

/// What a phone gets for the cells around it.
#[derive(Serialize, Deserialize, Debug, PartialEq)]
pub struct Area {
    /// Phones driving in these cells, roughly.
    pub drivers: u32,
    pub markers: Vec<Marker>,
    pub cameras: Vec<unomaps_core::cameras::Camera>,
    pub sections: Vec<unomaps_core::cameras::Section>,
}

#[derive(Deserialize)]
struct Cells {
    c: String,
}

/// What a phone asks of the cells around it; `here` is the one it is driving in, sent once a minute.
#[derive(Deserialize)]
struct Around {
    c: String,
    here: Option<String>,
}

#[derive(serde::Deserialize)]
struct InBox {
    s: f64,
    w: f64,
    n: f64,
    e: f64,
}

#[derive(serde::Deserialize)]
struct Piece {
    p: String,
    #[serde(default)]
    at: u64,
}

/// The fingerprints of today's issuer keys this node takes tokens under.
#[derive(serde::Serialize)]
struct Trust {
    keys: Vec<String>,
}

pub fn router(node: Arc<Node>) -> Router {
    // Phones send the compact form; JSON is for people trying things out.
    let submit = routing::post(|State(node): State<Arc<Node>>, bytes: Bytes| async move {
        let message = match bytes.first() {
            Some(b'{') => serde_json::from_slice::<Message>(&bytes).ok(),
            _ => Message::decode(&bytes),
        };
        node.submit(message.ok_or(StatusCode::BAD_REQUEST)?).await.map(|()| StatusCode::ACCEPTED)
    });
    Router::new()
        .route("/v1/reports", submit.clone())
        .route("/v1/votes", submit.clone())
        .route("/v1/probes", submit)
        .route(
            "/v1/traffic",
            routing::get(|State(node): State<Arc<Node>>, Query(cells): Query<Cells>| async move {
                let stretches = node.traffic(&cells.c.split(',').take(19).collect());
                ([(header::CACHE_CONTROL, "public, max-age=20")], Json(stretches))
            }),
        )
        .route(
            "/v1/cells",
            routing::get(|State(node): State<Arc<Node>>, Query(asked): Query<Around>| async move {
                let cells = asked.c.split(',').take(19).collect::<HashSet<_>>();
                if let Some(here) = asked.here.as_deref().filter(|h| cells.contains(h)) {
                    node.presence.mark(here, now());
                }
                let area = node.area(&cells);
                ([(header::CACHE_CONTROL, "public, max-age=3")], Json(area))
            }),
        )
        .route(
            "/v1/route-tiles",
            routing::get(|State(node): State<Arc<Node>>, Query(box_): Query<InBox>| async move {
                let folder = node.config().route_tiles.as_ref().ok_or(StatusCode::NOT_IMPLEMENTED)?;
                Ok::<_, StatusCode>(Json(tiles::list(folder, box_.s, box_.w, box_.n, box_.e)))
            }),
        )
        .route(
            "/v1/route-tile",
            routing::get(|State(node): State<Arc<Node>>, Query(asked): Query<Piece>| async move {
                let folder = node.config().route_tiles.as_ref().ok_or(StatusCode::NOT_IMPLEMENTED)?;
                tiles::piece(folder, &asked.p, asked.at).ok_or(StatusCode::NOT_FOUND)
            }),
        )
        .route(
            "/v1/listed",
            routing::get(|State(node): State<Arc<Node>>, RawQuery(q): RawQuery| async move {
                let folder = node.config().places.clone().ok_or(StatusCode::NOT_IMPLEMENTED)?;
                let points = q.as_deref().and_then(tiles::points).ok_or(StatusCode::BAD_REQUEST)?;
                // Unpacking a city's list takes a while: not on the threads that answer everyone else.
                tokio::task::spawn_blocking(move || tiles::listed(&folder, &points))
                    .await
                    .map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)
            }),
        )
        .route(
            "/v1/place-lists",
            routing::get(|State(node): State<Arc<Node>>, Query(box_): Query<InBox>| async move {
                let folder = node.config().places.as_ref().ok_or(StatusCode::NOT_IMPLEMENTED)?;
                Ok::<_, StatusCode>(Json(tiles::places(folder, box_.s, box_.w, box_.n, box_.e)))
            }),
        )
        .route(
            "/v1/place-list",
            routing::get(|State(node): State<Arc<Node>>, Query(asked): Query<Piece>| async move {
                let folder = node.config().places.as_ref().ok_or(StatusCode::NOT_IMPLEMENTED)?;
                tiles::piece(folder, &asked.p, asked.at).ok_or(StatusCode::NOT_FOUND)
            }),
        )
        .route(
            "/v1/flights",
            routing::get(|State(node): State<Arc<Node>>, Query(cells): Query<Cells>| async move {
                let found = node.flights.active(&cells.c.split(',').take(19).collect(), now());
                ([(header::CACHE_CONTROL, "public, max-age=30")], Json(found))
            }),
        )
        .route(
            "/v1/restrictions",
            routing::get(|State(node): State<Arc<Node>>, Query(cells): Query<Cells>| async move {
                let found = node.limits.json(&cells.c.split(',').take(19).collect());
                ([(header::CACHE_CONTROL, "public, max-age=86400"), (header::CONTENT_TYPE, "application/json")], found)
            }),
        )
        .route(
            "/v1/claim/{id}",
            routing::get(|State(node): State<Arc<Node>>, Path(id): Path<String>| async move {
                let verdict = node.store.lock().unwrap().verdict(&id, &node.genuine());
                verdict.map(Json).ok_or(StatusCode::NOT_FOUND)
            }),
        )
        .route(
            "/v1/thanks/{id}",
            routing::get(|State(node): State<Arc<Node>>, Path(id): Path<String>| async move {
                let thanks = node.store.lock().unwrap().thanks(&id, now(), &node.genuine());
                thanks.map(Json).ok_or(StatusCode::NOT_FOUND)
            }),
        )
        .route(
            "/v1/snapshot",
            routing::get(|State(node): State<Arc<Node>>| async move {
                let messages = node.store.lock().unwrap().messages();
                prost::Message::encode_to_vec(&Batch { messages: messages.iter().filter_map(Message::to_wire).collect() })
            }),
        )
        .route(
            "/v1/review",
            routing::get(|State(node): State<Arc<Node>>| async move { Json(node.store.lock().unwrap().review()) }),
        )
        .route(
            "/v1/review/cameras",
            routing::get(|State(node): State<Arc<Node>>| async move { Json(node.cameras_to_review()) }),
        )
        .route(
            "/v1/revocations",
            // Open to anyone, as only the signature counts.
            routing::get(|State(node): State<Arc<Node>>| async move {
                Json(node.revocations.read().unwrap().clone())
            })
            .post(|State(node): State<Arc<Node>>, Json(revocation): Json<Revocation>| async move {
                if node.accept(revocation) { StatusCode::ACCEPTED } else { StatusCode::FORBIDDEN }
            }),
        )
        .route(
            "/v1/trust",
            // Which issuers' keys are taken here, so that a phone can tell beforehand whether its tokens will be.
            routing::get(|State(node): State<Arc<Node>>| async move { Json(node.trusted()) }),
        )
        .route("/v1/id", routing::get(|State(node): State<Arc<Node>>| async move { Json(node.endpoint.addr()) }))
        .with_state(node.clone())
        .merge(proxy::router(node))
}

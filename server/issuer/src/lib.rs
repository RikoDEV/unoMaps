//! Hands each device one batch of blind tokens a day. It learns that a device asked, not what it later says.
//!
//! With a `Policy` it asks for Android key attestation, and then the device name can be trusted: it comes from our own
//! app on a locked phone, which derives it from the Android ID, so that clearing the app's data does not buy a second
//! batch. Without a policy a device picks its own name, which stops only the honest app: for development.

pub mod attest;

use std::collections::{BTreeMap, HashSet};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use axum::{Json, Router, extract::State, http::StatusCode, routing};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use unomaps_core::crypto::{IssueRequest, IssueResponse, IssuerKeys, IssuerSecret, challenge, unb64};
use unomaps_core::stamp::{StampKey, StampSecret, claim_message, signed_by, week_of};
use attest::Policy;

pub fn today() -> u32 {
    (SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_secs() / 86_400) as u32
}

#[derive(Serialize, Deserialize, Default)]
struct Saved {
    keys: BTreeMap<u32, IssuerSecret>,
    /// Hashes of the devices already served, forgotten when the day ends.
    served_day: u32,
    served: HashSet<String>,
    /// Fingerprints of keys withdrawn after being abused or leaked.
    #[serde(default)]
    revoked: HashSet<String>,
    #[serde(default)]
    stamps: BTreeMap<u32, StampSecret>,
    /// Reports already paid for, and the day each was.
    #[serde(default)]
    claimed: BTreeMap<String, u32>,
}

pub struct Issuer {
    file: Option<PathBuf>,
    policy: Option<Policy>,
    saved: Mutex<Saved>,
    /// Nodes asked whether a report was confirmed.
    nodes: Mutex<Vec<String>>,
    http: reqwest::Client,
}

impl Issuer {
    /// Without a directory nothing survives a restart, which suits tests.
    pub fn open(directory: Option<PathBuf>) -> anyhow::Result<Self> {
        let file = directory.map(|d| {
            std::fs::create_dir_all(&d)?;
            anyhow::Ok(d.join("issuer.json"))
        });
        let file = file.transpose()?;
        let saved = match &file {
            Some(f) if f.exists() => serde_json::from_slice(&std::fs::read(f)?)?,
            _ => Saved::default(),
        };
        Ok(Issuer {
            file,
            policy: None,
            saved: Mutex::new(saved),
            nodes: Mutex::default(),
            http: reqwest::Client::builder().timeout(Duration::from_secs(10)).build()?,
        })
    }

    /// Asks for key attestation from now on.
    pub fn require(mut self, policy: Policy) -> Self {
        self.policy = Some(policy);
        self
    }

    /// Whose word is taken on which reports were confirmed. Without any, no stamps are given.
    pub fn trust(&self, nodes: Vec<String>) {
        *self.nodes.lock().unwrap() = nodes;
    }

    /// This week's stamp key and the last one's, if there was one.
    pub fn stamp_keys(&self) -> Vec<StampKey> {
        let mut saved = self.saved.lock().unwrap();
        self.rotate(&mut saved);
        saved.stamps.values().rev().map(|s| s.public.clone()).collect()
    }

    /// Signs what a confirmed report earned: one stamp, or two where one was staked on it.
    pub async fn claim(&self, asked: &Claim) -> Result<Stamps, StatusCode> {
        if asked.blinded.len() > 2 || !asked.report.chars().all(|c| c.is_ascii_hexdigit()) {
            return Err(StatusCode::BAD_REQUEST);
        }
        let nodes = self.nodes.lock().unwrap().clone();
        let mut verdict = None;
        for node in &nodes {
            let answer = async {
                self.http.get(format!("{node}/v1/claim/{}", asked.report)).send().await?.error_for_status()?.json().await
            };
            if let Ok(found) = answer.await {
                verdict = Some::<Verdict>(found);
                break;
            }
        }
        let verdict = verdict.ok_or(StatusCode::NOT_FOUND)?;
        if !signed_by(&verdict.key, &claim_message(&asked.report, &asked.blinded), &asked.signature) {
            return Err(StatusCode::FORBIDDEN);
        }
        if !verdict.backed {
            return Err(StatusCode::CONFLICT);
        }
        let earned = if verdict.stamped { 2 } else { 1 };
        let blinded = asked.blinded.get(..earned).ok_or(StatusCode::BAD_REQUEST)?;
        let mut saved = self.saved.lock().unwrap();
        self.rotate(&mut saved);
        if saved.claimed.contains_key(&asked.report) {
            return Err(StatusCode::GONE);
        }
        let week = week_of(today());
        let signatures = saved.stamps[&week].sign(blinded).ok_or(StatusCode::BAD_REQUEST)?;
        saved.claimed.insert(asked.report.clone(), today());
        self.save(&saved).map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
        Ok(Stamps { week, signatures })
    }

    /// Takes a newer list of withdrawn attestation keys, without restarting.
    pub fn reload_revocations(&self, list: &str) -> anyhow::Result<()> {
        if let Some(policy) = &self.policy {
            policy.revoke_from(list)?;
        }
        Ok(())
    }

    fn save(&self, saved: &Saved) -> anyhow::Result<()> {
        if let Some(file) = &self.file {
            unomaps_relay::write_secret(file, &serde_json::to_vec(saved)?)?;
        }
        Ok(())
    }

    fn rotate(&self, saved: &mut Saved) {
        let day = today();
        saved.keys.retain(|d, _| *d + 1 >= day);
        saved.keys.retain(|_, k| !k.public.probe.is_empty());
        saved.keys.entry(day).or_insert_with(|| IssuerSecret::generate(day));
        let week = week_of(day);
        saved.stamps.retain(|w, _| *w + 1 >= week);
        saved.stamps.entry(week).or_insert_with(|| StampSecret::generate(week));
        // A node forgets a report within two days, so it cannot be claimed again after that.
        saved.claimed.retain(|_, claimed| *claimed + 3 > day);
        if saved.served_day != day {
            saved.served_day = day;
            saved.served.clear();
        }
    }

    /// Withdraws today's keys and makes new ones: nodes then drop what was sent under the old, and phones, served
    /// afresh, fetch new tokens.
    pub fn revoke_today(&self) -> anyhow::Result<String> {
        let mut saved = self.saved.lock().unwrap();
        self.rotate(&mut saved);
        let day = today();
        let old = saved.keys[&day].public.fingerprint();
        saved.revoked.insert(old.clone());
        saved.keys.insert(day, IssuerSecret::generate(day));
        saved.served.clear();
        self.save(&saved)?;
        Ok(old)
    }

    pub fn revoked(&self) -> HashSet<String> {
        self.saved.lock().unwrap().revoked.clone()
    }

    /// Today's keys and yesterday's, if there were any.
    pub fn keys(&self) -> Vec<IssuerKeys> {
        let mut saved = self.saved.lock().unwrap();
        self.rotate(&mut saved);
        saved.keys.values().rev().map(|k| k.public.clone()).collect()
    }

    pub fn issue(&self, asked: &Ask) -> Result<IssueResponse, StatusCode> {
        if let Some(policy) = &self.policy {
            let chain: Vec<Vec<u8>> = asked.attestation.iter().map(|c| unb64(c).unwrap_or_default()).collect();
            if let Err(why) = policy.check(&chain, &challenge(asked.day, &asked.device, &asked.request)) {
                // Why, but not who.
                eprintln!("refused a device: {why}");
                return Err(StatusCode::FORBIDDEN);
            }
        }
        let mut saved = self.saved.lock().unwrap();
        self.rotate(&mut saved);
        if asked.day != saved.served_day {
            return Err(StatusCode::CONFLICT);
        }
        let device: String = Sha256::digest(asked.device.as_bytes()).iter().map(|b| format!("{b:02x}")).collect();
        if asked.device.len() < 16 || saved.served.contains(&device) {
            return Err(StatusCode::TOO_MANY_REQUESTS);
        }
        let response = saved.keys[&asked.day].issue(&asked.request).ok_or(StatusCode::BAD_REQUEST)?;
        saved.served.insert(device);
        self.save(&saved).map_err(|_| StatusCode::INTERNAL_SERVER_ERROR)?;
        Ok(response)
    }
}

/// What a phone sends to be paid for a report it wrote.
#[derive(Serialize, Deserialize)]
pub struct Claim {
    pub report: String,
    pub blinded: Vec<String>,
    /// By the report's one-time key.
    pub signature: String,
}

#[derive(Serialize, Deserialize)]
pub struct Stamps {
    pub week: u32,
    pub signatures: Vec<String>,
}

/// What a node says of a report.
#[derive(Deserialize)]
struct Verdict {
    key: String,
    backed: bool,
    stamped: bool,
}

#[derive(Serialize, Deserialize)]
pub struct Ask {
    /// One per phone and day, unrelated across days.
    pub device: String,
    pub day: u32,
    pub request: IssueRequest,
    /// The attested key's certificate chain, DER in base64.
    #[serde(default)]
    pub attestation: Vec<String>,
}

pub fn router(issuer: Arc<Issuer>) -> Router {
    Router::new()
        .route("/issuer/keys", routing::get(|State(i): State<Arc<Issuer>>| async move { Json(i.keys()) }))
        .route("/issuer/stamp-keys", routing::get(|State(i): State<Arc<Issuer>>| async move { Json(i.stamp_keys()) }))
        .route(
            "/issuer/stamp",
            routing::post(|State(i): State<Arc<Issuer>>, Json(claim): Json<Claim>| async move {
                i.claim(&claim).await.map(Json)
            }),
        )
        .route("/issuer/revoked", routing::get(|State(i): State<Arc<Issuer>>| async move { Json(i.revoked()) }))
        .route(
            "/issuer/tokens",
            routing::post(|State(i): State<Arc<Issuer>>, Json(ask): Json<Ask>| async move {
                // Signing fifty tokens takes long enough to keep off the async threads.
                tokio::task::spawn_blocking(move || i.issue(&ask))
                    .await
                    .unwrap_or(Err(StatusCode::INTERNAL_SERVER_ERROR))
                    .map(Json)
            }),
        )
        .with_state(issuer)
        .merge(unomaps_relay::serve::info_route("/issuer/info", Vec::new()))
}

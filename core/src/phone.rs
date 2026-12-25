//! The phone's side, exported to Kotlin (and later Swift). Everything crosses as JSON text that the app keeps and
//! hands back, so there is no state on this side of the boundary except a request in flight.

use std::sync::Mutex;

use blind_rsa_signatures::{BlindingResult, DefaultRng};
use ed25519_dalek::{Signer, SigningKey};
use serde::{Deserialize, Serialize};
use zkryptium::{
    bbsplus::{
        commitment::BlindFactor,
        keys::BBSplusPublicKey,
        proof::BlindProofGenInput,
        pseudonym::{PseudonymSecret, VerifyFinalizeWithNymInput},
    },
    schemes::generics::{BlindPoKSignature, BlindSignature, Commitment},
};

use crate::stamp::{self, Stamp, StampKey, claim_message, stamp_message, use_message};
use crate::crypto::{
    Bbs, IssueRequest, IssueResponse, IssuerKeys, Pk, PROBES_PER_DAY, REPORTS_PER_DAY, VOTES_PER_DAY, b64, token_message, unb64,
};
use crate::message::{Body, Message, Report, Vote};
use crate::traffic::Probe;

#[derive(Debug, uniffi::Error)]
pub enum PhoneError {
    /// The issuer or the stored wallet gave something that cannot be used.
    BadData,
    /// Today's budget is used up.
    NoTokens,
}

impl std::fmt::Display for PhoneError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for PhoneError {}

fn bad<T>(_: T) -> PhoneError {
    PhoneError::BadData
}

fn bytes(text: &str) -> Result<Vec<u8>, PhoneError> {
    unb64(text).ok_or(PhoneError::BadData)
}

#[derive(Serialize, Deserialize, Clone)]
struct Token {
    key: String,
    signature: String,
    randomizer: String,
}

/// A day's tokens and credential, as the app stores them.
#[derive(Serialize, Deserialize)]
struct Wallet {
    day: u32,
    public: String,
    report: Vec<Token>,
    vote: Vec<Token>,
    #[serde(default)]
    probe: Vec<Token>,
    signature: String,
    nym: String,
    blind: String,
}

struct Unsigned {
    key: SigningKey,
    blinding: BlindingResult,
}

struct Pending {
    report: Vec<Unsigned>,
    vote: Vec<Unsigned>,
    probe: Vec<Unsigned>,
    nyms: Vec<PseudonymSecret>,
    blind: BlindFactor,
}

#[derive(uniffi::Object)]
pub struct Issuance {
    keys: IssuerKeys,
    request: String,
    pending: Mutex<Option<Pending>>,
}

#[uniffi::export]
impl Issuance {
    /// `keys` is the issuer's public keys for today, as it serves them.
    #[uniffi::constructor]
    pub fn new(keys: String) -> Result<Self, PhoneError> {
        let keys: IssuerKeys = serde_json::from_str(&keys).map_err(bad)?;
        let blind_tokens = |public: &str, count: usize| -> Result<(Vec<Unsigned>, Vec<String>), PhoneError> {
            let public = Pk::from_der(&bytes(public)?).map_err(bad)?;
            let mut pending = Vec::new();
            let mut blinded = Vec::new();
            for _ in 0..count {
                let key = SigningKey::from_bytes(&rand::random::<[u8; 32]>());
                let message = token_message(key.verifying_key().as_bytes());
                let blinding = public.blind(&mut DefaultRng, &message).map_err(bad)?;
                blinded.push(b64(blinding.blind_message.as_ref()));
                pending.push(Unsigned { key, blinding });
            }
            Ok((pending, blinded))
        };
        let (report, report_blinded) = blind_tokens(&keys.report, REPORTS_PER_DAY)?;
        let (vote, vote_blinded) = blind_tokens(&keys.vote, VOTES_PER_DAY)?;
        let (probe, probe_blinded) = blind_tokens(&keys.probe, PROBES_PER_DAY)?;
        let nyms = PseudonymSecret::random_vec(1);
        let (commitment, blind) = Commitment::<Bbs>::commit_with_nym(None, nyms.clone()).map_err(bad)?;
        let request = IssueRequest {
            report: report_blinded,
            vote: vote_blinded,
            probe: probe_blinded,
            commitment: b64(&commitment.to_bytes()),
        };
        Ok(Issuance {
            keys,
            request: serde_json::to_string(&request).map_err(bad)?,
            pending: Mutex::new(Some(Pending { report, vote, probe, nyms, blind })),
        })
    }

    /// What to send to the issuer.
    pub fn request(&self) -> String {
        self.request.clone()
    }

    /// Unblinds the issuer's answer into a wallet.
    pub fn finish(&self, response: String) -> Result<String, PhoneError> {
        let pending = self.pending.lock().map_err(bad)?.take().ok_or(PhoneError::BadData)?;
        let response: IssueResponse = serde_json::from_str(&response).map_err(bad)?;
        let unblind = |public: &str, pending: Vec<Unsigned>, signed: &[String]| -> Result<Vec<Token>, PhoneError> {
            let public = Pk::from_der(&bytes(public)?).map_err(bad)?;
            if pending.len() != signed.len() {
                return Err(PhoneError::BadData);
            }
            pending
                .into_iter()
                .zip(signed)
                .map(|(unsigned, signed)| {
                    let message = token_message(unsigned.key.verifying_key().as_bytes());
                    let signature =
                        public.finalize(&bytes(signed)?.into(), &unsigned.blinding, &message).map_err(bad)?;
                    Ok(Token {
                        key: b64(&unsigned.key.to_bytes()),
                        signature: b64(signature.as_ref()),
                        randomizer: b64(unsigned.blinding.msg_randomizer.ok_or(PhoneError::BadData)?.as_ref()),
                    })
                })
                .collect()
        };
        let public = BBSplusPublicKey::from_bytes(&bytes(&self.keys.credential)?).map_err(bad)?;
        let signature = BlindSignature::<Bbs>::from_bytes(
            bytes(&response.signature)?.as_slice().try_into().map_err(bad)?,
        )
        .map_err(bad)?;
        let entropy = PseudonymSecret::from_bytes(bytes(&response.entropy)?.as_slice().try_into().map_err(bad)?)
            .map_err(bad)?;
        let nyms = signature
            .verify_finalize_with_nym(
                &public,
                pending.nyms,
                VerifyFinalizeWithNymInput {
                    header: Some(&self.keys.day.to_be_bytes()),
                    messages: &[],
                    blind_messages: &[],
                    signer_nym_entropy: Some(&entropy),
                    secret_prover_blind: Some(&pending.blind),
                },
            )
            .map_err(bad)?;
        serde_json::to_string(&Wallet {
            day: self.keys.day,
            public: self.keys.credential.clone(),
            report: unblind(&self.keys.report, pending.report, &response.report)?,
            vote: unblind(&self.keys.vote, pending.vote, &response.vote)?,
            probe: unblind(&self.keys.probe, pending.probe, &response.probe)?,
            signature: b64(&signature.to_bytes()),
            nym: b64(&nyms[0].to_bytes()),
            blind: b64(&pending.blind.to_bytes()),
        })
        .map_err(bad)
    }
}

/// A message ready to send, and the wallet with that token gone.
#[derive(uniffi::Record)]
pub struct Signed {
    pub message: String,
    /// The same in the compact form the node is sent.
    pub wire: Vec<u8>,
    pub wallet: String,
    pub id: String,
    /// The message's one-time secret: what later proves this phone wrote it.
    pub key: String,
}

fn sign(wallet: &str, body: Body, stamp: Option<&str>) -> Result<Signed, PhoneError> {
    let mut wallet: Wallet = serde_json::from_str(wallet).map_err(bad)?;
    let token = match body {
        Body::Report(_) => wallet.report.pop(),
        Body::Vote(_) => wallet.vote.pop(),
        Body::Probe(_) => wallet.probe.pop(),
    }
    .ok_or(PhoneError::NoTokens)?;
    let seed: [u8; 32] = bytes(&token.key)?.try_into().map_err(bad)?;
    let key = SigningKey::from_bytes(&seed);
    let text = serde_json::to_string(&body).map_err(bad)?;
    let mut message = Message {
        day: wallet.day,
        key: b64(key.verifying_key().as_bytes()),
        token: token.signature,
        randomizer: token.randomizer,
        signature: b64(&key.sign(text.as_bytes()).to_bytes()),
        pseudonym: String::new(),
        proof: String::new(),
        stamp: None,
        body: text,
    };
    if let Some(stamp) = stamp {
        let held: Held = serde_json::from_str(stamp).map_err(bad)?;
        let secret = SigningKey::from_bytes(&bytes(&held.secret)?.try_into().map_err(bad)?);
        message.stamp = Some(Stamp {
            week: held.week,
            key: b64(secret.verifying_key().as_bytes()),
            signature: held.signature,
            randomizer: held.randomizer,
            used: stamp::sign(&secret, &use_message(&message.key, &message.body)),
        });
    }
    let scope = match &body {
        Body::Report(_) => message.id(),
        Body::Vote(vote) => vote.report.clone(),
        Body::Probe(probe) => probe.scope().ok_or(PhoneError::BadData)?,
    };
    let public = BBSplusPublicKey::from_bytes(&bytes(&wallet.public)?).map_err(bad)?;
    let nym = PseudonymSecret::from_bytes(bytes(&wallet.nym)?.as_slice().try_into().map_err(bad)?).map_err(bad)?;
    let blind = BlindFactor::from_bytes(bytes(&wallet.blind)?.as_slice().try_into().map_err(bad)?).map_err(bad)?;
    let (proof, pseudonym, _) = BlindPoKSignature::<Bbs>::proof_gen_with_nym(
        &public,
        &bytes(&wallet.signature)?,
        &[nym],
        scope.as_bytes(),
        BlindProofGenInput {
            header: Some(&wallet.day.to_be_bytes()),
            ph: Some(message.body.as_bytes()),
            issuer_messages: &[],
            blind_messages: &[],
            issuer_message_disclosures: &[],
            blind_message_disclosures: &[],
            secret_prover_blind: Some(&blind),
        },
    )
    .map_err(bad)?;
    message.pseudonym = b64(&pseudonym.to_bytes());
    message.proof = b64(&proof.to_bytes());
    Ok(Signed {
        id: message.id(),
        key: token.key,
        wire: message.encode(),
        message: serde_json::to_string(&message).map_err(bad)?,
        wallet: serde_json::to_string(&wallet).map_err(bad)?,
    })
}

#[uniffi::export]
pub fn sign_report(wallet: String, report: Report) -> Result<Signed, PhoneError> {
    sign(&wallet, Body::Report(report), None)
}

/// The same, staking a trust stamp on it.
#[uniffi::export]
pub fn sign_stamped_report(wallet: String, report: Report, stamp: String) -> Result<Signed, PhoneError> {
    sign(&wallet, Body::Report(report), Some(&stamp))
}

/// The week a stored stamp was signed in; it is good in that one and the next.
#[uniffi::export]
pub fn stamp_week(stamp: String) -> u32 {
    serde_json::from_str::<Held>(&stamp).map_or(0, |held| held.week)
}

/// A stamp as the app keeps it.
#[derive(Serialize, Deserialize)]
struct Held {
    week: u32,
    secret: String,
    signature: String,
    randomizer: String,
}

/// Asking for what a confirmed report earned: two new stamps at most.
#[derive(uniffi::Object)]
pub struct StampClaim {
    key: StampKey,
    request: String,
    pending: Mutex<Vec<Unsigned>>,
}

#[uniffi::export]
impl StampClaim {
    /// `keys` is the issuer's stamp keys as it serves them; `report` and `key` are from the report's [Signed].
    #[uniffi::constructor]
    pub fn new(keys: String, report: String, key: String) -> Result<Self, PhoneError> {
        let keys: Vec<StampKey> = serde_json::from_str(&keys).map_err(bad)?;
        let newest = keys.into_iter().max_by_key(|k| k.week).ok_or(PhoneError::BadData)?;
        let public = Pk::from_der(&bytes(&newest.key)?).map_err(bad)?;
        let mut pending = Vec::new();
        let mut blinded = Vec::new();
        for _ in 0..2 {
            let secret = SigningKey::from_bytes(&rand::random::<[u8; 32]>());
            let blinding =
                public.blind(&mut DefaultRng, stamp_message(secret.verifying_key().as_bytes())).map_err(bad)?;
            blinded.push(b64(blinding.blind_message.as_ref()));
            pending.push(Unsigned { key: secret, blinding });
        }
        let author = SigningKey::from_bytes(&bytes(&key)?.try_into().map_err(bad)?);
        let signature = stamp::sign(&author, &claim_message(&report, &blinded));
        let request = serde_json::json!({ "report": report, "blinded": blinded, "signature": signature });
        Ok(StampClaim { key: newest, request: request.to_string(), pending: Mutex::new(pending) })
    }

    /// What to send to the issuer.
    pub fn request(&self) -> String {
        self.request.clone()
    }

    /// The stamps in the issuer's answer, each to be kept as it is.
    pub fn finish(&self, response: String) -> Result<Vec<String>, PhoneError> {
        #[derive(Deserialize)]
        struct Answer {
            week: u32,
            signatures: Vec<String>,
        }
        let answer: Answer = serde_json::from_str(&response).map_err(bad)?;
        if answer.week != self.key.week {
            return Err(PhoneError::BadData);
        }
        let public = Pk::from_der(&bytes(&self.key.key)?).map_err(bad)?;
        let pending = std::mem::take(&mut *self.pending.lock().map_err(bad)?);
        pending
            .into_iter()
            .zip(answer.signatures)
            .map(|(unsigned, signed)| {
                let message = stamp_message(unsigned.key.verifying_key().as_bytes());
                let signature = public.finalize(&bytes(&signed)?.into(), &unsigned.blinding, message).map_err(bad)?;
                serde_json::to_string(&Held {
                    week: answer.week,
                    secret: b64(&unsigned.key.to_bytes()),
                    signature: b64(signature.as_ref()),
                    randomizer: b64(unsigned.blinding.msg_randomizer.ok_or(PhoneError::BadData)?.as_ref()),
                })
                .map_err(bad)
            })
            .collect()
    }
}

#[uniffi::export]
pub fn sign_vote(wallet: String, vote: Vote) -> Result<Signed, PhoneError> {
    sign(&wallet, Body::Vote(vote), None)
}

#[uniffi::export]
pub fn sign_probe(wallet: String, probe: Probe) -> Result<Signed, PhoneError> {
    sign(&wallet, Body::Probe(probe), None)
}

/// What a phone's key attestation must answer to, so that one made for another request or day is no use.
/// `request` is the JSON from `Issuance::request`.
#[uniffi::export]
pub fn attestation_challenge(day: u32, device: String, request: String) -> Result<Vec<u8>, PhoneError> {
    let request: IssueRequest = serde_json::from_str(&request).map_err(bad)?;
    Ok(crate::crypto::challenge(day, &device, &request).to_vec())
}

/// The day a wallet is for, or 0 if there is none.
#[uniffi::export]
pub fn wallet_day(wallet: String) -> u32 {
    serde_json::from_str::<Wallet>(&wallet).map(|w| w.day).unwrap_or(0)
}

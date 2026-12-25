//! Anonymous permission to speak.
//!
//! Tokens are blind RSA signatures (RFC 9474): the issuer signs a one-time key without seeing it, so it cannot
//! later tell whose message it is, and each day's budget of them is the limit on spam. Pseudonyms are BBS
//! per-verifier pseudonyms: one stable ID per phone and report, so one phone gets one vote, while its votes on
//! different reports cannot be linked. BBS comes from `zkryptium`, which has had no public audit.

use base64::{Engine, engine::general_purpose::STANDARD as B64};
use blind_rsa_signatures::{
    DefaultRng, KeyPair, MessageRandomizer, PSS, PublicKey, Randomized, SecretKey, Sha384, Signature,
};
use ed25519_dalek::{Verifier, VerifyingKey};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use zkryptium::{
    bbsplus::{
        ciphersuites::BbsCiphersuite,
        keys::{BBSplusPublicKey, BBSplusSecretKey},
        proof::BlindProofVerifyInput,
        pseudonym::{BBSplusPseudonym, PseudonymSecret},
    },
    keys::pair::KeyPair as BbsKeyPair,
    schemes::{
        algorithms::{BBSplus, BbsBls12381Sha256 as Suite, Scheme},
        generics::{BlindPoKSignature, BlindSignature, Commitment},
    },
};

use crate::message::{Body, Message};

pub type Pk = PublicKey<Sha384, PSS, Randomized>;
pub type Sk = SecretKey<Sha384, PSS, Randomized>;
pub type Bbs = BBSplus<<Suite as Scheme>::Ciphersuite>;

/// A day's budget for one device.
pub const REPORTS_PER_DAY: usize = 10;
pub const VOTES_PER_DAY: usize = 40;
/// Speed samples, one per piece of road: enough for a long day's driving.
pub const PROBES_PER_DAY: usize = 100;

pub fn b64(bytes: &[u8]) -> String {
    B64.encode(bytes)
}

pub fn unb64(text: &str) -> Option<Vec<u8>> {
    B64.decode(text).ok()
}

/// What a token signs: its one-time key, in a domain of its own.
pub fn token_message(key: &[u8]) -> Vec<u8> {
    [b"unomaps/token/v1".as_slice(), key].concat()
}

/// The issuer's public keys for one day. Tokens die with the day's keys, so they cannot be hoarded.
#[derive(Serialize, Deserialize, Clone, PartialEq, Debug)]
pub struct IssuerKeys {
    pub day: u32,
    pub report: String,
    pub vote: String,
    pub credential: String,
    /// For speed samples. Empty from a key file made before there were any.
    #[serde(default)]
    pub probe: String,
}

impl IssuerKeys {
    /// A short name for these keys, to take trust away from them by.
    pub fn fingerprint(&self) -> String {
        let text = [self.report.as_str(), &self.vote, &self.credential, &self.probe].join("|");
        Sha256::digest(text.as_bytes())[..16].iter().map(|b| format!("{b:02x}")).collect()
    }
}

#[derive(Serialize, Deserialize, Clone)]
pub struct IssuerSecret {
    pub day: u32,
    report: String,
    vote: String,
    credential: String,
    #[serde(default)]
    probe: String,
    pub public: IssuerKeys,
}

/// What a phone asks for once a day: values the issuer signs without being able to read them.
#[derive(Serialize, Deserialize)]
pub struct IssueRequest {
    pub report: Vec<String>,
    pub vote: Vec<String>,
    pub probe: Vec<String>,
    pub commitment: String,
}

pub fn challenge(day: u32, device: &str, request: &IssueRequest) -> [u8; 32] {
    let mut hash = Sha256::new();
    hash.update(b"unomaps/attest/v1");
    hash.update(day.to_be_bytes());
    let blinded = request.report.iter().chain(&request.vote).chain(&request.probe);
    for part in [device].into_iter().chain(blinded.map(String::as_str)) {
        hash.update((part.len() as u32).to_be_bytes());
        hash.update(part.as_bytes());
    }
    hash.update(request.commitment.as_bytes());
    hash.finalize().into()
}

#[derive(Serialize, Deserialize)]
pub struct IssueResponse {
    pub report: Vec<String>,
    pub vote: Vec<String>,
    pub probe: Vec<String>,
    pub signature: String,
    pub entropy: String,
}

impl IssuerSecret {
    pub fn generate(day: u32) -> Self {
        let rsa = || KeyPair::<Sha384, PSS, Randomized>::generate(&mut DefaultRng, 2048).expect("RSA key");
        let (report, vote, probe) = (rsa(), rsa(), rsa());
        let ikm: Vec<u8> = (0..<Suite as Scheme>::Ciphersuite::IKM_LEN).map(|_| rand::random()).collect();
        let credential = BbsKeyPair::<Bbs>::generate(&ikm, None, None).expect("BBS key");
        IssuerSecret {
            day,
            report: b64(&report.sk.to_der().expect("DER")),
            vote: b64(&vote.sk.to_der().expect("DER")),
            probe: b64(&probe.sk.to_der().expect("DER")),
            credential: b64(&credential.private_key().to_bytes()),
            public: IssuerKeys {
                day,
                report: b64(&report.pk.to_der().expect("DER")),
                vote: b64(&vote.pk.to_der().expect("DER")),
                credential: b64(&credential.public_key().to_bytes()),
                probe: b64(&probe.pk.to_der().expect("DER")),
            },
        }
    }

    /// Signs a day's batch. The caller has already checked who may ask.
    pub fn issue(&self, request: &IssueRequest) -> Option<IssueResponse> {
        if request.report.len() > REPORTS_PER_DAY
            || request.vote.len() > VOTES_PER_DAY
            || request.probe.len() > PROBES_PER_DAY
        {
            return None;
        }
        let sign = |key: &str, blinded: &[String]| -> Option<Vec<String>> {
            let sk = Sk::from_der(&unb64(key)?).ok()?;
            blinded.iter().map(|b| Some(b64(sk.blind_sign(unb64(b)?).ok()?.as_ref()))).collect()
        };
        let secret = BBSplusSecretKey::from_bytes(&unb64(&self.credential)?).ok()?;
        let public = BBSplusPublicKey::from_bytes(&unb64(&self.public.credential)?).ok()?;
        // One secret and nothing else: a longer commitment would only make the issuer do more work.
        let one = Commitment::<Bbs>::commit_with_nym(None, PseudonymSecret::random_vec(1)).ok()?.0.to_bytes().len();
        if unb64(&request.commitment)?.len() != one {
            return None;
        }
        let entropy = PseudonymSecret::random();
        let signature = BlindSignature::<Bbs>::blind_sign_with_nym(
            &secret,
            &public,
            Some(&unb64(&request.commitment)?),
            1,
            Some(&self.day.to_be_bytes()),
            &entropy,
            None,
        )
        .ok()?;
        // The commitment type is only here to reject rubbish early with a clear failure.
        Commitment::<Bbs>::from_bytes(&unb64(&request.commitment)?).ok()?;
        Some(IssueResponse {
            report: sign(&self.report, &request.report)?,
            vote: sign(&self.vote, &request.vote)?,
            probe: sign(&self.probe, &request.probe)?,
            signature: b64(&signature.to_bytes()),
            entropy: b64(&entropy.to_bytes()),
        })
    }
}

#[derive(Debug, PartialEq)]
pub enum Reject {
    Malformed,
    BadToken,
    BadSignature,
    BadProof,
}

/// Checks a message against the issuer's keys for its day, and returns what it says.
/// Whether the token or pseudonym has been used before is for whoever keeps the messages to decide.
pub fn verify(message: &Message, keys: &IssuerKeys) -> Result<Body, Reject> {
    if message.body.len() > 2048 || message.day != keys.day {
        return Err(Reject::Malformed);
    }
    let body: Body = serde_json::from_str(&message.body).map_err(|_| Reject::Malformed)?;
    let bytes = |text: &str| unb64(text).ok_or(Reject::Malformed);
    let key: [u8; 32] = bytes(&message.key)?.try_into().map_err(|_| Reject::Malformed)?;

    let issuer = match body {
        Body::Report(_) => &keys.report,
        Body::Vote(_) => &keys.vote,
        Body::Probe(_) => &keys.probe,
    };
    let issuer = Pk::from_der(&bytes(issuer)?).map_err(|_| Reject::Malformed)?;
    let randomizer: [u8; 32] = bytes(&message.randomizer)?.try_into().map_err(|_| Reject::Malformed)?;
    issuer
        .verify(&Signature(bytes(&message.token)?), Some(MessageRandomizer(randomizer)), token_message(&key))
        .map_err(|_| Reject::BadToken)?;

    let signature = ed25519_dalek::Signature::from_slice(&bytes(&message.signature)?).map_err(|_| Reject::Malformed)?;
    VerifyingKey::from_bytes(&key)
        .map_err(|_| Reject::Malformed)?
        .verify(message.body.as_bytes(), &signature)
        .map_err(|_| Reject::BadSignature)?;

    let scope = match &body {
        Body::Report(_) => message.id(),
        Body::Vote(vote) => vote.report.clone(),
        Body::Probe(probe) => probe.scope().ok_or(Reject::Malformed)?,
    };
    let public = BBSplusPublicKey::from_bytes(&bytes(&keys.credential)?).map_err(|_| Reject::Malformed)?;
    let pseudonym = BBSplusPseudonym::from_bytes(&bytes(&message.pseudonym)?).map_err(|_| Reject::BadProof)?;
    BlindPoKSignature::<Bbs>::from_bytes(&bytes(&message.proof)?, 0)
        .map_err(|_| Reject::BadProof)?
        .proof_verify_with_nym(
            &public,
            &pseudonym,
            scope.as_bytes(),
            1,
            BlindProofVerifyInput {
                header: Some(&message.day.to_be_bytes()),
                ph: Some(message.body.as_bytes()),
                issuer_known_messages_no: 0,
                disclosed_messages: &[],
                message_disclosures: &[],
            },
        )
        .map_err(|_| Reject::BadProof)?;
    Ok(body)
}

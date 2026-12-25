//! Trust stamps: what a driver stakes on a report, without giving a name.
//!
//! A stamp is a blind RSA signature on a one-time key, so the issuer cannot tell whose it was when it is spent, and two
//! stamps of one phone cannot be linked. A report that carries one is believed at once. A stamp is earned by having
//! written a report that others confirmed; one staked on a report nobody confirms is gone.

use blind_rsa_signatures::{DefaultRng, KeyPair, MessageRandomizer, PSS, Randomized, Sha384, Signature};
use ed25519_dalek::{Signer, SigningKey, Verifier, VerifyingKey};
use serde::{Deserialize, Serialize};

use crate::crypto::{Pk, Sk, b64, unb64};
use crate::message::Message;

/// New stamp keys each week; a stamp is good in its own week and the next.
pub fn week_of(day: u32) -> u32 {
    day / 7
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct StampKey {
    pub week: u32,
    pub key: String,
}

#[derive(Serialize, Deserialize, Clone)]
pub struct StampSecret {
    secret: String,
    pub public: StampKey,
}

impl StampSecret {
    pub fn generate(week: u32) -> Self {
        let pair = KeyPair::<Sha384, PSS, Randomized>::generate(&mut DefaultRng, 2048).expect("RSA key");
        StampSecret {
            secret: b64(&pair.sk.to_der().expect("DER")),
            public: StampKey { week, key: b64(&pair.pk.to_der().expect("DER")) },
        }
    }

    /// The caller has checked that these have been earned.
    pub fn sign(&self, blinded: &[String]) -> Option<Vec<String>> {
        let sk = Sk::from_der(&unb64(&self.secret)?).ok()?;
        blinded.iter().map(|b| Some(b64(sk.blind_sign(unb64(b)?).ok()?.as_ref()))).collect()
    }
}

/// A stamp as a message carries it.
#[derive(Serialize, Deserialize, Clone, PartialEq, prost::Message)]
pub struct Stamp {
    #[prost(uint32, tag = "1")]
    pub week: u32,
    /// The one-time key that was signed.
    #[prost(string, tag = "2")]
    pub key: String,
    /// The issuer's blind signature on it.
    #[prost(string, tag = "3")]
    pub signature: String,
    #[prost(string, tag = "4")]
    pub randomizer: String,
    /// The key's signature on the message it is spent on, so that nobody can lift it onto another.
    #[prost(string, tag = "5")]
    pub used: String,
}

/// What the issuer's signature is on.
pub fn stamp_message(key: &[u8]) -> Vec<u8> {
    [b"unomaps/stamp/v1".as_slice(), key].concat()
}

/// What the stamp's key signs when it is spent.
pub fn use_message(message_key: &str, body: &str) -> Vec<u8> {
    [b"unomaps/stamp-use/v1".as_slice(), message_key.as_bytes(), b"\0", body.as_bytes()].concat()
}

/// What the key of a report signs to claim what the report earned.
pub fn claim_message(report: &str, blinded: &[String]) -> Vec<u8> {
    format!("unomaps/claim/v1|{report}|{}", blinded.join("|")).into_bytes()
}

pub fn signed_by(key: &str, text: &[u8], signature: &str) -> bool {
    let check = || -> Option<bool> {
        let key = VerifyingKey::from_bytes(&unb64(key)?.try_into().ok()?).ok()?;
        let signature = ed25519_dalek::Signature::from_slice(&unb64(signature)?).ok()?;
        Some(key.verify(text, &signature).is_ok())
    };
    check() == Some(true)
}

pub fn sign(key: &SigningKey, text: &[u8]) -> String {
    b64(&key.sign(text).to_bytes())
}

/// Whether the message carries a stamp signed by one of these keys, in time, and spent on this very message.
pub fn stamped(message: &Message, keys: &[StampKey]) -> bool {
    let Some(stamp) = &message.stamp else { return false };
    let week = week_of(message.day);
    if stamp.week > week || stamp.week + 1 < week {
        return false;
    }
    let genuine = |issuer: &StampKey| -> Option<bool> {
        let key = unb64(&stamp.key)?;
        let randomizer: [u8; 32] = unb64(&stamp.randomizer)?.try_into().ok()?;
        let public = Pk::from_der(&unb64(&issuer.key)?).ok()?;
        let signature = Signature(unb64(&stamp.signature)?);
        Some(public.verify(&signature, Some(MessageRandomizer(randomizer)), stamp_message(&key)).is_ok())
    };
    keys.iter().any(|k| k.week == stamp.week && genuine(k) == Some(true))
        && signed_by(&stamp.key, &use_message(&message.key, &message.body), &stamp.used)
}

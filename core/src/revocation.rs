//! Withdrawing an issuer's keys by signature. The key that signs is made once and kept off the issuer's server, so that
//! its operator can still withdraw keys after that server is taken over, and nodes can pass the word to each other
//! without trusting whoever carried it.

use ed25519_dalek::{Signature, Signer, SigningKey, Verifier, VerifyingKey};
use serde::{Deserialize, Serialize};

use crate::crypto::{b64, unb64};

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
pub struct Revocation {
    /// Of the keys withdrawn, as `IssuerKeys::fingerprint` gives it.
    pub fingerprint: String,
    pub signature: String,
}

fn signed(fingerprint: &str) -> Vec<u8> {
    // Says what the signature is for, so that no other signature by this key can be passed off as one.
    format!("unomaps/v1/revoke/{fingerprint}").into_bytes()
}

/// A new signing key: the secret to keep offline, and the public half nodes are given.
pub fn new_key() -> (String, String) {
    let secret: [u8; 32] = rand::random();
    (b64(&secret), b64(SigningKey::from_bytes(&secret).verifying_key().as_bytes()))
}

pub fn revoke(secret: &str, fingerprint: &str) -> Option<Revocation> {
    let secret: [u8; 32] = unb64(secret.trim())?.try_into().ok()?;
    let signature = SigningKey::from_bytes(&secret).sign(&signed(fingerprint));
    Some(Revocation { fingerprint: fingerprint.to_owned(), signature: b64(&signature.to_bytes()) })
}

impl Revocation {
    /// Whether one of `trusted`, public keys as `new_key` gives them, signed this.
    pub fn signed_by(&self, trusted: &[String]) -> bool {
        let Some(signature) = unb64(&self.signature).and_then(|s| Signature::from_slice(&s).ok()) else { return false };
        trusted.iter().any(|key| {
            let key: Option<[u8; 32]> = unb64(key).and_then(|k| k.try_into().ok());
            key.and_then(|k| VerifyingKey::from_bytes(&k).ok())
                .is_some_and(|k| k.verify(&signed(&self.fingerprint), &signature).is_ok())
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_holder_of_a_trusted_key_can_withdraw() {
        let (secret, public) = new_key();
        let (other_secret, _) = new_key();
        let real = revoke(&secret, "abc").unwrap();
        assert!(real.signed_by(std::slice::from_ref(&public)));
        assert!(!revoke(&other_secret, "abc").unwrap().signed_by(std::slice::from_ref(&public)));
        // The same signature cannot be moved to other keys.
        let moved = Revocation { fingerprint: "abd".into(), ..real };
        assert!(!moved.signed_by(&[public]));
    }
}

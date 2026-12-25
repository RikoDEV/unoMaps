//! A published list of servers, for drivers to choose from: nothing finds servers by itself. Whoever publishes a list
//! signs it, and the app takes only one signed by the key it was built with, so that the host serving the file cannot
//! put servers of its own in it.

use ed25519_dalek::{Signature, Signer, SigningKey, Verifier, VerifyingKey};
use serde::{Deserialize, Serialize};

use crate::crypto::{IssuerKeys, b64, unb64};

/// The file as published. The signature is over the list's bytes as they are, so nothing has to agree on how JSON is
/// written.
#[derive(Serialize, Deserialize)]
struct Signed {
    list: String,
    signature: String,
}

fn signed(list: &[u8]) -> Vec<u8> {
    // Says what the signature is for, so that no other signature by this key can be passed off as one.
    [b"unomaps/v1/servers\n".as_slice(), list].concat()
}

/// The file to publish for `list`, signed with a secret as `revocation::new_key` gives it.
pub fn sign_server_list(secret: &str, list: &str) -> Option<String> {
    let secret: [u8; 32] = unb64(secret.trim())?.try_into().ok()?;
    let signature = SigningKey::from_bytes(&secret).sign(&signed(list.as_bytes()));
    serde_json::to_string(&Signed { list: b64(list.as_bytes()), signature: b64(&signature.to_bytes()) }).ok()
}

/// The list in a published file, if the holder of `public` signed it.
#[uniffi::export]
pub fn open_server_list(file: String, public: String) -> Option<String> {
    let file: Signed = serde_json::from_str(&file).ok()?;
    let list = unb64(&file.list)?;
    let signature = Signature::from_slice(&unb64(&file.signature)?).ok()?;
    let key: [u8; 32] = unb64(public.trim())?.try_into().ok()?;
    VerifyingKey::from_bytes(&key).ok()?.verify(&signed(&list), &signature).ok()?;
    String::from_utf8(list).ok()
}

/// The names of the keys an issuer publishes at `/issuer/keys`, to compare with those a node trusts.
#[uniffi::export]
pub fn issuer_fingerprints(published: String) -> Vec<String> {
    let keys: Vec<IssuerKeys> = serde_json::from_str(&published).unwrap_or_default();
    keys.iter().map(IssuerKeys::fingerprint).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::revocation::new_key;

    #[test]
    fn only_a_list_signed_by_the_trusted_key_is_opened() {
        let (secret, public) = new_key();
        let (_, other) = new_key();
        let file = sign_server_list(&secret, r#"{"servers":[]}"#).unwrap();
        assert_eq!(open_server_list(file.clone(), public.clone()).unwrap(), r#"{"servers":[]}"#);
        assert!(open_server_list(file.clone(), other).is_none());
        // Another list under the same signature.
        let mut changed: Signed = serde_json::from_str(&file).unwrap();
        changed.list = b64(br#"{"servers":[{}]}"#);
        assert!(open_server_list(serde_json::to_string(&changed).unwrap(), public).is_none());
    }
}

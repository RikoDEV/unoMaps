//! Android key attestation: proof, signed up to Google's root, that the key behind a request was made in the secure
//! hardware of a certified phone with a locked bootloader, by our app, for exactly this request.
//!
//! <https://developer.android.com/privacy-and-security/security-key-attestation>

use std::sync::RwLock;
use std::collections::HashSet;

use sha2::{Digest, Sha256};
use x509_parser::prelude::*;

/// Google's published roots (https://android.googleapis.com/attestation/root).
const GOOGLE_ROOTS: &str = include_str!("../roots/google.pem");
const EXTENSION: &str = "1.3.6.1.4.1.11129.2.1.17";
/// Carried by chains of keys provisioned remotely, which are short-lived and whose dates therefore count.
const PROVISIONED: &str = "1.3.6.1.4.1.11129.2.1.30";
/// The serial number in the subject of the root for keys put in at the factory. Phones launched before 2021 have
/// certificates under it that have run out, and Google says to trust them still.
const FACTORY_ROOT: &str = "f92009e853b6b045";

pub struct Policy {
    /// The public keys of trusted roots.
    roots: Vec<Vec<u8>>,
    /// The app's package name.
    pub package: String,
    /// SHA-256 of the certificates the app may be signed with.
    pub digests: Vec<Vec<u8>>,
    /// Takes emulators and other keys made in software. For development only: they prove nothing.
    pub allow_software: bool,
    /// Serial numbers, in hex, of certificates Google has withdrawn.
    revoked: RwLock<HashSet<String>>,
}

impl Policy {
    pub fn new(package: String, digests: Vec<Vec<u8>>) -> Policy {
        let roots = x509_parser::pem::Pem::iter_from_buffer(GOOGLE_ROOTS.as_bytes())
            .filter_map(Result::ok)
            .filter_map(|p| Some(p.parse_x509().ok()?.public_key().raw.to_vec()))
            .collect();
        Policy { roots, package, digests, allow_software: false, revoked: RwLock::default() }
    }

    /// Trusts one more root, such as a test's.
    pub fn trust(&mut self, certificate: &[u8]) -> Result<(), &'static str> {
        let (_, parsed) = X509Certificate::from_der(certificate).map_err(|_| "unreadable root")?;
        self.roots.push(parsed.public_key().raw.to_vec());
        Ok(())
    }

    /// Reads Google's status list: every serial in it is refused, whatever its state.
    /// <https://android.googleapis.com/attestation/status>
    /// The list given takes the place of the one held, so a newer file can be read while serving.
    pub fn revoke_from(&self, status: &str) -> serde_json::Result<()> {
        let list: serde_json::Value = serde_json::from_str(status)?;
        let Some(entries) = list["entries"].as_object() else {
            return Err(serde::de::Error::custom("the revocation list has no entries"));
        };
        let serials = entries.keys();
        *self.revoked.write().unwrap() = serials.map(|s| s.trim_start_matches('0').to_lowercase()).collect();
        Ok(())
    }

    /// `chain` is the certificates from the attested key up to the root, as DER.
    pub fn check(&self, chain: &[Vec<u8>], challenge: &[u8]) -> Result<(), &'static str> {
        if chain.len() < 2 || chain.len() > 8 {
            return Err("not a chain");
        }
        let certificates = chain
            .iter()
            .map(|der| X509Certificate::from_der(der).map(|(_, c)| c).map_err(|_| "unreadable certificate"))
            .collect::<Result<Vec<_>, _>>()?;
        let top = &certificates[certificates.len() - 1];
        let factory = top
            .subject()
            .iter_attributes()
            .any(|a| a.attr_type().to_id_string() == "2.5.4.5" && a.as_str() == Ok(FACTORY_ROOT))
            && !certificates.iter().any(|c| c.extensions().iter().any(|e| e.oid.to_id_string() == PROVISIONED));
        for (i, certificate) in certificates.iter().enumerate() {
            let above = certificates.get(i + 1).unwrap_or(certificate);
            certificate.verify_signature(Some(above.public_key())).map_err(|_| "broken chain")?;
            // Attested keys and some of the chain carry odd dates; the ones above them are held to theirs.
            // The withdrawal list, not the date, is what stops a factory key. An emulator's chain has run out too.
            if i > 0 && !factory && !self.allow_software && !certificate.validity().is_valid() {
                return Err("expired certificate");
            }
            if self.revoked.read().unwrap().contains(certificate.serial.to_str_radix(16).trim_start_matches('0')) {
                return Err("revoked certificate");
            }
        }

        let extension = |c: &X509Certificate| {
            c.extensions().iter().find(|e| e.oid.to_id_string() == EXTENSION).map(|e| e.value.to_vec())
        };
        // Only the attested key itself may carry it: else any genuine key could sign a made-up one below it.
        if certificates[1..].iter().any(|c| extension(c).is_some()) {
            return Err("attestation not on the key");
        }
        let description = extension(&certificates[0]).ok_or("no attestation")?;
        let attested = parse(&description).ok_or("unreadable attestation")?;
        if attested.challenge != challenge {
            return Err("made for another request");
        }

        let root = top.public_key().raw;
        if !self.allow_software {
            if !self.roots.iter().any(|r| r.as_slice() == root) {
                return Err("unknown root");
            }
            if attested.security_level == 0 {
                return Err("key made in software");
            }
            if !(attested.locked && attested.verified) {
                return Err("bootloader unlocked or system modified");
            }
        }
        if attested.package != self.package.as_bytes() {
            return Err("another app");
        }
        if !attested.digests.iter().any(|d| self.digests.iter().any(|ours| ours == d)) {
            return Err("app signed by someone else");
        }
        Ok(())
    }
}

struct Attested {
    security_level: u8,
    challenge: Vec<u8>,
    locked: bool,
    verified: bool,
    package: Vec<u8>,
    digests: Vec<Vec<u8>>,
}

/// One DER value: its tag number and contents, and what follows it.
fn value(bytes: &[u8]) -> Option<(u32, &[u8], &[u8])> {
    let (&first, mut rest) = bytes.split_first()?;
    let mut tag = u32::from(first & 0x1f);
    if tag == 0x1f {
        tag = 0;
        loop {
            let (&next, after) = rest.split_first()?;
            rest = after;
            tag = tag.checked_mul(128)? + u32::from(next & 0x7f);
            if next & 0x80 == 0 {
                break;
            }
        }
    }
    let (&length, mut rest) = rest.split_first()?;
    let mut length = usize::from(length);
    if length >= 0x80 {
        let count = length & 0x7f;
        if count == 0 || count > 3 || rest.len() < count {
            return None;
        }
        length = rest[..count].iter().fold(0, |n, b| n * 256 + usize::from(*b));
        rest = &rest[count..];
    }
    (rest.len() >= length).then(|| (tag, &rest[..length], &rest[length..]))
}

fn values(mut bytes: &[u8]) -> Option<Vec<(u32, &[u8])>> {
    let mut found = Vec::new();
    while !bytes.is_empty() {
        let (tag, inside, rest) = value(bytes)?;
        found.push((tag, inside));
        bytes = rest;
    }
    Some(found)
}

fn inside(bytes: &[u8]) -> Option<&[u8]> {
    value(bytes).map(|v| v.1)
}

/// KeyDescription: versions and levels, the challenge, then what software and what the hardware vouch for.
fn parse(extension: &[u8]) -> Option<Attested> {
    let fields = values(inside(extension)?)?;
    let security_level = *fields.get(1)?.1.first()?;
    let challenge = fields.get(4)?.1.to_vec();
    let software = values(fields.get(6)?.1)?;
    let hardware = values(fields.get(7)?.1)?;
    let tagged = |list: &[(u32, &[u8])], tag: u32| list.iter().find(|v| v.0 == tag).map(|v| v.1.to_vec());

    // rootOfTrust [704]: key, deviceLocked, verifiedBootState (0 is verified).
    let (mut locked, mut verified) = (false, false);
    if let Some(root) = tagged(&hardware, 704) {
        let root = values(inside(&root)?)?;
        locked = root.get(1)?.1.first().is_some_and(|b| *b != 0);
        verified = root.get(2)?.1.first() == Some(&0);
    }
    // attestationApplicationId [709]: a set of packages, then a set of signing digests.
    let application = tagged(&software, 709).or_else(|| tagged(&hardware, 709))?;
    let application = values(inside(inside(&application)?)?)?;
    let package = values(application.first()?.1)?;
    let package = values(package.first()?.1)?.first()?.1.to_vec();
    let digests = values(application.get(1)?.1)?.into_iter().map(|v| v.1.to_vec()).collect();
    Some(Attested { security_level, challenge, locked, verified, package, digests })
}

pub fn hex_digest(bytes: &[u8]) -> String {
    Sha256::digest(bytes).iter().map(|b| format!("{b:02x}")).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use rcgen::{BasicConstraints, CertificateParams, CustomExtension, IsCa, Issuer, KeyPair};

    fn der(tag: &[u8], content: &[u8]) -> Vec<u8> {
        let mut out = tag.to_vec();
        match content.len() {
            n if n < 128 => out.push(n as u8),
            n => out.extend([0x82, (n >> 8) as u8, n as u8]),
        }
        out.extend(content);
        out
    }

    fn sequence(parts: &[Vec<u8>]) -> Vec<u8> {
        der(&[0x30], &parts.concat())
    }

    fn octets(bytes: &[u8]) -> Vec<u8> {
        der(&[0x04], bytes)
    }

    pub struct Phone {
        pub level: u8,
        pub challenge: Vec<u8>,
        pub locked: bool,
        pub package: &'static str,
    }

    impl Default for Phone {
        fn default() -> Self {
            Phone { level: 1, challenge: b"challenge".to_vec(), locked: true, package: "pl.unomaps" }
        }
    }

    fn description(phone: &Phone) -> Vec<u8> {
        let number = |n: u8| der(&[0x02], &[n]);
        let level = |n: u8| der(&[0x0a], &[n]);
        let set = |parts: &[Vec<u8>]| der(&[0x31], &parts.concat());
        let application = sequence(&[
            set(&[sequence(&[octets(phone.package.as_bytes()), number(1)])]),
            set(&[octets(b"our-signing-digest")]),
        ]);
        let root = sequence(&[octets(b"key"), der(&[0x01], &[if phone.locked { 0xff } else { 0 }]), level(0)]);
        sequence(&[
            number(100),
            level(phone.level),
            number(100),
            level(phone.level),
            octets(&phone.challenge),
            octets(b""),
            // [709] and [704], as context tags with numbers too large for one byte.
            sequence(&[der(&[0xbf, 0x85, 0x45], &octets(&application))]),
            sequence(&[der(&[0xbf, 0x85, 0x40], &root)]),
        ])
    }

    /// A chain of an attested key and the root that signed it.
    fn chain(phone: &Phone) -> Vec<Vec<u8>> {
        dated(phone, None, 4096)
    }

    /// The same under a root with that serial number in its name, valid until the given year.
    fn dated(phone: &Phone, serial: Option<&str>, until: i32) -> Vec<Vec<u8>> {
        let root_key = KeyPair::generate().unwrap();
        let mut root = CertificateParams::new(Vec::new()).unwrap();
        root.is_ca = IsCa::Ca(BasicConstraints::Unconstrained);
        root.not_after = rcgen::date_time_ymd(until, 1, 1);
        if let Some(serial) = serial {
            root.distinguished_name.push(rcgen::DnType::CustomDnType(vec![2, 5, 4, 5]), serial);
        }
        let root_certificate = root.self_signed(&root_key).unwrap();
        let leaf_key = KeyPair::generate().unwrap();
        let mut leaf = CertificateParams::new(Vec::new()).unwrap();
        leaf.custom_extensions.push(CustomExtension::from_oid_content(&[1, 3, 6, 1, 4, 1, 11129, 2, 1, 17], description(phone)));
        let leaf = leaf.signed_by(&leaf_key, &Issuer::from_params(&root, &root_key)).unwrap();
        vec![leaf.der().to_vec(), root_certificate.der().to_vec()]
    }

    fn policy(chain: &[Vec<u8>]) -> Policy {
        let mut policy = Policy::new("pl.unomaps".into(), vec![b"our-signing-digest".to_vec()]);
        policy.trust(&chain[1]).unwrap();
        policy
    }

    fn judge(phone: Phone) -> Result<(), &'static str> {
        let chain = chain(&phone);
        policy(&chain).check(&chain, b"challenge")
    }

    #[test]
    fn googles_roots_are_read() {
        assert_eq!(Policy::new(String::new(), Vec::new()).roots.len(), 2);
    }

    #[test]
    fn takes_a_locked_phone_running_our_app() {
        assert_eq!(judge(Phone::default()), Ok(()));
    }

    #[test]
    fn only_factory_keys_may_have_run_out() {
        let phone = Phone::default();
        let judge = |chain: Vec<Vec<u8>>| policy(&chain).check(&chain, b"challenge");
        assert_eq!(judge(dated(&phone, None, 2020)), Err("expired certificate"));
        assert_eq!(judge(dated(&phone, Some(FACTORY_ROOT), 2020)), Ok(()));
    }

    #[test]
    fn refuses_everything_else() {
        assert_eq!(judge(Phone { level: 0, ..Phone::default() }), Err("key made in software"));
        assert_eq!(judge(Phone { locked: false, ..Phone::default() }), Err("bootloader unlocked or system modified"));
        assert_eq!(judge(Phone { package: "evil.app", ..Phone::default() }), Err("another app"));
        assert_eq!(judge(Phone { challenge: b"old".to_vec(), ..Phone::default() }), Err("made for another request"));
        let good = chain(&Phone::default());
        // A chain that ends in somebody's own root.
        let own = chain(&Phone::default());
        assert_eq!(policy(&good).check(&own, b"challenge"), Err("unknown root"));
        assert_eq!(policy(&good).check(&[good[0].clone(), own[1].clone()], b"challenge"), Err("broken chain"));
        assert_eq!(policy(&good).check(&good[..1], b"challenge"), Err("not a chain"));
        let withdrawn = policy(&good);
        let serial = X509Certificate::from_der(&good[0]).unwrap().1.serial.to_str_radix(16);
        withdrawn.revoke_from(&format!(r#"{{"entries":{{"{serial}":{{"status":"REVOKED"}}}}}}"#)).unwrap();
        assert_eq!(withdrawn.check(&good, b"challenge"), Err("revoked certificate"));
    }
}

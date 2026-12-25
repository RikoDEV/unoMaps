use std::{path::PathBuf, sync::Arc};

use clap::Parser;
use unomaps_relay::serve::{contact_address, contact_route, Tls, serve};
use unomaps_issuer::{Issuer, attest::Policy};

#[derive(Parser)]
struct Args {
    /// Whom to write to about this server and the data it receives. Shown to users with the app's privacy policy.
    #[arg(long, env = "UNOMAPS_CONTACT", value_parser = contact_address, required_unless_present_any = ["new_revocation_key", "revoke"])]
    contact: Option<String>,
    /// Make a key for signing revocations, write its secret to this file, print its public half and stop.
    #[arg(long)]
    new_revocation_key: Option<PathBuf>,
    /// Sign the withdrawal of the keys with this fingerprint, print it and stop. Post it to any node's /v1/revocations.
    #[arg(long, requires = "revocation_key")]
    revoke: Option<String>,
    /// The secret written by `--new-revocation-key`. Best kept on another machine than the issuer.
    #[arg(long)]
    revocation_key: Option<PathBuf>,
    #[arg(long, env = "UNOMAPS_LISTEN", default_value = "127.0.0.1:8788")]
    listen: String,
    /// Where the day's keys are kept.
    #[arg(long, env = "UNOMAPS_DATA", default_value = "data/issuer")]
    data: PathBuf,
    /// Nodes asked whether a report was confirmed, before stamps are given for it.
    #[arg(long = "node", default_value = "http://127.0.0.1:8787")]
    nodes: Vec<String>,
    /// Ask for Android key attestation. Needs at least one `--app-digest`.
    #[arg(long)]
    require_attestation: bool,
    #[arg(long, default_value = "pl.unomaps")]
    app_package: String,
    /// SHA-256 of the app's signing certificate, in hex (colons allowed).
    #[arg(long = "app-digest")]
    app_digests: Vec<String>,
    /// Accept emulators and other software keys. For development only.
    #[arg(long)]
    allow_software_attestation: bool,
    /// Google's attestation status list, saved from https://android.googleapis.com/attestation/status
    #[arg(long)]
    revocation_list: Option<PathBuf>,
    /// Withdraw today's keys, then serve with new ones.
    #[arg(long)]
    revoke_today: bool,
    /// With `--tls-key`: serve HTTPS with this certificate chain (PEM).
    #[arg(long, requires = "tls_key")]
    tls_cert: Option<PathBuf>,
    #[arg(long, requires = "tls_cert")]
    tls_key: Option<PathBuf>,
}

fn unhex(text: &str) -> anyhow::Result<Vec<u8>> {
    let text: String = text.chars().filter(|c| *c != ':').collect();
    anyhow::ensure!(text.len() == 64 && text.is_ascii(), "a SHA-256 digest is 64 hex digits");
    (0..32).map(|i| Ok(u8::from_str_radix(&text[i * 2..i * 2 + 2], 16)?)).collect()
}

/// Reads the revocation list again whenever the file is newer. One that cannot be used leaves the old one in force.
fn watch(issuer: Arc<Issuer>, list: PathBuf) {
    let changed = |file: &PathBuf| std::fs::metadata(file).and_then(|m| m.modified()).ok();
    let mut seen = changed(&list);
    tokio::spawn(async move {
        loop {
            tokio::time::sleep(std::time::Duration::from_secs(60)).await;
            let now = changed(&list);
            if now == seen {
                continue;
            }
            let read = std::fs::read_to_string(&list).map_err(anyhow::Error::from);
            match read.and_then(|text| issuer.reload_revocations(&text)) {
                Ok(()) => {
                    seen = now;
                    println!("read the revocation list again");
                }
                Err(error) => eprintln!("kept the old revocation list: {error}"),
            }
        }
    });
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let args = Args::parse();
    if let Some(file) = &args.new_revocation_key {
        anyhow::ensure!(!file.exists(), "{} is there already", file.display());
        let (secret, public) = unomaps_core::revocation::new_key();
        unomaps_relay::write_secret(file, secret.as_bytes())?;
        println!("{public}");
        return Ok(());
    }
    if let (Some(fingerprint), Some(file)) = (&args.revoke, &args.revocation_key) {
        let secret = std::fs::read_to_string(file)?;
        let signed = unomaps_core::revocation::revoke(&secret, fingerprint);
        println!("{}", serde_json::to_string(&signed.ok_or_else(|| anyhow::anyhow!("not a revocation key"))?)?);
        return Ok(());
    }
    let mut issuer = Issuer::open(Some(args.data.clone()))?;
    if args.require_attestation {
        anyhow::ensure!(!args.app_digests.is_empty(), "--require-attestation needs --app-digest");
        // Without it, a leaked factory key makes as many "phones" as anyone likes.
        anyhow::ensure!(args.revocation_list.is_some(), "--require-attestation needs --revocation-list");
        let digests = args.app_digests.iter().map(|d| unhex(d)).collect::<anyhow::Result<_>>()?;
        let mut policy = Policy::new(args.app_package, digests);
        policy.allow_software = args.allow_software_attestation;
        if let Some(list) = &args.revocation_list {
            policy.revoke_from(&std::fs::read_to_string(list)?)?;
        }
        issuer = issuer.require(policy);
    } else {
        println!("WARNING: no attestation asked for, so anyone can take any number of tokens");
    }
    if args.revoke_today {
        println!("withdrew {}", issuer.revoke_today()?);
    }
    issuer.trust(args.nodes.clone());
    let issuer = Arc::new(issuer);
    if let Some(list) = args.revocation_list.filter(|_| args.require_attestation) {
        watch(issuer.clone(), list);
    }
    let (app, key) = unomaps_relay::gateway(
        unomaps_issuer::router(issuer).merge(contact_route("/issuer/contact", args.contact.ok_or_else(|| anyhow::anyhow!("--contact is needed"))?)),
        Some(args.data.join("ohttp.secret")),
    )?;
    println!("oblivious HTTP key {}", unomaps_core::oblivious::key_fingerprint(key));
    serve(&args.listen, app, args.tls_cert.zip(args.tls_key).map(|(certificate, key)| Tls { certificate, key }), None).await
}

use std::{
    path::{Path, PathBuf},
    sync::Arc,
    time::Duration,
};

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
    #[arg(long = "node", env = "UNOMAPS_NODES", value_delimiter = ',', default_value = "http://127.0.0.1:8787")]
    nodes: Vec<String>,
    /// Ask for Android key attestation. Needs at least one `--app-digest`.
    #[arg(long)]
    require_attestation: bool,
    #[arg(long, default_value = "pl.unomaps")]
    app_package: String,
    /// SHA-256 of the app's signing certificate, in hex (colons allowed).
    #[arg(long = "app-digest", env = "UNOMAPS_APP_DIGEST", value_delimiter = ',')]
    app_digests: Vec<String>,
    /// Accept emulators and other software keys. For development only.
    #[arg(long)]
    allow_software_attestation: bool,
    /// Google's list of attestation keys no longer to be trusted: its address, read once a day, or a saved copy, read
    /// again whenever the file changes. Used with `--require-attestation`.
    #[arg(long, env = "UNOMAPS_REVOCATION_LIST", default_value = "https://android.googleapis.com/attestation/status")]
    revocation_list: String,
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

fn is_address(list: &str) -> bool {
    list.starts_with("https://") || list.starts_with("http://")
}

/// Downloads the revocation list, gives it to `take`, and keeps a copy once that accepts it.
async fn download(url: &str, copy: &Path, take: impl Fn(&str) -> anyhow::Result<()>) -> anyhow::Result<()> {
    let http = reqwest::Client::builder().timeout(Duration::from_secs(30)).build()?;
    let text = http.get(url).send().await?.error_for_status()?.text().await?;
    take(&text)?;
    unomaps_relay::write_secret(copy, text.as_bytes())?;
    Ok(())
}

/// The list to start with: a fresh one, or the last copy when that cannot be had. With neither, the issuer must not
/// start, as it could not tell leaked keys from good ones.
async fn first_list(url: &str, copy: &Path, take: impl Fn(&str) -> anyhow::Result<()>) -> anyhow::Result<()> {
    let Err(error) = download(url, copy, &take).await else { return Ok(()) };
    let Ok(text) = std::fs::read_to_string(copy) else {
        return Err(error.context("no revocation list, and no copy of an earlier one"));
    };
    eprintln!("using the saved revocation list: {error}");
    take(&text)
}

/// Downloads the list once a day. When that fails, the old one stays in force and it is tried again in ten minutes.
fn follow(issuer: Arc<Issuer>, url: String, copy: PathBuf) {
    tokio::spawn(async move {
        // Soon after the start, in case that had to use the saved copy.
        let mut wait = Duration::from_secs(600);
        loop {
            tokio::time::sleep(wait).await;
            wait = match download(&url, &copy, |text| issuer.reload_revocations(text)).await {
                Ok(()) => Duration::from_secs(86_400),
                Err(error) => {
                    eprintln!("kept the old revocation list: {error}");
                    Duration::from_secs(600)
                }
            };
        }
    });
}

/// Reads the revocation list again whenever the file is newer. One that cannot be used leaves the old one in force.
fn watch(issuer: Arc<Issuer>, list: PathBuf) {
    let changed = |file: &PathBuf| std::fs::metadata(file).and_then(|m| m.modified()).ok();
    let mut seen = changed(&list);
    tokio::spawn(async move {
        loop {
            tokio::time::sleep(Duration::from_secs(60)).await;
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
    let copy = args.data.join("attestation-status.json");
    let mut issuer = Issuer::open(Some(args.data.clone()))?;
    if args.require_attestation {
        anyhow::ensure!(!args.app_digests.is_empty(), "--require-attestation needs --app-digest");
        let digests = args.app_digests.iter().map(|d| unhex(d)).collect::<anyhow::Result<_>>()?;
        let mut policy = Policy::new(args.app_package, digests);
        policy.allow_software = args.allow_software_attestation;
        // Without the list, a leaked factory key makes as many "phones" as anyone likes.
        if is_address(&args.revocation_list) {
            first_list(&args.revocation_list, &copy, |text| Ok(policy.revoke_from(text)?)).await?;
        } else {
            policy.revoke_from(&std::fs::read_to_string(&args.revocation_list)?)?;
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
    if args.require_attestation && is_address(&args.revocation_list) {
        follow(issuer.clone(), args.revocation_list, copy);
    } else if args.require_attestation {
        watch(issuer.clone(), args.revocation_list.into());
    }
    let (app, key) = unomaps_relay::gateway(
        unomaps_issuer::router(issuer).merge(contact_route("/issuer/contact", args.contact.ok_or_else(|| anyhow::anyhow!("--contact is needed"))?)),
        Some(args.data.join("ohttp.secret")),
    )?;
    println!("oblivious HTTP key {}", unomaps_core::oblivious::key_fingerprint(key));
    serve(&args.listen, app, args.tls_cert.zip(args.tls_key).map(|(certificate, key)| Tls { certificate, key }), None).await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn the_last_good_list_is_used_when_no_new_one_can_be_had() {
        let folder = std::env::temp_dir().join(format!("unomaps-status-{}", std::process::id()));
        std::fs::create_dir_all(&folder).unwrap();
        let copy = folder.join("attestation-status.json");
        let app = axum::Router::new()
            .route("/good", axum::routing::get(|| async { r#"{"entries":{"ab":{}}}"# }))
            .route("/bad", axum::routing::get(|| async { "<html>" }));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let at = format!("http://{}", listener.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(listener, app).await });
        let policy = Policy::new("app".into(), vec![]);
        let take = |text: &str| Ok(policy.revoke_from(text)?);

        // Nothing to start with: refused.
        assert!(first_list(&format!("{at}/bad"), &copy, take).await.is_err());
        assert!(first_list(&format!("{at}/missing"), &copy, take).await.is_err());
        first_list(&format!("{at}/good"), &copy, take).await.unwrap();
        let saved = std::fs::read_to_string(&copy).unwrap();
        // Neither an unreadable answer nor an error takes the good copy's place.
        first_list(&format!("{at}/bad"), &copy, take).await.unwrap();
        first_list(&format!("{at}/missing"), &copy, take).await.unwrap();
        assert_eq!(std::fs::read_to_string(&copy).unwrap(), saved);
        std::fs::remove_dir_all(folder).unwrap();
    }
}

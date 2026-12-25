//! The relay between phones and gateways. Run it on a machine, and by people, that the node's operator does not
//! control, or it hides nothing from them.

use std::collections::HashMap;
use std::path::PathBuf;

use clap::Parser;
use unomaps_relay::serve::{contact_address, contact_route, Limit, Tls, serve};

#[derive(Parser)]
struct Args {
    /// Whom to write to about this server and the data it receives. Shown to users with the app's privacy policy.
    #[arg(long, env = "UNOMAPS_CONTACT", value_parser = contact_address)]
    contact: String,
    #[arg(long, default_value = "127.0.0.1:8790")]
    listen: String,
    /// `name=url` of a node or issuer; phones then use `<relay>/name`.
    #[arg(long = "target", required = true)]
    targets: Vec<String>,
    /// Requests a second one address may send for good; ten times as many at once.
    #[arg(long, default_value_t = 20)]
    per_second: u32,
    /// With `--tls-key`: serve HTTPS with this certificate chain (PEM).
    #[arg(long, requires = "tls_key")]
    tls_cert: Option<PathBuf>,
    #[arg(long, requires = "tls_cert")]
    tls_key: Option<PathBuf>,
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let args = Args::parse();
    let mut targets = HashMap::new();
    for target in &args.targets {
        let (name, url) = target.split_once('=').ok_or_else(|| anyhow::anyhow!("--target takes name=url"))?;
        targets.insert(name.to_string(), url.trim_end_matches('/').to_string());
    }
    let tls = args.tls_cert.zip(args.tls_key).map(|(certificate, key)| Tls { certificate, key });
    serve(&args.listen, unomaps_relay::relay(targets)?.merge(contact_route("/contact", args.contact)), tls, Some(Limit::new(args.per_second))).await
}

use std::path::PathBuf;

use clap::Parser;
use unomaps_node::{Config, Node, router};
use unomaps_relay::serve::{contact_address, contact_route, Tls, serve};

#[derive(Parser)]
struct Args {
    /// Whom to write to about this server and the data it receives. Shown to users with the app's privacy policy.
    #[arg(long, env = "UNOMAPS_CONTACT", value_parser = contact_address)]
    contact: String,
    #[arg(long, env = "UNOMAPS_LISTEN", default_value = "127.0.0.1:8787")]
    listen: String,
    #[arg(long, env = "UNOMAPS_DATA", default_value = "data/node")]
    data: PathBuf,
    /// Issuers to trust; may be given several times.
    #[arg(long = "issuer", env = "UNOMAPS_ISSUERS", value_delimiter = ',', default_value = "http://127.0.0.1:8788")]
    issuers: Vec<String>,
    /// Other nodes to share with, by HTTP address.
    #[arg(long = "peer")]
    peers: Vec<String>,
    /// The importer's output, read again whenever the file changes.
    #[arg(long, env = "UNOMAPS_CAMERAS")]
    cameras: Option<PathBuf>,
    /// With `--cameras` and `--valhalla`: the Overpass server asked once a day for cameras and sections as they are now,
    /// or `off`. It must know areas, which one of your own may not.
    #[arg(long, env = "UNOMAPS_CAMERAS_OVERPASS", default_value = "https://overpass-api.de/api/interpreter")]
    cameras_overpass: String,
    /// The country of those cameras, as two capital letters.
    #[arg(long, env = "UNOMAPS_COUNTRY", default_value = "PL")]
    country: String,
    /// For Poland: the open data with the inspectorate's own list of cameras, which completes and checks the others, or
    /// `off`.
    #[arg(long, env = "UNOMAPS_CAMERAS_OFFICIAL", default_value = "https://api.dane.gov.pl/1.4/datasets/4364/resources")]
    cameras_official: String,
    /// Lorry limits, from `unomaps-importer --restrictions`.
    #[arg(long, env = "UNOMAPS_RESTRICTIONS")]
    restrictions: Option<PathBuf>,
    /// Declared drone flights, read again whenever the file changes.
    #[arg(long)]
    flights: Option<PathBuf>,
    /// Ids of markers to take down, one to a line; read again whenever the file changes.
    #[arg(long)]
    hidden: Option<PathBuf>,
    /// The road authority's incidents, read every quarter of an hour: the address of the feed behind its road map
    /// (https://kpd.gddkia.gov.pl/amp/api/waypoints/situations.json), or a saved copy.
    #[arg(long, env = "UNOMAPS_INCIDENTS")]
    incidents: Option<String>,
    /// A Valhalla server: routes for phones, and refuses reports away from roads.
    #[arg(long, env = "UNOMAPS_VALHALLA")]
    valhalla: Option<String>,
    /// A Photon server, for place search on phones' behalf.
    #[arg(long, env = "UNOMAPS_PHOTON")]
    photon: Option<String>,
    /// An Overpass API endpoint, for places nearby.
    #[arg(long, env = "UNOMAPS_OVERPASS")]
    overpass: Option<String>,
    /// The Mangrove Reviews API (https://api.mangrove.reviews), for reviews of places.
    #[arg(long, env = "UNOMAPS_REVIEWS")]
    reviews: Option<String>,
    /// Wikipedia (https://{lang}.wikipedia.org), for a few words and a picture about places.
    #[arg(long, env = "UNOMAPS_WIKIPEDIA")]
    wikipedia: Option<String>,
    /// Your own API key from openchargemap.org, for what is at a charging station. Better set in the environment, where
    /// other users of the machine do not see it. Without it the node does not offer this.
    #[arg(long, env = "UNOMAPS_OPENCHARGEMAP_KEY", hide_env_values = true)]
    openchargemap_key: Option<String>,
    #[arg(long, default_value = "https://api.openchargemap.io/v3")]
    openchargemap: String,
    /// How often a service behind the node may be asked, from all phones together, as `name=questions a minute`; may be
    /// given several times. The names and usual ceilings: photon=600, overpass=60, reviews=120, wikipedia=600,
    /// charging=60, valhalla=0 (none).
    #[arg(long = "limit", env = "UNOMAPS_LIMITS", value_delimiter = ',', value_parser = limit)]
    limits: Vec<(String, u32)>,
    /// Valhalla's tile folder, for phones to download and route by where they have no connection.
    #[arg(long, env = "UNOMAPS_ROUTE_TILES")]
    route_tiles: Option<PathBuf>,
    /// The folder written by `unomaps-importer --places`, for phones to search where they have no connection.
    #[arg(long, env = "UNOMAPS_PLACES")]
    places: Option<PathBuf>,
    /// Phones that must have driven a piece of road before its traffic is shown.
    #[arg(long, default_value_t = 3)]
    min_samples: usize,
    /// Valhalla's live-traffic file (`valhalla_build_extract --with-traffic`), to route by drivers' speeds.
    #[arg(long)]
    traffic_tar: Option<PathBuf>,
    #[arg(long, default_value_t = 30)]
    sync_seconds: u64,
    /// H3 cells (resolution 2) to cover; the default is Poland.
    #[arg(long = "region")]
    regions: Vec<String>,
    /// Public key whose signed revocations of issuer keys are obeyed (`unomaps-issuer --new-revocation-key`).
    #[arg(long = "revoker")]
    revokers: Vec<String>,
    /// Fingerprints of issuer keys to refuse.
    #[arg(long)]
    distrust: Vec<String>,
    /// With `--tls-key`: serve HTTPS with this certificate chain (PEM).
    #[arg(long, requires = "tls_key")]
    tls_cert: Option<PathBuf>,
    #[arg(long, requires = "tls_cert")]
    tls_key: Option<PathBuf>,
}

fn limit(text: &str) -> Result<(String, u32), String> {
    let (name, most) = text.split_once('=').ok_or("write it as name=questions a minute")?;
    if !unomaps_node::SERVICES.contains(&name) {
        return Err(format!("the services are {}", unomaps_node::SERVICES.join(", ")));
    }
    Ok((name.to_string(), most.parse().map_err(|_| "not a number of questions")?))
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let args = Args::parse();
    let secret = args.data.join("ohttp.secret");
    let given = |url: String| Some(url).filter(|url| !url.is_empty() && url != "off");
    let node = Node::start(Config {
        issuers: args.issuers,
        revokers: args.revokers,
        peers: args.peers,
        data: Some(args.data),
        cameras: args.cameras,
        cameras_overpass: given(args.cameras_overpass),
        cameras_official: given(args.cameras_official).filter(|_| args.country == "PL"),
        country: args.country,
        restrictions: args.restrictions,
        route_tiles: args.route_tiles,
        places: args.places,
        flights: args.flights,
        hidden: args.hidden,
        incidents: args.incidents,
        valhalla: args.valhalla,
        photon: args.photon,
        overpass: args.overpass,
        reviews: args.reviews,
        wikipedia: args.wikipedia,
        limits: args.limits.into_iter().collect(),
        charging: Some(args.openchargemap),
        // An empty variable, as a compose file leaves it, is no key.
        charging_key: args.openchargemap_key.filter(|key| !key.trim().is_empty()),
        min_samples: args.min_samples,
        traffic_tar: args.traffic_tar,
        sync_seconds: args.sync_seconds,
        regions: args.regions,
        distrust: args.distrust,
    })
    .await?;
    let (app, key) = unomaps_relay::gateway(router(node).merge(contact_route("/v1/contact", args.contact)), Some(secret))?;
    println!("oblivious HTTP key {}", unomaps_core::oblivious::key_fingerprint(key));
    serve(&args.listen, app, args.tls_cert.zip(args.tls_key).map(|(certificate, key)| Tls { certificate, key }), None).await
}

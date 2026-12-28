//! The phase's "done when": two nodes stay in sync, and a report reaches a second phone in under ten seconds.

use std::sync::Arc;
use std::time::{Duration, Instant};

use unomaps_core::geo::cells_around;
use unomaps_core::message::{Kind, Report, Vote};
use unomaps_core::oblivious::Sealed;
use unomaps_core::phone::{Issuance, Signed, StampClaim, sign_probe, sign_report, sign_stamped_report, sign_vote};
use unomaps_core::geo::polyline_encode;
use unomaps_core::traffic::Probe;
use unomaps_node::{Area, Config, Node, now, router};

async fn serve(app: axum::Router) -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let address = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
    address
}

async fn wallet(issuer: &str, device: &str) -> String {
    let http = reqwest::Client::new();
    let keys: Vec<serde_json::Value> = http.get(format!("{issuer}/issuer/keys")).send().await.unwrap().json().await.unwrap();
    let issuance = Issuance::new(keys[0].to_string()).unwrap();
    let ask = serde_json::json!({
        "device": device,
        "day": keys[0]["day"],
        "request": serde_json::from_str::<serde_json::Value>(&issuance.request()).unwrap(),
    });
    let answer = http.post(format!("{issuer}/issuer/tokens")).json(&ask).send().await.unwrap();
    assert!(answer.status().is_success(), "{}", answer.status());
    let wallet = issuance.finish(answer.text().await.unwrap()).unwrap();
    // A second batch the same day is refused.
    let again = http.post(format!("{issuer}/issuer/tokens")).json(&ask).send().await.unwrap();
    assert_eq!(again.status(), 429);
    wallet
}

async fn send(node: &str, path: &str, message: String) -> u16 {
    reqwest::Client::new()
        .post(format!("{node}/v1/{path}"))
        .header("content-type", "application/json")
        .body(message)
        .send()
        .await
        .unwrap()
        .status()
        .as_u16()
}

async fn area(node: &str) -> Area {
    let cells = cells_around(52.2, 21.0).join(",");
    reqwest::get(format!("{node}/v1/cells?c={cells}")).await.unwrap().json().await.unwrap()
}

async fn wait_for(node: &str, wanted: impl Fn(&Area) -> bool) -> Duration {
    let started = Instant::now();
    loop {
        if wanted(&area(node).await) {
            return started.elapsed();
        }
        assert!(started.elapsed() < Duration::from_secs(10), "not there after ten seconds");
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn a_node_says_which_issuer_keys_it_takes() {
    let issuer = serve(unomaps_issuer::router(Arc::new(unomaps_issuer::Issuer::open(None).unwrap()))).await;
    let config = Config { issuers: vec![issuer.clone()], ..Config::default() };
    let node = serve(router(Node::start(config).await.unwrap())).await;
    let published = reqwest::get(format!("{issuer}/issuer/keys")).await.unwrap().text().await.unwrap();
    let trust: serde_json::Value = reqwest::get(format!("{node}/v1/trust")).await.unwrap().json().await.unwrap();
    let wanted = unomaps_core::directory::issuer_fingerprints(published);
    assert!(!wanted.is_empty());
    assert_eq!(trust["keys"], serde_json::json!(wanted));
}

#[tokio::test(flavor = "multi_thread")]
async fn two_nodes_stay_in_sync() {
    let issuer = serve(unomaps_issuer::router(Arc::new(unomaps_issuer::Issuer::open(None).unwrap()))).await;
    // A long catch-up period, so that what arrives quickly has arrived by gossip.
    let config = Config { issuers: vec![issuer.clone()], sync_seconds: 3600, ..Config::default() };
    let first = serve(router(Node::start(config.clone()).await.unwrap())).await;
    let second = serve(router(Node::start(Config { peers: vec![first.clone()], ..config.clone() }).await.unwrap())).await;
    tokio::time::sleep(Duration::from_secs(1)).await;

    let one = wallet(&issuer, "phone-one-0123456789").await;
    let two = wallet(&issuer, "phone-two-0123456789").await;
    let report = Report {
        kind: Kind::Police,
        lat: 52.2,
        lon: 21.0,
        bearing: Some(90.0),
        road: None,
        motorway: false,
        accuracy: 8.0,
        time: now(),
        brand: None, limit: None,
    };
    let signed = sign_report(one, report.clone()).unwrap();
    assert_eq!(send(&first, "reports", signed.message.clone()).await, 202);
    let gossip = wait_for(&second, |a| a.markers.len() == 1).await;
    println!("report reached the second node in {gossip:?}");

    // The other phone confirms on the second node, and the first node learns of it.
    let vote = Vote { report: signed.id.clone(), yes: true, time: now(), passed: false };
    let voted = sign_vote(two.clone(), vote.clone()).unwrap();
    assert_eq!(send(&second, "votes", voted.message).await, 202);
    wait_for(&first, |a| a.markers.first().is_some_and(|m| m.confirmed)).await;
    // The same phone cannot vote again, and the reporter cannot confirm their own report.
    assert_eq!(send(&second, "votes", sign_vote(two, vote.clone()).unwrap().message).await, 202);
    send(&first, "votes", sign_vote(signed.wallet.clone(), vote).unwrap().message).await;
    assert_eq!(area(&first).await.markers[0].yes, 1);
    assert_eq!(area(&second).await.markers[0].yes, 1);

    // A node that starts later catches up, and all three agree.
    let third = serve(router(Node::start(Config { peers: vec![second.clone()], ..config }).await.unwrap())).await;
    wait_for(&third, |a| a.markers.first().is_some_and(|m| m.confirmed)).await;
    assert_eq!(area(&first).await, area(&second).await);
    assert_eq!(area(&first).await, area(&third).await);
}

fn police_at(lat: f64, lon: f64, kind: Kind) -> Report {
    Report { kind, lat, lon, bearing: None, road: None, motorway: false, accuracy: 8.0, time: now(), brand: None, limit: None }
}

/// What a phone does through a relay: seal, post, open.
async fn sealed(relay: &str, key: &[u8], method: &str, path: &str, body: Vec<u8>) -> (u16, Vec<u8>) {
    let sealed =
        Sealed::new(key.to_vec(), method.into(), path.into(), "application/x-protobuf".into(), body).unwrap();
    let answer = reqwest::Client::new().post(relay).body(sealed.request()).send().await.unwrap();
    assert!(answer.status().is_success(), "{}", answer.status());
    let opened = sealed.open(answer.bytes().await.unwrap().to_vec()).unwrap();
    (opened.status, opened.body)
}

#[tokio::test(flavor = "multi_thread")]
async fn reports_and_reads_through_a_relay() {
    let issuer = serve(unomaps_issuer::router(Arc::new(unomaps_issuer::Issuer::open(None).unwrap()))).await;
    let config = Config { issuers: vec![issuer.clone()], sync_seconds: 3600, ..Config::default() };
    let (gateway, key) = unomaps_relay::gateway(router(Node::start(config).await.unwrap()), None).unwrap();
    let node = serve(gateway).await;
    let relay = serve(unomaps_relay::relay([("node".to_string(), node.clone())].into()).unwrap()).await;
    let fetched = reqwest::get(format!("{relay}/node/keys")).await.unwrap().bytes().await.unwrap();
    assert_eq!(fetched.to_vec(), key);

    let signed = sign_report(wallet(&issuer, "phone-behind-relay-01").await, police_at(52.2, 21.0, Kind::Police)).unwrap();
    let to = format!("{relay}/node");
    assert_eq!(sealed(&to, &key, "POST", "/v1/reports", signed.wire).await.0, 202);
    let cells = cells_around(52.2, 21.0).join(",");
    let (status, body) = sealed(&to, &key, "GET", &format!("/v1/cells?c={cells}"), Vec::new()).await;
    let found: Area = serde_json::from_slice(&body).unwrap();
    assert_eq!((status, found.markers.len()), (200, 1));
}

#[tokio::test(flavor = "multi_thread")]
async fn withdrawn_keys_take_their_reports_with_them() {
    let keeper = Arc::new(unomaps_issuer::Issuer::open(None).unwrap());
    let issuer = serve(unomaps_issuer::router(keeper.clone())).await;
    let config = Config { issuers: vec![issuer.clone()], sync_seconds: 1, ..Config::default() };
    let node = serve(router(Node::start(config).await.unwrap())).await;
    let signed = sign_report(wallet(&issuer, "phone-gone-bad-012345").await, police_at(52.2, 21.0, Kind::Police)).unwrap();
    assert_eq!(send(&node, "reports", signed.message).await, 202);
    wait_for(&node, |a| a.markers.len() == 1).await;
    keeper.revoke_today().unwrap();
    wait_for(&node, |a| a.markers.is_empty()).await;
    // The same phone is served again, under the new keys.
    let signed = sign_report(wallet(&issuer, "phone-gone-bad-012345").await, police_at(52.2, 21.0, Kind::Police)).unwrap();
    wait_until_taken(&node, signed.message).await;
}

/// The node learns of new keys at its next look.
async fn wait_until_taken(node: &str, message: String) {
    for _ in 0..100 {
        if send(node, "reports", message.clone()).await == 202 {
            return;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    panic!("never taken");
}

#[tokio::test(flavor = "multi_thread")]
async fn a_known_camera_is_confirmed_not_doubled_and_far_places_are_refused() {
    let issuer = serve(unomaps_issuer::router(Arc::new(unomaps_issuer::Issuer::open(None).unwrap()))).await;
    let file = std::env::temp_dir().join(format!("unomaps-cameras-{}.json", std::process::id()));
    std::fs::write(&file, r#"{"cameras":[{"id":"n1","red_light":false,"lat":52.2,"lon":21.0,"bearing":null,"limit":50}],"sections":[]}"#).unwrap();
    let config = Config { issuers: vec![issuer.clone()], cameras: Some(file.clone()), sync_seconds: 3600, ..Config::default() };
    let node = serve(router(Node::start(config).await.unwrap())).await;
    std::fs::remove_file(file).unwrap();

    let phone = wallet(&issuer, "phone-camera-0123456").await;
    let seen = sign_report(phone, police_at(52.2005, 21.0, Kind::SpeedCamera)).unwrap();
    assert_eq!(send(&node, "reports", seen.message).await, 202);
    let found = area(&node).await;
    assert_eq!((found.markers.len(), found.cameras[0].reports), (0, 1));

    let abroad = sign_report(seen.wallet, police_at(48.85, 2.35, Kind::Police)).unwrap();
    assert_eq!(send(&node, "reports", abroad.message).await, 421);
}

#[tokio::test(flavor = "multi_thread")]
async fn a_newer_camera_file_is_read_without_a_restart_and_a_broken_one_is_not() {
    let issuer = serve(unomaps_issuer::router(Arc::new(unomaps_issuer::Issuer::open(None).unwrap()))).await;
    let file = std::env::temp_dir().join(format!("unomaps-newer-cameras-{}.json", std::process::id()));
    let write = |text: &str, age: u64| {
        std::fs::write(&file, text).unwrap();
        let written = std::time::SystemTime::now() - Duration::from_secs(age);
        std::fs::File::options().write(true).open(&file).unwrap().set_modified(written).unwrap();
    };
    let list = |id: &str| format!(r#"{{"cameras":[{{"id":"{id}","red_light":true,"lat":52.2,"lon":21.0,"bearing":null,"limit":null}}],"sections":[]}}"#);
    write(&list("n1"), 300);
    let config = Config { issuers: vec![issuer], cameras: Some(file.clone()), sync_seconds: 1, ..Config::default() };
    let node = serve(router(Node::start(config).await.unwrap())).await;
    assert_eq!(area(&node).await.cameras[0].id, "n1");
    write(&list("n2"), 200);
    wait_for(&node, |a| a.cameras.len() == 1 && a.cameras[0].id == "n2").await;
    write("{\"cameras\":[", 100);
    tokio::time::sleep(Duration::from_secs(3)).await;
    assert_eq!(area(&node).await.cameras[0].id, "n2");
    std::fs::remove_file(file).unwrap();
}

#[tokio::test(flavor = "multi_thread")]
async fn day_old_cameras_are_asked_for_anew_and_kept_over_a_restart() {
    let issuer = serve(unomaps_issuer::router(Arc::new(unomaps_issuer::Issuer::open(None).unwrap()))).await;
    let data = std::env::temp_dir().join(format!("unomaps-daily-cameras-{}", std::process::id()));
    std::fs::create_dir_all(&data).unwrap();
    let imported = data.join("imported.json");
    let list = |id: &str| format!(r#"{{"cameras":[{{"id":"{id}","red_light":false,"lat":52.2,"lon":21.0,"bearing":null,"limit":50}}],"sections":[]}}"#);
    let write = |id: &str, days: u64| {
        std::fs::write(&imported, list(id)).unwrap();
        let written = std::time::SystemTime::now() - Duration::from_secs(days * 86_400);
        std::fs::File::options().write(true).open(&imported).unwrap().set_modified(written).unwrap();
    };
    let asked = Arc::new(std::sync::atomic::AtomicUsize::new(0));
    let count = asked.clone();
    let overpass = serve(axum::Router::new().route("/", axum::routing::post(move |question: String| {
        count.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
        async move {
            assert!(question.contains("PL"));
            let camera = |id: i64| serde_json::json!({ "type": "node", "id": id, "lat": 52.2, "lon": 21.0, "tags": { "highway": "speed_camera" } });
            axum::Json(serde_json::json!({ "elements": [camera(1), camera(2)] }))
        }
    }))).await;
    let config = Config {
        issuers: vec![issuer], cameras: Some(imported.clone()), data: Some(data.clone()), sync_seconds: 1,
        valhalla: Some("http://127.0.0.1:9".into()), cameras_overpass: Some(overpass), country: "PL".into(), ..Config::default()
    };
    let asked = || asked.load(std::sync::atomic::Ordering::SeqCst);

    // A list of today is not asked about.
    write("n1", 0);
    let node = serve(router(Node::start(Config { data: Some(data.join("fresh")), ..config.clone() }).await.unwrap())).await;
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert_eq!((area(&node).await.cameras.len(), asked()), (1, 0));

    write("n1", 2);
    let node = serve(router(Node::start(config.clone()).await.unwrap())).await;
    wait_for(&node, |a| a.cameras.len() == 2).await;
    assert_eq!(std::fs::read_to_string(&imported).unwrap(), list("n1"));
    // The next node to start there has it at once and asks nobody. It cannot open the store the first one holds.
    let again = data.join("again");
    std::fs::create_dir_all(&again).unwrap();
    std::fs::copy(data.join("cameras.json"), again.join("cameras.json")).unwrap();
    let node = serve(router(Node::start(Config { data: Some(again), ..config }).await.unwrap())).await;
    assert_eq!(area(&node).await.cameras.len(), 2);
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert_eq!(asked(), 1);
    // Another country's map wins over the list kept of the one before.
    write("n9", 1);
    wait_for(&node, |a| a.cameras.len() == 1 && a.cameras[0].id == "n9").await;
    let _ = std::fs::remove_dir_all(data);
}

#[tokio::test(flavor = "multi_thread")]
async fn fifty_noisy_reports_split_between_two_nodes_are_the_same_single_marker() {
    let issuer = serve(unomaps_issuer::router(Arc::new(unomaps_issuer::Issuer::open(None).unwrap()))).await;
    let config = Config { issuers: vec![issuer.clone()], sync_seconds: 1, ..Config::default() };
    let first = serve(router(Node::start(config.clone()).await.unwrap())).await;
    let second = serve(router(Node::start(Config { peers: vec![first.clone()], ..config }).await.unwrap())).await;
    tokio::time::sleep(Duration::from_secs(1)).await;
    for phone in 0..5 {
        let mut held = wallet(&issuer, &format!("phone-{phone}-0123456789abc")).await;
        for i in 0..10 {
            // Up to about 150 m apart, from both carriageways, each node getting half.
            let mut report = police_at(52.2 + f64::from((i * 37 + phone * 11) % 100) * 0.000_01, 21.0, Kind::Police);
            report.bearing = Some(if i % 2 == 0 { 90.0 } else { 270.0 });
            let signed = sign_report(held, report).unwrap();
            held = signed.wallet;
            let node = if i % 2 == 0 { &first } else { &second };
            assert_eq!(send(node, "reports", signed.message).await, 202);
        }
    }
    // The second node's reports reach the first by gossip; the second, which knows the first, also fetches.
    wait_for(&first, |a| a.markers.first().is_some_and(|m| m.reports == 50)).await;
    wait_for(&second, |a| a.markers.first().is_some_and(|m| m.reports == 50)).await;
    assert_eq!(area(&first).await.markers.len(), 1);
    assert_eq!(area(&first).await, area(&second).await);
}

#[tokio::test(flavor = "multi_thread")]
async fn a_node_keeps_its_identity_over_a_restart() {
    let data = std::env::temp_dir().join(format!("unomaps-identity-{}", std::process::id()));
    let id = async |run: u32| {
        // The database is locked while the first run lives, so the second gets a copy of the key.
        let folder = data.join(run.to_string());
        std::fs::create_dir_all(&folder).unwrap();
        if run == 1 {
            std::fs::copy(data.join("0").join("iroh.secret"), folder.join("iroh.secret")).unwrap();
        }
        let node = Node::start(Config { data: Some(folder), sync_seconds: 3600, ..Config::default() }).await.unwrap();
        let address = serve(router(node)).await;
        let answer: serde_json::Value = reqwest::get(format!("{address}/v1/id")).await.unwrap().json().await.unwrap();
        answer["id"].clone()
    };
    assert_eq!(id(0).await, id(1).await);
    let _ = std::fs::remove_dir_all(data);
}

/// A router that says every trace is on way 7, usually driven at 50.
async fn router_stub() -> String {
    serve(axum::Router::new().route(
        "/trace_attributes",
        axum::routing::post(|| async {
            axum::Json(serde_json::json!({
                "matched_points": [{ "distance_from_trace_point": 2.0 }],
                "shape": polyline_encode(&[(52.2, 21.0001), (52.201, 21.0001)]),
                "edges": [{ "way_id": 7, "speed": 50, "id": 33, "length": 0.2,
                    "begin_shape_index": 0, "end_shape_index": 1 }],
            }))
        }),
    ))
    .await
}

#[tokio::test(flavor = "multi_thread")]
async fn traffic_shows_when_three_phones_agree_and_reaches_the_other_node() {
    let issuer = serve(unomaps_issuer::router(Arc::new(unomaps_issuer::Issuer::open(None).unwrap()))).await;
    let config = Config {
        issuers: vec![issuer.clone()],
        valhalla: Some(router_stub().await),
        sync_seconds: 1,
        ..Config::default()
    };
    let first = serve(router(Node::start(config.clone()).await.unwrap())).await;
    let second = serve(router(Node::start(Config { peers: vec![first.clone()], ..config }).await.unwrap())).await;
    let line = polyline_encode(&[(52.2, 21.0), (52.201, 21.0)]);
    let probe = |way, speed| Probe { way, line: line.clone(), speed, time: now() / 60 * 60 };
    let traffic = async |node: &str| -> Vec<unomaps_node::traffic::Stretch> {
        let cells = cells_around(52.2, 21.0).join(",");
        reqwest::get(format!("{node}/v1/traffic?c={cells}")).await.unwrap().json().await.unwrap()
    };
    let mut held = Vec::new();
    for phone in 0..3 {
        let phone = wallet(&issuer, &format!("phone-{phone}-traffic-0123456")).await;
        let signed = sign_probe(phone, probe(7, 20)).unwrap();
        assert_eq!(send(&first, "probes", signed.message).await, 202);
        held.push(signed.wallet);
        assert_eq!(traffic(&first).await.len(), usize::from(held.len() == 3));
    }
    // The same phone saying it again, faster, adds nothing; a road the router does not put it on is refused.
    let again = sign_probe(held[0].clone(), probe(7, 90)).unwrap();
    send(&first, "probes", again.message).await;
    let wrong = sign_probe(held[1].clone(), probe(8, 20)).unwrap();
    assert_eq!(send(&first, "probes", wrong.message).await, 422);
    let seen = traffic(&first).await;
    assert_eq!((seen[0].speed, seen[0].free, seen[0].level), (20, 50, 1));
    // Drawn along the road as the router has it, not where the phones said they were.
    assert_eq!(seen[0].line, vec![[52.2, 21.0001], [52.201, 21.0001]]);
    for _ in 0..100 {
        if !traffic(&second).await.is_empty() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    assert_eq!(traffic(&second).await, seen);
    // Samples are not reports: nothing is put on the map.
    assert!(area(&first).await.markers.is_empty());
}

#[tokio::test(flavor = "multi_thread")]
async fn a_node_passes_questions_on_only_to_what_it_has() {
    let photon = serve(axum::Router::new().route(
        "/api",
        axum::routing::get(|axum::extract::RawQuery(q): axum::extract::RawQuery| async move { q.unwrap_or_default() }),
    ))
    .await;
    let config = Config { photon: Some(photon), sync_seconds: 3600, ..Config::default() };
    let node = serve(router(Node::start(config).await.unwrap())).await;
    let found = reqwest::get(format!("{node}/v1/search?q=abc&limit=1")).await.unwrap();
    assert_eq!(found.text().await.unwrap(), "q=abc&limit=1");
    assert_eq!(send(&node, "route", "{}".into()).await, 501);
    assert_eq!(send(&node, "nearby", "data=x".into()).await, 501);
}

#[tokio::test(flavor = "multi_thread")]
async fn a_confirmed_report_earns_a_stamp_that_is_believed_once() {
    let authority = Arc::new(unomaps_issuer::Issuer::open(None).unwrap());
    let issuer = serve(unomaps_issuer::router(authority.clone())).await;
    let config = Config { issuers: vec![issuer.clone()], sync_seconds: 3600, ..Config::default() };
    let node = serve(router(Node::start(config).await.unwrap())).await;
    authority.trust(vec![node.clone()]);
    let http = reqwest::Client::new();
    let stamp_keys = http.get(format!("{issuer}/issuer/stamp-keys")).send().await.unwrap().text().await.unwrap();
    let claim = async |signed: &Signed| {
        let asking = StampClaim::new(stamp_keys.clone(), signed.id.clone(), signed.key.clone()).unwrap();
        let answer = http.post(format!("{issuer}/issuer/stamp")).header("content-type", "application/json");
        let answer = answer.body(asking.request()).send().await.unwrap();
        let status = answer.status().as_u16();
        if status != 200 {
            return (status, Vec::new());
        }
        (status, asking.finish(answer.text().await.unwrap()).unwrap())
    };

    let author = wallet(&issuer, "phone-author-0123456789").await;
    let first = sign_report(author, police_at(52.2, 21.0, Kind::Police)).unwrap();
    assert_eq!(send(&node, "reports", first.message.clone()).await, 202);
    assert!(!area(&node).await.markers[0].confirmed);
    assert_eq!(claim(&first).await.0, 409, "nobody has confirmed it");

    let other = wallet(&issuer, "phone-other-0123456789").await;
    let yes = sign_vote(other, Vote { report: first.id.clone(), yes: true, time: now(), passed: false }).unwrap();
    assert_eq!(send(&node, "votes", yes.message).await, 202);
    let thanked = http.get(format!("{node}/v1/thanks/{}", first.id)).send().await.unwrap();
    assert_eq!(thanked.text().await.unwrap(), r#"{"likes":1,"live":true}"#);
    let thief = sign_report(yes.wallet, police_at(52.3, 21.0, Kind::Police)).unwrap();
    let stolen = Signed { id: first.id.clone(), ..thief };
    assert_eq!(claim(&stolen).await.0, 403, "only its writer is paid");
    let (status, stamps) = claim(&first).await;
    assert_eq!((status, stamps.len()), (200, 1));
    assert_eq!(claim(&first).await.0, 410, "and once");

    let second = sign_stamped_report(first.wallet, police_at(52.25, 21.05, Kind::Police), stamps[0].clone()).unwrap();
    assert_eq!(send(&node, "reports", second.message.clone()).await, 202);
    let believed = |a: &Area| a.markers.iter().filter(|m| m.confirmed).count();
    assert_eq!(believed(&area(&node).await), 2);
    // The same stamp again, and a stamp lifted onto another phone's report, add nothing.
    let third = sign_stamped_report(second.wallet, police_at(52.15, 20.95, Kind::Police), stamps[0].clone()).unwrap();
    assert_eq!(send(&node, "reports", third.message.clone()).await, 202);
    let mut lifted: serde_json::Value = serde_json::from_str(&thief_report(&issuer).await).unwrap();
    lifted["stamp"] = serde_json::from_str::<serde_json::Value>(&second.message).unwrap()["stamp"].clone();
    assert_eq!(send(&node, "reports", lifted.to_string()).await, 202);
    let found = area(&node).await;
    assert_eq!((found.markers.len(), believed(&found)), (4, 2));
}

async fn thief_report(issuer: &str) -> String {
    let phone = wallet(issuer, "phone-lifter-0123456789").await;
    sign_report(phone, police_at(52.1, 20.9, Kind::Police)).unwrap().message
}

#[tokio::test(flavor = "multi_thread")]
async fn a_signed_revocation_takes_the_keys_from_every_node() {
    let issuer = serve(unomaps_issuer::router(Arc::new(unomaps_issuer::Issuer::open(None).unwrap()))).await;
    let (secret, public) = unomaps_core::revocation::new_key();
    let config = Config {
        issuers: vec![issuer.clone()],
        revokers: vec![public],
        sync_seconds: 1,
        ..Config::default()
    };
    let first = serve(router(Node::start(config.clone()).await.unwrap())).await;
    let second = serve(router(Node::start(Config { peers: vec![first.clone()], ..config }).await.unwrap())).await;

    let phone = wallet(&issuer, "phone-one-0123456789").await;
    assert_eq!(send(&first, "reports", sign_report(phone, police_at(52.2, 21.0, Kind::Police)).unwrap().message).await, 202);
    wait_for(&second, |a| a.markers.len() == 1).await;

    let keys: Vec<unomaps_core::crypto::IssuerKeys> =
        reqwest::get(format!("{issuer}/issuer/keys")).await.unwrap().json().await.unwrap();
    let post = |body: unomaps_core::revocation::Revocation| {
        let first = first.clone();
        async move {
            reqwest::Client::new().post(format!("{first}/v1/revocations")).json(&body).send().await.unwrap().status().as_u16()
        }
    };
    // Signed by a key the node was not told of: nothing happens.
    let (stranger, _) = unomaps_core::revocation::new_key();
    for key in &keys {
        let fingerprint = key.fingerprint();
        assert_eq!(post(unomaps_core::revocation::revoke(&stranger, &fingerprint).unwrap()).await, 403);
    }
    assert_eq!(area(&first).await.markers.len(), 1);
    // Signed by the right one: what was sent under those keys goes, here and at the peer.
    for key in &keys {
        assert_eq!(post(unomaps_core::revocation::revoke(&secret, &key.fingerprint()).unwrap()).await, 202);
    }
    assert_eq!(area(&first).await.markers.len(), 0);
    wait_for(&second, |a| a.markers.is_empty()).await;
}

#[tokio::test(flavor = "multi_thread")]
async fn reviews_are_asked_for_by_a_small_area_and_only_signed_tokens_are_published() {
    let mangrove = serve(
        axum::Router::new()
            .route(
                "/reviews",
                axum::routing::get(|axum::extract::RawQuery(q): axum::extract::RawQuery| async move { q.unwrap_or_default() }),
            )
            .route("/submit", axum::routing::post(|body: String| async move { body })),
    )
    .await;
    let config = Config { reviews: Some(mangrove), sync_seconds: 3600, ..Config::default() };
    let node = serve(router(Node::start(config).await.unwrap())).await;
    let asked = reqwest::get(format!("{node}/v1/reviews?bbox=21,52,21.01,52.01")).await.unwrap();
    assert_eq!(asked.text().await.unwrap(), "bbox=21,52,21.01,52.01&latest_edits_only=true&limit=1000");
    for refused in ["bbox=0,0,10,10", "bbox=21,52,21.01", "q=name", "bbox=21,52,21.01,52.01&q=name"] {
        let answer = reqwest::get(format!("{node}/v1/reviews?{refused}")).await.unwrap();
        assert_eq!(answer.status().as_u16(), 400, "{refused}");
    }
    assert_eq!(send(&node, "reviews", "eyJh.eyJz.c2ln".into()).await, 200);
    assert_eq!(send(&node, "reviews", "not a token".into()).await, 400);

    let without = serve(router(Node::start(Config { sync_seconds: 3600, ..Config::default() }).await.unwrap())).await;
    assert_eq!(send(&without, "reviews", "a.b.c".into()).await, 501);
}

#[tokio::test(flavor = "multi_thread")]
async fn details_of_places_are_read_out_of_the_lists_around_points() {
    let folder = std::env::temp_dir().join(format!("unomaps-listed-{}", std::process::id()));
    std::fs::create_dir_all(&folder).unwrap();
    let file = std::fs::File::create(folder.join("284_402.tsv.gz")).unwrap();
    let mut list = flate2::write::GzEncoder::new(file, flate2::Compression::default());
    let line = |name: &str, lat: &str, hours: &str| format!("{name}\tamenity=cafe\t\t\t\t{lat}\t21.0\t{hours}\t\t\t\t\n");
    for text in [line("Open", "52.001", "24/7"), line("Silent", "52.001", ""), line("Far", "52.3", "24/7")] {
        std::io::Write::write_all(&mut list, text.as_bytes()).unwrap();
    }
    list.finish().unwrap();
    let config = Config { places: Some(folder.clone()), sync_seconds: 3600, ..Config::default() };
    let node = serve(router(Node::start(config).await.unwrap())).await;
    let found = reqwest::get(format!("{node}/v1/listed?at=52.001,21.000;52.100,21.000")).await.unwrap();
    assert_eq!(found.text().await.unwrap(), line("Open", "52.001", "24/7"));
    let wide = reqwest::get(format!("{node}/v1/listed?at=52.0,21.0;54.0,18.0")).await.unwrap();
    assert_eq!(wide.status().as_u16(), 400);
    std::fs::remove_dir_all(folder).unwrap();
}

#[tokio::test(flavor = "multi_thread")]
async fn wikipedia_is_asked_in_the_readers_language_and_only_for_pages_and_its_own_pictures() {
    use axum::extract::OriginalUri;
    use axum::http::Uri;
    let wiki = serve(axum::Router::new().fallback(|OriginalUri(uri): OriginalUri| async move {
        let asked: Uri = uri;
        if asked.path() == "/pl/w/api.php" {
            r#"{"query":{"pages":[{"langlinks":[{"title":"Royal Castle"}]}]}}"#.to_string()
        } else {
            asked.path().to_string()
        }
    }))
    .await;
    let config = Config { wikipedia: Some(format!("{wiki}/{{lang}}")), sync_seconds: 3600, ..Config::default() };
    let node = serve(router(Node::start(config).await.unwrap())).await;
    let get = |query: &str| reqwest::get(format!("{node}/v1/wiki{query}"));
    let english = get("?lang=en&page=pl:Zamek%20Kr%C3%B3lewski").await.unwrap();
    assert_eq!(english.text().await.unwrap(), "/en/api/rest_v1/page/summary/Royal_Castle");
    let polish = get("?lang=pl&page=pl:AC%2FDC").await.unwrap();
    assert_eq!(polish.text().await.unwrap(), "/pl/api/rest_v1/page/summary/AC%2FDC");
    assert_eq!(get("?page=evil.example%2F:x").await.unwrap().status().as_u16(), 400);
    let elsewhere = get("/picture?url=https%3A%2F%2Fevil.example%2Fa.jpg").await.unwrap();
    assert_eq!(elsewhere.status().as_u16(), 400);
    let outside = get("/picture?url=https%3A%2F%2Fupload.wikimedia.org%2Fwikipedia%2F..%2Fa.jpg").await.unwrap();
    assert_eq!(outside.status().as_u16(), 400);
}

#[tokio::test(flavor = "multi_thread")]
async fn a_photo_comes_with_its_author_and_licence_or_not_at_all() {
    use axum::http::Uri;
    let wiki = serve(axum::Router::new().fallback(|uri: Uri| async move {
        let query = uri.query().unwrap().to_string();
        if uri.path() == "/www.wikidata.org/w/api.php" {
            let claim = |rank: &str, file: &str| serde_json::json!({ "rank": rank, "mainsnak": { "datavalue": { "value": file } } });
            let has = query.contains("entity=Q42&property=P18");
            let all = if has { vec![claim("normal", "Old.jpg"), claim("preferred", "Castle & moat.jpg")] } else { vec![] };
            return serde_json::json!({ "claims": { "P18": all } }).to_string();
        }
        assert_eq!(uri.path(), "/commons.wikimedia.org/w/api.php");
        let title = query.rsplit_once("titles=").unwrap().1.to_string();
        let mut about = serde_json::json!({ "Artist": { "value": "<a href=\"//x\">Ann &amp;  Bob</a>" } });
        if !title.contains("Unlicensed") {
            about["LicenseShortName"] = serde_json::json!({ "value": "CC BY-SA 4.0" });
        }
        let info = serde_json::json!({ "thumburl": "https://upload.wikimedia.org/wikipedia/a.jpg", "descriptionurl": title, "extmetadata": about });
        serde_json::json!({ "query": { "pages": [{ "imageinfo": [info] }] } }).to_string()
    }))
    .await;
    let config = Config { wikipedia: Some(format!("{wiki}/{{lang}}")), sync_seconds: 3600, ..Config::default() };
    let node = serve(router(Node::start(config).await.unwrap())).await;
    let get = |of: &str| reqwest::get(format!("{node}/v1/photo?of={of}"));
    let photo: serde_json::Value = get("Q42").await.unwrap().json().await.unwrap();
    assert_eq!(photo["page"], "File%3ACastle+%26+moat.jpg");
    assert_eq!(photo["author"], "Ann & Bob");
    assert_eq!(photo["licence"], "CC BY-SA 4.0");
    assert_eq!(photo["url"], "https://upload.wikimedia.org/wikipedia/a.jpg");
    let named: serde_json::Value = get("File:Gate.jpg").await.unwrap().json().await.unwrap();
    assert_eq!(named["page"], "File%3AGate.jpg");
    for (of, status) in [("Q7", 404), ("File:Unlicensed.jpg", 404), ("File:a%7CFile:b", 400), ("Q1x", 400), ("Category:Castles", 400), ("File:", 400)] {
        assert_eq!(get(of).await.unwrap().status().as_u16(), status, "{of}");
    }
}

#[tokio::test(flavor = "multi_thread")]
async fn charging_stations_are_asked_with_the_operators_key_and_only_offered_by_a_node_that_has_one() {
    use axum::http::{HeaderMap, Uri};
    use std::sync::atomic::{AtomicUsize, Ordering};
    let times = std::sync::Arc::new(AtomicUsize::new(0));
    let count = times.clone();
    let stations = serve(axum::Router::new().fallback(move |uri: Uri, headers: HeaderMap| {
        count.fetch_add(1, Ordering::SeqCst);
        let asked = format!("{} {}", uri, headers["x-api-key"].to_str().unwrap());
        async move { serde_json::json!([{ "ID": 1, "UsageCost": asked, "Unshown": "x" }]).to_string() }
    }))
    .await;
    let config = |key: Option<&str>| Config {
        charging: Some(stations.clone()),
        charging_key: key.map(String::from),
        sync_seconds: 3600,
        ..Config::default()
    };

    let node = serve(router(Node::start(config(Some("secret"))).await.unwrap())).await;
    let asked = reqwest::get(format!("{node}/v1/charging?at=52.229712,21.012204")).await.unwrap().text().await.unwrap();
    assert!(asked.contains("/poi?latitude=52.2297&longitude=21.0122&distance=0.15&distanceunit=km"), "{asked}");
    assert!(asked.contains(" secret\""), "{asked}");
    assert!(!asked.contains("Unshown"), "{asked}");
    let again = reqwest::get(format!("{node}/v1/charging?at=52.22971,21.01221")).await.unwrap().text().await.unwrap();
    assert_eq!(again, asked);
    assert_eq!(times.load(Ordering::SeqCst), 1);
    let area = reqwest::get(format!("{node}/v1/charging?near=52.229712,21.012204")).await.unwrap().text().await.unwrap();
    assert!(area.contains("/poi?latitude=52.23&longitude=21.01&distance=10&distanceunit=km&maxresults=500"), "{area}");
    for bad in ["", "?at=here", "?at=91,21", "?at=52,21,7", "?near=1", "?at=52,21&near=52,21"] {
        let answer = reqwest::get(format!("{node}/v1/charging{bad}")).await.unwrap();
        assert_eq!(answer.status().as_u16(), 400, "{bad}");
    }

    let without = serve(router(Node::start(config(None)).await.unwrap())).await;
    let answer = reqwest::get(format!("{without}/v1/charging?at=52.2297,21.0122")).await.unwrap();
    assert_eq!(answer.status().as_u16(), 501);
    assert_eq!(times.load(Ordering::SeqCst), 2);
}

//! A phone on the command line, to try a node with: it reports, confirms, and waits for markers to show up.
//!
//! phone report <node> <issuer> <kind> <lat> <lon> [bearing]
//! phone confirm <node> <issuer> <marker id>
//! phone wait <node> <kind> <lat> <lon>
//! phone drive <node> <issuer> <valhalla> <kmh> <lat> <lon> <lat> <lon>

use std::time::{Duration, Instant};

use unomaps_core::geo::{cells_around, metres, polyline_decode};
use unomaps_core::message::{Kind, Report, Vote};
use unomaps_core::phone::{Issuance, sign_probe, sign_report, sign_vote};
use unomaps_core::traffic::{Probe, Probes, Through};
use unomaps_node::{Area, now};

async fn wallet(issuer: &str) -> anyhow::Result<String> {
    let http = reqwest::Client::new();
    let keys: Vec<serde_json::Value> = http.get(format!("{issuer}/issuer/keys")).send().await?.json().await?;
    let issuance = Issuance::new(keys[0].to_string())?;
    let ask = serde_json::json!({
        "device": format!("command-line-{}", std::process::id() as u64 * 1_000_003 + now()),
        "day": keys[0]["day"],
        "request": serde_json::from_str::<serde_json::Value>(&issuance.request())?,
    });
    let answer = http.post(format!("{issuer}/issuer/tokens")).json(&ask).send().await?.error_for_status()?;
    Ok(issuance.finish(answer.text().await?)?)
}

async fn send(node: &str, path: &str, message: String) -> anyhow::Result<()> {
    let response = reqwest::Client::new()
        .post(format!("{node}/v1/{path}"))
        .header("content-type", "application/json")
        .body(message)
        .send()
        .await?;
    println!("{path}: {}", response.status());
    Ok(())
}

/// The speed samples of a drive along the router's way from one place to another, as the app would take them.
async fn drive(valhalla: &str, kmh: f64, from: (f64, f64), to: (f64, f64)) -> anyhow::Result<Vec<Probe>> {
    let http = reqwest::Client::new();
    let ask = async |path: &str, body: serde_json::Value| -> anyhow::Result<serde_json::Value> {
        Ok(http.post(format!("{valhalla}/{path}")).json(&body).send().await?.error_for_status()?.json().await?)
    };
    let places = serde_json::json!([{ "lat": from.0, "lon": from.1 }, { "lat": to.0, "lon": to.1 }]);
    let route = ask("route", serde_json::json!({ "locations": places, "costing": "auto" })).await?;
    let shape = route["trip"]["legs"][0]["shape"].as_str().unwrap_or_default();
    let trace = serde_json::json!({
        "encoded_polyline": shape,
        "costing": "auto",
        "shape_match": "map_snap",
        "filters": { "action": "include", "attributes": ["edge.way_id", "edge.end_shape_index", "shape"] },
    });
    let trace = ask("trace_attributes", trace).await?;
    let points = polyline_decode(trace["shape"].as_str().unwrap_or(shape));
    let edges = trace["edges"].as_array().cloned().unwrap_or_default();

    // One fix a second, on a clock that ends about now.
    let length: f64 = points.windows(2).map(|p| metres(p[0].0, p[0].1, p[1].0, p[1].1)).sum();
    let mut time = now() * 1_000 - (length / (kmh / 3.6) * 1_000.0) as u64;
    let (probes, mut samples, step) = (Probes::new(), Vec::new(), kmh / 3.6);
    let mut past = 0.0;
    for (i, pair) in points.windows(2).enumerate() {
        let way = edges.iter().find(|e| e["end_shape_index"].as_u64().is_some_and(|end| (i as u64) < end));
        let way = way.and_then(|e| e["way_id"].as_u64());
        let (a, b) = (pair[0], pair[1]);
        let span = metres(a.0, a.1, b.0, b.1);
        while past < span {
            let t = past / span;
            probes.add(a.0 + (b.0 - a.0) * t, a.1 + (b.1 - a.1) * t, way, time, Through::Local);
            samples.extend(probes.ready(time));
            time += 1_000;
            past += step;
        }
        past -= span;
    }
    samples.extend(probes.ready(time + 200_000));
    Ok(samples)
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let args: Vec<&str> = args.iter().map(String::as_str).collect();
    let kind = |name: &str| serde_json::from_value::<Kind>(name.into());
    match args.as_slice() {
        ["report", node, issuer, what, lat, lon, rest @ ..] => {
            let report = Report {
                kind: kind(what)?,
                lat: lat.parse()?,
                lon: lon.parse()?,
                bearing: rest.first().map(|b| b.parse()).transpose()?,
                road: None,
                motorway: false,
                accuracy: 8.0,
                time: now(),
                brand: None, limit: None,
            };
            let signed = sign_report(wallet(issuer).await?, report)?;
            println!("id {}", signed.id);
            send(node, "reports", signed.message).await?;
        }
        ["confirm", node, issuer, id] => {
            let vote = Vote { report: id.to_string(), yes: true, time: now(), passed: false };
            send(node, "votes", sign_vote(wallet(issuer).await?, vote)?.message).await?;
        }
        ["wait", node, what, lat, lon] => {
            let (lat, lon): (f64, f64) = (lat.parse()?, lon.parse()?);
            let (cells, what) = (cells_around(lat, lon).join(","), kind(what)?);
            let started = Instant::now();
            loop {
                let area: Area = reqwest::get(format!("{node}/v1/cells?c={cells}")).await?.json().await?;
                if let Some(marker) = area.markers.iter().find(|m| m.kind == what) {
                    println!("seen after {:?}: {marker:?}", started.elapsed());
                    break;
                }
                anyhow::ensure!(started.elapsed() < Duration::from_secs(120), "never seen");
                tokio::time::sleep(Duration::from_millis(100)).await;
            }
        }
        ["drive", node, issuer, valhalla, kmh, a, b, c, d] => {
            let samples = drive(valhalla, kmh.parse()?, (a.parse()?, b.parse()?), (c.parse()?, d.parse()?)).await?;
            println!("{} samples", samples.len());
            let mut held = wallet(issuer).await?;
            for sample in samples {
                let signed = sign_probe(held, sample)?;
                held = signed.wallet;
                send(node, "probes", signed.message).await?;
            }
        }
        _ => anyhow::bail!("report | confirm | wait | drive"),
    }
    Ok(())
}

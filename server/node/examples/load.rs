//! A load test: many phones at once reading a node as the app does while driving, with some of them reporting.
//!
//! cargo run --release -p unomaps-node --example load -- <node> <issuer> [phones] [seconds] [reports]
//!
//! For a test node only: the reports it makes are false.

use std::time::{Duration, Instant};

use unomaps_core::geo::cells_around;
use unomaps_core::message::{Kind, Report};
use unomaps_core::phone::{Issuance, sign_report};
use unomaps_node::now;

/// A fresh device's tokens: ten reports.
async fn wallet(http: &reqwest::Client, issuer: &str, device: String) -> anyhow::Result<String> {
    let keys: Vec<serde_json::Value> = http.get(format!("{issuer}/issuer/keys")).send().await?.json().await?;
    let issuance = Issuance::new(keys[0].to_string())?;
    let ask = serde_json::json!({
        "device": device,
        "day": keys[0]["day"],
        "request": serde_json::from_str::<serde_json::Value>(&issuance.request())?,
    });
    let answer = http.post(format!("{issuer}/issuer/tokens")).json(&ask).send().await?.error_for_status()?;
    Ok(issuance.finish(answer.text().await?)?)
}

fn percentile(sorted: &[Duration], p: usize) -> Duration {
    sorted.get((sorted.len().saturating_sub(1)) * p / 100).copied().unwrap_or_default()
}

fn show(what: &str, mut times: Vec<Duration>, failed: usize, over: Duration) {
    times.sort_unstable();
    println!(
        "{what}: {} answered, {failed} failed, {:.0}/s, p50 {:?}, p95 {:?}, p99 {:?}",
        times.len(),
        times.len() as f64 / over.as_secs_f64(),
        percentile(&times, 50),
        percentile(&times, 95),
        percentile(&times, 99),
    );
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let (node, issuer) = (args.first().expect("node").clone(), args.get(1).expect("issuer").clone());
    let number = |i: usize, or: usize| args.get(i).and_then(|a| a.parse().ok()).unwrap_or(or);
    let (phones, seconds, reports) = (number(2, 200), number(3, 30), number(4, 100));
    let http = reqwest::Client::new();

    // Signed beforehand, so that only the node's work is timed.
    let mut signed = Vec::new();
    let mut held = String::new();
    for i in 0..reports {
        if i % 10 == 0 {
            held = wallet(&http, &issuer, format!("load-{}-{}-{i}", std::process::id(), now())).await?;
        }
        let report = Report {
            kind: Kind::Pothole,
            lat: 52.10 + (i % 97) as f64 * 0.003,
            lon: 20.80 + (i / 97) as f64 * 0.004,
            bearing: None,
            road: None,
            motorway: false,
            accuracy: 8.0,
            time: now(),
            brand: None, limit: None,
        };
        let one = sign_report(held, report)?;
        held = one.wallet;
        signed.push(one.message);
    }

    let started = Instant::now();
    let end = started + Duration::from_secs(seconds as u64);
    let writer = {
        let (http, node) = (http.clone(), node.clone());
        let gap = Duration::from_secs(seconds as u64) / reports.max(1) as u32;
        tokio::spawn(async move {
            let (mut times, mut failed) = (Vec::new(), 0);
            let mut why = std::collections::BTreeMap::new();
            for message in signed {
                let from = Instant::now();
                let sent = http.post(format!("{node}/v1/reports")).header("content-type", "application/json").body(message);
                match sent.send().await {
                    Ok(r) if r.status().is_success() => times.push(from.elapsed()),
                    Ok(r) => {
                        failed += 1;
                        *why.entry(r.status().as_u16()).or_insert(0) += 1;
                    }
                    Err(_) => failed += 1,
                }
                tokio::time::sleep(gap).await;
            }
            // 422 is a report away from any road, which these made-up places often are.
            println!("refused by status: {why:?}");
            (times, failed)
        })
    };
    let readers: Vec<_> = (0..phones)
        .map(|i| {
            let (http, node) = (http.clone(), node.clone());
            let (lat, lon) = (52.15 + (i % 20) as f64 * 0.01, 20.90 + (i % 13) as f64 * 0.02);
            let cells = cells_around(lat, lon).join(",");
            tokio::spawn(async move {
                let (mut times, mut failed) = (Vec::new(), 0);
                // Each phone asks every four seconds, as the app does; they do not start together.
                tokio::time::sleep(Duration::from_millis(i as u64 * 4_000 / phones as u64)).await;
                while Instant::now() < end {
                    let from = Instant::now();
                    let answer = http.get(format!("{node}/v1/cells?c={cells}")).send().await.and_then(|r| r.error_for_status());
                    let body = match answer {
                        Ok(r) => r.bytes().await.ok(),
                        Err(_) => None,
                    };
                    match body {
                        Some(_) => times.push(from.elapsed()),
                        None => failed += 1,
                    }
                    tokio::time::sleep(Duration::from_secs(4).saturating_sub(from.elapsed())).await;
                }
                (times, failed)
            })
        })
        .collect();

    let (mut times, mut failed) = (Vec::new(), 0);
    for reader in readers {
        let (t, f) = reader.await?;
        times.extend(t);
        failed += f;
    }
    let took = started.elapsed();
    let (written, refused) = writer.await?;
    println!("{phones} phones for {seconds} s");
    show("reads", times, failed, took);
    show("reports", written, refused, took);
    Ok(())
}

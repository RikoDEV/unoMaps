//! The acceptance test for truck routing: many routes asked of the router as a heavy lorry, each checked against the
//! mapped limits. Needs a local router and the importer's file.
//!
//! cargo run --release -p unomaps-core --example truck_routes -- <restrictions.json> [http://127.0.0.1:8002] [500]

use unomaps_core::geo::{metres, polyline_decode};
use unomaps_core::truck::{check, Restriction, TruckSize};

/// As in the app.
const ROUNDS: usize = 3;
const ENDS_METRES: f64 = 300.0;

/// Small and repeatable: the same file gives the same routes.
struct Rng(u64);
impl Rng {
    fn below(&mut self, n: usize) -> usize {
        self.0 = self.0.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1);
        ((self.0 >> 33) as usize) % n
    }
}

/// The OSM ways driven around a point of a route, as the router tells them; none if it cannot. Only a short piece is
/// traced: the router has crashed walking whole long routes.
fn ways(router: &str, route: &[(f64, f64)], at: (f64, f64)) -> Option<std::collections::HashSet<u64>> {
    let near: Vec<_> = route
        .iter()
        .filter(|p| metres(p.0, p.1, at.0, at.1) < 300.0)
        .map(|p| serde_json::json!({"lat": p.0, "lon": p.1}))
        .collect();
    let body = serde_json::json!({
        "shape": near, "costing": "auto", "shape_match": "map_snap",
        "filters": {"action": "include", "attributes": ["edge.way_id"]},
    });
    let text = ureq::post(format!("{router}/trace_attributes")).send(&body.to_string()).ok()?.body_mut().read_to_string().ok()?;
    let value: serde_json::Value = serde_json::from_str(&text).ok()?;
    Some(value["edges"].as_array()?.iter().filter_map(|e| e["way_id"].as_u64()).collect())
}

/// The way number in an id such as "w123-Weight".
fn way_of(id: &str) -> u64 {
    id.trim_start_matches(|c: char| !c.is_ascii_digit()).split('-').next().and_then(|n| n.parse().ok()).unwrap_or(0)
}

fn main() {
    let mut args = std::env::args().skip(1);
    let file = args.next().expect("the importer's restrictions file");
    let router = args.next().unwrap_or_else(|| "http://127.0.0.1:8002".into());
    let wanted: usize = args.next().and_then(|n| n.parse().ok()).unwrap_or(500);
    let all: Vec<Restriction> = serde_json::from_str(&std::fs::read_to_string(file).unwrap()).unwrap();
    let size = TruckSize { height_m: 4.0, width_m: 2.55, length_m: 16.5, weight_t: 40.0, axle_load_t: 11.5, hazmat: false };
    let costing = r#""costing":"truck","costing_options":{"truck":{"height":4.0,"width":2.6,"length":16.5,"weight":40.0,"axle_load":11.5,"axle_count":5,"use_truck_route":0.6}}"#;

    let mut rng = Rng(1);
    let (mut routes, mut refused, mut broken, mut rerouted, mut at_ends) = (0, 0, 0, 0usize, 0usize);
    let mut by_kind = std::collections::BTreeMap::new();
    while routes < wanted {
        // A router with damaged tiles refuses everything.
        assert!(refused <= wanted, "{refused} refused against {routes} routed: check the router's tiles");
        // Both ends near mapped limits, where a router has the most chances to get it wrong, but not on the limited road
        // itself: from there the honest answer is often that there is no way.
        let beside = |p: [f64; 2], rng: &mut Rng| {
            let turn = (rng.below(360) as f64).to_radians();
            [p[0] + 0.0036 * turn.cos(), p[1] + 0.0058 * turn.sin()]
        };
        let from = all[rng.below(all.len())].shape[0];
        let to = loop {
            let to = all[rng.below(all.len())].shape[0];
            if (3_000.0..60_000.0).contains(&metres(from[0], from[1], to[0], to[1])) {
                break to;
            }
        };
        let (from, to) = (beside(from, &mut rng), beside(to, &mut rng));
        let location = |p: [f64; 2]| format!(r#"{{"lat":{},"lon":{},"search_filter":{{"exclude_restricted":true}}}}"#, p[0], p[1]);
        // As the app does it: a route that drives into a limit is asked for again, keeping away from that spot.
        let mut away: Vec<String> = Vec::new();
        let mut found: Option<Vec<_>> = None;
        for _ in 0..=ROUNDS {
            let body = format!(
                r#"{{"locations":[{},{}],"exclude_locations":[{}],{costing}}}"#,
                location(from), location(to), away.join(",")
            );
            let answer = match ureq::post(format!("{router}/route")).send(&body) {
                Ok(mut r) => r.body_mut().read_to_string().ok(),
                Err(ureq::Error::StatusCode(_)) => None,
                Err(gone) => panic!("the router is gone after {routes} routes: {gone}"),
            };
            let Some(shape) = answer
                .and_then(|a| serde_json::from_str::<serde_json::Value>(&a).ok())
                .and_then(|a| a["trip"]["legs"][0]["shape"].as_str().map(str::to_owned))
            else {
                break;
            };
            let route: Vec<(f64, f64)> = polyline_decode(&shape);
            let total: f64 = route.windows(2).map(|w| metres(w[0].0, w[0].1, w[1].0, w[1].1)).sum();
            let matched: Vec<_> =
                check(&all, &route, &size).hits.into_iter().filter(|h| h.blocks && !h.conditional).collect();
            // Every match is kept away from, as the app does. Those at either end cannot be driven around.
            let around: Vec<_> = matched
                .iter()
                .filter(|h| h.along > ENDS_METRES && total - h.along > ENDS_METRES)
                .map(|h| format!(r#"{{"lat":{},"lon":{}}}"#, h.at.lat, h.at.lon))
                .filter(|spot| !away.contains(spot))
                .collect();
            // It counts as broken only if the route drives that very way of the map, not one beside it.
            let hits: Vec<_> = matched
                .into_iter()
                .filter(|h| ways(&router, &route, (h.at.lat, h.at.lon)).is_none_or(|w| w.contains(&way_of(&h.id))))
                .collect();
            let done = around.is_empty();
            found = Some(hits.into_iter().map(|h| (h, total)).collect());
            if done {
                break;
            }
            away.extend(around);
            away.truncate(30);
        }
        let Some(hits) = found else {
            refused += 1;
            continue;
        };
        routes += 1;
        rerouted += usize::from(!away.is_empty());
        if !hits.is_empty() {
            broken += 1;
            let ends = hits.iter().all(|(h, total)| h.along <= ENDS_METRES || total - h.along <= ENDS_METRES);
            at_ends += usize::from(ends);
            for (h, _) in &hits {
                *by_kind.entry(format!("{:?}", h.kind)).or_insert(0) += 1;
            }
            let (h, total) = &hits[0];
            println!("route {routes}: {} {:?} {:?} at {:.5},{:.5}, {:.0} of {total:.0} m", h.id, h.kind, h.value, h.at.lat, h.at.lon, h.along);
        }
    }
    println!("{routes} routes ({rerouted} asked again), {refused} with no truck route, {broken} break a mapped limit, {at_ends} of those only at an end: {by_kind:?}");
}

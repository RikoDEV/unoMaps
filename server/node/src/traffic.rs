//! The node's side of traffic: checks that a sample is of a real road, keeps what the router knows of that road, and
//! gives out how fast each piece of road is going.

use std::collections::{HashMap, HashSet};
use std::sync::Mutex;

use axum::http::StatusCode;
use serde::{Deserialize, Serialize};
use unomaps_core::geo::{cell_of, metres, polyline_decode};
use unomaps_core::traffic::{Flow, MIN_SAMPLES, Probe, Segment, WINDOW_SECONDS, level};

use crate::live::LiveTraffic;
use crate::{Node, now};

/// What the router says of a piece of road samples were taken on.
#[derive(Clone)]
pub(crate) struct Road {
    /// Its usual speed, km/h.
    free: u32,
    /// Valhalla's ids of the edges, for its live-traffic file.
    edges: Vec<u64>,
    /// The road's own shape where samples ran, in the direction driven: what is drawn, not the phones' positions.
    line: Vec<(f64, f64)>,
    /// When a sample was last taken on it, so that roads no longer driven are forgotten.
    seen: u64,
}

#[derive(Default)]
pub struct Traffic {
    pub(crate) roads: Mutex<HashMap<Segment, Road>>,
    pub(crate) live: Mutex<Option<LiveTraffic>>,
}

/// How one piece of road is going.
#[derive(Serialize, Deserialize, Debug, PartialEq)]
pub struct Stretch {
    /// [lat, lon], in the direction of travel.
    pub line: Vec<[f64; 2]>,
    /// 0 free, 1 slow, 2 heavy, 3 standing.
    pub level: u8,
    pub speed: u32,
    pub free: u32,
}

impl Node {
    /// Refuses a sample that is not of the road it names. Without a router there is nothing to check against, and no
    /// samples are taken.
    pub(crate) async fn vet_probe(&self, probe: &Probe) -> Result<(), StatusCode> {
        let valhalla = self.config().valhalla.as_ref().ok_or(StatusCode::NOT_IMPLEMENTED)?;
        let segment = probe.segment().ok_or(StatusCode::BAD_REQUEST)?;
        let points = probe.points();
        let request = serde_json::json!({
            "shape": points.iter().map(|p| serde_json::json!({ "lat": p.0, "lon": p.1 })).collect::<Vec<_>>(),
            "costing": "auto",
            "shape_match": "map_snap",
            "filters": {
                "action": "include",
                "attributes": [
                    "edge.way_id", "edge.speed", "edge.id", "edge.length", "matched.distance_from_trace_point",
                    "shape", "edge.begin_shape_index", "edge.end_shape_index",
                ],
            },
        });
        let response = self
            .http
            .post(format!("{valhalla}/trace_attributes"))
            .json(&request)
            .send()
            .await
            .map_err(|_| StatusCode::BAD_GATEWAY)?;
        if !response.status().is_success() {
            return Err(StatusCode::UNPROCESSABLE_ENTITY);
        }
        let answer: serde_json::Value = response.json().await.map_err(|_| StatusCode::BAD_GATEWAY)?;
        let road = Road { seen: now(), ..road(&answer, probe.way).ok_or(StatusCode::UNPROCESSABLE_ENTITY)? };
        let mut roads = self.traffic.roads.lock().unwrap();
        let mut road = road;
        // A queue is told in short pieces, each a part of the road: they are drawn as one.
        if let Some(known) = roads.get(&segment) {
            road.line = stitch(&known.line, &road.line);
        }
        roads.insert(segment, road);
        Ok(())
    }

    fn flows(&self) -> Vec<(Flow, Road)> {
        let enough = match self.config().min_samples {
            0 => MIN_SAMPLES,
            n => n,
        };
        let flows = self.store.lock().unwrap().flows(now(), enough);
        let roads = self.traffic.roads.lock().unwrap();
        flows.into_iter().filter_map(|flow| Some((roads.get(&flow.segment)?.clone(), flow))).map(|(r, f)| (f, r)).collect()
    }

    pub fn traffic(&self, cells: &HashSet<&str>) -> Vec<Stretch> {
        let mut stretches: Vec<Stretch> = self
            .flows()
            .into_iter()
            .filter(|(flow, _)| flow.line.first().is_some_and(|p| cells.contains(cell_of(p.0, p.1).as_str())))
            .map(|(flow, road)| Stretch {
                line: if road.line.len() > 1 { &road.line } else { &flow.line }.iter().map(|p| [p.0, p.1]).collect(),
                level: level(flow.speed, road.free),
                speed: flow.speed,
                free: road.free,
            })
            .collect();
        close_gaps(&mut stretches);
        stretches
    }

    /// Forgets old samples, and brings the router's traffic file up to date.
    pub(crate) fn tend_traffic(&self) {
        self.store.lock().unwrap().forget_probes(now());
        self.traffic.roads.lock().unwrap().retain(|_, r| r.seen + 4 * WINDOW_SECONDS > now());
        let flows = self.flows();
        let mut live = self.traffic.live.lock().unwrap();
        if let Some(live) = live.as_mut() {
            let speeds: Vec<(u64, u32, u32)> = flows
                .iter()
                .flat_map(|(flow, road)| road.edges.iter().map(move |e| (*e, flow.speed, road.free)))
                .collect();
            if let Err(error) = live.write(&speeds) {
                eprintln!("could not write the traffic file: {error}");
            }
        }
    }
}

fn length(line: &[(f64, f64)]) -> f64 {
    line.windows(2).map(|w| metres(w[0].0, w[0].1, w[1].0, w[1].1)).sum()
}

/// A gap this short between two queues running the same way is taken to be the same queue.
const GAP_METRES: f64 = 160.0;

/// Which way from `a` to `b`, in degrees from north.
fn towards(a: [f64; 2], b: [f64; 2]) -> f64 {
    ((b[1] - a[1]) * a[0].to_radians().cos()).atan2(b[0] - a[0]).to_degrees()
}

/// Short ways between two slow ones are seldom sampled, and a queue drawn in dashes looks like several. Each slow
/// stretch that another one carries straight on from, a little further, is drawn up to it.
fn close_gaps(stretches: &mut [Stretch]) {
    let starts: Vec<([f64; 2], f64)> = stretches
        .iter()
        .filter(|s| s.level > 0 && s.line.len() > 1)
        .map(|s| (s.line[0], towards(s.line[0], s.line[1])))
        .collect();
    let aligned = |a: f64, b: f64| ((a - b + 540.0) % 360.0 - 180.0).abs() < 25.0;
    for stretch in stretches.iter_mut().filter(|s| s.level > 0 && s.line.len() > 1) {
        let (before, end) = (stretch.line[stretch.line.len() - 2], stretch.line[stretch.line.len() - 1]);
        let heading = towards(before, end);
        let next = starts
            .iter()
            .map(|(start, onward)| (metres(end[0], end[1], start[0], start[1]), *start, *onward))
            .filter(|(gap, start, onward)| {
                (1.0..GAP_METRES).contains(gap) && aligned(towards(end, *start), heading) && aligned(*onward, heading)
            })
            .min_by(|a, b| a.0.total_cmp(&b.0));
        if let Some((_, start, _)) = next {
            stretch.line.push(start);
        }
    }
}

/// Pieces of one road further apart than this are not joined: the road between them was not seen.
const JOINED_METRES: f64 = 40.0;

/// The part of `line` nearest to `p`, if near enough: the index of the point it starts at.
fn near(line: &[(f64, f64)], p: (f64, f64)) -> Option<usize> {
    let shrink = p.0.to_radians().cos();
    let off = |a: (f64, f64), b: (f64, f64)| {
        let (dx, dy) = ((b.1 - a.1) * shrink, b.0 - a.0);
        let long = dx * dx + dy * dy;
        let along = if long > 0.0 { (((p.1 - a.1) * shrink * dx + (p.0 - a.0) * dy) / long).clamp(0.0, 1.0) } else { 0.0 };
        metres(p.0, p.1, a.0 + along * (b.0 - a.0), a.1 + along * (b.1 - a.1))
    };
    let (at, away) = line.windows(2).map(|w| off(w[0], w[1])).enumerate().min_by(|a, b| a.1.total_cmp(&b.1))?;
    (away <= JOINED_METRES).then_some(at)
}

/// Two stretches of one road, run the same way, as one where they touch; otherwise the longer.
fn stitch(known: &[(f64, f64)], new: &[(f64, f64)]) -> Vec<(f64, f64)> {
    // `second` starts somewhere on `first`: the road up to there, then `second`, then what `first` has beyond it.
    let join = |first: &[(f64, f64)], second: &[(f64, f64)]| {
        let from = near(first, *second.first()?)?;
        let mut line = first[..=from].to_vec();
        line.extend_from_slice(second);
        if let Some(on) = near(first, *second.last()?).filter(|on| *on >= from) {
            line.extend_from_slice(&first[on + 1..]);
        }
        // Where the two share a point, it is one point.
        line.dedup_by(|a, b| metres(a.0, a.1, b.0, b.1) < 1.0);
        Some(line)
    };
    let longer = if length(known) > length(new) { known } else { new };
    join(known, new).or_else(|| join(new, known)).unwrap_or_else(|| longer.to_vec())
}

/// The part of the router's matched shape that lies on edges of this way.
fn shape(answer: &serde_json::Value, way: u64) -> Vec<(f64, f64)> {
    let Some(shape) = answer["shape"].as_str() else { return Vec::new() };
    let points = polyline_decode(shape);
    let ours = answer["edges"].as_array().into_iter().flatten().filter(|e| e["way_id"].as_u64() == Some(way));
    let ends = ours.filter_map(|e| Some((e["begin_shape_index"].as_u64()?, e["end_shape_index"].as_u64()?)));
    let Some((from, to)) = ends.reduce(|a, b| (a.0.min(b.0), a.1.max(b.1))) else { return Vec::new() };
    points.get(from as usize..=to as usize).map(<[_]>::to_vec).unwrap_or_default()
}

/// The road a router matched a sample to, if it is mostly the way the sample names and the points lie on it.
fn road(answer: &serde_json::Value, way: u64) -> Option<Road> {
    let astray = answer["matched_points"]
        .as_array()?
        .iter()
        .any(|p| p["distance_from_trace_point"].as_f64().is_none_or(|d| d > 30.0));
    let (mut whole, mut ours, mut weighted, mut edges) = (0.0, 0.0, 0.0, Vec::new());
    for edge in answer["edges"].as_array()? {
        let length = edge["length"].as_f64().unwrap_or(0.0).max(0.001);
        whole += length;
        if edge["way_id"].as_u64() == Some(way) {
            ours += length;
            weighted += length * edge["speed"].as_f64().unwrap_or(0.0);
            edges.extend(edge["id"].as_u64());
        }
    }
    let free = (weighted / f64::max(ours, 0.000_001)).round() as u32;
    (!astray && ours >= 0.6 * whole && free > 0).then(|| Road { free, edges, line: shape(answer, way), seen: 0 })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_short_gap_between_queues_in_line_is_closed() {
        let at = |north: f64, east: f64| [52.0 + north / 111_195.0, 21.0 + east / 68_460.0];
        let piece = |from: [f64; 2], to: [f64; 2], level| Stretch { line: vec![from, to], level, speed: 5, free: 50 };
        let mut all = [
            piece(at(0.0, 0.0), at(100.0, 0.0), 3),
            piece(at(150.0, 0.0), at(250.0, 0.0), 2),
            // A side road, and a queue too far on.
            piece(at(260.0, 0.0), at(260.0, 100.0), 3),
            piece(at(500.0, 0.0), at(600.0, 0.0), 3),
        ];
        close_gaps(&mut all);
        assert_eq!(all[0].line, [at(0.0, 0.0), at(100.0, 0.0), at(150.0, 0.0)]);
        assert!(all[1..].iter().all(|s| s.line.len() == 2));
    }

    #[test]
    fn pieces_of_one_road_are_drawn_as_one() {
        let at = |metres: f64| (52.0 + metres / 111_195.0, 21.0);
        let piece = |from, to| vec![at(from), at(to)];
        let ends = |line: Vec<(f64, f64)>| (line[0], line[line.len() - 1]);
        assert_eq!(stitch(&piece(0.0, 150.0), &piece(0.0, 150.0)), piece(0.0, 150.0));
        // Overlapping, following on after a small gap, and in either order.
        assert_eq!(ends(stitch(&piece(0.0, 150.0), &piece(100.0, 300.0))), (at(0.0), at(300.0)));
        assert_eq!(ends(stitch(&piece(160.0, 300.0), &piece(0.0, 150.0))), (at(0.0), at(300.0)));
        // One already within the other takes nothing from it.
        assert_eq!(ends(stitch(&piece(0.0, 300.0), &piece(100.0, 150.0))), (at(0.0), at(300.0)));
        // Too far apart to claim the road between.
        assert_eq!(ends(stitch(&piece(0.0, 100.0), &piece(500.0, 700.0))), (at(500.0), at(700.0)));
    }
}

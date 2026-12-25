//! Traffic from drivers' own speeds.
//!
//! A phone cuts its drive into short pieces of road and says how fast each was covered. Nothing links one piece to
//! the next: each is a message of its own, with its own token. The first and last stretch of a trip are never sent,
//! so that neither home nor where one went shows. A node publishes a road only when enough phones agree.

use std::collections::{BTreeMap, HashMap};
use std::sync::Mutex;

use h3o::{LatLng, Resolution};
use serde::{Deserialize, Serialize};

use crate::geo::{metres, polyline_decode, polyline_encode};

/// One piece of road and how fast it was covered.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, uniffi::Record)]
pub struct Probe {
    /// The OpenStreetMap way driven on: the same road to every node, whatever its map tiles.
    pub way: u64,
    /// The points driven, in order, as an encoded polyline of six decimals.
    pub line: String,
    /// km/h, to five.
    pub speed: u32,
    /// Seconds since 1970, to the minute.
    pub time: u64,
}

/// Samples of one window are compared; a phone counts once in each.
pub const WINDOW_SECONDS: u64 = 900;
/// Phones that must have driven a piece of road before its speed is shown.
pub const MIN_SAMPLES: usize = 3;
const MOST_POINTS: usize = 40;

/// Cells about 900 m across. Phones cut their pieces at these borders, so that different phones' pieces line up.
fn cell(point: (f64, f64)) -> u64 {
    LatLng::new(point.0, point.1).ok().map(|p| u64::from(p.to_cell(Resolution::Eight))).unwrap_or_default()
}

/// Which piece of road, and which way along it.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct Segment {
    pub way: u64,
    /// North or east rather than south or west, by whichever the piece runs more along.
    pub forward: bool,
    pub cell: u64,
}

impl Probe {
    pub fn points(&self) -> Vec<(f64, f64)> {
        polyline_decode(&self.line)
    }

    /// None for a piece that is not one: too few or too many points, more than one cell, or an impossible speed.
    pub fn segment(&self) -> Option<Segment> {
        if self.line.len() > 800 || self.speed > 250 {
            return None;
        }
        let points = self.points();
        let (first, last) = (*points.first()?, *points.last()?);
        if points.len() < 2 || points.len() > MOST_POINTS {
            return None;
        }
        if points.iter().any(|p| !(-90.0..=90.0).contains(&p.0) || !(-180.0..=180.0).contains(&p.1)) {
            return None;
        }
        let home = cell(first);
        if points.iter().any(|p| cell(*p) != home) {
            return None;
        }
        let north = last.0 - first.0;
        let east = (last.1 - first.1) * first.0.to_radians().cos();
        let forward = if north.abs() > east.abs() { north > 0.0 } else { east > 0.0 };
        Some(Segment { way: self.way, forward, cell: home })
    }

    /// What a phone may say only once: this piece of road in this quarter of an hour.
    pub fn scope(&self) -> Option<String> {
        let s = self.segment()?;
        Some(format!("probe|{}|{}|{}|{}", s.way, s.forward, s.cell, self.time / WINDOW_SECONDS))
    }
}

/// What the drivers' samples say about one piece of road.
#[derive(Clone, Debug, PartialEq)]
pub struct Flow {
    pub segment: Segment,
    /// In the direction of travel.
    pub line: Vec<(f64, f64)>,
    pub speed: u32,
    pub samples: usize,
}

/// The pieces with enough samples in the present quarter of an hour, or else the one before. The caller keeps only
/// one sample per phone, piece and quarter.
pub fn flows<'a>(probes: impl Iterator<Item = &'a Probe>, now: u64, enough: usize) -> Vec<Flow> {
    let window = now / WINDOW_SECONDS;
    let mut grouped: BTreeMap<Segment, HashMap<u64, Vec<&Probe>>> = BTreeMap::new();
    for probe in probes {
        let its = probe.time / WINDOW_SECONDS;
        if let Some(segment) = probe.segment().filter(|_| its + 1 >= window && its <= window + 1) {
            grouped.entry(segment).or_default().entry(its).or_default().push(probe);
        }
    }
    grouped
        .into_iter()
        .filter_map(|(segment, windows)| {
            let median = |samples: &[&Probe]| {
                let mut speeds: Vec<u32> = samples.iter().map(|p| p.speed).collect();
                speeds.sort_unstable();
                speeds[speeds.len() / 2]
            };
            let (chosen, samples) = windows
                .iter()
                .filter(|(_, s)| s.len() >= enough.max(1) && s.iter().any(|p| p.time + WINDOW_SECONDS >= now))
                .max_by_key(|(w, _)| **w)?;
            let speed = median(samples);
            // Those who have come by since, too few to be shown themselves, can still take an old queue away.
            let cleared = windows.iter().any(|(w, s)| w > chosen && median(s) > speed + speed / 2 + 5);
            if cleared {
                return None;
            }
            // The longest line drawn, and among equals the same one whatever order they came in.
            let longest = samples.iter().max_by_key(|p| (p.line.len(), &p.line))?;
            Some(Flow { segment, line: longest.points(), speed, samples: samples.len() })
        })
        .collect()
}

/// How a speed compares with the road's usual one: 0 free, 1 slow, 2 heavy, 3 standing.
pub fn level(speed: u32, free: u32) -> u8 {
    let share = f64::from(speed) / f64::from(free.max(1));
    // In town, lights and crossings take a good part of the time on an empty road.
    let [fine, slow, heavy] = if free <= 60 { [0.55, 0.4, 0.2] } else { [0.75, 0.5, 0.25] };
    match share {
        s if s >= fine => 0,
        s if s >= slow => 1,
        s if s >= heavy => 2,
        _ => 3,
    }
}

/// This much of a trip's start and end is never sent.
const TRIM_METRES: f64 = 300.0;
/// A piece is closed after this long even if the car has not left it, so that a standstill is told.
const LONGEST_PIECE_MS: u64 = 90_000;
const NEAR_POINT_METRES: f64 = 10.0;
/// Pieces are held up to this long before being sent, so that when they arrive says little about where they led.
const HOLD_MS: u64 = 120_000;
/// Slower than this, a piece is a queue: news that cannot wait for the car to get far past it.
const QUEUE_KMH: f64 = 15.0;
const QUEUE_HOLD_MS: u64 = 30_000;
/// How far past a queue on a main road the car must get first. Somebody parking there does not.
const PAST_QUEUE_METRES: f64 = 50.0;
/// How much road behind a car that barely moves is drawn with it, to say which way it faces.
const BEHIND_METRES: f64 = 100.0;

/// How sure it is that a car standing on a road is held up there rather than parked.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, uniffi::Enum)]
pub enum Through {
    /// Motorways and expressways: nobody parks on them.
    Expressway,
    /// Main roads, which some do park beside.
    Main,
    #[default]
    Local,
}

struct Piece {
    way: u64,
    cell: u64,
    points: Vec<(f64, f64)>,
    metres: f64,
    started_ms: u64,
    ended_ms: u64,
    /// Metres of the trip driven when it started.
    from: f64,
    through: Through,
    /// The road just driven up to its start.
    behind: Vec<(f64, f64)>,
}

struct Waiting {
    probe: Probe,
    /// Metres of the trip driven when it ended.
    ended_at: f64,
    after_ms: u64,
    /// Metres the car must have got past it.
    past: f64,
}

#[derive(Default)]
struct Trip {
    driven: f64,
    /// Where `driven` was last added to: a car standing still wanders by metres, and that is not driving.
    counted: Option<(f64, f64)>,
    /// The latest of the way driven, and which road it is.
    behind: Vec<(f64, f64)>,
    behind_way: Option<u64>,
    last: Option<((f64, f64), u64)>,
    piece: Option<Piece>,
    waiting: Vec<Waiting>,
}

impl Trip {
    fn close(&mut self) {
        let Some(piece) = self.piece.take() else { return };
        let seconds = (piece.ended_ms - piece.started_ms) as f64 / 1_000.0;
        if seconds <= 0.0 || piece.from < TRIM_METRES {
            return;
        }
        let kmh = piece.metres / seconds * 3.6;
        let queue = kmh < QUEUE_KMH && seconds >= 60.0 && piece.through != Through::Local;
        let enough = piece.metres >= 100.0 || (seconds >= 60.0 && piece.metres >= 20.0) || queue;
        if !enough || kmh > 250.0 {
            return;
        }
        let mut points = piece.points;
        // A car that stood has no line of its own: the road it came up by says which way it faces.
        if queue && piece.metres < BEHIND_METRES {
            let here = cell(points[0]);
            let mut back = 0.0;
            let mut before = Vec::new();
            for point in piece.behind.iter().rev() {
                let first = before.last().copied().unwrap_or(points[0]);
                if back >= BEHIND_METRES || cell(*point) != here {
                    break;
                }
                back += metres(point.0, point.1, first.0, first.1);
                before.push(*point);
            }
            before.reverse();
            before.append(&mut points);
            points = before;
        }
        if points.len() < 2 {
            return;
        }
        let probe = Probe {
            way: piece.way,
            line: polyline_encode(&points),
            speed: (kmh / 5.0).round() as u32 * 5,
            time: piece.ended_ms / 60_000 * 60,
        };
        let after_ms = piece.ended_ms + rand::random_range(0..if queue { QUEUE_HOLD_MS } else { HOLD_MS });
        let past = match piece.through {
            Through::Expressway if queue => 0.0,
            Through::Main if queue => PAST_QUEUE_METRES,
            _ => TRIM_METRES,
        };
        self.waiting.push(Waiting { probe, ended_at: piece.from + piece.metres, after_ms, past });
    }

    fn add(&mut self, at: (f64, f64), way: Option<u64>, time_ms: u64, through: Through) {
        if let Some((before, then)) = self.last {
            let moved = metres(before.0, before.1, at.0, at.1);
            // Lost for a while, or thrown far off: what was being measured cannot be finished.
            if time_ms.saturating_sub(then) > 10_000 || moved > 500.0 {
                self.piece = None;
                self.behind.clear();
            }
        }
        match self.counted {
            Some(from) => {
                let moved = metres(from.0, from.1, at.0, at.1);
                if moved >= NEAR_POINT_METRES {
                    self.driven += moved.min(500.0);
                    self.counted = Some(at);
                }
            }
            None => self.counted = Some(at),
        }
        self.last = Some((at, time_ms));
        let here = cell(at);
        let same = self.piece.as_ref().is_some_and(|p| Some(p.way) == way && p.cell == here);
        if !same || self.piece.as_ref().is_some_and(|p| time_ms.saturating_sub(p.started_ms) > LONGEST_PIECE_MS) {
            self.close();
        }
        let Some(way) = way else {
            self.behind.clear();
            return;
        };
        if self.behind_way != Some(way) {
            self.behind.clear();
            self.behind_way = Some(way);
        }
        let behind = self.behind.clone();
        if self.behind.last().is_none_or(|p| metres(p.0, p.1, at.0, at.1) >= NEAR_POINT_METRES) {
            self.behind.push(at);
            if self.behind.len() > MOST_POINTS / 2 {
                self.behind.remove(0);
            }
        }
        match &mut self.piece {
            None => {
                self.piece = Some(Piece {
                    way,
                    cell: here,
                    points: vec![at],
                    metres: 0.0,
                    started_ms: time_ms,
                    ended_ms: time_ms,
                    from: self.driven,
                    through,
                    behind: behind.into_iter().filter(|p| metres(p.0, p.1, at.0, at.1) >= NEAR_POINT_METRES).collect(),
                });
            }
            Some(piece) => {
                let last = *piece.points.last().expect("a piece has a point");
                let step = metres(last.0, last.1, at.0, at.1);
                piece.ended_ms = time_ms;
                if step >= NEAR_POINT_METRES {
                    piece.metres += step;
                    piece.points.push(at);
                    if piece.points.len() > MOST_POINTS {
                        // Every other one, keeping the ends.
                        let kept = piece.points.len();
                        let mut i = 0;
                        piece.points.retain(|_| {
                            i += 1;
                            i % 2 == 1 || i == kept
                        });
                    }
                }
            }
        }
    }

    fn ready(&mut self, time_ms: u64) -> Vec<Probe> {
        let driven = self.driven;
        self.waiting.retain(|w| time_ms.saturating_sub(w.after_ms) < 10 * 60_000);
        let mut ready = Vec::new();
        let mut i = 0;
        while i < self.waiting.len() {
            let w = &self.waiting[i];
            if driven - w.ended_at >= w.past && time_ms >= w.after_ms {
                // Out of order, so that one after another does not spell out the way driven.
                ready.push(self.waiting.swap_remove(i).probe);
            } else {
                i += 1;
            }
        }
        ready
    }
}

/// The phone's record of the present trip. What it has not handed out is forgotten with it.
#[derive(Default, uniffi::Object)]
pub struct Probes {
    trip: Mutex<Trip>,
}

impl Probes {
    fn with<T>(&self, act: impl FnOnce(&mut Trip) -> T) -> T {
        act(&mut self.trip.lock().unwrap_or_else(std::sync::PoisonError::into_inner))
    }
}

#[uniffi::export]
impl Probes {
    #[uniffi::constructor]
    pub fn new() -> Self {
        Probes::default()
    }

    /// A position, on the way with this number if the map puts it on one.
    pub fn add(&self, lat: f64, lon: f64, way: Option<u64>, time_ms: u64, through: Through) {
        self.with(|t| t.add((lat, lon), way, time_ms, through));
    }

    /// The samples that may be sent now.
    pub fn ready(&self, time_ms: u64) -> Vec<Probe> {
        self.with(|t| t.ready(time_ms))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn north(metres: f64) -> (f64, f64) {
        (52.2 + metres / 111_195.0, 21.0)
    }

    /// Drives north on one way at `kmh`, a fix a second, returning what became ready.
    fn drive(probes: &Probes, from: f64, to: f64, kmh: f64, second: &mut u64) -> Vec<Probe> {
        let (mut at, mut ready) = (from, Vec::new());
        while at <= to {
            let (lat, lon) = north(at);
            probes.add(lat, lon, Some(7), *second * 1_000, Through::Local);
            ready.extend(probes.ready(*second * 1_000));
            *second += 1;
            at += kmh / 3.6;
        }
        ready
    }

    #[test]
    fn the_start_and_end_of_a_trip_are_never_sent() {
        let probes = Probes::new();
        let mut second = 1_000;
        let mut ready = drive(&probes, 0.0, 4_000.0, 72.0, &mut second);
        // Long after, still: the last stretch stays on the phone.
        ready.extend(probes.ready((second + 500) * 1_000));
        assert!(!ready.is_empty());
        for probe in &ready {
            assert_eq!(probe.way, 7);
            assert!((70..=75).contains(&probe.speed), "{}", probe.speed);
            assert!(probe.segment().is_some_and(|s| s.forward));
            let points = probe.points();
            assert!(points[0].0 >= north(295.0).0 && points[points.len() - 1].0 <= north(3_710.0).0);
        }
    }

    #[test]
    fn a_crawl_is_told_piece_by_piece() {
        let probes = Probes::new();
        let mut second = 1_000;
        drive(&probes, 0.0, 400.0, 72.0, &mut second);
        let slow = drive(&probes, 410.0, 1_200.0, 9.0, &mut second);
        assert!(slow.iter().any(|p| p.speed == 10), "{slow:?}");
    }

    /// Stands at `at` for `seconds`, the position wandering as a phone's does.
    fn stand(probes: &Probes, at: f64, seconds: u64, second: &mut u64, through: Through) -> Vec<Probe> {
        let mut ready = Vec::new();
        for i in 0..seconds {
            let (lat, lon) = north(at + (i % 2) as f64 * 4.0);
            probes.add(lat, lon, Some(7), *second * 1_000, through);
            ready.extend(probes.ready(*second * 1_000));
            *second += 1;
        }
        ready
    }

    fn arrive(probes: &Probes, to: f64, second: &mut u64, through: Through) {
        let mut at = 0.0;
        while at <= to {
            probes.add(north(at).0, 21.0, Some(7), *second * 1_000, through);
            probes.ready(*second * 1_000);
            *second += 1;
            at += 20.0;
        }
    }

    #[test]
    fn a_standstill_on_a_motorway_is_told_while_it_lasts() {
        let (probes, mut second) = (Probes::new(), 1_000);
        arrive(&probes, 1_000.0, &mut second, Through::Expressway);
        let told = stand(&probes, 1_000.0, 400, &mut second, Through::Expressway);
        let still = told.iter().find(|p| p.speed == 0).expect("a standstill");
        assert!(still.segment().is_some_and(|s| s.forward), "{still:?}");
    }

    #[test]
    fn standing_beside_a_road_tells_nothing_however_the_position_wanders() {
        for through in [Through::Main, Through::Local] {
            let (probes, mut second) = (Probes::new(), 1_000);
            arrive(&probes, 1_000.0, &mut second, through);
            let told = stand(&probes, 1_000.0, 900, &mut second, through);
            assert!(told.iter().all(|p| p.points().iter().all(|q| q.0 < north(720.0).0)), "{told:?}");
        }
    }

    #[test]
    fn a_queue_on_a_main_road_is_told_once_the_car_creeps_on() {
        let (probes, mut second) = (Probes::new(), 1_000);
        arrive(&probes, 1_000.0, &mut second, Through::Main);
        assert!(stand(&probes, 1_000.0, 200, &mut second, Through::Main).iter().all(|p| p.speed != 0));
        let mut told = Vec::new();
        for step in 1..=10 {
            told.extend(stand(&probes, 1_000.0 + f64::from(step) * 12.0, 8, &mut second, Through::Main));
        }
        assert!(told.iter().any(|p| p.speed <= 5), "{told:?}");
    }

    #[test]
    fn a_queue_that_has_gone_is_no_longer_shown() {
        let line = polyline_encode(&[north(0.0), north(200.0)]);
        let probe = |speed, time| Probe { way: 7, line: line.clone(), speed, time };
        let queue = [probe(10, 9_000), probe(10, 9_010), probe(10, 9_020)];
        assert_eq!(flows(queue.iter(), 9_100, 3).len(), 1);
        // Two have since driven through at speed.
        let after: Vec<Probe> = queue.iter().cloned().chain([probe(60, 9_950), probe(55, 9_960)]).collect();
        assert!(flows(after.iter(), 9_970, 3).is_empty());
        // And a quarter of an hour without anyone is too old whatever it said.
        assert!(flows(queue.iter(), 9_950, 3).is_empty());
    }

    #[test]
    fn a_road_shows_when_enough_phones_agree() {
        let line = polyline_encode(&[north(0.0), north(200.0)]);
        let probe = |speed, time| Probe { way: 7, line: line.clone(), speed, time };
        let samples = [probe(20, 9_000), probe(90, 9_010), probe(30, 9_020)];
        assert!(flows(samples[..2].iter(), 9_100, 3).is_empty());
        let found = flows(samples.iter(), 9_100, 3);
        assert_eq!((found.len(), found[0].speed, found[0].samples), (1, 30, 3));
        // An hour on it is old news.
        assert!(flows(samples.iter(), 13_000, 3).is_empty());
        // The other way along the same road is another matter.
        let back = Probe { line: polyline_encode(&[north(200.0), north(0.0)]), ..probe(20, 9_000) };
        assert_ne!(back.scope(), samples[0].scope());
        assert_eq!([level(50, 50), level(22, 50), level(15, 50), level(5, 50)], [0, 1, 2, 3]);
        // The same share of the usual speed is slow on an open road and nothing in town.
        assert_eq!([level(30, 50), level(60, 100)], [0, 1]);
    }
}

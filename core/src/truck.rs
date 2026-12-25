//! What a lorry must know that a car need not: which limits lie on its way, and when it may not drive at all.
//!
//! A limit nobody mapped is not a road without one. The index therefore also holds the places a road passes under a
//! bridge of unrecorded height, and they are counted and told, never taken for clear.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::Mutex;

use serde::{Deserialize, Serialize};

use crate::alerts::{Geo, Spot};
use crate::geo::{cell_of, metres, turn};

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
#[serde(rename_all = "snake_case")]
pub enum LimitKind {
    Height,
    Width,
    Length,
    Weight,
    AxleLoad,
    NoTrucks,
    NoHazmat,
    /// Under a bridge whose height nobody recorded.
    UnknownHeight,
}

/// One limit on one stretch of road, as the importer writes it and the node serves it.
#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Restriction {
    pub id: String,
    pub kind: LimitKind,
    /// Metres or tonnes; none for bans and unknown heights.
    pub value: Option<f64>,
    /// Holds only at some times or for some vehicles: told as "may apply".
    #[serde(default)]
    pub conditional: bool,
    /// The stretch it holds on, as [lat, lon].
    pub shape: Vec<[f64; 2]>,
}

/// What of the vehicle the limits are held against.
#[derive(Clone, Copy, Debug, uniffi::Record)]
pub struct TruckSize {
    pub height_m: f64,
    pub width_m: f64,
    pub length_m: f64,
    pub weight_t: f64,
    pub axle_load_t: f64,
    pub hazmat: bool,
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct TruckHit {
    pub id: String,
    pub kind: LimitKind,
    pub value: Option<f64>,
    pub conditional: bool,
    /// The vehicle does not fit, or is not allowed.
    pub blocks: bool,
    pub at: Geo,
    /// Metres from the start of the line that was checked.
    pub along: f64,
    /// The way the line runs there.
    pub bearing: f64,
}

#[derive(Clone, Debug, Default, PartialEq, uniffi::Record)]
pub struct TruckCheck {
    /// Every mapped limit on the line, nearest first.
    pub hits: Vec<TruckHit>,
    pub lowest_height: Option<f64>,
    pub lowest_weight: Option<f64>,
    /// Bridges and underpasses passed under whose height is not recorded.
    pub unknown_heights: u32,
}

/// How far from the line a limit's road may lie, to be the same road.
const SAME_ROAD_METRES: f64 = 15.0;
/// Roads crossing the line, above or below, run at an angle to it.
const PARALLEL_DEGREES: f64 = 30.0;
/// Grid squares about 200 m across, to find the parts of a long route near a limit.
const SQUARE: f64 = 0.002;

fn square(lat: f64, lon: f64) -> (i32, i32) {
    ((lat / SQUARE).floor() as i32, (lon / SQUARE).floor() as i32)
}

fn bearing(a: (f64, f64), b: (f64, f64)) -> f64 {
    let east = (b.1 - a.1) * a.0.to_radians().cos();
    (east.atan2(b.0 - a.0).to_degrees() + 360.0) % 360.0
}

/// How far along `a`–`b` the nearest point to `p` is, 0 to 1, and how far off it lies, the ground taken as flat.
fn onto(p: (f64, f64), a: (f64, f64), b: (f64, f64)) -> (f64, f64) {
    let shrink = a.0.to_radians().cos();
    let (x, y) = ((p.1 - a.1) * shrink, p.0 - a.0);
    let (dx, dy) = ((b.1 - a.1) * shrink, b.0 - a.0);
    let length = dx * dx + dy * dy;
    let t = if length == 0.0 { 0.0 } else { ((x * dx + y * dy) / length).clamp(0.0, 1.0) };
    (t, metres(p.0, p.1, a.0 + t * dy, a.1 + t * dx / shrink))
}

struct Line {
    points: Vec<(f64, f64)>,
    /// Metres to each point.
    so_far: Vec<f64>,
    squares: HashMap<(i32, i32), Vec<usize>>,
}

impl Line {
    fn new(points: Vec<(f64, f64)>) -> Self {
        let mut so_far = vec![0.0];
        let mut squares: HashMap<(i32, i32), Vec<usize>> = HashMap::new();
        for (i, pair) in points.windows(2).enumerate() {
            let (a, b) = (pair[0], pair[1]);
            let length = metres(a.0, a.1, b.0, b.1);
            so_far.push(so_far[i] + length);
            // Every square the piece passes through, stepping under a square's width.
            let steps = (length / 100.0).ceil().max(1.0) as usize;
            for step in 0..=steps {
                let t = step as f64 / steps as f64;
                let key = square(a.0 + (b.0 - a.0) * t, a.1 + (b.1 - a.1) * t);
                let held = squares.entry(key).or_default();
                if held.last() != Some(&i) {
                    held.push(i);
                }
            }
        }
        Line { points, so_far, squares }
    }

    /// The way the line runs that far along it.
    fn heading(&self, along: f64) -> f64 {
        let i = self.so_far.partition_point(|s| *s <= along).clamp(1, self.points.len() - 1);
        bearing(self.points[i - 1], self.points[i])
    }

    /// Where the line runs along the road at `p` heading `heading` (either way), if it does.
    fn along(&self, p: (f64, f64), heading: f64) -> Option<f64> {
        let (row, column) = square(p.0, p.1);
        let mut best: Option<(f64, f64)> = None;
        for r in row - 1..=row + 1 {
            for c in column - 1..=column + 1 {
                for &i in self.squares.get(&(r, c)).map(Vec::as_slice).unwrap_or_default() {
                    let (a, b) = (self.points[i], self.points[i + 1]);
                    let angle = turn(bearing(a, b), heading);
                    if angle > PARALLEL_DEGREES && angle < 180.0 - PARALLEL_DEGREES {
                        continue;
                    }
                    let (t, off) = onto(p, a, b);
                    if off <= SAME_ROAD_METRES && best.is_none_or(|(o, _)| off < o) {
                        best = Some((off, self.so_far[i] + t * (self.so_far[i + 1] - self.so_far[i])));
                    }
                }
            }
        }
        best.map(|(_, along)| along)
    }

    /// Where the line first runs along this stretch, if it follows enough of it to be on it.
    fn follows(&self, shape: &[[f64; 2]]) -> Option<(f64, (f64, f64))> {
        let mut length = 0.0;
        let mut on = 0.0;
        let mut first: Option<(f64, (f64, f64))> = None;
        for pair in shape.windows(2) {
            let (a, b) = ((pair[0][0], pair[0][1]), (pair[1][0], pair[1][1]));
            let piece = metres(a.0, a.1, b.0, b.1);
            let steps = (piece / 10.0).ceil().max(1.0) as usize;
            let heading = bearing(a, b);
            length += piece;
            for step in 0..steps {
                let t = (step as f64 + 0.5) / steps as f64;
                let p = (a.0 + (b.0 - a.0) * t, a.1 + (b.1 - a.1) * t);
                if let Some(along) = self.along(p, heading) {
                    on += piece / steps as f64;
                    if first.is_none_or(|(f, _)| along < f) {
                        first = Some((along, p));
                    }
                }
            }
        }
        // A road that forks off at a slight angle shares only its first few tens of metres with the line.
        first.filter(|_| on >= (length * 0.5).min(100.0))
    }
}

fn blocks(kind: LimitKind, value: Option<f64>, size: &TruckSize) -> bool {
    let over = |mine: f64| value.is_some_and(|limit| mine > limit);
    match kind {
        LimitKind::Height => over(size.height_m),
        LimitKind::Width => over(size.width_m),
        LimitKind::Length => over(size.length_m),
        LimitKind::Weight => over(size.weight_t),
        LimitKind::AxleLoad => over(size.axle_load_t),
        LimitKind::NoTrucks => true,
        LimitKind::NoHazmat => size.hazmat,
        LimitKind::UnknownHeight => false,
    }
}

pub fn check<'a>(restrictions: impl IntoIterator<Item = &'a Restriction>, route: &[(f64, f64)], size: &TruckSize) -> TruckCheck {
    let mut result = TruckCheck::default();
    if route.len() < 2 {
        return result;
    }
    let line = Line::new(route.to_vec());
    let mut seen = HashSet::new();
    let mut under: Vec<f64> = Vec::new();
    let lower = |was: &mut Option<f64>, value: Option<f64>| {
        *was = match (*was, value) {
            (Some(a), Some(b)) => Some(a.min(b)),
            (a, b) => a.or(b),
        }
    };
    for r in restrictions {
        let near = r.shape.iter().any(|p| {
            let (row, column) = square(p[0], p[1]);
            (row - 1..=row + 1).any(|a| (column - 1..=column + 1).any(|b| line.squares.contains_key(&(a, b))))
        });
        if !near || !seen.insert(r.id.as_str()) {
            continue;
        }
        let Some((along, at)) = line.follows(&r.shape) else { continue };
        match r.kind {
            LimitKind::UnknownHeight => under.push(along),
            kind => {
                if !r.conditional {
                    match kind {
                        LimitKind::Height => lower(&mut result.lowest_height, r.value),
                        LimitKind::Weight => lower(&mut result.lowest_weight, r.value),
                        _ => {}
                    }
                }
                result.hits.push(TruckHit {
                    id: r.id.clone(),
                    kind,
                    value: r.value,
                    conditional: r.conditional,
                    blocks: blocks(kind, r.value, size),
                    at: Geo { lat: at.0, lon: at.1 },
                    along,
                    bearing: line.heading(along),
                });
            }
        }
    }
    result.hits.sort_by(|a, b| a.along.total_cmp(&b.along));
    // Two bridges side by side over a road are one underpass to the driver.
    under.sort_by(f64::total_cmp);
    under.dedup_by(|later, first| *later - *first < 40.0);
    result.unknown_heights = under.len() as u32;
    result
}

/// Pieces of one kind this close along a road are one thing to the driver.
const SAME_RUN_METRES: f64 = 300.0;
/// Without a route, limits are looked for this far around.
const AROUND_METRES: f64 = 3_000.0;

fn wire(kind: LimitKind) -> &'static str {
    match kind {
        LimitKind::Height | LimitKind::UnknownHeight => "low_bridge",
        LimitKind::Weight | LimitKind::AxleLoad => "weight_limit",
        LimitKind::Width => "width_limit",
        LimitKind::Length => "length_limit",
        LimitKind::NoTrucks => "no_trucks",
        LimitKind::NoHazmat => "no_hazmat",
    }
}

/// The limits this vehicle does not meet, for the warnings to watch. With a route, those on it; without, those nearby,
/// each facing into its stretch so that the road over a low bridge is not taken for the road under it.
pub fn spots<'a>(restrictions: impl IntoIterator<Item = &'a Restriction> + Clone, route: Option<&[(f64, f64)]>, at: (f64, f64), size: &TruckSize) -> Vec<Spot> {
    let spot = |id: &str, kind, value, p: (f64, f64), heading| Spot {
        id: format!("nt{id}"),
        kind: String::from(wire(kind)),
        at: Geo { lat: p.0, lon: p.1 },
        bearing: Some(heading),
        road: None,
        confirmed: true,
        limit: None,
        size: value,
        brand: None,
    };
    if let Some(route) = route {
        let hits = check(restrictions, route, size).hits;
        // A street is mapped in many pieces: one warning for a run of them.
        let mut last: HashMap<&str, f64> = HashMap::new();
        let mut kept = Vec::new();
        for h in hits.into_iter().filter(|h| h.blocks) {
            if last.insert(wire(h.kind), h.along).is_none_or(|before| h.along - before > SAME_RUN_METRES) {
                kept.push(spot(&h.id, h.kind, h.value, (h.at.lat, h.at.lon), h.bearing));
            }
        }
        return kept;
    }
    let away = |p: &[f64; 2]| metres(at.0, at.1, p[0], p[1]);
    let mut near: Vec<(f64, Spot)> = restrictions
        .into_iter()
        .filter(|r| blocks(r.kind, r.value, size) && r.shape.len() > 1)
        .filter_map(|r| {
            let (first, last) = (r.shape.first()?, r.shape.last()?);
            // Entered from whichever end is nearer.
            let (end, next) = if away(first) <= away(last) {
                (first, &r.shape[1])
            } else {
                (last, &r.shape[r.shape.len() - 2])
            };
            let end_at = (end[0], end[1]);
            let heading = bearing(end_at, (next[0], next[1]));
            (away(end) <= AROUND_METRES).then(|| (away(end), spot(&r.id, r.kind, r.value, end_at, heading)))
        })
        .collect();
    // Nearest first: the engine asks the router about one thing at a time, in this order.
    near.sort_by(|a, b| a.0.total_cmp(&b.0));
    // A street is mapped in many pieces: each run of them is warned of once, at its near end.
    let mut runs: Vec<(Spot, Vec<Geo>)> = Vec::new();
    for (_, found) in near {
        let joins = |(kept, ends): &(Spot, Vec<Geo>)| {
            kept.kind == found.kind
                && kept.bearing.zip(found.bearing).is_some_and(|(a, b)| turn(a, b) < 45.0)
                && ends.iter().any(|e| metres(e.lat, e.lon, found.at.lat, found.at.lon) < SAME_RUN_METRES)
        };
        match runs.iter_mut().find(|run| joins(run)) {
            Some(run) => run.1.push(found.at),
            None => {
                let at = found.at;
                runs.push((found, vec![at]));
            }
        }
    }
    runs.into_iter().map(|run| run.0).collect()
}

/// The limits fetched so far, parsed once: the node's answers are large and asked about every few seconds.
#[derive(uniffi::Object, Default)]
pub struct TruckIndex {
    all: Mutex<BTreeMap<String, Restriction>>,
}

fn points(route: &[Geo]) -> Vec<(f64, f64)> {
    route.iter().map(|p| (p.lat, p.lon)).collect()
}

#[uniffi::export]
impl TruckIndex {
    #[uniffi::constructor]
    pub fn new() -> Self {
        Self::default()
    }

    /// Takes in one answer of the node, a JSON list; false if it was not one.
    pub fn add(&self, answer: String) -> bool {
        let Ok(found) = serde_json::from_str::<Vec<Restriction>>(&answer) else { return false };
        let mut all = self.all.lock().unwrap();
        for r in found {
            all.insert(r.id.clone(), r);
        }
        true
    }

    /// The limits along a line, for this vehicle.
    pub fn check(&self, route: Vec<Geo>, size: TruckSize) -> TruckCheck {
        check(self.all.lock().unwrap().values(), &points(&route), &size)
    }

    /// What the warnings are to watch.
    pub fn spots(&self, route: Option<Vec<Geo>>, at: Geo, size: TruckSize) -> Vec<Spot> {
        let route = route.map(|r| points(&r));
        spots(self.all.lock().unwrap().values(), route.as_deref(), (at.lat, at.lon), &size)
    }
}

/// The cells a route passes through, in order: what to ask the node for.
#[uniffi::export]
pub fn cells_along(route: Vec<Geo>) -> Vec<String> {
    let mut seen = HashSet::new();
    let mut cells = Vec::new();
    for pair in route.windows(2) {
        let steps = (metres(pair[0].lat, pair[0].lon, pair[1].lat, pair[1].lon) / 2_000.0).ceil().max(1.0) as usize;
        for step in 0..=steps {
            let t = step as f64 / steps as f64;
            let cell =
                cell_of(pair[0].lat + (pair[1].lat - pair[0].lat) * t, pair[0].lon + (pair[1].lon - pair[0].lon) * t);
            if seen.insert(cell.clone()) {
                cells.push(cell);
            }
        }
    }
    cells
}

// ---- Poland's periodic ban on lorries over 12 t: rozporządzenie of 31 July 2007, § 2 (Dz.U. 2023 poz. 2423). ----

/// Days since 1 January 1970.
fn days(year: i32, month: u32, day: u32) -> i64 {
    let y = i64::from(year) - i64::from(month <= 2);
    let era = y.div_euclid(400);
    let of_era = y - era * 400;
    let m = i64::from(month);
    let of_year = (153 * (if m > 2 { m - 3 } else { m + 9 }) + 2) / 5 + i64::from(day) - 1;
    era * 146_097 + of_era * 365 + of_era / 4 - of_era / 100 + of_year - 719_468
}

/// 0 is Monday.
fn weekday(day: i64) -> i64 {
    (day + 3).rem_euclid(7)
}

fn easter(year: i32) -> i64 {
    let (a, b, c) = (year % 19, year / 100, year % 100);
    let h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30;
    let l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7;
    let m = (a + 11 * h + 22 * l) / 451;
    let n = h + l - 7 * m + 114;
    days(year, (n / 31) as u32, (n % 31 + 1) as u32)
}

/// The holidays of the ban's list, each with whether the evening before is banned too. The list is closed: 6 January
/// and 24 December, though free days, are not on it.
fn holidays(year: i32) -> [(i64, bool); 12] {
    let e = easter(year);
    [
        (days(year, 1, 1), false),
        (e, true),
        (e + 1, true),
        (days(year, 5, 1), true),
        (days(year, 5, 3), true),
        (e + 49, true),
        (e + 60, true),
        (days(year, 8, 15), true),
        (days(year, 11, 1), true),
        (days(year, 11, 11), true),
        (days(year, 12, 25), false),
        (days(year, 12, 26), false),
    ]
}

/// From the Friday the schools break up (the first after 20 June) to the last Sunday before they start again.
fn summer(year: i32) -> (i64, i64) {
    let june = days(year, 6, 21);
    let start = june + (4 - weekday(june)).rem_euclid(7);
    let first = days(year, 9, 1);
    let school = if weekday(first) >= 4 { first + 7 - weekday(first) } else { first };
    let end = school - 1 - weekday(school - 1 - 6).rem_euclid(7);
    (start, end)
}

/// The banned hours of one day, as minutes from midnight.
fn banned(day: i64, year: i32) -> Vec<(u32, u32)> {
    let mut hours = Vec::new();
    let list = holidays(year);
    let holiday = list.iter().any(|h| h.0 == day);
    if holiday {
        hours.push((8 * 60, 22 * 60));
    }
    if list.iter().any(|h| h.1 && h.0 == day + 1) {
        hours.push((18 * 60, 22 * 60));
    }
    let (start, end) = summer(year);
    // 15 August keeps its own, longer hours.
    if (start..=end).contains(&day) && day != days(year, 8, 15) {
        match weekday(day) {
            4 => hours.push((18 * 60, 22 * 60)),
            5 => hours.push((8 * 60, 14 * 60)),
            6 => hours.push((8 * 60, 22 * 60)),
            _ => {}
        }
    }
    hours
}

/// A banned time, in minutes counted from the midnight that starts the day asked about.
#[derive(Clone, Copy, Debug, PartialEq, uniffi::Record)]
pub struct TruckBan {
    pub from: u32,
    pub until: u32,
}

/// The first ban that touches the time from `minute` of this day to `for_minutes` later, in Polish local time. Only
/// for vehicles over 12 t, buses excepted; exempt loads are for the driver to know.
#[uniffi::export]
pub fn truck_ban(year: i32, month: u32, day: u32, minute: u32, for_minutes: u32) -> Option<TruckBan> {
    let first = days(year, month, day);
    let end = minute.saturating_add(for_minutes);
    for offset in 0..=(end / 1440).min(30) {
        let today = first + i64::from(offset);
        // The year of the day looked at, for trips over New Year.
        let year = if today >= days(year + 1, 1, 1) { year + 1 } else { year };
        let mut hours = banned(today, year);
        hours.sort_unstable();
        let base = offset * 1440;
        for (i, &(from, until)) in hours.iter().enumerate() {
            let until = hours[i + 1..].iter().fold(until, |u, &(f, t)| if f <= u { u.max(t) } else { u });
            if base + until > minute && base + from <= end {
                return Some(TruckBan { from: base + from, until: base + until });
            }
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn size() -> TruckSize {
        TruckSize { height_m: 4.0, width_m: 2.55, length_m: 16.5, weight_t: 40.0, axle_load_t: 11.5, hazmat: false }
    }

    fn limit(id: &str, kind: LimitKind, value: Option<f64>, shape: &[(f64, f64)]) -> Restriction {
        let shape = shape.iter().map(|p| [p.0, p.1]).collect();
        Restriction { id: id.into(), kind, value, conditional: false, shape }
    }

    #[test]
    fn only_the_limits_on_the_road_driven_count() {
        // North along a road, about 2 km.
        let route = [(52.0, 21.0), (52.018, 21.0)];
        let found = check(
            &[
                limit("on", LimitKind::Height, Some(3.5), &[(52.009, 21.0), (52.0095, 21.0)]),
                // The road on the bridge above crosses at right angles.
                limit("over", LimitKind::Weight, Some(3.5), &[(52.01, 20.9995), (52.01, 21.0005)]),
                // A service road alongside, 40 m off.
                limit("beside", LimitKind::Height, Some(2.0), &[(52.012, 21.0006), (52.0125, 21.0006)]),
                // A side road that leaves at a shallow angle.
                limit("off", LimitKind::NoTrucks, None, &[(52.013, 21.0), (52.016, 21.0012)]),
                limit("u1", LimitKind::UnknownHeight, None, &[(52.014, 21.0), (52.0141, 21.0)]),
                limit("u2", LimitKind::UnknownHeight, None, &[(52.0142, 21.0), (52.0143, 21.0)]),
                limit("wide", LimitKind::Weight, Some(42.0), &[(52.003, 21.0), (52.004, 21.0)]),
            ],
            &route,
            &size(),
        );
        let ids: Vec<_> = found.hits.iter().map(|h| (h.id.as_str(), h.blocks)).collect();
        assert_eq!(ids, [("wide", false), ("on", true)]);
        assert!((990.0..1_020.0).contains(&found.hits[1].along), "{}", found.hits[1].along);
        assert_eq!((found.lowest_height, found.lowest_weight, found.unknown_heights), (Some(3.5), Some(42.0), 1));
    }

    #[test]
    fn warns_of_what_the_vehicle_does_not_meet() {
        let limits = [
            limit("low", LimitKind::Height, Some(3.5), &[(52.01, 21.0), (52.0101, 21.0)]),
            limit("high", LimitKind::Height, Some(4.5), &[(52.012, 21.0), (52.0121, 21.0)]),
        ];
        let route = [(52.0, 21.0), (52.02, 21.0)];
        let on = spots(&limits, Some(&route), (52.0, 21.0), &size());
        assert_eq!((on.len(), on[0].kind.as_str(), on[0].size), (1, "low_bridge", Some(3.5)));
        let near = spots(&limits, None, (52.0, 21.0), &size());
        assert_eq!(near.len(), 1);
        assert!(near[0].bearing.unwrap() < 1.0, "entered from the south, heading north");

        // A street in pieces is one warning, at the near end.
        let pieces: Vec<_> = (0..5)
            .map(|i| {
                let from = 52.01 + f64::from(i) * 0.001;
                limit(&format!("p{i}"), LimitKind::Height, Some(3.5), &[(from, 21.0), (from + 0.001, 21.0)])
            })
            .collect();
        assert_eq!(spots(&pieces, Some(&route), (52.0, 21.0), &size()).len(), 1);
        let near = spots(&pieces, None, (52.0, 21.0), &size());
        assert_eq!((near.len(), near[0].at.lat), (1, 52.01));
    }

    fn ban(y: i32, m: u32, d: u32, h: u32) -> Option<(u32, u32)> {
        truck_ban(y, m, d, h * 60, 0).map(|b| (b.from / 60, b.until / 60))
    }

    #[test]
    fn the_calendar_follows_the_regulation() {
        // New Year: the day, but no evening before it.
        assert_eq!(ban(2027, 1, 1, 9), Some((8, 22)));
        assert_eq!(ban(2026, 12, 31, 19), None);
        assert_eq!(ban(2026, 12, 24, 19), None);
        // Easter 2027 is 28 March: its eve, both days, and Corpus Christi on 27 May.
        assert_eq!(ban(2027, 3, 27, 19), Some((18, 22)));
        assert_eq!(ban(2027, 3, 29, 9), Some((8, 22)));
        assert_eq!(ban(2027, 5, 27, 9), Some((8, 22)));
        // Summer 2027: from Friday 25 June to Sunday 29 August.
        assert_eq!(ban(2027, 6, 18, 19), None);
        assert_eq!(ban(2027, 6, 25, 19), Some((18, 22)));
        assert_eq!(ban(2027, 7, 3, 9), Some((8, 14)));
        assert_eq!(ban(2027, 8, 29, 9), Some((8, 22)));
        assert_eq!(ban(2027, 9, 3, 19), None);
        // An ordinary winter Sunday is free.
        assert_eq!(ban(2027, 2, 7, 12), None);
        // 15 August on a Saturday keeps the longer hours.
        assert_eq!(ban(2026, 8, 15, 15), Some((8, 22)));
    }

    #[test]
    fn a_trip_running_into_a_ban_is_told_of_it() {
        // Thursday 24 June 2027 at 20:00, for a day: into Friday evening.
        assert_eq!(truck_ban(2027, 6, 24, 20 * 60, 24 * 60), Some(TruckBan { from: 1440 + 18 * 60, until: 1440 + 22 * 60 }));
        assert_eq!(truck_ban(2027, 6, 24, 20 * 60, 60), None);
    }
}

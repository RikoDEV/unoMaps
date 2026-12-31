//! What this driver should be told about the road ahead. In the core so that Android and, later, iOS behave the same.
//!
//! The app feeds positions in and shows what comes out. The engine does no input or output of its own: where it needs
//! the router's word on whether a thing is on this road, it hands the app a request and takes the answer back.

use std::collections::{HashMap, HashSet};
use std::sync::Mutex;

use serde_json::{Value, json};

use crate::geo::{metres, turn};
use crate::message::CarBrand;
use crate::geo::polyline_decode;
use crate::message::{Group, Kind, road_key};
use crate::section::{SectionEvent, SectionRun, SectionView};

#[derive(Clone, Copy, Debug, PartialEq, uniffi::Record)]
pub struct Geo {
    pub lat: f64,
    pub lon: f64,
}

/// What a driver can switch off, one by one.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum Category {
    Police,
    Camera,
    Crash,
    Hazard,
    Works,
    Jam,
    Drone,
    /// Limits and troubles that concern lorries only.
    Truck,
}

/// One thing that may need warning of.
#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct Spot {
    /// A marker's id is what a vote refers to; a camera's from the map starts with "n".
    pub id: String,
    /// The wire name of a report kind, or "camera" or "red_light".
    pub kind: String,
    pub at: Geo,
    /// The direction of travel it applies to; none for both.
    pub bearing: Option<f64>,
    /// `road_key` of the road's name.
    pub road: Option<String>,
    pub confirmed: bool,
    pub limit: Option<u32>,
    /// Metres or tonnes, for a lorry limit; the radius of a declared drone flight.
    #[uniffi(default = None)]
    pub size: Option<f64>,
    /// The make of an unmarked police car.
    #[uniffi(default = None)]
    pub brand: Option<CarBrand>,
}

#[uniffi::export]
pub fn category_of(kind: String) -> Category {
    if matches!(
        kind.as_str(),
        "low_bridge" | "weight_limit" | "width_limit" | "length_limit" | "no_trucks" | "no_hazmat" | "parking_full" | "inspection"
    ) {
        Category::Truck
    } else if kind.starts_with("police") {
        Category::Police
    } else if kind.ends_with("camera") || kind == "red_light" {
        Category::Camera
    } else if kind.starts_with("crash") {
        Category::Crash
    } else if kind == "lane_blocked" || kind == "road_closed" {
        Category::Works
    } else if kind == "jam" || kind == "standstill" {
        Category::Jam
    } else if kind.starts_with("drone") {
        Category::Drone
    } else {
        Category::Hazard
    }
}

/// A report people can say is still there or gone, not a camera from the map.
fn votable(spot: &Spot) -> bool {
    !spot.id.starts_with('n')
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct Section {
    pub id: String,
    pub limit: Option<u32>,
    /// Metres along the road.
    pub length: f64,
    pub shape: Vec<Geo>,
}

/// Where the car is and where it is going.
/// A stretch of the route and the name of its road.
#[derive(Clone, Debug, uniffi::Record)]
pub struct Named {
    pub name: String,
    pub line: Vec<Geo>,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct Fix {
    pub at: Geo,
    pub course: f64,
    /// km/h.
    pub speed: Option<u32>,
    /// The road's name, if known.
    pub road: Option<String>,
    pub motorway: bool,
    /// Metres.
    pub accuracy: f64,
    /// The rest of the route; none without one.
    pub route: Option<Vec<Geo>>,
    pub time_ms: u64,
    /// The named roads along the route, to tell a road alongside from the other carriageway.
    pub named: Vec<Named>,
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct AlertSettings {
    /// Kinds of thing the driver does not want to hear about. They stay on the map.
    pub off: Vec<Category>,
    /// The three stages of a warning, in metres along the road: from where it is shown as coming, from where it is said
    /// and put on its card, and where it sounds again. At speed the last two come earlier.
    pub coming_m: u32,
    pub near_m: u32,
    pub close_m: u32,
    /// Also show the warning after the current one.
    pub show_next: bool,
    /// The vehicle is held to lower limits (trailers and trucks).
    pub heavy: bool,
    /// Also warn of speed cameras that watch the traffic coming the other way.
    pub cameras_both: bool,
}

impl Default for AlertSettings {
    fn default() -> Self {
        AlertSettings {
            off: Vec::new(),
            coming_m: 2_000,
            near_m: 500,
            close_m: 200,
            show_next: false,
            heavy: false,
            cameras_both: false,
        }
    }
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct Warning {
    pub spot: Spot,
    /// Metres along the road.
    pub distance: f64,
    /// On the other carriageway, facing the other way.
    pub other_side: bool,
    /// Which road this is on, or whether the car will take it, is not yet known: chime, but say nothing.
    pub uncertain: bool,
}

/// What to ask the router, to learn whether a thing is on the way ahead.
#[derive(Clone, Debug, uniffi::Record)]
pub struct RouteCheck {
    pub id: String,
    pub request: String,
    /// The straight distance when asked.
    pub straight: f64,
    /// The thing asked about.
    pub at: Geo,
    pub category: Category,
    /// It is a camera for the other direction, so it may stand across the road.
    pub other_side: bool,
}

#[derive(Clone, Debug, Default, uniffi::Record)]
pub struct Outcome {
    pub warning: Option<Warning>,
    pub next: Option<Warning>,
    /// The nearest thing within reach, however far, also one past a split that may not be taken: to be shown quietly.
    pub coming: Option<Warning>,
    /// Sound this now: it is new, or has just become certain enough to say.
    pub announce: Option<Warning>,
    /// A thing already told of is now close: a second, wordless sound, once.
    pub close: Option<Warning>,
    /// Just gone past: was it there?
    pub passed: Option<Spot>,
    pub section: Option<SectionView>,
    pub events: Vec<SectionEvent>,
    /// Ask the router this and give the answer to `checked`.
    pub check: Option<RouteCheck>,
}

/// Poorer than this and two roads side by side cannot be told apart.
const UNCERTAIN_METRES: f64 = 25.0;
/// A thing this near one already spoken of, of the same kind, is the same thing under a new id.
const SAME_METRES: f64 = 300.0;
/// The second sound is left out when the first came less than this before it.
const CLOSE_AFTER_MS: u64 = 5_000;

/// Where a point falls on a line: how far along it, how far off it, and which way the line runs there.
#[derive(Clone, Copy, Debug)]
pub(crate) struct On {
    pub along: f64,
    pub off: f64,
    pub bearing: f64,
    /// The point is to the left of the line's direction: where the other carriageway is, driving on the right.
    pub left: bool,
}

pub(crate) fn heading(from: Geo, to: Geo) -> f64 {
    let east = (to.lon - from.lon) * from.lat.to_radians().cos();
    east.atan2(to.lat - from.lat).to_degrees().rem_euclid(360.0)
}

pub(crate) fn distance(a: Geo, b: Geo) -> f64 {
    metres(a.lat, a.lon, b.lat, b.lon)
}

/// Where a point falls on each piece of a line.
fn falls(line: &[Geo], point: Geo) -> impl Iterator<Item = On> + '_ {
    let mut before = 0.0;
    let east = 111_320.0 * point.lat.to_radians().cos();
    line.windows(2).filter_map(move |pair| {
        let (a, b) = (pair[0], pair[1]);
        // Flat enough over one segment.
        let (ax, ay) = ((a.lon - point.lon) * east, (a.lat - point.lat) * 111_320.0);
        let (bx, by) = ((b.lon - point.lon) * east, (b.lat - point.lat) * 111_320.0);
        let (dx, dy) = (bx - ax, by - ay);
        let length = dx.hypot(dy);
        if length <= 0.0 {
            return None;
        }
        let t = (-(ax * dx + ay * dy) / (length * length)).clamp(0.0, 1.0);
        let off = (ax + t * dx).hypot(ay + t * dy);
        let on = On { along: before + t * length, off, bearing: heading(a, b), left: dy * ax - dx * ay > 0.0 };
        before += length;
        Some(on)
    })
}

pub(crate) fn project(line: &[Geo], point: Geo) -> Option<On> {
    falls(line, point).min_by(|a, b| a.off.total_cmp(&b.off))
}

/// Every time a line goes by a point, in order, that is about as near to it as the nearest: a route can come back along
/// the road it went out on, or cross itself.
fn passes(line: &[Geo], point: Geo) -> Vec<On> {
    let Some(nearest) = project(line, point) else { return Vec::new() };
    let mut found: Vec<On> = Vec::new();
    let mut going_by = false;
    for on in falls(line, point) {
        let by = on.off <= nearest.off + SAME_PASS;
        match found.last_mut() {
            // Turning round on the spot is another time by, though the line never went away.
            Some(last) if by && going_by && turn(last.bearing, on.bearing) <= 90.0 => {
                if on.off < last.off {
                    *last = on;
                }
            }
            _ if by => found.push(on),
            _ => {}
        }
        going_by = by;
    }
    found
}

/// Whether it is a speed camera for the traffic coming the other way, where the road runs `way`. One for a red light
/// says nothing to those it does not watch.
fn camera_opposite(spot: &Spot, way: f64) -> bool {
    category_of(spot.kind.clone()) == Category::Camera
        && spot.kind != "red_light"
        && spot.bearing.is_some_and(|b| turn(b, way) > 120.0)
}

/// How far ahead along the route a thing is and whether it is for the other direction, or none if the driver will not
/// meet it. Cameras for the other direction count only with `both`.
fn on_route(route: &[Geo], named: &[Named], car: Geo, course: f64, spot: &Spot, both: bool) -> Option<(f64, bool)> {
    // Of two times the route goes by the car, the one going its way.
    let here = passes(route, car).into_iter().find(|on| turn(on.bearing, course) <= 60.0).or_else(|| project(route, car))?;
    passes(route, spot.at)
        .into_iter()
        .find(|there| there.along > here.along && meets(there, named, spot, both))
        .map(|there| (there.along - here.along, spot.bearing.is_some_and(|b| turn(b, there.bearing) > 120.0)))
}

/// Whether a thing is on the route's road, and for this direction, where the route goes by it.
fn meets(there: &On, named: &[Named], spot: &Spot, both: bool) -> bool {
    if both && camera_opposite(spot, there.bearing) {
        return there.off <= ON_ROAD_POLICE && there.ours();
    }
    if category_of(spot.kind.clone()) != Category::Police {
        return there.off <= ON_ROAD && spot.bearing.is_none_or(|b| turn(b, there.bearing) <= 60.0);
    }
    // Police on the other carriageway count, so they are allowed further from the line.
    there.off <= ON_ROAD_POLICE
        && there.ours()
        // Further out than one's own carriageway, a road of another name is another road.
        && !(there.off > OWN_POLICE && spot.road.as_ref().is_some_and(|road| other_name(named, spot.at, road)))
        // Police facing across the route stand on a crossing road, or on the bridge over it.
        && !spot.bearing.is_some_and(|b| (60.0..=120.0).contains(&turn(b, there.bearing)))
}

impl On {
    /// Whether police this far to the side can be on one's own road: close by, or across on the other carriageway.
    /// Off to the right it is a slip road, a service road or another road alongside.
    fn ours(&self) -> bool {
        self.off <= OWN_POLICE || self.left
    }
}

/// Whether the route's road nearest to `at` is known by a name other than the one behind `road`.
fn other_name(named: &[Named], at: Geo, road: &str) -> bool {
    named
        .iter()
        .filter_map(|n| Some((project(&n.line, at)?.off, &n.name)))
        .min_by(|a, b| a.0.total_cmp(&b.0))
        .is_some_and(|(off, name)| off <= ON_ROAD_POLICE && road_key(name) != road)
}

/// Without a route: whether it is in front at all, and worth asking the router about.
fn in_front(car: Geo, course: f64, spot: &Spot, within: f64, both: bool) -> bool {
    let away = distance(car, spot.at);
    let category = category_of(spot.kind.clone());
    if away > within {
        return false;
    }
    if category == Category::Drone {
        return true;
    }
    if turn(heading(car, spot.at), course) > if away < 100.0 || away > 500.0 { 70.0 } else { 45.0 } {
        return false;
    }
    category == Category::Police
        || both && camera_opposite(spot, course)
        || spot.bearing.is_none_or(|b| turn(b, course) <= if away > 500.0 { 140.0 } else { 60.0 })
}

/// Two times a route goes by a point count alike if one is no more than this much further off.
const SAME_PASS: f64 = 15.0;
/// A thing this near the road ahead is on it.
const ON_ROAD: f64 = 35.0;
/// Police watch both carriageways.
const ON_ROAD_POLICE: f64 = 60.0;
/// Police this near the line are on it, whichever side. Reports are placed on their road, so this can be tight.
const OWN_POLICE: f64 = 20.0;
/// How far past a thing the router is asked to go, so that the way goes by it rather than ends at it.
const BEYOND: f64 = 200.0;
// With no router to ask, a thing is taken to be on the road only if it is nearly dead ahead: at most this far off the
// line the car is heading along, facing no further than this from its course, and no further away than this. A road
// alongside is mostly further off; bends lose some warnings, which is the price of having no map of roads.
const DEAD_AHEAD_OFF: f64 = 30.0;
const DEAD_AHEAD_TURN: f64 = 30.0;
const DEAD_AHEAD: f64 = 600.0;

/// Whether the router's way ahead passes by the thing before its first turn, and not much farther off than a straight
/// line. A parallel road stays too far to the side; a flyover, a side street or a road behind need a turn first.
/// Returns the distance along the road.
fn carries_on(answer: &str, spot: Geo, straight: f64, within: f64) -> Way {
    way_to(answer, spot, straight, within).unwrap_or_default()
}

fn way_to(answer: &str, spot: Geo, straight: f64, within: f64) -> Option<Way> {
    let answer: Value = serde_json::from_str(answer).ok()?;
    let leg = &answer["trip"]["legs"][0];
    let shape: Vec<Geo> = polyline_decode(leg["shape"].as_str()?).into_iter().map(|(lat, lon)| Geo { lat, lon }).collect();
    let moves = leg["maneuvers"].as_array()?;
    // Past the start, only "becomes", "continue", "stay straight" and "merge" leave the road as it is.
    // So do a roundabout, a bend or a "keep" that ends on a street of the name being driven.
    let names = |m: &Value| -> Vec<String> {
        m["street_names"].as_array().into_iter().flatten().filter_map(|n| n.as_str().map(String::from)).collect()
    };
    let mut road = moves.first().map(names).unwrap_or_default();
    let mut leaving = None;
    let mut i = 1;
    while i < moves.len() {
        let kind = moves[i]["type"].as_u64();
        // Into a roundabout and out of it are one move.
        let out = if kind == Some(26) && moves.get(i + 1).is_some_and(|m| m["type"].as_u64() == Some(27)) { i + 1 } else { i };
        let after = names(&moves[out]);
        let same = after.iter().any(|n| road.contains(n));
        // Straight across a roundabout, whatever the street is called on the far side.
        let straight_over = out > i
            && moves[i]["bearing_before"].as_f64().zip(moves[out]["bearing_after"].as_f64()).is_some_and(|(a, b)| turn(a, b) <= 30.0);
        let carried = matches!(kind, Some(7 | 8 | 17 | 22 | 25))
            || straight_over
            || same && (out > i || matches!(kind, Some(9 | 16 | 23 | 24)));
        if !carried {
            leaving = Some(&moves[i]);
            break;
        }
        if !after.is_empty() {
            road = after;
        }
        i = out + 1;
    }
    let end = leaving
        .and_then(|m| m["begin_shape_index"].as_u64())
        .map_or(shape.len(), |i| (i as usize + 1).min(shape.len()));
    let passes = |line: &[Geo]| {
        let by = project(line, spot)?;
        // A wider reach is for police, and only towards the other carriageway.
        let beside = within > ON_ROAD && !by.ours();
        (by.off <= within && !beside && by.along <= straight * 1.2 + 60.0).then_some(by.along)
    };
    if let Some(along) = passes(&shape[..end]) {
        return Some(Way::On(along));
    }
    // Slight turns, ramps, exits and "keep left or right" are splits one may go either way at; a sharp or square
    // turn is another road, which is not warned of until the car is on it.
    let split = leaving.is_some_and(|m| matches!(m["type"].as_u64(), Some(9 | 16 | 18..=21 | 23 | 24)));
    Some(match passes(&shape) {
        Some(along) if split => Way::Branch(along),
        _ => Way::Off,
    })
}

/// How close a thing on a branch must be before it can no longer wait for the branch to be taken.
fn late(speed: Option<u32>) -> f64 {
    (f64::from(speed.unwrap_or(0)) / 3.6 * 10.0).max(150.0)
}

/// How near a thing is when it is warned of, out loud and on its card: as far as asked, or this many seconds away at
/// speed. Further off it is only shown as coming.
fn near(speed: Option<u32>, metres: u32) -> f64 {
    (f64::from(speed.unwrap_or(0)) / 3.6 * 20.0).max(f64::from(metres))
}

/// How near a thing sounds a second time, likewise.
fn close(speed: Option<u32>, metres: u32) -> f64 {
    (f64::from(speed.unwrap_or(0)) / 3.6 * 6.0).max(f64::from(metres))
}

fn ahead_of(from: Geo, course: f64, metres: f64) -> Geo {
    let angle = course.to_radians();
    let east = 111_320.0 * from.lat.to_radians().cos();
    Geo { lat: from.lat + metres * angle.cos() / 111_320.0, lon: from.lon + metres * angle.sin() / east }
}

/// Where the car was when the driver saw it, a couple of seconds before the tap.
#[uniffi::export]
pub fn moved_back(at: Geo, course: f64, speed: Option<u32>) -> Geo {
    let back = f64::from(speed.unwrap_or(0)) / 3.6 * 2.0;
    let angle = course.to_radians();
    let east = 111_320.0 * at.lat.to_radians().cos();
    Geo { lat: at.lat - back * angle.cos() / 111_320.0, lon: at.lon - back * angle.sin() / east }
}

/// Reports this close are taken to be the same event, so a tap confirms rather than reports again. The same rules as
/// the node merges by: the same sort of thing, on the same road, and for all but police the same way.
#[uniffi::export]
pub fn same_event_spot(spot: Spot, kind: Kind, at: Geo, bearing: Option<f64>, road: Option<String>) -> bool {
    let Ok(there) = serde_json::from_value::<Kind>(Value::String(spot.kind.clone())) else { return false };
    let group = kind.group();
    let reach = match group {
        Group::Hazard(_) => 150.0,
        Group::Drone | Group::Jam => 500.0,
        _ if kind == Kind::PoliceUnmarked => 1_000.0,
        _ => 300.0,
    };
    let opposite = matches!((spot.bearing, bearing), (Some(a), Some(b)) if turn(a, b) > 60.0);
    votable(&spot)
        // A report near what a plugin brought is still a report of its own: there is nothing on the nodes to vote on.
        && !spot.id.starts_with(crate::outside::PREFIX)
        && there.group() == group
        && (there == Kind::PoliceUnmarked) == (kind == Kind::PoliceUnmarked)
        && distance(spot.at, at) <= reach
        && !matches!((&road, &spot.road), (Some(a), Some(b)) if a != b)
        && (matches!(group, Group::Police | Group::Drone) || !opposite)
}

/// The router's word is asked for again every 20 s while a thing is in front. Older than this, the car has been elsewhere.
const FORGOTTEN_MS: u64 = 60_000;

struct Verdict {
    asked_ms: u64,
    /// Where the car was then, which is where `way` is measured from.
    from: Geo,
    /// Where the router says it is.
    way: Way,
}

impl Verdict {
    /// How far a thing still is by the road, which was `along` when asked. Never nearer than the straight line, wherever
    /// the car has been since. Right on top of it the router's answer goes odd, and the straight line does.
    fn left(&self, along: f64, car: Geo, straight: f64) -> f64 {
        if straight < 150.0 { straight } else { (along - distance(self.from, car)).max(straight) }
    }
}

/// Whether a thing lies nearly straight on and, where its facing is known, faces the way the car goes, or right against
/// it where `either` will do.
fn dead_ahead(car: Geo, course: f64, spot: &Spot, either: bool) -> bool {
    let straight = distance(car, spot.at);
    let line = ahead_of(car, course, straight);
    let faces = spot.bearing.is_none_or(|b| {
        let off = turn(b, course);
        off <= DEAD_AHEAD_TURN || either && off >= 180.0 - DEAD_AHEAD_TURN
    });
    straight <= DEAD_AHEAD && distance(line, spot.at) <= DEAD_AHEAD_OFF && faces
}

/// What the way ahead has to do with a thing.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub(crate) enum Way {
    /// On the road carried straight on, this far along it.
    On(f64),
    /// Past a split that may or may not be taken, this far along that branch.
    Branch(f64),
    #[default]
    Off,
    /// No router could be asked: only the lie of the thing can say, and only roughly.
    Unanswered,
}

/// What has been sounded, by its sort and place, so that a merge changing an id does not repeat it.
struct Spoken {
    sort: String,
    at: Geo,
    time_ms: u64,
    /// The second sound has been made, or came too soon after the first to be worth making.
    closed: bool,
}

#[derive(Default)]
struct State {
    settings: AlertSettings,
    spots: Vec<Spot>,
    sections: Vec<Section>,
    checked: HashMap<String, Verdict>,
    /// Asked and not yet answered: id, when and from where.
    pending: Option<(String, u64, Geo)>,
    spoken: Vec<Spoken>,
    /// Chimed while the position was vague, still to be said.
    chimed: HashSet<String>,
    muted: HashSet<String>,
    tracked: Option<Warning>,
    asked_about: HashSet<String>,
    road: Option<String>,
    run: SectionRun,
    last: Option<Fix>,
}

impl State {
    /// Metres to the thing, whether it is only maybe on the way, whether that is too unsure yet to warn of, and whether
    /// it is for the other direction.
    fn distance_to(
        &mut self, spot: &Spot, fix: &Fix, within: f64, check: &mut Option<RouteCheck>,
    ) -> Option<(f64, bool, bool, bool)> {
        let category = category_of(spot.kind.clone());
        let both = self.settings.cameras_both;
        // Drones are not tied to a road.
        if category == Category::Drone {
            // A declared flight is an area, so its edge is what is approached.
            return Some(((distance(fix.at, spot.at) - spot.size.unwrap_or(0.0)).max(0.0), false, false, false));
        }
        if let Some(route) = &fix.route {
            return on_route(route, &fix.named, fix.at, fix.course, spot, both).map(|(along, other)| (along, false, false, other));
        }
        if !in_front(fix.at, fix.course, spot, within, both) {
            return None;
        }
        let across = both && camera_opposite(spot, fix.course);
        // A camera let in here from afar though it faces away is past a bend, unless asked for as one for the others.
        let other = across || category != Category::Camera && spot.bearing.is_some_and(|b| turn(b, fix.course) > 120.0);
        let straight = distance(fix.at, spot.at);
        // Police on this same road, either way: the other carriageway needs a turn to reach, yet counts.
        if category == Category::Police && spot.road.is_some() && spot.road == fix.road.as_ref().map(|r| road_key(r)) {
            return Some((straight, false, false, other));
        }
        if self.checked.get(&spot.id).is_some_and(|v| fix.time_ms.saturating_sub(v.asked_ms) > FORGOTTEN_MS) {
            self.checked.remove(&spot.id);
        }
        let verdict = self.checked.get(&spot.id);
        // Near and not yet found on the road: the branch may have just been taken, so ask again soon.
        let stale = verdict.is_none_or(|v| {
            let patience = if !matches!(v.way, Way::On(_)) && straight < 500.0 { 4_000 } else { 20_000 };
            fix.time_ms.saturating_sub(v.asked_ms) > patience
        });
        let waiting = self.pending.as_ref().is_some_and(|(_, at, _)| fix.time_ms.saturating_sub(*at) < 8_000);
        if stale && !waiting && check.is_none() {
            // Past the thing the way it faces, which is how the road runs there, not how it runs under a car still
            // short of the bends. Police may face either way, so theirs says nothing.
            let faces = spot.bearing.map(|b| if across { (b + 180.0).rem_euclid(360.0) } else { b });
            let onward = faces.filter(|b| category != Category::Police && turn(*b, fix.course) <= 110.0);
            let beyond = ahead_of(spot.at, onward.unwrap_or(fix.course), BEYOND);
            let request = json!({
                "locations": [
                    { "lat": fix.at.lat, "lon": fix.at.lon, "heading": fix.course as i64, "heading_tolerance": 45 },
                    { "lat": beyond.lat, "lon": beyond.lon },
                ],
                "costing": "auto",
            });
            self.pending = Some((spot.id.clone(), fix.time_ms, fix.at));
            *check = Some(RouteCheck {
                id: spot.id.clone(),
                request: request.to_string(),
                straight,
                at: spot.at,
                category,
                other_side: across,
            });
        }
        let verdict = self.checked.get(&spot.id)?;
        match verdict.way {
            Way::On(along) => Some((verdict.left(along, fix.at, straight), false, false, other)),
            Way::Branch(along) => Some((verdict.left(along, fix.at, straight), true, straight > late(fix.speed), other)),
            // Unchecked, so never said as certain.
            Way::Unanswered => dead_ahead(fix.at, fix.course, spot, across || category == Category::Police)
                .then_some((straight, true, false, other)),
            Way::Off => None,
        }
    }

    fn on_fix(&mut self, fix: Fix) -> Outcome {
        let mut out = Outcome::default();
        // Turned onto another road: what was not on the way may be now.
        if fix.road != self.road {
            self.road = fix.road.clone();
            self.checked.retain(|_, v| matches!(v.way, Way::On(_)));
        }
        let within = f64::from(self.settings.coming_m);
        let spots = self.spots.clone();
        let mut ahead: Vec<Warning> = Vec::new();
        for spot in spots {
            if self.settings.off.contains(&category_of(spot.kind.clone())) || self.muted.contains(&spot.id) {
                continue;
            }
            let Some((away, maybe, later, other_side)) = self.distance_to(&spot, &fix, within, &mut out.check) else { continue };
            if away <= within {
                let warning = Warning {
                    other_side,
                    uncertain: maybe || fix.accuracy > UNCERTAIN_METRES,
                    distance: away,
                    spot,
                };
                if out.coming.as_ref().is_none_or(|nearest| away < nearest.distance) {
                    out.coming = Some(warning.clone());
                }
                if !later {
                    ahead.push(warning);
                }
            }
        }
        // A camera for the others must not stand in the way of a thing that concerns this driver.
        let camera_across = |w: &Warning| w.other_side && category_of(w.spot.kind.clone()) == Category::Camera;
        // Each stage is within the one before it.
        let near = near(fix.speed, self.settings.near_m).min(within);
        let rank = |w: &Warning| (w.distance > near, camera_across(w));
        ahead.sort_by(|a, b| rank(a).cmp(&rank(b)).then(a.distance.total_cmp(&b.distance)));

        // What was close and is now neither ahead nor far behind has been passed.
        if let Some(before) = &self.tracked
            && !ahead.iter().any(|w| w.spot.id == before.spot.id)
            && before.distance < 250.0
            && distance(fix.at, before.spot.at) < 250.0
            && votable(&before.spot)
            && !self.muted.contains(&before.spot.id)
            && self.asked_about.insert(before.spot.id.clone())
        {
            out.passed = Some(before.spot.clone());
        }

        out.warning = ahead.first().cloned().filter(|w| w.distance <= near);
        out.next = ahead.get(1).cloned().filter(|_| self.settings.show_next && out.warning.is_some());
        self.tracked = out.warning.clone();
        if let Some(warning) = &out.warning {
            // A stopped car beside a pothole already announced is news; a police report that changed subtype is not.
            let category = category_of(warning.spot.kind.clone());
            // Nor is a camera for this driver, by one for the others already told of. The other way round it is: the pair
            // at one place is told of once.
            let across = camera_across(warning);
            let sort = if across {
                "across".into()
            } else if matches!(category, Category::Hazard | Category::Truck) {
                warning.spot.kind.clone()
            } else {
                format!("{category:?}")
            };
            let same = |s: &Spoken| s.sort == sort || across && s.sort == format!("{:?}", Category::Camera);
            let spoken = self.spoken.iter_mut().find(|s| same(s) && distance(s.at, warning.spot.at) <= SAME_METRES);
            if let Some(spoken) = spoken {
                // Not where it is not sure that it is on the way at all.
                if !warning.uncertain && !spoken.closed && warning.distance <= close(fix.speed, self.settings.close_m).min(near) {
                    spoken.closed = true;
                    if fix.time_ms.saturating_sub(spoken.time_ms) >= CLOSE_AFTER_MS {
                        out.close = Some(warning.clone());
                    }
                }
            } else {
                if warning.uncertain {
                    if self.chimed.insert(warning.spot.id.clone()) {
                        out.announce = Some(warning.clone());
                    }
                } else {
                    self.spoken.push(Spoken { sort, at: warning.spot.at, time_ms: fix.time_ms, closed: false });
                    out.announce = Some(warning.clone());
                }
            }
        }

        if !self.settings.off.contains(&Category::Camera) {
            let (view, events) = self.run.update(&self.sections, &fix, self.settings.heavy);
            out.section = view;
            out.events = events;
        }
        self.last = Some(fix);
        out
    }
}

/// One drive's memory: what has been said, passed and muted, and the section being driven.
#[derive(uniffi::Object, Default)]
pub struct Alerts {
    state: Mutex<State>,
}

impl Alerts {
    fn with<T>(&self, act: impl FnOnce(&mut State) -> T) -> T {
        // A panic mid-update would leave at worst a stale warning: better that than no more warnings.
        act(&mut self.state.lock().unwrap_or_else(std::sync::PoisonError::into_inner))
    }
}

#[uniffi::export]
impl Alerts {
    #[uniffi::constructor]
    pub fn new() -> Self {
        Alerts::default()
    }

    pub fn set_settings(&self, settings: AlertSettings) {
        self.with(|s| s.settings = settings);
    }

    pub fn set_area(&self, spots: Vec<Spot>, sections: Vec<Section>) {
        self.with(|s| {
            s.spots = spots;
            s.sections = sections;
        });
    }

    pub fn on_fix(&self, fix: Fix) -> Outcome {
        self.with(|s| s.on_fix(fix))
    }

    /// Call every few seconds: with no position, as in a tunnel, a section goes on being estimated.
    pub fn tick(&self, time_ms: u64) -> Option<SectionView> {
        self.with(|s| {
            let speed = s.last.as_ref()?.speed;
            s.run.tick(time_ms, speed)
        })
    }

    /// The router's answer to a `RouteCheck`; none if it could not be asked.
    pub fn checked(&self, check: RouteCheck, answer: Option<String>) {
        let RouteCheck { id, straight, at, category, other_side, .. } = check;
        let within = if category == Category::Police || other_side { ON_ROAD_POLICE } else { ON_ROAD };
        self.with(|s| {
            let (asked_ms, from) = s.pending.take().filter(|p| p.0 == id).map_or_else(
                || s.last.as_ref().map_or((0, at), |f| (f.time_ms, f.at)),
                |p| (p.1, p.2),
            );
            let found = answer.map_or(Way::Unanswered, |a| carries_on(&a, at, straight, within));
            // Once on the road, close up it stays so.
            let before = s.checked.get(&id).map(|v| v.way).filter(|w| straight < 150.0 && matches!(w, Way::On(_)));
            let way = if matches!(found, Way::Off | Way::Unanswered) { before.unwrap_or(found) } else { found };
            s.checked.insert(id, Verdict { asked_ms, from, way });
        });
    }

    /// "Not on my road": quiet for the rest of the drive.
    pub fn mute(&self, id: String) {
        self.with(|s| {
            s.muted.insert(id);
            s.tracked = None;
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn along_route(route: &[Geo], named: &[Named], car: Geo, course: f64, spot: &Spot) -> Option<f64> {
        on_route(route, named, car, course, spot, false).map(|(along, _)| along)
    }

    fn at(north: f64, east: f64) -> Geo {
        Geo { lat: 52.0 + north / 111_195.0, lon: 21.0 + east / (111_195.0 * 52f64.to_radians().cos()) }
    }

    fn spot(id: &str, kind: &str, at: Geo, bearing: Option<f64>) -> Spot {
        Spot { id: id.into(), kind: kind.into(), at, bearing, road: None, confirmed: true, limit: None, size: None, brand: None }
    }

    fn fix(position: Geo, seconds: u64, route: Option<Vec<Geo>>) -> Fix {
        Fix { at: position, course: 0.0, speed: Some(72), road: None, motorway: false, accuracy: 8.0, route, named: Vec::new(), time_ms: seconds * 1_000 }
    }

    fn route() -> Vec<Geo> {
        vec![at(0.0, 0.0), at(1_000.0, 0.0), at(1_000.0, 1_000.0)]
    }

    #[test]
    fn only_what_the_route_passes() {
        let along = |car: f64, kind: &str, there: Geo, bearing| along_route(&route(), &[], at(car, 0.0), 0.0, &spot("a", kind, there, bearing));
        assert!((along(100.0, "camera", at(600.0, 0.0), Some(0.0)).unwrap() - 500.0).abs() < 3.0);
        assert!((along(100.0, "crash", at(1_000.0, 300.0), None).unwrap() - 1_200.0).abs() < 4.0);
        // Behind, on a parallel road, facing the other way, and past the turn the route takes.
        assert_eq!(along(700.0, "camera", at(600.0, 0.0), Some(0.0)), None);
        assert_eq!(along(100.0, "camera", at(600.0, 50.0), Some(0.0)), None);
        assert_eq!(along(100.0, "camera", at(600.0, 0.0), Some(180.0)), None);
        assert_eq!(along(100.0, "camera", at(1_300.0, 0.0), None), None);
        // Police are warned of on either carriageway, the other one being on the left; not on a road to the right.
        assert!(along(100.0, "police", at(600.0, -50.0), Some(180.0)).is_some());
        assert_eq!(along(100.0, "police", at(600.0, 30.0), None), None);
        assert_eq!(along(100.0, "police", at(600.0, 50.0), Some(180.0)), None);
        assert!(along(100.0, "police", at(600.0, 15.0), None).is_some());
    }

    #[test]
    fn police_on_a_road_of_another_name_alongside_are_not_ours() {
        let named = [Named { name: "Main".into(), line: route() }];
        let seen = |east: f64, road: &str| {
            let police = Spot { road: Some(road_key(road)), ..spot("a", "police", at(600.0, east), None) };
            along_route(&route(), &named, at(100.0, 0.0), 0.0, &police).is_some()
        };
        assert!(seen(-45.0, "Main"));
        assert!(!seen(-45.0, "Side"));
        // Right on the line, a name that differs is the map naming one road two ways.
        assert!(seen(0.0, "Side"));
    }

    #[test]
    fn in_front_without_a_route() {
        let seen = |course: f64, kind: &str, north: f64, bearing| in_front(at(0.0, 0.0), course, &spot("a", kind, at(north, 0.0), bearing), 500.0, false);
        assert!(seen(0.0, "police", 400.0, Some(180.0)));
        assert!(!seen(0.0, "camera", 400.0, Some(180.0)));
        assert!(!seen(180.0, "police", 400.0, None));
        assert!(!seen(0.0, "police", 900.0, None));
    }

    fn encode(points: &[Geo]) -> String {
        let mut text = String::new();
        let mut last = (0i64, 0i64);
        for p in points {
            let now = ((p.lat * 1e6).round() as i64, (p.lon * 1e6).round() as i64);
            for delta in [now.0 - last.0, now.1 - last.1] {
                let mut v = if delta < 0 { !(delta << 1) } else { delta << 1 };
                while v >= 0x20 {
                    text.push(((0x20 | (v & 0x1f)) as u8 + 63) as char);
                    v >>= 5;
                }
                text.push((v as u8 + 63) as char);
            }
            last = now;
        }
        text
    }

    /// The router's answer: a way along `points`, with a manoeuvre of each type at the given point.
    fn answer(points: &[Geo], moves: &[(u32, usize)]) -> String {
        let moves: Vec<Value> = moves.iter().map(|(t, i)| json!({ "type": t, "begin_shape_index": i })).collect();
        json!({ "trip": { "legs": [{ "shape": encode(points), "maneuvers": moves }] } }).to_string()
    }

    #[test]
    fn the_way_ahead_must_pass_it_before_turning() {
        let thing = at(400.0, 0.0);
        let way = |points: &[Geo], moves: &[(u32, usize)], within| carries_on(&answer(points, moves), thing, 400.0, within);
        let seen = |points: &[Geo], moves: &[(u32, usize)], within| match way(points, moves, within) {
            Way::On(along) => Some(along),
            _ => None,
        };
        let straight = [at(0.0, 0.0), at(200.0, 0.0), at(600.0, 0.0)];
        assert!((seen(&straight, &[(1, 0), (8, 1), (4, 2)], 35.0).unwrap() - 400.0).abs() < 3.0);
        // A turn before it is reached; a turn after it does not matter.
        assert_eq!(seen(&[at(0.0, 0.0), at(200.0, 0.0), at(200.0, 300.0)], &[(1, 0), (10, 1), (4, 2)], 35.0), None);
        assert!(seen(&[at(0.0, 0.0), at(450.0, 0.0), at(450.0, 300.0)], &[(1, 0), (10, 1), (4, 2)], 35.0).is_some());
        // A road alongside is too far to the side, except for police.
        let across = [at(0.0, 45.0), at(600.0, 45.0)];
        assert_eq!(seen(&across, &[(1, 0), (4, 1)], 35.0), None);
        // Here the thing is to the left of the way, as the other carriageway is.
        assert!(seen(&across, &[(1, 0), (4, 1)], 60.0).is_some());
        let right = [at(0.0, -45.0), at(600.0, -45.0)];
        assert_eq!(seen(&right, &[(1, 0), (4, 1)], 60.0), None);
        // A loop round to it is not the road ahead.
        let loop_round = [at(0.0, 0.0), at(0.0, 500.0), at(400.0, 500.0), at(400.0, 0.0)];
        assert_eq!(seen(&loop_round, &[(1, 0), (4, 3)], 35.0), None);
        // Past a fork it may or may not be met; past a square turn it is not on the way.
        let forked = [at(0.0, 0.0), at(200.0, 0.0), at(400.0, 0.0), at(600.0, 0.0)];
        assert!(matches!(way(&forked, &[(1, 0), (24, 1), (4, 3)], 35.0), Way::Branch(_)));
        assert_eq!(way(&forked, &[(1, 0), (10, 1), (4, 3)], 35.0), Way::Off);
    }

    #[test]
    fn the_same_road_carried_on_is_not_a_turn() {
        let thing = at(400.0, 0.0);
        let shape = [at(0.0, 0.0), at(100.0, 0.0), at(150.0, 0.0), at(600.0, 0.0)];
        // Each move: its type, where it starts, the street, and the direction before and after it.
        let way = |moves: &[(u32, usize, &str, f64, f64)]| {
            let moves: Vec<Value> = moves
                .iter()
                .map(|(t, i, name, before, after)| {
                    json!({ "type": t, "begin_shape_index": i, "street_names": [name], "bearing_before": before, "bearing_after": after })
                })
                .collect();
            let answer = json!({ "trip": { "legs": [{ "shape": encode(&shape), "maneuvers": moves }] } }).to_string();
            matches!(carries_on(&answer, thing, 400.0, 35.0), Way::On(_))
        };
        let start = (1, 0, "Main", 0.0, 0.0);
        let end = (4, 3, "Main", 0.0, 0.0);
        // A bend or a "keep" on the same street, and a roundabout out onto it.
        assert!(way(&[start, (9, 1, "Main", 0.0, 30.0), end]));
        assert!(way(&[start, (24, 1, "Main", 0.0, 0.0), end]));
        assert!(way(&[start, (26, 1, "Circus", 0.0, 60.0), (27, 2, "Main", 60.0, 80.0), end]));
        // Straight over it under another name.
        assert!(way(&[start, (26, 1, "Circus", 0.0, 40.0), (27, 2, "Bridge", 40.0, 5.0), end]));
        // A real turn, at a corner or out of a roundabout, still is one.
        assert!(!way(&[start, (10, 1, "Side", 0.0, 90.0), end]));
        assert!(!way(&[start, (26, 1, "Circus", 0.0, 60.0), (27, 2, "Side", 60.0, 90.0), end]));
    }

    #[test]
    fn a_camera_for_the_other_direction_is_not_asked_about() {
        let car = at(0.0, 0.0);
        let camera = |bearing| spot("n1", "camera", at(1_500.0, 0.0), Some(bearing));
        assert!(in_front(car, 0.0, &camera(0.0), 2_000.0, false));
        // The road bends before it gets there: still asked about from afar.
        assert!(in_front(car, 0.0, &camera(90.0), 2_000.0, false));
        assert!(!in_front(car, 0.0, &camera(180.0), 2_000.0, false));
        assert!(in_front(car, 0.0, &camera(180.0), 2_000.0, true));
    }

    #[test]
    fn a_split_close_to_a_thing_on_one_branch_chimes_without_words() {
        let alerts = engine(vec![spot("a", "crash", at(400.0, 0.0), None)]);
        let go = |north: f64, t| alerts.on_fix(Fix { road: Some("Main".into()), ..fix(at(north, 0.0), t, None) });
        let check = go(0.0, 0).check.unwrap();
        let forked = [at(0.0, 0.0), at(350.0, 0.0), at(600.0, 0.0)];
        alerts.checked(check, Some(answer(&forked, &[(1, 0), (24, 1), (4, 2)])));
        // Far off, wait to see which way the car goes; close, say so quietly. Until then it is only shown as coming.
        let far = go(0.0, 1);
        assert!(far.warning.is_none() && far.announce.is_none());
        assert!(far.coming.unwrap().uncertain);
        let close = go(220.0, 2);
        assert!(close.warning.unwrap().uncertain && close.announce.unwrap().uncertain);
    }

    fn engine(spots: Vec<Spot>) -> Alerts {
        let alerts = Alerts::new();
        alerts.set_area(spots, Vec::new());
        alerts
    }

    #[test]
    fn speaks_once_and_asks_after_passing() {
        let alerts = engine(vec![spot("a", "police", at(300.0, 0.0), None)]);
        let go = |north: f64, t| alerts.on_fix(fix(at(north, 0.0), t, Some(route())));
        assert!(go(0.0, 0).announce.is_some());
        assert!(go(200.0, 10).announce.is_none());
        assert_eq!(go(320.0, 16).passed.map(|s| s.id), Some("a".into()));
        assert!(go(330.0, 17).passed.is_none());
        // The same police under a new id, after a merge, is not spoken of again.
        alerts.set_area(vec![spot("b", "police", at(320.0, 0.0), None)], Vec::new());
        assert!(go(100.0, 30).announce.is_none());
    }

    fn both_ways(spots: Vec<Spot>) -> Alerts {
        let alerts = engine(spots);
        alerts.set_settings(AlertSettings { cameras_both: true, ..AlertSettings::default() });
        alerts
    }

    #[test]
    fn a_camera_for_the_other_direction_is_told_of_only_if_asked_for() {
        // Across the road, to the left.
        let camera = |kind: &str, east: f64, facing: f64| vec![spot("n1", kind, at(500.0, east), Some(facing))];
        let go = |alerts: &Alerts, north: f64, t| alerts.on_fix(fix(at(north, 0.0), t, Some(route())));
        assert!(go(&engine(camera("camera", -25.0, 180.0)), 100.0, 0).coming.is_none());
        let alerts = both_ways(camera("camera", -25.0, 180.0));
        assert!(go(&alerts, 100.0, 0).announce.unwrap().other_side);
        // A second sound for it too, once, when close.
        let closes: Vec<bool> =
            [200.0, 310.0, 400.0].iter().zip(1..).map(|(north, i)| go(&alerts, *north, i * 10).close.is_some()).collect();
        assert_eq!(closes, [false, true, false]);
        // One's own is not taken for one, round a bend either; a red light, a crossing road and a road alongside stay out.
        assert!(!go(&both_ways(camera("camera", 0.0, 0.0)), 100.0, 0).announce.unwrap().other_side);
        let round = vec![at(0.0, 0.0), at(300.0, 0.0), at(300.0, 50.0), at(0.0, 50.0)];
        let own = both_ways(vec![spot("n1", "camera", at(200.0, 50.0), Some(180.0))]);
        assert!(!own.on_fix(fix(at(100.0, 0.0), 0, Some(round))).announce.unwrap().other_side);
        for (kind, east, facing) in [("red_light", 0.0, 180.0), ("camera", 0.0, 90.0), ("camera", 40.0, 180.0)] {
            assert!(go(&both_ways(camera(kind, east, facing)), 100.0, 0).coming.is_none(), "{kind} {east} {facing}");
        }
    }

    #[test]
    fn a_camera_for_the_others_never_hides_one_for_this_driver() {
        let camera = |id: &str, north: f64, facing| spot(id, "camera", at(north, 0.0), Some(facing));
        let go = |alerts: &Alerts, north: f64, t| alerts.on_fix(fix(at(north, 0.0), t, Some(route())));
        // Theirs stands first, and is told of first; one's own, 100 metres on, is told of as soon as it is near.
        let alerts = both_ways(vec![camera("theirs", 600.0, 180.0), camera("own", 700.0, 0.0)]);
        assert_eq!(go(&alerts, 150.0, 0).announce.unwrap().spot.id, "theirs");
        let told = go(&alerts, 250.0, 10);
        assert_eq!((told.announce.unwrap().spot.id, told.warning.unwrap().spot.id), ("own".into(), "own".into()));
        // A pair at one place is told of once, as one's own.
        let alerts = both_ways(vec![camera("theirs", 510.0, 180.0), camera("own", 500.0, 0.0)]);
        assert_eq!(go(&alerts, 20.0, 0).announce.unwrap().spot.id, "own");
        assert!(go(&alerts, 505.0, 30).announce.is_none());
    }

    #[test]
    fn a_camera_for_the_others_is_found_without_a_route_too() {
        let alerts = both_ways(vec![spot("n1", "camera", at(400.0, -45.0), Some(180.0))]);
        let go = |t| alerts.on_fix(fix(at(0.0, 0.0), t, None));
        let check = go(0).check.unwrap();
        assert!(check.other_side);
        alerts.checked(check, Some(answer(&[at(0.0, 0.0), at(600.0, 0.0)], &[(1, 0), (4, 1)])));
        let told = go(1).announce.unwrap();
        assert!(told.other_side && !told.uncertain);
    }

    #[test]
    fn things_sound_once_more_when_close() {
        // Which of the given distances from the thing, five seconds or so apart, make the second sound.
        let closes = |kind: &str, facing: Option<f64>, speed, every: u64, away: &[f64]| -> Vec<f64> {
            let alerts = engine(vec![spot("a", kind, at(900.0, 0.0), facing)]);
            let go = |i: usize, metres: f64| {
                alerts.on_fix(Fix { speed: Some(speed), ..fix(at(900.0 - metres, 0.0), i as u64 * every, Some(route())) })
            };
            away.iter().enumerate().filter(|(i, m)| go(*i, **m).close.is_some()).map(|(_, m)| *m).collect()
        };
        let drive = [480.0, 300.0, 210.0, 190.0, 100.0, 20.0];
        assert_eq!(closes("camera", None, 50, 6, &drive), [190.0]);
        assert_eq!(closes("police", None, 50, 6, &drive), [190.0]);
        // Six seconds at 130 km/h are 217 metres.
        assert_eq!(closes("camera", None, 130, 6, &drive), [210.0]);
        assert_eq!(closes("pothole", None, 50, 6, &drive), [190.0]);
        // Police facing the other way are told of, so they sound again too.
        assert_eq!(closes("police", Some(180.0), 50, 6, &drive), [190.0]);
        // First told of when already close: once is enough, also later on.
        assert!(closes("camera", None, 50, 1, &[220.0, 190.0, 150.0, 120.0, 100.0, 80.0, 60.0, 40.0]).is_empty());
    }

    #[test]
    fn a_camera_for_the_other_way_sounds_again_when_asked_for() {
        let alerts = engine(vec![spot("a", "camera", at(900.0, 0.0), Some(180.0))]);
        alerts.set_settings(AlertSettings { cameras_both: true, ..AlertSettings::default() });
        let go = |metres: f64, t| alerts.on_fix(fix(at(900.0 - metres, 0.0), t, Some(route())));
        assert!(go(480.0, 0).announce.unwrap().other_side);
        assert!(go(300.0, 6).close.is_none());
        assert!(go(190.0, 12).close.is_some());
    }

    #[test]
    fn a_vague_position_chimes_first_and_speaks_when_sure() {
        let alerts = engine(vec![spot("a", "police", at(300.0, 0.0), None)]);
        let go = |accuracy: f64, t| alerts.on_fix(Fix { accuracy, ..fix(at(0.0, 0.0), t, Some(route())) });
        assert!(go(40.0, 0).announce.unwrap().uncertain);
        assert!(go(40.0, 1).announce.is_none());
        assert!(!go(8.0, 2).announce.unwrap().uncertain);
        assert!(go(8.0, 3).announce.is_none());
    }

    #[test]
    fn switched_off_muted_and_next() {
        let spots = vec![spot("a", "police", at(200.0, 0.0), None), spot("b", "pothole", at(400.0, 0.0), None)];
        let alerts = engine(spots);
        let go = || alerts.on_fix(Fix { speed: Some(90), ..fix(at(0.0, 0.0), 0, Some(route())) });
        assert_eq!(go().next, None);
        alerts.set_settings(AlertSettings { show_next: true, ..AlertSettings::default() });
        assert_eq!(go().next.unwrap().spot.id, "b");
        alerts.set_settings(AlertSettings { off: vec![Category::Police], ..AlertSettings::default() });
        assert_eq!(go().warning.unwrap().spot.id, "b");
        alerts.mute("b".into());
        assert_eq!(go().warning, None);
    }

    #[test]
    fn how_far_off_it_is_shown_is_chosen() {
        // 1.5 km along the route, round its corner.
        let alerts = engine(vec![spot("a", "crash", at(1_000.0, 500.0), None)]);
        let go = |coming_m| {
            alerts.set_settings(AlertSettings { coming_m, ..AlertSettings::default() });
            let out = alerts.on_fix(Fix { speed: Some(30), ..fix(at(0.0, 0.0), 0, Some(route())) });
            // So far off it is shown, not warned of or said.
            assert!(out.warning.is_none() && out.announce.is_none());
            out.coming.is_some()
        };
        assert!(go(2_000));
        assert!(go(3_000));
        assert!(!go(1_000));
    }

    #[test]
    fn how_far_off_it_is_said_is_chosen() {
        let alerts = engine(vec![spot("a", "crash", at(800.0, 0.0), None)]);
        let go = |near_m| {
            alerts.set_settings(AlertSettings { near_m, ..AlertSettings::default() });
            alerts.on_fix(fix(at(0.0, 0.0), 0, Some(route()))).warning.is_some()
        };
        assert!(!go(500));
        assert!(go(1_000));
    }

    #[test]
    fn said_only_from_near_and_earlier_at_speed() {
        let said = |metres: f64, speed| {
            let alerts = engine(vec![spot("a", "crash", at(metres, 0.0), None)]);
            let fix = Fix { speed: Some(speed), ..fix(at(0.0, 0.0), 0, Some(route())) };
            alerts.on_fix(fix).announce.is_some()
        };
        assert!(said(450.0, 50) && !said(600.0, 50));
        // At 140 km/h twenty seconds is near 800 metres.
        assert!(said(700.0, 140) && !said(900.0, 140));
    }

    #[test]
    fn without_a_route_the_router_is_asked_and_turning_onto_the_road_asks_again() {
        let alerts = engine(vec![spot("n1", "camera", at(400.0, 0.0), None)]);
        let go = |t, road: &str| alerts.on_fix(Fix { road: Some(road.into()), ..fix(at(0.0, 0.0), t, None) });
        let check = go(0, "Side").check.unwrap();
        // Not asked twice while waiting.
        assert!(go(1, "Side").check.is_none());
        let turning = [at(0.0, 0.0), at(200.0, 0.0), at(200.0, 300.0)];
        alerts.checked(check, Some(answer(&turning, &[(1, 0), (10, 1), (4, 2)])));
        assert!(go(2, "Side").warning.is_none());
        // Onto the camera's road: asked at once.
        let check = go(3, "Main").check.unwrap();
        alerts.checked(check, Some(answer(&[at(0.0, 0.0), at(600.0, 0.0)], &[(1, 0), (4, 1)])));
        assert!(go(4, "Main").warning.is_some());
    }

    #[test]
    fn coming_back_from_afar_the_distance_is_not_the_one_from_last_time() {
        let alerts = engine(vec![spot("n1", "camera", at(1_400.0, 0.0), None)]);
        // Asked about from 100 metres off, and then left behind without having been warned of.
        let check = alerts.on_fix(Fix { course: 0.0, ..fix(at(1_300.0, 0.0), 0, None) }).check.unwrap();
        alerts.checked(check, Some(answer(&[at(1_300.0, 0.0), at(1_600.0, 0.0)], &[(1, 0), (4, 1)])));
        // Within the minute, and long after it: from 1.4 km it is that far, and too far to speak of.
        for t in [60, 600] {
            let back = alerts.on_fix(fix(at(0.0, 0.0), t, None));
            assert!(back.announce.is_none() && back.warning.is_none(), "{t}: {:?}", back.announce);
            assert!(back.coming.is_none_or(|w| (w.distance - 1_400.0).abs() < 10.0));
        }
    }

    #[test]
    fn between_answers_the_distance_counts_down_along_the_road() {
        // 500 metres off as the crow flies, 560 by the road.
        let alerts = engine(vec![spot("n1", "camera", at(500.0, 0.0), None)]);
        let bent = [at(0.0, 0.0), at(250.0, 126.0), at(500.0, 0.0), at(700.0, 0.0)];
        let check = alerts.on_fix(fix(at(0.0, 0.0), 0, None)).check.unwrap();
        alerts.checked(check, Some(answer(&bent, &[(1, 0), (4, 3)])));
        let seen = |north: f64, east: f64, t| alerts.on_fix(fix(at(north, east), t, None)).coming.unwrap().distance;
        assert!((seen(0.0, 0.0, 1) - 560.0).abs() < 3.0);
        assert!((seen(125.0, 63.0, 5) - 420.0).abs() < 3.0);
    }

    #[test]
    fn a_route_that_comes_back_the_same_way_is_measured_from_where_the_car_is_on_it() {
        // Out 1 km, and back 3 metres beside it, past a camera for the way back.
        let there_and_back = vec![at(0.0, 0.0), at(1_000.0, 0.0), at(1_000.0, -3.0), at(0.0, -3.0)];
        let camera = |north: f64, facing| spot("a", "camera", at(north, -2.0), Some(facing));
        // The car's position is a little nearer to the way back than to the way it is on.
        let along = |course: f64, spot: &Spot| along_route(&there_and_back, &[], at(300.0, -2.0), course, spot);
        assert!((along(0.0, &camera(200.0, 180.0)).unwrap() - 1_503.0).abs() < 5.0);
        assert!((along(180.0, &camera(200.0, 180.0)).unwrap() - 100.0).abs() < 5.0);
        assert!((along(0.0, &camera(400.0, 0.0)).unwrap() - 100.0).abs() < 5.0);
        assert_eq!(along(180.0, &camera(400.0, 180.0)), None);
    }

    #[test]
    fn a_tap_near_a_marker_confirms_it() {
        let police = Spot { road: Some("x".into()), ..spot("abc", "police", at(100.0, 0.0), None) };
        let same = |kind, north, road: &str| same_event_spot(police.clone(), kind, at(north, 0.0), Some(180.0), Some(road.into()));
        assert!(same(Kind::Police, 0.0, "x"));
        assert!(!same(Kind::Police, 0.0, "y"));
        assert!(!same(Kind::Crash, 100.0, "x"));
        // Ice is not the pothole next to it, and a crash on the other carriageway is another crash.
        let pothole = spot("def", "pothole", at(100.0, 0.0), Some(0.0));
        assert!(!same_event_spot(pothole.clone(), Kind::Ice, at(100.0, 0.0), Some(0.0), None));
        assert!(same_event_spot(pothole.clone(), Kind::Pothole, at(100.0, 0.0), Some(0.0), None));
        assert!(!same_event_spot(pothole, Kind::Pothole, at(100.0, 0.0), Some(180.0), None));
        assert!(distance(moved_back(at(100.0, 0.0), 0.0, Some(180)), at(0.0, 0.0)) < 2.0);
    }

    proptest::proptest! {
        #[test]
        fn a_router_answer_of_any_shape_is_read_or_refused(
            junk in ".{0,200}",
            shape in ".{0,60}",
            kinds in proptest::collection::vec(0..40u64, 0..6),
        ) {
            let spot = at(100.0, 0.0);
            carries_on(&junk, spot, 100.0, 50.0);
            let moves: Vec<_> = kinds.iter().map(|k| json!({"type": k, "street_names": [junk], "length": 0.1})).collect();
            let answer = json!({"trip": {"legs": [{"shape": shape, "maneuvers": moves}]}}).to_string();
            carries_on(&answer, spot, 100.0, 50.0);
        }
    }

    #[test]
    fn without_a_router_only_what_is_dead_ahead_warns_and_never_as_certain() {
        let told = |east: f64, facing: f64, north: f64| {
            let alerts = engine(vec![spot("a", "camera", at(north, east), Some(facing))]);
            // What is not even in front is not asked about.
            let check = alerts.on_fix(fix(at(0.0, 0.0), 1, None)).check?;
            alerts.checked(check, None);
            alerts.on_fix(fix(at(0.0, 0.0), 2, None)).coming
        };
        assert!(told(5.0, 10.0, 400.0).expect("dead ahead").uncertain);
        // Off to the side, facing the other way, and too far for a guess.
        assert!(told(45.0, 0.0, 400.0).is_none());
        assert!(told(0.0, 180.0, 400.0).is_none());
        assert!(told(0.0, 0.0, 700.0).is_none());
    }
}

//! The acceptance test for cameras, on generated drives over real roads: every camera driven up to on its own road is
//! warned of, and the same camera seen from a road that runs beside, over or under it is not.
//!
//! Needs the routing server and the importer's output, so it is not run by default:
//!
//!     VALHALLA_URL=http://127.0.0.1:8002 CAMERAS=$PWD/cameras.json \
//!         cargo test -p unomaps-core --test roads -- --ignored --nocapture

use serde_json::{Value, json};
use unomaps_core::alerts::{Alerts, Fix, Geo, Spot};
use unomaps_core::cameras::{Camera, Cameras};
use unomaps_core::geo::{metres, turn};

struct Router(String);

impl Router {
    fn ask(&self, path: &str, request: &str) -> Option<String> {
        let mut response = ureq::post(format!("{}/{path}", self.0)).send(request).ok()?;
        response.body_mut().read_to_string().ok()
    }

    /// The road from one place to another, setting off and arriving the given way.
    fn road(&self, from: Geo, to: Geo, course: f64) -> Option<Vec<Geo>> {
        let stop = |p: Geo| json!({ "lat": p.lat, "lon": p.lon, "heading": course as i64, "heading_tolerance": 40 });
        let request = json!({ "locations": [stop(from), stop(to)], "costing": "auto" });
        let answer: Value = serde_json::from_str(&self.ask("route", &request.to_string())?).ok()?;
        let shape = polyline(answer["trip"]["legs"][0]["shape"].as_str()?);
        // Only a plain stretch: a way round through side streets is some other drive.
        let straight = metres(from.lat, from.lon, to.lat, to.lon);
        (length(&shape) <= straight * 1.15 + 20.0).then_some(shape)
    }
}

/// Valhalla's shapes: encoded polylines to six places.
fn polyline(text: &str) -> Vec<Geo> {
    let mut bytes = text.bytes();
    let mut next = || {
        let (mut value, mut shift) = (0i64, 0);
        loop {
            let byte = i64::from(bytes.next()?) - 63;
            value |= (byte & 0x1f) << shift;
            shift += 5;
            if byte < 0x20 {
                return Some(if value & 1 == 1 { !(value >> 1) } else { value >> 1 });
            }
        }
    };
    let (mut lat, mut lon, mut points) = (0, 0, Vec::new());
    while let (Some(a), Some(b)) = (next(), next()) {
        lat += a;
        lon += b;
        points.push(Geo { lat: lat as f64 / 1e6, lon: lon as f64 / 1e6 });
    }
    points
}

fn length(line: &[Geo]) -> f64 {
    line.windows(2).map(|p| metres(p[0].lat, p[0].lon, p[1].lat, p[1].lon)).sum()
}

fn course(a: Geo, b: Geo) -> f64 {
    ((b.lon - a.lon) * a.lat.to_radians().cos()).atan2(b.lat - a.lat).to_degrees().rem_euclid(360.0)
}

fn moved(p: Geo, bearing: f64, distance: f64) -> Geo {
    let angle = bearing.to_radians();
    Geo {
        lat: p.lat + distance * angle.cos() / 111_320.0,
        lon: p.lon + distance * angle.sin() / (111_320.0 * p.lat.to_radians().cos()),
    }
}

/// How far a point is from a line, near enough for roads.
fn project_off(line: &[Geo], point: Geo) -> f64 {
    let east = 111_320.0 * point.lat.to_radians().cos();
    line.windows(2)
        .map(|p| {
            let (ax, ay) = ((p[0].lon - point.lon) * east, (p[0].lat - point.lat) * 111_320.0);
            let (dx, dy) = ((p[1].lon - p[0].lon) * east, (p[1].lat - p[0].lat) * 111_320.0);
            let length = dx.hypot(dy);
            let t = if length > 0.0 { (-(ax * dx + ay * dy) / (length * length)).clamp(0.0, 1.0) } else { 0.0 };
            (ax + t * dx).hypot(ay + t * dy)
        })
        .fold(f64::MAX, f64::min)
}

/// Positions a second apart along a line at 60 km/h.
fn drive(line: &[Geo]) -> Vec<(Geo, f64)> {
    let mut fixes = Vec::new();
    let mut due = 0.0;
    for pair in line.windows(2) {
        let long = metres(pair[0].lat, pair[0].lon, pair[1].lat, pair[1].lon);
        while due < long {
            let f = due / long;
            let at = Geo { lat: pair[0].lat + (pair[1].lat - pair[0].lat) * f, lon: pair[0].lon + (pair[1].lon - pair[0].lon) * f };
            fixes.push((at, course(pair[0], pair[1])));
            due += 60.0 / 3.6;
        }
        due -= long;
    }
    fixes
}

/// Whether the engine, driving this line with no route, ever warns of the camera.
fn warned(router: &Router, camera: &Camera, line: &[Geo]) -> bool {
    let alerts = Alerts::new();
    let spot = Spot {
        id: camera.id.clone(),
        kind: "camera".into(),
        at: Geo { lat: camera.lat, lon: camera.lon },
        bearing: camera.bearing,
        road: None,
        confirmed: true,
        limit: camera.limit,
        size: None,
        brand: None,
    };
    alerts.set_area(vec![spot], Vec::new());
    for (second, (at, course)) in drive(line).into_iter().enumerate() {
        let fix = || Fix {
            at,
            course,
            speed: Some(60),
            road: None,
            motorway: false,
            accuracy: 8.0,
            route: None, named: Vec::new(),
            time_ms: second as u64 * 1_000,
        };
        let mut outcome = alerts.on_fix(fix());
        if let Some(check) = outcome.check.take() {
            let answer = router.ask("route", &check.request);
            alerts.checked(check, answer);
            outcome = alerts.on_fix(fix());
        }
        if outcome.warning.is_some() {
            return true;
        }
    }
    false
}

#[test]
#[ignore = "needs the routing server and imported cameras"]
fn cameras_warn_on_their_road_only() {
    let router = Router(std::env::var("VALHALLA_URL").expect("VALHALLA_URL"));
    let file = std::env::var("CAMERAS").expect("CAMERAS");
    let cameras: Cameras = serde_json::from_slice(&std::fs::read(file).unwrap()).unwrap();
    let (mut own, mut own_warned, mut beside, mut beside_warned) = (0, 0, 0, 0);
    let mut wrong = Vec::new();
    let mut counted = std::collections::HashSet::new();
    // Spread over the whole country.
    for camera in cameras.cameras.iter().filter(|c| c.bearing.is_some()) {
        let here = Geo { lat: camera.lat, lon: camera.lon };
        let way = camera.bearing.unwrap();
        let (from, to) = (moved(here, way + 180.0, 600.0), moved(here, way, 150.0));
        // On the camera's own road: one that passes right by it, going its way.
        let Some(line) = router.road(from, to, way) else { continue };
        let passes = |line: &[Geo]| line.windows(2).map(|p| (metres(p[0].lat, p[0].lon, here.lat, here.lon), course(p[0], p[1]))).min_by(|a, b| a.0.total_cmp(&b.0));
        let Some(dense) = passes(&drive(&line).iter().map(|d| d.0).collect::<Vec<_>>()) else { continue };
        if dense.0 > 25.0 || turn(dense.1, way) > 30.0 {
            continue;
        }
        own += 1;
        if warned(&router, camera, &line) {
            own_warned += 1;
        } else {
            wrong.push(format!("missed {} at {:.5},{:.5}", camera.id, camera.lat, camera.lon));
        }
        // Roads beside it: the same drive moved sideways, where the map has another road there.
        for side in [-120.0, -90.0, -60.0, -45.0, 45.0, 60.0, 90.0, 120.0] {
            let shift = |p: Geo| moved(p, way + 90.0, side);
            let Some(other) = router.road(shift(from), shift(to), way) else { continue };
            let near = drive(&other).iter().map(|d| metres(d.0.lat, d.0.lon, here.lat, here.lon)).fold(f64::MAX, f64::min);
            // Far enough from the camera to be another road, and near enough to matter.
            if !(40.0..=150.0).contains(&near) {
                continue;
            }
            // Separate the whole way: a road that shares a stretch with the camera's and leaves it later is, until it
            // does, the road to the camera, and a warning there is right.
            let shares = drive(&other).iter().any(|d| project_off(&line, d.0) < 20.0);
            if shares || !counted.insert((camera.id.clone(), format!("{:.4},{:.4}", other[0].lat, other[0].lon))) {
                continue;
            }
            beside += 1;
            if warned(&router, camera, &other) {
                beside_warned += 1;
                wrong.push(format!("false alert {} at {:.5},{:.5}, road {side:+} m, passes {near:.0} m away", camera.id, camera.lat, camera.lon));
            }
        }
    }
    println!("own road: warned {own_warned} of {own}; road beside: warned {beside_warned} of {beside}");
    for line in wrong.iter().take(40) {
        println!("{line}");
    }
    assert!(own > 20 && own_warned * 100 >= own * 95, "missed too many");
    assert!(beside_warned * 100 <= beside * 5, "too many false alerts");
}

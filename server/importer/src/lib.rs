//! What both the importer and the node make cameras and average-speed sections with.

pub mod official;
pub mod refresh;

use std::collections::{HashMap, HashSet};
use std::time::Duration;

use unomaps_core::cameras::{Camera, Cameras, Section};
use unomaps_core::geo::metres;

pub type Point = (f64, f64);

#[derive(Default)]
pub struct Enforcement {
    pub id: i64,
    pub kind: String,
    pub limit: Option<u32>,
    pub from: Option<i64>,
    pub to: Option<i64>,
    pub devices: Vec<i64>,
}

pub struct Tagged {
    limit: Option<u32>,
    direction: Option<String>,
}

impl Enforcement {
    /// None for a relation that is not one. Members are the relation's nodes, with their roles.
    pub fn read<'a>(id: i64, tags: &HashMap<&str, &str>, members: impl Iterator<Item = (&'a str, i64)>) -> Option<Enforcement> {
        if tags.get("type") != Some(&"enforcement") {
            return None;
        }
        let mut e = Enforcement {
            id,
            kind: tags.get("enforcement").copied().unwrap_or_default().to_string(),
            limit: tags.get("maxspeed").and_then(|v| v.parse().ok()),
            ..Default::default()
        };
        for (role, node) in members {
            match role {
                "from" => e.from = Some(node),
                "to" => e.to = Some(node),
                "device" => e.devices.push(node),
                _ => {}
            }
        }
        Some(e)
    }
}

impl Tagged {
    /// None for a node that is not a camera.
    pub fn read(tags: &HashMap<&str, &str>) -> Option<Tagged> {
        (tags.get("highway") == Some(&"speed_camera")).then(|| Tagged {
            limit: tags.get("maxspeed").and_then(|v| v.parse().ok()),
            direction: tags.get("direction").or_else(|| tags.get("camera:direction")).map(|d| d.to_string()),
        })
    }
}

/// What the map says about cameras, before it is made into the node's file.
#[derive(Default)]
pub struct Found {
    pub enforcements: Vec<Enforcement>,
    pub tagged: HashMap<i64, Tagged>,
    pub places: HashMap<i64, Point>,
    /// For cameras whose direction is relative to their way: the nodes before and after them there.
    pub segments: HashMap<i64, (i64, i64)>,
}

pub fn relative(tagged: &HashMap<i64, Tagged>) -> HashSet<i64> {
    let along = |t: &Tagged| matches!(t.direction.as_deref(), Some("forward" | "backward"));
    tagged.iter().filter(|(_, t)| along(t)).map(|(id, _)| *id).collect()
}

pub fn neighbours(way: &[i64], relative: &HashSet<i64>, segments: &mut HashMap<i64, (i64, i64)>) {
    for (i, node) in way.iter().enumerate() {
        if relative.contains(node) && way.len() > 1 {
            segments.insert(*node, (way[i.saturating_sub(1)], way[(i + 1).min(way.len() - 1)]));
        }
    }
}

fn bearing(a: Point, b: Point) -> f64 {
    let east = (b.1 - a.1) * a.0.to_radians().cos();
    (east.atan2(b.0 - a.0).to_degrees() + 360.0) % 360.0
}

/// Degrees or a compass point. "forward" and "backward" need the way, and are handled with it.
fn compass(direction: &str) -> Option<f64> {
    const POINTS: [&str; 16] =
        ["N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW"];
    if let Ok(degrees) = direction.parse::<f64>() {
        return Some(degrees.rem_euclid(360.0));
    }
    POINTS.iter().position(|p| *p == direction).map(|i| i as f64 * 22.5)
}

/// The road from one point to another: its length in metres and its shape.
fn road(router: &str, from: Point, to: Point) -> anyhow::Result<(f64, Vec<[f64; 2]>)> {
    let request = serde_json::json!({
        "locations": [{ "lat": from.0, "lon": from.1 }, { "lat": to.0, "lon": to.1 }],
        "costing": "auto",
        "directions_type": "none",
    });
    let question = ureq::post(format!("{router}/route")).config().timeout_global(Some(Duration::from_secs(30))).build();
    let answer: serde_json::Value = question.send_json(&request)?.body_mut().read_json()?;
    let leg = &answer["trip"]["legs"][0];
    let shape = leg["shape"].as_str().ok_or_else(|| anyhow::anyhow!("no route"))?;
    let length = leg["summary"]["length"].as_f64().unwrap_or(0.0) * 1000.0;
    Ok((length, decode(shape)))
}

/// Valhalla's encoded polyline, six decimals.
fn decode(shape: &str) -> Vec<[f64; 2]> {
    let mut bytes = shape.bytes();
    let mut value = |previous: i64| -> Option<i64> {
        let (mut result, mut shift) = (0i64, 0);
        loop {
            let b = bytes.next()? as i64 - 63;
            result |= (b & 31) << shift;
            shift += 5;
            // A corrupted shape must not shift past the number.
            if b < 32 || shift > 55 {
                break;
            }
        }
        Some(previous.saturating_add(if result & 1 == 1 { !(result >> 1) } else { result >> 1 }))
    };
    let (mut lat, mut lon) = (0, 0);
    let mut points = Vec::new();
    while let Some(y) = value(lat) {
        let Some(x) = value(lon) else { break };
        (lat, lon) = (y, x);
        points.push([y as f64 / 1e6, x as f64 / 1e6]);
    }
    points
}

pub fn summary(all: &Cameras, failed: usize) {
    println!(
        "{} cameras ({} with a direction, {} red light), {} sections, {failed} sections left out",
        all.cameras.len(),
        all.cameras.iter().filter(|c| c.bearing.is_some()).count(),
        all.cameras.iter().filter(|c| c.red_light).count(),
        all.sections.len(),
    );
}

/// The node's file, and how many sections had to be left out of it.
pub fn build(found: &Found, router: Option<&str>) -> (Cameras, usize) {
    let Found { enforcements, tagged, places, segments } = found;
    let mut cameras: HashMap<i64, Camera> = HashMap::new();
    for (id, tags) in tagged {
        let Some(&(lat, lon)) = places.get(id) else { continue };
        let watched = tags.direction.as_deref().and_then(|d| match d {
            "forward" | "backward" => {
                let (a, b) = segments.get(id)?;
                let along = bearing(*places.get(a)?, *places.get(b)?);
                Some(if d == "forward" { along } else { (along + 180.0) % 360.0 })
            }
            // A compass direction is where the camera points, which is against the traffic it watches.
            _ => compass(d).map(|degrees| (degrees + 180.0) % 360.0),
        });
        cameras.insert(
            *id,
            Camera { id: format!("n{id}"), red_light: false, lat, lon, bearing: watched, limit: tags.limit, reports: 0, doubtful: false },
        );
    }

    let mut sections = Vec::new();
    let mut failed = 0;
    for e in enforcements {
        let at = |id: Option<i64>| id.and_then(|i| places.get(&i).copied());
        match e.kind.as_str() {
            "maxspeed" | "traffic_signals" => {
                for device in &e.devices {
                    let Some(&(lat, lon)) = places.get(device) else { continue };
                    let towards = at(e.from)
                        .filter(|f| metres(f.0, f.1, lat, lon) > 1.0)
                        .map(|f| bearing(f, (lat, lon)))
                        .or_else(|| at(e.to).filter(|t| metres(t.0, t.1, lat, lon) > 1.0).map(|t| bearing((lat, lon), t)));
                    let camera = cameras.entry(*device).or_insert(Camera {
                        id: format!("n{device}"),
                        red_light: false,
                        lat,
                        lon,
                        bearing: None,
                        limit: None,
                        reports: 0,
                        doubtful: false,
                    });
                    camera.red_light |= e.kind == "traffic_signals";
                    camera.limit = camera.limit.or(e.limit);
                    // The relation says which traffic is watched, which beats a guess from the camera's facing.
                    camera.bearing = towards.or(camera.bearing);
                }
            }
            "average_speed" => {
                let (Some(router), Some(from), Some(to)) = (router, at(e.from), at(e.to)) else {
                    failed += 1;
                    continue;
                };
                // The section's own cameras are not point cameras.
                for device in &e.devices {
                    cameras.remove(device);
                }
                match road(router, from, to) {
                    // A road far longer than the gap means a wrong snap: better no section than a wrong one.
                    Ok((length, shape))
                        if length > 200.0 && length < 40_000.0 && length < 3.0 * metres(from.0, from.1, to.0, to.1) =>
                    {
                        sections.push(Section { id: format!("r{}", e.id), limit: e.limit, length, shape })
                    }
                    _ => failed += 1,
                }
            }
            _ => {}
        }
    }

    let mut all = Cameras { cameras: cameras.into_values().collect(), sections };
    all.cameras.sort_by(|a, b| a.id.cmp(&b.id));
    all.sections.sort_by(|a, b| a.id.cmp(&b.id));
    (all, failed)
}

#[cfg(test)]
mod parsing {
    #[test]
    fn a_corrupted_shape_is_read_as_far_as_it_goes() {
        // Characters that keep saying "more follows", which once shifted past the number.
        for junk in ["~~~~~~~~~~~~~~~~~~~~~~~~", "\u{7f}\u{7f}\u{7f}\u{7f}", "", "?", "é€漢字"] {
            super::decode(junk);
            super::decode(&junk.repeat(100));
        }
    }
}

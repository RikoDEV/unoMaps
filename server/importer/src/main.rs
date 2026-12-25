//! Speed cameras and average-speed sections from an OpenStreetMap extract, for the node to serve.
//!
//! unomaps-importer poland.osm.pbf cameras.json [http://127.0.0.1:8002]
//!
//! The router gives each section its road and length; without one, sections are left out.
//!
//! unomaps-importer --restrictions poland.osm.pbf restrictions.json
//!
//! writes the limits for lorries instead, and
//!
//! unomaps-importer --places poland.osm.pbf places
//!
//! the folder of places and addresses that phones search without a connection.

mod places;
mod restrictions;

use std::collections::{HashMap, HashSet};

use osmpbf::{Element, ElementReader, RelMemberType};
use unomaps_core::cameras::{Camera, Cameras, Section};
use unomaps_core::geo::metres;

type Point = (f64, f64);

#[derive(Default)]
struct Enforcement {
    id: i64,
    kind: String,
    limit: Option<u32>,
    from: Option<i64>,
    to: Option<i64>,
    devices: Vec<i64>,
}

struct Tagged {
    limit: Option<u32>,
    direction: Option<String>,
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

fn each(path: &str, mut with: impl FnMut(Element)) -> anyhow::Result<()> {
    ElementReader::from_path(path)?.for_each(&mut with)?;
    Ok(())
}

/// The road from one point to another: its length in metres and its shape.
fn road(router: &str, from: Point, to: Point) -> anyhow::Result<(f64, Vec<[f64; 2]>)> {
    let request = serde_json::json!({
        "locations": [{ "lat": from.0, "lon": from.1 }, { "lat": to.0, "lon": to.1 }],
        "costing": "auto",
        "directions_type": "none",
    });
    let answer: serde_json::Value = ureq::post(format!("{router}/route")).send_json(&request)?.body_mut().read_json()?;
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

fn main() -> anyhow::Result<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if let [flag, input, output] = args.as_slice()
        && flag == "--restrictions"
    {
        return restrictions::run(input, output);
    }
    if let [flag, input, output] = args.as_slice()
        && flag == "--places"
    {
        let (lines, files) = places::write(input, std::path::Path::new(output))?;
        println!("{lines} places in {files} files");
        return Ok(());
    }
    let [input, output, rest @ ..] = args.as_slice() else {
        anyhow::bail!("usage: unomaps-importer [--restrictions|--places] <extract.osm.pbf> <out> [router]");
    };

    // Relations come last in an extract but say which nodes matter, so they are read first.
    let mut enforcements = Vec::new();
    each(input, |element| {
        let Element::Relation(relation) = element else { return };
        let tags: HashMap<&str, &str> = relation.tags().collect();
        if tags.get("type") != Some(&"enforcement") {
            return;
        }
        let mut e = Enforcement {
            id: relation.id(),
            kind: tags.get("enforcement").copied().unwrap_or_default().to_string(),
            limit: tags.get("maxspeed").and_then(|v| v.parse().ok()),
            ..Default::default()
        };
        for member in relation.members() {
            if member.member_type != RelMemberType::Node {
                continue;
            }
            match member.role() {
                Ok("from") => e.from = Some(member.member_id),
                Ok("to") => e.to = Some(member.member_id),
                Ok("device") => e.devices.push(member.member_id),
                _ => {}
            }
        }
        enforcements.push(e);
    })?;
    let wanted: HashSet<i64> =
        enforcements.iter().flat_map(|e| e.devices.iter().copied().chain(e.from).chain(e.to)).collect();

    let mut places: HashMap<i64, Point> = HashMap::new();
    let mut tagged: HashMap<i64, Tagged> = HashMap::new();
    each(input, |element| {
        let (id, at, tags): (i64, Point, Vec<(&str, &str)>) = match &element {
            Element::Node(n) => (n.id(), (n.lat(), n.lon()), n.tags().collect()),
            Element::DenseNode(n) => (n.id(), (n.lat(), n.lon()), n.tags().collect()),
            _ => return,
        };
        let camera = tags.contains(&("highway", "speed_camera"));
        if camera {
            let get = |key| tags.iter().find(|t| t.0 == key).map(|t| t.1);
            tagged.insert(
                id,
                Tagged {
                    limit: get("maxspeed").and_then(|v| v.parse().ok()),
                    direction: get("direction").or_else(|| get("camera:direction")).map(str::to_string),
                },
            );
        }
        if camera || wanted.contains(&id) {
            places.insert(id, at);
        }
    })?;

    // "forward" and "backward" are relative to the way the node is on: find its neighbours there.
    let relative: HashSet<i64> = tagged
        .iter()
        .filter(|(_, t)| matches!(t.direction.as_deref(), Some("forward" | "backward")))
        .map(|(id, _)| *id)
        .collect();
    let mut segments: HashMap<i64, (i64, i64)> = HashMap::new();
    each(input, |element| {
        let Element::Way(way) = element else { return };
        if !way.tags().any(|t| t.0 == "highway") {
            return;
        }
        let nodes: Vec<i64> = way.refs().collect();
        for (i, node) in nodes.iter().enumerate() {
            if relative.contains(node) && nodes.len() > 1 {
                segments.insert(*node, (nodes[i.saturating_sub(1)], nodes[(i + 1).min(nodes.len() - 1)]));
            }
        }
    })?;
    let ends: HashSet<i64> = segments.values().flat_map(|(a, b)| [*a, *b]).collect();
    each(input, |element| match element {
        Element::Node(n) if ends.contains(&n.id()) => drop(places.insert(n.id(), (n.lat(), n.lon()))),
        Element::DenseNode(n) if ends.contains(&n.id()) => drop(places.insert(n.id(), (n.lat(), n.lon()))),
        _ => {}
    })?;

    let mut cameras: HashMap<i64, Camera> = HashMap::new();
    for (id, tags) in &tagged {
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
            Camera { id: format!("n{id}"), red_light: false, lat, lon, bearing: watched, limit: tags.limit, reports: 0 },
        );
    }

    let mut sections = Vec::new();
    let mut failed = 0;
    for e in &enforcements {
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
                    });
                    camera.red_light |= e.kind == "traffic_signals";
                    camera.limit = camera.limit.or(e.limit);
                    // The relation says which traffic is watched, which beats a guess from the camera's facing.
                    camera.bearing = towards.or(camera.bearing);
                }
            }
            "average_speed" => {
                let (Some(router), Some(from), Some(to)) = (rest.first(), at(e.from), at(e.to)) else {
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
    std::fs::write(output, serde_json::to_vec(&all)?)?;
    println!(
        "{} cameras ({} with a direction, {} red light), {} sections, {failed} sections left out",
        all.cameras.len(),
        all.cameras.iter().filter(|c| c.bearing.is_some()).count(),
        all.cameras.iter().filter(|c| c.red_light).count(),
        all.sections.len(),
    );
    Ok(())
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

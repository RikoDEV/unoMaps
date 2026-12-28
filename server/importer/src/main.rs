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
//!
//! unomaps-importer --refresh cameras.json http://127.0.0.1:8002
//!
//! asks an Overpass server for the cameras and sections as they are now and replaces the file, without an extract.

mod places;
mod refresh;
mod restrictions;

use std::collections::{HashMap, HashSet};
use std::time::Duration;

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

impl Enforcement {
    /// None for a relation that is not one. Members are the relation's nodes, with their roles.
    fn read<'a>(id: i64, tags: &HashMap<&str, &str>, members: impl Iterator<Item = (&'a str, i64)>) -> Option<Enforcement> {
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
    fn read(tags: &HashMap<&str, &str>) -> Option<Tagged> {
        (tags.get("highway") == Some(&"speed_camera")).then(|| Tagged {
            limit: tags.get("maxspeed").and_then(|v| v.parse().ok()),
            direction: tags.get("direction").or_else(|| tags.get("camera:direction")).map(|d| d.to_string()),
        })
    }
}

/// What the map says about cameras, before it is made into the node's file.
#[derive(Default)]
struct Found {
    enforcements: Vec<Enforcement>,
    tagged: HashMap<i64, Tagged>,
    places: HashMap<i64, Point>,
    /// For cameras whose direction is relative to their way: the nodes before and after them there.
    segments: HashMap<i64, (i64, i64)>,
}

fn relative(tagged: &HashMap<i64, Tagged>) -> HashSet<i64> {
    let along = |t: &Tagged| matches!(t.direction.as_deref(), Some("forward" | "backward"));
    tagged.iter().filter(|(_, t)| along(t)).map(|(id, _)| *id).collect()
}

fn neighbours(way: &[i64], relative: &HashSet<i64>, segments: &mut HashMap<i64, (i64, i64)>) {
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
    if let [flag, output, router] = args.as_slice()
        && flag == "--refresh"
    {
        return refresh::run(std::path::Path::new(output), router);
    }
    let [input, output, rest @ ..] = args.as_slice() else {
        anyhow::bail!("usage: unomaps-importer [--restrictions|--places] <extract.osm.pbf> <out> [router], or --refresh <cameras.json> <router>");
    };

    let (all, failed) = build(&from_extract(input)?, rest.first().map(String::as_str));
    std::fs::write(output, serde_json::to_vec(&all)?)?;
    summary(&all, failed);
    Ok(())
}

fn summary(all: &Cameras, failed: usize) {
    println!(
        "{} cameras ({} with a direction, {} red light), {} sections, {failed} sections left out",
        all.cameras.len(),
        all.cameras.iter().filter(|c| c.bearing.is_some()).count(),
        all.cameras.iter().filter(|c| c.red_light).count(),
        all.sections.len(),
    );
}

fn from_extract(input: &str) -> anyhow::Result<Found> {
    // Relations come last in an extract but say which nodes matter, so they are read first.
    let mut enforcements = Vec::new();
    each(input, |element| {
        let Element::Relation(relation) = element else { return };
        let nodes = relation.members().filter(|m| m.member_type == RelMemberType::Node);
        let nodes = nodes.filter_map(|m| Some((m.role().ok()?, m.member_id)));
        enforcements.extend(Enforcement::read(relation.id(), &relation.tags().collect(), nodes));
    })?;
    let wanted: HashSet<i64> =
        enforcements.iter().flat_map(|e| e.devices.iter().copied().chain(e.from).chain(e.to)).collect();

    let mut places: HashMap<i64, Point> = HashMap::new();
    let mut tagged: HashMap<i64, Tagged> = HashMap::new();
    each(input, |element| {
        let (id, at, tags): (i64, Point, HashMap<&str, &str>) = match &element {
            Element::Node(n) => (n.id(), (n.lat(), n.lon()), n.tags().collect()),
            Element::DenseNode(n) => (n.id(), (n.lat(), n.lon()), n.tags().collect()),
            _ => return,
        };
        let camera = Tagged::read(&tags);
        let wanted = camera.is_some() || wanted.contains(&id);
        tagged.extend(camera.map(|c| (id, c)));
        if wanted {
            places.insert(id, at);
        }
    })?;

    // "forward" and "backward" are relative to the way the node is on: find its neighbours there.
    let relative = relative(&tagged);
    let mut segments: HashMap<i64, (i64, i64)> = HashMap::new();
    each(input, |element| {
        let Element::Way(way) = element else { return };
        if !way.tags().any(|t| t.0 == "highway") {
            return;
        }
        neighbours(&way.refs().collect::<Vec<_>>(), &relative, &mut segments);
    })?;
    let ends: HashSet<i64> = segments.values().flat_map(|(a, b)| [*a, *b]).collect();
    each(input, |element| match element {
        Element::Node(n) if ends.contains(&n.id()) => drop(places.insert(n.id(), (n.lat(), n.lon()))),
        Element::DenseNode(n) if ends.contains(&n.id()) => drop(places.insert(n.id(), (n.lat(), n.lon()))),
        _ => {}
    })?;
    Ok(Found { enforcements, tagged, places, segments })
}

/// The node's file, and how many sections had to be left out of it.
fn build(found: &Found, router: Option<&str>) -> (Cameras, usize) {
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
            Camera { id: format!("n{id}"), red_light: false, lat, lon, bearing: watched, limit: tags.limit, reports: 0 },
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

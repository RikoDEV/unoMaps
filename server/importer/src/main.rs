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
use unomaps_importer::{Enforcement, Found, Point, Tagged, build, neighbours, relative, summary};

fn each(path: &str, mut with: impl FnMut(Element)) -> anyhow::Result<()> {
    ElementReader::from_path(path)?.for_each(&mut with)?;
    Ok(())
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

    let (all, failed) = build(&from_extract(input)?, rest.first().map(String::as_str));
    std::fs::write(output, serde_json::to_vec(&all)?)?;
    summary(&all, failed);
    Ok(())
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

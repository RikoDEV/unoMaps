//! Lorry limits from an OpenStreetMap extract, and the places a road passes under a bridge with no height recorded.

use std::collections::{HashMap, HashSet};

use osmpbf::{Element, ElementReader};
use unomaps_core::geo::metres;
use unomaps_core::truck::{LimitKind, Restriction};

type Point = (f64, f64);

/// Metres of road kept around a crossing or a barrier.
const AROUND: f64 = 10.0;
/// Grid squares about 500 m across, to find the bridges near a piece of road.
const SQUARE: f64 = 0.005;
/// The bridge segments of each square, with their layers.
type Bridges = HashMap<(i32, i32), Vec<(Point, Point, i32)>>;

const DRIVABLE: [&str; 15] = [
    "motorway", "motorway_link", "trunk", "trunk_link", "primary", "primary_link", "secondary", "secondary_link",
    "tertiary", "tertiary_link", "unclassified", "residential", "living_street", "service", "road",
];

struct Way {
    id: i64,
    nodes: Vec<i64>,
    layer: i32,
    bridge: bool,
    road: bool,
    /// The limits the tags give: kind, value, conditional.
    limits: Vec<(LimitKind, Option<f64>, bool)>,
    height_known: bool,
}

/// A length in metres: "3.5", "3,5 m" or feet and inches.
fn length(text: &str) -> Option<f64> {
    let text = text.trim().replace(',', ".");
    if let Some((feet, inches)) = text.split_once('\'') {
        let inches = inches.trim_end_matches('"').trim();
        let inches: f64 = if inches.is_empty() { 0.0 } else { inches.parse().ok()? };
        return Some(feet.trim().parse::<f64>().ok()? * 0.3048 + inches * 0.0254);
    }
    text.trim_end_matches('m').trim().parse().ok().filter(|v| *v > 0.0)
}

/// A weight in tonnes: "7.5", "7.5 t" or "3500 kg".
fn weight(text: &str) -> Option<f64> {
    let text = text.trim().replace(',', ".");
    let value = match text.strip_suffix("kg") {
        Some(kilograms) => kilograms.trim().parse::<f64>().ok()? / 1000.0,
        None => text.trim_end_matches('t').trim().parse().ok()?,
    };
    Some(value).filter(|v| *v > 0.0)
}

/// The limits a set of tags puts on lorries. Where a signed and a physical limit differ, the lower one holds.
fn limits(tags: &HashMap<&str, &str>) -> Vec<(LimitKind, Option<f64>, bool)> {
    let mut found = Vec::new();
    type Parse = fn(&str) -> Option<f64>;
    let measured: [(LimitKind, &[&str], Parse); 5] = [
        (LimitKind::Height, &["maxheight", "maxheight:physical", "maxheight:hgv"], length),
        (LimitKind::Width, &["maxwidth", "maxwidth:physical", "maxwidth:hgv"], length),
        (LimitKind::Length, &["maxlength", "maxlength:hgv"], length),
        (LimitKind::Weight, &["maxweight", "maxweightrating", "maxweight:hgv", "maxweightrating:hgv"], weight),
        (LimitKind::AxleLoad, &["maxaxleload"], weight),
    ];
    for (kind, keys, parse) in measured {
        if let Some(lowest) = keys.iter().filter_map(|k| parse(tags.get(k)?)).reduce(f64::min) {
            found.push((kind, Some(lowest), false));
        }
        // "7.5 @ (Mo-Fr 06:00-18:00)": the number before the condition.
        let conditional = keys.iter().filter_map(|k| {
            let text = tags.get(format!("{k}:conditional").as_str())?;
            parse(text.split('@').next()?)
        });
        if let Some(lowest) = conditional.reduce(f64::min) {
            found.push((kind, Some(lowest), true));
        }
    }
    for (kind, key) in [(LimitKind::NoTrucks, "hgv"), (LimitKind::NoHazmat, "hazmat")] {
        match tags.get(key) {
            Some(&"no") => found.push((kind, None, false)),
            // Allowed to or through only for some.
            Some(&("destination" | "delivery")) if kind == LimitKind::NoTrucks => found.push((kind, None, true)),
            _ => {}
        }
        if tags.get(format!("{key}:conditional").as_str()).is_some_and(|v| v.trim_start().starts_with("no")) {
            found.push((kind, None, true));
        }
    }
    found
}

fn way(way: &osmpbf::Way) -> Option<Way> {
    let tags: HashMap<&str, &str> = way.tags().collect();
    let road = tags.get("highway").is_some_and(|h| DRIVABLE.contains(h));
    let bridge = tags.get("bridge").is_some_and(|b| *b != "no")
        && (tags.contains_key("highway") || tags.contains_key("railway"));
    if !road && !bridge {
        return None;
    }
    let layer = tags.get("layer").and_then(|l| l.parse().ok()).unwrap_or(i32::from(bridge));
    Some(Way {
        id: way.id(),
        nodes: way.refs().collect(),
        layer,
        bridge,
        road,
        limits: if road { limits(&tags) } else { Vec::new() },
        height_known: tags.get("maxheight").is_some_and(|h| length(h).is_some() || *h == "default" || *h == "none"),
    })
}

/// Where the two pieces cross, as how far along `a`–`b` it is; touching ends do not count.
fn crossing(a: Point, b: Point, c: Point, d: Point) -> Option<f64> {
    let (r, s) = ((b.0 - a.0, b.1 - a.1), (d.0 - c.0, d.1 - c.1));
    let cross = r.0 * s.1 - r.1 * s.0;
    if cross.abs() < 1e-18 {
        return None;
    }
    let t = ((c.0 - a.0) * s.1 - (c.1 - a.1) * s.0) / cross;
    let u = ((c.0 - a.0) * r.1 - (c.1 - a.1) * r.0) / cross;
    let inside = |v: f64| v > 1e-6 && v < 1.0 - 1e-6;
    (inside(t) && inside(u)).then_some(t)
}

/// A short piece of the road `a`–`b` around the point `t` of the way along it.
fn piece(a: Point, b: Point, t: f64) -> Vec<[f64; 2]> {
    let half = (AROUND / metres(a.0, a.1, b.0, b.1).max(1.0)).min(0.5);
    [(t - half).max(0.0), (t + half).min(1.0)]
        .iter()
        .map(|t| rounded((a.0 + (b.0 - a.0) * t, a.1 + (b.1 - a.1) * t)))
        .collect()
}

fn rounded(p: Point) -> [f64; 2] {
    [(p.0 * 1e6).round() / 1e6, (p.1 * 1e6).round() / 1e6]
}

fn squares(a: Point, b: Point) -> impl Iterator<Item = (i32, i32)> {
    let at = |v: f64| (v / SQUARE).floor() as i32;
    let (rows, columns) = (at(a.0.min(b.0))..=at(a.0.max(b.0)), at(a.1.min(b.1))..=at(a.1.max(b.1)));
    rows.flat_map(move |r| columns.clone().map(move |c| (r, c)))
}

/// Builds the index from the ways and barriers read, given where their points are.
fn index(ways: &[Way], barriers: &HashMap<i64, f64>, place: &HashMap<i64, Point>) -> Vec<Restriction> {
    let points = |way: &Way| way.nodes.iter().filter_map(|n| place.get(n).copied()).collect::<Vec<_>>();
    let mut found = Vec::new();

    let mut bridges = Bridges::new();
    for way in ways.iter().filter(|w| w.bridge) {
        for pair in points(way).windows(2) {
            for square in squares(pair[0], pair[1]) {
                bridges.entry(square).or_default().push((pair[0], pair[1], way.layer));
            }
        }
    }

    for way in ways.iter().filter(|w| w.road) {
        let shape = points(way);
        for (kind, value, conditional) in &way.limits {
            let code = format!("{kind:?}{}", if *conditional { "c" } else { "" });
            found.push(Restriction {
                id: format!("w{}-{code}", way.id),
                kind: *kind,
                value: *value,
                conditional: *conditional,
                shape: shape.iter().map(|p| rounded(*p)).collect(),
            });
        }
        // A height barrier is a node on the road.
        for (i, node) in way.nodes.iter().enumerate() {
            let (Some(&height), Some(&at)) = (barriers.get(node), place.get(node)) else { continue };
            let beside = if i > 0 { way.nodes[i - 1] } else { way.nodes.get(1).copied().unwrap_or(*node) };
            let Some(&beside) = place.get(&beside) else { continue };
            found.push(Restriction {
                id: format!("n{node}"),
                kind: LimitKind::Height,
                value: Some(height),
                conditional: false,
                shape: piece(beside, at, 1.0),
            });
        }
        if way.height_known {
            continue;
        }
        for (i, pair) in shape.windows(2).enumerate() {
            let under = squares(pair[0], pair[1])
                .flat_map(|s| bridges.get(&s).map(Vec::as_slice).unwrap_or_default())
                .filter(|(_, _, layer)| *layer > way.layer)
                .find_map(|(c, d, _)| crossing(pair[0], pair[1], *c, *d));
            if let Some(t) = under {
                found.push(Restriction {
                    id: format!("u{}-{i}", way.id),
                    kind: LimitKind::UnknownHeight,
                    value: None,
                    conditional: false,
                    shape: piece(pair[0], pair[1], t),
                });
            }
        }
    }
    found
}

fn each(path: &str, mut with: impl FnMut(Element)) -> anyhow::Result<()> {
    ElementReader::from_path(path)?.for_each(&mut with)?;
    Ok(())
}

pub fn run(input: &str, output: &str) -> anyhow::Result<()> {
    let mut ways = Vec::new();
    each(input, |element| {
        if let Element::Way(w) = element {
            ways.extend(way(&w));
        }
    })?;
    let wanted: HashSet<i64> = ways.iter().flat_map(|w| w.nodes.iter().copied()).collect();
    let mut place: HashMap<i64, Point> = HashMap::with_capacity(wanted.len());
    let mut barriers = HashMap::new();
    each(input, |element| {
        let (id, at, tags): (i64, Point, Vec<(&str, &str)>) = match &element {
            Element::Node(n) => (n.id(), (n.lat(), n.lon()), n.tags().collect()),
            Element::DenseNode(n) => (n.id(), (n.lat(), n.lon()), n.tags().collect()),
            _ => return,
        };
        if !wanted.contains(&id) {
            return;
        }
        place.insert(id, at);
        if let Some(height) = tags.iter().find(|t| t.0 == "maxheight").and_then(|t| length(t.1)) {
            barriers.insert(id, height);
        }
    })?;
    let found = index(&ways, &barriers, &place);
    let count = |kind| found.iter().filter(|r| r.kind == kind).count();
    println!(
        "{} limits: {} height, {} weight, {} no lorries, {} underpasses of unknown height",
        found.len(),
        count(LimitKind::Height),
        count(LimitKind::Weight),
        count(LimitKind::NoTrucks),
        count(LimitKind::UnknownHeight),
    );
    std::fs::write(output, serde_json::to_vec(&found)?)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_the_tags() {
        assert_eq!((length("3,5 m"), length("default")), (Some(3.5), None));
        assert!((length("12'6\"").unwrap() - 3.81).abs() < 1e-9);
        assert_eq!((weight("3500 kg"), weight("7.5 t")), (Some(3.5), Some(7.5)));
        let tags = HashMap::from([
            ("maxheight", "3.8"),
            ("maxheight:physical", "3.6"),
            ("maxweight:conditional", "7.5 @ (Mo-Fr)"),
            ("hgv", "destination"),
        ]);
        assert_eq!(
            limits(&tags),
            [
                (LimitKind::Height, Some(3.6), false),
                (LimitKind::Weight, Some(7.5), true),
                (LimitKind::NoTrucks, None, true),
            ]
        );
    }

    #[test]
    fn a_road_under_a_bridge_without_a_height_is_marked_unknown() {
        let way = |id, nodes: &[i64], layer, bridge, height_known| Way {
            id,
            nodes: nodes.to_vec(),
            layer,
            bridge,
            road: true,
            limits: Vec::new(),
            height_known,
        };
        let place = HashMap::from([
            (1, (52.0, 21.0)),
            (2, (52.002, 21.0)),
            (3, (52.001, 20.999)),
            (4, (52.001, 21.001)),
        ]);
        let ways = [way(10, &[1, 2], 0, false, false), way(20, &[3, 4], 1, true, false)];
        let found = index(&ways, &HashMap::new(), &place);
        assert_eq!(found.len(), 1);
        assert_eq!((found[0].id.as_str(), found[0].kind), ("u10-0", LimitKind::UnknownHeight));
        assert!((found[0].shape[0][0] - 52.001).abs() < 2e-4);
        let known = [way(10, &[1, 2], 0, false, true), way(20, &[3, 4], 1, true, false)];
        assert!(index(&known, &HashMap::new(), &place).is_empty());
    }
}

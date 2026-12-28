//! Places, streets and addresses from an OpenStreetMap extract, for phones to search without a connection. One
//! compressed list of tab-separated lines per half-degree square: name, kind, street, number, town, latitude,
//! longitude, opening hours, phone, website, `hgv` where lorries are welcome, and a few more tags as `key=value` pairs
//! parted by the unit separator. The phone builds its own index.

use std::collections::{HashMap, HashSet};
use std::fs::File;
use std::io::{BufWriter, Write};
use std::path::Path;

use flate2::Compression;
use flate2::write::GzEncoder;
use osmpbf::{Element, ElementReader};

/// Tags that make a named thing worth finding, the first that applies giving its kind.
const KINDS: [&str; 11] =
    ["amenity", "shop", "tourism", "leisure", "office", "historic", "craft", "healthcare", "railway", "aeroway", "highway"];

/// Found by kind on the map even with no name of their own.
const NAMELESS: [&str; 6] =
    ["amenity=fuel", "amenity=parking", "amenity=charging_station", "amenity=atm", "amenity=pharmacy", "shop=car_repair"];

/// What else is kept of the tags, for a place's page and for searching by cuisine.
const EXTRAS: [&str; 11] = [
    "cuisine", "takeaway", "delivery", "outdoor_seating", "wheelchair", "internet_access", "brand", "wikipedia", "wikidata",
    "wikimedia_commons", "image",
];

/// One line to be, still without its position.
#[derive(Default, Debug, PartialEq)]
pub struct Entry {
    name: String,
    kind: String,
    street: String,
    number: String,
    town: String,
    hours: String,
    phone: String,
    website: String,
    hgv: bool,
    extras: String,
}

/// What a thing with these tags is listed as; none for what nobody looks for.
pub fn entry(tags: &HashMap<&str, &str>) -> Option<Entry> {
    // A tab or a line break inside a value would break the list.
    let get = |key: &str| tags.get(key).map_or_else(String::new, |v| v.split_whitespace().collect::<Vec<_>>().join(" "));
    let kind = KINDS.iter().find_map(|&key| {
        let value = tags.get(key)?;
        let wanted = match key {
            // Of the roads and the railway, only the places one stops at.
            "highway" => matches!(*value, "rest_area" | "services"),
            "railway" => matches!(*value, "station" | "halt"),
            _ => true,
        };
        wanted.then(|| format!("{key}={value}"))
    });
    let place = tags.get("place").filter(|p| matches!(**p, "city" | "town" | "village" | "suburb" | "hamlet"));
    let mut found = Entry {
        name: get("name"),
        kind: place.map(|p| format!("place={p}")).or(kind).unwrap_or_default(),
        street: get("addr:street"),
        number: get("addr:housenumber"),
        town: get("addr:city"),
        hours: get("opening_hours"),
        phone: get("phone"),
        website: get("website"),
        hgv: matches!(tags.get("hgv"), Some(&("yes" | "designated"))),
        extras: {
            let menu = ["website:menu", "contact:menu", "menu:url"].into_iter().map(get).find(|v| !v.is_empty());
            EXTRAS
                .into_iter()
                .map(|key| (key, get(key)))
                .chain(menu.map(|url| ("menu", url)))
                .filter(|(_, value)| !value.is_empty())
                .map(|(key, value)| format!("{key}={value}"))
                .collect::<Vec<_>>()
                .join("\u{1f}")
        },
    };
    if found.name.is_empty() {
        found.name = get("brand");
    }
    if found.phone.is_empty() {
        found.phone = get("contact:phone");
    }
    if found.website.is_empty() {
        found.website = get("contact:website");
    }
    // Where there are no streets, houses are numbered by the village.
    if found.street.is_empty() && !found.number.is_empty() {
        found.street = get("addr:place");
    }
    if found.kind == "amenity=parking" && tags.get("access") == Some(&"private") {
        return None;
    }
    let listed = !found.kind.is_empty() && (!found.name.is_empty() || NAMELESS.contains(&found.kind.as_str()));
    let addressed = !found.number.is_empty() && !found.street.is_empty();
    (listed || addressed).then_some(found)
}

/// The square a position falls in, as the files are named.
pub fn square(lat: f64, lon: f64) -> String {
    format!("{}_{}", ((lat + 90.0) * 2.0) as u32, ((lon + 180.0) * 2.0) as u32)
}

type Point = (f64, f64);

/// Towns by tenth of a degree, to say which one a street or a nameless address lies in.
#[derive(Default)]
struct Towns(HashMap<(i32, i32), Vec<(Point, String)>>);

impl Towns {
    fn bucket((lat, lon): Point) -> (i32, i32) {
        ((lat * 10.0).floor() as i32, (lon * 10.0).floor() as i32)
    }

    fn add(&mut self, at: Point, name: String) {
        self.0.entry(Self::bucket(at)).or_default().push((at, name));
    }

    fn nearest(&self, at: Point) -> Option<&str> {
        let (row, column) = Self::bucket(at);
        let far = |p: Point| (p.0 - at.0).powi(2) + ((p.1 - at.1) * at.0.to_radians().cos()).powi(2);
        (-1..=1)
            .flat_map(|i| (-1..=1).map(move |j| (row + i, column + j)))
            .filter_map(|bucket| self.0.get(&bucket))
            .flatten()
            .min_by(|a, b| far(a.0).total_cmp(&far(b.0)))
            .map(|(_, name)| name.as_str())
    }
}

/// A way that will be listed: what it is, and a few of its points to place it by.
struct Way {
    entry: Entry,
    points: Vec<i64>,
}

struct Lists {
    folder: std::path::PathBuf,
    open: HashMap<String, GzEncoder<BufWriter<File>>>,
    towns: Towns,
    /// Streets are many ways each: one line for each name about every two kilometres.
    streets: HashSet<(String, i32, i32)>,
    written: usize,
}

impl Lists {
    fn write(&mut self, mut entry: Entry, at: Point) -> std::io::Result<()> {
        if entry.kind == "street" && !self.streets.insert((entry.name.clone(), (at.0 * 50.0) as i32, (at.1 * 30.0) as i32)) {
            return Ok(());
        }
        if entry.town.is_empty() && !entry.kind.starts_with("place=") {
            entry.town = self.towns.nearest(at).unwrap_or_default().to_string();
        }
        let square = square(at.0, at.1);
        if !self.open.contains_key(&square) {
            let file = File::create(self.folder.join(format!("{square}.tsv.gz")))?;
            self.open.insert(square.clone(), GzEncoder::new(BufWriter::new(file), Compression::default()));
        }
        let Entry { name, kind, street, number, town, hours, phone, website, hgv, extras } = entry;
        writeln!(
            self.open.get_mut(&square).expect("opened above"),
            "{name}\t{kind}\t{street}\t{number}\t{town}\t{:.5}\t{:.5}\t{hours}\t{phone}\t{website}\t{}\t{extras}",
            at.0,
            at.1,
            if hgv { "hgv" } else { "" },
        )?;
        self.written += 1;
        Ok(())
    }
}

/// Writes the lists of `extract` into `folder`; returns how many lines and files.
pub fn write(extract: &str, folder: &Path) -> anyhow::Result<(usize, usize)> {
    // The extract is read three times: a way's points are only numbers until their nodes are read, and towns have to
    // be known before anything can be said to lie in one.
    let mut ways = Vec::new();
    ElementReader::from_path(extract)?.for_each(|element| {
        let Element::Way(way) = element else { return };
        let tags: HashMap<&str, &str> = way.tags().collect();
        let listed = entry(&tags).or_else(|| {
            let name = tags.get("name")?;
            tags.get("highway").filter(|h| !matches!(**h, "footway" | "path" | "cycleway" | "steps"))?;
            entry_of_street(name)
        });
        if let Some(entry) = listed {
            let refs: Vec<i64> = way.refs().collect();
            let points = (0..4).filter_map(|i| refs.get(i * refs.len() / 4).copied()).collect();
            ways.push(Way { entry, points });
        }
    })?;

    let wanted: HashSet<i64> = ways.iter().flat_map(|w| w.points.iter().copied()).collect();
    let mut positions: HashMap<i64, Point> = HashMap::with_capacity(wanted.len());
    let mut towns = Towns::default();
    ElementReader::from_path(extract)?.for_each(|element| {
        let (id, at, tags): (i64, Point, Vec<(&str, &str)>) = match element {
            Element::Node(n) => (n.id(), (n.lat(), n.lon()), n.tags().collect()),
            Element::DenseNode(n) => (n.id(), (n.lat(), n.lon()), n.tags().collect()),
            _ => return,
        };
        if wanted.contains(&id) {
            positions.insert(id, at);
        }
        let tags: HashMap<&str, &str> = tags.into_iter().collect();
        if let (Some("city" | "town" | "village"), Some(name)) = (tags.get("place").copied(), tags.get("name")) {
            towns.add(at, (*name).to_string());
        }
    })?;

    std::fs::create_dir_all(folder)?;
    let mut lists = Lists { folder: folder.to_path_buf(), open: HashMap::new(), towns, streets: HashSet::new(), written: 0 };
    let mut failed = None;
    ElementReader::from_path(extract)?.for_each(|element| {
        let (at, tags): (Point, Vec<(&str, &str)>) = match element {
            Element::Node(n) => ((n.lat(), n.lon()), n.tags().collect()),
            Element::DenseNode(n) => ((n.lat(), n.lon()), n.tags().collect()),
            _ => return,
        };
        if tags.is_empty() {
            return;
        }
        if let Some(entry) = entry(&tags.into_iter().collect()) {
            failed = failed.take().or(lists.write(entry, at).err());
        }
    })?;
    for Way { entry, points } in ways {
        let known: Vec<Point> = points.iter().filter_map(|id| positions.get(id).copied()).collect();
        if known.is_empty() {
            continue;
        }
        // The middle of a building; for a street, a point on it.
        let at = if entry.kind == "street" {
            known[known.len() / 2]
        } else {
            let n = known.len() as f64;
            (known.iter().map(|p| p.0).sum::<f64>() / n, known.iter().map(|p| p.1).sum::<f64>() / n)
        };
        lists.write(entry, at)?;
    }
    if let Some(broken) = failed {
        return Err(broken.into());
    }
    let files = lists.open.len();
    for (_, list) in lists.open {
        list.finish()?.flush()?;
    }
    Ok((lists.written, files))
}

fn entry_of_street(name: &str) -> Option<Entry> {
    let name = name.split_whitespace().collect::<Vec<_>>().join(" ");
    (!name.is_empty()).then(|| Entry { name, kind: "street".into(), ..Entry::default() })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn of(tags: &[(&'static str, &'static str)]) -> Option<Entry> {
        entry(&tags.iter().copied().collect())
    }

    #[test]
    fn what_is_looked_for_is_listed() {
        let cafe = of(&[("amenity", "cafe"), ("name", "U\tZosi"), ("contact:phone", "1"), ("opening_hours", "24/7")]).unwrap();
        assert_eq!((cafe.name.as_str(), cafe.kind.as_str(), cafe.phone.as_str()), ("U Zosi", "amenity=cafe", "1"));
        assert_eq!(of(&[("amenity", "fuel"), ("hgv", "yes")]).map(|e| (e.hgv, e.name)), Some((true, String::new())));
        assert_eq!(of(&[("addr:place", "Wólka"), ("addr:housenumber", "5")]).unwrap().street, "Wólka");
        assert_eq!(of(&[("place", "village"), ("name", "Wólka")]).unwrap().kind, "place=village");
        let sushi = of(&[("amenity", "restaurant"), ("name", "A"), ("cuisine", "sushi"), ("contact:menu", "m")]).unwrap();
        assert_eq!(sushi.extras, "cuisine=sushi\u{1f}menu=m");
        assert!(of(&[("amenity", "bench")]).is_none());
        assert!(of(&[("amenity", "parking"), ("access", "private")]).is_none());
        assert!(of(&[("highway", "residential"), ("name", "Długa")]).is_none());
    }

    #[test]
    fn squares_and_towns() {
        assert_eq!(square(52.23, 21.01), "284_402");
        let mut towns = Towns::default();
        towns.add((52.23, 21.01), "Warszawa".into());
        towns.add((52.30, 21.05), "Jabłonna".into());
        assert_eq!(towns.nearest((52.29, 21.05)), Some("Jabłonna"));
        assert_eq!(towns.nearest((50.0, 19.9)), None);
    }
}

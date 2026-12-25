//! The router's graph tiles, handed out so that a phone can route by itself where it has no connection. They are
//! Valhalla's own files, under `level/…/nnn.gph`; a box on the map takes those that touch it on each of three levels.

use std::io::{BufRead, BufReader};
use flate2::read::GzDecoder;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;
use std::time::UNIX_EPOCH;

use serde::Serialize;

/// Degrees a tile covers on each level.
const SIZES: [f64; 3] = [4.0, 1.0, 0.25];

/// The most one answer carries of a tile: they run to tens of megabytes, more than a phone line takes in one go.
pub const PIECE: u64 = 4 << 20;

#[derive(Serialize, Debug, PartialEq)]
pub struct Tile {
    pub p: String,
    pub n: u64,
}

#[derive(Serialize, Debug)]
pub struct Listing {
    /// Changes when the tiles are built anew. Tiles of different builds do not fit together.
    pub version: String,
    pub tiles: Vec<Tile>,
}

/// Where a tile lies under the folder, as Valhalla names it: its number in groups of three digits.
fn path(level: usize, row: u32, column: u32) -> String {
    let columns = (360.0 / SIZES[level]) as u32;
    let rows = (180.0 / SIZES[level]) as u32;
    let digits = (rows * columns - 1).to_string().len().div_ceil(3) * 3;
    let number = format!("{:0digits$}", row * columns + column);
    let groups: Vec<&str> = (0..digits).step_by(3).map(|i| &number[i..i + 3]).collect();
    format!("{level}/{}.gph", groups.join("/"))
}

/// The tiles held that touch the box, all levels.
pub fn list(folder: &Path, south: f64, west: f64, north: f64, east: f64) -> Listing {
    let mut tiles = Vec::new();
    let mut newest = 0;
    // A box the wrong way round, or not of numbers, takes nothing.
    if south <= north && west <= east && south >= -90.0 && north < 90.0 && west >= -180.0 && east < 180.0 {
        for (level, size) in SIZES.iter().enumerate() {
            let band = |degrees: f64| (degrees / size) as u32;
            for row in band(south + 90.0)..=band(north + 90.0) {
                for column in band(west + 180.0)..=band(east + 180.0) {
                    let p = path(level, row, column);
                    let Ok(found) = folder.join(&p).metadata() else { continue };
                    newest = newest.max(day(&found));
                    tiles.push(Tile { p, n: found.len() });
                }
            }
        }
    }
    Listing { version: newest.to_string(), tiles }
}

/// The importer's lists of places touching the box: a half-degree square each, named by its row and column.
pub fn places(folder: &Path, south: f64, west: f64, north: f64, east: f64) -> Listing {
    let mut tiles = Vec::new();
    let mut newest = 0;
    if south <= north && west <= east && south >= -90.0 && north < 90.0 && west >= -180.0 && east < 180.0 {
        let half = |degrees: f64| (degrees * 2.0) as u32;
        for row in half(south + 90.0)..=half(north + 90.0) {
            for column in half(west + 180.0)..=half(east + 180.0) {
                let p = format!("{row}_{column}.tsv.gz");
                let Ok(found) = folder.join(&p).metadata() else { continue };
                newest = newest.max(day(&found));
                tiles.push(Tile { p, n: found.len() });
            }
        }
    }
    Listing { version: newest.to_string(), tiles }
}

/// The most lines of places handed out at once, and the most points that can be asked about.
const MOST: usize = 4_000;
const POINTS: usize = 60;
/// How far from a point asked about a place may stand, in degrees: some 170 m north to south and as much east to west
/// in Europe. Points arrive rounded to some 100 m.
const NEAR: (f64, f64) = (0.0015, 0.0025);

/// `at=lat,lon;lat,lon`: a few places of one area.
pub fn points(query: &str) -> Option<Vec<(f64, f64)>> {
    let points = query
        .strip_prefix("at=")?
        .split(';')
        .map(|pair| {
            let (lat, lon) = pair.split_once(',')?;
            let (lat, lon): (f64, f64) = (lat.parse().ok()?, lon.parse().ok()?);
            ((-89.0..89.0).contains(&lat) && (-179.0..179.0).contains(&lon)).then_some((lat, lon))
        })
        .collect::<Option<Vec<_>>>()?;
    let first = *points.first()?;
    let close = points.iter().all(|p| (p.0 - first.0).abs() < 0.5 && (p.1 - first.1).abs() < 0.5);
    (points.len() <= POINTS && close).then_some(points)
}

/// The lines of the lists whose place stands by one of the points and says more than what and where it is: opening
/// hours, a phone, a website or other details. For a phone that is online and has not downloaded the area.
pub fn listed(folder: &Path, points: &[(f64, f64)]) -> String {
    let lats = points.iter().map(|p| p.0);
    let lons = points.iter().map(|p| p.1);
    let south = lats.clone().fold(f64::MAX, f64::min) - NEAR.0;
    let north = lats.fold(f64::MIN, f64::max) + NEAR.0;
    let west = lons.clone().fold(f64::MAX, f64::min) - NEAR.1;
    let east = lons.fold(f64::MIN, f64::max) + NEAR.1;
    let mut found = String::new();
    let mut taken = 0;
    for tile in places(folder, south, west, north, east).tiles {
        let Ok(file) = std::fs::File::open(folder.join(&tile.p)) else { continue };
        for line in BufReader::new(GzDecoder::new(file)).lines() {
            let Ok(line) = line else { break };
            let f: Vec<&str> = line.split('\t').collect();
            let (Some(Ok(lat)), Some(Ok(lon))) = (f.get(5).map(|v| v.parse::<f64>()), f.get(6).map(|v| v.parse::<f64>()))
            else {
                continue;
            };
            let near = points.iter().any(|p| (lat - p.0).abs() <= NEAR.0 && (lon - p.1).abs() <= NEAR.1);
            let says_more = [7, 8, 9, 11].iter().any(|&i| f.get(i).is_some_and(|v| !v.is_empty()));
            if near && says_more && !f[0].is_empty() {
                found.push_str(&line);
                found.push('\n');
                taken += 1;
                if taken == MOST {
                    return found;
                }
            }
        }
    }
    found
}

/// One build writes its files over some minutes: the day tells builds apart.
fn day(found: &std::fs::Metadata) -> u64 {
    let changed = found.modified().ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok());
    changed.map_or(0, |t| t.as_secs() / 86_400)
}

fn is_list(p: &str) -> bool {
    let number = |n: &str| (1..=4).contains(&n.len()) && n.bytes().all(|b| b.is_ascii_digit());
    p.strip_suffix(".tsv.gz").and_then(|p| p.split_once('_')).is_some_and(|(row, column)| number(row) && number(column))
}

/// Whether this names a tile and nothing else: it comes from outside and is joined to a folder.
fn is_tile(p: &str) -> bool {
    let Some(p) = p.strip_suffix(".gph") else { return false };
    let mut parts = p.split('/');
    let level = parts.next();
    let groups: Vec<&str> = parts.collect();
    matches!(level, Some("0" | "1" | "2"))
        && (1..=3).contains(&groups.len())
        && groups.iter().all(|g| g.len() == 3 && g.bytes().all(|b| b.is_ascii_digit()))
}

/// One piece of a tile or a list from `at`, at most `PIECE` long; none if there is no such file.
pub fn piece(folder: &Path, p: &str, at: u64) -> Option<Vec<u8>> {
    if !is_tile(p) && !is_list(p) {
        return None;
    }
    let mut file = File::open(folder.join(p)).ok()?;
    file.seek(SeekFrom::Start(at)).ok()?;
    let mut bytes = Vec::new();
    file.take(PIECE).read_to_end(&mut bytes).ok()?;
    Some(bytes)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tiles_are_named_as_the_router_names_them() {
        // Warsaw on the three levels, as found among the built tiles.
        assert_eq!(path(0, 35, 50), "0/003/200.gph");
        assert_eq!(path(1, 142, 201), "1/051/321.gph");
        assert_eq!(path(2, 568, 804), "2/000/818/724.gph");
    }

    #[test]
    fn lists_of_places_are_found_by_their_square() {
        let folder = std::env::temp_dir().join(format!("unomaps-places-{}", std::process::id()));
        std::fs::create_dir_all(&folder).unwrap();
        std::fs::write(folder.join("284_402.tsv.gz"), [1, 2, 3]).unwrap();
        assert_eq!(places(&folder, 52.1, 21.0, 52.3, 21.2).tiles, [Tile { p: "284_402.tsv.gz".into(), n: 3 }]);
        assert!(places(&folder, 50.0, 19.0, 50.1, 19.1).tiles.is_empty());
        assert_eq!(piece(&folder, "284_402.tsv.gz", 1).unwrap(), [2, 3]);
        for wrong in ["284.tsv.gz", "../284_402.tsv.gz", "a_1.tsv.gz", "284_402.tsv", "284_402_1.tsv.gz"] {
            assert!(!is_list(wrong), "{wrong}");
        }
        std::fs::remove_dir_all(folder).unwrap();
    }

    #[test]
    fn only_tiles_are_read() {
        for wrong in ["2/000/818/724", "../secret.gph", "2/../../x.gph", "3/000/000.gph", "2\\000.gph", "2/00/000.gph", "/2/000.gph"] {
            assert!(!is_tile(wrong), "{wrong}");
        }
        assert!(is_tile("0/003/200.gph") && is_tile("2/000/818/724.gph"));
    }

    #[test]
    fn a_box_lists_what_is_held_and_a_tile_comes_in_pieces() {
        let folder = std::env::temp_dir().join(format!("unomaps-tiles-{}", std::process::id()));
        let tile = folder.join("2/000/818");
        std::fs::create_dir_all(&tile).unwrap();
        std::fs::write(tile.join("724.gph"), vec![7u8; PIECE as usize + 10]).unwrap();

        let found = list(&folder, 52.1, 21.0, 52.3, 21.2);
        assert_eq!(found.tiles, [Tile { p: "2/000/818/724.gph".into(), n: PIECE + 10 }]);
        assert!(list(&folder, 50.0, 19.0, 50.1, 19.1).tiles.is_empty());
        assert!(list(&folder, 52.3, 21.0, 52.1, 21.2).tiles.is_empty());
        assert!(list(&folder, f64::NAN, 21.0, 52.1, 21.2).tiles.is_empty());

        assert_eq!(piece(&folder, "2/000/818/724.gph", 0).unwrap().len(), PIECE as usize);
        assert_eq!(piece(&folder, "2/000/818/724.gph", PIECE).unwrap().len(), 10);
        assert!(piece(&folder, "2/000/818/000.gph", 0).is_none());
        std::fs::remove_dir_all(folder).unwrap();
    }
}

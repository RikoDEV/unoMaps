//! Distances, directions and the H3 cells that reports are filed under.

use h3o::{CellIndex, LatLng, Resolution};

/// Cells about 9 km across: a phone asks for the one it is in and the ring around it.
pub const CELL_RESOLUTION: Resolution = Resolution::Five;

pub fn metres(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    let (p1, p2) = (lat1.to_radians(), lat2.to_radians());
    let a = ((p2 - p1) / 2.0).sin().powi(2)
        + p1.cos() * p2.cos() * ((lon2 - lon1).to_radians() / 2.0).sin().powi(2);
    2.0 * 6_371_000.0 * a.sqrt().asin()
}

/// The angle between two headings, 0 to 180.
pub fn turn(a: f64, b: f64) -> f64 {
    let d = (a - b).rem_euclid(360.0);
    d.min(360.0 - d)
}

fn cell(lat: f64, lon: f64) -> Option<CellIndex> {
    LatLng::new(lat, lon).ok().map(|p| p.to_cell(CELL_RESOLUTION))
}

#[uniffi::export]
pub fn cell_of(lat: f64, lon: f64) -> String {
    cell(lat, lon).map(|c| c.to_string()).unwrap_or_default()
}

/// Cells about 300 km across, one gossip topic each: a node takes only the regions it covers.
pub fn region_of(lat: f64, lon: f64) -> String {
    LatLng::new(lat, lon).ok().map(|p| p.to_cell(Resolution::Two).to_string()).unwrap_or_default()
}

/// Cells about 1 km across, to notice a burst of reports in one place.
pub fn block_of(lat: f64, lon: f64) -> u64 {
    LatLng::new(lat, lon).ok().map(|p| u64::from(p.to_cell(Resolution::Seven))).unwrap_or_default()
}

/// The regions that cover a box, such as a country.
pub fn regions_in(south: f64, west: f64, north: f64, east: f64) -> Vec<String> {
    let mut found = std::collections::BTreeSet::new();
    // Steps well under a region's width, so none is stepped over.
    let mut lat = south;
    while lat < north + 0.5 {
        let mut lon = west;
        while lon < east + 0.5 {
            found.insert(region_of(lat.min(north), lon.min(east)));
            lon += 0.5;
        }
        lat += 0.5;
    }
    found.into_iter().collect()
}

/// Valhalla's shapes: encoded polylines to six decimal places, as (latitude, longitude).
pub fn polyline_decode(text: &str) -> Vec<(f64, f64)> {
    let mut bytes = text.bytes();
    let mut next = || {
        let (mut value, mut shift) = (0i64, 0);
        loop {
            let byte = i64::from(bytes.next()?) - 63;
            value |= (byte & 0x1f) << shift;
            shift += 5;
            if byte < 0x20 || shift > 55 {
                return Some(if value & 1 == 1 { !(value >> 1) } else { value >> 1 });
            }
        }
    };
    let (mut lat, mut lon, mut points) = (0i64, 0i64, Vec::new());
    while let (Some(a), Some(b)) = (next(), next()) {
        lat = lat.saturating_add(a);
        lon = lon.saturating_add(b);
        points.push((lat as f64 / 1e6, lon as f64 / 1e6));
    }
    points
}

pub fn polyline_encode(points: &[(f64, f64)]) -> String {
    let mut text = String::new();
    let mut last = (0i64, 0i64);
    for p in points {
        let now = ((p.0 * 1e6).round() as i64, (p.1 * 1e6).round() as i64);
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

/// The cell here and the six around it.
#[uniffi::export]
pub fn cells_around(lat: f64, lon: f64) -> Vec<String> {
    cell(lat, lon)
        .map(|c| c.grid_disk::<Vec<_>>(1).into_iter().map(|c| c.to_string()).collect())
        .unwrap_or_default()
}

/// The cells that cover a box: what a downloaded area is asked for.
#[uniffi::export]
pub fn cells_in(south: f64, west: f64, north: f64, east: f64) -> Vec<String> {
    // A cell is some 15 km across, so steps of a few kilometres step over none worth having.
    const STEP: f64 = 0.04;
    let mut found = std::collections::BTreeSet::new();
    let rows = ((north - south) / STEP).ceil().max(0.0) as usize;
    let columns = ((east - west) / STEP).ceil().max(0.0) as usize;
    for row in 0..=rows {
        for column in 0..=columns {
            let lat = (south + row as f64 * STEP).min(north);
            let lon = (west + column as f64 * STEP).min(east);
            found.insert(cell_of(lat, lon));
        }
    }
    found.remove("");
    found.into_iter().collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn measures_and_files() {
        assert!((metres(52.0, 21.0, 52.001, 21.0) - 111.2).abs() < 0.5);
        assert_eq!(turn(350.0, 10.0), 20.0);
        assert_eq!(turn(90.0, 270.0), 180.0);
        let around = cells_around(52.23, 21.01);
        assert_eq!(around.len(), 7);
        assert!(around.contains(&cell_of(52.23, 21.01)));
    }

    #[test]
    fn a_box_is_covered_to_its_corners() {
        let cells = cells_in(52.0, 20.5, 52.5, 21.5);
        for (lat, lon) in [(52.0, 20.5), (52.5, 21.5), (52.0, 21.5), (52.5, 20.5), (52.23, 21.01)] {
            assert!(cells.contains(&cell_of(lat, lon)), "{lat} {lon}");
        }
        // Around 3,800 square kilometres in cells of about 250.
        assert!((15..40).contains(&cells.len()), "{}", cells.len());
    }
}

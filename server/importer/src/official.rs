//! The inspectorate's own list of its cameras in Poland (GITD, CANARD), published as open data under CC0 twice a year.
//! It has every camera there is, but not which way one looks, so it completes and checks OpenStreetMap's.

use std::time::Duration;

use serde_json::Value;
use unomaps_core::cameras::{Camera, Cameras};
use unomaps_core::geo::metres;

use crate::Point;

const TITLE: &str = "w tym ich lokalizacji";
const LARGEST_FILE: u64 = 16 * 1024 * 1024;
/// A camera of ours this near an official one is that one. Of those at a junction, each is mapped by itself.
const SAME: f64 = 200.0;
/// With no official one within this, ours may be gone, or newer than the list.
const NONE_NEAR: f64 = 300.0;
/// A list shorter than this has not been read right.
const FEWEST: usize = 200;
const POLAND: (f64, f64, f64, f64) = (49.0, 14.1, 54.9, 24.2);

#[derive(Clone, Copy, Debug, PartialEq)]
enum Sort {
    Speed,
    RedLight,
    Section,
}

#[derive(Debug, PartialEq)]
pub struct Device {
    code: String,
    sort: Sort,
    at: Point,
    /// Where a section ends.
    end: Option<Point>,
}

/// The newest list, as the file it is. `resources` is the address of the dataset's list of files.
pub fn fetch(resources: &str) -> anyhow::Result<Vec<u8>> {
    let get = |url: &str| {
        let question = ureq::get(url).config().timeout_global(Some(Duration::from_secs(60))).build();
        question.header("User-Agent", "maps-node").call()
    };
    let files: Value = get(&format!("{resources}?per_page=100&sort=-created"))?.body_mut().read_json()?;
    let files = files["data"].as_array().into_iter().flatten().map(|f| &f["attributes"]);
    let newest = files
        .filter(|f| f["title"].as_str().is_some_and(|t| t.contains(TITLE)) && f["format"] == "csv")
        .max_by_key(|f| f["data_date"].as_str())
        .ok_or_else(|| anyhow::anyhow!("no list of cameras among the files"))?;
    let url = newest["download_url"].as_str().ok_or_else(|| anyhow::anyhow!("no address of the list"))?;
    Ok(get(url)?.body_mut().with_config().limit(LARGEST_FILE).read_to_vec()?)
}

/// Its text is in an old Polish encoding, so only what is plain in any is gone by.
pub fn read(file: &[u8]) -> anyhow::Result<Vec<Device>> {
    let text = String::from_utf8_lossy(file);
    let mut lines = text.lines().map(|l| l.split(';').map(|cell| cell.trim().trim_matches('"')).collect::<Vec<_>>());
    let head = lines.next().unwrap_or_default();
    let column = |wanted: &dyn Fn(&str) -> bool| {
        head.iter().position(|name| wanted(name)).ok_or_else(|| anyhow::anyhow!("a column is missing from the list"))
    };
    let code = column(&|n| n == "kod lokalizacji")?;
    let place = |first: &str, which: &str| column(&|n| n.starts_with(first) && n.contains("geograficzna") && n.contains(which));
    let (lat, lon) = (place("Sz", "- pocz")?, place("D", "- pocz")?);
    let (end_lat, end_lon) = (place("Sz", "- koniec")?, place("D", "- koniec")?);
    let mut devices = Vec::new();
    for cells in lines.filter(|cells| cells.len() == head.len()) {
        let at = |lat: usize, lon: usize| -> Option<Point> {
            let number = |i: usize| cells[i].replace(',', ".").parse::<f64>().ok();
            // Some are typed wrong, and lie in the ocean.
            let inside = |p: &Point| (POLAND.0..POLAND.2).contains(&p.0) && (POLAND.1..POLAND.3).contains(&p.1);
            Some((number(lat)?, number(lon)?)).filter(inside)
        };
        let sort = match cells[0] {
            kind if kind.starts_with("punktowe") => Sort::Speed,
            kind if kind.starts_with("czerwone") => Sort::RedLight,
            kind if kind.starts_with("odcinkowy") => Sort::Section,
            _ => continue,
        };
        let Some(start) = at(lat, lon) else { continue };
        devices.push(Device { code: cells[code].to_string(), sort, at: start, end: at(end_lat, end_lon) });
    }
    anyhow::ensure!(devices.len() >= FEWEST, "only {} cameras in the list", devices.len());
    Ok(devices)
}

/// Adds the official cameras that are missing, for both directions as theirs is not told, and marks as doubtful those the
/// list does not know. None is taken out: the list can be half a year old. Returns how many of each.
pub fn check(all: &mut Cameras, devices: &[Device]) -> (usize, usize) {
    let mut doubtful = 0;
    for camera in &mut all.cameras {
        let near = |p: Point| metres(p.0, p.1, camera.lat, camera.lon) <= NONE_NEAR;
        camera.doubtful = !devices.iter().any(|d| near(d.at) || d.end.is_some_and(near));
        doubtful += usize::from(camera.doubtful);
    }
    let before = all.cameras.len();
    for device in devices.iter().filter(|d| d.sort != Sort::Section) {
        let (lat, lon) = device.at;
        if all.cameras.iter().any(|c| metres(c.lat, c.lon, lat, lon) <= SAME) {
            continue;
        }
        all.cameras.push(Camera {
            // As with the others from a map, the first letter says that there is nothing to vote on.
            id: format!("n{}", device.code),
            red_light: device.sort == Sort::RedLight,
            lat,
            lon,
            bearing: None,
            limit: None,
            reports: 0,
            doubtful: false,
        });
    }
    let added = all.cameras.len() - before;
    all.cameras.sort_by(|a, b| a.id.cmp(&b.id));
    (added, doubtful)
}

#[cfg(test)]
mod tests {
    use super::*;

    const HEAD: &str = "Rodzaj urz\u{105}dzenia;kod lokalizacji;D\u{142}ugo\u{15b}\u{107} odcinka kierunek P-T [m];\
        Szeroko\u{15b}\u{107} geograficzna - pocz\u{105}tek;D\u{142}ugo\u{15b}\u{107} geograficzna - pocz\u{105}tek;\
        Szeroko\u{15b}\u{107} geograficzna - koniec;D\u{142}ugo\u{15b}\u{107} geograficzna - koniec";

    fn list(rows: &[&str]) -> String {
        // Enough far away for the list to be believed.
        let others = (0..FEWEST).map(|i| format!("punktowe;X.{i};;54,{:03};23,5;;", i));
        [HEAD.to_string()].into_iter().chain(rows.iter().map(|r| r.to_string())).chain(others).collect::<Vec<_>>().join("\r\n")
    }

    /// The file as published: one byte to a letter, and not in UTF-8.
    fn old_encoding(text: &str) -> Vec<u8> {
        text.chars().map(|c| if c.is_ascii() { c as u8 } else { 0xb9 }).collect()
    }

    #[test]
    fn reads_the_list_in_either_encoding_and_drops_places_typed_wrong() {
        let text = list(&[
            "czerwone \u{15b}wiat\u{142}o;A.1;;50,5;19,5;;",
            "odcinkowy pomiar pr\u{119}dko\u{15b}ci;B.1;900,5;51,5;20,5;51,6;20,6",
            "czerwone \u{15b}wiat\u{142}o;A.2;;5,8;245,5;;",
            "przeno\u{15b}ne;C.1;;50,5;19,5;;",
        ]);
        let read_as = [read(text.as_bytes()).unwrap(), read(&old_encoding(&text)).unwrap()];
        for devices in &read_as {
            assert_eq!(devices.len(), FEWEST + 2);
            assert_eq!(devices[0], Device { code: "A.1".into(), sort: Sort::RedLight, at: (50.5, 19.5), end: None });
            assert_eq!(devices[1].end, Some((51.6, 20.6)));
        }
        assert!(read(b"<html>not today</html>").is_err());
        assert!(read(HEAD.as_bytes()).is_err());
    }

    #[test]
    fn missing_cameras_are_added_and_unknown_ones_doubted_not_dropped() {
        let ours = |id: &str, lat: f64| Camera {
            id: id.into(), red_light: false, lat, lon: 20.0, bearing: Some(90.0), limit: Some(50), reports: 0, doubtful: false,
        };
        // One official 100 metres from ours, one with none of ours near, a section ending by ours, and ours alone.
        let mut all = Cameras { cameras: vec![ours("n1", 50.0), ours("n2", 51.0), ours("n3", 52.0)], sections: vec![] };
        let device = |code: &str, sort, lat, end| Device { code: code.into(), sort, at: (lat, 20.0), end };
        let devices = [
            device("A", Sort::Speed, 50.0009, None),
            device("B", Sort::RedLight, 53.0, None),
            device("C", Sort::Section, 50.9, Some((51.0, 20.0))),
        ];
        assert_eq!(check(&mut all, &devices), (1, 1));
        let found: Vec<_> = all.cameras.iter().map(|c| (c.id.as_str(), c.doubtful, c.red_light)).collect();
        assert_eq!(found, [("n1", false, false), ("n2", false, false), ("n3", true, false), ("nB", false, true)]);
        assert_eq!(all.cameras[0].bearing, Some(90.0));
    }
}

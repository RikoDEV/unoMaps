//! Drone flights declared in advance, handed out by map cell. They come from a file in our own plain format, which a
//! converter for whatever source we are allowed to use writes; the file is read again when it changes.
//!
//! ```json
//! [{"id":"a1","lat":52.23,"lon":21.01,"radius_m":150,"until":1797160000,"from":1797150000}]
//! ```
//!
//! Only these fields are read, so names, phone numbers or anything else about the pilot never reaches a driver.

use std::collections::HashSet;
use std::path::PathBuf;
use std::sync::Mutex;
use std::time::SystemTime;

use serde::{Deserialize, Serialize};
use unomaps_core::geo::cell_of;

/// Larger areas than this are airspace, not somewhere a drone is.
const MAX_RADIUS: f64 = 2_000.0;

#[derive(Serialize, Deserialize, Clone)]
pub struct Flight {
    id: String,
    lat: f64,
    lon: f64,
    radius_m: f64,
    /// Unix seconds.
    from: u64,
    until: u64,
}

#[derive(Default)]
pub struct Flights {
    file: Option<PathBuf>,
    read: Mutex<(Option<SystemTime>, Vec<Flight>)>,
}

impl Flights {
    pub fn new(file: Option<PathBuf>) -> Flights {
        Flights { file, read: Default::default() }
    }

    /// Those being flown at `now` in these cells.
    pub fn active(&self, cells: &HashSet<&str>, now: u64) -> Vec<Flight> {
        let Some(file) = &self.file else { return Vec::new() };
        let mut read = self.read.lock().unwrap();
        let changed = std::fs::metadata(file).and_then(|m| m.modified()).ok();
        if changed != read.0 {
            // A half-written file keeps what was read before and is tried again.
            match std::fs::read(file).ok().and_then(|bytes| serde_json::from_slice(&bytes).ok()) {
                Some(flights) => *read = (changed, flights),
                None => eprintln!("cannot read the flights file {}", file.display()),
            }
        }
        read.1
            .iter()
            .filter(|f| f.from <= now && now < f.until && f.radius_m > 0.0 && f.radius_m <= MAX_RADIUS)
            .filter(|f| cells.contains(cell_of(f.lat, f.lon).as_str()))
            .cloned()
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hands_out_only_current_flights_and_nothing_about_the_pilot() {
        let file = std::env::temp_dir().join(format!("unomaps-flights-{}.json", std::process::id()));
        std::fs::write(
            &file,
            r#"[{"id":"a","lat":52.0,"lon":21.0,"radius_m":100,"from":10,"until":20,"phone":"123"},
                {"id":"b","lat":52.0,"lon":21.0,"radius_m":100,"from":30,"until":40},
                {"id":"c","lat":52.0,"lon":21.0,"radius_m":90000,"from":10,"until":20}]"#,
        )
        .unwrap();
        let flights = Flights::new(Some(file.clone()));
        let here = cell_of(52.0, 21.0);
        let found = flights.active(&[here.as_str()].into(), 15);
        std::fs::remove_file(&file).unwrap();
        assert_eq!(found.len(), 1);
        assert!(!serde_json::to_string(&found).unwrap().contains("123"));
    }
}

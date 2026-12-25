//! Lorry limits from the importer's file, handed out by map cell. They change only when the file is made again.

use std::collections::{HashMap, HashSet};
use std::path::Path;

use unomaps_core::geo::cell_of;
use unomaps_core::truck::Restriction;

#[derive(Default)]
pub struct Limits {
    /// Each limit's JSON once, and which of them each cell holds.
    all: Vec<String>,
    cells: HashMap<String, Vec<u32>>,
}

impl Limits {
    pub fn read(file: &Path) -> anyhow::Result<Limits> {
        let found: Vec<Restriction> = serde_json::from_slice(&std::fs::read(file)?)?;
        let mut limits = Limits::default();
        for r in found {
            let cells: HashSet<String> = r.shape.iter().map(|p| cell_of(p[0], p[1])).collect();
            for cell in cells {
                limits.cells.entry(cell).or_default().push(limits.all.len() as u32);
            }
            limits.all.push(serde_json::to_string(&r)?);
        }
        Ok(limits)
    }

    /// Everything in these cells, as a JSON list; one on a border is listed once.
    pub fn json(&self, cells: &HashSet<&str>) -> String {
        let mut wanted: Vec<u32> = cells.iter().filter_map(|c| self.cells.get(*c)).flatten().copied().collect();
        wanted.sort_unstable();
        wanted.dedup();
        let listed: Vec<&str> = wanted.iter().map(|&i| self.all[i as usize].as_str()).collect();
        format!("[{}]", listed.join(","))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hands_out_each_limit_of_the_cells_once() {
        let file = std::env::temp_dir().join(format!("unomaps-limits-{}.json", std::process::id()));
        let limit = r#"[{"id":"w1-Height","kind":"height","value":3.5,"shape":[[52.0,21.0],[52.0,21.001]]}]"#;
        std::fs::write(&file, limit).unwrap();
        let limits = Limits::read(&file).unwrap();
        std::fs::remove_file(&file).unwrap();
        let here = cell_of(52.0, 21.0);
        let answer = limits.json(&[here.as_str(), "nowhere"].into());
        assert_eq!(serde_json::from_str::<Vec<Restriction>>(&answer).unwrap().len(), 1);
        assert_eq!(limits.json(&["nowhere"].into()), "[]");
    }
}

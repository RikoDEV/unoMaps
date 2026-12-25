//! How many drivers are around, without knowing any of them. A phone that is driving marks the map cell it is in on one
//! request a minute; the marks are counted and forgotten. Nothing ties one mark to another, so the number is an
//! estimate, and it is only of the phones that ask this node. It is for show: anyone can inflate it.

use std::collections::{HashMap, VecDeque};
use std::sync::Mutex;

/// How often a driving phone marks its cell.
const EVERY: u64 = 60;
/// How long a mark counts.
const WINDOW: u64 = 3 * EVERY;
/// Cells and marks held at most, so that made-up requests cannot use up the memory.
const CELLS: usize = 100_000;
const MARKS: usize = 100_000;

#[derive(Default)]
pub struct Presence(Mutex<HashMap<String, VecDeque<u64>>>);

impl Presence {
    pub fn mark(&self, cell: &str, now: u64) {
        let mut cells = self.0.lock().unwrap();
        if cell.len() > 16 || (cells.len() >= CELLS && !cells.contains_key(cell)) {
            return;
        }
        let marks = cells.entry(cell.to_string()).or_default();
        marks.push_back(now);
        if marks.len() > MARKS {
            marks.pop_front();
        }
    }

    /// Drivers in these cells: each one leaves about `WINDOW / EVERY` marks that still count.
    pub fn count<'a>(&self, wanted: impl IntoIterator<Item = &'a str>, now: u64) -> u32 {
        let mut cells = self.0.lock().unwrap();
        cells.retain(|_, marks| {
            while marks.front().is_some_and(|at| at + WINDOW <= now) {
                marks.pop_front();
            }
            !marks.is_empty()
        });
        let marks: usize = wanted.into_iter().filter_map(|c| cells.get(c)).map(VecDeque::len).sum();
        marks.div_ceil((WINDOW / EVERY) as usize) as u32
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn drivers_are_counted_while_they_keep_marking() {
        let presence = Presence::default();
        presence.mark("a", 1000);
        assert_eq!(presence.count(["a", "b"], 1000), 1);
        for minute in 0..5 {
            presence.mark("a", 1060 + minute * 60);
            presence.mark("b", 1060 + minute * 60);
        }
        assert_eq!(presence.count(["a", "b"], 1300), 2);
        assert_eq!(presence.count(["a"], 1300), 1);
        assert_eq!(presence.count(["a", "b"], 2000), 0);
    }
}

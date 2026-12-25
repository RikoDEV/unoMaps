//! What people with 1, 5 and 50 phones can do to the map (to be run before a beta).
//!
//! The merge rules are the real ones; the tokens and pseudonyms are modelled by what they enforce: a day's budget per
//! phone, and one vote per phone and report, the author's report counting as that phone's one.
//!
//!     cargo test -p unomaps-core --test simulator -- --nocapture

use std::collections::HashSet;

use unomaps_core::crypto::{REPORTS_PER_DAY, VOTES_PER_DAY};
use unomaps_core::merge::markers;
use unomaps_core::message::{Kind, Report, Vote};

#[derive(Default)]
struct World {
    reports: Vec<(String, Report)>,
    votes: Vec<(String, Vote)>,
    /// (report id, phone) already used.
    claimed: HashSet<(String, usize)>,
    spent_reports: Vec<usize>,
    spent_votes: Vec<usize>,
}

const NOW: u64 = 10_000;

impl World {
    fn new(phones: usize) -> World {
        World { spent_reports: vec![0; phones], spent_votes: vec![0; phones], ..World::default() }
    }

    /// `spot` numbers places 2 km apart.
    fn report(&mut self, phone: usize, spot: usize) -> Option<String> {
        if self.spent_reports[phone] == REPORTS_PER_DAY {
            return None;
        }
        self.spent_reports[phone] += 1;
        let id = format!("r{:05}", self.reports.len());
        let report = Report {
            kind: Kind::Police,
            lat: 50.0 + spot as f64 * 0.018,
            lon: 21.0,
            bearing: Some(0.0),
            road: None,
            motorway: false,
            accuracy: 10.0,
            time: NOW,
            brand: None, limit: None,
        };
        self.reports.push((id.clone(), report));
        self.claimed.insert((id.clone(), phone));
        Some(id)
    }

    fn vote(&mut self, phone: usize, report: &str, yes: bool) -> bool {
        if self.spent_votes[phone] == VOTES_PER_DAY || !self.claimed.insert((report.to_string(), phone)) {
            return false;
        }
        self.spent_votes[phone] += 1;
        let vote = Vote { report: report.to_string(), yes, time: NOW + 1, passed: false };
        self.votes.push((format!("{report}-{phone}"), vote));
        true
    }

    fn map(&self) -> Vec<unomaps_core::merge::Marker> {
        markers(&self.reports, &self.votes, NOW + 2)
    }
}

/// Fake police at as many places as the budget allows, each confirmed by one other phone of the attacker's.
fn fake(phones: usize) -> (usize, usize) {
    let mut world = World::new(phones);
    let mut spot = 0;
    for author in 0..phones {
        while let Some(id) = world.report(author, spot) {
            // Its own vote is refused, so the author asks the others.
            assert!(!world.vote(author, &id, true));
            (0..phones).any(|other| other != author && world.vote(other, &id, true));
            spot += 1;
        }
    }
    let map = world.map();
    (map.len(), map.iter().filter(|m| m.confirmed).count())
}

/// True reports, each seen by `honest` others, against every "gone" vote the attacker has.
fn delete(phones: usize, honest: usize) -> (usize, usize) {
    const TRUE: usize = 200;
    let mut world = World::new(phones + TRUE * (honest + 1));
    let mut ids = Vec::new();
    for spot in 0..TRUE {
        let author = phones + spot * (honest + 1);
        let id = world.report(author, spot).unwrap();
        for k in 1..=honest {
            world.vote(author + k, &id, true);
        }
        ids.push(id);
    }
    // Takes them one at a time, spending only as many votes as it takes.
    let needed = 3.max(2 * (honest + 1));
    for id in &ids {
        let free: Vec<usize> = (0..phones).filter(|p| world.spent_votes[*p] < VOTES_PER_DAY).collect();
        if free.len() < needed {
            break;
        }
        for phone in free.into_iter().take(needed) {
            world.vote(phone, id, false);
        }
    }
    (TRUE, TRUE - world.map().len())
}

#[test]
fn what_an_attacker_can_do() {
    println!("phones | fake markers | of them confirmed | true reports removed of 200 (0 / 1 / 3 confirmations)");
    for phones in [1, 5, 50] {
        let (all, confirmed) = fake(phones);
        let removed: Vec<usize> = [0, 1, 3].iter().map(|honest| delete(phones, *honest).1).collect();
        println!("{phones:>6} | {all:>12} | {confirmed:>17} | {removed:?}");
        if phones == 1 {
            // One phone alone can neither confirm itself nor remove anything.
            assert_eq!((confirmed, removed.clone()), (0, vec![0, 0, 0]));
        }
        assert!(all <= phones * REPORTS_PER_DAY);
    }
}

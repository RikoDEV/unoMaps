//! What must hold for any input: parsers of what arrives from the network never panic, and merging reports gives every
//! node the same answer whatever order the gossip came in.

use proptest::collection::vec;
use proptest::prelude::*;
use unomaps_core::geo::{polyline_decode, polyline_encode};
use unomaps_core::merge::{Marker, markers};
use unomaps_core::message::{Kind, Message, Report, Vote};
use unomaps_core::revocation::Revocation;
use unomaps_core::truck::TruckIndex;

const START: u64 = 1_000_000;

type Reports = Vec<(String, Report)>;
type Votes = Vec<(String, Vote)>;

fn kind() -> impl Strategy<Value = Kind> {
    prop_oneof![Just(Kind::Police), Just(Kind::Crash), Just(Kind::Pothole), Just(Kind::Jam), Just(Kind::PoliceUnmarked)]
}

/// Reports crowded into a few hundred metres and an hour, so that they often are about the same thing.
fn report() -> impl Strategy<Value = Report> {
    (kind(), 0.0..0.01f64, 0.0..0.01f64, proptest::option::of(0.0..360.0f64), 0..3_600u64, 3.0..50.0f64).prop_map(
        |(kind, north, east, bearing, after, accuracy)| Report {
            kind,
            lat: 52.0 + north,
            lon: 21.0 + east,
            bearing,
            road: None,
            motorway: false,
            accuracy,
            time: START + after,
            brand: None, limit: None,
        },
    )
}

fn world() -> impl Strategy<Value = (Reports, Votes)> {
    vec(report(), 1..12).prop_flat_map(|reports| {
        let reports: Vec<_> = reports.into_iter().enumerate().map(|(i, r)| (format!("r{i:02}"), r)).collect();
        let count = reports.len();
        let vote = (0..6usize, 0..count, any::<bool>(), any::<bool>(), 0..3_600u64).prop_map(
            |(phone, about, yes, passed, after)| {
                let vote = Vote { report: format!("r{about:02}"), yes, passed, time: START + after };
                (format!("p{phone}"), vote)
            },
        );
        (Just(reports), vec(vote, 0..20))
    })
}

/// One report, for what a single further voice can do to it.
fn alone() -> impl Strategy<Value = (Reports, Votes, u64)> {
    (report(), vec(("p[0-9]", any::<bool>(), 0..600u64), 0..6), 0..900u64).prop_map(|(report, votes, later)| {
        let now = report.time + later;
        let votes = votes
            .into_iter()
            .map(|(phone, yes, after)| {
                (phone, Vote { report: "a".into(), yes, passed: false, time: report.time + after.min(later) })
            })
            .collect();
        (vec![("a".to_string(), report)], votes, now)
    })
}

fn voice(yes: bool, passed: bool, time: u64) -> (String, Vote) {
    ("newcomer".into(), Vote { report: "a".into(), yes, passed, time })
}

fn sorted(mut markers: Vec<Marker>) -> Vec<Marker> {
    markers.sort_by(|a, b| a.id.cmp(&b.id));
    markers
}

proptest! {
    #[test]
    fn every_node_agrees_whatever_order_things_arrived_in(
        (reports, votes) in world(),
        seed in any::<u64>(),
        after in 0..7_200u64,
    ) {
        let now = START + after;
        let shuffled = |n: usize| {
            let mut order: Vec<usize> = (0..n).collect();
            order.sort_by_key(|i| (*i as u64 + 1).wrapping_mul(seed | 1).rotate_left(17));
            order
        };
        let other_reports: Vec<_> = shuffled(reports.len()).into_iter().map(|i| reports[i].clone()).collect();
        let mut other_votes: Vec<_> = shuffled(votes.len()).into_iter().map(|i| votes[i].clone()).collect();
        // Gossip brings some things twice.
        other_votes.extend(votes.iter().take(3).cloned());
        prop_assert_eq!(sorted(markers(&reports, &votes, now)), sorted(markers(&other_reports, &other_votes, now)));
    }

    #[test]
    fn no_single_voice_makes_a_report_vanish((reports, mut votes, now) in alone(), kind in 0..3u8) {
        let before = markers(&reports, &votes, now);
        votes.push(match kind {
            0 => voice(true, false, now),
            1 => voice(false, false, now),
            _ => voice(false, true, now),
        });
        let after = markers(&reports, &votes, now);
        // A first denial, a confirmation and a silent pass: none of them may remove what was there a moment ago.
        let denials = votes.iter().filter(|(_, v)| !v.yes && !v.passed).count();
        if kind != 1 || denials == 1 {
            prop_assert!(before.is_empty() || !after.is_empty(), "{before:?} {votes:?}");
        }
    }

    #[test]
    fn silent_passers_never_count_for_or_against((reports, votes, now) in alone()) {
        let before = markers(&reports, &votes, now);
        let mut with = votes.clone();
        with.extend((0..5).map(|i| (format!("s{i}"), Vote { report: "a".into(), yes: false, passed: true, time: now })));
        for after in markers(&reports, &with, now) {
            let was = before.iter().find(|m| m.id == after.id).expect("passers cannot bring a report back");
            prop_assert_eq!((after.yes, after.no, after.confirmed), (was.yes, was.no, was.confirmed));
            prop_assert!(after.expires <= was.expires);
        }
    }

    #[test]
    fn a_polyline_survives_the_round_trip(points in vec((-90.0..90.0f64, -180.0..180.0f64), 0..50)) {
        let back = polyline_decode(&polyline_encode(&points));
        prop_assert_eq!(back.len(), points.len());
        for (a, b) in points.iter().zip(back) {
            prop_assert!((a.0 - b.0).abs() < 1e-5 && (a.1 - b.1).abs() < 1e-5);
        }
    }

    #[test]
    fn bytes_from_anywhere_are_read_or_refused(bytes in vec(any::<u8>(), 0..2_000), text in ".{0,2000}") {
        polyline_decode(&text);
        if let Some(message) = Message::decode(&bytes) {
            message.id();
            message.encode();
        }
        let _ = serde_json::from_str::<Message>(&text);
        TruckIndex::new().add(text.clone());
        let (_, key) = unomaps_core::revocation::new_key();
        let claimed = Revocation { fingerprint: text.clone(), signature: text.clone() };
        prop_assert!(!claimed.signed_by(&[key, text]));
    }
}

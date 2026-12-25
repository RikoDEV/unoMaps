//! One event, one marker. Every node must reach the same answer from the same messages in any order.

use std::collections::{HashMap, HashSet};

use serde::{Deserialize, Serialize};

use crate::geo::{block_of, metres, turn};
use crate::message::{CarBrand, Group, Kind, Report, Vote};

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Marker {
    /// The first report's id: what a vote refers to.
    pub id: String,
    pub kind: Kind,
    pub lat: f64,
    pub lon: f64,
    pub bearing: Option<f64>,
    pub road: Option<String>,
    pub reports: usize,
    pub yes: usize,
    pub no: usize,
    /// Someone other than the reporter says it is there.
    pub confirmed: bool,
    /// The far end of a traffic jam reported along a stretch of road.
    #[serde(default)]
    pub end: Option<(f64, f64)>,
    pub time: u64,
    pub expires: u64,
    /// Of an unmarked police car: the make most of its reports name.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub brand: Option<CarBrand>,
}

fn merge_distance(report: &Report) -> f64 {
    match report.kind.group() {
        Group::Police if report.kind == Kind::PoliceUnmarked => 1_000.0,
        Group::Police | Group::Camera => {
            if report.motorway { 600.0 } else { 300.0 }
        }
        Group::Crash | Group::Works => 300.0,
        Group::Hazard(_) => 150.0,
        Group::Drone | Group::Jam => 500.0,
        Group::Review => 50.0,
    }
}

/// This many reports in about a square kilometre within ten minutes is unusual enough that one confirmation is no
/// longer taken at its word. A starting guess: there is no real traffic of reports yet to set it from.
pub const BURST: usize = 12;
const BURST_SECONDS: u64 = 600;
/// This many silent passers shorten the life of a report nobody has confirmed.
const PASSERS: usize = 3;

/// Jams are stretches, not points: reports join one that any part of it reaches, up to this long.
const LONGEST_JAM: f64 = 5_000.0;

type Cast<'a> = HashMap<&'a str, Vec<(&'a str, &'a Vote)>>;

/// Whether the event was still on the map when `next` was reported: its reports and "yes" votes keep it there, for up
/// to four lifetimes.
fn alive(cluster: &[&(String, Report)], cast: &Cast, next: &Report) -> bool {
    let first = &cluster[0].1;
    let seen = cluster
        .iter()
        .map(|(_, r)| r.time)
        .chain(cluster.iter().flat_map(|(id, _)| cast.get(id.as_str()).into_iter().flatten()).filter(|(_, v)| v.yes).map(|(_, v)| v.time))
        .filter(|t| *t <= next.time)
        .max()
        .unwrap_or(first.time);
    next.time <= (seen + first.kind.lifetime()).min(first.time + 4 * first.kind.lifetime())
}

fn joins(cluster: &[&(String, Report)], cast: &Cast, next: &Report) -> bool {
    let first = &cluster[0].1;
    if !alive(cluster, cast, next) {
        return false;
    }
    if first.kind.group() != Group::Jam {
        return same_event(first, next);
    }
    metres(first.lat, first.lon, next.lat, next.lon) <= LONGEST_JAM
        && cluster.iter().any(|(_, member)| same_event(member, next))
}

/// Distance from the first report, so that a chain of reports cannot stretch a marker for kilometres.
fn same_event(first: &Report, next: &Report) -> bool {
    let group = first.kind.group();
    // A car on the move is not the patrol standing where it was seen.
    let moving = |r: &Report| r.kind == Kind::PoliceUnmarked;
    if group != next.kind.group() || moving(first) != moving(next) {
        return false;
    }
    if metres(first.lat, first.lon, next.lat, next.lon) > merge_distance(first) {
        return false;
    }
    // Drones are not tied to a road, and police watch both ways: both carriageways are one place to them.
    if group == Group::Drone {
        return true;
    }
    if matches!((&first.road, &next.road), (Some(a), Some(b)) if a != b) {
        return false;
    }
    group == Group::Police || !matches!((first.bearing, next.bearing), (Some(a), Some(b)) if turn(a, b) > 60.0)
}

/// The middle value, counting precise fixes more, so that one bad fix barely moves the marker.
fn median(mut values: Vec<(f64, f64)>) -> f64 {
    values.sort_by(|a, b| a.0.total_cmp(&b.0));
    let half = values.iter().map(|v| v.1).sum::<f64>() / 2.0;
    let mut sum = 0.0;
    for (value, weight) in &values {
        sum += weight;
        if sum >= half {
            return *value;
        }
    }
    values.last().map_or(0.0, |v| v.0)
}

/// The make most reports name; of two named as often, the one named later.
fn brand(cluster: &[&(String, Report)]) -> Option<CarBrand> {
    if cluster[0].1.kind != Kind::PoliceUnmarked {
        return None;
    }
    let named: Vec<CarBrand> = cluster.iter().filter_map(|(_, r)| r.brand).collect();
    named.iter().copied().max_by_key(|brand| named.iter().filter(|other| *other == brand).count())
}

/// One event and all that was reported of it, in the order reported.
type Cluster<'a> = Vec<&'a (String, Report)>;

fn grouped<'a>(reports: &'a [(String, Report)], votes: &'a [(String, Vote)]) -> (Cast<'a>, Vec<Cluster<'a>>) {
    let mut sorted: Vec<&(String, Report)> = reports.iter().filter(|r| r.1.kind.group() != Group::Review).collect();
    sorted.sort_by(|a, b| (a.1.time, &a.0).cmp(&(b.1.time, &b.0)));

    let mut cast: Cast = HashMap::new();
    for (pseudonym, vote) in votes {
        cast.entry(&vote.report).or_default().push((pseudonym, vote));
    }

    let mut clusters: Vec<Vec<&(String, Report)>> = Vec::new();
    for report in sorted {
        match clusters.iter_mut().find(|c| joins(c, &cast, &report.1)) {
            Some(cluster) => cluster.push(report),
            None => clusters.push(vec![report]),
        }
    }
    (cast, clusters)
}

/// How many phones voted so on an event. A phone has one pseudonym per report, so taking the largest count over the
/// reports, not the sum, counts each phone once.
fn voices(cluster: &[&(String, Report)], cast: &Cast, yes: bool) -> usize {
    cluster
        .iter()
        .map(|(id, _)| {
            cast.get(id.as_str())
                .into_iter()
                .flatten()
                .filter(|(_, v)| !v.passed && v.yes == yes)
                .map(|(p, _)| *p)
                .collect::<HashSet<_>>()
                .len()
        })
        .max()
        .unwrap_or(0)
}

/// Phones that went by without a word, counted as `voices` counts them.
fn passers(cluster: &[&(String, Report)], cast: &Cast) -> usize {
    cluster
        .iter()
        .map(|(id, _)| {
            cast.get(id.as_str())
                .into_iter()
                .flatten()
                .filter(|(_, v)| v.passed)
                .map(|(p, _)| *p)
                .collect::<HashSet<_>>()
                .len()
        })
        .max()
        .unwrap_or(0)
}

/// How many confirmed the event this report is part of, and the id its marker goes by. For thanking whoever reported
/// or confirmed it, also those whose report was merged into another's.
pub fn thanks(reports: &[(String, Report)], votes: &[(String, Vote)], id: &str) -> Option<(String, usize)> {
    let (cast, clusters) = grouped(reports, votes);
    let cluster = clusters.iter().find(|c| c.iter().any(|(i, _)| i == id))?;
    Some((cluster[0].0.clone(), voices(cluster, &cast, true)))
}

/// `reports` by id, and votes with the pseudonym that cast them.
pub fn markers(reports: &[(String, Report)], votes: &[(String, Vote)], now: u64) -> Vec<Marker> {
    markers_trusting(reports, votes, &HashSet::new(), now)
}

/// The same, where `stamped` are reports whose writers staked a trust stamp on them: that counts as one voice.
pub fn markers_trusting(
    reports: &[(String, Report)],
    votes: &[(String, Vote)],
    stamped: &HashSet<String>,
    now: u64,
) -> Vec<Marker> {
    let (cast, clusters) = grouped(reports, votes);

    // Reports by block, in time order, to count the neighbours of each.
    let mut blocks: HashMap<u64, Vec<u64>> = HashMap::new();
    for (_, report) in clusters.iter().flatten() {
        blocks.entry(block_of(report.lat, report.lon)).or_default().push(report.time);
    }
    let burst = |first: &Report| {
        blocks[&block_of(first.lat, first.lon)].iter().filter(|t| t.abs_diff(first.time) <= BURST_SECONDS).count() >= BURST
    };

    clusters
        .into_iter()
        .filter_map(|cluster| {
            let first = &cluster[0].1;
            let (yes, no) = (voices(&cluster, &cast, true), voices(&cluster, &cast, false));
            // One denial lowers trust and never removes; denials must clearly outweigh confirmations.
            if no >= 3 && no >= 2 * (yes + 1) {
                return None;
            }
            let seen = cluster
                .iter()
                .map(|(_, r)| r.time)
                .chain(
                    cluster
                        .iter()
                        .flat_map(|(id, _)| cast.get(id.as_str()).into_iter().flatten())
                        .filter(|(_, v)| v.yes && !v.passed)
                        .map(|(_, v)| v.time),
                )
                .max()
                .unwrap_or(first.time);
            let lifetime = first.kind.lifetime();
            let shortened = (lifetime * (no.saturating_sub(yes).min(3) as u64)) / 4;
            let mut expires = (seen + lifetime - shortened).min(first.time + 4 * lifetime);
            // One person saying it is gone lowers trust; it does not make the thing vanish there and then.
            if no == 1 {
                let denied = cluster
                    .iter()
                    .flat_map(|(id, _)| cast.get(id.as_str()).into_iter().flatten())
                    .filter(|(_, v)| !v.yes && !v.passed)
                    .map(|(_, v)| v.time)
                    .max()
                    .unwrap_or(0);
                expires = expires.max((denied + lifetime / 10).min(seen + lifetime).min(first.time + 4 * lifetime));
            }
            // Drivers going by who see nothing worth a word are weak evidence: it takes several, it only counts while
            // nobody has said the thing is there, and it never removes what is fresh.
            let staked = cluster.iter().any(|(id, _)| stamped.contains(id));
            if yes == 0 && !staked && passers(&cluster, &cast) >= PASSERS {
                expires = expires.min(seen + lifetime / 2);
            }
            if expires <= now {
                return None;
            }
            let weighted = |pick: fn(&Report) -> f64| {
                median(cluster.iter().map(|(_, r)| (pick(r), 1.0 / r.accuracy.max(5.0))).collect())
            };
            // A moving car is where it was last seen.
            let newest = &cluster[cluster.len() - 1].1;
            let moving = first.kind == Kind::PoliceUnmarked;
            // The member farthest from the first marks the other end of a jam.
            let end = (first.kind.group() == Group::Jam)
                .then(|| {
                    cluster
                        .iter()
                        .map(|(_, r)| (metres(first.lat, first.lon, r.lat, r.lon), (r.lat, r.lon)))
                        .max_by(|a, b| a.0.total_cmp(&b.0))
                        .filter(|far| far.0 > 100.0)
                        .map(|far| far.1)
                })
                .flatten();
            let needed = if burst(first) { 2 } else { 1 };
            Some(Marker {
                end,
                id: cluster[0].0.clone(),
                kind: first.kind,
                lat: if moving { newest.lat } else { weighted(|r| r.lat) },
                lon: if moving { newest.lon } else { weighted(|r| r.lon) },
                bearing: first.bearing,
                road: first.road.clone(),
                reports: cluster.len(),
                yes,
                no,
                confirmed: yes + usize::from(cluster.iter().any(|(id, _)| stamped.contains(id))) >= needed && yes >= no,
                time: first.time,
                expires,
                brand: brand(&cluster),
            })
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn report(kind: Kind, north: f64, time: u64) -> Report {
        Report {
            kind,
            lat: 52.0 + north / 111_195.0,
            lon: 21.0,
            bearing: Some(0.0),
            road: None,
            motorway: false,
            accuracy: 10.0,
            time,
            brand: None, limit: None,
        }
    }

    #[test]
    fn an_unmarked_car_takes_the_make_most_reports_name() {
        let car = |id: &str, time, brand| (id.to_string(), Report { brand, ..report(Kind::PoliceUnmarked, 0.0, time) });
        let mut reports = vec![car("a", 1_000, None), car("b", 1_001, Some(CarBrand::Kia)), car("c", 1_002, Some(CarBrand::Bmw))];
        assert_eq!(markers(&reports, &[], 1_100)[0].brand, Some(CarBrand::Bmw));
        reports.push(car("d", 1_003, Some(CarBrand::Kia)));
        assert_eq!(markers(&reports, &[], 1_100)[0].brand, Some(CarBrand::Kia));
    }

    #[test]
    fn an_unmarked_car_is_not_the_patrol_beside_it() {
        let reports =
            [("a".to_string(), report(Kind::Police, 0.0, 1_000)), ("b".to_string(), report(Kind::PoliceUnmarked, 0.0, 1_001))];
        assert_eq!(markers(&reports, &[], 1_100).len(), 2);
    }

    #[test]
    fn a_report_of_hidden_police_is_still_read_as_police() {
        assert_eq!(serde_json::from_str::<Kind>("\"police_hidden\"").unwrap(), Kind::Police);
    }

    fn vote(phone: &str, id: &str, yes: bool) -> (String, Vote) {
        (phone.into(), Vote { report: id.into(), yes, time: 1_000, passed: false })
    }

    #[test]
    fn a_hundred_noisy_reports_are_one_marker_in_any_order() {
        let mut reports: Vec<(String, Report)> = (0..100)
            .map(|i| {
                let mut r = report(Kind::Police, ((i * 37) % 200) as f64, 1_000 + i);
                // Police are reported from both carriageways.
                r.bearing = Some(if i % 2 == 0 { 0.0 } else { 180.0 });
                (format!("r{i:03}"), r)
            })
            .collect();
        let one = markers(&reports, &[], 1_200);
        assert_eq!(one.len(), 1);
        assert_eq!(one[0].reports, 100);
        reports.reverse();
        reports.swap(3, 71);
        assert_eq!(markers(&reports, &[], 1_200), one);
    }

    #[test]
    fn keeps_different_events_apart() {
        let reports = vec![
            ("a".into(), report(Kind::Pothole, 0.0, 1_000)),
            ("b".into(), report(Kind::Pothole, 100.0, 1_001)),
            ("c".into(), report(Kind::Pothole, 200.0, 1_002)),
            ("d".into(), Report { bearing: Some(180.0), ..report(Kind::Pothole, 0.0, 1_003) }),
            ("e".into(), report(Kind::Animal, 0.0, 1_004)),
        ];
        let found = markers(&reports, &[], 1_100);
        let ids: Vec<&str> = found.iter().map(|m| m.id.as_str()).collect();
        assert_eq!(ids, ["a", "c", "d", "e"]);
    }

    #[test]
    fn a_jam_is_one_stretch() {
        let reports: Vec<(String, Report)> =
            (0..5).map(|i| (format!("j{i}"), report(Kind::Jam, i as f64 * 400.0, 1_000 + i))).collect();
        let found = markers(&reports, &[], 1_100);
        assert_eq!(found.len(), 1);
        assert!(metres(found[0].end.unwrap().0, 21.0, 52.0, 21.0) > 1_500.0);
    }

    #[test]
    fn several_silent_passers_shorten_an_unconfirmed_report_only() {
        let reports = [("a".to_string(), report(Kind::Police, 0.0, 1_000))];
        let passed = |phone: &str| (phone.to_string(), Vote { report: "a".into(), yes: false, time: 1_100, passed: true });
        let expires = |votes: &[(String, Vote)]| markers(&reports, votes, 1_200)[0].expires;
        let whole = 1_000 + Kind::Police.lifetime();
        assert_eq!(expires(&[passed("p"), passed("q")]), whole);
        let three = [passed("p"), passed("q"), passed("r")];
        assert_eq!(expires(&three), 1_000 + Kind::Police.lifetime() / 2);
        // They are not denials, and they say nothing against what somebody has confirmed.
        assert_eq!(markers(&reports, &three, 1_200)[0].no, 0);
        let mut confirmed = three.to_vec();
        confirmed.push(vote("s", "a", true));
        assert_eq!(expires(&confirmed), whole);
    }

    #[test]
    fn a_burst_needs_more_confirmation() {
        let mut reports = vec![("a".to_string(), report(Kind::Police, 0.0, 1_000))];
        let one = [vote("p", "a", true)];
        assert!(markers(&reports, &one, 1_100)[0].confirmed);
        reports.extend((0..BURST as u64).map(|i| (format!("x{i:02}"), report(Kind::Pothole, 0.0, 1_001 + i))));
        let police = |votes: &[(String, Vote)]| {
            markers(&reports, votes, 1_100).into_iter().find(|m| m.kind == Kind::Police).unwrap()
        };
        assert!(!police(&one).confirmed);
        assert!(police(&[vote("p", "a", true), vote("q", "a", true)]).confirmed);
    }

    #[test]
    fn one_late_denial_does_not_remove_and_a_kept_event_takes_new_reports() {
        let reports = vec![("a".into(), report(Kind::Police, 0.0, 1_000))];
        let at = |time| (String::from("q"), Vote { report: "a".into(), yes: false, time, passed: false });
        // Denied 25 minutes into its 30: still there for a little while.
        assert_eq!(markers(&reports, &[at(1_000 + 25 * 60)], 1_000 + 26 * 60).len(), 1);
        // Kept alive by a "yes" past its first lifetime, a new report joins it instead of making a second marker.
        let kept = [("p".to_string(), Vote { report: "a".into(), yes: true, time: 1_000 + 25 * 60, passed: false })];
        let later = vec![reports[0].clone(), ("b".into(), report(Kind::Police, 50.0, 1_000 + 40 * 60))];
        assert_eq!(markers(&later, &kept, 1_000 + 41 * 60).len(), 1);
    }

    #[test]
    fn votes_confirm_shorten_and_remove() {
        let reports = vec![("a".into(), report(Kind::Police, 0.0, 1_000))];
        let at = |votes: &[(String, Vote)]| markers(&reports, votes, 1_100).into_iter().next();
        assert!(!at(&[]).unwrap().confirmed);
        assert!(at(&[vote("p", "a", true)]).unwrap().confirmed);
        // The same phone twice is one confirmation.
        assert_eq!(at(&[vote("p", "a", true), vote("p", "a", true)]).unwrap().yes, 1);
        let denied = at(&[vote("p", "a", false)]).unwrap();
        assert!(denied.expires < at(&[]).unwrap().expires);
        assert!(at(&[vote("p", "a", false), vote("q", "a", false), vote("s", "a", false)]).is_none());
        assert!(markers(&reports, &[], 1_000 + 31 * 60).is_empty());
    }


    #[test]
    fn a_stamp_is_one_voice_until_someone_disagrees() {
        let reports = [("a".to_string(), report(Kind::Police, 0.0, 1_000))];
        let stamped = HashSet::from(["a".to_string()]);
        let confirmed = |votes: &[(String, Vote)]| markers_trusting(&reports, votes, &stamped, 1_100)[0].confirmed;
        assert!(!markers(&reports, &[], 1_100)[0].confirmed);
        assert!(confirmed(&[]));
        assert!(!confirmed(&[("p".into(), Vote { report: "a".into(), yes: false, time: 1_050, passed: false })]));
    }

    #[test]
    fn whoever_reported_the_same_thing_is_thanked_for_its_confirmations() {
        let reports = [
            ("a".to_string(), report(Kind::Police, 0.0, 1_000)),
            ("b".to_string(), report(Kind::Police, 0.0, 1_010)),
        ];
        let yes = |phone: &str| (phone.to_string(), Vote { report: "a".into(), yes: true, time: 1_050, passed: false });
        let votes = [yes("p"), yes("q")];
        assert_eq!(thanks(&reports, &votes, "a"), Some(("a".to_string(), 2)));
        assert_eq!(thanks(&reports, &votes, "b"), Some(("a".to_string(), 2)));
        assert_eq!(thanks(&reports, &votes, "c"), None);
    }
}

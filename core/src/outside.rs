//! What plugins bring in from other services, put beside what the nodes say (docs/wiki/Writing-a-Plugin.md). Their ids start with
//! [`PREFIX`], so that nothing of theirs is taken for a node's: not voted on there, and not turned into a vote by a
//! report.

use h3o::{CellIndex, LatLng};

use crate::alerts::{Geo, Section, Spot};
use crate::geo::{metres, turn};
use crate::message::{Group, Kind};

/// Before every id from a plugin.
pub const PREFIX: &str = "p:";

/// What a spot is about, for telling whether two are the same thing. None for a kind that cannot be warned of.
fn group_of(kind: &str) -> Option<Group> {
    if kind == "camera" || kind == "red_light" {
        return Some(Group::Camera);
    }
    let kind: Kind = serde_json::from_value(serde_json::Value::String(kind.to_owned())).ok()?;
    // Map errors are for the node's operator, and drones are heard or declared, not passed on.
    Some(kind.group()).filter(|g| !matches!(g, Group::Review | Group::Drone))
}

fn same(a: &Spot, group: Group, b: &Spot) -> bool {
    let reach = match group {
        Group::Camera => 100.0,
        Group::Hazard(_) => 150.0,
        Group::Jam => 500.0,
        _ => 300.0,
    };
    let opposite = matches!((a.bearing, b.bearing), (Some(x), Some(y)) if turn(x, y) > 60.0);
    group_of(&b.kind) == Some(group)
        && metres(a.at.lat, a.at.lon, b.at.lat, b.at.lon) <= reach
        && !matches!((&a.road, &b.road), (Some(x), Some(y)) if x != y)
        && (group == Group::Police || !opposite)
}

/// `own` with what `theirs` adds: a thing already there, from a node or an earlier plugin, is not told twice.
#[uniffi::export]
pub fn with_outside(own: Vec<Spot>, theirs: Vec<Spot>) -> Vec<Spot> {
    let mut all = own;
    for spot in theirs {
        let Some(group) = group_of(&spot.kind) else { continue };
        if spot.id.starts_with(PREFIX) && !all.iter().any(|had| same(&spot, group, had)) {
            all.push(spot);
        }
    }
    all
}

/// The same for sections: one with both ends where another has them is that one.
#[uniffi::export]
pub fn with_outside_sections(own: Vec<Section>, theirs: Vec<Section>) -> Vec<Section> {
    let near = |a: Option<&Geo>, b: Option<&Geo>| {
        matches!((a, b), (Some(a), Some(b)) if metres(a.lat, a.lon, b.lat, b.lon) <= 200.0)
    };
    let mut all = own;
    for section in theirs {
        let had = all.iter().any(|s| {
            near(s.shape.first(), section.shape.first()) && near(s.shape.last(), section.shape.last())
        });
        if section.id.starts_with(PREFIX) && section.shape.len() >= 2 && !had {
            all.push(section);
        }
    }
    all
}

/// The middle of a map cell: a plugin is told where the cells around are, not where in one the phone is.
#[uniffi::export]
pub fn cell_centre(cell: String) -> Option<Geo> {
    let at = LatLng::from(cell.parse::<CellIndex>().ok()?);
    Some(Geo { lat: at.lat(), lon: at.lng() })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn spot(id: &str, kind: &str, lat: f64) -> Spot {
        Spot {
            id: id.into(),
            kind: kind.into(),
            at: Geo { lat, lon: 21.0 },
            bearing: None,
            road: None,
            confirmed: false,
            limit: None,
            size: None,
            brand: None,
        }
    }

    fn ids(spots: &[Spot]) -> Vec<&str> {
        spots.iter().map(|s| s.id.as_str()).collect()
    }

    #[test]
    fn a_thing_already_told_of_is_not_added_again() {
        let own = vec![spot("abc", "police", 52.0), spot("n1", "camera", 52.1)];
        let theirs = vec![
            spot("p:x:1", "police", 52.001),
            spot("p:x:2", "speed_camera", 52.1),
            spot("p:x:3", "police", 52.2),
            spot("p:y:4", "police", 52.2),
            spot("p:x:5", "crash", 52.0),
        ];
        assert_eq!(ids(&with_outside(own, theirs)), ["abc", "n1", "p:x:3", "p:x:5"]);
    }

    #[test]
    fn only_marked_ids_and_kinds_that_warn_are_taken() {
        let theirs = vec![
            spot("abc", "police", 52.0),
            spot("p:x:1", "no_such_thing", 52.0),
            spot("p:x:2", "wrong_limit", 52.0),
            spot("p:x:3", "drone", 52.0),
        ];
        assert!(with_outside(vec![], theirs).is_empty());
    }

    #[test]
    fn a_section_with_both_ends_the_same_is_one() {
        let section = |id: &str, from: f64| Section {
            id: id.into(),
            limit: None,
            length: 1000.0,
            shape: vec![Geo { lat: from, lon: 21.0 }, Geo { lat: from + 0.01, lon: 21.0 }],
        };
        let all = with_outside_sections(vec![section("a", 52.0)], vec![section("p:x:1", 52.0), section("p:x:2", 53.0)]);
        assert_eq!(all.iter().map(|s| s.id.as_str()).collect::<Vec<_>>(), ["a", "p:x:2"]);
    }
}

//! The road authority's incidents (GDDKiA): the disruptions its public road map is drawn from, served among the
//! drivers' reports. Only what gets in a driver's way is kept; a lower speed limit for works alone is left out.
//!
//! The source is that feed's address, or a saved copy of it.

use std::time::{Duration, Instant};

use serde::Deserialize;
use unomaps_core::merge::Marker;
use unomaps_core::message::Kind;

/// The feed is asked no more often than this: works and closures change over hours, not seconds.
const EVERY: Duration = Duration::from_secs(900);
/// Where no end is given, how long an incident is believed after it was last read.
const UNDATED_SECONDS: u64 = 24 * 3600;

#[derive(Deserialize)]
struct Feed {
    response: Vec<Record>,
}

/// Times are milliseconds since 1970.
#[derive(Deserialize)]
struct Record {
    id: String,
    latitude: f64,
    longitude: f64,
    start_date: Option<i64>,
    end_date: Option<i64>,
    expiration_date: Option<i64>,
    create_date: Option<i64>,
    effects: Option<String>,
    restrictions: Option<Vec<Restriction>>,
}

#[derive(Deserialize)]
struct Restriction {
    restriction_type: String,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Incident {
    pub marker: Marker,
    /// When it begins; it ends at `marker.expires`.
    pub start: u64,
}

/// What a record means for a driver; none where the road stays as it was.
fn kind(record: &Record) -> Option<Kind> {
    let has = |wanted: &[&str]| {
        record.restrictions.iter().flatten().any(|r| wanted.contains(&r.restriction_type.as_str()))
    };
    let effects = record.effects.as_deref().unwrap_or("");
    if has(&["ROAD_CLOSED"]) || effects.contains("Przerwa w ruchu") {
        return Some(Kind::RoadClosed);
    }
    let narrowed = has(&[
        "CARRIAGEWAY_CLOSURES",
        "SINGLE_ALTERNATE_LINE_TRAFFIC",
        "TEMPORARY_TRAFFIC_LIGHTS",
        "WIDTH_CHARACTERISTIC",
    ]);
    (narrowed || effects.contains("przez policję")).then_some(Kind::LaneBlocked)
}

/// The incidents in the feed, as read at `now`.
pub fn parse(json: &str, now: u64) -> anyhow::Result<Vec<Incident>> {
    let feed: Feed = serde_json::from_str(json)?;
    let seconds = |milliseconds: Option<i64>| milliseconds.and_then(|m| u64::try_from(m / 1000).ok());
    Ok(feed
        .response
        .iter()
        .filter_map(|record| {
            Some(Incident {
                start: seconds(record.start_date).unwrap_or(0),
                marker: Marker {
                    // "n…" marks what is not a driver's report: nobody votes on it.
                    id: format!("n-gddkia-{}", record.id),
                    kind: kind(record)?,
                    lat: record.latitude,
                    lon: record.longitude,
                    // The feed does not say which way it faces, so it warns both ways.
                    bearing: None,
                    road: None,
                    reports: 1,
                    yes: 0,
                    no: 0,
                    confirmed: true,
                    end: None,
                    time: seconds(record.create_date).unwrap_or(now),
                    expires: seconds(record.end_date.or(record.expiration_date)).unwrap_or(now + UNDATED_SECONDS),
                    brand: None,
                },
            })
        })
        .collect())
}

/// The incidents last read. On failure to read again they stay until they expire.
#[derive(Default)]
pub struct Incidents {
    asked: Option<Instant>,
    all: Vec<Incident>,
}

impl Incidents {
    pub fn due(&self) -> bool {
        self.asked.is_none_or(|at| at.elapsed() >= EVERY)
    }

    pub fn read(&mut self, json: anyhow::Result<String>, now: u64) -> anyhow::Result<()> {
        self.asked = Some(Instant::now());
        self.all = parse(&json?, now)?;
        Ok(())
    }

    pub fn at(&self, now: u64) -> impl Iterator<Item = &Marker> {
        self.all.iter().filter(move |i| i.start <= now && now < i.marker.expires).map(|i| &i.marker)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The shape of the feed, cut to what is read.
    fn feed(restrictions: &str, effects: &str) -> String {
        format!(
            r#"{{"response":[{{"id":"r1","start_date":1000000,"end_date":null,"expiration_date":9000000,
            "create_date":2000000,"latitude":52.2,"longitude":21.0,"effects":"{effects}",
            "restrictions":[{restrictions}]}}]}}"#
        )
    }

    fn of(restriction: &str, effects: &str) -> Option<Kind> {
        let restriction = format!(r#"{{"restriction_type":"{restriction}","value":1.0}}"#);
        parse(&feed(&restriction, effects), 0).unwrap().first().map(|i| i.marker.kind)
    }

    #[test]
    fn only_what_gets_in_the_way_is_kept() {
        assert_eq!(of("ROAD_CLOSED", ""), Some(Kind::RoadClosed));
        assert_eq!(of("SINGLE_ALTERNATE_LINE_TRAFFIC", ""), Some(Kind::LaneBlocked));
        assert_eq!(of("TEMPORARY_SPEED_LIMIT", ""), None);
        assert_eq!(of("TEMPORARY_SPEED_LIMIT", "Przerwa w ruchu"), Some(Kind::RoadClosed));
    }

    #[test]
    fn it_is_shown_from_its_start_to_its_end() {
        let mut incidents = Incidents::default();
        assert!(incidents.due());
        let closed = r#"{"restriction_type":"ROAD_CLOSED"}"#;
        incidents.read(Ok(feed(closed, "")), 0).unwrap();
        assert!(!incidents.due());
        let seen = |now| incidents.at(now).count();
        assert_eq!((seen(999), seen(1000), seen(8999), seen(9000)), (0, 1, 1, 0));
        assert!(incidents.read(Ok("<html>a challenge page</html>".into()), 0).is_err());
        assert_eq!(incidents.at(1000).count(), 1);
    }

    proptest::proptest! {
        #[test]
        fn whatever_the_feed_sends_is_read_or_refused(junk in ".{0,300}", at in 0..400usize, cut in 0..400usize) {
            let _ = parse(&junk, 0);
            // The real shape with something spliced into it, which gets much further than junk alone.
            let mut spoiled = feed(r#"{"restriction_type":"ROAD_CLOSED"}"#, "x");
            let at = (at % spoiled.len()).min(spoiled.len());
            if spoiled.is_char_boundary(at) {
                let end = (at + cut % 8).min(spoiled.len());
                if spoiled.is_char_boundary(end) {
                    spoiled.replace_range(at..end, &junk);
                }
            }
            let _ = parse(&spoiled, u64::MAX / 2);
        }
    }
}

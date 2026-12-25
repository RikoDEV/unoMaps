//! Average-speed sections: the camera at the end fines on the average over the whole stretch.

use std::collections::HashSet;

use crate::alerts::{Fix, Section, distance, project};
use crate::geo::turn;

#[derive(Clone, Copy, Debug, PartialEq, uniffi::Enum)]
pub enum SectionState {
    /// Joined part way, or the position was lost: no verdict, and the average only since then.
    Unknown,
    Within,
    /// Faster than the limit now, but the average is still legal.
    Fast,
    Over,
    /// No sensible speed brings the average back under the limit.
    Lost,
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct SectionView {
    pub id: String,
    /// For this vehicle.
    pub limit: Option<u32>,
    pub left: f64,
    pub length: f64,
    /// km/h since the entry, or since `partial` measuring began.
    pub average: Option<u32>,
    /// The entry was not seen: the average is not the one the camera will work out.
    pub partial: bool,
    /// The fastest the rest can be driven for the average to end at the limit, never above the limit.
    pub advise: Option<u32>,
    pub state: SectionState,
    pub estimated: bool,
}

#[derive(Clone, Debug, PartialEq, uniffi::Enum)]
pub enum SectionEvent {
    Entered { length: f64, limit: Option<u32> },
    /// Now over the limit while the average is still within it: a chime, no words.
    Fast,
    TooFast { advise: Option<u32>, left: f64 },
    Unrecoverable,
    /// The average is that of the whole section, and absent when the entry was not seen.
    NearEnd { average: Option<u32>, over: bool },
    Left { average: Option<u32>, over: bool },
}

const REPEAT_MS: u64 = 30_000;
/// Without a position for this long, what was measured can no longer be trusted.
const LOST_MS: u64 = 180_000;

#[derive(Default)]
struct Inside {
    section: Option<Section>,
    entered_ms: Option<u64>,
    /// Where and when measuring began, if that was not at the entry.
    joined: Option<(u64, f64)>,
    along: f64,
    /// When a real position was last seen, and when the values were last worked out.
    seen_ms: u64,
    worked_ms: u64,
    strayed: u8,
    warned_ms: Option<u64>,
    said_fast: bool,
    said_lost: bool,
    said_near: bool,
    estimated: bool,
}

#[derive(Default)]
pub(crate) struct SectionRun {
    inside: Inside,
    done: HashSet<String>,
    heavy: bool,
}

fn drawn_length(section: &Section) -> f64 {
    section.shape.windows(2).map(|p| distance(p[0], p[1])).sum()
}

/// The posted limit, or what a trailer or truck is held to.
fn limit_for(posted: Option<u32>, heavy: bool) -> Option<u32> {
    posted.map(|p| if heavy { p.min(if p >= 120 { 80 } else { 70 }) } else { p })
}

impl SectionRun {
    pub(crate) fn update(&mut self, sections: &[Section], fix: &Fix, heavy: bool) -> (Option<SectionView>, Vec<SectionEvent>) {
        self.heavy = heavy;
        let mut events = Vec::new();
        if self.inside.section.is_none() && !self.enter(sections, fix, &mut events) {
            return (None, events);
        }
        let inside = &mut self.inside;
        let Some(section) = inside.section.clone() else { return (None, events) };
        let Some(on) = project(&section.shape, fix.at) else { return (None, events) };
        if on.off > 100.0 {
            // Turned off, or a fix gone astray: three in a row means off.
            inside.strayed += 1;
            if inside.strayed >= 3 {
                self.inside = Inside::default();
            }
            return (None, events);
        }
        inside.strayed = 0;
        let silence = fix.time_ms.saturating_sub(inside.seen_ms);
        // A tunnel: the values go on being estimated; too long and the average is no longer ours to give.
        inside.estimated |= silence > 10_000;
        if silence > LOST_MS {
            inside.entered_ms = None;
            inside.joined = Some((fix.time_ms, on.along));
        }
        inside.seen_ms = fix.time_ms;
        inside.worked_ms = fix.time_ms;
        // A real position puts an estimate right, forwards or back.
        inside.along = if inside.estimated { on.along } else { inside.along.max(on.along) };
        self.view(fix.time_ms, fix.speed, events)
    }

    /// No position: the car is taken to go on at its last speed.
    pub(crate) fn tick(&mut self, now_ms: u64, speed: Option<u32>) -> Option<SectionView> {
        let inside = &mut self.inside;
        inside.section.as_ref()?;
        let silence = now_ms.saturating_sub(inside.seen_ms);
        if !(5_000..=LOST_MS).contains(&silence) {
            return None;
        }
        let step = now_ms.saturating_sub(inside.worked_ms) as f64 / 1_000.0;
        inside.along += f64::from(speed.unwrap_or(0)) / 3.6 * step;
        inside.worked_ms = now_ms;
        inside.estimated = true;
        // Nothing is announced on a guess.
        self.view(now_ms, speed, Vec::new()).0
    }

    fn view(&mut self, now_ms: u64, speed: Option<u32>, mut events: Vec<SectionEvent>) -> (Option<SectionView>, Vec<SectionEvent>) {
        let heavy = self.heavy;
        let inside = &mut self.inside;
        let Some(section) = &inside.section else { return (None, events) };
        // Distance along the road as the importer measured it, not the shape's own.
        let gone = (inside.along / drawn_length(section) * section.length).min(section.length);
        let left = section.length - gone;
        let seconds = inside.entered_ms.map(|t| now_ms.saturating_sub(t) as f64 / 1_000.0);
        let speed_over = |metres: f64, seconds: f64| (seconds > 3.0).then_some((metres / seconds * 3.6) as u32);
        let whole = seconds.and_then(|s| speed_over(gone, s));
        let partial = inside.entered_ms.is_none();
        let average = whole.or_else(|| {
            let (since, from) = inside.joined.filter(|_| partial)?;
            let metres = (inside.along - from).max(0.0) / drawn_length(section) * section.length;
            speed_over(metres, now_ms.saturating_sub(since) as f64 / 1_000.0)
        });
        let limit = limit_for(section.limit, heavy);
        let mut advise = None;
        let mut state = SectionState::Unknown;
        if let (Some(seconds), Some(limit)) = (seconds, limit) {
            let spare = section.length / (f64::from(limit) / 3.6) - seconds;
            let possible = (spare > 0.0).then_some((left / spare * 3.6) as u32);
            advise = possible.map(|x| x.min(limit)).or((left < 50.0).then_some(limit));
            let over = whole.is_some_and(|a| a > limit);
            state = if over && left >= 50.0 && possible.is_none_or(|x| x < limit / 2) {
                SectionState::Lost
            } else if over {
                SectionState::Over
            } else if speed.is_some_and(|s| s > limit) {
                SectionState::Fast
            } else {
                SectionState::Within
            };
        }
        let over = matches!(state, SectionState::Over | SectionState::Lost);
        match state {
            SectionState::Fast if !inside.said_fast => {
                inside.said_fast = true;
                events.push(SectionEvent::Fast);
            }
            SectionState::Within => inside.said_fast = false,
            SectionState::Over if inside.warned_ms.is_none_or(|t| now_ms.saturating_sub(t) >= REPEAT_MS) => {
                inside.warned_ms = Some(now_ms);
                events.push(SectionEvent::TooFast { advise, left });
            }
            SectionState::Lost if !inside.said_lost => {
                inside.said_lost = true;
                events.push(SectionEvent::Unrecoverable);
            }
            _ => {}
        }
        if left <= 500.0 && section.length > 800.0 && !inside.said_near {
            inside.said_near = true;
            events.push(SectionEvent::NearEnd { average: whole, over });
        }
        if left <= 30.0 {
            events.push(SectionEvent::Left { average: whole, over });
            self.done.insert(section.id.clone());
            self.inside = Inside::default();
            return (None, events);
        }
        let view = SectionView {
            id: section.id.clone(),
            limit,
            left,
            length: section.length,
            average,
            partial,
            advise: advise.filter(|_| state != SectionState::Lost),
            state,
            estimated: inside.estimated,
        };
        (Some(view), events)
    }

    fn enter(&mut self, sections: &[Section], fix: &Fix, events: &mut Vec<SectionEvent>) -> bool {
        for candidate in sections {
            let Some(on) = project(&candidate.shape, fix.at) else { continue };
            // On its road and going its way.
            if on.off > 30.0 || turn(on.bearing, fix.course) > 45.0 {
                continue;
            }
            if self.done.contains(&candidate.id) && on.along < 200.0 {
                continue;
            }
            if on.along > drawn_length(candidate) - 100.0 {
                continue;
            }
            events.push(SectionEvent::Entered { length: candidate.length, limit: limit_for(candidate.limit, self.heavy) });
            self.inside = Inside {
                section: Some(candidate.clone()),
                along: on.along,
                seen_ms: fix.time_ms,
                // Part way in, the entry time is not known.
                entered_ms: (on.along < 150.0).then_some(fix.time_ms),
                joined: (on.along >= 150.0).then_some((fix.time_ms, on.along)),
                ..Inside::default()
            };
            return true;
        }
        false
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::alerts::Geo;

    fn at(north: f64) -> Geo {
        Geo { lat: 52.0 + north / 111_195.0, lon: 21.0 }
    }

    /// 3.6 km at 100 km/h: 130 seconds if driven exactly at the limit.
    fn section() -> Section {
        Section { id: "r1".into(), limit: Some(100), length: 3_600.0, shape: vec![at(0.0), at(3_600.0)] }
    }

    /// A replayed drive: a fix a second.
    #[derive(Default)]
    struct Drive {
        run: SectionRun,
        position: f64,
        seconds: u64,
        heavy: bool,
        events: Vec<SectionEvent>,
        view: Option<SectionView>,
    }

    impl Drive {
        fn fix(&self, kmh: u32) -> Fix {
            Fix { at: at(self.position), course: 0.0, speed: Some(kmh), road: None, motorway: false, accuracy: 8.0, route: None, named: Vec::new(), time_ms: self.seconds * 1_000 }
        }

        fn go(&mut self, kmh: u32, seconds: u32) {
            for _ in 0..seconds {
                let (view, events) = self.run.update(&[section()], &self.fix(kmh), self.heavy);
                self.view = view;
                self.events.extend(events);
                self.position += f64::from(kmh) / 3.6;
                self.seconds += 1;
            }
        }

        /// No positions, only the clock, while the car goes on.
        fn tunnel(&mut self, kmh: u32, seconds: u32) {
            for _ in 0..seconds {
                self.position += f64::from(kmh) / 3.6;
                self.seconds += 1;
                if let Some(view) = self.run.tick(self.seconds * 1_000, Some(kmh)) {
                    self.view = Some(view);
                }
            }
        }

        fn state(&self) -> SectionState {
            self.view.as_ref().unwrap().state
        }
    }

    #[test]
    fn steady_within_the_limit() {
        let mut drive = Drive::default();
        drive.go(90, 150);
        assert_eq!(drive.view, None);
        assert!(!drive.events.iter().any(|e| matches!(e, SectionEvent::TooFast { .. })));
        assert!(matches!(drive.events.last(), Some(SectionEvent::Left { average: Some(89..=90), over: false })));
    }

    #[test]
    fn steady_speeding_warns_every_half_minute_and_ends_over() {
        let mut drive = Drive::default();
        drive.go(115, 120);
        let warned = drive.events.iter().filter(|e| matches!(e, SectionEvent::TooFast { .. })).count();
        assert!(warned >= 3, "{warned}");
        assert!(matches!(drive.events.last(), Some(SectionEvent::Left { over: true, .. })));
    }

    #[test]
    fn late_braking_brings_the_average_back() {
        let mut drive = Drive::default();
        drive.go(130, 40);
        assert_eq!(drive.state(), SectionState::Over);
        assert!((80..100).contains(&drive.view.as_ref().unwrap().advise.unwrap()));
        drive.go(70, 45);
        assert_eq!(drive.state(), SectionState::Within);
        assert_eq!(drive.view.as_ref().unwrap().advise, Some(100));
    }

    #[test]
    fn fast_with_a_legal_average_chimes_once() {
        let mut drive = Drive::default();
        drive.go(70, 30);
        drive.go(120, 5);
        assert_eq!(drive.state(), SectionState::Fast);
        assert_eq!(drive.events.iter().filter(|e| **e == SectionEvent::Fast).count(), 1);
    }

    #[test]
    fn too_late_to_recover() {
        let mut drive = Drive::default();
        drive.go(160, 70);
        assert_eq!(drive.state(), SectionState::Lost);
        assert_eq!(drive.view.as_ref().unwrap().advise, None);
        assert_eq!(drive.events.iter().filter(|e| **e == SectionEvent::Unrecoverable).count(), 1);
    }

    #[test]
    fn a_tunnel_is_estimated_and_marked_so() {
        let mut drive = Drive::default();
        drive.go(90, 20);
        let before = drive.view.as_ref().unwrap().left;
        drive.tunnel(90, 30);
        let inside = drive.view.clone().unwrap();
        assert!(inside.estimated && inside.left < before - 600.0);
        drive.go(90, 5);
        assert!(drive.view.as_ref().unwrap().estimated);
        assert_eq!(drive.state(), SectionState::Within);
    }

    #[test]
    fn a_position_lost_too_long_leaves_no_average() {
        let mut drive = Drive::default();
        drive.go(90, 10);
        drive.seconds += 200;
        drive.position += 500.0;
        drive.go(90, 3);
        assert_eq!(drive.state(), SectionState::Unknown);
    }

    #[test]
    fn joined_part_way_averages_from_there_and_passes_no_verdict() {
        let mut drive = Drive { position: 1_000.0, ..Drive::default() };
        drive.go(130, 10);
        assert_eq!(drive.state(), SectionState::Unknown);
        let view = drive.view.clone().unwrap();
        assert!(view.partial && matches!(view.average, Some(129..=130)), "{view:?}");
        drive.go(130, 70);
        assert!(drive.events.contains(&SectionEvent::NearEnd { average: None, over: false }));
        assert_eq!(drive.events.last(), Some(&SectionEvent::Left { average: None, over: false }));
    }

    #[test]
    fn leaving_part_way_and_the_other_direction_are_silent() {
        let mut drive = Drive::default();
        drive.go(90, 20);
        let elsewhere = Fix { at: Geo { lat: 52.01, lon: 21.01 }, ..drive.fix(90) };
        for _ in 0..5 {
            assert_eq!(drive.run.update(&[section()], &elsewhere, false).0, None);
        }
        let back = Fix { course: 180.0, ..drive.fix(90) };
        assert_eq!(SectionRun::default().update(&[section()], &back, false).0, None);
    }

    #[test]
    fn a_trailer_is_held_to_its_own_limit() {
        let mut drive = Drive { heavy: true, ..Drive::default() };
        drive.go(90, 30);
        assert_eq!(drive.view.as_ref().unwrap().limit, Some(70));
        assert_eq!(drive.state(), SectionState::Over);
    }
}

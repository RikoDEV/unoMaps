//! The record of a drive, and how smoothly and lawfully it was driven. Kept on the phone and nowhere else.
//!
//! A trip starts when the car first moves in driving mode or on a route, and ends once it has stood for a while, so
//! there is nothing to start or stop. Everything comes from position fixes about a second apart: a phone lying loose would
//! make its motion sensors worthless.

use std::sync::Mutex;

use serde::{Deserialize, Serialize};

use crate::geo::{metres, turn};

/// Standing this long ends a trip.
const ENDS_AFTER_MS: u64 = 5 * 60_000;
/// Slower than this is standing: GPS wanders.
const MOVING_KMH: f64 = 5.0;
/// Shorter than these is not a trip worth keeping.
const LEAST_METRES: f64 = 500.0;
const LEAST_MS: u64 = 60_000;
/// Over the limit by more than this counts against the driver, and by three times this counts double.
const TOLERANCE_KMH: f64 = 10.0;
/// Metres per second squared.
const HARSH_BRAKING: f64 = 3.5;
const HARSH_ACCELERATION: f64 = 3.0;
const HARSH_CORNERING: f64 = 4.0;
/// One manoeuvre lasts several fixes and counts once.
const SAME_MANOEUVRE_MS: u64 = 5_000;
/// Events are counted over at least this far, so that one on a short trip does not ruin it.
const RATED_OVER_METRES: f64 = 5_000.0;
/// The route is drawn from points at least this far apart, and no more of them than this.
const PATH_STEP_METRES: f64 = 25.0;
const PATH_POINTS: usize = 400;
/// The most each fault can take off the score.
pub const SPEEDING_CAP: f64 = 60.0;
pub const BRAKING_CAP: f64 = 25.0;
pub const ACCELERATION_CAP: f64 = 15.0;
pub const CORNERING_CAP: f64 = 15.0;

#[derive(Clone, uniffi::Record)]
pub struct TripFix {
    pub time_ms: u64,
    pub lat: f64,
    pub lon: f64,
    pub speed_kmh: f64,
    /// The way the car is going, degrees from north.
    pub course: f64,
    /// Metres.
    pub accuracy: f64,
    /// The limit here, if known.
    pub limit_kmh: Option<u32>,
    pub road: Option<String>,
}

/// A drive as it is kept. The penalties and the score are filled in as it is handed out.
#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
pub struct Trip {
    pub start_ms: u64,
    pub end_ms: u64,
    pub metres: f64,
    pub top_kmh: f64,
    /// How far the limit was known, and how far of that it was broken; far beyond it counts twice.
    pub known_metres: f64,
    pub over_metres: f64,
    pub brakes: u32,
    pub accelerations: u32,
    pub corners: u32,
    pub from: Option<String>,
    pub to: Option<String>,
    /// Where it went, as latitude and longitude.
    #[serde(default)]
    pub path: Vec<[f32; 2]>,
    #[serde(default)]
    pub speeding_points: u32,
    #[serde(default)]
    pub braking_points: u32,
    #[serde(default)]
    pub acceleration_points: u32,
    #[serde(default)]
    pub cornering_points: u32,
    #[serde(default)]
    pub score: u32,
}

impl Trip {
    fn worth_keeping(&self) -> bool {
        self.metres >= LEAST_METRES && self.end_ms.saturating_sub(self.start_ms) >= LEAST_MS
    }

    fn pass(&mut self, lat: f64, lon: f64) {
        let near = self.path.last().is_some_and(|last| {
            metres(f64::from(last[0]), f64::from(last[1]), lat, lon) < PATH_STEP_METRES
        });
        if near {
            return;
        }
        self.path.push([lat as f32, lon as f32]);
        // Too long a drive for that much detail: every other point will do.
        if self.path.len() > PATH_POINTS {
            let mut i = 0;
            self.path.retain(|_| {
                i += 1;
                i % 2 == 1
            });
        }
    }

    fn scored(mut self) -> Trip {
        let share = if self.known_metres > 0.0 { self.over_metres / self.known_metres } else { 0.0 };
        let rate = |events: u32| f64::from(events) / self.metres.max(RATED_OVER_METRES) * 10_000.0;
        let points = |cost: f64, cap: f64| cost.min(cap).round() as u32;
        self.speeding_points = points(share * 150.0, SPEEDING_CAP);
        self.braking_points = points(rate(self.brakes) * 6.0, BRAKING_CAP);
        self.acceleration_points = points(rate(self.accelerations) * 4.0, ACCELERATION_CAP);
        self.cornering_points = points(rate(self.corners) * 4.0, CORNERING_CAP);
        let lost = self.speeding_points + self.braking_points + self.acceleration_points + self.cornering_points;
        self.score = 100u32.saturating_sub(lost);
        self
    }
}

#[derive(Serialize, Deserialize, Default)]
struct State {
    trip: Option<Trip>,
    /// The last fix: time, place, speed and course.
    last: Option<(u64, f64, f64, f64, f64)>,
    braked_ms: u64,
    accelerated_ms: u64,
    cornered_ms: u64,
}

impl State {
    /// The trip, if it is over by `now` and was worth keeping. Forgotten either way once over.
    fn close(&mut self, now: u64) -> Option<Trip> {
        if self.trip.as_ref().is_none_or(|t| now.saturating_sub(t.end_ms) < ENDS_AFTER_MS) {
            return None;
        }
        self.last = None;
        self.trip.take().filter(Trip::worth_keeping).map(Trip::scored)
    }

    fn take(&mut self, fix: &TripFix) -> Option<Trip> {
        if fix.accuracy > 30.0 {
            return None;
        }
        let finished = self.close(fix.time_ms);
        let moving = fix.speed_kmh >= MOVING_KMH;
        if self.trip.is_none() {
            if !moving {
                return finished;
            }
            self.trip = Some(Trip {
                start_ms: fix.time_ms,
                end_ms: fix.time_ms,
                from: fix.road.clone(),
                ..Trip::default()
            });
        }
        let last = self.last.replace((fix.time_ms, fix.lat, fix.lon, fix.speed_kmh, fix.course));
        let Some(trip) = self.trip.as_mut() else { return finished };
        if moving {
            trip.end_ms = fix.time_ms;
            trip.pass(fix.lat, fix.lon);
            trip.top_kmh = trip.top_kmh.max(fix.speed_kmh);
            if fix.road.is_some() {
                trip.to = fix.road.clone();
                trip.from = trip.from.take().or(fix.road.clone());
            }
        }
        let Some((time, lat, lon, speed, course)) = last else { return finished };
        let seconds = fix.time_ms.saturating_sub(time) as f64 / 1000.0;
        // After a gap, what happened in it is anyone's guess.
        if !(0.5..=10.0).contains(&seconds) || !(moving || speed >= MOVING_KMH) {
            return finished;
        }
        let far = metres(lat, lon, fix.lat, fix.lon);
        // A jump of the position is not a distance driven.
        if far > 90.0 * seconds {
            return finished;
        }
        trip.metres += far;
        if let Some(limit) = fix.limit_kmh {
            trip.known_metres += far;
            let over = fix.speed_kmh - f64::from(limit);
            if over > 3.0 * TOLERANCE_KMH {
                trip.over_metres += 2.0 * far;
            } else if over > TOLERANCE_KMH {
                trip.over_metres += far;
            }
        }
        if seconds > 3.0 {
            return finished;
        }
        let gathered = (fix.speed_kmh - speed) / 3.6 / seconds;
        let counts = |since: &mut u64| {
            let new = fix.time_ms.saturating_sub(*since) > SAME_MANOEUVRE_MS;
            *since = fix.time_ms;
            u32::from(new)
        };
        // Beyond what tyres can do is a fault of the signal.
        if (HARSH_BRAKING..12.0).contains(&-gathered) {
            trip.brakes += counts(&mut self.braked_ms);
        }
        if (HARSH_ACCELERATION..12.0).contains(&gathered) {
            trip.accelerations += counts(&mut self.accelerated_ms);
        }
        let yaw = turn(course, fix.course) / seconds;
        if fix.speed_kmh > 18.0 && yaw < 60.0 && fix.speed_kmh / 3.6 * yaw.to_radians() > HARSH_CORNERING {
            trip.corners += counts(&mut self.cornered_ms);
        }
        finished
    }
}

/// Watches fixes and hands out trips as JSON of a [Trip].
#[derive(uniffi::Object)]
pub struct TripRecorder {
    state: Mutex<State>,
}

fn json(trip: Trip) -> String {
    serde_json::to_string(&trip).unwrap_or_default()
}

#[uniffi::export]
impl TripRecorder {
    /// `saved` is from [TripRecorder::save], so that a drive outlives the app being closed.
    #[uniffi::constructor]
    pub fn new(saved: Option<String>) -> Self {
        let state = saved.and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
        TripRecorder { state: Mutex::new(state) }
    }

    /// The finished trip, if this fix shows that one is over.
    pub fn on_fix(&self, fix: TripFix) -> Option<String> {
        self.state.lock().unwrap().take(&fix).map(json)
    }

    /// The finished trip, if one has ended by now without a fix to say so.
    pub fn close(&self, now_ms: u64) -> Option<String> {
        self.state.lock().unwrap().close(now_ms).map(json)
    }

    /// The trip still going on, once it is long enough to show.
    pub fn current(&self) -> Option<String> {
        let state = self.state.lock().unwrap();
        state.trip.clone().filter(Trip::worth_keeping).map(Trip::scored).map(json)
    }

    pub fn save(&self) -> String {
        serde_json::to_string(&*self.state.lock().unwrap()).unwrap_or_default()
    }

    /// Forgets the trip going on.
    pub fn discard(&self) {
        *self.state.lock().unwrap() = State::default();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Drives north, one fix a second, at the given speeds.
    fn drive(recorder: &TripRecorder, start: u64, speeds: &[f64], limit: Option<u32>) -> u64 {
        let mut north = 52.0 + start as f64 * 1e-9;
        for (i, speed) in speeds.iter().enumerate() {
            north += speed / 3.6 / 111_195.0;
            let fix = TripFix {
                time_ms: start + i as u64 * 1_000,
                lat: north,
                lon: 21.0,
                speed_kmh: *speed,
                course: 0.0,
                accuracy: 5.0,
                limit_kmh: limit,
                road: Some("Puławska".into()),
            };
            assert_eq!(recorder.on_fix(fix), None);
        }
        start + speeds.len() as u64 * 1_000
    }

    fn finished(recorder: &TripRecorder, at: u64) -> Trip {
        serde_json::from_str(&recorder.close(at + ENDS_AFTER_MS).unwrap()).unwrap()
    }

    #[test]
    fn a_calm_drive_within_the_limit_scores_full_marks() {
        let recorder = TripRecorder::new(None);
        let end = drive(&recorder, 1_000_000, &[50.0; 120], Some(50));
        assert!(recorder.close(end + 60_000).is_none(), "a short stop does not end it");
        let trip = finished(&recorder, end);
        assert!((1_600.0..1_700.0).contains(&trip.metres), "{}", trip.metres);
        assert!((50..=70).contains(&trip.path.len()), "{}", trip.path.len());
        assert_eq!((trip.score, trip.from.as_deref()), (100, Some("Puławska")));
    }

    #[test]
    fn speeding_and_hard_braking_cost_points() {
        let recorder = TripRecorder::new(None);
        let mut speeds = vec![75.0; 100];
        // From 75 to 30 in three seconds: one braking, however many fixes it takes.
        speeds.extend([60.0, 45.0, 30.0]);
        speeds.extend([30.0; 20]);
        let end = drive(&recorder, 1_000_000, &speeds, Some(50));
        let trip = finished(&recorder, end);
        assert_eq!((trip.brakes, trip.accelerations), (1, 0));
        assert_eq!(trip.speeding_points, SPEEDING_CAP as u32);
        assert!(trip.braking_points > 0);
        assert_eq!(trip.score, 100 - trip.speeding_points - trip.braking_points);
    }

    #[test]
    fn an_unknown_limit_is_never_counted_against() {
        let recorder = TripRecorder::new(None);
        let end = drive(&recorder, 1_000_000, &[140.0; 100], None);
        let trip = finished(&recorder, end);
        assert_eq!((trip.known_metres, trip.score), (0.0, 100));
    }

    #[test]
    fn standing_still_or_barely_moving_is_no_trip() {
        let recorder = TripRecorder::new(None);
        drive(&recorder, 1_000_000, &[0.0; 600], None);
        assert!(recorder.current().is_none());
        let end = drive(&recorder, 2_000_000, &[20.0; 30], None);
        assert!(recorder.close(end + ENDS_AFTER_MS).is_none());
    }

    #[test]
    fn a_long_route_is_thinned_to_a_bounded_line() {
        let recorder = TripRecorder::new(None);
        let end = drive(&recorder, 1_000_000, &[100.0; 2_000], None);
        let path = finished(&recorder, end).path;
        assert!(path.len() <= PATH_POINTS && path.len() > PATH_POINTS / 3);
        assert!(path.windows(2).all(|w| w[1][0] > w[0][0]));
    }

    #[test]
    fn a_saved_trip_goes_on_after_a_restart() {
        let first = TripRecorder::new(None);
        let end = drive(&first, 1_000_000, &[50.0; 60], None);
        let second = TripRecorder::new(Some(first.save()));
        let end = drive(&second, end, &[50.0; 60], None);
        assert!(finished(&second, end).metres > 1_600.0);
    }
}

//! What may be shown where. Police and camera warnings are against the law in some countries (Switzerland, Germany while
//! driving, France unless blurred into danger zones) and have not been reviewed in most others, so until a lawyer says
//! otherwise they work in Poland only. Hazards work everywhere. Decided on the phone, from its own position.

use crate::poland::BORDER;

/// Whether police and camera warnings may be given here.
#[uniffi::export]
pub fn enforcement_allowed(lat: f64, lon: f64) -> bool {
    // Count the borders crossed going east: odd from inside.
    BORDER.windows(2).fold(false, |inside, side| {
        let ((ax, ay), (bx, by)) = (side[0], side[1]);
        inside ^ ((ay > lat) != (by > lat) && lon < ax + (lat - ay) / (by - ay) * (bx - ax))
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn warns_of_police_in_poland_only() {
        // Warsaw, Gdansk, Wroclaw, Zakopane, Suwalki, Szczecin.
        for (lat, lon) in [(52.23, 21.01), (54.35, 18.65), (51.11, 17.03), (49.30, 19.95), (54.10, 22.93), (53.43, 14.55)] {
            assert!(enforcement_allowed(lat, lon), "{lat},{lon}");
        }
        // Berlin, Zurich, Paris, Prague, Vilnius, Lviv, Kaliningrad, Kosice.
        for (lat, lon) in
            [(52.52, 13.40), (47.37, 8.54), (48.86, 2.35), (50.08, 14.44), (54.69, 25.28), (49.84, 24.03), (54.71, 20.51), (48.72, 21.26)]
        {
            assert!(!enforcement_allowed(lat, lon), "{lat},{lon}");
        }
    }
}

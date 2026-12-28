//! Cameras and sections as OpenStreetMap has them now, from an Overpass server, in place of those in the node's file.

use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::time::Duration;

use serde_json::Value;
use unomaps_core::cameras::Cameras;

use crate::{Enforcement, Found, Tagged, build, neighbours, relative, summary};

const OVERPASS: &str = "https://overpass-api.de/api/interpreter";
const LARGEST_ANSWER: u64 = 64 * 1024 * 1024;

/// Everything in the country that `Found` needs. Ways are asked for only where a camera's direction is relative to one.
/// The answer is in the order of an extract, by id: of several relations with one camera, the last gives its direction.
fn question(country: &str) -> String {
    format!(
        r#"[out:json][timeout:180];
area["ISO3166-1"="{country}"][admin_level=2]->.country;
relation["type"="enforcement"](area.country)->.r;
node["highway"="speed_camera"](area.country)->.c;
node(r.r)->.m;
node.c[~"^(camera:)?direction$"~"^(forward|backward)$"]->.f;
way(bn.f)["highway"]->.w;
(.r; .c; .m; .w; node(w.w););
out body;"#
    )
}

fn read(answer: &Value) -> anyhow::Result<Found> {
    // Overpass says that it ran out of time or memory in a remark, beside whatever it had found by then.
    if let Some(remark) = answer["remark"].as_str() {
        anyhow::bail!("the answer is not whole: {remark}");
    }
    let elements = answer["elements"].as_array().ok_or_else(|| anyhow::anyhow!("no elements in the answer"))?;
    let mut found = Found::default();
    let mut ways: Vec<Vec<i64>> = Vec::new();
    for element in elements {
        let Some(id) = element["id"].as_i64() else { continue };
        let tags: HashMap<&str, &str> = element["tags"]
            .as_object()
            .into_iter()
            .flatten()
            .filter_map(|(key, value)| Some((key.as_str(), value.as_str()?)))
            .collect();
        match element["type"].as_str() {
            Some("node") => {
                let (Some(lat), Some(lon)) = (element["lat"].as_f64(), element["lon"].as_f64()) else { continue };
                found.places.insert(id, (lat, lon));
                found.tagged.extend(Tagged::read(&tags).map(|camera| (id, camera)));
            }
            Some("way") => {
                ways.push(element["nodes"].as_array().into_iter().flatten().filter_map(Value::as_i64).collect());
            }
            Some("relation") => {
                let members = element["members"].as_array().into_iter().flatten();
                let nodes = members.filter(|m| m["type"] == "node");
                let nodes = nodes.filter_map(|m| Some((m["role"].as_str()?, m["ref"].as_i64()?)));
                found.enforcements.extend(Enforcement::read(id, &tags, nodes));
            }
            _ => {}
        }
    }
    let relative = relative(&found.tagged);
    for way in &ways {
        neighbours(way, &relative, &mut found.segments);
    }
    Ok(found)
}

/// Refuses a list without most of what was there before: the router was down, or it is another country's.
fn plausible(before: &Cameras, after: &Cameras) -> anyhow::Result<()> {
    fn most_kept<'a>(what: &str, before: impl Iterator<Item = &'a String>, after: impl Iterator<Item = &'a String>) -> anyhow::Result<()> {
        let after: HashSet<&String> = after.collect();
        let before: Vec<&String> = before.collect();
        let kept = before.iter().filter(|id| after.contains(**id)).count();
        anyhow::ensure!(kept * 2 >= before.len(), "only {kept} of {} {what} are left; keeping the old file", before.len());
        Ok(())
    }
    most_kept("cameras", before.cameras.iter().map(|c| &c.id), after.cameras.iter().map(|c| &c.id))?;
    most_kept("sections", before.sections.iter().map(|s| &s.id), after.sections.iter().map(|s| &s.id))
}

pub fn run(file: &Path, router: &str) -> anyhow::Result<()> {
    let setting = |name, usual: &str| std::env::var(name).ok().filter(|v| !v.is_empty()).unwrap_or(usual.to_string());
    let country = setting("MAP_COUNTRY", "PL");
    anyhow::ensure!(
        country.len() == 2 && country.bytes().all(|b| b.is_ascii_uppercase()),
        "MAP_COUNTRY is two capital letters, as PL"
    );
    let before: Cameras = serde_json::from_slice(&std::fs::read(file)?)?;
    let answer: Value = ureq::post(setting("CAMERAS_OVERPASS_URL", OVERPASS))
        .config()
        .timeout_global(Some(Duration::from_secs(300)))
        .build()
        .header("User-Agent", concat!("unomaps-importer/", env!("CARGO_PKG_VERSION")))
        .send_form([("data", question(&country))])?
        .body_mut()
        .with_config()
        .limit(LARGEST_ANSWER)
        .read_json()?;
    let (after, failed) = build(&read(&answer)?, Some(router));
    plausible(&before, &after)?;
    // Beside the file and then over it, so that the node never reads half of one.
    let part = file.with_extension("json.part");
    std::fs::write(&part, serde_json::to_vec(&after)?)?;
    std::fs::rename(&part, file)?;
    summary(&after, failed);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn reads_cameras_red_lights_and_relative_directions() {
        let answer = json!({ "elements": [
            { "type": "node", "id": 1, "lat": 52.0, "lon": 21.0,
                "tags": { "highway": "speed_camera", "maxspeed": "50", "direction": "backward" } },
            { "type": "node", "id": 2, "lat": 51.999, "lon": 21.0 },
            { "type": "node", "id": 3, "lat": 52.001, "lon": 21.0 },
            { "type": "way", "id": 9, "nodes": [2, 1, 3], "tags": { "highway": "primary" } },
            { "type": "node", "id": 4, "lat": 53.0, "lon": 21.0, "tags": { "man_made": "surveillance" } },
            { "type": "node", "id": 5, "lat": 53.0, "lon": 20.99 },
            { "type": "relation", "id": 7, "tags": { "type": "enforcement", "enforcement": "traffic_signals" },
                "members": [{ "type": "node", "ref": 4, "role": "device" }, { "type": "node", "ref": 5, "role": "from" },
                    { "type": "way", "ref": 9, "role": "device" }] },
        ] });
        let (all, failed) = build(&read(&answer).unwrap(), None);
        assert_eq!((all.cameras.len(), all.sections.len(), failed), (2, 0, 0));
        let (speed, light) = (&all.cameras[0], &all.cameras[1]);
        assert_eq!((speed.id.as_str(), speed.red_light, speed.limit), ("n1", false, Some(50)));
        assert!((speed.bearing.unwrap() - 180.0).abs() < 1.0);
        assert_eq!((light.id.as_str(), light.red_light), ("n4", true));
        assert!((light.bearing.unwrap() - 90.0).abs() < 1.0);
    }

    #[test]
    fn an_answer_cut_short_is_refused() {
        assert!(read(&json!({ "elements": [], "remark": "runtime error: Query timed out" })).is_err());
        assert!(read(&json!({})).is_err());
    }

    #[test]
    fn a_list_that_lost_most_of_its_cameras_or_sections_is_refused() {
        let list = |cameras: std::ops::Range<i32>, sections: std::ops::Range<i32>| -> Cameras {
            let cameras: Vec<Value> =
                cameras.map(|i| json!({ "id": format!("n{i}"), "red_light": false, "lat": 52.0, "lon": 21.0 })).collect();
            let sections: Vec<Value> =
                sections.map(|i| json!({ "id": format!("r{i}"), "length": 900.0, "shape": [] })).collect();
            serde_json::from_value(json!({ "cameras": cameras, "sections": sections })).unwrap()
        };
        let before = list(0..10, 0..4);
        assert!(plausible(&before, &list(3..14, 1..5)).is_ok());
        assert!(plausible(&before, &list(0..10, 0..0)).is_err());
        assert!(plausible(&before, &list(20..40, 0..4)).is_err());
        assert!(plausible(&list(0..0, 0..0), &before).is_ok());
    }
}

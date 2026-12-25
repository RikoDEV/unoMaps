//! Takedown: markers an operator has removed from this node. One id per line, as `/v1/cells` gives it; `#` starts a
//! comment, for the reason and date. Read again whenever the file changes, so nothing has to be restarted.
//!
//! It acts on this node only. A marker is a fixed kind at a place, with no text or picture and no author to tell.

use std::collections::HashSet;
use std::path::PathBuf;
use std::sync::Mutex;
use std::time::SystemTime;

#[derive(Default)]
pub struct Hidden {
    file: Option<PathBuf>,
    read: Mutex<(Option<SystemTime>, HashSet<String>)>,
}

impl Hidden {
    pub fn new(file: Option<PathBuf>) -> Hidden {
        Hidden { file, read: Default::default() }
    }

    pub fn ids(&self) -> HashSet<String> {
        let Some(file) = &self.file else { return HashSet::new() };
        let mut read = self.read.lock().unwrap();
        let changed = std::fs::metadata(file).and_then(|m| m.modified()).ok();
        if changed != read.0 {
            // A file that cannot be read keeps what was hidden before.
            if let Ok(text) = std::fs::read_to_string(file) {
                let ids = text.lines().filter_map(|l| l.split('#').next()).map(str::trim).filter(|l| !l.is_empty());
                *read = (changed, ids.map(str::to_owned).collect());
            }
        }
        read.1.clone()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_ids_past_comments() {
        let file = std::env::temp_dir().join(format!("unomaps-hidden-{}.txt", std::process::id()));
        std::fs::write(&file, "# takedowns\nabc  # false report\n\ndef\n").unwrap();
        let ids = Hidden::new(Some(file.clone())).ids();
        std::fs::remove_file(&file).unwrap();
        assert_eq!(ids, ["abc".to_string(), "def".to_string()].into());
    }
}

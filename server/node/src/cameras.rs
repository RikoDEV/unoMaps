//! The cameras and average-speed sections the node serves: the importer's file, or the node's own newer list. The node
//! asks an Overpass server for one once a day and keeps it among its data, as the importer's file may not be its to write.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, RwLock, RwLockReadGuard};
use std::time::{Duration, SystemTime};

use unomaps_core::cameras::Cameras;
use unomaps_importer::{refresh, summary};

use crate::{Config, Node};

const DAY: Duration = Duration::from_secs(86_400);
const AGAIN: Duration = Duration::from_secs(3_600);

/// When the two files were written.
type Written = (Option<SystemTime>, Option<SystemTime>);

#[derive(Default)]
pub struct List {
    imported: Option<PathBuf>,
    own: Option<PathBuf>,
    now: RwLock<Cameras>,
    read: Mutex<Written>,
}

fn written(file: Option<&Path>) -> Option<SystemTime> {
    file.and_then(|f| std::fs::metadata(f).and_then(|m| m.modified()).ok())
}

fn read(file: &Path) -> anyhow::Result<Cameras> {
    Ok(serde_json::from_slice(&std::fs::read(file)?)?)
}

impl List {
    pub fn open(config: &Config) -> anyhow::Result<List> {
        let own = config.data.as_ref().map(|data| data.join("cameras.json"));
        let list = List { imported: config.cameras.clone(), own, ..List::default() };
        // Taken before reading, so that a file replaced meanwhile is read again.
        *list.read.lock().unwrap() = list.written();
        *list.now.write().unwrap() = list.newest()?;
        Ok(list)
    }

    pub fn now(&self) -> RwLockReadGuard<'_, Cameras> {
        self.now.read().unwrap()
    }

    fn written(&self) -> Written {
        (written(self.imported.as_deref()), written(self.own.as_deref()))
    }

    fn newest(&self) -> anyhow::Result<Cameras> {
        let Some(file) = &self.imported else { return Ok(Cameras::default()) };
        let imported = read(file)?;
        let (of_import, of_own) = self.written();
        if of_own > of_import
            && let Some(Ok(own)) = self.own.as_deref().map(read)
            // Not one of the country served before.
            && refresh::plausible(&imported, &own).is_ok()
        {
            return Ok(own);
        }
        Ok(imported)
    }

    /// Reads the list again when either file has changed.
    pub fn tend(&self) {
        let now = self.written();
        if std::mem::replace(&mut *self.read.lock().unwrap(), now) == now || self.imported.is_none() {
            return;
        }
        match self.newest() {
            Ok(cameras) => {
                println!("read {} cameras and {} sections", cameras.cameras.len(), cameras.sections.len());
                *self.now.write().unwrap() = cameras;
            }
            Err(error) => eprintln!("could not read the new cameras, keeping the old: {error}"),
        }
    }

    /// How long until the newest list is a day old.
    fn due_in(&self) -> Duration {
        let (imported, own) = self.written();
        let age = imported.max(own).and_then(|at| at.elapsed().ok()).unwrap_or_default();
        DAY.saturating_sub(age)
    }

    fn refresh(&self, overpass: &str, country: &str, router: &str) -> anyhow::Result<()> {
        let Some(own) = &self.own else { return Ok(()) };
        let before = self.now().clone();
        let (after, failed) = refresh::latest(overpass, country, router, &before)?;
        // Beside the file and then over it, so that half of one is never read.
        let part = own.with_extension("json.part");
        std::fs::write(&part, serde_json::to_vec(&after)?)?;
        std::fs::rename(&part, own)?;
        summary(&after, failed);
        self.tend();
        Ok(())
    }
}

/// Once a day, where there is a list to keep current, a router to measure its sections with and a folder to keep it in.
pub fn keep_current(node: &Arc<Node>) {
    let config = node.config();
    let (Some(overpass), Some(router), Some(_), Some(_)) =
        (config.cameras_overpass.clone(), config.valhalla.clone(), &config.cameras, &config.data)
    else {
        return;
    };
    let node = node.clone();
    tokio::spawn(async move {
        loop {
            let due = node.cameras.due_in();
            if !due.is_zero() {
                tokio::time::sleep(due).await;
                continue;
            }
            let (asking, overpass, router) = (node.clone(), overpass.clone(), router.clone());
            let done = tokio::task::spawn_blocking(move || {
                asking.cameras.refresh(&overpass, &asking.config().country, &router)
            });
            if let Err(error) = done.await.map_err(anyhow::Error::from).flatten() {
                eprintln!("no newer cameras, trying again in an hour: {error}");
                tokio::time::sleep(AGAIN).await;
            }
        }
    });
}

//! The messages a node holds. Every node that holds the same messages gives the same markers.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::PathBuf;

use redb::{Database, ReadableDatabase, ReadableTable, TableDefinition};

use unomaps_core::merge::{Marker, markers_trusting, thanks};
use unomaps_core::message::{Body, Group, Message, Report, Vote};
use unomaps_core::traffic::{Flow, WINDOW_SECONDS, flows};

struct Stored {
    message: Message,
    body: Body,
}

/// How soon after a report its denials count against what its writer staked. Later ones only say it has gone.
const DENIED_WITHIN: u64 = 10 * 60;

/// How long a map error waits for someone to look at it. The privacy policy says so.
const ERRORS_KEPT: u64 = 90 * 86_400;

/// Whether a report was borne out, and what was staked on it.
#[derive(serde::Serialize, Debug, PartialEq)]
pub struct Verdict {
    /// The report's one-time key, to check a claim to have written it.
    pub key: String,
    pub backed: bool,
    pub stamped: bool,
}

#[derive(serde::Serialize, Debug, PartialEq)]
pub struct Thanks {
    pub likes: usize,
    pub live: bool,
}

/// Messages as they travel, by id.
const MESSAGES: TableDefinition<&str, &[u8]> = TableDefinition::new("messages");

/// As `markers` takes them.
type Reports = Vec<(String, Report)>;
type Votes = Vec<(String, Vote)>;

#[derive(Default)]
pub struct Store {
    database: Option<Database>,
    /// Map errors, one a line: messages are forgotten after a day, and nobody looks that often.
    errors: Option<PathBuf>,
    held: BTreeMap<String, Stored>,
    /// Which message spent each token, and which used each pseudonym on each report.
    tokens: HashMap<String, String>,
    pseudonyms: HashMap<(String, String), String>,
}

#[derive(Debug, PartialEq)]
pub enum Insert {
    New,
    /// Held already, as gossip and catching up will often find.
    Known,
    /// Its token or pseudonym has been used by a message that wins over it.
    Spent,
}

fn scope(id: &str, body: &Body) -> String {
    match body {
        Body::Report(_) => id.to_string(),
        Body::Vote(v) => v.report.clone(),
        Body::Probe(p) => p.scope().unwrap_or_default(),
    }
}

/// Which of two messages that cannot both stand is kept: a report over a vote, then the lower id. It does not depend
/// on which arrived first, so nodes that saw them in different orders still agree.
fn rank<'a>(id: &'a str, body: &Body) -> (u8, &'a str) {
    (matches!(body, Body::Vote(_) | Body::Probe(_)) as u8, id)
}

impl Store {
    pub fn open(directory: Option<PathBuf>, oldest_day: u32) -> anyhow::Result<Self> {
        let mut store = Store::default();
        let Some(directory) = directory else { return Ok(store) };
        std::fs::create_dir_all(&directory)?;
        let database = Database::create(directory.join("messages.redb"))?;
        let write = database.begin_write()?;
        write.open_table(MESSAGES)?;
        write.commit()?;
        let mut saved = Vec::new();
        for row in database.begin_read()?.open_table(MESSAGES)?.iter()? {
            let (id, bytes) = row?;
            saved.push((id.value().to_string(), bytes.value().to_vec()));
        }
        let mut old = Vec::new();
        for (id, bytes) in saved {
            let read = Message::decode(&bytes).and_then(|m| Some((serde_json::from_str::<Body>(&m.body).ok()?, m)));
            match read {
                Some((body, message)) if message.day >= oldest_day => {
                    store.insert(message, body);
                }
                _ => old.push(id),
            }
        }
        store.database = Some(database);
        store.errors = Some(directory.join("review.jsonl"));
        store.erase(&old);
        Ok(store)
    }

    fn save(&self, id: &str, message: &Message) {
        let Some(database) = &self.database else { return };
        let written = (|| -> Result<(), redb::Error> {
            let write = database.begin_write()?;
            write.open_table(MESSAGES)?.insert(id, message.encode().as_slice())?;
            write.commit()?;
            Ok(())
        })();
        if let Err(error) = written {
            eprintln!("could not save a message: {error}");
        }
    }

    fn erase(&self, ids: &[String]) {
        let Some(database) = &self.database else { return };
        if ids.is_empty() {
            return;
        }
        let erased = (|| -> Result<(), redb::Error> {
            let write = database.begin_write()?;
            {
                let mut table = write.open_table(MESSAGES)?;
                for id in ids {
                    table.remove(id.as_str())?;
                }
            }
            write.commit()?;
            Ok(())
        })();
        if let Err(error) = erased {
            eprintln!("could not erase old messages: {error}");
        }
    }

    pub fn knows(&self, id: &str) -> bool {
        self.held.contains_key(id)
    }

    /// The caller has verified the message.
    pub fn insert(&mut self, message: Message, body: Body) -> Insert {
        let id = message.id();
        if self.held.contains_key(&id) {
            return Insert::Known;
        }
        let claim = (scope(&id, &body), message.pseudonym.clone());
        let rivals: Vec<String> =
            [self.tokens.get(&message.key), self.pseudonyms.get(&claim)].into_iter().flatten().cloned().collect();
        if rivals.iter().any(|r| self.held.get(r).is_some_and(|s| rank(r, &s.body) < rank(&id, &body))) {
            return Insert::Spent;
        }
        for rival in &rivals {
            self.remove(rival);
        }
        self.erase(&rivals);
        self.tokens.insert(message.key.clone(), id.clone());
        self.pseudonyms.insert(claim, id.clone());
        // Speed samples are of use for minutes: not worth writing down.
        if !matches!(body, Body::Probe(_)) {
            self.save(&id, &message);
        }
        if let (Some(file), Body::Report(report)) = (&self.errors, &body)
            && report.kind.group() == Group::Review
        {
            let line = serde_json::to_string(report).unwrap_or_default();
            let written = std::fs::OpenOptions::new()
                .create(true)
                .append(true)
                .open(file)
                .and_then(|mut f| std::io::Write::write_all(&mut f, format!("{line}\n").as_bytes()));
            if let Err(error) = written {
                eprintln!("could not keep a map error: {error}");
            }
        }
        self.held.insert(id, Stored { message, body });
        Insert::New
    }

    fn remove(&mut self, id: &str) {
        if let Some(stored) = self.held.remove(id) {
            self.tokens.remove(&stored.message.key);
            self.pseudonyms.remove(&(scope(id, &stored.body), stored.message.pseudonym.clone()));
        }
    }

    pub fn forget_before(&mut self, day: u32) {
        self.retain(|message| message.day >= day);
    }

    /// Drops what no longer passes, such as messages under keys that are not trusted any more.
    pub fn retain(&mut self, keep: impl Fn(&Message) -> bool) {
        let gone: Vec<String> = self.held.iter().filter(|(_, s)| !keep(&s.message)).map(|(i, _)| i.clone()).collect();
        for id in &gone {
            self.remove(id);
        }
        self.erase(&gone);
    }

    /// Where the report with this id is, if held.
    pub fn place_of(&self, id: &str) -> Option<(f64, f64)> {
        match &self.held.get(id)?.body {
            Body::Report(r) => Some((r.lat, r.lon)),
            Body::Vote(_) | Body::Probe(_) => None,
        }
    }

    /// Drops map errors nobody has dealt with in time, from the file they wait in.
    pub fn forget_errors(&mut self, now: u64) {
        let Some(file) = &self.errors else { return };
        let Ok(kept) = std::fs::read_to_string(file) else { return };
        let recent = |line: &&str| serde_json::from_str::<Report>(line).is_ok_and(|r| r.time + ERRORS_KEPT > now);
        let left: String = kept.lines().filter(recent).map(|line| format!("{line}\n")).collect();
        if left != kept
            && let Err(error) = std::fs::write(file, left)
        {
            eprintln!("could not erase old map errors: {error}");
        }
    }

    /// Drops samples too old to say anything about the road now.
    pub fn forget_probes(&mut self, now: u64) {
        let old: Vec<String> = self
            .held
            .iter()
            .filter(|(_, s)| matches!(&s.body, Body::Probe(p) if p.time + 2 * WINDOW_SECONDS < now))
            .map(|(id, _)| id.clone())
            .collect();
        for id in &old {
            self.remove(id);
        }
    }

    pub fn flows(&self, now: u64, enough: usize) -> Vec<Flow> {
        let probes = self.held.values().filter_map(|s| match &s.body {
            Body::Probe(p) => Some(p),
            _ => None,
        });
        flows(probes, now, enough)
    }

    /// What anyone may fetch. Speed samples are not among it: one alone says where one phone was, which the traffic
    /// view does not show until enough have driven there.
    pub fn messages(&self) -> Vec<Message> {
        self.held.values().filter(|s| !matches!(s.body, Body::Probe(_))).map(|s| s.message.clone()).collect()
    }

    fn reports_and_votes(&self) -> (Reports, Votes) {
        let mut reports = Vec::new();
        let mut votes = Vec::new();
        for (id, stored) in &self.held {
            match &stored.body {
                Body::Report(r) => reports.push((id.clone(), r.clone())),
                // A phone has a new pseudonym each day, so only a vote cast with the credential of the report's own
                // day counts: with yesterday's it could otherwise confirm its own report.
                Body::Vote(v) => {
                    if self.held.get(&v.report).is_none_or(|r| r.message.day == stored.message.day) {
                        votes.push((stored.message.pseudonym.clone(), v.clone()));
                    }
                }
                Body::Probe(_) => {}
            }
        }
        (reports, votes)
    }

    /// The stamped reports. A stamp spent twice counts once, on the earlier report.
    fn stamped(&self, genuine: &dyn Fn(&Message) -> bool) -> HashSet<String> {
        let mut spent: HashMap<&str, (u32, &str)> = HashMap::new();
        for (id, stored) in &self.held {
            if let (Body::Report(_), Some(stamp)) = (&stored.body, &stored.message.stamp)
                && genuine(&stored.message)
            {
                let first = spent.entry(&stamp.key).or_insert((stored.message.day, id));
                *first = (*first).min((stored.message.day, id));
            }
        }
        spent.into_values().map(|(_, id)| id.to_string()).collect()
    }

    /// `genuine` says whether a message's trust stamp holds.
    pub fn markers(&self, now: u64, genuine: &dyn Fn(&Message) -> bool) -> Vec<Marker> {
        let (reports, votes) = self.reports_and_votes();
        markers_trusting(&reports, &votes, &self.stamped(genuine), now)
    }

    /// How many confirmed what a report is about, and whether that is still shown.
    pub fn thanks(&self, id: &str, now: u64, genuine: &dyn Fn(&Message) -> bool) -> Option<Thanks> {
        let (reports, votes) = self.reports_and_votes();
        let (marker, likes) = thanks(&reports, &votes, id)?;
        let live = self.markers(now, genuine).iter().any(|m| m.id == marker);
        Some(Thanks { likes, live })
    }

    /// What became of a report: confirmed by another phone, and not outweighed by early denials.
    pub fn verdict(&self, id: &str, genuine: &dyn Fn(&Message) -> bool) -> Option<Verdict> {
        let stored = self.held.get(id)?;
        let Body::Report(report) = &stored.body else { return None };
        let (_, votes) = self.reports_and_votes();
        let count = |yes: bool| {
            votes
                .iter()
                .filter(|(_, v)| v.report == id && !v.passed && v.yes == yes && (yes || v.time <= report.time + DENIED_WITHIN))
                .map(|(phone, _)| phone)
                .collect::<HashSet<_>>()
                .len()
        };
        let (yes, no) = (count(true), count(false));
        Some(Verdict {
            key: stored.message.key.clone(),
            backed: report.kind.group() != Group::Review && yes >= 1 && yes >= no,
            stamped: self.stamped(genuine).contains(id),
        })
    }

    /// Map errors, which are looked at by a person and never shown on the map.
    pub fn review(&self) -> Vec<Report> {
        if let Some(file) = &self.errors {
            let kept = std::fs::read_to_string(file).unwrap_or_default();
            return kept.lines().filter_map(|line| serde_json::from_str(line).ok()).collect();
        }
        self.held
            .values()
            .filter_map(|s| match &s.body {
                Body::Report(r) if r.kind.group() == Group::Review => Some(r.clone()),
                _ => None,
            })
            .collect()
    }

    /// Live reports in one cell, so that one spot cannot be flooded without limit.
    pub fn reports_in(&self, cell: &str, now: u64) -> usize {
        self.held
            .values()
            .filter(|s| match &s.body {
                Body::Report(r) => {
                    // Map errors are never shown, and must not use up the room of what is.
                    r.kind.group() != Group::Review
                        && r.time + r.kind.lifetime() > now
                        && unomaps_core::geo::cell_of(r.lat, r.lon) == cell
                }
                Body::Vote(_) | Body::Probe(_) => false,
            })
            .count()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use unomaps_core::message::{Kind, Vote};

    fn message(day: u32, key: &str, pseudonym: &str) -> Message {
        Message {
            body: String::new(),
            day,
            key: key.into(),
            token: String::new(),
            randomizer: String::new(),
            signature: key.into(),
            pseudonym: pseudonym.into(),
            proof: String::new(),
            stamp: None,
        }
    }

    #[test]
    fn map_errors_are_erased_after_their_time() {
        let file = std::env::temp_dir().join(format!("unomaps-errors-{}.jsonl", std::process::id()));
        let at = |time| {
            let report = Report {
                kind: Kind::MissingRoad,
                lat: 52.0,
                lon: 21.0,
                bearing: None,
                road: None,
                motorway: false,
                accuracy: 5.0,
                time,
                brand: None, limit: None,
            };
            serde_json::to_string(&report).unwrap() + "\n"
        };
        std::fs::write(&file, at(1_000) + &at(2_000)).unwrap();
        let mut store = Store { errors: Some(file.clone()), ..Store::default() };
        store.forget_errors(1_000 + ERRORS_KEPT);
        assert_eq!(std::fs::read_to_string(&file).unwrap(), at(2_000));
        std::fs::remove_file(file).unwrap();
    }

    #[test]
    fn yesterdays_credential_does_not_confirm_todays_report() {
        let report = Body::Report(Report {
            kind: Kind::Police,
            lat: 52.0,
            lon: 21.0,
            bearing: None,
            road: None,
            motorway: false,
            accuracy: 5.0,
            time: 1_000,
            brand: None, limit: None,
        });
        let mut store = Store::default();
        let first = Message { body: "report".into(), ..message(10, "k1", "today") };
        let id = first.id();
        store.insert(first, report);
        let yes = Body::Vote(Vote { report: id, yes: true, time: 1_001, passed: false });
        store.insert(message(9, "k2", "the-same-phone-yesterday"), yes.clone());
        assert!(!store.markers(1_100, &|_| false)[0].confirmed);
        store.insert(message(10, "k3", "another-phone"), yes);
        assert!(store.markers(1_100, &|_| false)[0].confirmed);
    }
}

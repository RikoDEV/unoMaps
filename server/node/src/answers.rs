//! What the services behind the node have answered, so that a crowd of phones is not a crowd of questions to them: an
//! answer is given again while it is fresh, the same question asked by many at once goes out once, and no service is
//! asked more often than its ceiling. A service that fails or is at its ceiling has its last answer given instead.
//!
//! Held in memory only, under a digest of the question, which says nothing of who asked.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use axum::http::StatusCode;
use sha2::{Digest, Sha256};

/// Bytes of answers held in all, and the largest one worth holding.
const MOST: usize = 128 * 1024 * 1024;
const LARGEST_HELD: usize = 4 * 1024 * 1024;
/// How long a failure is remembered, so that a service in trouble is not asked again by every phone waiting.
const FAILED: Duration = Duration::from_secs(10);
const MINUTE: Duration = Duration::from_secs(60);
const HOUR: Duration = Duration::from_secs(3600);
const DAY: Duration = Duration::from_secs(24 * 3600);

/// One of the services behind the node, and how its answers are kept.
#[derive(Clone, Copy)]
pub struct Service {
    /// What an operator calls it in `--limit name=questions`.
    pub name: &'static str,
    /// How long an answer is given again without asking.
    fresh: Duration,
    /// How long after that it still stands in for one that cannot be had.
    stale: Duration,
    /// Questions a minute, from all phones together; 0 for no ceiling, as for the operator's own server.
    per_minute: u32,
}

const fn service(name: &'static str, fresh: Duration, stale: Duration, per_minute: u32) -> Service {
    Service { name, fresh, stale, per_minute }
}

/// The operator's own router: held only briefly, as traffic moves.
pub const ROUTES: Service = service("valhalla", Duration::from_secs(30), Duration::ZERO, 0);
pub const SEARCH: Service = service("photon", DAY, Duration::from_secs(7 * 24 * 3600), 600);
pub const NEARBY: Service = service("overpass", HOUR, DAY, 60);
pub const REVIEWS: Service = service("reviews", Duration::from_secs(5 * 60), DAY, 120);
pub const WIKIPEDIA: Service = service("wikipedia", Duration::from_secs(7 * 24 * 3600), Duration::from_secs(30 * 24 * 3600), 600);
pub const CHARGING: Service = service("charging", DAY, Duration::from_secs(7 * 24 * 3600), 60);

/// The names `--limit` takes.
pub const NAMES: [&str; 6] = ["valhalla", "photon", "overpass", "reviews", "wikipedia", "charging"];

pub type Key = [u8; 32];

/// What a question is kept under.
pub fn key(parts: &[&[u8]]) -> Key {
    let mut digest = Sha256::new();
    for part in parts {
        digest.update((part.len() as u64).to_le_bytes());
        digest.update(part);
    }
    digest.finalize().into()
}

struct Entry {
    service: &'static str,
    made: Instant,
    fresh_until: Instant,
    stale_until: Instant,
    answer: Result<Arc<Vec<u8>>, StatusCode>,
}

impl Entry {
    fn size(&self) -> usize {
        self.answer.as_ref().map_or(0, |body| body.len())
    }
}

#[derive(Default)]
struct Held {
    entries: HashMap<Key, Entry>,
    bytes: usize,
}

impl Held {
    fn put(&mut self, key: Key, entry: Entry) {
        self.bytes += entry.size();
        if let Some(old) = self.entries.insert(key, entry) {
            self.bytes -= old.size();
        }
        if self.bytes <= MOST {
            return;
        }
        let now = Instant::now();
        self.entries.retain(|_, e| e.stale_until > now);
        self.bytes = self.entries.values().map(Entry::size).sum();
        // Still too much: the oldest go, down to three quarters, so that this is not done for every answer.
        let mut oldest: Vec<_> = self.entries.iter().map(|(k, e)| (e.made, *k)).collect();
        oldest.sort_unstable_by_key(|(made, _)| *made);
        for (_, key) in oldest {
            if self.bytes <= MOST / 4 * 3 {
                break;
            }
            if let Some(gone) = self.entries.remove(&key) {
                self.bytes -= gone.size();
            }
        }
    }
}

pub struct Answers {
    held: Mutex<Held>,
    /// The questions on their way out, each with those waiting behind it.
    asking: Mutex<HashMap<Key, Arc<tokio::sync::Mutex<()>>>>,
    /// What is left of each service's ceiling, and when that was worked out.
    budgets: Mutex<HashMap<&'static str, (f64, Instant)>>,
    /// The operator's own ceilings, in place of the usual.
    limits: HashMap<String, u32>,
}

impl Answers {
    pub fn new(limits: HashMap<String, u32>) -> Self {
        Self { held: Mutex::default(), asking: Mutex::default(), budgets: Mutex::default(), limits }
    }

    /// The answer to the question under `key`, from what is held, else from `ask`.
    pub async fn get(
        &self, service: Service, key: Key, ask: impl Future<Output = Result<Vec<u8>, StatusCode>>,
    ) -> Result<Arc<Vec<u8>>, StatusCode> {
        if let Some(answer) = self.fresh(&key) {
            return answer;
        }
        let turn = {
            let mut asking = self.asking.lock().expect("asking");
            asking.retain(|_, waiting| Arc::strong_count(waiting) > 1);
            asking.entry(key).or_default().clone()
        };
        let _turn = turn.lock().await;
        // Whoever was in front may have brought it.
        if let Some(answer) = self.fresh(&key) {
            return answer;
        }
        let answer = if self.spend(service) { ask.await } else { Err(StatusCode::TOO_MANY_REQUESTS) };
        let now = Instant::now();
        let mut held = self.held.lock().expect("answers");
        match answer {
            Ok(body) => {
                let body = Arc::new(body);
                if body.len() <= LARGEST_HELD {
                    let (fresh_until, stale_until) = (now + service.fresh, now + service.fresh + service.stale);
                    let entry = Entry { service: service.name, made: now, fresh_until, stale_until, answer: Ok(body.clone()) };
                    held.put(key, entry);
                }
                Ok(body)
            }
            Err(status) => {
                // "That cannot be answered" is about the question, not the service, and is not remembered.
                if status == StatusCode::BAD_REQUEST {
                    return Err(status);
                }
                if let Some(old) = held.entries.get_mut(&key).filter(|e| e.stale_until > now && e.answer.is_ok()) {
                    old.fresh_until = now + FAILED;
                    return old.answer.clone();
                }
                let until = now + FAILED;
                let entry = Entry { service: service.name, made: now, fresh_until: until, stale_until: until, answer: Err(status) };
                held.put(key, entry);
                Err(status)
            }
        }
    }

    /// Drops what is held of a service, after something was changed there.
    pub fn forget(&self, service: Service) {
        let mut held = self.held.lock().expect("answers");
        held.entries.retain(|_, e| e.service != service.name);
        held.bytes = held.entries.values().map(Entry::size).sum();
    }

    fn fresh(&self, key: &Key) -> Option<Result<Arc<Vec<u8>>, StatusCode>> {
        let held = self.held.lock().expect("answers");
        held.entries.get(key).filter(|e| e.fresh_until > Instant::now()).map(|e| e.answer.clone())
    }

    /// Takes one question from the service's ceiling, which fills again as the minute passes.
    fn spend(&self, service: Service) -> bool {
        let most = self.limits.get(service.name).copied().unwrap_or(service.per_minute);
        if most == 0 {
            return true;
        }
        let mut budgets = self.budgets.lock().expect("budgets");
        let now = Instant::now();
        let (left, at) = budgets.entry(service.name).or_insert((f64::from(most), now));
        *left = (*left + now.duration_since(*at).as_secs_f64() / MINUTE.as_secs_f64() * f64::from(most)).min(f64::from(most));
        *at = now;
        if *left < 1.0 {
            return false;
        }
        *left -= 1.0;
        true
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicUsize, Ordering};

    use super::*;

    #[tokio::test]
    async fn many_at_once_are_one_question_and_a_ceiling_holds() {
        let answers = Arc::new(Answers::new(HashMap::from([("photon".to_string(), 2)])));
        let asked = Arc::new(AtomicUsize::new(0));
        let ask = |question: &'static str| {
            let (answers, asked) = (answers.clone(), asked.clone());
            async move {
                answers
                    .get(SEARCH, key(&[question.as_bytes()]), async {
                        asked.fetch_add(1, Ordering::SeqCst);
                        tokio::time::sleep(Duration::from_millis(50)).await;
                        Ok(question.as_bytes().to_vec())
                    })
                    .await
            }
        };
        let crowd: Vec<_> = (0..100).map(|_| tokio::spawn(ask("a"))).collect();
        for one in crowd {
            assert_eq!(one.await.unwrap().unwrap().as_slice(), b"a");
        }
        assert_eq!(asked.load(Ordering::SeqCst), 1);
        assert!(ask("b").await.is_ok());
        assert_eq!(ask("c").await, Err(StatusCode::TOO_MANY_REQUESTS));
        // What is held is still given, ceiling or not.
        assert!(ask("a").await.is_ok());
        assert_eq!(asked.load(Ordering::SeqCst), 2);
    }

    #[tokio::test]
    async fn a_failure_is_not_asked_again_at_once_and_forgetting_asks_anew() {
        let answers = Answers::new(HashMap::new());
        let question = key(&[b"q"]);
        let failed = answers.get(REVIEWS, question, async { Err(StatusCode::BAD_GATEWAY) }).await;
        assert_eq!(failed, Err(StatusCode::BAD_GATEWAY));
        let again = answers.get(REVIEWS, question, async { Ok(b"late".to_vec()) }).await;
        assert_eq!(again, Err(StatusCode::BAD_GATEWAY));
        answers.forget(REVIEWS);
        let anew = answers.get(REVIEWS, question, async { Ok(b"new".to_vec()) }).await;
        assert_eq!(anew.unwrap().as_slice(), b"new");
    }
}

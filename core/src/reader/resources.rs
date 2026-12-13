use reqwest::blocking::Client;
use std::collections::VecDeque;
use std::sync::{Condvar, Mutex};

// HTTP transports contain no authenticated cookie jar; each ReaderClient keeps its own snapshot.
type Transport = (String, Option<String>, Client);
static TRANSPORTS: Mutex<VecDeque<Transport>> = Mutex::new(VecDeque::new());

pub(super) fn authenticated_transport(
    origin: &str, proxy: Option<&str>,
    build: impl FnOnce() -> Result<Client, reqwest::Error>,
) -> Result<Client, super::ReaderError> {
    let mut transports = TRANSPORTS.lock().map_err(|_| super::ReaderError::Response)?;
    if let Some(index) = transports.iter().position(|(host, saved_proxy, _)| host == origin && saved_proxy.as_deref() == proxy) {
        let item = transports.remove(index).unwrap();
        let client = item.2.clone();
        transports.push_back(item);
        return Ok(client);
    }
    let client = build()?;
    if transports.len() >= 4 { transports.pop_front(); }
    transports.push_back((origin.to_owned(), proxy.map(str::to_owned), client.clone()));
    Ok(client)
}

const BUDGET: u64 = 96 * 1024 * 1024;
static PIXELS: (Mutex<u64>, Condvar) = (Mutex::new(0), Condvar::new());

pub(super) struct ImageBudget(u64);

impl ImageBudget {
    pub fn acquire(estimated: u64) -> Self {
        // An image larger than the budget runs alone. Existing maximum dimensions still apply.
        let charge = estimated.min(BUDGET);
        let mut used = PIXELS.0.lock().unwrap_or_else(|e| e.into_inner());
        while *used + charge > BUDGET {
            used = PIXELS.1.wait(used).unwrap_or_else(|e| e.into_inner());
        }
        *used += charge;
        Self(charge)
    }
}

impl Drop for ImageBudget {
    fn drop(&mut self) {
        let mut used = PIXELS.0.lock().unwrap_or_else(|e| e.into_inner());
        *used -= self.0;
        PIXELS.1.notify_all();
    }
}

type FileLocks = std::collections::HashMap<std::path::PathBuf, std::sync::Weak<Mutex<()>>>;
static FILES: std::sync::LazyLock<Mutex<FileLocks>> = std::sync::LazyLock::new(|| Mutex::new(FileLocks::new()));

pub(super) fn cache_file(path: &std::path::Path) -> std::sync::Arc<Mutex<()>> {
    let mut files = FILES.lock().unwrap_or_else(|e| e.into_inner());
    files.retain(|_, lock| lock.strong_count() > 0);
    if let Some(lock) = files.get(path).and_then(std::sync::Weak::upgrade) {
        return lock;
    }
    let lock = std::sync::Arc::new(Mutex::new(()));
    files.insert(path.to_owned(), std::sync::Arc::downgrade(&lock));
    lock
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn oversized_decode_runs_exclusively_and_releases_budget() {
        let first = ImageBudget::acquire(BUDGET * 2);
        let (started, wait) = std::sync::mpsc::channel();
        let (done, finish) = std::sync::mpsc::channel();
        let thread = std::thread::spawn(move || {
            started.send(()).unwrap();
            let _second = ImageBudget::acquire(1);
            done.send(()).unwrap();
        });
        wait.recv_timeout(std::time::Duration::from_secs(1)).unwrap();
        assert!(finish.try_recv().is_err());
        drop(first);
        finish.recv_timeout(std::time::Duration::from_secs(1)).unwrap();
        thread.join().unwrap();
    }
}

use super::*;
use std::{
    fs,
    io::Write,
    path::PathBuf,
    sync::atomic::{AtomicBool, Ordering},
    time::Instant,
};


pub(super) static RUNTIME: LazyLock<tokio::runtime::Runtime> = LazyLock::new(|| {
    tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
        .unwrap()
});

const TICK: Duration = Duration::from_millis(100);
const LIMIT: u64 = 64 << 20;
// Limit speculative work without cancelling a transfer already owned by the reader.
struct Admission {
    waiting: Vec<Arc<QueueEntry>>,
    active: usize,
    background: usize,
    requested: usize,
    ceiling: usize,
    timeouts: u8,
    good: u8,
    exhausted: bool,
    recover_at: Instant,
}

impl Admission {
    fn new() -> Self {
        Self { waiting:Vec::new(), active:0, background:0, requested:0, ceiling:4, timeouts:0,
            good:0, exhausted:false, recover_at:Instant::now() }
    }

    fn limit(&self) -> usize {
        if self.requested==0 { self.ceiling } else { self.ceiling.min(self.requested) }
    }

    fn allow(&self, visible: bool) -> bool {
        let limit=self.limit();
        self.active < limit && (visible || self.background < limit.saturating_sub(1).max(1) || !foreground_busy())
    }

    fn observe(&mut self, error:Option<&str>, now:Instant) {
        match error {
            Some("limit" | "rate_limited") => {
                self.exhausted |= error==Some("limit");
                self.ceiling=1;
                self.good=0;
                self.recover_at=now+Duration::from_secs(30);
            }
            Some("timeout" | "page_deadline" | "stalled" | "slow") => {
                self.good=0;
                self.timeouts=self.timeouts.saturating_add(1);
                self.ceiling=self.ceiling.min(if self.timeouts>=2 {2} else {3});
                self.recover_at=self.recover_at.max(now+Duration::from_secs(15));
            }
            None => {
                self.timeouts=0;
                self.exhausted=false;
                self.good=self.good.saturating_add(1);
                if self.good>=3 && now>=self.recover_at && self.ceiling<8 {
                    self.ceiling+=1;
                    self.good=0;
                    self.recover_at=now+Duration::from_secs(3);
                }
            }
            _=>{}
        }
    }

    fn completed(&mut self, data:&V, now:Instant) {
        let stats=&data["timing"];
        if let Some(reason)=stats["reason"].as_str().filter(|s|!s.is_empty()) {
            self.observe(Some(reason),now);
            return;
        }
        let ms=stats["times"]["transfer"].as_u64().unwrap_or(0);
        let bytes=stats["bytes"].as_u64().unwrap_or(0);
        let headers=stats["times"]["headers"].as_u64().unwrap_or(0);
        if headers>2500 || (ms>=1500 && bytes*1000 < ms*256*1024) {
            self.observe(Some("slow"),now);
        } else if headers<=1000 && (ms<300 || bytes*1000 >= ms*1024*1024) {
            self.observe(None,now);
        } else {
            self.timeouts=0;
            self.good=0;
            self.ceiling=self.ceiling.min(4);
        }
    }
}

static ADMISSION: LazyLock<Mutex<Admission>> = LazyLock::new(|| Mutex::new(Admission::new()));
pub(super) fn set_concurrency(requested:usize) {
    let mut state=ADMISSION.lock().unwrap();
    state.requested=match requested {2|3|4|6|8=>requested,_=>0};
}

pub(super) fn concurrency() -> usize { ADMISSION.lock().unwrap().limit() }

struct QueueEntry {
    book: u64,
    index: usize,
    viewer: u64,
}

impl QueueEntry {
    fn rank(&self, focus: &ReaderFocus) -> (u8, usize) {
        if focus.id < self.viewer {
            return (0, 0);
        }
        if let Some((book, anchor)) = focus.page {
            if book == self.book {
                if (focus.visible.0..=focus.visible.1).contains(&self.index) {
                    return (0, self.index.abs_diff(anchor));
                }
                if let Some(distance) = focus.targets.iter().position(|&i| i == self.index) {
                    return (1, distance);
                }
            }
        }
        (2, 0)
    }
}

// The watch deadline can drop acquire() between polls. Remove the ticket on
// every exit so cancelled work cannot hold up a later request.
struct Waiting(Arc<QueueEntry>);

impl Drop for Waiting {
    fn drop(&mut self) {
        ADMISSION.lock().unwrap().waiting.retain(|entry| !Arc::ptr_eq(entry, &self.0));
    }
}

struct Permit { background: bool }
impl Drop for Permit {
    fn drop(&mut self) {
        let mut state = ADMISSION.lock().unwrap();
        state.active -= 1;
        if self.background { state.background -= 1; }
    }
}

static TASKS: LazyLock<Mutex<HashMap<PathBuf, Arc<Task>>>> = LazyLock::new(Default::default);

struct Stats {
    stage: &'static str,
    since: Instant,
    elapsed: V,
    bytes: u64,
    total: Option<u64>,
    last_byte: Instant,
    window: Instant,
    window_bytes: u64,
    retry: bool,
    reason: &'static str,
}

impl Stats {
    fn new() -> Self {
        let now = Instant::now();
        Self {
            stage: "queue",
            since: now,
            elapsed: json!({}),
            bytes: 0,
            total: None,
            last_byte: now,
            window: now,
            window_bytes: 0,
            retry: false,
            reason: "",
        }
    }

    fn enter(&mut self, next: &'static str) {
        let ms = self.since.elapsed().as_millis() as u64;
        self.elapsed[self.stage] = json!(self.elapsed[self.stage].as_u64().unwrap_or(0) + ms);
        self.stage = next;
        self.since = Instant::now();
    }

    fn health(&mut self, now: Instant, remaining: Duration) -> R<()> {
        if self.stage == "headers" && now.duration_since(self.since) >= Duration::from_secs(6) {
            return Err("stalled");
        }
        if self.stage != "transfer" {
            return Ok(());
        }
        if now.duration_since(self.last_byte) >= Duration::from_secs(6) {
            return Err("stalled");
        }
        let window = now.duration_since(self.window);
        if !self.retry && window >= Duration::from_secs(4) {
            let rate = (self.bytes - self.window_bytes) as f64 / window.as_secs_f64();
            self.window = now;
            self.window_bytes = self.bytes;
            let slow = match self.total {
                Some(len) => {
                    rate < 256.0 * 1024.0
                        && (len.saturating_sub(self.bytes) as f64) > rate * remaining.as_secs_f64()
                }
                None => rate < 64.0 * 1024.0,
            };
            if slow && remaining >= Duration::from_secs(2) {
                return Err("slow");
            }
        }
        Ok(())
    }

    fn snapshot(&self) -> V {
        json!({"stage":self.stage,"bytes":self.bytes,"total":self.total,"retry":self.retry,
            "reason":self.reason,"times":self.elapsed})
    }
}

pub(super) struct Task {
    book: u64,
    index: usize,
    viewer: u64,
    independent: AtomicBool,
    restart: AtomicBool,
    result: OnceLock<R<V>>,
    stats: Mutex<Stats>,
}

impl Task {
    fn new(book: u64, index: usize, viewer: u64) -> Self {
        Self {
            book,
            index,
            viewer,
            independent: AtomicBool::new(viewer == 0),
            restart: AtomicBool::new(false),
            result: OnceLock::new(),
            stats: Mutex::new(Stats::new()),
        }
    }

    pub(super) fn stage(&self, stage: &'static str) {
        self.stats.lock().unwrap().enter(stage);
    }

    fn priority(&self) -> R<bool> {
        let position = POSITION.lock().unwrap();
        if self.viewer != 0 && position.id < self.viewer {
            return Ok(true);
        }
        if position.wants(self.book, self.index) {
            return Ok((position.visible.0..=position.visible.1).contains(&self.index));
        }
        if self.independent.load(Ordering::Acquire) {
            Ok(false)
        } else {
            let stats = self.stats.lock().unwrap();
            if stats.stage=="transfer" && stats.total.is_some_and(|size| size > 0 && stats.bytes*10 >= size*9) {
                Ok(false)
            } else {
                Err("cancelled")
            }
        }
    }

    async fn acquire(&self) -> R<Permit> {
        let ticket = Waiting(Arc::new(QueueEntry {
            book: self.book,
            index: self.index,
            viewer: self.viewer,
        }));
        ADMISSION.lock().unwrap().waiting.push(ticket.0.clone());
        loop {
            {
                // Match focus updates' lock order. Rank against the current window on
                // every poll; a prefetch entering the viewport moves to the front.
                let focus = POSITION.lock().unwrap();
                let mut state = ADMISSION.lock().unwrap();
                let rank = ticket.0.rank(&focus);
                if rank.0 == 2 && !self.independent.load(Ordering::Acquire) {
                    return Err("cancelled");
                }
                let visible = rank.0 == 0;
                if !visible && state.exhausted {
                    return Err("limit");
                }
                if state.allow(visible) && (visible || !foreground_busy() || state.limit() > 1) {
                    // min_by_key preserves FIFO for equal priorities.
                    let first = state.waiting.iter().min_by_key(|entry| entry.rank(&focus));
                    if first.is_some_and(|entry| Arc::ptr_eq(entry, &ticket.0)) {
                        state.active += 1;
                        if !visible {
                            state.background += 1;
                        }
                        return Ok(Permit { background: !visible });
                    }
                }
            }
            tokio::time::sleep(Duration::from_millis(25)).await;
        }
    }

    async fn watch<T>(
        &self,
        deadline: Instant,
        future: impl std::future::Future<Output = R<T>>,
    ) -> R<T> {
        let mut pending = std::pin::pin!(future);
        loop {
            self.priority()?;
            let now = Instant::now();
            let remaining = deadline
                .checked_duration_since(now)
                .ok_or("page_deadline")?;
            if self.restart.swap(false, Ordering::AcqRel) {
                return Err("manual");
            }
            self.stats.lock().unwrap().health(now, remaining)?;
            if let Ok(outcome) = tokio::time::timeout(TICK.min(remaining), pending.as_mut()).await {
                return outcome;
            }
        }
    }

    pub(super) async fn run(
        &self,
        budget: Duration,
        original: bool,
        page: &PageRequest<'_>,
        http: &reqwest::Client,
    ) -> R<V> {
        let deadline = Instant::now() + budget;
        let _permits = self.watch(deadline, self.acquire()).await?;
        self.stage("locate");
        let url = self.watch(deadline, page.locate(http)).await?;
        let mut reload = RETRY_KEYS.lock().unwrap().remove(&(self.book, self.index));
        let result = self
            .attempts(deadline, original, async |fresh| {
                let src = resolve(
                    http,
                    page.base,
                    page.cookie,
                    self.book,
                    page.gid,
                    self.index,
                    url.as_str(),
                    original,
                    fresh || reload.is_some(),
                    &mut reload,
                )
                .await?;
                self.priority()?;
                self.stage("headers");
                let response = download(http, page.base, page.cookie, url.as_str(), &src).await?;
                self.store(page.input, page.path, response, deadline).await
            })
            .await;
        if !matches!(
            result,
            Ok(_) | Err("cancelled" | "limit" | "denied" | "login")
        ) {
            if let Some(key) = reload {
                let mut keys = RETRY_KEYS.lock().unwrap();
                if keys.len() >= 64 {
                    keys.clear();
                }
                keys.insert((self.book, self.index), key);
            }
        }
        result
    }

    async fn attempts(
        &self,
        deadline: Instant,
        original: bool,
        mut fetch: impl AsyncFnMut(bool) -> R<V>,
    ) -> R<V> {
        self.stage("resolve");
        for attempt in 0..2 {
            let result = self.watch(deadline, fetch(attempt > 0)).await;
            match result {
                Ok(mut data) => {
                    let mut stats = self.stats.lock().unwrap();
                    stats.enter("done");
                    data["timing"] = stats.snapshot();
                    return Ok(data);
                }
                Err("cancelled") => return Err("cancelled"),
                Err(e) => {
                    let recoverable = matches!(
                        e,
                        "expired"
                            | "network"
                            | "timeout"
                            | "tcp"
                            | "dns"
                            | "proxy_connect"
                            | "transfer"
                            | "http"
                            | "image_server"
                            | "slow"
                            | "stalled"
                            | "manual"
                    );
                    if !recoverable {
                        return Err(e);
                    }
                    if attempt == 1
                        || original
                        || deadline.saturating_duration_since(Instant::now())
                            < Duration::from_secs(2)
                    {
                        return Err(if e == "manual" { "page_deadline" } else { e });
                    }
                    let mut stats = self.stats.lock().unwrap();
                    stats.enter("resolve");
                    self.restart.store(false, Ordering::Release);
                    stats.retry = true;
                    stats.reason = e;
                    stats.bytes = 0;
                    stats.total = None;
                }
            }
        }
        Err("expired")
    }

    async fn store(
        &self,
        v: &V,
        path: &Path,
        mut response: reqwest::Response,
        deadline: Instant,
    ) -> R<V> {
        let total = response.content_length();
        if total.is_some_and(|len| len > LIMIT) {
            return Err("parse");
        }
        let root = image_cache::root(v)?;
        fs::create_dir_all(path.parent().ok_or("storage")?).map_err(|_| "storage")?;
        let temp = PartialFile(path.with_added_extension("part"));
        let mut file = fs::File::create(&temp.0).map_err(|_| "storage")?;
        let start = Instant::now();
        {
            let mut stats = self.stats.lock().unwrap();
            stats.enter("transfer");
            stats.total = total;
            stats.last_byte = start;
            stats.window = start;
            stats.window_bytes = 0;
        }
        let mut received = 0u64;
        while let Some(chunk) = response.chunk().await.map_err(|_| "transfer")? {
            if chunk.is_empty() {
                continue;
            }
            self.priority()?;
            if Instant::now() >= deadline {
                return Err("page_deadline");
            }
            received += chunk.len() as u64;
            if received > LIMIT {
                return Err("parse");
            }
            file.write_all(&chunk).map_err(|_| "storage")?;
            let mut stats = self.stats.lock().unwrap();
            stats.bytes = received;
            stats.last_byte = Instant::now();
        }
        drop(file);
        if received < 32 || total.is_some_and(|len| len != received) {
            return Err("transfer");
        }
        self.priority()?;
        if Instant::now() >= deadline {
            return Err("page_deadline");
        }
        image_cache::publish(&root, path, &temp.0, received, start.elapsed().as_millis())
    }
}

struct PartialFile(PathBuf);
impl Drop for PartialFile {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}

pub(super) fn status(path: &Path, restart: bool) -> R<V> {
    let task = TASKS.lock().unwrap().get(path).cloned();
    let Some(task) = task else {
        return Ok(json!({"stage":"pending"}));
    };
    let stats = task.stats.lock().unwrap();
    if restart && !stats.retry && matches!(stats.stage, "transfer" | "headers" | "resolve") {
        task.restart.store(true, Ordering::Release);
    }
    Ok(stats.snapshot())
}

pub(super) fn load(page: &PageRequest<'_>, viewer: u64, original: bool) -> R<V> {
    let task = TASKS
        .lock()
        .unwrap()
        .entry(page.path.to_owned())
        .or_insert_with(|| Arc::new(Task::new(page.book, page.target, viewer)))
        .clone();
    if viewer == 0 {
        task.independent.store(true, Ordering::Release);
    }
    let out = task
        .result
        .get_or_init(|| {
            if page.input["retry"] != "yes" && page.path.is_file() {
                if let Ok(hit) = cached_page(page.path) {
                    return Ok(hit);
                }
            }
            let (http, timeout) = network::page_http();
            let result = RUNTIME.block_on(task.run(timeout, original, page, &http));
            let mut state = ADMISSION.lock().unwrap();
            match &result {
                Ok(data) => state.completed(data,Instant::now()),
                Err(error) => state.observe(Some(error),Instant::now()),
            }
            result
        })
        .clone();
    let mut tasks = TASKS.lock().unwrap();
    if tasks.get(page.path).is_some_and(|t| Arc::ptr_eq(&task, t)) {
        tasks.remove(page.path);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{io::BufRead, net::TcpListener, thread};

    #[test]
    fn capacity_recovers_gradually_after_timeouts_and_limits() {
        let mut state = Admission::new();
        let now = Instant::now();
        state.background = 3;
        state.active = 3;
        assert!(state.allow(true));
        assert_eq!(state.limit(),4);
        state.observe(Some("timeout"), now);
        state.observe(Some("stalled"), now);
        assert_eq!(state.ceiling, 2);
        state.observe(Some("limit"), now);
        state.observe(None, now + Duration::from_secs(29));
        assert_eq!(state.ceiling, 1);
        state.observe(None, now + Duration::from_secs(30));
        state.observe(None, now + Duration::from_secs(31));
        assert_eq!(state.ceiling, 2);
        state.observe(None, now + Duration::from_secs(32));
        assert_eq!(state.ceiling, 2);
    }

    // A real socket with deterministic response timing, without touching a gallery.
    fn fixture(gap: Duration) -> (String, thread::JoinHandle<()>) {
        let socket = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/image", socket.local_addr().unwrap());
        let server = thread::spawn(move || {
            let (mut stream, _) = socket.accept().unwrap();
            stream
                .set_read_timeout(Some(Duration::from_secs(2)))
                .unwrap();
            let mut reader = std::io::BufReader::new(&stream);
            let mut line = String::new();
            while reader.read_line(&mut line).unwrap() > 0 {
                if line == "\r\n" {
                    break;
                }
                line.clear();
            }
            let mut png = std::io::Cursor::new(Vec::new());
            image::RgbImage::new(64, 64)
                .write_to(&mut png, image::ImageFormat::Png)
                .unwrap();
            let data = png.into_inner();
            write!(stream,"HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",data.len()).unwrap();
            for block in data.chunks(8) {
                if stream.write_all(block).is_err() {
                    break;
                }
                thread::sleep(gap);
            }
        });
        (url, server)
    }

    fn receive(task: &Task, v: &V, path: &Path, gap: Duration, budget: Duration) -> R<V> {
        let (url, server) = fixture(gap);
        let http = reqwest::Client::builder().no_proxy().build().unwrap();
        let result = RUNTIME.block_on(async {
            let deadline = Instant::now() + budget;
            task.watch(deadline, async {
                let response = http.get(url).send().await.unwrap();
                task.store(v, path, response, deadline).await
            })
            .await
        });
        server.join().unwrap();
        result
    }

    #[test]
    fn slow_drip_cannot_extend_total_budget_or_destroy_old_page() {
        let temp = tempfile::tempdir().unwrap();
        let v = json!({"database":temp.path().join("db")});
        let path = temp.path().join("reading/book/0");
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, b"previous").unwrap();
        let task = Task::new(14, 0, 0);
        assert_eq!(
            receive(
                &task,
                &v,
                &path,
                Duration::from_millis(70),
                Duration::from_millis(300)
            ),
            Err("page_deadline")
        );
        assert!(!path.with_extension("part").exists());
        assert_eq!(fs::read(&path).unwrap(), b"previous");
        let task = Task::new(14, 0, 0);
        let page = receive(&task, &v, &path, Duration::ZERO, Duration::from_secs(2)).unwrap();
        assert_eq!(page["width"], 64);
        assert!(page["transferMs"].is_number());
        assert_eq!(
            task.stats.lock().unwrap().total,
            Some(fs::metadata(path).unwrap().len())
        );
    }

    #[test]
    fn abandoned_transfer_drops_response_and_temporary_file() {
        let temp = tempfile::tempdir().unwrap();
        let v = json!({"database":temp.path().join("db")});
        let path = temp.path().join("reading/book/1");
        let task = Arc::new(Task::new(84, 1, 0));
        let leaving = task.clone();
        let cancel = thread::spawn(move || {
            let deadline = Instant::now() + Duration::from_secs(2);
            while leaving.stats.lock().unwrap().bytes == 0 && Instant::now() < deadline {
                thread::sleep(Duration::from_millis(10));
            }
            leaving.independent.store(false, Ordering::Release);
        });
        let start = Instant::now();
        let result = receive(
            &task,
            &v,
            &path,
            Duration::from_millis(120),
            Duration::from_secs(3),
        );
        cancel.join().unwrap();
        assert_eq!(result, Err("cancelled"));
        assert!(start.elapsed() < Duration::from_secs(2));
        assert!(!path.exists() && !path.with_extension("part").exists());
    }

    #[test]
    fn progress_and_retry_guard() {
        let mut stats = Stats::new();
        stats.enter("transfer");
        let start = stats.window;
        stats.total = Some(15_000_000);
        stats.last_byte = start + Duration::from_secs(4);
        stats.bytes = 400_000;
        assert_eq!(
            stats.health(stats.last_byte, Duration::from_secs(14)),
            Err("slow")
        );
        stats.retry = true;
        stats.last_byte += Duration::from_secs(4);
        assert!(
            stats
                .health(stats.last_byte, Duration::from_secs(10))
                .is_ok()
        );
        assert_eq!(
            stats.health(
                stats.last_byte + Duration::from_secs(6),
                Duration::from_secs(4)
            ),
            Err("stalled")
        );
        stats.retry = false;
        stats.bytes = 14_999_999;
        stats.last_byte += Duration::from_secs(5);
        assert!(
            stats
                .health(stats.last_byte, Duration::from_secs(5))
                .is_ok()
        );
    }

    #[test]
    fn one_retry_shares_deadline_and_respects_access_errors() {
        RUNTIME.block_on(async {
            for (original, reason, expected) in [
                (false, "slow", 2),
                (false, "stalled", 2),
                (false, "manual", 2),
                (true, "slow", 1),
                (false, "limit", 1),
                (false, "denied", 1),
                (false, "storage", 1),
                (false, "login", 1),
            ] {
                let task = Task::new(28, 4, 0);
                let mut calls = 0;
                let result = task
                    .attempts(
                        Instant::now() + Duration::from_secs(3),
                        original,
                        async |fresh| {
                            calls += 1;
                            assert_eq!(fresh, calls == 2);
                            Err(reason)
                        },
                    )
                    .await;
                assert_eq!(calls, expected);
                assert_eq!(
                    result,
                    Err(if reason == "manual" {
                        "page_deadline"
                    } else {
                        reason
                    })
                );
            }
            let task = Task::new(28, 4, 0);
            let mut calls = 0;
            let result = task
                .attempts(Instant::now() + Duration::from_secs(1), false, async |_| {
                    calls += 1;
                    Err("transfer")
                })
                .await;
            assert_eq!(result, Err("transfer"));
            assert_eq!(calls, 1);
        });
    }

    #[test]
    fn retry_recovers_without_overlapping_file_writers() {
        RUNTIME.block_on(async {
            let task = Task::new(28, 4, 0);
            let result = task
                .attempts(
                    Instant::now() + Duration::from_secs(3),
                    false,
                    async |fresh| {
                        if !fresh {
                            return Err("stalled");
                        }
                        Ok(json!({"path":"ok"}))
                    },
                )
                .await
                .unwrap();
            assert_eq!(result["timing"]["retry"], true);
            assert_eq!(result["timing"]["reason"], "stalled");
        });
    }

    #[test]
    fn manual_restart_observed_while_waiting_for_data() {
        let job = Arc::new(Task::new(24, 2, 0));
        let path = PathBuf::from("manual-retry-fixture");
        TASKS.lock().unwrap().insert(path.clone(), job.clone());
        job.stage("headers");
        status(&path, true).unwrap();
        let deadline = Instant::now() + Duration::from_secs(1);
        let interrupted = RUNTIME.block_on(job.watch::<()>(deadline, std::future::pending()));
        assert_eq!(interrupted, Err("manual"));
        job.stats.lock().unwrap().retry = true;
        status(&path, true).unwrap();
        assert!(!job.restart.load(Ordering::Acquire));
        TASKS.lock().unwrap().remove(&path);
    }
}

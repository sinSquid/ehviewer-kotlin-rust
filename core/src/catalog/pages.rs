use super::*;
use std::{
    fs,
    hash::{DefaultHasher, Hash, Hasher},
    path::{Path, PathBuf},
};

static KEYS: LazyLock<Mutex<HashMap<u64, String>>> = LazyLock::new(Default::default);
static READING: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
pub(super) fn foreground_busy() -> bool {
    READING.load(std::sync::atomic::Ordering::Acquire) > 0
}
struct Foreground;
impl Drop for Foreground {
    fn drop(&mut self) {
        READING.fetch_sub(1, std::sync::atomic::Ordering::Release);
    }
}
#[derive(Default)]
struct ReaderFocus {
    id: u64,
    page: Option<(u64, usize)>,
}

impl ReaderFocus {
    fn start(&mut self, id: u64, book: u64, index: usize) -> bool {
        if id <= self.id {
            return false;
        }
        self.id = id;
        self.page = Some((book, index));
        true
    }

    fn stop(&mut self, id: u64) {
        if id >= self.id {
            self.id = id;
            self.page = None;
        }
    }
}

static POSITION: LazyLock<Mutex<ReaderFocus>> = LazyLock::new(Default::default);

fn page_html(text: &str, original: bool) -> R<(String, Option<String>)> {
    if text.contains("temporarily banned")
        || text.contains("exceeded your image limit")
        || text.contains("509.gif")
    {
        return Err("limit");
    }
    let doc = Html::parse_document(text);
    let img = if original {
        link(doc.root_element(), "a[href*='fullimg']").ok_or("original")?
    } else {
        doc.select(&sel("#img, #i3 img"))
            .next()
            .and_then(|e| e.attr("src"))
            .ok_or("parse")?
            .to_owned()
    };
    let key = text
        .split_once("showkey=\"")
        .and_then(|(_, tail)| tail.split_once('"'))
        .map(|(k, _)| k.to_string());
    Ok((img, key))
}

static RETRY_KEYS: LazyLock<Mutex<HashMap<(u64, usize), String>>> = LazyLock::new(Default::default);
fn reload_key(text: &str) -> Option<String> {
    let key = text.split_once("nl('")?.1.split_once("')")?.0;
    (!key.is_empty() && key.bytes().all(|b| b.is_ascii_alphanumeric())).then(|| key.to_string())
}
fn resolve(
    base: &str,
    cookie: &str,
    book: u64,
    gid: u64,
    index: usize,
    page: &str,
    original: bool,
    fresh: bool,
    reload: &mut Option<String>,
) -> R<String> {
    let key = KEYS.lock().unwrap().get(&book).cloned();
    if let Some(k) = key.filter(|_| !fresh) {
        let token = page.split('/').nth(4).ok_or("parse")?;
        let api = if base == EH {
            "https://api.e-hentai.org/api.php"
        } else {
            "https://exhentai.org/api.php"
        };
        let data = json!({"method":"showpage","gid":gid,"page":index+1,"imgkey":token,"showkey":k});
        match checked(
            client()
                .post(api)
                .header("Cookie", cookie)
                .header("Referer", page)
                .json(&data)
                .send(),
        ) {
            Ok(r) => {
                if let Ok(resp) = r.json::<V>() {
                    let fragment = format!("{}{}", string(&resp, "i3"), string(&resp, "i6"));
                    *reload = reload_key(&fragment);
                    match page_html(&fragment, original) {
                        Ok((url, _)) => return Ok(url),
                        Err("limit") => return Err("limit"),
                        _ => (),
                    }
                }
            }
            Err("limit") => return Err("limit"),
            _ => (),
        }
    }
    let mut request = client().get(page).header("Cookie", cookie);
    if fresh {
        if let Some(k) = reload.as_ref() {
            request = request.query(&[("nl", k)])
        }
    }
    let bytes = body(checked(request.send())?)?;
    *reload = reload_key(&String::from_utf8_lossy(&bytes));
    let (img, show) = page_html(&String::from_utf8_lossy(&bytes), original)?;
    if let Some(key) = show {
        let mut keys = KEYS.lock().unwrap();
        if keys.len() >= 32 {
            keys.clear()
        }
        keys.insert(book, key);
    }
    Ok(img)
}

fn download(base: &str, cookie: &str, page: &str, img: &str) -> R<Vec<u8>> {
    let mut u = Url::parse(base).unwrap().join(img).map_err(|_| "parse")?;
    for _ in 0..3 {
        if u.scheme() != "https"
            || !u.host_str().is_some_and(|h| {
                ["ehgt.org", "hath.network", "exhentai.org", "e-hentai.org"]
                    .iter()
                    .any(|d| h == *d || h.ends_with(&format!(".{d}")))
            })
        {
            return Err("invalid_link");
        }
        let mut req = client().get(u.clone()).header("Referer", page);
        if u.as_str().starts_with(base) {
            req = req.header("Cookie", cookie)
        }
        let r = req.send().map_err(|e| {
            if e.is_timeout() {
                "timeout"
            } else {
                "image_connect"
            }
        })?;
        if r.status().is_server_error() && r.status().as_u16() != 509 {
            return Err("image_server");
        }
        if r.status().is_redirection() {
            u = u
                .join(
                    r.headers()
                        .get("location")
                        .and_then(|h| h.to_str().ok())
                        .ok_or("expired")?,
                )
                .map_err(|_| "expired")?;
            continue;
        }
        // A failed CDN URL does not say anything about access to the gallery site.
        if r.status().as_u16() == 403 && !u.as_str().starts_with(base) {
            return Err("image_server");
        }
        if matches!(r.status().as_u16(), 404 | 410) {
            return Err("expired");
        }
        let r = checked(Ok(r))?;
        if !r
            .headers()
            .get("content-type")
            .is_some_and(|h| h.as_bytes().starts_with(b"image/"))
        {
            return Err("expired");
        }
        let mut bytes = Vec::new();
        r.take(64 * 1024 * 1024 + 1)
            .read_to_end(&mut bytes)
            .map_err(|_| "network")?;
        if bytes.len() > 64 * 1024 * 1024 || bytes.len() < 32 {
            return Err("parse");
        }
        return Ok(bytes);
    }
    Err("expired")
}

fn locate(v: &V, g: &V, index: usize, base: &str) -> R<V> {
    let mut batch = v["batch"].clone();
    let matches = |p: &&V| p["index"].as_u64() == Some(index as u64);
    if let Some(found) = batch.as_array().and_then(|a| a.iter().find(matches)) {
        return Ok(found.clone());
    }
    let mut page = 0;
    for _ in 0..2 {
        let mut query = v.clone();
        query["url"] = json!(format!("{}?p={page}", string(g, "url")));
        let mut response = read(&query, "detail")?;
        batch = response["previews"].take();
        let items = batch.as_array().ok_or("parse")?;
        if let Some(found) = items.iter().find(matches) {
            same(string(found, "url"), base)?;
            return if v["op"] == "preview_batch" {
                Ok(json!({"items":items}))
            } else {
                Ok(found.clone())
            };
        }
        if items.is_empty() {
            break;
        }
        page = index / items.len();
    }
    Err("preview_missing")
}

// One budget for both sides of the visible interval. Prefer the direction of travel
// at each distance, and continue on the other side when an edge runs out.
fn preload_order(
    first: usize,
    last: usize,
    total: usize,
    backward: bool,
    count: usize,
) -> Vec<usize> {
    let mut before = (0..first).rev();
    let mut after = (last + 1)..total;
    let mut targets = Vec::with_capacity(count);
    while targets.len() < count {
        let pair = if backward {
            [before.next(), after.next()]
        } else {
            [after.next(), before.next()]
        };
        if pair == [None, None] {
            break;
        }
        targets.extend(pair.into_iter().flatten().take(count - targets.len()));
    }
    targets
}

pub(super) fn request(v: &V, op: &str, base: &str, cookie: &str) -> R<V> {
    if op == "quota" {
        let r = checked(
            client()
                .get("https://e-hentai.org/home.php")
                .header("Cookie", cookie)
                .send(),
        )?;
        let bytes = body(r)?;
        let doc = Html::parse_document(&String::from_utf8_lossy(&bytes));
        let n: Vec<u32> = doc
            .select(&sel(".homebox p > strong"))
            .take(2)
            .filter_map(|e| txt(e).replace(',', "").parse().ok())
            .collect();
        return match n.as_slice() {
            [a, b] => Ok(json!({"used":a,"left":b.saturating_sub(*a)})),
            _ => Err("parse"),
        };
    }
    let focus_id = string(v, "focusId").parse::<u64>().unwrap_or(0);
    if op == "stop" {
        POSITION.lock().unwrap().stop(focus_id);
        return Ok(json!({}));
    }
    let _reader = (op == "reader" && v["downloading"] != "yes").then(|| {
        READING.fetch_add(1, std::sync::atomic::Ordering::Release);
        Foreground
    });
    let g = gallery(string(v, "book"), base).ok_or("invalid_link")?;
    let gid = g["gid"].as_u64().unwrap();
    let index = string(v, "index")
        .parse::<usize>()
        .map_err(|_| "invalid_page")?;
    let total = string(v, "count")
        .parse::<usize>()
        .map_err(|_| "invalid_page")?;
    if index >= total {
        return Err("invalid_page");
    }
    if op == "preview_batch" {
        let mut query = v.clone();
        query["batch"] = json!([]);
        return locate(&query, &g, index, base);
    }
    let original = v["quality"] == "original";
    let mut hash = DefaultHasher::new();
    (base, cookie, gid, string(&g, "token"), original).hash(&mut hash);
    let book = hash.finish();
    let dir = PathBuf::from(string(v, "database"))
        .parent()
        .ok_or("storage")?
        .join("reading")
        .join(format!("{book:x}"));
    let at = |i: usize| dir.join(i.to_string());
    let current = || {
        let focus = POSITION.lock().unwrap();
        focus.id == focus_id && focus.page == Some((book, index))
    };
    if op == "focus" {
        let first = string(v, "first").parse::<usize>().unwrap_or(index);
        let last = string(v, "last").parse::<usize>().unwrap_or(index);
        if first > index || last < index || last >= total {
            return Err("invalid_page");
        }
        let count = string(v, "preloadCount")
            .parse::<usize>()
            .ok()
            .filter(|n| matches!(n, 2 | 4 | 8 | 12 | 16))
            .unwrap_or(2);
        if !POSITION.lock().unwrap().start(focus_id, book, index) {
            return Err("cancelled");
        }
        let targets = if original {
            Vec::new()
        } else {
            preload_order(first, last, total, v["backward"] == "true", count)
        };
        return Ok(json!({"targets": targets}));
    }
    let distance = string(v, "distance").parse::<usize>().unwrap_or(1).max(1);
    let adjacent = if v["backward"] == "true" {
        index.checked_sub(distance)
    } else {
        index.checked_add(distance).filter(|i| *i < total)
    };
    if op == "preload" && (!current() || original || adjacent.is_none()) {
        return Ok(json!({}));
    }
    let target = if op == "preload" {
        adjacent.unwrap_or(index)
    } else {
        index
    };
    if !original && v["downloading"] != "yes" {
        if let Some(file) = super::library::offline(v, gid, target) {
            if file.to_string_lossy().starts_with("content://") {
                return Ok(json!({"path":file,"cacheHit":true}));
            }
            return cached_page(&file).map_err(|_| "missing");
        }
    }
    if v["offline"] == "true" {
        return Err("missing");
    }
    let path = at(target);
    if path.is_file() && v["retry"] != "yes" {
        if let Ok(result) = cached_page(&path) {
            return Ok(result);
        }
    }
    if base == EX && cookie.is_empty() {
        return Err("guest");
    }
    let batch: V = serde_json::from_str(string(v, "previews")).map_err(|_| "parse")?;
    let p = locate(
        &json!({"site":v["site"],"session":cookie,"batch":batch}),
        &g,
        target,
        base,
    )?;
    let page = same(string(&p, "url"), base)?;
    if !page.path().starts_with("/s/") || !page.path().ends_with(&format!("/{gid}-{}", target + 1))
    {
        return Err("invalid_link");
    }
    let key = format!("page:{book}:{target}");
    let flight = ACTIVE
        .lock()
        .unwrap()
        .entry(key.clone())
        .or_default()
        .clone();
    let output = flight
        .get_or_init(|| {
            if path.is_file() && v["retry"] != "yes" {
                if let Ok(result) = cached_page(&path) {
                    return Ok(result);
                }
            }
            let mut reload = RETRY_KEYS.lock().unwrap().remove(&(book, target));
            for fresh in [false, true] {
                if op == "preload" && !current() {
                    return Err("cancelled");
                }
                let url = match resolve(
                    base,
                    cookie,
                    book,
                    gid,
                    target,
                    page.as_str(),
                    original,
                    fresh || reload.is_some(),
                    &mut reload,
                ) {
                    Ok(u) => u,
                    Err("network" | "timeout") if !fresh => continue,
                    Err(e) => return Err(e),
                };
                if op == "preload" && !current() {
                    return Err("cancelled");
                }
                match download(base, cookie, page.as_str(), &url) {
                    Ok(bytes) => {
                        let result = page_result(
                            &path,
                            image::ImageReader::new(std::io::Cursor::new(&bytes)),
                            false,
                        )?;
                        fs::create_dir_all(&dir).map_err(|_| "storage")?;
                        let tmp = path.with_extension("part");
                        fs::write(&tmp, bytes)
                            .and_then(|_| fs::rename(tmp, &path))
                            .map_err(|_| "storage")?;
                        if v["downloading"] != "yes" {
                            let _ = super::library::run(v, "cache");
                        }
                        return Ok(result);
                    }
                    Err(
                        e @ ("expired" | "network" | "timeout" | "image_connect" | "image_server"),
                    ) => {
                        if !fresh {
                            continue;
                        }
                        if let Some(next) = reload.take() {
                            let mut keys = RETRY_KEYS.lock().unwrap();
                            if keys.len() >= 64 {
                                keys.clear()
                            }
                            keys.insert((book, target), next);
                        }
                        return Err(e);
                    }
                    Err(e) => return Err(e),
                }
            }
            Err("expired")
        })
        .clone();
    let mut active = ACTIVE.lock().unwrap();
    if active.get(&key).is_some_and(|f| Arc::ptr_eq(f, &flight)) {
        active.remove(&key);
    }
    drop(active);
    if output == Err("cancelled") && op == "reader" {
        return request(v, op, base, cookie);
    }
    output
}

fn cached_page(path: &Path) -> R<V> {
    page_result(path, image::ImageReader::open(path).map_err(|_| "storage")?, true)
}

fn page_result(
    path: &Path,
    reader: image::ImageReader<impl std::io::BufRead + std::io::Seek>,
    hit: bool,
) -> R<V> {
    let reader = reader.with_guessed_format().map_err(|_| "storage")?;
    match reader.into_dimensions() {
        Ok((width, height)) => Ok(json!({"path":path,"width":width,"height":height,"cacheHit":hit})),
        // Android can recognize additional formats. Let it read those headers.
        Err(image::ImageError::Unsupported(_)) => Ok(json!({"path":path,"cacheHit":hit})),
        Err(_) => Err("parse"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn reports_dimensions_for_cached_pages_without_an_extension() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("0");
        image::RgbImage::new(17, 39).save_with_format(&path, image::ImageFormat::Png).unwrap();
        assert_eq!(cached_page(&path).unwrap(), json!({
            "path":path,"width":17,"height":39,"cacheHit":true
        }));
    }
    #[test]
    fn focus_ignores_stale_stop_and_start() {
        let mut focus = ReaderFocus::default();
        assert!(focus.start(1, 11, 2));
        assert!(focus.start(2, 11, 2));
        focus.stop(1);
        assert_eq!(focus.page, Some((11, 2)));
        assert!(!focus.start(1, 12, 3));
        focus.stop(3);
        assert!(!focus.start(3, 11, 4));
        assert_eq!(focus.page, None);
    }

    #[test]
    fn preload_both_sides_of_visible_pages() {
        assert_eq!(preload_order(4, 6, 12, false, 4), [7, 3, 8, 2]);
        assert_eq!(preload_order(4, 6, 12, true, 4), [3, 7, 2, 8]);
        assert_eq!(preload_order(0, 0, 10, true, 4), [1, 2, 3, 4]);
        assert_eq!(preload_order(8, 9, 10, false, 4), [7, 6, 5, 4]);
        assert_eq!(preload_order(1, 1, 4, false, 16), [2, 0, 3]);
        assert!(preload_order(0, 0, 1, false, 2).is_empty());
    }

    #[test]
    fn html() {
        assert_eq!(
            reload_key("onclick=\"return nl('a2b');\"").as_deref(),
            Some("a2b")
        );
        assert_eq!(reload_key("nl('a&b')"), None);
        let page = r#"<div id="i3"><img id="img" src="https://a.test/1"></div><script>var showkey="abc";</script>"#;
        assert_eq!(page_html(page, false).unwrap().1.as_deref(), Some("abc"));
        assert_eq!(page_html(page, true), Err("original"));
        assert_eq!(page_html("509.gif", false), Err("limit"));
        assert_eq!(
            page_html("This IP address has been temporarily banned", false),
            Err("limit")
        );
    }
    #[test]
    #[ignore]
    fn cross_group() {
        let list = read(
            &json!({"query":"landscape","exclude":"767","min":"100"}),
            "list",
        )
        .unwrap();
        let first = &list["items"][0];
        let detail = read(first, "detail").unwrap();
        let index = detail["previews"].as_array().unwrap().len();
        let total = detail["gallery"]["page_count"].as_u64().unwrap() as usize;
        assert!(index > 0 && total > index);
        let req = json!({"op":"preview_batch","index":index.to_string(),"book":first["url"],"count":total.to_string()});
        let result = read(&req, "preview_batch").unwrap();
        assert_eq!(result["items"][0]["index"], index);
    }
    #[test]
    #[ignore]
    fn online() {
        let dir = tempfile::tempdir().unwrap();
        let list = read(&json!({"query":"landscape","exclude":"767"}), "list").unwrap();
        let first = &list["items"][0];
        let detail = read(first, "detail").unwrap();
        let mut v = json!({"database":dir.path().join("test.db"),"book":first["url"],"index":"0","count":detail["gallery"]["page_count"].to_string(),"previews":detail["previews"].to_string()});
        let file = request(&v, "reader", EH, "").unwrap();
        assert!(std::path::Path::new(string(&file, "path")).is_file());
        v["previews"] = V::Null;
        assert_eq!(file["cacheHit"], false);
        let cached = request(&v, "reader", EH, "").unwrap();
        assert_eq!(cached["cacheHit"], true);
        for key in ["path", "width", "height"] {
            assert_eq!(cached[key], file[key]);
        }
    }
}
